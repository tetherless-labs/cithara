#!/usr/bin/env bash
# AC-4 (REM-007), process termination during a held delivery, on a test emulator: the changes made while a delivery is held
# survive a real process death, are delivered once the stall is lifted, and reach the server once.
#
#   e2e-process-kill.sh <server> <serial> [--role <ROLE>] [--no-install] [--scenario delivery|resume] [--other-role <ROLE>]
#
# Two scenarios: `delivery` (the default, below) and `resume`.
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
# Scenario `resume` (E2E024ResumeProcessEndTest): the process ends between the two steps that save a resume position (the
# preferences, then the outbox entry). Two server entries are saved, the second for the account of --other-role (default
# ADMIN). The test holds a write transaction on the app's database, so that the production save stops after its first step,
# and waits; this script reads the stored preferences and the database from outside, terminates the process, starts the
# app NORMALLY (the launcher activity, no test code), and reads the entry that the start creates (its delivery is delayed
# on the fault proxy, so that it can be read), the server's bookmark, and the createBookmark requests in the proxy's log:
# exactly one after the start, none more after further starts. A last run recreates only the playback service, in the same
# process, as the contrast. Results: results/<date>/<server>-resume-kill/.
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

SERVER="" SERIAL="" ROLE="USER" INSTALL=1 SCENARIO="delivery" OTHER_ROLE="ADMIN"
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
    --scenario)
      [ "$#" -ge 2 ] || usage_error "--scenario needs a value"
      SCENARIO="$2"
      shift
      ;;
    --other-role)
      [ "$#" -ge 2 ] || usage_error "--other-role needs a value"
      OTHER_ROLE="$2"
      shift
      ;;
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
case "$SCENARIO" in delivery | resume) ;; *) usage_error "unknown scenario: $SCENARIO (delivery or resume)" ;; esac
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
OTHER_USER="" OTHER_SECRET=""
if [ "$SCENARIO" = "resume" ]; then
  case " $ROLES " in *" $OTHER_ROLE "*) ;; *) usage_error "unknown role: $OTHER_ROLE (one of: $ROLES)" ;; esac
  [ "$OTHER_ROLE" != "$ROLE" ] || usage_error "--other-role must name another account than --role"
  TEST_CLASS="com.gesaracino.cithara.e2e.E2E024ResumeProcessEndTest"
  OTHER_USER="$(secret_value "${OTHER_ROLE}_USER")"
  OTHER_SECRET="$(secret_value "${OTHER_ROLE}_SECRET")"
  { [ -n "$OTHER_USER" ] && [ -n "$OTHER_SECRET" ]; } || { echo "error: the $OTHER_ROLE account is missing in the secrets file of $SERVER" >&2; exit 2; }
  case "$OTHER_USER$OTHER_SECRET" in *\'* | *'"'* | *' '*) echo "error: a value with a quote or a space cannot be sent safely: use another account" >&2; exit 2 ;; esac
fi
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
[ "$SCENARIO" = "delivery" ] || OUT_DIR="$ROOT/results/$(date +%Y-%m-%d)/$SERVER-resume-kill"
mkdir -p "$OUT_DIR"
PROXY_LOG="$OUT_DIR/faultproxy.log"
PROXY_PID=""
KILL_BG_PID=""
RAN_PHASES=0

# scrub: masks the account's user and secret in what is shown or saved (the values travel in the environment).
scrub() {
  U="$USER_NAME" S="$SECRET" U2="$OTHER_USER" S2="$OTHER_SECRET" awk 'BEGIN { n = split("S S2 U U2", names, " ") }
    { for (k = 1; k <= n; k++) { v = ENVIRON[names[k]]; if (length(v) < 4) continue; while ((i = index($0, v)) > 0) $0 = substr($0, 1, i - 1) "***" substr($0, i + length(v)) } print }'
}

# instrument <phase>: runs one phase of the scenario's test class; the command goes on the standard input of `adb shell`.
instrument() {
  local phase="$1" method="$2" extra=""
  [ -z "$AUTH" ] || extra="-e e2eAuth $AUTH"
  local opt_in="e2eProcessKill"
  if [ "$SCENARIO" = "resume" ]; then
    opt_in="e2eResumeKill"
    extra="$extra -e e2eOtherUser $OTHER_USER -e e2eOtherSecret $OTHER_SECRET"
  fi
  printf '%s\n' "am instrument -w -e class $TEST_CLASS#$method -e $opt_in $phase -e serverIt $SERVER -e e2eServerUrl $URL -e e2eUser $USER_NAME -e e2eSecret $SECRET -e e2eRole $ROLE $extra $RUNNER" |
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

# --- scenario `resume`: the process ends between the two steps of saving a resume position ---------------------------------

resume_scenario() {
  local db="databases/tempo_db" state a_id b_id song pid new_pid mark i rows out

  # device <command>: run on the device (on the standard input of `adb shell`), without carriage returns.
  device() { printf '%s\n' "$1" | adb_ shell | tr -d '\r'; }
  app_pid() { device "pidof $APP_ID" | awk '{ print $1 }'; }
  # entries: the bookmark rows of the outbox, read by a separate connection (sqlite3 in the app's sandbox), one line per row
  # as "<entry> <kind> <position>". One statement with the count of the server rows as its first row: a read that failed, or
  # that found no database, answers UNREADABLE and never "no rows".
  entries() {
    local out
    out="$(device "run-as $APP_ID sqlite3 $db \"SELECT 'servers=' || COUNT(*) FROM server UNION ALL SELECT CASE server_id WHEN '$a_id' THEN 'A' WHEN '$b_id' THEN 'B' ELSE 'other' END || ' ' || kind || ' ' || json_extract(payload, '\\\$.position') FROM outbox_entry WHERE kind LIKE 'bookmark%';\" 2>&1")"
    case "$out" in *rror*) echo "UNREADABLE"; return 0 ;; esac
    [ "$(printf '%s\n' "$out" | head -n 1)" = "servers=2" ] || { echo "UNREADABLE"; return 0; }
    printf '%s\n' "$out" | sed 1d
  }
  # preferences: the resume points in the stored preferences file, as "<entry> position=<n> pending=<bool>", one per entry.
  # The file also holds the sign-in: it goes straight into the filter and is never shown or saved.
  preferences() {
    device "run-as $APP_ID cat shared_prefs/${APP_ID}_preferences.xml" | A="$a_id" B="$b_id" python3 -I -c '
import json, os, sys, xml.etree.ElementTree as ET
root = ET.fromstring(sys.stdin.read())
text = next((e.text for e in root.findall("string") if e.get("name") == "resume_points"), None)
points = json.loads(text) if text else {}
names = {os.environ["A"]: "A", os.environ["B"]: "B"}
for line in sorted("%s position=%d pending=%s" % (names.get(p.get("serverId"), "other"), p["position"], str(p.get("pending")).lower()) for p in points.values()):
    print(line)'
  }
  # server_bookmark <user variable>: the server's saved position of the song for that account, or "none". Read from the host,
  # straight from the server (not through the proxy, so it does not enter the request count).
  server_bookmark() {
    local user="$1" secret="$2"
    U="$user" S="$secret" AUTH_KIND="$AUTH" BASE="$URL" PORT_="$PORT" SONG="$song" python3 -I -c '
import hashlib, json, os, secrets, urllib.parse, urllib.request
e = os.environ
q = {"u": e["U"], "v": "1.16.1", "c": "e2e-check", "f": "json"}
if e["AUTH_KIND"] == "legacy":
    q["p"] = "enc:" + e["S"].encode().hex()
else:
    salt = secrets.token_hex(8)
    q["t"] = hashlib.md5((e["S"] + salt).encode()).hexdigest()
    q["s"] = salt
path = urllib.parse.urlsplit(e["BASE"]).path.rstrip("/")
url = "http://127.0.0.1:%s%s/rest/getBookmarks.view?%s" % (e["PORT_"], path, urllib.parse.urlencode(q))
try:
    answer = json.load(urllib.request.urlopen(url, timeout=20))["subsonic-response"]
    assert answer["status"] == "ok"
except Exception as error:
    print("unreadable (%s)" % type(error).__name__)
    raise SystemExit
marks = (answer.get("bookmarks") or {}).get("bookmark") or []
marks = marks if isinstance(marks, list) else [marks]
found = [str(m["position"]) for m in marks if m.get("entry", {}).get("id") == e["SONG"]]
print(",".join(found) if found else "none")'
  }
  # sent [<from line>]: the createBookmark requests in the proxy's log after that line: "<all> <forwarded and answered 200>".
  sent() {
    local tail_
    tail_="$(tail -n "+$((${1:-0} + 1))" "$PROXY_LOG")"
    echo "$(printf '%s\n' "$tail_" | grep -c ' createBookmark ' || true) $(printf '%s\n' "$tail_" | grep -c ' createBookmark 200 ' || true)"
  }
  log_lines() { wc -l <"$PROXY_LOG" | tr -d ' '; }
  record() { echo "$*" | tee -a "$OUT_DIR/summary.txt" | sed 's/^/[process-kill]   /'; }
  # expect <what> <expected> <actual>
  expect() {
    local shown
    shown="$(printf '%s' "$3" | tr '\n' ';')"
    if [ "$2" = "$3" ]; then
      record "ok    $1: ${shown:-nothing}"
    else
      record "WRONG $1: ${shown:-nothing} (expected: $(printf '%s' "$2" | tr '\n' ';'))"
      fail "$1"
    fi
  }
  # end_process <what>: terminates the app's process the AGENTS.md way and verifies that it is gone.
  end_process() {
    pid="$(app_pid)"
    [ -n "$pid" ] || { fail "$1: no process of the app to terminate"; return 1; }
    device "run-as $APP_ID kill $pid" >/dev/null
    i=0
    while [ "$(device "[ -d /proc/$pid ] && echo alive || echo gone")" != "gone" ]; do
      i=$((i + 1))
      [ "$i" -lt 30 ] || { fail "$1: the process $pid is still alive"; return 1; }
      sleep 1
    done
    record "$1: process $pid terminated with run-as kill and gone"
  }
  # normal_start <what>: the launcher activity, as a person starts the app; no test code runs in this process.
  normal_start() {
    [ -z "$(app_pid)" ] || { fail "$1: a process of the app already runs"; return 1; }
    out="$(device "am start -W -n $APP_ID/com.gesaracino.cithara.ui.activity.MainActivity")"
    new_pid="$(app_pid)"
    record "$1: $(printf '%s\n' "$out" | grep -E '^(Status|LaunchState):' | tr '\n' ' ')new process $new_pid"
    case "$out" in *"LaunchState: COLD"*) ;; *) fail "$1: not a cold start" ;; esac
  }
  # phase <name> <method> <marker>
  phase() {
    instrument "$1" "$2" >"$OUT_DIR/$1.txt" 2>&1 || true
    grep -q '^OK (' "$OUT_DIR/$1.txt" || fail "phase $1 did not report OK (see $1.txt)"
    [ "$(adb_ logcat -d -s E2e:I 2>/dev/null | grep -c "$3")" -ge 1 ] || fail "phase $1 did not reach $3 (a skip or a failure; see $1.txt)"
    record "instrumented phase $1: $(grep -E '^(OK \(|FAILURES|Tests run)' "$OUT_DIR/$1.txt" | head -n 1)"
  }

  : >"$OUT_DIR/summary.txt"
  record "server $SERVER, $SERIAL, $(date '+%Y-%m-%d %H:%M:%S')"

  # --- run 1: the save stops after its first step, the process ends --------------------------------------------------------
  say "run 1: the production save under a held write transaction"
  instrument step1 step1SaveWhileTheSecondStepCannotRunThenWaitForTheKill >"$OUT_DIR/step1.txt" 2>&1 &
  KILL_BG_PID=$!
  i=0
  until [ "$(adb_ logcat -d -s E2e:I 2>/dev/null | grep -c 'resume-ready-to-kill')" -ge 1 ]; do
    i=$((i + 1))
    if ! kill -0 "$KILL_BG_PID" 2>/dev/null || [ "$i" -ge 240 ]; then
      fail "phase step1 never reached the kill point (see step1.txt)"
      tail -n 20 "$OUT_DIR/step1.txt" | sed 's/^/[process-kill]   /'
      return
    fi
    sleep 1
  done
  state="$(device "run-as $APP_ID cat files/resume-kill-state.json")"
  a_id="$(printf '%s' "$state" | python3 -I -c 'import json,sys; print(json.load(sys.stdin)["a"])')"
  b_id="$(printf '%s' "$state" | python3 -I -c 'import json,sys; print(json.load(sys.stdin)["b"])')"
  song="$(printf '%s' "$state" | python3 -I -c 'import json,sys; print(json.load(sys.stdin)["song"])')"
  local stored_expected='A position=75000 pending=true
B position=33000 pending=true'
  expect "stored preferences, process alive and save waiting" "$stored_expected" "$(preferences)"
  expect "bookmark entries (separate connection), process alive" "" "$(entries)"
  expect "createBookmark so far (the older position): all, forwarded" "1 1" "$(sent)"
  end_process "run 1" || return
  wait "$KILL_BG_PID" 2>/dev/null || true
  KILL_BG_PID=""
  expect "stored preferences after the process ended" "$stored_expected" "$(preferences)"
  expect "bookmark entries after the process ended" "" "$(entries)"
  expect "server, signed-in account, after the process ended" "61000" "$(server_bookmark "$USER_NAME" "$SECRET")"
  expect "server, other account" "none" "$(server_bookmark "$OTHER_USER" "$OTHER_SECRET")"

  # --- run 2: a normal start of the app ------------------------------------------------------------------------------------
  say "run 2: a normal start, the delivery delayed on the proxy so that the entry can be read"
  curl -sf -o /dev/null -X POST "$CONTROL_URL" -d '[{"match":"^createBookmark$","delay_ms":12000}]' || { fail "the delay rule was not accepted"; return; }
  mark="$(log_lines)"
  adb_ logcat -c
  normal_start "run 2" || return
  i=0
  rows=""
  while [ "$i" -lt 60 ]; do
    rows="$(entries)"
    [ -z "$rows" ] || [ "$rows" = "UNREADABLE" ] || break
    i=$((i + 1))
    sleep 0.5
  done
  expect "bookmark entries after the normal start" "A bookmark-position 75000" "$rows"
  i=0
  while [ -n "$(entries)" ] && [ "$i" -lt 90 ]; do
    i=$((i + 1))
    sleep 1
  done
  curl -sf -o /dev/null -X DELETE "$CONTROL_URL" || fail "the delay rule was not removed"
  expect "bookmark entries after the answer" "" "$(entries)"
  expect "createBookmark since the normal start: all, forwarded" "1 1" "$(sent "$mark")"
  expect "server, signed-in account, after the normal start" "75000" "$(server_bookmark "$USER_NAME" "$SECRET")"
  expect "server, other account" "none" "$(server_bookmark "$OTHER_USER" "$OTHER_SECRET")"
  expect "stored preferences after the delivery" 'A position=75000 pending=false
B position=33000 pending=true' "$(preferences)"

  # --- a further normal start ----------------------------------------------------------------------------------------------
  say "a further normal start: nothing more is sent"
  end_process "further start" || return
  local before_start
  before_start="$(log_lines)"
  normal_start "further start" || return
  i=0
  while [ "$(log_lines)" -le "$before_start" ] && [ "$i" -lt 60 ]; do
    i=$((i + 1))
    sleep 1
  done
  [ "$(log_lines)" -gt "$before_start" ] || fail "the further start sent no request at all: the quiet window says nothing"
  sleep 15
  record "further start: $(($(log_lines) - before_start)) requests of the app went through the proxy"
  expect "bookmark entries after the further start" "" "$(entries)"
  expect "createBookmark since the first normal start: all, forwarded" "1 1" "$(sent "$mark")"
  adb_ logcat -c
  phase verify verifyAfterTheNormalStarts resume-verified
  expect "createBookmark after one more start (instrumented): all, forwarded" "1 1" "$(sent "$mark")"

  # --- the contrast: only the playback service is created again ------------------------------------------------------------
  say "contrast: the playback service is recreated in the same process"
  adb_ logcat -c
  phase service serviceRecreationKeepsTheWaitingSecondStep resume-service-recreated
  expect "createBookmark, one more for the position saved across the recreation: all, forwarded" "2 2" "$(sent "$mark")"
  expect "server, signed-in account, at the end" "120000" "$(server_bookmark "$USER_NAME" "$SECRET")"
}

if [ "$SCENARIO" = "resume" ]; then
  "$RULES_SCRIPT" "$SERIAL" nat-on "$PORT" || die "the emulator's NAT rule to the fault proxy was not set"
  adb_ logcat -c
  resume_scenario
  if [ "${#FAILURES[@]}" -eq 0 ]; then
    say "PASSED: the position survived the end of the process, was queued and sent once by the next start"
    exit 0
  fi
  say "FAILED: ${FAILURES[*]}"
  exit 1
fi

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
