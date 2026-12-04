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
# Environment overrides:
#   GRADLE_CMD             Gradle executable (default: ./gradlew)
#   OPENAPI_BASELINE       Committed snapshot path (default: docs/api/openapi.yaml)
#   OPENAPI_ARTIFACT_PATH  Output copy for CI artifact upload (default: build/openapi/openapi.yaml)
set -euo pipefail
cd "$(dirname "$0")/../.."

BASELINE="${OPENAPI_BASELINE:-docs/api/openapi.yaml}"
ARTIFACT_PATH="${OPENAPI_ARTIFACT_PATH:-build/openapi/openapi.yaml}"
GRADLE_CMD="${GRADLE_CMD:-./gradlew}"

check_breaking() {
	local base_file="$1"
	local cand_file="$2"
	python3 - "$base_file" "$cand_file" <<'PY'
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

HTTP_METHODS = {"get", "post", "put", "patch", "delete", "options", "head", "trace"}

def resolve_schema(spec: dict, schema: dict | None, seen: set[str] | None = None) -> dict:
    if not isinstance(schema, dict):
        return {}
    if seen is None:
        seen = set()
    ref = schema.get("$ref")
    if isinstance(ref, str) and ref.startswith("#/components/schemas/"):
        name = ref.split("/")[-1]
        if name in seen:
            return {}
        seen = set(seen)
        seen.add(name)
        target = spec.get("components", {}).get("schemas", {}).get(name, {})
        merged = resolve_schema(spec, target, seen)
        return merged
    if "allOf" in schema and isinstance(schema["allOf"], list):
        combined: dict = {"type": "object", "properties": {}, "required": []}
        for part in schema["allOf"]:
            resolved = resolve_schema(spec, part, seen)
            combined["properties"].update(resolved.get("properties", {}))
            for req in resolved.get("required", []):
                if req not in combined["required"]:
                    combined["required"].append(req)
        return combined
    return schema

def collect_object_fields(spec: dict, schema: dict | None, prefix: str = "", seen: set[str] | None = None) -> dict[str, tuple[str | None, bool]]:
    """Return mapping field_path -> (type, is_required) across nested object/array schemas."""
    if seen is None:
        seen = set()
    resolved = resolve_schema(spec, schema, seen)
    if not resolved:
        return {}
    out: dict[str, tuple[str | None, bool]] = {}
    schema_type = resolved.get("type")
    if schema_type == "array" and "items" in resolved:
        item_fields = collect_object_fields(spec, resolved["items"], f"{prefix}[]" if prefix else "[]", seen)
        out.update(item_fields)
        return out
    props = resolved.get("properties")
    if isinstance(props, dict):
        req_set = set(resolved.get("required") or [])
        for prop_name, prop_schema in props.items():
            full_name = f"{prefix}.{prop_name}" if prefix else prop_name
            prop_resolved = resolve_schema(spec, prop_schema, seen)
            prop_type = prop_resolved.get("type")
            out[full_name] = (prop_type, prop_name in req_set)
            ref = prop_schema.get("$ref") if isinstance(prop_schema, dict) else None
            next_seen = set(seen)
            if isinstance(ref, str) and ref.startswith("#/components/schemas/"):
                ref_name = ref.split("/")[-1]
                if ref_name in next_seen:
                    continue
                next_seen.add(ref_name)
            if prop_type in ("object", "array") or "properties" in prop_resolved or "items" in prop_resolved:
                out.update(collect_object_fields(spec, prop_resolved, full_name, next_seen))
    return out

def params_map(op: dict, path_item: dict) -> dict[tuple[str, str], dict]:
    merged: dict[tuple[str, str], dict] = {}
    for p in (path_item.get("parameters") or []) + (op.get("parameters") or []):
        if isinstance(p, dict) and "name" in p and "in" in p:
            merged[(p["in"], p["name"])] = p
    return merged

def compare_specs(base: dict, cand: dict) -> list[str]:
    breaks: list[str] = []
    base_paths = base.get("paths") or {}
    cand_paths = cand.get("paths") or {}

    for path, base_item in sorted(base_paths.items()):
        if path not in cand_paths:
            breaks.append(f"BREAKING: removed path {path}")
            continue
        cand_item = cand_paths[path] or {}
        base_item = base_item or {}

        for method in sorted(m for m in base_item if m.lower() in HTTP_METHODS):
            if method not in cand_item:
                breaks.append(f"BREAKING: removed operation {method.upper()} {path}")
                continue
            base_op = base_item[method] or {}
            cand_op = cand_item[method] or {}
            op_label = f"{method.upper()} {path}"

            # 1. Parameters
            b_params = params_map(base_op, base_item)
            c_params = params_map(cand_op, cand_item)
            for key, bp in b_params.items():
                if key not in c_params and bp.get("required"):
                    breaks.append(f"BREAKING: {op_label} removed required {key[0]} parameter '{key[1]}'")
                elif key in c_params:
                    cp = c_params[key]
                    b_type = (bp.get("schema") or {}).get("type")
                    c_type = (cp.get("schema") or {}).get("type")
                    if b_type and c_type and b_type != c_type:
                        breaks.append(f"BREAKING: {op_label} parameter '{key[1]}' changed type {b_type} -> {c_type}")
            for key, cp in c_params.items():
                if cp.get("required") and (key not in b_params or not b_params[key].get("required")):
                    breaks.append(f"BREAKING: {op_label} made {key[0]} parameter '{key[1]}' required")

            # 2. Request body
            b_rb = base_op.get("requestBody") or {}
            c_rb = cand_op.get("requestBody") or {}
            if c_rb.get("required") and not b_rb.get("required"):
                breaks.append(f"BREAKING: {op_label} made requestBody required")
            for media, b_media in (b_rb.get("content") or {}).items():
                c_content = c_rb.get("content") or {}
                if media not in c_content:
                    breaks.append(f"BREAKING: {op_label} removed requestBody media type '{media}'")
                    continue
                b_fields = collect_object_fields(base, (b_media or {}).get("schema"))
                c_fields = collect_object_fields(cand, (c_content[media] or {}).get("schema"))
                for fname, (ctype, creq) in c_fields.items():
                    if creq and (fname not in b_fields or not b_fields[fname][1]):
                        breaks.append(f"BREAKING: {op_label} added new required requestBody field '{fname}'")
                for fname, (btype, _) in b_fields.items():
                    if fname in c_fields:
                        ctype = c_fields[fname][0]
                        if btype and ctype and btype != ctype:
                            breaks.append(f"BREAKING: {op_label} requestBody field '{fname}' changed type {btype} -> {ctype}")

            # 3. 2xx responses
            b_resps = base_op.get("responses") or {}
            c_resps = cand_op.get("responses") or {}
            for code, b_resp in sorted(b_resps.items()):
                code_str = str(code)
                if not code_str.startswith("2"):
                    continue
                if code_str not in {str(k) for k in c_resps}:
                    breaks.append(f"BREAKING: {op_label} removed {code_str} response")
                    continue
                c_resp = c_resps.get(code_str) or c_resps.get(code) or {}
                for media, b_media in ((b_resp or {}).get("content") or {}).items():
                    c_content = (c_resp or {}).get("content") or {}
                    if media not in c_content:
                        breaks.append(f"BREAKING: {op_label} ({code_str}) removed response media type '{media}'")
                        continue
                    b_fields = collect_object_fields(base, (b_media or {}).get("schema"))
                    c_fields = collect_object_fields(cand, (c_content[media] or {}).get("schema"))
                    for fname, (btype, _) in b_fields.items():
                        if fname not in c_fields:
                            breaks.append(f"BREAKING: {op_label} ({code_str}) removed response property '{fname}'")
                        else:
                            ctype = c_fields[fname][0]
                            if btype and ctype and btype != ctype:
                                breaks.append(
                                    f"BREAKING: {op_label} ({code_str}) response property '{fname}' changed type {btype} -> {ctype}"
                                )

    return breaks

base_spec = load_spec(sys.argv[1])
cand_spec = load_spec(sys.argv[2])
issues = compare_specs(base_spec, cand_spec)
if issues:
    for item in issues:
        print(item, file=sys.stderr)
    sys.exit(1)
print(f"OpenAPI breaking-change check passed ({len(base_spec.get('paths') or {})} baseline paths verified).")
PY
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

TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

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
