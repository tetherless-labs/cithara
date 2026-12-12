#!/usr/bin/env bash
# shellcheck source-path=SCRIPTDIR
# Wait until the Gonic container answers its liveness check and the initial
# scan has finished. Needs no credentials, so it works before init.sh.
# Design: docs/api/plans/DOCKER_TEST_ENVIRONMENT_DESIGN.md sections 8 and 9.
# The generic count check against the dataset manifest is DOCKER-011.
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=../../lib.sh
. "$HERE/../../lib.sh"

# shellcheck disable=SC2034 # read by lib.sh usage()
USAGE="servers/gonic/wait.sh [timeout-seconds]"
# shellcheck disable=SC2034
SUMMARY="Wait for Gonic: GET /ping answers ok, then the scan at start has finished."

case "${1:-}" in
  -h | --help)
    echo "Usage: $USAGE"
    echo
    echo "$SUMMARY Default timeout 120 s (or GONIC_WAIT_TIMEOUT)."
    exit 0
    ;;
esac
[ "$#" -le 1 ] || usage_error "unexpected argument: $2"

TIMEOUT="${1:-${GONIC_WAIT_TIMEOUT:-120}}"
case "$TIMEOUT" in
  '' | *[!0-9]*) usage_error "timeout must be a number of seconds" ;;
esac

select_target gonic
# shellcheck source=server.env
. "$HERE/server.env"

# A published port bound to 0.0.0.0 is reached through the loopback address.
HOST="$BIND_ADDRESS"
[ "$HOST" != "0.0.0.0" ] || HOST="127.0.0.1"
BASE_URL="http://${HOST}:${GONIC_PORT}"

START="$(date +%s)"
elapsed() { echo $(($(date +%s) - START)); }

# 1. Liveness: the body is exactly "ok" (cmd/gonic/gonic.go:301).
alive=0
while [ "$(elapsed)" -lt "$TIMEOUT" ]; do
  body="$(curl -s --max-time 3 "${BASE_URL}${LIVENESS_PATH}" 2>/dev/null || true)"
  if [ "$body" = "ok" ]; then
    alive=1
    break
  fi
  sleep 1
done
[ "$alive" -eq 1 ] || die "gonic did not answer ${LIVENESS_PATH} within ${TIMEOUT} s (is it started? up.sh gonic)"
echo "gonic: liveness ok after $(elapsed) s"

# 2. The scan at start (GONIC_SCAN_AT_START_ENABLED) logs "finished scan in ...".
# The log has no request lines: GONIC_HTTP_LOG is off in compose.yaml.
scan_line=""
while [ "$(elapsed)" -lt "$TIMEOUT" ]; do
  scan_line="$(run_compose logs --no-color --no-log-prefix gonic 2>/dev/null | grep 'finished scan in' | tail -n 1 || true)"
  [ -z "$scan_line" ] || break
  sleep 1
done
[ -n "$scan_line" ] || die "gonic did not finish its first scan within ${TIMEOUT} s (docker compose logs: logs.sh gonic)"
echo "gonic: ${scan_line#* * }"
# Observed on v0.23.0 with a bind mount: on a fresh database the scan at start
# sometimes runs before the migrations are visible and ends "(N err)" with no
# or fewer tracks. The server works afterwards; init.sh starts a scan itself.
case "$scan_line" in
  *"(0 err)"*) ;;
  *) echo "gonic: warning: the scan at start reported errors; init.sh runs a new scan" >&2 ;;
esac
echo "gonic: ready after $(elapsed) s"
