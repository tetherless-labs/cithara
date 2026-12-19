#!/usr/bin/env bash
# End-to-end runner (E2E-020): runs the instrumented UI Automator suites of the
# app against one live test server on one chosen emulator and collects the
# evidence into one folder.
#
#   run-e2e.sh <server> <serial> [--class <fqcn> | --package <pkg>] [--annotation <fqcn>]
#              [--role <ROLE>] [--keep] [--reuse] [--fault-proxy] [--host-harness] [--strict-skips]
#
# Servers: navidrome gonic lms ampache nextcloud. <serial> is mandatory: an
# `adb` serial of an emulator (see `adb devices`). The script refuses
# emulator-5554 (the developer's own emulator) and always exports
# ANDROID_SERIAL, because a connected run without it targets every attached
# device and uninstalls the app on each of them (AGENTS.md, "Device test runs").
#
# Steps (a failing step is noted, the later steps that make sense still run):
#   fresh mode (the default, the pattern of run-integration.sh)
#     1. up.sh <server>   2. servers/<server>/wait.sh   3. servers/<server>/init.sh
#     4. wait-ready.sh <server>
#   --reuse: the server is already up and READY (somebody else's stack, the
#     shared test environment): only wait-ready.sh is run; up, init and down are
#     skipped and running cithara-test containers are no reason to refuse.
#   5. ./gradlew connectedFullDebugAndroidTest on the serial, with the test
#      selection and the server, address, account and secret of
#      .secrets/<server>.env as instrumentation arguments
#   6. collect into results/<YYYY-MM-DD>/<server>-e2e/ (see below)
#   7. down.sh <server> (fresh mode only, not with --keep)
#
# Options:
#   --class <fqcn>    one test class (a #method may follow); default: the package
#   --package <pkg>   a package of tests; default com.gesaracino.cithara.e2e
#   --annotation <fqcn>  only the cases tagged with this annotation (the instrumentation
#                     argument "annotation": on a class it selects the class, on a
#                     function that case), among the tests of --package (default
#                     com.gesaracino.cithara.e2e). Excludes --class. The offline subset
#                     of the weekly CI job:
#                     --annotation com.gesaracino.cithara.e2e.support.OfflineSuite
#   --role <ROLE>     the account of the secrets file: ADMIN USER SPECIAL LIMITED
#                     (default USER). The account's credentials and the role's own name
#                     (instrumentation argument e2eRole; not a secret) reach the device:
#                     cases that depend on what the account may do (radio writes on
#                     Navidrome, Gonic and Ampache are administrator-only) read it
#   --keep            do not stop the server afterwards (fresh mode)
#   --reuse           use the running, READY server as it is (see above)
#   --fault-proxy     start faultproxy/faultproxy.py for the run, with the server
#                     of the run as its explicit upstream (127.0.0.1:<its port>,
#                     read from CLIENT_BASE_URL; never 4533, the developer's own
#                     server), wait until its control port (127.0.0.1:4598)
#                     answers, and stop it when the run ends, also on failure. The
#                     tests that need it (E2E020OfflineScreensTest) send it their
#                     rules from the emulator (10.0.2.2:4598) and put in the NAT
#                     rule themselves; without this option they skip with the
#                     reason "needs configuration". Nothing secret is passed to
#                     it. At the end the emulator's fault rules are taken out
#                     again (emulator-rules.sh rules-off, a safety net).
#   --host-harness    start e2e-host-harness.sh for the run (server and serial of the run) and
#                     stop it when the run ends, also on failure. It answers the four
#                     host-assisted cases (RatingConflictE2eTest and the three opt-in E2E014
#                     playlist cases) through the cithara_e2e_* settings, and the run passes
#                     their opt-in instrumentation arguments (e2eRatingHost,
#                     e2ePlaylistHostAppend, e2ePlaylistHostReplace, e2eCaptureConflict),
#                     so they run instead of skipping. Needs an emulator-NNNN serial (a
#                     physical device is refused). The harness log, scrubbed, is saved as
#                     host-harness.log, and its screenshot of the conflict card in the
#                     results folder.
#   --strict-skips    a case skipped with the category "needs configuration" (no root, no
#                     fault proxy, ...: a setup that is broken, not a case that does not
#                     apply) fails the run, and the summary names those cases and their
#                     reasons (read from the category column of skip-ledger.tsv). Skips
#                     of every other category stay skips. Implied by --annotation (the CI
#                     runs), so that a weekly job whose setup broke cannot pass by skipping.
#   -h, --help
#
# Environment: SECRETS_DIR (default tools/api-compat/.secrets) is where the
# secrets files are read from; a worktree has none of its own. In fresh mode
# init.sh writes into the default folder, so SECRETS_DIR must not differ there.
# MANIFEST_FILE (wait-ready.sh) replaces dataset/out/manifest.json, which a
# worktree does not have either. ANDROID_HOME, or sdk.dir of local.properties,
# is the Android SDK; adb is taken from the PATH or from the SDK.
#
# Results: results/<date>/<server>-e2e/ (git-ignored; <server> is
# nextcloud-ffmpeg-e2e with NEXTCLOUD_VARIANT=ffmpeg); a run on the same day
# replaces the previous one of that folder.
#   junit/*.xml          JUnit XML of the connected run
#   skip-ledger.tsv      test, server, category, reason: every skipped and
#                        open-finding case, read from the E2eLedger lines
#   logcat-filtered.txt  the per-test logcat files of the Android Gradle plugin
#                        reduced to the tags of the app and of the tests (the
#                        tags found in the sources, E2e, TestRunner,
#                        AndroidRuntime, ...; never OkHttp's), with every query
#                        string removed and secret values masked BEFORE it is
#                        saved. E2E_LOGCAT_TAGS replaces the fixed part of the
#                        tag list (for example to add StrictMode)
#   faultproxy.log       with --fault-proxy: the proxy's log (endpoint names and
#                        outcomes only), scrubbed like the rest
#   screenshot-*.png     the emulator's screen after a failed run, and the
#                        failure screenshots of the tests when they write any
#                        (the tests write none today)
#   gradle.log           the Gradle output, filtered the same way
#   <service>.log, containers.txt, dataset.txt, notes.txt   from collect.sh
#   summary.txt          what the run printed at its end
#
# The raw per-test logcat files of the Android Gradle plugin hold request lines
# with the user name, salt and token (FU-44): they are deleted from app/build
# when the run ends, on any exit, and never copied. At the end the results
# folder is searched for the account secrets (literal values), for the query
# parameters u, p, t, s and apiKey with a value, and for "enc:". Whatever
# matches is deleted and the run fails.
#
# On an emulator-NNNN serial, whatever the way the run ends (also an interrupt or a
# failure), the emulator's managed fault rules are taken out (emulator-rules.sh
# rules-off, a warning when there is no root) and airplane mode is switched off, so
# that a crashed run leaves neither on the test AVD. Never on another serial.
#
# Exit status: 0 passed (failures are only declared open findings, which the
# suites record in the ledger and Gradle does not report), 1 a real failure, a
# leak, a "needs configuration" skip under --strict-skips or a step that failed,
# 2 usage or configuration error (nothing started).
#
# Works with bash 3.2 (macOS) and Linux. Needs adb, curl, jq (wait-ready.sh),
# and docker for the server log. Nothing here prints a secret or a URL with
# credentials, and nothing runs curl -v.
# shellcheck source-path=SCRIPTDIR
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=lib.sh
. "$HERE/lib.sh" # ROOT (this folder), PROJECT, die, usage_error

REPO_ROOT="$(cd "$HERE/../.." && pwd)"
RUNNABLE_SERVERS="navidrome gonic lms ampache nextcloud"
ROLES="ADMIN USER SPECIAL LIMITED"
DEFAULT_PACKAGE="com.gesaracino.cithara.e2e"
FORBIDDEN_SERIAL="emulator-5554"
SKIP_CATEGORIES="unsupported|capability not declared|needs configuration|not applicable|open finding"
DEFAULT_SECRETS_DIR="$ROOT/.secrets"
SECRETS_DIR="${SECRETS_DIR:-$DEFAULT_SECRETS_DIR}"
export SECRETS_DIR # collect.sh and wait-ready.sh read it
RESULTS_SRC="$REPO_ROOT/app/build/outputs/androidTest-results"
# Tags kept in the filtered logcat besides the tags found in the sources (the
# device log of the Android Gradle plugin holds the whole system's noise).
# StrictMode is left out: thousands of stack lines per run; add it through
# E2E_LOGCAT_TAGS (which replaces this list) when a violation is the question.
LOGCAT_TAGS="${E2E_LOGCAT_TAGS:-E2e E2eLedger TestRunner AndroidRuntime System.err DEBUG ExoPlayerImplInternal o.cithara.debug}"

# lib.sh's usage() (called by usage_error) is replaced by this script's text.
usage() {
  cat <<EOF
Usage: run-e2e.sh <server> <serial> [--class <fqcn> | --package <pkg>] [--annotation <fqcn>]
                  [--role <ROLE>] [--keep] [--reuse] [--fault-proxy] [--host-harness] [--strict-skips]

Run the end-to-end suites of the app on the emulator <serial> against <server>,
and collect JUnit XML, the skip ledger, filtered logcat (no query strings), the
screen after a failure and the server log into results/<date>/<server>-e2e/.

Servers: ${RUNNABLE_SERVERS}
<serial> is mandatory and is never ${FORBIDDEN_SERIAL} (the developer's own emulator).

  --class <fqcn>    one test class (default: the package ${DEFAULT_PACKAGE})
  --package <pkg>   a package of tests
  --annotation <fqcn>  only the cases tagged with this annotation, among the tests of --package
                    (excludes --class); the offline subset:
                    com.gesaracino.cithara.e2e.support.OfflineSuite
  --role <ROLE>     account of the secrets file: ${ROLES// /, } (default USER); the role's
                    name also reaches the device (instrumentation argument e2eRole)
  --keep            do not stop the server afterwards (fresh mode)
  --reuse           the server is already up and READY: skip up, init and down
  --fault-proxy     run faultproxy.py for the run, upstream = the server of the run
                    (never 4533), stopped at the end; for E2E020OfflineScreensTest
  --host-harness    run e2e-host-harness.sh for the run and pass the opt-in arguments of the
                    four host-assisted cases (emulator-NNNN serials only)
  --strict-skips    a case skipped as "needs configuration" (no root, no proxy, ...) fails the
                    run and is named in the summary; implied by --annotation (CI runs)
  -h, --help        this text

On an emulator-NNNN serial, any exit takes the managed fault rules out and switches airplane
mode off again.

Environment: SECRETS_DIR (default ${DEFAULT_SECRETS_DIR}), MANIFEST_FILE,
ANDROID_HOME, NEXTCLOUD_VARIANT.

Exit status: 0 passed, 1 a failure that is not an open finding, a leak or a
"needs configuration" skip under --strict-skips, 2 usage or configuration error.
EOF
}

# --- state ----------------------------------------------------------------------

KEEP=0
REUSE=0
ANNOTATION="" # --annotation: the instrumentation argument "annotation"
FAULT_PROXY=0
HOST_HARNESS=0
STRICT_SKIPS=0 # --strict-skips (implied by --annotation): "needs configuration" skips fail the run
AVD_SERIAL="" # the emulator-NNNN whose rules and airplane mode the exit trap resets (set once the serial is validated)
HARNESS_PID="" # the host harness this run started and has not stopped yet
HARNESS_LOG="" # its log, in WORK_DIR
HARNESS_SCRIPT="$HERE/e2e-host-harness.sh"
PROXY_PID="" # the fault proxy this run started and has not stopped yet
PROXY_LOG="" # its log, in WORK_DIR
FAULT_PROXY_SCRIPT="$HERE/faultproxy/faultproxy.py"
FAULT_PROXY_CONTROL="http://127.0.0.1:4598/__fault" # loopback only
DEVELOPER_PORT="4533" # the developer's own Navidrome: never the proxy's upstream
CURRENT="" # server whose containers this run started and has not stopped yet
WORK_DIR="" # private temporary folder: the secret values to mask and to search for
ADB=""
FAIL_REASONS=()

note() { echo "[run-e2e] $*"; }

fail() {
  FAIL_REASONS+=("$1")
  note "FAILED: $1"
}

# Deletes every per-test logcat file the Android Gradle plugin wrote (FU-44).
delete_raw_logcat() {
  if [ -d "$REPO_ROOT/app/build" ]; then
    find "$REPO_ROOT/app/build" -type f -name 'logcat*' -delete 2>/dev/null || true
  fi
}

# Stops the fault proxy this run started (safe to call twice).
stop_fault_proxy() {
  if [ -n "$PROXY_PID" ]; then
    kill "$PROXY_PID" 2>/dev/null || true
    wait "$PROXY_PID" 2>/dev/null || true
    PROXY_PID=""
    note "fault proxy stopped"
  fi
}

# start_fault_proxy <upstream port>: starts faultproxy.py with the server of the run as its
# explicit upstream and waits for its control port. Refuses the developer's own server
# (port 4533) and a proxy that already runs (somebody else's, or a leftover). The proxy's
# stdout (endpoint names and outcomes, never query strings) goes to a file of WORK_DIR.
# Nothing secret is passed to it. Returns 1, after noting a failure, when it is not up.
start_fault_proxy() {
  local port="$1" i=0
  case "$port" in
    '' | *[!0-9]*)
      fail "the fault proxy needs the server's port as an explicit upstream, and CLIENT_BASE_URL has none"
      return 1
      ;;
  esac
  if [ "$port" = "$DEVELOPER_PORT" ]; then
    fail "refusing port $DEVELOPER_PORT as the fault proxy's upstream: it is the developer's own server"
    return 1
  fi
  command -v python3 >/dev/null 2>&1 || {
    fail "python3 is not installed: the fault proxy cannot start"
    return 1
  }
  if curl -s -o /dev/null --max-time 2 "$FAULT_PROXY_CONTROL"; then
    fail "a fault proxy already answers on 127.0.0.1:4598: stop it first (this run does not touch a proxy it did not start)"
    return 1
  fi
  PROXY_LOG="$WORK_DIR/faultproxy.log"
  python3 "$FAULT_PROXY_SCRIPT" --upstream "127.0.0.1:$port" >"$PROXY_LOG" 2>&1 &
  PROXY_PID=$!
  while [ "$i" -lt 20 ]; do
    if ! kill -0 "$PROXY_PID" 2>/dev/null; then
      PROXY_PID=""
      fail "the fault proxy exited at start (a port is taken?)"
      return 1
    fi
    if curl -s -o /dev/null --max-time 1 "$FAULT_PROXY_CONTROL"; then
      note "fault proxy up on 127.0.0.1:4599 (control 4598), upstream 127.0.0.1:$port"
      return 0
    fi
    sleep 0.5
    i=$((i + 1))
  done
  stop_fault_proxy
  fail "the fault proxy did not answer on its control port within 10 s"
  return 1
}

stop_host_harness() {
  if [ -n "$HARNESS_PID" ]; then
    kill "$HARNESS_PID" 2>/dev/null || true
    wait "$HARNESS_PID" 2>/dev/null || true
    HARNESS_PID=""
    note "host harness stopped"
  fi
}

# start_host_harness <results folder>: starts e2e-host-harness.sh for this run's server and serial
# and waits until it says it is ready (it is then reading the emulator's log). Returns 1, after
# noting a failure, when it does not start. Nothing secret is passed to it: it reads the secrets
# file itself.
start_host_harness() {
  local dir="$1" i=0
  HARNESS_LOG="$WORK_DIR/host-harness.log"
  E2E_ADB="$ADB" "$HARNESS_SCRIPT" "$SERVER" "$SERIAL" --screenshot-dir "$dir" >"$HARNESS_LOG" 2>&1 &
  HARNESS_PID=$!
  while [ "$i" -lt 30 ]; do
    if ! kill -0 "$HARNESS_PID" 2>/dev/null; then
      HARNESS_PID=""
      fail "the host harness exited at start (see host-harness.log)"
      return 1
    fi
    if grep -q 'ready:' "$HARNESS_LOG" 2>/dev/null; then
      note "host harness up for $SERVER on $SERIAL"
      return 0
    fi
    sleep 0.5
    i=$((i + 1))
  done
  stop_host_harness
  fail "the host harness did not become ready within 15 s"
  return 1
}

# reset_avd: for the emulator-NNNN of this run only (AVD_SERIAL, never emulator-5554), takes the
# managed fault rules out (emulator-rules.sh rules-off: only its own rules; a warning when it
# has no root) and switches airplane mode off (errors ignored: API 24 has no `cmd connectivity`).
# Runs whether or not --fault-proxy was given, because a crashed or interrupted run can leave
# REJECT/DNAT rules or airplane mode on the test AVD (P4-J-16). Safe to call twice.
reset_avd() {
  [ -n "$AVD_SERIAL" ] || return 0
  case "$AVD_SERIAL" in
    "$FORBIDDEN_SERIAL") return 0 ;;
    emulator-[0-9]*) ;;
    *) return 0 ;;
  esac
  [ -n "$ADB" ] || return 0
  "$HERE/faultproxy/emulator-rules.sh" "$AVD_SERIAL" rules-off >/dev/null 2>&1 ||
    echo "[run-e2e] warning: emulator-rules.sh rules-off failed on $AVD_SERIAL (no root?): check it by hand (emulator-rules.sh $AVD_SERIAL status)" >&2
  "$ADB" -s "$AVD_SERIAL" shell cmd connectivity airplane-mode disable >/dev/null 2>&1 || true
  AVD_SERIAL=""
}

# On any exit (also an interrupt or a die): the fault proxy and the host harness this run started
# stop, the emulator's fault rules and airplane mode are reset, the raw logcat files and the work
# folder go, and the server this run started is stopped unless --keep.
# shellcheck disable=SC2329 # called through the EXIT trap
cleanup() {
  stop_host_harness
  stop_fault_proxy
  reset_avd
  delete_raw_logcat
  if [ -n "$WORK_DIR" ]; then
    rm -rf -- "$WORK_DIR"
  fi
  if [ -n "$CURRENT" ] && [ "$KEEP" -eq 0 ]; then
    note "stopping $CURRENT"
    "$HERE/down.sh" "$CURRENT" || echo "warning: down.sh $CURRENT failed: stop it by hand" >&2
  fi
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

# Sets ANDROID_HOME: the environment first, then sdk.dir of local.properties.
resolve_android_home() {
  local props="$REPO_ROOT/local.properties" sdk=""
  if [ -n "${ANDROID_HOME:-}" ]; then
    [ -d "$ANDROID_HOME" ] || die "ANDROID_HOME is set but is not a folder: $ANDROID_HOME"
    note "Android SDK: $ANDROID_HOME (from the environment)"
    return 0
  fi
  if [ -f "$props" ]; then
    sdk="$(sed -n 's/^sdk\.dir=//p' "$props" | head -n 1)"
  fi
  if [ -n "$sdk" ] && [ -d "$sdk" ]; then
    ANDROID_HOME="$sdk"
    export ANDROID_HOME
    note "Android SDK: $ANDROID_HOME (sdk.dir of local.properties)"
    return 0
  fi
  echo "error: no Android SDK: set ANDROID_HOME, or put sdk.dir in $props" >&2
  exit 2
}

# Sets ADB: the PATH first, then the SDK's platform-tools.
resolve_adb() {
  if command -v adb >/dev/null 2>&1; then
    ADB="$(command -v adb)"
  elif [ -x "$ANDROID_HOME/platform-tools/adb" ]; then
    ADB="$ANDROID_HOME/platform-tools/adb"
  else
    echo "error: adb is neither in the PATH nor in $ANDROID_HOME/platform-tools" >&2
    exit 2
  fi
}

# Refuses to start while containers of the shared project exist (fresh mode).
require_no_containers() {
  local running
  running="$(docker ps --filter "name=${PROJECT}" --format '{{.Names}}' 2>&1)" ||
    die "cannot ask Docker for the running containers: $running"
  if [ -n "$running" ]; then
    {
      echo "error: containers of the project ${PROJECT} are already running:"
      echo "  ${running//$'\n'/$'\n'  }"
      echo "Another stack is in use, or a server was kept with --keep. Never two at once:"
      echo "wait for it, stop it with: $HERE/down.sh <target>, or use --reuse to run"
      echo "against a running server that is READY."
    } >&2
    return 1
  fi
}

# run_step <label> <command...>: prints a banner, runs the command, returns its status.
run_step() {
  local label="$1" status=0
  shift
  echo
  note "== $label"
  "$@" || status=$?
  if [ "$status" -ne 0 ]; then
    note "step failed (exit $status): $label"
  fi
  return "$status"
}

# --- secrets ----------------------------------------------------------------------

# secret_value <KEY>: the value of KEY='value' in the secrets file (values never
# contain a single quote). The file is parsed, not sourced.
SECRETS_FILE=""
secret_value() {
  sed -n "s/^$1='\\(.*\\)'\$/\\1/p" "$SECRETS_FILE" | head -n 1
}

# build_patterns: every secret value of the server's secrets file (all keys but
# SERVER, SERVER_VERSION, CLIENT_BASE_URL, *_USER and *_AUTH, as collect.sh
# does), and its URL-encoded forms, one per line, into $WORK_DIR/patterns.
# Values shorter than 4 characters are no usable search text.
build_patterns() {
  local line key value encoded
  : >"$WORK_DIR/patterns"
  while IFS= read -r line || [ -n "$line" ]; do
    case "$line" in
      [A-Z]*_*="'"*"'" | SERVER="'"*"'") ;;
      *) continue ;;
    esac
    key="${line%%=*}"
    case "$key" in
      SERVER | SERVER_VERSION | CLIENT_BASE_URL | *_USER | *_AUTH) continue ;;
    esac
    value="${line#*=}"
    value="${value#\'}"
    value="${value%\'}"
    [ "${#value}" -ge 4 ] || continue
    printf '%s\n' "$value" >>"$WORK_DIR/patterns"
    if command -v jq >/dev/null 2>&1; then
      encoded="$(jq -rn --arg v "$value" '$v | @uri')"
      if [ "$encoded" != "$value" ]; then
        printf '%s\n' "$encoded" >>"$WORK_DIR/patterns"
        printf '%s\n' "${encoded//%20/+}" >>"$WORK_DIR/patterns"
      fi
    fi
  done <"$SECRETS_FILE"
}

# scrub: standard input to standard output with every query string removed
# (/rest/<method>?... becomes /rest/<method>, any other URL loses what follows
# the question mark), the credential parameters, Authorization and Bearer
# values and JWTs masked, and the secret values of $WORK_DIR/patterns replaced
# (literal text, byte-wise).
scrub() {
  LC_ALL=C sed -E \
    -e 's#(/rest/[A-Za-z0-9]+(\.view)?)\?[^[:space:]"<>]*#\1#g' \
    -e 's#(/[^[:space:]"<>?]*)\?[^[:space:]"<>]+#\1?[query removed]#g' \
    -e 's/(^|[^A-Za-z0-9_])(u|p|t|s|[aA][pP][iI][kK][eE][yY]|password|token|salt)=[^][&"<>[:space:]]+/\1\2=[masked]/g' \
    -e 's/([Aa]uthorization["'"'"']?[:=][[:space:]]*).*/\1[masked]/' \
    -e 's/([Bb]earer[[:space:]]+)[A-Za-z0-9._~+\/=-]+/\1[masked]/g' \
    -e 's/eyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]*/[masked jwt]/g' |
    LC_ALL=C awk -v pf="$WORK_DIR/patterns" '
      BEGIN {
        n = 0
        while ((getline l < pf) > 0) { if (length(l) > 0) { pat[++n] = l } }
        close(pf)
      }
      {
        line = $0
        for (i = 1; i <= n; i++) {
          p = pat[i]; plen = length(p); out = ""; rest = line
          while ((k = index(rest, p)) > 0) {
            out = out substr(rest, 1, k - 1) "[masked secret]"
            rest = substr(rest, k + plen)
          }
          line = out rest
        }
        print line
      }'
}

# --- evidence ---------------------------------------------------------------------

# app_tags: the log tags of the app and of the tests, one per line, from the
# sources (Log.x("Tag", ...) and TAG constants), plus LOGCAT_TAGS.
app_tags() {
  local t
  for t in $LOGCAT_TAGS; do
    echo "$t"
  done
  grep -rhoE --include='*.kt' --include='*.java' \
    -e 'Log\.[wdiev]\("[A-Za-z0-9_.]+"' \
    -e '[A-Z_]*TAG[A-Z_]* *= *"[A-Za-z0-9_.]+"' \
    "$REPO_ROOT/app/src/main" "$REPO_ROOT/app/src/androidTest" "$REPO_ROOT/app/src/sharedTest" 2>/dev/null |
    sed -E 's/^[^"]*"([^"]+)"$/\1/'
}

# logcat_records <file>...: the threadtime lines of the files as `LEVEL<TAB>tag<TAB>message`
# (lines that are not in that format are dropped: they are not log records).
logcat_records() {
  LC_ALL=C awk '
    {
      if (match($0, /^[0-9][0-9]-[0-9][0-9] [0-9:.]+ +[0-9]+ +[0-9]+ [VDIWEF] /) == 0) next
      head = substr($0, 1, RLENGTH); rest = substr($0, RLENGTH + 1)
      n = split(head, f, " "); level = f[n]
      k = index(rest, ": ")
      if (k == 0) next
      tag = substr(rest, 1, k - 1); sub(/ +$/, "", tag)
      printf "%s\t%s\t%s\n", level, tag, substr(rest, k + 2)
    }' "$@"
}

# collect_logcat <results folder>: skip-ledger.tsv and logcat-filtered.txt from the
# per-test logcat files. Returns 1 when there is no logcat file at all.
collect_logcat() {
  local dir="$1" files tags_file="$WORK_DIR/tags" records="$WORK_DIR/records" f count=0
  : >"$records"
  files=()
  while IFS= read -r f; do
    [ -n "$f" ] && files+=("$f")
  done < <(find "$RESULTS_SRC" -type f -name 'logcat*' 2>/dev/null | LC_ALL=C sort)
  count="${#files[@]}"
  if [ "$count" -eq 0 ]; then
    note "no per-test logcat file was written: no ledger, no logcat"
    return 1
  fi
  app_tags | LC_ALL=C sort -u >"$tags_file"
  for f in "${files[@]}"; do
    {
      printf '#### %s\n' "$(basename "$f")"
      logcat_records "$f"
    } >>"$records"
  done
  # Ledger rows: tag E2eLedger, deduplicated, in file order.
  {
    printf 'test\tserver\tcategory\treason\n'
    LC_ALL=C awk -F '\t' '$2 == "E2eLedger" { sub(/^[^\t]*\t[^\t]*\t/, ""); if (!seen[$0]++) print }' "$records"
  } | scrub >"$dir/skip-ledger.tsv"
  # Filtered logcat: the tags of the app and the tests (never OkHttp's).
  LC_ALL=C awk -F '\t' -v tf="$tags_file" '
    BEGIN { while ((getline l < tf) > 0) allow[l] = 1; close(tf) }
    /^####/ { print; next }
    {
      level = $1; tag = $2
      if (tag ~ /^[Oo]k[Hh]ttp/) next
      if (tag in allow) {
        msg = $0; sub(/^[^\t]*\t[^\t]*\t/, "", msg)
        print level "/" tag ": " msg
      }
    }' "$records" | scrub >"$dir/logcat-filtered.txt"
  note "logcat: $count file(s) read, $(wc -l <"$dir/logcat-filtered.txt" | tr -d ' ') filtered line(s) kept"
  return 0
}

# collect_junit <results folder>: copies the JUnit XML of the connected run.
collect_junit() {
  local dir="$1" x name i
  mkdir -p "$dir/junit"
  while IFS= read -r x; do
    [ -n "$x" ] || continue
    name="$(basename "$x")"
    i=1
    while [ -e "$dir/junit/$name" ]; do
      name="$i-$(basename "$x")"
      i=$((i + 1))
    done
    cp -- "$x" "$dir/junit/$name"
  done < <(find "$RESULTS_SRC" -type f -name 'TEST-*.xml' 2>/dev/null | LC_ALL=C sort)
}

# collect_screenshots <results folder> <take screen: 0 or 1>: the tests' own
# failure screenshots when there are any, and the screen as it is now.
collect_screenshots() {
  local dir="$1" take="$2" p n=0
  while IFS= read -r p; do
    [ -n "$p" ] || continue
    n=$((n + 1))
    cp -- "$p" "$dir/screenshot-test-$n.png"
  done < <(find "$RESULTS_SRC" "$REPO_ROOT/app/build/outputs/connected_android_test_additional_output" \
    -type f -name '*.png' 2>/dev/null | LC_ALL=C sort)
  if [ "$take" -eq 1 ]; then
    if "$ADB" -s "$SERIAL" exec-out screencap -p >"$dir/screenshot-after-failure.png" 2>/dev/null &&
      [ -s "$dir/screenshot-after-failure.png" ]; then
      note "screenshot of $SERIAL saved (the screen after the run: the app is uninstalled at its end)"
    else
      rm -f -- "$dir/screenshot-after-failure.png"
      note "could not take a screenshot of $SERIAL"
    fi
  fi
}

# xml_attr <testsuite line> <attribute>: the integer value, or 0.
xml_attr() {
  local value
  value="$(printf '%s' "$1" | sed -n "s/.* $2=\"\\([0-9][0-9]*\\)\".*/\\1/p" | head -n 1)"
  echo "${value:-0}"
}

# JUnit totals of the last count_junit call.
J_TESTS=0 J_FAILURES=0 J_ERRORS=0 J_SKIPPED=0 J_FOUND=0
count_junit() {
  local dir="$1" file line
  J_TESTS=0 J_FAILURES=0 J_ERRORS=0 J_SKIPPED=0 J_FOUND=0
  for file in "$dir"/junit/*.xml; do
    [ -f "$file" ] || continue
    # AGP writes one <testsuites> total with a <testsuite> per class: the total
    # is the first <testsuites> tag. Without it, the <testsuite> tags are summed.
    line="$(grep -m 1 -o '<testsuites [^>]*>' "$file" || true)"
    if [ -n "$line" ]; then
      J_FOUND=1
      J_TESTS=$((J_TESTS + $(xml_attr "$line" tests)))
      J_SKIPPED=$((J_SKIPPED + $(xml_attr "$line" skipped)))
      J_FAILURES=$((J_FAILURES + $(xml_attr "$line" failures)))
      J_ERRORS=$((J_ERRORS + $(xml_attr "$line" errors)))
      continue
    fi
    while IFS= read -r line; do
      [ -n "$line" ] || continue
      J_FOUND=1
      J_TESTS=$((J_TESTS + $(xml_attr "$line" tests)))
      J_SKIPPED=$((J_SKIPPED + $(xml_attr "$line" skipped)))
      J_FAILURES=$((J_FAILURES + $(xml_attr "$line" failures)))
      J_ERRORS=$((J_ERRORS + $(xml_attr "$line" errors)))
    done < <(grep -o '<testsuite [^>]*>' "$file" || true)
  done
}

# strict_skip_check <results folder>: under --strict-skips, fails the run when the skip ledger has a
# row of the category "needs configuration" (column 3, written by E2eRule.skip(NEEDS_CONFIGURATION, ...)),
# and names every such case with its reason. Skips of the other categories stay skips.
strict_skip_check() {
  local ledger="$1/skip-ledger.tsv" rows n
  [ "$STRICT_SKIPS" -eq 1 ] || return 0
  [ -f "$ledger" ] || return 0 # no ledger: already a failure when a run happened
  rows="$(awk -F '\t' 'NR > 1 && $3 == "needs configuration" { printf "%s (%s)\n", $1, $4 }' "$ledger")"
  [ -n "$rows" ] || return 0
  n="$(printf '%s\n' "$rows" | wc -l | tr -d ' ')"
  note "--strict-skips: $n case(s) skipped as \"needs configuration\" (a setup that is broken: no root, no proxy, ...):"
  printf '%s\n' "$rows" | sed 's/^/[run-e2e]   /'
  fail "--strict-skips: $n case(s) skipped as \"needs configuration\": $(printf '%s' "$rows" | tr '\n' ';' | sed 's/;$//; s/;/; /g')"
}

# summarise <results folder>: tests, failures, skips by category, open findings.
summarise() {
  local dir="$1" ledger="$1/skip-ledger.tsv" categories expected fixed
  count_junit "$dir"
  if [ "$J_FOUND" -eq 0 ]; then
    echo "  tests: no JUnit report found"
  else
    echo "  tests: $J_TESTS, failures: $J_FAILURES, errors: $J_ERRORS, skipped: $J_SKIPPED"
  fi
  if [ -f "$ledger" ]; then
    categories="$(awk -F '\t' -v list="$SKIP_CATEGORIES" '
      BEGIN { n = split(list, order, "|") }
      NR > 1 && NF >= 3 { count[$3]++ }
      END {
        out = ""
        for (i = 1; i <= n; i++) if (order[i] in count) { out = out (out == "" ? "" : ", ") order[i] " " count[order[i]]; delete count[order[i]] }
        for (c in count) out = out (out == "" ? "" : ", ") c " " count[c]
        print (out == "" ? "none" : out)
      }' "$ledger")"
    expected="$(awk -F '\t' 'NR > 1 && $3 == "open finding" && $4 ~ /^expected failure/ { n++ } END { print n + 0 }' "$ledger")"
    fixed="$(awk -F '\t' 'NR > 1 && $3 == "open finding" && $4 ~ /^finding fixed/ { n++ } END { print n + 0 }' "$ledger")"
    echo "  skips by category: $categories"
    echo "  open findings: $expected still failing as expected, $fixed fixed (annotation to remove)"
  else
    echo "  skip ledger: not written"
  fi
  [ "$J_FOUND" -eq 1 ]
}

# scan_results <results folder>: 0 when no file holds an account secret, a
# credential parameter with a value or "enc:". Prints file names only, and
# deletes every file that matches.
scan_results() {
  local dir="$1" hits="$WORK_DIR/hits" file bad=0
  : >"$hits"
  if [ -s "$WORK_DIR/patterns" ]; then
    LC_ALL=C grep -rlaF -f "$WORK_DIR/patterns" -- "$dir" >>"$hits" 2>/dev/null || true
  fi
  LC_ALL=C grep -rlIE '(^|[^A-Za-z0-9_])(u|p|t|s|[aA][pP][iI][kK][eE][yY])=[^][&"[:space:]]{4,}' -- "$dir" >>"$hits" 2>/dev/null || true
  LC_ALL=C grep -rlIE '(^|[^A-Za-z0-9_])enc:' -- "$dir" >>"$hits" 2>/dev/null || true
  while IFS= read -r file; do
    [ -n "$file" ] || continue
    echo "LEAK: ${file#"$dir"/} matches a secret, a credential parameter or enc:; deleted" >&2
    rm -f -- "$file"
    bad=1
  done < <(sort -u "$hits")
  return "$bad"
}

# --- the run ----------------------------------------------------------------------

run_all() {
  local folder_name date dir gradle_args gradle_status=0 start="$SECONDS" reached=1
  local P="ORG_GRADLE_PROJECT_android.testInstrumentationRunnerArguments"
  local url user secret auth selection_key selection_value screen=0

  folder_name="$SERVER"
  if [ "$SERVER" = "nextcloud" ] && [ -n "${NEXTCLOUD_VARIANT:-}" ]; then
    folder_name="nextcloud-${NEXTCLOUD_VARIANT}"
  fi
  date="$(date +%Y-%m-%d)"
  dir="$ROOT/results/$date/$folder_name-e2e"

  if [ "$REUSE" -eq 0 ]; then
    require_no_containers || return 1
  fi

  # A stale result of an older run must never be collected as this run's.
  rm -rf -- "$dir" "$RESULTS_SRC/connected"
  mkdir -p "$dir"
  delete_raw_logcat

  local wait_args=()
  if [ "$SERVER" = "nextcloud" ]; then
    wait_args=(--liveness)
  fi
  if [ "$REUSE" -eq 0 ]; then
    CURRENT="$SERVER"
    if ! { run_step "up.sh $SERVER" "$HERE/up.sh" "$SERVER" &&
      run_step "wait.sh $SERVER" "$HERE/servers/$SERVER/wait.sh" ${wait_args[@]+"${wait_args[@]}"} &&
      run_step "init.sh $SERVER" "$HERE/servers/$SERVER/init.sh"; }; then
      reached=0
      fail "the server did not start or initialise"
    fi
  else
    note "--reuse: up.sh, init.sh and down.sh are skipped"
  fi

  if [ "$reached" -eq 1 ]; then
    local ready_args=()
    if [ "$REUSE" -eq 1 ]; then
      ready_args=(--timeout 60)
    fi
    if ! run_step "wait-ready.sh $SERVER" "$HERE/wait-ready.sh" "$SERVER" ${ready_args[@]+"${ready_args[@]}"}; then
      reached=0
      fail "the server is not ready (message of wait-ready.sh above)"
    fi
  fi

  if [ "$reached" -eq 1 ]; then
    # The secrets file is read after init.sh: the credentials are new after every up.sh.
    [ -f "$SECRETS_FILE" ] || { fail "no secrets file for $SERVER after init.sh"; reached=0; }
  fi
  if [ "$reached" -eq 1 ]; then
    url="$(secret_value CLIENT_BASE_URL)"
    user="$(secret_value "${ROLE}_USER")"
    secret="$(secret_value "${ROLE}_SECRET")"
    auth="$(secret_value "${ROLE}_AUTH")"
    if [ -z "$url" ] || [ -z "$user" ] || [ -z "$secret" ]; then
      fail "CLIENT_BASE_URL or the $ROLE account is missing in the secrets file of $SERVER"
      reached=0
    fi
  fi

  if [ "$reached" -eq 1 ]; then
    build_patterns
    if [ -n "$TEST_CLASS" ]; then
      selection_key="class"
      selection_value="$TEST_CLASS"
    else
      selection_key="package"
      selection_value="$TEST_PACKAGE"
    fi
    if [ "$FAULT_PROXY" -eq 1 ]; then
      # The upstream is the server of this run: its port, from the address of its secrets file.
      if ! start_fault_proxy "$(printf '%s' "$url" | sed -n 's#^[A-Za-z][A-Za-z]*://[^/:]*:\([0-9][0-9]*\).*#\1#p')"; then
        reached=0
      fi
    fi
    if [ "$reached" -eq 1 ] && [ "$HOST_HARNESS" -eq 1 ]; then
      start_host_harness "$dir" || reached=0
    fi
  fi
  local host_args=()
  if [ "$HOST_HARNESS" -eq 1 ]; then
    host_args=("$P.e2eRatingHost=true" "$P.e2ePlaylistHostAppend=true" "$P.e2ePlaylistHostReplace=true" "$P.e2eCaptureConflict=true")
  fi
  if [ "$reached" -eq 1 ]; then
    gradle_args=(--console=plain connectedFullDebugAndroidTest)
    annotation_args=()
    if [ -n "$ANNOTATION" ]; then
      annotation_args=("$P.annotation=$ANNOTATION")
    fi
    echo
    note "== ./gradlew ${gradle_args[*]}  (ANDROID_SERIAL=$SERIAL, $selection_key=$selection_value${ANNOTATION:+, annotation=$ANNOTATION}, server=$SERVER, role=$ROLE; credentials and role as instrumentation arguments)"
    # Secrets travel as ORG_GRADLE_PROJECT_* environment variables, never as Gradle arguments.
    # gradlew runs under bash: dash (/bin/sh on Ubuntu) drops environment variables whose names contain dots.
    # The output is scrubbed before it is shown or saved; the status is Gradle's.
    set +e
    (
      cd "$REPO_ROOT" &&
        env "$P.$selection_key=$selection_value" "$P.serverIt=$SERVER" "$P.e2eServerUrl=$url" \
          "$P.e2eUser=$user" "$P.e2eSecret=$secret" "$P.e2eRole=$ROLE" ${auth:+"$P.e2eAuth=$auth"} ${host_args[@]+"${host_args[@]}"} \
          ${annotation_args[@]+"${annotation_args[@]}"} \
          bash ./gradlew "${gradle_args[@]}" 2>&1
    ) | scrub | tee "$dir/gradle.log"
    gradle_status=${PIPESTATUS[0]}
    set -e
    secret="" url="" user=""
    if [ "$gradle_status" -ne 0 ]; then
      fail "Gradle exit $gradle_status: a test failed that is not an open finding, or the build failed"
      screen=1
    fi
  fi

  if [ "$HOST_HARNESS" -eq 1 ]; then
    stop_host_harness
    if [ -f "$HARNESS_LOG" ]; then
      scrub <"$HARNESS_LOG" >"$dir/host-harness.log"
    fi
  fi

  if [ "$FAULT_PROXY" -eq 1 ]; then
    # The proxy stops before anything is collected; the emulator's fault rules (the tests take theirs out
    # themselves) are removed as a safety net, so that no rule survives the run.
    stop_fault_proxy
    if [ -f "$PROXY_LOG" ]; then
      scrub <"$PROXY_LOG" >"$dir/faultproxy.log"
    fi
  fi
  # The emulator's fault rules and airplane mode are reset now that the tests are over (reset_avd runs once);
  # the exit trap runs it for a run that ends before this point (a failed step, an interrupt).
  reset_avd

  # Collect whatever exists, also after a failure: the evidence explains it.
  echo
  note "== collecting into $dir"
  if [ -d "$WORK_DIR" ]; then
    collect_junit "$dir"
    collect_logcat "$dir" || [ "$reached" -eq 0 ] || fail "the run left no logcat file, so no skip ledger"
  fi
  strict_skip_check "$dir"
  count_junit "$dir"
  if [ "$J_FAILURES" -gt 0 ] || [ "$J_ERRORS" -gt 0 ]; then
    screen=1
  fi
  if [ "$reached" -eq 1 ] && [ "$J_FOUND" -eq 0 ]; then
    fail "no JUnit report was produced"
  fi
  collect_screenshots "$dir" "$screen"
  # The raw files are not needed any more.
  delete_raw_logcat
  if ! "$HERE/collect.sh" "$SERVER" "$dir"; then
    fail "collect.sh failed or found a leak (see above)"
  fi
  if ! scan_results "$dir"; then
    fail "the results held a credential; the files are deleted"
  fi

  if [ "$REUSE" -eq 0 ]; then
    if [ "$KEEP" -eq 0 ]; then
      run_step "down.sh $SERVER" "$HERE/down.sh" "$SERVER" || note "warning: down.sh failed: stop it by hand"
    else
      note "--keep: $SERVER stays up (stop it with: $HERE/down.sh $SERVER)"
    fi
    CURRENT=""
  fi

  {
    echo "run-e2e: $SERVER, serial $SERIAL, role $ROLE, mode $([ "$REUSE" -eq 1 ] && echo reuse || echo fresh)"
    if [ -n "$TEST_CLASS" ]; then
      echo "selection: class $TEST_CLASS"
    else
      echo "selection: package $TEST_PACKAGE"
    fi
    if [ -n "$ANNOTATION" ]; then
      echo "annotation: $ANNOTATION"
    fi
    summarise "$dir" || true
    if [ "$FAULT_PROXY" -eq 1 ]; then
      echo "  fault proxy: started for the run (log: faultproxy.log)"
    fi
    if [ "$HOST_HARNESS" -eq 1 ]; then
      echo "  host harness: started for the run (log: host-harness.log)"
    fi
    if [ "$STRICT_SKIPS" -eq 1 ]; then
      echo "  strict skips: on (a \"needs configuration\" skip fails the run)"
    fi
    echo "  elapsed: $((SECONDS - start)) s"
    echo "  results: $dir"
    if [ "${#FAIL_REASONS[@]}" -gt 0 ]; then
      local r
      for r in "${FAIL_REASONS[@]}"; do
        echo "  failure: $r"
      done
      echo "  RESULT: FAIL"
    else
      echo "  leak scan: clean"
      echo "  RESULT: PASS"
    fi
  } >"$dir/summary.txt"
  echo
  note "---- summary: $SERVER ----"
  cat "$dir/summary.txt"
  [ "${#FAIL_REASONS[@]}" -eq 0 ]
}

# --- main -----------------------------------------------------------------------

main() {
  local arg server="" serial="" state boot

  SERVER="" SERIAL="" ROLE="USER" TEST_CLASS="" TEST_PACKAGE="$DEFAULT_PACKAGE"
  while [ "$#" -gt 0 ]; do
    arg="$1"
    case "$arg" in
      -h | --help)
        usage
        exit 0
        ;;
      --keep) KEEP=1 ;;
      --reuse) REUSE=1 ;;
      --fault-proxy) FAULT_PROXY=1 ;;
      --host-harness) HOST_HARNESS=1 ;;
      --strict-skips) STRICT_SKIPS=1 ;;
      --class | --package | --role | --annotation)
        [ "$#" -ge 2 ] || usage_error "$arg needs a value"
        shift
        case "$arg" in
          --class) TEST_CLASS="$1" ;;
          --package) TEST_PACKAGE="$1" ;;
          --role) ROLE="$1" ;;
          --annotation) ANNOTATION="$1" ;;
        esac
        ;;
      --class=* | --package=* | --role=* | --annotation=*) usage_error "write $arg as two words: ${arg%%=*} <value>" ;;
      -*) usage_error "unknown option: $arg" ;;
      *)
        if [ -z "$server" ]; then
          server="$arg"
        elif [ -z "$serial" ]; then
          serial="$arg"
        else
          usage_error "unexpected argument: $arg"
        fi
        ;;
    esac
    shift
  done
  [ -n "$server" ] || usage_error "missing server"
  [ -n "$serial" ] || usage_error "missing serial: a connected run without ANDROID_SERIAL uninstalls the app on every attached device; name the emulator (adb devices)"
  case " $RUNNABLE_SERVERS " in
    *" $server "*) ;;
    *) usage_error "unknown server: $server (one of: $RUNNABLE_SERVERS)" ;;
  esac
  if [ "$serial" = "$FORBIDDEN_SERIAL" ]; then
    echo "error: refusing $FORBIDDEN_SERIAL: it is the developer's own emulator, and a connected run uninstalls the app on it" >&2
    exit 2
  fi
  case "$serial" in
    *[!A-Za-z0-9._:-]* | -*) usage_error "not a device serial: $serial" ;;
  esac
  if [ "$HOST_HARNESS" -eq 1 ]; then
    case "$serial" in
      emulator-[0-9]*) ;;
      *) echo "error: --host-harness works on test emulators (emulator-NNNN) only, not on $serial" >&2; exit 2 ;;
    esac
  fi
  ROLE="$(printf '%s' "$ROLE" | tr '[:lower:]' '[:upper:]')"
  case " $ROLES " in
    *" $ROLE "*) ;;
    *) usage_error "unknown role: $ROLE (one of: $ROLES)" ;;
  esac
  if [ -n "$TEST_CLASS" ] && [ "$TEST_PACKAGE" != "$DEFAULT_PACKAGE" ]; then
    usage_error "--class and --package exclude each other"
  fi
  case "$TEST_CLASS" in
    *[!A-Za-z0-9_.#\$]*) usage_error "--class is not a class name: $TEST_CLASS" ;;
  esac
  case "$TEST_PACKAGE" in
    "" | *[!A-Za-z0-9_.]*) usage_error "--package is not a package name: $TEST_PACKAGE" ;;
  esac
  if [ -n "$ANNOTATION" ] && [ -n "$TEST_CLASS" ]; then
    usage_error "--annotation and --class exclude each other"
  fi
  if [ -n "$ANNOTATION" ]; then
    STRICT_SKIPS=1 # a CI-style subset run: a setup that broke must not pass by skipping
  fi
  case "$ANNOTATION" in
    *[!A-Za-z0-9_.\$]*) usage_error "--annotation is not a class name: $ANNOTATION" ;;
  esac
  if [ "$REUSE" -eq 1 ] && [ "$KEEP" -eq 1 ]; then
    note "--keep has no effect with --reuse: this run never stops the server"
  fi
  SERVER="$server"
  SERIAL="$serial"

  SECRETS_FILE="$SECRETS_DIR/$SERVER.env"
  if [ "$REUSE" -eq 0 ] && [ "$SECRETS_DIR" != "$DEFAULT_SECRETS_DIR" ]; then
    echo "error: SECRETS_DIR must be the default ($DEFAULT_SECRETS_DIR) without --reuse: init.sh writes the credentials there" >&2
    exit 2
  fi
  if [ "$REUSE" -eq 1 ] && [ ! -f "$SECRETS_FILE" ]; then
    echo "error: no secrets file for $SERVER in $SECRETS_DIR: run its init.sh, or set SECRETS_DIR" >&2
    exit 2
  fi

  command -v docker >/dev/null 2>&1 || die "docker is not installed or not in PATH"
  [ -x "$REPO_ROOT/gradlew" ] || die "no gradlew at $REPO_ROOT: run this script from a checkout of the repository"
  if [ "$REUSE" -eq 0 ] && [ ! -f "${MANIFEST_FILE:-$ROOT/dataset/out/manifest.json}" ]; then
    echo "error: the dataset is not generated: run $ROOT/dataset/generate.sh first" >&2
    exit 2
  fi
  resolve_android_home
  resolve_adb

  # The serial must be an attached, booted device. ANDROID_SERIAL is always set for Gradle.
  state="$("$ADB" -s "$SERIAL" get-state 2>/dev/null || true)"
  if [ "$state" != "device" ]; then
    echo "error: $SERIAL is not an attached device in state 'device' (adb says: ${state:-nothing}); start the emulator first" >&2
    exit 2
  fi
  boot="$("$ADB" -s "$SERIAL" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' || true)"
  if [ "$boot" != "1" ]; then
    echo "error: $SERIAL has not finished booting (sys.boot_completed is '${boot:-empty}')" >&2
    exit 2
  fi
  case "$SERIAL" in
    emulator-*) ;;
    *) note "warning: $SERIAL is not an emulator: the tests reach the host as 10.0.2.2, which only an emulator knows" ;;
  esac
  export ANDROID_SERIAL="$SERIAL"
  # The exit trap resets this emulator's fault rules and airplane mode (emulator-NNNN only; the
  # emulator-5554 refusal above comes first, and no other serial is ever touched).
  case "$SERIAL" in
    emulator-[0-9]*) AVD_SERIAL="$SERIAL" ;;
  esac

  WORK_DIR="$(umask 077 && mktemp -d "${TMPDIR:-/tmp}/api-compat-e2e.XXXXXX")"
  : >"$WORK_DIR/patterns"

  note "server: $SERVER; serial: $SERIAL; role: $ROLE; mode: $([ "$REUSE" -eq 1 ] && echo reuse || echo fresh); keep: $KEEP; NEXTCLOUD_VARIANT: ${NEXTCLOUD_VARIANT:-(none)}"
  if [ "$REUSE" -eq 1 ]; then
    # The secrets are known already: masking starts before the first step.
    build_patterns
  fi

  if run_all; then
    exit 0
  fi
  exit 1
}

main "$@"
