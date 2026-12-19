#!/usr/bin/env bash
# AC-4 (REM-007), process termination during a held delivery, on a test emulator: the changes made while a delivery is held
# survive a real process death, are delivered once the stall is lifted, and reach the server once.
#
#   e2e-process-kill.sh <server> <serial> [--role <ROLE>] [--no-install]
#
# Why a script: an instrumented test runs in the app's own process and cannot kill itself and continue. The check is three
# `am instrument` runs of E2E023ProcessKillTest (app/src/androidTest/.../e2e/), with the app's data kept between them
# (no reinstall in between; `connectedFullDebugAndroidTest` is not used because it uninstalls the app at its end):
#
#   1. phase step1: signs in, stalls setRating/star/unstar on the fault proxy, rates a song (delivery in flight) and likes
#      another, logs `ac4-ready-to-kill` (log tag E2e) and waits.
#   2. THIS SCRIPT: sees the marker, checks that the proxy logged the stalled setRating, and terminates the app's process the
#      AGENTS.md way, `adb shell run-as <applicationId> kill <pid>` (debug build; not force-stop).
#   3. phase step2: a new process; asserts the favorite and rating rows are in Room (the stall still in place), lifts the
#      stall, asserts the server holds the star and the rating and no row is left.
#   4. THIS SCRIPT: counts, in the fault proxy's log (endpoint names and outcomes only), the requests that reached the server:
#      exactly one `star` and one `setRating` forwarded, none `unstar` (a stalled request is logged STALL and is never
#      forwarded; the process death closes it). More than one is a duplicate request: the check fails.
#   5. phase cleanup (always, also after a failure): puts the star and the rating back, resets the app, removes the fault rules.
#
# The server must already be up and READY (tools/api-compat/up.sh, servers/<server>/init.sh, wait-ready.sh), as with
# run-e2e.sh --reuse; this script starts and stops only its own fault proxy (refuses a proxy that is already running) and
# never touches port 4533. <serial> must be a test emulator (emulator-NNNN, never emulator-5554) that allows `su` (the
# test puts in the NAT rule of faultproxy/emulator-rules.sh itself). The app's data on that emulator is cleared first
# (`pm clear`): the check needs a fresh app, like every end-to-end run. Servers: navidrome gonic lms ampache nextcloud (the
# account of ROLE, default USER, of .secrets/<server>.env; SECRETS_DIR replaces the folder).
#
# Credentials: never printed and never in an argument list of the host: the `am instrument` command is sent on the
# standard input of `adb shell`, and everything shown or saved is masked. Results: results/<date>/<server>-process-kill/
# (summary.txt, faultproxy.log, instrumentation output of each phase).
#
# Exit status: 0 passed, 1 failed, 2 usage or configuration error. Works with bash 3.2 (macOS) and Linux.
# shellcheck source-path=SCRIPTDIR
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=lib.sh
. "$HERE/lib.sh" # ROOT, die, usage_error

REPO_ROOT="$(cd "$HERE/../.." && pwd)"
SERVERS="navidrome gonic lms ampache nextcloud"
ROLES="ADMIN USER SPECIAL LIMITED"
FORBIDDEN_SERIAL="emulator-5554"
DEVELOPER_PORT="4533"
APP_ID="com.gesaracino.cithara.debug"
TEST_CLASS="com.gesaracino.cithara.e2e.E2E023ProcessKillTest"
SECRETS_DIR="${SECRETS_DIR:-$ROOT/.secrets}"
CONTROL_URL="http://127.0.0.1:4598/__fault"
FAULT_PROXY_SCRIPT="$HERE/faultproxy/faultproxy.py"
RULES_SCRIPT="$HERE/faultproxy/emulator-rules.sh"

usage() {
  sed -n '2,/^# Exit status/p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//' | head -n 50
}

SERVER="" SERIAL="" ROLE="USER" INSTALL=1
while [ "$#" -gt 0 ]; do
  case "$1" in
    -h | --help)
      usage
      exit 0
      ;;
    --role)
      [ "$#" -ge 2 ] || usage_error "--role needs a value"
      ROLE="$2"
      shift
      ;;
    --no-install) INSTALL=0 ;;
    -*) usage_error "unknown option: $1" ;;
    *)
      if [ -z "$SERVER" ]; then
        SERVER="$1"
      elif [ -z "$SERIAL" ]; then
        SERIAL="$1"
      else
        usage_error "unexpected argument: $1"
      fi
      ;;
  esac
  shift
done
[ -n "$SERVER" ] || usage_error "missing server"
[ -n "$SERIAL" ] || usage_error "missing serial"
case " $SERVERS " in *" $SERVER "*) ;; *) usage_error "unknown server: $SERVER (one of: $SERVERS)" ;; esac
case " $ROLES " in *" $ROLE "*) ;; *) usage_error "unknown role: $ROLE (one of: $ROLES)" ;; esac
[ "$SERIAL" != "$FORBIDDEN_SERIAL" ] || die "refusing $FORBIDDEN_SERIAL: it is the developer's own emulator"
case "$SERIAL" in emulator-[0-9]*) ;; *) usage_error "the serial must be a test emulator (emulator-NNNN)" ;; esac

SECRETS_FILE="$SECRETS_DIR/$SERVER.env"
[ -f "$SECRETS_FILE" ] || { echo "error: no secrets file for $SERVER in $SECRETS_DIR: run its init.sh" >&2; exit 2; }

say() { echo "[process-kill] $*"; }
FAILURES=()
fail() {
  FAILURES+=("$1")
  say "FAILED: $1"
}

# secret_value <name>: a value of the secrets file (KEY='value' lines; never printed here).
secret_value() {
  sed -n "s/^$1='\\(.*\\)'\$/\\1/p" "$SECRETS_FILE" | head -n 1
}

URL="$(secret_value CLIENT_BASE_URL)"
USER_NAME="$(secret_value "${ROLE}_USER")"
SECRET="$(secret_value "${ROLE}_SECRET")"
AUTH="$(secret_value "${ROLE}_AUTH")"
{ [ -n "$URL" ] && [ -n "$USER_NAME" ] && [ -n "$SECRET" ]; } || { echo "error: CLIENT_BASE_URL or the $ROLE account is missing in the secrets file of $SERVER" >&2; exit 2; }
case "$URL$USER_NAME$SECRET$AUTH" in *\'* | *'"'* | *' '*) echo "error: a value with a quote or a space cannot be sent safely: use another account" >&2; exit 2 ;; esac
PORT="$(printf '%s' "$URL" | sed -n 's#^[A-Za-z][A-Za-z]*://[^/:]*:\([0-9][0-9]*\).*#\1#p')"
case "$PORT" in '' | *[!0-9]*) echo "error: CLIENT_BASE_URL has no explicit port" >&2; exit 2 ;; esac
[ "$PORT" != "$DEVELOPER_PORT" ] || die "refusing port $DEVELOPER_PORT: it is the developer's own server"

if command -v adb >/dev/null 2>&1; then
  ADB="$(command -v adb)"
else
  [ -n "${ANDROID_HOME:-}" ] && [ -x "$ANDROID_HOME/platform-tools/adb" ] || { echo "error: adb is neither in the PATH nor in ANDROID_HOME/platform-tools" >&2; exit 2; }
  ADB="$ANDROID_HOME/platform-tools/adb"
fi
[ "$("$ADB" -s "$SERIAL" get-state 2>/dev/null || true)" = "device" ] || { echo "error: $SERIAL is not an attached device in state 'device'" >&2; exit 2; }
[ "$("$ADB" -s "$SERIAL" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' || true)" = "1" ] || { echo "error: $SERIAL has not finished booting" >&2; exit 2; }
command -v python3 >/dev/null 2>&1 || die "python3 is not installed: the fault proxy cannot start"
if curl -s -o /dev/null --max-time 2 "$CONTROL_URL"; then
  die "a fault proxy already answers on 127.0.0.1:4598: stop it first (this script does not touch a proxy it did not start)"
fi

adb_() { "$ADB" -s "$SERIAL" "$@"; }

OUT_DIR="$ROOT/results/$(date +%Y-%m-%d)/$SERVER-process-kill"
mkdir -p "$OUT_DIR"
PROXY_LOG="$OUT_DIR/faultproxy.log"
PROXY_PID=""
KILL_BG_PID=""
RAN_PHASES=0

# scrub: masks the account's user and secret in what is shown or saved (the values travel in the environment).
scrub() {
  U="$USER_NAME" S="$SECRET" awk 'BEGIN { u = ENVIRON["U"]; s = ENVIRON["S"] }
    { for (k = 0; k < 2; k++) { v = (k == 0) ? s : u; if (length(v) < 4) continue; while ((i = index($0, v)) > 0) $0 = substr($0, 1, i - 1) "***" substr($0, i + length(v)) } print }'
}

# instrument <phase>: runs one phase of E2E023ProcessKillTest; the command goes on the standard input of `adb shell`.
instrument() {
  local phase="$1" method="$2" extra=""
  [ -z "$AUTH" ] || extra="-e e2eAuth $AUTH"
  printf '%s\n' "am instrument -w -e class $TEST_CLASS#$method -e e2eProcessKill $phase -e serverIt $SERVER -e e2eServerUrl $URL -e e2eUser $USER_NAME -e e2eSecret $SECRET -e e2eRole $ROLE $extra $RUNNER" |
    adb_ shell | tr -d '\r' | scrub
}

stop_proxy() {
  if [ -n "$PROXY_PID" ]; then
    kill "$PROXY_PID" 2>/dev/null || true
    wait "$PROXY_PID" 2>/dev/null || true
    PROXY_PID=""
  fi
}

cleanup_all() {
  set +e
  [ -z "$KILL_BG_PID" ] || { kill "$KILL_BG_PID" 2>/dev/null; wait "$KILL_BG_PID" 2>/dev/null; }
  if [ "$RAN_PHASES" -eq 1 ] && [ -n "${RUNNER:-}" ]; then
    say "cleanup phase (stars, ratings, app state, fault rules)"
    instrument cleanup cleanUp >"$OUT_DIR/cleanup.txt" 2>&1
    grep -q '^OK (' "$OUT_DIR/cleanup.txt" || say "warning: the cleanup phase did not report OK (see cleanup.txt); check the server's star and rating of the two songs by hand"
  fi
  stop_proxy
  "$RULES_SCRIPT" "$SERIAL" rules-off >/dev/null 2>&1 || say "warning: could not take the emulator's rules out (rules-off): run it by hand"
  adb_ shell cmd connectivity airplane-mode disable >/dev/null 2>&1
  say "stopped; results in $OUT_DIR"
}
trap cleanup_all EXIT
trap 'exit 130' INT TERM

# --- the server, the proxy, the app ----------------------------------------------------------------------------------------

"$HERE/wait-ready.sh" "$SERVER" --timeout 60 || die "the server is not ready: start it (up.sh, init.sh) first"

python3 "$FAULT_PROXY_SCRIPT" --upstream "127.0.0.1:$PORT" >"$PROXY_LOG" 2>&1 &
PROXY_PID=$!
i=0
until curl -s -o /dev/null --max-time 1 "$CONTROL_URL"; do
  kill -0 "$PROXY_PID" 2>/dev/null || die "the fault proxy exited at start (a port is taken?)"
  i=$((i + 1))
  [ "$i" -lt 20 ] || die "the fault proxy did not answer on its control port within 10 s"
  sleep 0.5
done
say "fault proxy up (upstream 127.0.0.1:$PORT)"

if [ "$INSTALL" -eq 1 ]; then
  say "installing the full debug app and its test APK (./gradlew installFullDebug installFullDebugAndroidTest)"
  (cd "$REPO_ROOT" && ANDROID_SERIAL="$SERIAL" bash ./gradlew --console=plain installFullDebug installFullDebugAndroidTest) || die "the install failed"
fi
RUNNER="$(adb_ shell pm list instrumentation | tr -d '\r' | sed -n "s#^instrumentation:\\([^ ]*\\) (target=$APP_ID)\$#\\1#p" | head -n 1)"
[ -n "$RUNNER" ] || die "no instrumentation for $APP_ID on $SERIAL: install the test APK (omit --no-install)"
say "instrumentation: $RUNNER"
[ "$(adb_ shell su 0 id 2>/dev/null | grep -c 'uid=0')" -ge 1 ] || die "$SERIAL does not allow su: use an emulator image of a userdebug build"

say "clearing the app's data on $SERIAL (a fresh app is required)"
adb_ shell pm clear "$APP_ID" >/dev/null
adb_ logcat -c
RAN_PHASES=1

# --- phase 1: changes under a held delivery, then the kill ------------------------------------------------------------------

say "phase step1: changes made while the delivery is held"
instrument step1 step1MakeTheChangesWhileTheDeliveryIsHeldThenWaitForTheKill >"$OUT_DIR/step1.txt" 2>&1 &
KILL_BG_PID=$!
ready=0
i=0
while [ "$i" -lt 240 ]; do
  if [ "$(adb_ logcat -d -s E2e:I 2>/dev/null | grep -c 'ac4-ready-to-kill')" -ge 1 ]; then
    ready=1
    break
  fi
  kill -0 "$KILL_BG_PID" 2>/dev/null || break
  sleep 1
  i=$((i + 1))
done
if [ "$ready" -ne 1 ]; then
  wait "$KILL_BG_PID" 2>/dev/null || true
  KILL_BG_PID=""
  fail "phase step1 never reached the kill point (see step1.txt)"
  tail -n 20 "$OUT_DIR/step1.txt" 2>/dev/null | sed 's/^/[process-kill]   /' || true
else
  STALLED_BEFORE="$(grep -c ' setRating STALL' "$PROXY_LOG" || true)"
  [ "${STALLED_BEFORE:-0}" -ge 1 ] || fail "the fault proxy logged no stalled setRating before the kill: the delivery was not held"
  PID="$(adb_ shell pidof "$APP_ID" | tr -d '\r' | awk '{ print $1 }')"
  [ -n "$PID" ] || fail "no process of $APP_ID to terminate"
  if [ -n "$PID" ]; then
    say "terminating pid $PID with run-as kill (stalled setRating requests logged so far: ${STALLED_BEFORE:-0})"
    adb_ shell run-as "$APP_ID" kill "$PID" || fail "run-as kill failed (is the app a debug build?)"
    i=0
    while kill -0 "$KILL_BG_PID" 2>/dev/null && [ "$i" -lt 30 ]; do
      sleep 1
      i=$((i + 1))
    done
    if kill -0 "$KILL_BG_PID" 2>/dev/null; then
      fail "the instrumentation run of step1 did not end after the kill"
    fi
    wait "$KILL_BG_PID" 2>/dev/null || true
    KILL_BG_PID=""
    NOW="$(adb_ shell pidof "$APP_ID" | tr -d '\r' | awk '{ print $1 }')"
    if [ "$NOW" = "$PID" ]; then fail "the process $PID is still alive after the kill"; fi
  fi
fi

# --- phase 2: the restart -------------------------------------------------------------------------------------------------

if [ "${#FAILURES[@]}" -eq 0 ]; then
  say "phase step2: restart, rows in Room, stall lifted, delivery"
  instrument step2 step2AfterTheRestartTheChangesAreInRoomAndAreDeliveredOnce >"$OUT_DIR/step2.txt" 2>&1 || true
  grep -q '^OK (' "$OUT_DIR/step2.txt" || fail "phase step2 did not report OK (see step2.txt)"
  [ "$(adb_ logcat -d -s E2e:I 2>/dev/null | grep -c 'ac4-delivered')" -ge 1 ] || fail "phase step2 did not reach ac4-delivered (a skip or a failure; see step2.txt)"
  tail -n 15 "$OUT_DIR/step2.txt" | sed 's/^/[process-kill]   /'
fi

# --- the count -------------------------------------------------------------------------------------------------------------

if [ "${#FAILURES[@]}" -eq 0 ]; then
  count() { grep -Ec "$1" "$PROXY_LOG" || true; }
  STAR_FWD="$(count ' star [0-9]{3} ')"
  RATE_FWD="$(count ' setRating [0-9]{3} ')"
  UNSTAR_FWD="$(count ' unstar [0-9]{3} ')"
  STAR_STALL="$(count ' star STALL')"
  RATE_STALL="$(count ' setRating STALL')"
  {
    echo "forwarded to the server: star $STAR_FWD, setRating $RATE_FWD, unstar $UNSTAR_FWD (expected 1, 1, 0)"
    echo "stalled and never forwarded: star $STAR_STALL, setRating $RATE_STALL (setRating at least 1)"
  } | tee "$OUT_DIR/summary.txt"
  [ "$STAR_FWD" -eq 1 ] || fail "star reached the server $STAR_FWD times (expected exactly once)"
  [ "$RATE_FWD" -eq 1 ] || fail "setRating reached the server $RATE_FWD times (expected exactly once)"
  [ "$UNSTAR_FWD" -eq 0 ] || fail "unstar reached the server $UNSTAR_FWD times (expected never)"
fi

if [ "${#FAILURES[@]}" -eq 0 ]; then
  say "PASSED: the changes survived the process death, were delivered once the stall was lifted and reached the server once"
  exit 0
fi
say "FAILED: ${FAILURES[*]}"
exit 1
