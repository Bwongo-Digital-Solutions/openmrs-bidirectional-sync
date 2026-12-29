#!/usr/bin/env bash
set -Eeuo pipefail
ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

# .env is a shell-compatible file in this project. Keep generated secrets shell-safe.
if [[ -f .env ]]; then set -a; # shellcheck disable=SC1091
  source .env
  set +a
fi
BASE_URL="${SYNC_BASE_URL:-http://127.0.0.1:${SERVER_PORT:-8090}}"
BASE_URL="${BASE_URL%/}"
COMPOSE=(docker compose)
CURL=(curl --silent --show-error --fail-with-body)
AUTH=()
if [[ -n "${SYNC_ADMIN_TOKEN:-}" ]]; then AUTH=(-H "Authorization: Bearer ${SYNC_ADMIN_TOKEN}"); fi

usage() {
cat <<'EOF'
OpenMRS Bidirectional Sync - site operations

Usage: scripts/sync.sh COMMAND

Container lifecycle:
  start | up        Build and start the engine and its dedicated MySQL database
  stop              Stop containers without deleting data
  down              Remove containers/network (persistent DB volume is retained)
  restart           Restart all Compose services
  rebuild           Rebuild image and recreate services
  status            Show container status and local API health
  logs [SERVICE]    Follow logs (default: sync-agent)
  health            Check local actuator health
  dashboard         Print the local dashboard URL

Authenticated operations (set SYNC_ADMIN_TOKEN in .env):
  site              Show local site identity
  peers             List registered peers (tokens are never returned)
  connect           Register/update a peer; requires PEER_SITE_ID, PEER_BASE_URL,
                    PEER_SHARED_TOKEN in environment
  peer-status       Check remote peer health endpoints
  metrics           Show synchronization counters
  inbox             Show latest inbox events
  conflicts         Show open conflicts
  replay EVENT_ID   Replay a DEAD inbound inbox event\n  replay-delivery EVENT_ID PEER_SITE_ID  Replay a DEAD outbound delivery
  connector-add     Register connector; requires CONNECTOR_ID, CONNECTOR_TYPE,
                    CONNECTOR_NAME. Save the returned token once.

Environment overrides:
  SYNC_BASE_URL=http://127.0.0.1:8090
  SYNC_ADMIN_TOKEN=... (normally loaded from .env)
EOF
}
require_auth(){ if [[ -z "${SYNC_ADMIN_TOKEN:-}" ]]; then echo "SYNC_ADMIN_TOKEN is not set. Add it to .env or export it." >&2; exit 2; fi; }
api_get(){ require_auth; "${CURL[@]}" "${AUTH[@]}" "$BASE_URL$1"; echo; }

cmd="${1:-help}"; shift || true
case "$cmd" in
  start|up) "${COMPOSE[@]}" up -d --build ;;
  stop) "${COMPOSE[@]}" stop ;;
  down) "${COMPOSE[@]}" down ;;
  restart) "${COMPOSE[@]}" restart ;;
  rebuild) "${COMPOSE[@]}" up -d --build --force-recreate ;;
  status)
    "${COMPOSE[@]}" ps
    if curl -fsS "$BASE_URL/actuator/health" >/dev/null; then echo "API: HEALTHY ($BASE_URL)"; else echo "API: UNAVAILABLE ($BASE_URL)"; exit 1; fi
    ;;
  logs) "${COMPOSE[@]}" logs -f --tail=200 "${1:-sync-agent}" ;;
  health) "${CURL[@]}" "$BASE_URL/actuator/health"; echo ;;
  dashboard) echo "Open: $BASE_URL/";;
  site) api_get /api/v1/site ;;
  peers) api_get /api/v1/peers ;;
  peer-status) api_get /api/v1/ops/status ;;
  metrics) api_get /api/v1/metrics/summary ;;
  inbox) api_get '/api/v1/inbox?limit=100' ;;
  conflicts) api_get /api/v1/conflicts ;;
  connect)
    require_auth
    : "${PEER_SITE_ID:?Set PEER_SITE_ID}"
    : "${PEER_BASE_URL:?Set PEER_BASE_URL}"
    : "${PEER_SHARED_TOKEN:?Set PEER_SHARED_TOKEN (at least 32 characters)}"
    if ! command -v jq >/dev/null 2>&1; then echo "jq is required for safe JSON encoding." >&2; exit 2; fi
    body="$(jq -n --arg siteId "$PEER_SITE_ID" --arg baseUrl "$PEER_BASE_URL" --arg sharedToken "$PEER_SHARED_TOKEN" '{siteId:$siteId,baseUrl:$baseUrl,sharedToken:$sharedToken,enabled:true}')"
    "${CURL[@]}" -X POST "$BASE_URL/api/v1/peers" "${AUTH[@]}" -H 'Content-Type: application/json' -d "$body" -o /dev/null -w 'Peer registration HTTP %{http_code}\n'
    ;;
  replay)
    require_auth; : "${1:?Usage: sync.sh replay EVENT_ID}"
    "${CURL[@]}" -X POST "$BASE_URL/api/v1/inbox/$1/replay" "${AUTH[@]}"; echo ;;
  replay-delivery)
    require_auth; : "${1:?Usage: sync.sh replay-delivery EVENT_ID PEER_SITE_ID}"
    : "${2:?Usage: sync.sh replay-delivery EVENT_ID PEER_SITE_ID}"
    "${CURL[@]}" -X POST "$BASE_URL/api/v1/outbox/$1/deliveries/$2/replay" "${AUTH[@]}"; echo ;;
  connector-add)
    require_auth
    : "${CONNECTOR_ID:?Set CONNECTOR_ID}"
    : "${CONNECTOR_TYPE:?Set CONNECTOR_TYPE}"
    : "${CONNECTOR_NAME:?Set CONNECTOR_NAME}"
    if ! command -v jq >/dev/null 2>&1; then echo "jq is required for safe JSON encoding." >&2; exit 2; fi
    body="$(jq -n --arg connectorId "$CONNECTOR_ID" --arg connectorType "$CONNECTOR_TYPE" --arg displayName "$CONNECTOR_NAME" '{connectorId:$connectorId,connectorType:$connectorType,displayName:$displayName}')"
    "${CURL[@]}" -X POST "$BASE_URL/api/v1/connectors" "${AUTH[@]}" -H 'Content-Type: application/json' -d "$body"; echo ;;
  help|-h|--help) usage ;;
  *) usage >&2; exit 2 ;;
esac
