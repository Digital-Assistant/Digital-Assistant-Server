#!/usr/bin/env bash
# Export the Quarkus SmallRye OpenAPI schema, check for breaking API changes against
# docs/api/openapi.yaml, detect unacknowledged spec drift, and stage build/openapi/openapi.yaml
# for CI artifact upload.
#
# Usage:
#   scripts/ci/check-openapi.sh                                   # export + check breaking + check drift
#   scripts/ci/check-openapi.sh --update                          # export + overwrite docs/api/openapi.yaml
#   scripts/ci/check-openapi.sh --check-breaking <base> <cand>    # run breaking-change checker only
#
# Breaking changes are judged by a pinned oasdiff. An `oasdiff` of that version on PATH is used; otherwise the
# release binary is downloaded and its SHA-256 verified (Linux x86_64 only). Severity overrides live in
# docs/api/oasdiff-levels.txt, acknowledged breaks in docs/api/oasdiff-ignore.txt.
# When GITHUB_STEP_SUMMARY is set, the full check also writes an `oasdiff changelog` there.
#
# Environment overrides:
#   GRADLE_CMD             Gradle executable (default: ./gradlew)
#   OPENAPI_BASELINE       Committed snapshot path (default: docs/api/openapi.yaml)
#   OPENAPI_ARTIFACT_PATH  Output copy for CI artifact upload (default: build/openapi/openapi.yaml)
set -euo pipefail
cd "$(dirname "$0")/../.."

BASELINE="${OPENAPI_BASELINE:-docs/api/openapi.yaml}"
ARTIFACT_PATH="${OPENAPI_ARTIFACT_PATH:-build/openapi/openapi.yaml}"
GRADLE_CMD="${GRADLE_CMD:-./gradlew}"

# oasdiff release pin. Take both values from https://github.com/oasdiff/oasdiff/releases: the version without
# the leading "v", and the linux_amd64.tar.gz line of that release's checksums.txt. Change them together.
# The breaking-change check fails while either value is unset.
OASDIFF_VERSION=""
OASDIFF_SHA256=""
OASDIFF_BIN=""
LEVELS_FILE="docs/api/oasdiff-levels.txt"
IGNORE_FILE="docs/api/oasdiff-ignore.txt"

TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

ensure_oasdiff() {
	[[ -z "$OASDIFF_BIN" ]] || return 0
	if [[ -z "$OASDIFF_VERSION" || ! "$OASDIFF_SHA256" =~ ^[0-9a-f]{64}$ ]]; then
		echo "::error::oasdiff is not pinned: set OASDIFF_VERSION and OASDIFF_SHA256 in scripts/ci/check-openapi.sh" >&2
		exit 1
	fi
	if command -v oasdiff >/dev/null 2>&1 && [[ "$(oasdiff --version)" == "oasdiff version ${OASDIFF_VERSION}" ]]; then
		OASDIFF_BIN="oasdiff"
		return 0
	fi
	if [[ "$(uname -s)/$(uname -m)" != "Linux/x86_64" ]]; then
		echo "::error::Install oasdiff ${OASDIFF_VERSION} on PATH; the script only downloads the Linux x86_64 binary." >&2
		exit 1
	fi

	local archive="${TMP_DIR}/oasdiff.tar.gz"
	echo "==> Downloading oasdiff ${OASDIFF_VERSION}"
	curl -fsSL --retry 3 -o "$archive" \
		"https://github.com/oasdiff/oasdiff/releases/download/v${OASDIFF_VERSION}/oasdiff_${OASDIFF_VERSION}_linux_amd64.tar.gz"
	echo "${OASDIFF_SHA256}  ${archive}" | sha256sum -c - >/dev/null
	tar -xzf "$archive" -C "$TMP_DIR" oasdiff
	OASDIFF_BIN="${TMP_DIR}/oasdiff"
}

check_breaking() {
	local base_file="$1"
	local cand_file="$2"
	ensure_oasdiff
	"$OASDIFF_BIN" breaking "$base_file" "$cand_file" --fail-on ERR \
		--severity-levels "$LEVELS_FILE" \
		--err-ignore "$IGNORE_FILE"
	echo "OpenAPI breaking-change check passed."
}

# Informational only: a failing changelog never decides the result, the breaking check does.
write_changelog() {
	local base_file="$1"
	local cand_file="$2"
	[[ -n "${GITHUB_STEP_SUMMARY:-}" ]] || return 0
	ensure_oasdiff
	local changes
	if ! changes="$("$OASDIFF_BIN" changelog "$base_file" "$cand_file" --severity-levels "$LEVELS_FILE")"; then
		echo "::warning::oasdiff changelog failed" >&2
		changes="oasdiff changelog failed; see the step log."
	fi
	{
		echo "### OpenAPI changelog"
		echo
		echo '```text'
		echo "${changes:-No API changes.}"
		echo '```'
	} >>"$GITHUB_STEP_SUMMARY"
}

MODE="check"
if [[ "${1:-}" == "--update" ]]; then
	MODE="update"
elif [[ "${1:-}" == "--check-breaking" ]]; then
	[[ $# -eq 3 ]] || { echo "Usage: $0 --check-breaking <baseline> <candidate>" >&2; exit 2; }
	check_breaking "$2" "$3"
	exit 0
elif [[ $# -gt 0 ]]; then
	echo "Usage: $0 [--update | --check-breaking <baseline> <candidate>]" >&2
	exit 2
fi

echo "==> Exporting OpenAPI schema from Server build"
# shellcheck disable=SC2086
"${GRADLE_CMD}" ${GRADLE_EXTRA_ARGS:-} --no-daemon quarkusBuild -x test \
	"-Dquarkus.smallrye-openapi.store-schema-directory=${TMP_DIR}"

GENERATED_YAML="${TMP_DIR}/openapi.yaml"
[[ -f "$GENERATED_YAML" ]] || { echo "::error::Quarkus build did not produce ${GENERATED_YAML}" >&2; exit 1; }

mkdir -p "$(dirname "$ARTIFACT_PATH")"
cp "$GENERATED_YAML" "$ARTIFACT_PATH"
echo "==> Staged OpenAPI artifact at ${ARTIFACT_PATH}"

if [[ "$MODE" == "update" ]]; then
	mkdir -p "$(dirname "$BASELINE")"
	cp "$GENERATED_YAML" "$BASELINE"
	echo "==> Updated committed OpenAPI snapshot at ${BASELINE}"
	exit 0
fi

[[ -f "$BASELINE" ]] || { echo "::error::Committed OpenAPI snapshot ${BASELINE} not found" >&2; exit 1; }

# Before the gate, so that the summary also explains a failing run.
write_changelog "$BASELINE" "$GENERATED_YAML"
check_breaking "$BASELINE" "$GENERATED_YAML"

CANON_BASE="${TMP_DIR}/baseline.canon.json"
CANON_GEN="${TMP_DIR}/generated.canon.json"
python3 - "$BASELINE" "$GENERATED_YAML" "$CANON_BASE" "$CANON_GEN" <<'PY'
import json
import shutil
import subprocess
import sys

def load_spec(path: str) -> dict:
    if path.endswith(".json"):
        with open(path, "r", encoding="utf-8") as fh:
            return json.load(fh)
    try:
        import yaml  # type: ignore
        with open(path, "r", encoding="utf-8") as fh:
            return yaml.safe_load(fh) or {}
    except ImportError:
        yq_bin = shutil.which("yq")
        if yq_bin:
            out = subprocess.check_output([yq_bin, "-o=json", path], text=True)
            return json.loads(out) or {}
        raise RuntimeError("Neither PyYAML nor yq is available to parse YAML OpenAPI specs")

for src, dst in ((sys.argv[1], sys.argv[3]), (sys.argv[2], sys.argv[4])):
    data = load_spec(src)
    with open(dst, "w", encoding="utf-8") as out:
        json.dump(data, out, indent=2, sort_keys=True, default=lambda o: o.isoformat() if hasattr(o, "isoformat") else str(o))
        out.write("\n")
PY

if ! diff -u "$CANON_BASE" "$CANON_GEN"; then
	echo "::error::OpenAPI spec drifted from ${BASELINE}. Review changes and run scripts/ci/check-openapi.sh --update if intentional." >&2
	exit 1
fi

echo "==> OpenAPI spec matches ${BASELINE} with zero breaking changes."
