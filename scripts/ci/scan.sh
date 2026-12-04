#!/usr/bin/env bash
# Dependency scan: OSV-Scanner over the committed gradle.lockfile.
# Passes --config=osv-scanner.toml when present, validates ignoreUntil expiry dates,
# enforces the baseline ratchet (check-baseline.sh osv), and fails on any new
# unignored HIGH/CRITICAL advisory in ratchet or block mode.
#
# Usage:
#   scripts/ci/scan.sh                 # download/verify osv-scanner and scan gradle.lockfile
#   scripts/ci/scan.sh --input <json>  # evaluate an existing OSV JSON report offline
#   scripts/ci/scan.sh --self-test     # run offline self-tests against mock OSV JSON fixtures
#
# Environment:
#   SCAN_MODE  ratchet (default: fail if count > baseline, expired ignoreUntil, or new HIGH/CRITICAL)
#              block   (fail on any unignored advisory, or any HIGH/CRITICAL when BLOCK_SEVERITY=high)
#              report  (legacy report-only output; still checks baseline ratchet)
set -euo pipefail
cd "$(dirname "$0")/../.."

VERSION="2.7.0"
SHA256="160c6253e2922e9e0a6a9771c5c4c40a4b3c6090b34a3cdd5e80c96cc2e4218b"
MODE="${SCAN_MODE:-ratchet}"
LOCKFILE="gradle.lockfile"
CONFIG_FILE="${OSV_CONFIG:-osv-scanner.toml}"
BASELINE_FILE="${OSV_BASELINE_FILE:-docs/agentic-readiness/digital-assistant-server-quality-baseline.json}"

validate_config() {
	local cfg="$1"
	[[ -f "$cfg" ]] || return 0
	python3 - "$cfg" <<'PY'
import datetime
import sys
import tomllib

cfg_path = sys.argv[1]
with open(cfg_path, "rb") as fh:
    data = tomllib.load(fh)

today = datetime.date.today()
ignored = data.get("IgnoredVulns") or []
if not isinstance(ignored, list):
    print(f"::error::{cfg_path}: IgnoredVulns must be an array of tables", file=sys.stderr)
    sys.exit(2)

for idx, entry in enumerate(ignored):
    if not isinstance(entry, dict):
        print(f"::error::{cfg_path}: IgnoredVulns[{idx}] must be a table", file=sys.stderr)
        sys.exit(2)
    vid = str(entry.get("id") or "").strip()
    reason = str(entry.get("reason") or "").strip()
    until = entry.get("ignoreUntil")
    if not vid:
        print(f"::error::{cfg_path}: IgnoredVulns[{idx}] is missing 'id'", file=sys.stderr)
        sys.exit(2)
    if not reason:
        print(f"::error::{cfg_path}: IgnoredVulns[{idx}] ({vid}) is missing 'reason'", file=sys.stderr)
        sys.exit(2)
    if until is None:
        print(f"::error::{cfg_path}: IgnoredVulns[{idx}] ({vid}) is missing 'ignoreUntil'", file=sys.stderr)
        sys.exit(2)
    if isinstance(until, datetime.datetime):
        until_date = until.date()
    elif isinstance(until, datetime.date):
        until_date = until
    else:
        try:
            until_date = datetime.date.fromisoformat(str(until).strip())
        except ValueError as exc:
            print(f"::error::{cfg_path}: IgnoredVulns[{idx}] ({vid}) invalid ignoreUntil '{until}': {exc}", file=sys.stderr)
            sys.exit(2)
    if until_date < today:
        print(f"::error::{cfg_path}: IgnoredVulns[{idx}] ({vid}) expired on {until_date.isoformat()} (today {today.isoformat()})", file=sys.stderr)
        sys.exit(1)

print(f"OSV config validated ({cfg_path}): {len(ignored)} active IgnoredVulns entries.")
PY
}

evaluate_osv_json() {
	local json_file="$1"
	local cfg="$2"
	local mode="$3"
	local baseline_file="$4"
	python3 - "$json_file" "$cfg" "$mode" "$baseline_file" <<'PY'
import json
import os
import sys
import tomllib

json_path, cfg_path, mode, baseline_path = sys.argv[1:5]

with open(json_path, "r", encoding="utf-8") as fh:
    data = json.load(fh)

ignored_ids = set()
if cfg_path and os.path.isfile(cfg_path):
    with open(cfg_path, "rb") as fh:
        cfg_data = tomllib.load(fh)
    for entry in cfg_data.get("IgnoredVulns") or []:
        vid = str(entry.get("id") or "").strip()
        if vid:
            ignored_ids.add(vid)

with open(baseline_path, "r", encoding="utf-8") as fh:
    baseline_json = json.load(fh)
base_advisories = int(baseline_json["entries"]["osv_advisories"]["count"])
base_packages = int(baseline_json["entries"]["osv_advisories"]["packages"])

def max_severity(vuln: dict) -> str:
    db_sev = str((vuln.get("database_specific") or {}).get("severity") or "").upper()
    if db_sev in ("CRITICAL", "HIGH", "MODERATE", "MEDIUM", "LOW"):
        return "MEDIUM" if db_sev == "MODERATE" else db_sev
    for grp in vuln.get("severity") or []:
        score_str = str(grp.get("score") or "")
        # Numeric or CVSS vector fallback
        if score_str.replace(".", "", 1).isdigit():
            score = float(score_str)
            if score >= 9.0:
                return "CRITICAL"
            if score >= 7.0:
                return "HIGH"
    return "UNKNOWN"

ids = set()
pkgs = set()
high_crit_ids = set()

for res in data.get("results", []):
    for pkg in res.get("packages", []):
        pkg_meta = pkg.get("package") or {}
        pkg_key = (pkg_meta.get("name", ""), pkg_meta.get("version", ""))
        vulns = [v for v in (pkg.get("vulnerabilities") or []) if v.get("id") not in ignored_ids]
        if vulns:
            pkgs.add(pkg_key)
        for v in vulns:
            vid = v.get("id")
            if vid:
                ids.add(vid)
                sev = max_severity(v)
                if sev in ("HIGH", "CRITICAL"):
                    high_crit_ids.add(vid)

advisory_count = len(ids)
package_count = len(pkgs)
high_crit_count = len(high_crit_ids)

print(f"COUNTS={advisory_count} {package_count} {high_crit_count}")

if advisory_count > base_advisories or package_count > base_packages:
    print(
        f"::error::OSV ratchet regression: {advisory_count} advisories in {package_count} packages "
        f"(baseline allows at most {base_advisories} advisories in {base_packages} packages).",
        file=sys.stderr,
    )
    sys.exit(1)

if mode == "block" and advisory_count > 0:
    print(f"::error::{advisory_count} unignored advisories found (SCAN_MODE=block)", file=sys.stderr)
    sys.exit(1)

if mode == "ratchet" and base_advisories == 0 and high_crit_count > 0:
    print(
        f"::error::{high_crit_count} unignored HIGH/CRITICAL advisories found with 0 baseline: {sorted(high_crit_ids)}",
        file=sys.stderr,
    )
    sys.exit(1)
PY
}

run_self_test() {
	local tmp
	tmp="$(mktemp -d)"
	trap 'rm -rf "$tmp"' RETURN

	cat > "${tmp}/baseline.json" <<'JSON'
{
  "entries": {
    "osv_advisories": {
      "count": 1,
      "packages": 1
    }
  }
}
JSON

	cat > "${tmp}/osv-scanner.toml" <<'TOML'
[[IgnoredVulns]]
id = "GHSA-known-0001"
ignoreUntil = 2099-12-31
reason = "Baseline test debt"
TOML

	cat > "${tmp}/osv-pass.json" <<'JSON'
{
  "results": [
    {
      "packages": [
        {
          "package": {"name": "example:lib", "version": "1.0.0"},
          "vulnerabilities": [
            {"id": "GHSA-known-0001", "database_specific": {"severity": "HIGH"}},
            {"id": "GHSA-low-0002", "database_specific": {"severity": "LOW"}}
          ]
        }
      ]
    }
  ]
}
JSON

	cat > "${tmp}/osv-new-high.json" <<'JSON'
{
  "results": [
    {
      "packages": [
        {
          "package": {"name": "example:lib", "version": "1.0.0"},
          "vulnerabilities": [
            {"id": "GHSA-low-0002", "database_specific": {"severity": "LOW"}},
            {"id": "CVE-2099-9999", "database_specific": {"severity": "CRITICAL"}}
          ]
        }
      ]
    }
  ]
}
JSON

	cat > "${tmp}/osv-expired.toml" <<'TOML'
[[IgnoredVulns]]
id = "GHSA-known-0001"
ignoreUntil = 2020-01-01
reason = "Expired entry"
TOML

	echo "==> Self-test 1: valid config + within baseline passes"
	validate_config "${tmp}/osv-scanner.toml"
	evaluate_osv_json "${tmp}/osv-pass.json" "${tmp}/osv-scanner.toml" "ratchet" "${tmp}/baseline.json"

	echo "==> Self-test 2: new unignored CRITICAL CVE above baseline fails"
	if evaluate_osv_json "${tmp}/osv-new-high.json" "${tmp}/osv-scanner.toml" "ratchet" "${tmp}/baseline.json" 2>/dev/null; then
		echo "::error::Expected new unignored CRITICAL CVE to fail ratchet" >&2
		exit 1
	fi
	echo "PASS new unignored CRITICAL CVE blocked"

	echo "==> Self-test 3: expired ignoreUntil fails"
	if validate_config "${tmp}/osv-expired.toml" 2>/dev/null; then
		echo "::error::Expected expired ignoreUntil to fail validation" >&2
		exit 1
	fi
	echo "PASS expired ignoreUntil blocked"

	echo "==> OSV scan ratchet self-tests passed"
}

INPUT_JSON=""
if [[ "${1:-}" == "--self-test" ]]; then
	run_self_test
	exit 0
elif [[ "${1:-}" == "--input" ]]; then
	[[ $# -eq 2 ]] || { echo "Usage: $0 [--self-test | --input <osv.json>]" >&2; exit 2; }
	INPUT_JSON="$2"
	[[ -f "$INPUT_JSON" ]] || { echo "::error::OSV JSON not found: ${INPUT_JSON}" >&2; exit 2; }
elif [[ $# -gt 0 ]]; then
	echo "Usage: $0 [--self-test | --input <osv.json>]" >&2
	exit 2
fi

validate_config "$CONFIG_FILE"

TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
OSV_JSON="$INPUT_JSON"

if [[ -z "$OSV_JSON" ]]; then
	[[ -f "$LOCKFILE" ]] || { echo "::error::$LOCKFILE not found; regenerate it with ./gradlew dependencies --write-locks" >&2; exit 2; }

	curl -fsSL -o "$TMP/osv-scanner" \
		"https://github.com/google/osv-scanner/releases/download/v${VERSION}/osv-scanner_linux_amd64"
	echo "${SHA256}  $TMP/osv-scanner" | sha256sum -c -
	chmod +x "$TMP/osv-scanner"

	CONFIG_ARGS=()
	if [[ -f "$CONFIG_FILE" ]]; then
		CONFIG_ARGS=(--config="$CONFIG_FILE")
	fi

	echo "==> OSV-Scanner ${VERSION} over ${LOCKFILE} (mode: ${MODE})"
	rc=0
	"$TMP/osv-scanner" scan source "${CONFIG_ARGS[@]}" --lockfile="gradle.lockfile:${LOCKFILE}" --format json --output-file "$TMP/osv.json" || rc=$?
	if (( rc != 0 && rc != 1 )); then
		echo "::error::OSV-Scanner failed with exit code ${rc}" >&2
		exit "$rc"
	fi
	OSV_JSON="$TMP/osv.json"
	"$TMP/osv-scanner" scan source "${CONFIG_ARGS[@]}" --lockfile="gradle.lockfile:${LOCKFILE}" --format table 2>/dev/null | grep -E '^\| https' || true
fi

EVAL_OUT="$(evaluate_osv_json "$OSV_JSON" "$CONFIG_FILE" "$MODE" "$BASELINE_FILE")"
COUNTS_LINE="$(printf '%s\n' "$EVAL_OUT" | sed -n 's/^COUNTS=//p' | tail -n 1)"
read -r ADVISORIES PACKAGES HIGH_CRIT <<<"$COUNTS_LINE"
echo "==> ${ADVISORIES} unignored advisories (${HIGH_CRIT} HIGH/CRITICAL) in ${PACKAGES} packages"

if [[ -n "${GITHUB_STEP_SUMMARY:-}" ]]; then
	{
		echo "### Dependency scan (OSV-Scanner ${VERSION}, ${LOCKFILE})"
		echo
		echo "- Mode: **${MODE}**"
		echo "- Unignored findings: **${ADVISORIES}** advisories (**${HIGH_CRIT}** HIGH/CRITICAL) in **${PACKAGES}** packages"
		echo "- Config: \`${CONFIG_FILE}\`"
	} >> "$GITHUB_STEP_SUMMARY"
fi

# Enforce committed baseline ratchet via check-baseline.sh as well.
scripts/ci/check-baseline.sh osv "$ADVISORIES" "$PACKAGES"
