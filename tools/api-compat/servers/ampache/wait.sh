#!/usr/bin/env bash
# shellcheck source-path=SCRIPTDIR
# Wait until the Ampache container is ready for init.sh: Apache answers the
# Subsonic route through its rewrite rules, and the database inside the
# container accepts connections. Needs no credentials, so it works before
# init.sh. It does not wait for a scan (init.sh runs it); the generic count
# check against the dataset manifest is wait-ready.sh of DOCKER-011.
# Design: docs/api/plans/DOCKER_TEST_ENVIRONMENT_DESIGN.md sections 8 and 9.
# Prints no request line with a query string and no credential.
#
# The first start of an empty data folder installs MariaDB and Ampache before
# Apache starts (image scripts run.sh and install.sh): about 15 to 30 s here,
# the slowest server of the environment. Default timeout 300 s.
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=../../lib.sh
. "$HERE/../../lib.sh"

# shellcheck disable=SC2034 # read by lib.sh usage()
USAGE="servers/ampache/wait.sh [timeout-seconds]"
# shellcheck disable=SC2034
SUMMARY="Wait for Ampache: GET /rest/ping answers and the database accepts connections."

case "${1:-}" in
  -h | --help)
    echo "Usage: $USAGE"
    echo
    echo "$SUMMARY Default timeout 300 s (or AMPACHE_WAIT_TIMEOUT)."
    exit 0
    ;;
esac
[ "$#" -le 1 ] || usage_error "unexpected argument: $2"

TIMEOUT="${1:-${AMPACHE_WAIT_TIMEOUT:-300}}"
case "$TIMEOUT" in
  '' | *[!0-9]*) usage_error "timeout must be a number of seconds" ;;
esac

select_target ampache
# shellcheck source=server.env
. "$HERE/server.env"

# A published port bound to 0.0.0.0 is reached through the loopback address.
HOST="$BIND_ADDRESS"
[ "$HOST" != "0.0.0.0" ] || HOST="127.0.0.1"
BASE_URL="http://${HOST}:${AMPACHE_PORT}${BASE_PATH}"

command -v curl >/dev/null 2>&1 || die "curl is not installed"

START="$(date +%s)"
elapsed() { echo $(($(date +%s) - START)); }

# Stage 1, liveness (server.env LIVENESS_PATH): HTTP 200 and a Subsonic body.
# No query string is sent; the answer is the XML error 10 "Required parameter
# is missing", which only the Subsonic handler behind the rewrite rule can give.
# The curl output goes to a variable: nothing is printed.
alive=0
code="none"
while :; do
  body="$(curl -s --max-time 5 -w '\n%{http_code}' "${BASE_URL}${LIVENESS_PATH}" 2>/dev/null || true)"
  code="${body##*$'\n'}"
  if [ "$code" = "200" ] && printf '%s' "$body" | grep -q '<subsonic-response'; then
    alive=1
    break
  fi
  if [ "$(elapsed)" -ge "$TIMEOUT" ]; then
    break
  fi
  sleep 1
done
[ "$alive" -eq 1 ] ||
  die "ampache did not answer ${LIVENESS_PATH} within ${TIMEOUT} s (last HTTP status: ${code:-none}); see: tools/api-compat/logs.sh ampache"
echo "ampache: ${LIVENESS_PATH} answers (HTTP 200, Subsonic body) after $(elapsed) s"

# Stage 2, the database inside the container: MariaDB starts under supervisord
# next to Apache, and the Ampache tables exist once the installer finished.
# root has no password and only the local socket (create_mysql_admin_user.sh
# of the image). Query: the installed preferences table has rows.
while :; do
  rows="$(run_compose exec -T ampache mysql -uroot -N -B ampache -e 'SELECT COUNT(*) FROM preference' 2>/dev/null || true)"
  case "$rows" in
    '' | *[!0-9]* | 0) ;;
    *)
      echo "ampache ready (database answers, ${rows} preferences) after $(elapsed) s"
      exit 0
      ;;
  esac
  if [ "$(elapsed)" -ge "$TIMEOUT" ]; then
    die "ampache's database did not answer within ${TIMEOUT} s; see: tools/api-compat/logs.sh ampache"
  fi
  sleep 1
done
