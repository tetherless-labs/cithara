#!/usr/bin/env bash
# shellcheck source-path=SCRIPTDIR
# Wait until the Nextcloud Music test server is ready. Two levels:
#
#   wait.sh --liveness   Nextcloud has finished its unattended install and
#                        answers status.php with "installed":true. Needs no
#                        credentials, so init.sh uses it before it does
#                        anything. The first install takes about a minute
#                        (the entrypoint copies the application, installs it
#                        into MariaDB and only then starts Apache, so
#                        status.php does not answer earlier).
#   wait.sh              liveness, then the Subsonic ping of the Music app
#                        with the test user's API password (Legacy sign-in,
#                        POST form) answers HTTP 200 and status ok. Needs
#                        .secrets/nextcloud.env, written by init.sh. The
#                        generic count check against the dataset manifest is
#                        DOCKER-011.
#
# Design: docs/api/plans/DOCKER_TEST_ENVIRONMENT_DESIGN.md sections 8 and 9;
# docs/api/evidence/server-nextcloud-music.md section 2 (Legacy "p"; token
# sign-in is refused with error 41). Prints no request line and no credential:
# the ping is a POST with the credentials in the body, so nothing with a query
# string exists to be logged.
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=../../lib.sh
. "$HERE/../../lib.sh"

# shellcheck disable=SC2034 # read by lib.sh usage()
USAGE="servers/nextcloud/wait.sh [--liveness] [timeout-seconds]"
# shellcheck disable=SC2034
SUMMARY="Wait for Nextcloud: status.php says installed, then (without --liveness) the Music ping of the test user answers ok."

liveness_only=0
timeout_arg=""
for arg in "$@"; do
  case "$arg" in
    -h | --help)
      echo "Usage: $USAGE"
      echo
      echo "$SUMMARY Default timeout 600 s (or NEXTCLOUD_WAIT_TIMEOUT)."
      exit 0
      ;;
    --liveness) liveness_only=1 ;;
    -*) usage_error "unknown option: $arg" ;;
    *)
      [ -z "$timeout_arg" ] || usage_error "unexpected argument: $arg"
      timeout_arg="$arg"
      ;;
  esac
done

TIMEOUT="${timeout_arg:-${NEXTCLOUD_WAIT_TIMEOUT:-600}}"
case "$TIMEOUT" in
  '' | *[!0-9]*) usage_error "timeout must be a number of seconds" ;;
esac

select_target nextcloud
# shellcheck source=server.env
. "$HERE/server.env"

# A published port bound to 0.0.0.0 is reached through the loopback address.
HOST="$BIND_ADDRESS"
[ "$HOST" != "0.0.0.0" ] || HOST="127.0.0.1"
BASE_URL="http://${HOST}:${NEXTCLOUD_PORT}"

command -v curl >/dev/null 2>&1 || die "curl is not installed"

START="$(date +%s)"
elapsed() { echo $(($(date +%s) - START)); }

# 1. Liveness: status.php (a Nextcloud file, not the Music app) answers JSON.
#    "installed":true and "maintenance":false mean the install is finished.
alive=0
while [ "$(elapsed)" -lt "$TIMEOUT" ]; do
  body="$(curl -s --max-time 3 "${BASE_URL}${LIVENESS_PATH}" 2>/dev/null || true)"
  case "$body" in
    *'"installed":true'*'"maintenance":false'*)
      alive=1
      break
      ;;
  esac
  sleep 2
done
[ "$alive" -eq 1 ] || die "nextcloud did not report an installed server at ${LIVENESS_PATH} within ${TIMEOUT} s (is it started? up.sh nextcloud; logs.sh nextcloud)"
echo "nextcloud: installed and answering after $(elapsed) s"
[ "$liveness_only" -eq 0 ] || exit 0

# 2. The Music app answers the Subsonic ping with the test user's API password.
SECRETS_FILE="$ROOT/.secrets/nextcloud.env"
[ -f "$SECRETS_FILE" ] || die "no ${SECRETS_FILE#"$ROOT"/}: run servers/nextcloud/init.sh first (or wait.sh --liveness)"
(
  # Read the secrets in a subshell so nothing leaks into the environment.
  # shellcheck source=/dev/null
  . "$SECRETS_FILE"
  : "${USER_USER:?USER_USER missing in the secrets file}" "${USER_SECRET:?USER_SECRET missing in the secrets file}"
  WORK="$(mktemp -d)"
  trap 'rm -rf "$WORK"' EXIT
  ok=0
  while [ "$(elapsed)" -lt "$TIMEOUT" ]; do
    code="$(curl -s --max-time 10 -o "$WORK/body.json" -w '%{http_code}' \
      --data-urlencode "u=${USER_USER}" --data-urlencode "p=${USER_SECRET}" \
      --data-urlencode "c=cithara-test-wait" --data-urlencode "v=1.16.1" \
      --data-urlencode "f=json" \
      "${BASE_URL}${SUBSONIC_PATH}/rest/ping" 2>/dev/null || true)"
    if [ "$code" = "200" ] && grep -q '"status":"ok"' "$WORK/body.json" 2>/dev/null; then
      ok=1
      break
    fi
    sleep 2
  done
  [ "$ok" -eq 1 ] || die "the Music ping of the test user did not answer ok within ${TIMEOUT} s (HTTP '${code:-}'; run servers/nextcloud/init.sh)"
) || exit 1
echo "nextcloud: Music ping ok (Legacy sign-in) after $(elapsed) s"
echo "nextcloud: ready after $(elapsed) s"
