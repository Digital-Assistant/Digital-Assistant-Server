#!/usr/bin/env bash
# Throwaway container smoke test for the packaged Digital-Assistant-Server JVM image.
# Loads IMAGE_TAR (if set), starts ephemeral MariaDB 10.11, Elasticsearch 7.17.16, and a
# tiny mock OIDC discovery server on an isolated bridge network, runs the Server container,
# verifies /q/health, 401 auth enforcement, 400 UDAN-Realm enforcement, and CORS preflight,
# and always cleans up all throwaway containers and the bridge network on EXIT.
#
# Usage:
#   scripts/ci/image-smoke.sh                # load IMAGE_TAR (or use IMAGE_NAME:IMAGE_TAG) and run smoke test
#   scripts/ci/image-smoke.sh --dry-run      # validate configuration and print smoke plan without Docker
set -euo pipefail
cd "$(dirname "$0")/../.."

DRY_RUN=0
if [[ "${1:-}" == "--dry-run" ]]; then
	DRY_RUN=1
elif [[ $# -gt 0 ]]; then
	echo "Usage: $0 [--dry-run]" >&2
	exit 2
fi

IMAGE_NAME="${IMAGE_NAME:-udan-server}"
IMAGE_TAG="${IMAGE_TAG:-local}"
IMAGE_REF="${IMAGE_NAME}:${IMAGE_TAG}"
IMAGE_TAR="${IMAGE_TAR:-}"
HOST_PORT="${SMOKE_HOST_PORT:-11081}"
EXT_ORIGIN="chrome-extension://lcnkfnijlogkgifbfhkcnmndhabnloco"
WEB_ORIGIN="https://example.com"
SMOKE_WAIT_SECONDS="${SMOKE_WAIT_SECONDS:-90}"

NET_NAME="udan-smoke-$$"
MARIADB_CTR="udan-smoke-mariadb-$$"
ES_CTR="udan-smoke-es-$$"
OIDC_CTR="udan-smoke-oidc-$$"
APP_CTR="udan-smoke-server-$$"
WORK_DIR=""

cleanup() {
	if [[ "$DRY_RUN" -eq 0 ]]; then
		docker rm -f "$APP_CTR" "$OIDC_CTR" "$ES_CTR" "$MARIADB_CTR" >/dev/null 2>&1 || true
		docker network rm "$NET_NAME" >/dev/null 2>&1 || true
	fi
	if [[ -n "$WORK_DIR" && -d "$WORK_DIR" ]]; then
		rm -rf "$WORK_DIR"
	fi
}
trap cleanup EXIT

if [[ "$DRY_RUN" -eq 1 ]]; then
	echo "DRY-RUN: image=${IMAGE_REF} tar=${IMAGE_TAR:-<none>} port=${HOST_PORT}"
	echo "DRY-RUN: network=${NET_NAME} containers=[${MARIADB_CTR}, ${ES_CTR}, ${OIDC_CTR}, ${APP_CTR}]"
	exit 0
fi

for cmd in docker curl; do
	command -v "$cmd" >/dev/null 2>&1 || { echo "::error::Required command '$cmd' not found" >&2; exit 2; }
done

if [[ -n "$IMAGE_TAR" ]]; then
	[[ -f "$IMAGE_TAR" ]] || { echo "::error::IMAGE_TAR not found: ${IMAGE_TAR}" >&2; exit 1; }
	echo "==> Loading image from ${IMAGE_TAR}"
	LOAD_OUT="$(docker load -i "$IMAGE_TAR")"
	echo "$LOAD_OUT"
	LOADED_REF="$(printf '%s\n' "$LOAD_OUT" | sed -n 's/^Loaded image: //p' | tail -n 1)"
	if [[ -n "$LOADED_REF" ]]; then
		IMAGE_REF="$LOADED_REF"
	fi
fi

WORK_DIR="$(mktemp -d)"
cat > "${WORK_DIR}/oidc_mock.py" <<'PY'
import json
from http.server import BaseHTTPRequestHandler, HTTPServer

REALMS = ("UDAN", "UDAN-Plugin")

class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        for realm in REALMS:
            base = f"/realms/{realm}"
            if self.path == f"{base}/.well-known/openid-configuration":
                body = json.dumps({
                    "issuer": f"http://oidc:8080{base}",
                    "jwks_uri": f"http://oidc:8080{base}/protocol/openid-connect/certs",
                }).encode("utf-8")
                self._send(200, body)
                return
            if self.path == f"{base}/protocol/openid-connect/certs":
                self._send(200, b'{"keys":[]}')
                return
        self._send(404, b'{"error":"not found"}')

    def _send(self, status: int, body: bytes):
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, format, *args):
        pass

HTTPServer(("0.0.0.0", 8080), Handler).serve_forever()
PY

echo "==> Creating throwaway Docker network ${NET_NAME}"
docker network create "$NET_NAME" >/dev/null

echo "==> Starting throwaway MariaDB 10.11, Elasticsearch 7.17.16, and mock OIDC server"
docker run -d --name "$MARIADB_CTR" --network "$NET_NAME" --network-alias mariadb \
	-e MARIADB_ROOT_PASSWORD=ci-smoke-root \
	-e MARIADB_DATABASE=udan \
	-e MARIADB_USER=udan \
	-e MARIADB_PASSWORD=ci-smoke-only \
	mariadb:10.11 >/dev/null

docker run -d --name "$ES_CTR" --network "$NET_NAME" --network-alias elasticsearch \
	-e discovery.type=single-node \
	-e xpack.security.enabled=false \
	-e ES_JAVA_OPTS="-Xms512m -Xmx512m" \
	docker.elastic.co/elasticsearch/elasticsearch:7.17.16 >/dev/null

docker run -d --name "$OIDC_CTR" --network "$NET_NAME" --network-alias oidc \
	-v "${WORK_DIR}/oidc_mock.py:/oidc_mock.py:ro" \
	python:3.12-alpine python3 /oidc_mock.py >/dev/null

echo "==> Waiting for MariaDB and Elasticsearch readiness"
for ((i = 1; i <= 45; i++)); do
	if docker exec "$MARIADB_CTR" healthcheck.sh --connect --innodb_initialized >/dev/null 2>&1; then
		break
	fi
	if (( i == 45 )); then
		echo "::error::MariaDB failed to become ready" >&2
		docker logs "$MARIADB_CTR" >&2 || true
		exit 1
	fi
	sleep 2
done

for ((i = 1; i <= 45; i++)); do
	if docker exec "$ES_CTR" curl -fsS http://127.0.0.1:9200/_cluster/health >/dev/null 2>&1; then
		break
	fi
	if (( i == 45 )); then
		echo "::error::Elasticsearch failed to become ready" >&2
		docker logs "$ES_CTR" >&2 || true
		exit 1
	fi
	sleep 2
done

echo "==> Starting Server container ${IMAGE_REF}"
docker run -d --name "$APP_CTR" --network "$NET_NAME" \
	-p "127.0.0.1:${HOST_PORT}:11081" \
	-e "QUARKUS_DATASOURCE_JDBC_URL=jdbc:mariadb://mariadb:3306/udan?useSSL=false" \
	-e "QUARKUS_DATASOURCE_USERNAME=udan" \
	-e "QUARKUS_DATASOURCE_PASSWORD=ci-smoke-only" \
	-e "QUARKUS_HIBERNATE_SEARCH_ORM_ELASTICSEARCH_HOSTS=elasticsearch:9200" \
	-e "QUARKUS_OIDC_AUTH_SERVER_URL=http://oidc:8080/realms/UDAN" \
	-e "QUARKUS_OIDC_UDAN_AUTH_SERVER_URL=http://oidc:8080/realms/UDAN" \
	-e "QUARKUS_OIDC_UDAN_PLUGIN_AUTH_SERVER_URL=http://oidc:8080/realms/UDAN-Plugin" \
	-e "QUARKUS_OIDC_TLS_VERIFICATION=none" \
	-e "QUARKUS_HTTP_CORS=true" \
	-e "QUARKUS_HTTP_CORS_ORIGINS=${WEB_ORIGIN},${EXT_ORIGIN}" \
	-e "QUARKUS_HTTP_CORS_METHODS=GET,PUT,POST,DELETE,OPTIONS,PATCH" \
	-e "QUARKUS_HTTP_CORS_HEADERS=Content-Type,Authorization,X-Requested-With,x-sdk-client,udan-realm" \
	"$IMAGE_REF" >/dev/null

BASE_URL="http://127.0.0.1:${HOST_PORT}"
echo "==> Waiting for ${BASE_URL}/q/health (timeout ${SMOKE_WAIT_SECONDS}s)"
HEALTH_OK=0
DEADLINE=$((SECONDS + SMOKE_WAIT_SECONDS))
while (( SECONDS < DEADLINE )); do
	BODY="$(curl -sS -m 5 "${BASE_URL}/q/health" 2>/dev/null || true)"
	if printf '%s' "$BODY" | grep -qE '"status"[[:space:]]*:[[:space:]]*"UP"'; then
		HEALTH_OK=1
		break
	fi
	if ! docker inspect -f '{{.State.Running}}' "$APP_CTR" 2>/dev/null | grep -q '^true$'; then
		echo "::error::Server container exited unexpectedly" >&2
		docker logs "$APP_CTR" >&2 || true
		exit 1
	fi
	sleep 2
done

if [[ "$HEALTH_OK" -ne 1 ]]; then
	echo "::error::Server did not report health UP within ${SMOKE_WAIT_SECONDS}s" >&2
	docker logs "$APP_CTR" >&2 || true
	exit 1
fi
echo "PASS /q/health returned status UP"

# 1. Protected endpoint without token -> 401 (never 500)
AUTH_CODE="$(curl -sS -m 10 -o /dev/null -w '%{http_code}' \
	-H "UDAN-Realm: UDAN" \
	"${BASE_URL}/api/search/all?domain=smoke.invalid&userSessionId=smoke")"
[[ "$AUTH_CODE" == "401" ]] || { echo "::error::Expected 401 for unauthenticated /api/search/all, got ${AUTH_CODE}" >&2; docker logs "$APP_CTR" >&2 || true; exit 1; }
echo "PASS GET /api/search/all without token returned 401"

# 2. Missing UDAN-Realm header -> 400
REALM_CODE="$(curl -sS -m 10 -o /dev/null -w '%{http_code}' \
	"${BASE_URL}/api/search/all?domain=smoke.invalid&userSessionId=smoke")"
[[ "$REALM_CODE" == "400" ]] || { echo "::error::Expected 400 when UDAN-Realm header is missing, got ${REALM_CODE}" >&2; exit 1; }
echo "PASS GET /api/search/all without UDAN-Realm returned 400"

# 3. Public session key endpoint -> 200
KEY_BODY="$(curl -fsS -m 10 -H "UDAN-Realm: UDAN" "${BASE_URL}/api/user/getsessionkey")"
[[ "$KEY_BODY" =~ ^[A-Za-z0-9]{20}$ ]] || { echo "::error::Unexpected session key body: ${KEY_BODY}" >&2; exit 1; }
echo "PASS GET /api/user/getsessionkey returned 200"

# 4. OPTIONS CORS preflight for web and extension origins
for origin in "$WEB_ORIGIN" "$EXT_ORIGIN"; do
	HDR_FILE="${WORK_DIR}/cors_headers.txt"
	CORS_CODE="$(curl -sS -m 10 -o /dev/null -D "$HDR_FILE" -w '%{http_code}' \
		-X OPTIONS \
		-H "Origin: ${origin}" \
		-H "Access-Control-Request-Method: GET" \
		-H "Access-Control-Request-Headers: Authorization,UDAN-Realm" \
		"${BASE_URL}/api/search/all")"
	[[ "$CORS_CODE" =~ ^(200|204)$ ]] || { echo "::error::CORS preflight for ${origin} returned ${CORS_CODE}" >&2; exit 1; }
	grep -qi "^access-control-allow-origin: ${origin}" "$HDR_FILE" || { echo "::error::Missing Access-Control-Allow-Origin for ${origin}" >&2; cat "$HDR_FILE" >&2; exit 1; }
	grep -qi "^access-control-allow-headers:.*authorization" "$HDR_FILE" || { echo "::error::Missing authorization in Access-Control-Allow-Headers" >&2; cat "$HDR_FILE" >&2; exit 1; }
	grep -qi "^access-control-allow-headers:.*udan-realm" "$HDR_FILE" || { echo "::error::Missing udan-realm in Access-Control-Allow-Headers" >&2; cat "$HDR_FILE" >&2; exit 1; }
	echo "PASS OPTIONS preflight allowed for ${origin}"
done

echo "==> Container smoke test passed for ${IMAGE_REF}"
