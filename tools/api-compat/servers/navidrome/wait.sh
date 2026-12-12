#!/usr/bin/env bash
# Wait until Navidrome answers its liveness check (DOCKER-004). The generic
# readiness check (sign-in and counts) is wait-ready.sh of DOCKER-011.
# Order: up.sh navidrome, wait.sh, init.sh (servers/README.md).
# Usage: wait.sh [timeout-seconds]   (default NAVIDROME_WAIT_TIMEOUT or 120)
# Exit 0 when ready, 1 on timeout. Safe to run twice. Prints no credentials
# and no request line.
# shellcheck source-path=SCRIPTDIR
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=../../lib.sh
. "$HERE/../../lib.sh"
# shellcheck disable=SC2034 # read by load_env in lib.sh
TARGETS=(navidrome)
load_env # .env (or .env.example) and versions.env: BIND_ADDRESS, NAVIDROME_PORT
# shellcheck source=server.env
. "$HERE/server.env"

TIMEOUT="${1:-${NAVIDROME_WAIT_TIMEOUT:-120}}"
case "$TIMEOUT" in
  '' | *[!0-9]*) die "timeout must be a number of seconds" ;;
esac
command -v curl >/dev/null 2>&1 || die "curl is not installed"

# Host side address of the published port (0.0.0.0 and :: are not addresses
# to connect to).
host="${BIND_ADDRESS:-127.0.0.1}"
case "$host" in
  0.0.0.0 | "::" | "[::]" | "") host="127.0.0.1" ;;
esac
BASE_URL="http://$host:${NAVIDROME_PORT}${NAVIDROME_BASE_PATH}"

start="$(date +%s)"
while :; do
  # GET /ping answers 200 "pong" once the HTTP server is up, with or without
  # users (server/server.go:177). No query string is sent.
  code="$(curl -s -o /dev/null -w '%{http_code}' --max-time 3 \
    "$BASE_URL$NAVIDROME_LIVENESS_PATH" 2>/dev/null || true)"
  if [ "$code" = "200" ]; then
    echo "navidrome ready (liveness HTTP 200) after $(($(date +%s) - start)) s"
    exit 0
  fi
  if [ $(($(date +%s) - start)) -ge "$TIMEOUT" ]; then
    die "navidrome did not answer its liveness check within ${TIMEOUT} s (last HTTP status: ${code:-none}); see: tools/api-compat/logs.sh navidrome"
  fi
  sleep 1
done
