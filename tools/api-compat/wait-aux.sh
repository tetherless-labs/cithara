#!/usr/bin/env bash
# shellcheck source-path=SCRIPTDIR
# Wait until the auxiliary services of aux/ (podcast feed and radio stream) are
# ready for the integration suites (INT-1). Needs no credentials. Run it after
# up.sh aux; run-integration.sh does so before it starts Gradle.
#
#   wait-aux.sh [--timeout <seconds>]
#
# Ready means all three of:
#   1. feed-prep, the one-shot that cuts the episodes and renders feed.xml,
#      has exited with status 0 (a non-zero exit fails at once, no waiting);
#   2. the feed answers feed.xml on the host port (HTTP 200, an <rss> body);
#   3. the radio stream answers on the host port (HTTP 200, an ogg content
#      type: what INTEG026Suite.theLocalRadioStreamAnswersAudio checks; the
#      source takes a few seconds to connect to Icecast, before that the mount
#      answers 404).
# The addresses are built from BIND_ADDRESS, FEED_PORT and RADIO_PORT of .env
# (or .env.example), as the compose files read them; 0.0.0.0 is reached through
# 127.0.0.1. Servers reach the feed inside the Docker network as
# http://feed/feed.xml; the host check proves the same nginx answers.
#
# Polls every 2 s. Default timeout 60 s (or WAIT_AUX_TIMEOUT). On failure it
# says which part is not ready; the container logs are in the results folder of
# run-integration.sh (aux/), or: logs.sh aux.
#
# Exit status: 0 ready, 1 not ready, 2 usage or configuration error.
# Works with bash 3.2 (macOS) and Linux. Needs curl and docker.
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=lib.sh
. "$HERE/lib.sh"

# shellcheck disable=SC2034 # read by lib.sh usage()
USAGE="wait-aux.sh [--timeout <seconds>]"
# shellcheck disable=SC2034
SUMMARY="Wait until the podcast feed and the radio stream of aux/ answer on their host ports."

TIMEOUT="${WAIT_AUX_TIMEOUT:-60}"
while [ "$#" -gt 0 ]; do
  case "$1" in
    -h | --help)
      echo "Usage: $USAGE"
      echo
      echo "$SUMMARY Default timeout 60 s (or WAIT_AUX_TIMEOUT)."
      echo "Exit status: 0 ready, 1 not ready, 2 usage or configuration error."
      exit 0
      ;;
    --timeout)
      [ "$#" -ge 2 ] || usage_error "--timeout needs a number of seconds"
      TIMEOUT="$2"
      shift 2
      ;;
    --timeout=*)
      TIMEOUT="${1#--timeout=}"
      shift
      ;;
    *) usage_error "unexpected argument: $1" ;;
  esac
done
case "$TIMEOUT" in
  '' | *[!0-9]*) usage_error "the timeout must be a whole number of seconds" ;;
esac

command -v curl >/dev/null 2>&1 || {
  echo "error: curl is not installed" >&2
  exit 2
}
command -v docker >/dev/null 2>&1 || {
  echo "error: docker is not installed or not in PATH" >&2
  exit 2
}

select_target aux # TARGETS, COMPOSE_ARGS, and .env: BIND_ADDRESS, FEED_PORT, RADIO_PORT

HOST="${BIND_ADDRESS:-127.0.0.1}"
[ "$HOST" != "0.0.0.0" ] || HOST="127.0.0.1"
FEED_URL="http://${HOST}:${FEED_PORT:?FEED_PORT is not set in .env}/feed.xml"
RADIO_URL="http://${HOST}:${RADIO_PORT:?RADIO_PORT is not set in .env}/test.ogg"

START="$SECONDS"
elapsed() { echo $((SECONDS - START)); }

# Each check sets its own state text and returns 0 when that part is ready.
PREP_STATE="" FEED_STATE="" RADIO_STATE=""

# feed-prep: exited with 0. Returns 2 when it failed for good (no point waiting).
check_prep() {
  local id state
  id="$(run_compose ps -a -q feed-prep 2>/dev/null | head -n 1 || true)"
  if [ -z "$id" ]; then
    PREP_STATE="feed-prep: no container (was up.sh aux run?)"
    return 1
  fi
  state="$(docker inspect --format '{{.State.Status}} {{.State.ExitCode}}' "$id" 2>/dev/null || true)"
  case "$state" in
    "exited 0") PREP_STATE="feed-prep: done" ;;
    exited\ *)
      PREP_STATE="feed-prep: failed (exit ${state#exited })"
      return 2
      ;;
    "")
      PREP_STATE="feed-prep: cannot inspect the container"
      return 1
      ;;
    *)
      PREP_STATE="feed-prep: still running"
      return 1
      ;;
  esac
}

# feed.xml: HTTP 200 and an RSS body.
check_feed() {
  local body
  if ! body="$(curl -sS --max-time 5 "$FEED_URL" 2>&1)"; then
    FEED_STATE="feed: not answering on ${HOST}:${FEED_PORT}"
    return 1
  fi
  case "$body" in
    *"<rss"*) FEED_STATE="feed: ok" ;;
    *)
      FEED_STATE="feed: answered, but not an RSS feed"
      return 1
      ;;
  esac
}

# The stream never ends: curl stops after 3 s (exit 28, expected) and -w
# reports what the first bytes said.
check_radio() {
  local answer code type
  answer="$(curl -s -o /dev/null --max-time 3 -w '%{http_code} %{content_type}' "$RADIO_URL" 2>/dev/null || true)"
  code="${answer%% *}"
  type="${answer#* }"
  case "$code:$type" in
    200:*ogg*) RADIO_STATE="radio: ok" ;;
    200:*)
      RADIO_STATE="radio: answered 200 with content type '${type}', not ogg"
      return 1
      ;;
    000:* | :*)
      RADIO_STATE="radio: not answering on ${HOST}:${RADIO_PORT}"
      return 1
      ;;
    *)
      RADIO_STATE="radio: HTTP ${code} (the source has not connected to the mount yet)"
      return 1
      ;;
  esac
}

ready=0
failed_for_good=0
while :; do
  prep_status=0
  check_prep || prep_status=$?
  if [ "$prep_status" -eq 2 ]; then
    failed_for_good=1
    break
  fi
  feed_status=0
  radio_status=0
  check_feed || feed_status=$?
  check_radio || radio_status=$?
  if [ "$prep_status" -eq 0 ] && [ "$feed_status" -eq 0 ] && [ "$radio_status" -eq 0 ]; then
    ready=1
    break
  fi
  [ "$(elapsed)" -lt "$TIMEOUT" ] || break
  sleep 2
done

if [ "$ready" -eq 1 ]; then
  echo "aux: ready after $(elapsed) s (${PREP_STATE}; ${FEED_STATE}; ${RADIO_STATE})"
  exit 0
fi

if [ "$failed_for_good" -eq 1 ]; then
  echo "aux: not ready: ${PREP_STATE}. The feed cannot be served (is the dataset generated, and the generator image built? dataset/generate.sh). Log: logs.sh aux" >&2
else
  echo "aux: not ready after ${TIMEOUT} s: ${PREP_STATE}; ${FEED_STATE}; ${RADIO_STATE}. Logs: logs.sh aux" >&2
fi
exit 1
