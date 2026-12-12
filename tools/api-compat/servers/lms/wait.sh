#!/usr/bin/env bash
# shellcheck source-path=SCRIPTDIR
# Wait until the LMS container answers its liveness check. Needs no
# credentials, so it works before init.sh. It does not wait for a scan: LMS
# scans only when init.sh asks (design section 8, "Initialisation"); the
# generic count check against the dataset manifest is DOCKER-011.
# Design: docs/api/plans/DOCKER_TEST_ENVIRONMENT_DESIGN.md sections 8 and 9.
# Prints no request line and no credential.
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=../../lib.sh
. "$HERE/../../lib.sh"

# shellcheck disable=SC2034 # read by lib.sh usage()
USAGE="servers/lms/wait.sh [timeout-seconds]"
# shellcheck disable=SC2034
SUMMARY="Wait for LMS: the unauthenticated getOpenSubsonicExtensions answers status ok."

case "${1:-}" in
  -h | --help)
    echo "Usage: $USAGE"
    echo
    echo "$SUMMARY Default timeout 120 s (or LMS_WAIT_TIMEOUT)."
    exit 0
    ;;
esac
[ "$#" -le 1 ] || usage_error "unexpected argument: $2"

TIMEOUT="${1:-${LMS_WAIT_TIMEOUT:-120}}"
case "$TIMEOUT" in
  '' | *[!0-9]*) usage_error "timeout must be a number of seconds" ;;
esac

select_target lms
# shellcheck source=server.env
. "$HERE/server.env"

# A published port bound to 0.0.0.0 is reached through the loopback address.
HOST="$BIND_ADDRESS"
[ "$HOST" != "0.0.0.0" ] || HOST="127.0.0.1"
BASE_URL="http://${HOST}:${LMS_PORT}"

command -v curl >/dev/null 2>&1 || die "curl is not installed"

START="$(date +%s)"
elapsed() { echo $(($(date +%s) - START)); }

# Liveness (design section 8): HTTP 200 and Subsonic status ok, JSON.
alive=0
while [ "$(elapsed)" -lt "$TIMEOUT" ]; do
  body="$(curl -s --max-time 3 "${BASE_URL}${LIVENESS_PATH}?${LIVENESS_QUERY}" 2>/dev/null || true)"
  case "$body" in
    *'"status":"ok"'*)
      alive=1
      break
      ;;
  esac
  sleep 1
done
[ "$alive" -eq 1 ] || die "lms did not answer its liveness check within ${TIMEOUT} s (is it started? up.sh lms)"
echo "lms: ready after $(elapsed) s"
