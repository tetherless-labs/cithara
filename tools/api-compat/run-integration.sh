#!/usr/bin/env bash
# Integration runner (INTEG-003): starts a test server and the auxiliary
# services (podcast feed, radio stream), waits until they are really ready,
# runs the real-server integration suites against them, collects the results
# and the logs into one folder, and stops everything it started.
#
#   run-integration.sh <server|all> [--keep] [--record]
#
# Servers: navidrome gonic lms ampache nextcloud. "all" runs the five one after
# another, never two at once (they share the Compose project cithara-test).
#
# Steps per server (a failing step is noted, the later steps that make sense
# still run, and what this run started is stopped at the end unless --keep):
#   1. up.sh <server>
#   2. up.sh aux                  (feed-prep, feed, radio, radio-source: the
#                                  podcast feed http://feed/feed.xml that the
#                                  servers fetch, and the Icecast stream; the
#                                  same Compose project and network. Started
#                                  right after the server so that feed-prep
#                                  runs while the server initialises)
#   3. servers/<server>/wait.sh   (nextcloud: --liveness; init.sh waits as well)
#   4. servers/<server>/init.sh   (accounts, .secrets/<server>.env, scan)
#   5. wait-aux.sh                (feed-prep done, feed.xml and the radio
#                                  stream answer on the host ports, at most
#                                  60 s; if not, the run stops here: Gradle is
#                                  not run, so no confusing podcast failures)
#   6. wait-ready.sh <server>     (sign-in, album and song counts; its message
#                                  is printed as it is and the run stops there)
#   7. up.sh proxy                (the nginx proxy of proxy/ in front of the servers,
#                                  for INTEG024ProxySuite; then wait until the
#                                  server's proxy port, its port + 10, answers,
#                                  at most 60 s; a proxy that does not start is
#                                  an infrastructure failure, Gradle is not run)
#   8. ./gradlew testFullDebugUnitTest -PserverIt=<server> [-PserverRecord=true]
#   9. copy the skip ledger, the JUnit XML and the HTML report into the results
#      folder, then collect.sh <server> <folder> and collect.sh aux
#      <folder>/aux: logs with credentials filtered, and a final search of the
#      whole folder for secret values
#  10. down.sh proxy, down.sh aux, then down.sh <server>   (not with --keep). The
#      server's down.sh removes the shared network subsonic-test, so proxy and
#      aux go first: Compose leaves a network that another container still uses
#      and says so.
# "all": aux and the proxy are started and stopped with each server (the same steps again).
#
# Expected-results guard: a skipped case does not fail Gradle, so after
# collecting, expected_results.py compares the run's JUnit XML and skip ledger
# with the reviewed list expected-results/<label>.tsv (mode exclusive when
# CITHARA_IT_EXCLUSIVE=true, else shared). A skip that the list does not name,
# a changed skip category, an open finding that fails differently and a listed
# case that is missing from the results fail the run, with their own reason
# (distinct from a test failure and from an infrastructure failure). The label is
# the results folder name; Ampache with AMPACHE_TRANSCODE=1 uses ampache-transcode
# (its results folder is still "ampache"). Without a list the five plain servers
# fail ("no expected-results list"); a variant only warns "not checked". The
# list is written from a reviewed run with expected_results.py write (README).
#
# Results: results/<YYYY-MM-DD>/<server>/ (git-ignored) holds
#   skip-ledger.tsv   every skipped and open-finding case, with category and reason
#                     (an open finding that failed: "expected failure (F-xx): <Exception>: <message>")
#   junit/*.xml       the JUnit XML of the gate
#   html/             the Gradle HTML report (open html/index.html)
#   gradle.log        the Gradle output of the run
#   <service>.log, containers.txt, dataset.txt, notes.txt   from collect.sh
#   aux/              the same for the aux services: feed-prep.log, feed.log,
#                     radio.log, radio-source.log, containers.txt, ... (read
#                     feed.log and feed-prep.log when a podcast case fails)
# NEXTCLOUD_VARIANT=ffmpeg is honoured (taken from the environment by the other
# scripts) and gives the folder name nextcloud-ffmpeg. A run on the same day
# replaces the previous results of that folder.
#
# Exit status: 0 every server passed; 1 a failure that is not an open finding
# (a test failed, the server never became ready, a step failed, or collect.sh's
# leak check failed; on a leak the copied reports are deleted too; or the
# expected-results guard failed); 2 usage or
# configuration error (nothing was started). Open findings never fail the run:
# the suites record an expected failure in the ledger, and Gradle exits 0.
#
# Not started when containers of the project cithara-test are already running
# (the stack of someone else, aux included, or a server kept with --keep): stop
# them first (down.sh aux, down.sh <server>). Hence --keep is only for one
# server; with --keep the server, aux and the proxy all stay up.
#
# Gradle runs from the repository root (two levels above this folder). The
# Android SDK comes from ANDROID_HOME when set, else from sdk.dir in
# local.properties; the script says which. Nothing here prints a secret or a
# URL with credentials, and nothing runs curl -v.
#
# Works with bash 3.2 (macOS) and Linux. Needs docker, and what the other
# scripts need (curl, jq, ...). Run dataset/generate.sh once first: it builds the
# generator image that aux uses for ffmpeg and writes the music the feed is cut
# from.
# shellcheck source-path=SCRIPTDIR
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=lib.sh
. "$HERE/lib.sh" # ROOT (this folder), PROJECT, die, usage_error

REPO_ROOT="$(cd "$HERE/../.." && pwd)"
RUNNABLE_SERVERS="navidrome gonic lms ampache nextcloud"
SKIP_CATEGORIES="unsupported|capability not declared|needs configuration|not applicable|open finding"

# lib.sh's usage() (called by usage_error) is replaced by this script's text.
usage() {
  cat <<EOF
Usage: run-integration.sh <server|all> [--keep] [--record]

Start a test server, the aux services (podcast feed, radio stream) and the
nginx proxy (INTEG024ProxySuite), wait
until they are ready, run the real-server integration suites against them,
collect the skip ledger, the JUnit XML and HTML report and the logs (server in
results/<date>/<server>/, aux in its aux/ sub-folder), and stop all three.

Servers: ${RUNNABLE_SERVERS}, all (the five, one after another)

  --keep     do not stop the server, aux and the proxy afterwards (one server only)
  --record   pass -PserverRecord=true: the suites may write recordings
  -h, --help this text

After Gradle, the run is compared with the reviewed list
expected-results/<label>.tsv (mode exclusive when CITHARA_IT_EXCLUSIVE=true,
else shared): an unexpected skip, a changed skip category, an open finding that
fails differently or a missing case fails the run (see expected_results.py).

Exit status: 0 passed, 1 a failure that is not an open finding, 2 usage or
configuration error. Run dataset/generate.sh once first. NEXTCLOUD_VARIANT is
taken from the environment.
EOF
}

# --- state ----------------------------------------------------------------------

KEEP=0
RECORD=0
CURRENT="" # server whose containers this run started and has not stopped yet
AUX_UP=0 # 1 while the aux containers of this run may exist (set before up.sh aux)
PROXY_UP=0 # 1 while the proxy container of this run may exist (set before up.sh proxy)
RESULT_LINES=() # one line per server for the final table

# --- helpers --------------------------------------------------------------------

note() { echo "[run-integration] $*"; }

# stop_stack: stops what this run started: the proxy and aux first, then the server. The
# server's down.sh removes the shared network subsonic-test; with aux still
# attached Compose would leave it ("Resource is still in use") and nothing would
# remove it later. A failing down.sh is a warning, and the other one still runs.
stop_stack() {
  if [ "$PROXY_UP" -eq 1 ]; then
    note "stopping proxy"
    "$HERE/down.sh" proxy || echo "warning: down.sh proxy failed: stop it by hand" >&2
    PROXY_UP=0
  fi
  if [ "$AUX_UP" -eq 1 ]; then
    note "stopping aux"
    "$HERE/down.sh" aux || echo "warning: down.sh aux failed: stop it by hand" >&2
    AUX_UP=0
  fi
  if [ -n "$CURRENT" ]; then
    note "stopping $CURRENT"
    "$HERE/down.sh" "$CURRENT" || echo "warning: down.sh $CURRENT failed: stop it by hand" >&2
    CURRENT=""
  fi
}

# On any exit (also an interrupt or a die), stop what this run started, unless
# --keep. The exit status of the script is kept.
# shellcheck disable=SC2329 # called through the EXIT trap
cleanup() {
  if [ "$KEEP" -eq 0 ]; then
    stop_stack
  fi
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

# Sets ANDROID_HOME for Gradle: the environment first, then sdk.dir of local.properties.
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

# Refuses to start while containers of the shared project exist.
require_no_containers() {
  local running
  running="$(docker ps --filter "name=${PROJECT}" --format '{{.Names}}' 2>&1)" ||
    die "cannot ask Docker for the running containers: $running"
  if [ -n "$running" ]; then
    {
      echo "error: containers of the project ${PROJECT} are already running:"
      echo "  ${running//$'\n'/$'\n'  }"
      echo "Another stack is in use, or a server was kept with --keep. Never two at once:"
      echo "wait for it, or stop it with: $HERE/down.sh <target> (aux first, then the server)"
    } >&2
    return 1
  fi
}

# wait_proxy <server> [seconds]: waits until the proxy answers HTTP on the
# server's proxy port (the server's port + 10, PROXY_HTTP_PORT_<SERVER> of .env).
# Any status but 502 and 504 counts: 502 means nginx is up but does not reach the
# server. Returns 0 when it answers, 1 on the timeout (the state is printed).
wait_proxy() (
  local server="$1" limit="${2:-60}" var host port code="000" i=0
  select_target proxy # .env: BIND_ADDRESS, PROXY_HTTP_PORT_*
  var="PROXY_HTTP_PORT_$(echo "$server" | tr '[:lower:]' '[:upper:]')"
  port="${!var:-}"
  [ -n "$port" ] || { echo "error: $var is not set in .env" >&2; return 1; }
  host="${BIND_ADDRESS:-127.0.0.1}"
  [ "$host" != "0.0.0.0" ] || host="127.0.0.1"
  while [ "$i" -lt "$limit" ]; do
    code="$(curl -s -o /dev/null --max-time 3 -w '%{http_code}' "http://${host}:${port}/rest/ping.view" 2>/dev/null || true)"
    case "$code" in
      000 | 502 | 504 | "") ;;
      *)
        echo "proxy: ok (${host}:${port} answered HTTP ${code} after ${i} s)"
        return 0
        ;;
    esac
    sleep 2
    i=$((i + 2))
  done
  echo "proxy: ${host}:${port} did not answer within ${limit} s (last status ${code})" >&2
  return 1
)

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

# xml_attr <testsuite line> <attribute>: the integer value, or 0.
xml_attr() {
  local value
  value="$(printf '%s' "$1" | sed -n "s/.* $2=\"\\([0-9][0-9]*\\)\".*/\\1/p" | head -n 1)"
  echo "${value:-0}"
}

# summarise <results folder>: tests, failures, skips by category, open findings.
summarise() {
  local dir="$1" file line tests=0 skipped=0 failures=0 errors=0 found=0
  local ledger="$dir/skip-ledger.tsv" categories expected fixed
  for file in "$dir"/junit/*.xml; do
    [ -f "$file" ] || continue
    line="$(grep -m 1 -o '<testsuite [^>]*>' "$file" || true)"
    [ -n "$line" ] || continue
    found=1
    tests=$((tests + $(xml_attr "$line" tests)))
    skipped=$((skipped + $(xml_attr "$line" skipped)))
    failures=$((failures + $(xml_attr "$line" failures)))
    errors=$((errors + $(xml_attr "$line" errors)))
  done
  if [ "$found" -eq 0 ]; then
    echo "  tests: no JUnit report found"
  else
    echo "  tests: $tests, failures: $failures, errors: $errors, skipped: $skipped"
  fi
  if [ -f "$ledger" ]; then
    categories="$(awk -F '\t' -v list="$SKIP_CATEGORIES" '
      BEGIN { n = split(list, order, "|") }
      NR > 1 && NF >= 3 { count[$3]++; total++ }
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
  # Reports whether any test result exists, for the caller.
  [ "$found" -eq 1 ]
}

# remove_reports <results folder>: deletes what this script copied there.
remove_reports() {
  rm -rf -- "$1/junit" "$1/html" "$1/skip-ledger.tsv" "$1/gradle.log"
}

# expected_check <server> <label> <results folder>: the expected-results guard.
# Prints its findings (case names and categories only) and sets CHECK_RESULT to a
# line for the summary and CHECK_FAILED to 1 when the run must fail.
CHECK_RESULT=""
CHECK_FAILED=0
CHECK_OUTPUT="" # what the check printed (case names and categories only)
expected_check() {
  local server="$1" label="$2" dir="$3" mode="shared" list status=0
  CHECK_RESULT=""
  CHECK_FAILED=0
  CHECK_OUTPUT=""
  if [ "${CITHARA_IT_EXCLUSIVE:-}" = "true" ]; then
    mode="exclusive"
  fi
  list="$HERE/expected-results/$label.tsv"
  if [ ! -f "$list" ]; then
    if [ "$label" = "$server" ]; then
      CHECK_RESULT="FAIL (no expected-results list for $label: expected-results/$label.tsv)"
      CHECK_FAILED=1
    else
      CHECK_RESULT="not checked (no expected-results list for the variant $label)"
      echo "warning: expected-results/$label.tsv does not exist: this variant run is not checked for unexpected skips" >&2
    fi
    return 0
  fi
  if ! command -v python3 >/dev/null 2>&1; then
    CHECK_RESULT="FAIL (python3 is not installed: the expected-results check could not run)"
    CHECK_FAILED=1
    return 0
  fi
  echo
  note "== expected results: $label, mode $mode"
  CHECK_OUTPUT="$(python3 "$HERE/expected_results.py" check "$dir" "$label" "$mode" 2>&1)" || status=$?
  printf '%s\n' "$CHECK_OUTPUT"
  case "$status" in
    0) CHECK_RESULT="passed ($label, mode $mode)" ;;
    1)
      CHECK_RESULT="FAIL (unexpected skips or missing cases, $label, mode $mode: see the lines above)"
      CHECK_FAILED=1
      ;;
    *)
      CHECK_RESULT="FAIL (the check could not run, exit $status)"
      CHECK_FAILED=1
      ;;
  esac
}

# run_server <server>: the whole sequence. Returns 0 when the server passed.
# The reason of a failure is left in FAIL_REASON.
FAIL_REASON=""
run_server() {
  local server="$1" folder_name date dir gradle_args gradle_status=0 start="$SECONDS"
  local results_src reports_src ok=1 ledger_src aux_dir
  FAIL_REASON=""
  CHECK_FAILED=0
  CHECK_OUTPUT=""
  folder_name="$server"
  if [ "$server" = "nextcloud" ] && [ -n "${NEXTCLOUD_VARIANT:-}" ]; then
    folder_name="nextcloud-${NEXTCLOUD_VARIANT}"
  fi
  date="$(date +%Y-%m-%d)"
  dir="$ROOT/results/$date/$folder_name"
  aux_dir="$dir/aux"
  results_src="$REPO_ROOT/app/build/test-results/server-integration/$server"
  reports_src="$REPO_ROOT/app/build/reports/server-integration/$server"

  echo
  note "################ $server ################"
  if ! require_no_containers; then
    FAIL_REASON="containers of ${PROJECT} are already running"
    return 1
  fi

  mkdir -p "$dir"
  remove_reports "$dir"
  # The aux logs of an older run of this folder are not this run's either.
  rm -rf -- "$aux_dir"
  # A stale ledger or report of an older run must never be collected as this run's.
  rm -rf -- "$results_src" "$reports_src"

  CURRENT="$server"
  local wait_args=()
  if [ "$server" = "nextcloud" ]; then
    wait_args=(--liveness)
  fi

  # Order: the server, then aux right after it (feed-prep cuts the episodes
  # while the server initialises, which takes longest on Nextcloud), then the
  # server's wait and init, then the wait for aux (it has had that whole time),
  # then wait-ready. Everything is ready before Gradle starts, and the feed is
  # up before any server is asked to fetch it.
  local reached=1
  if ! run_step "up.sh $server" "$HERE/up.sh" "$server"; then
    reached=0
    FAIL_REASON="the server did not start or initialise"
  fi
  if [ "$reached" -eq 1 ]; then
    # Set before the call: a failed up.sh may have left containers to remove.
    AUX_UP=1
    if ! run_step "up.sh aux" "$HERE/up.sh" aux; then
      reached=0
      FAIL_REASON="the aux services did not start (podcast feed, radio stream)"
    fi
  fi
  if [ "$reached" -eq 1 ]; then
    if ! { run_step "wait.sh $server" "$HERE/servers/$server/wait.sh" ${wait_args[@]+"${wait_args[@]}"} &&
      run_step "init.sh $server" "$HERE/servers/$server/init.sh"; }; then
      reached=0
      FAIL_REASON="the server did not start or initialise"
    fi
  fi
  if [ "$reached" -eq 1 ]; then
    if ! run_step "wait-aux.sh" "$HERE/wait-aux.sh"; then
      reached=0
      FAIL_REASON="the aux services did not start (podcast feed, radio stream): message of wait-aux.sh above, logs in aux/"
    fi
  fi

  if [ "$reached" -eq 1 ]; then
    if ! run_step "wait-ready.sh $server" "$HERE/wait-ready.sh" "$server"; then
      reached=0
      FAIL_REASON="the server never became ready (message of wait-ready.sh above)"
    fi
  fi

  if [ "$reached" -eq 1 ]; then
    # Set before the call: a failed up.sh may have left containers to remove.
    PROXY_UP=1
    if ! { run_step "up.sh proxy" "$HERE/up.sh" proxy &&
      run_step "wait for the proxy" wait_proxy "$server"; }; then
      reached=0
      FAIL_REASON="the proxy did not start or does not reach the server (INTEG024ProxySuite needs it): infrastructure"
    fi
  fi

  if [ "$reached" -eq 1 ]; then
    gradle_args=(--console=plain testFullDebugUnitTest "-PserverIt=$server")
    if [ "$RECORD" -eq 1 ]; then
      gradle_args+=("-PserverRecord=true")
    fi
    echo
    note "== ./gradlew ${gradle_args[*]}"
    # tee keeps the exit status of Gradle in PIPESTATUS; the log is checked for leaks by collect.sh
    set +e
    (cd "$REPO_ROOT" && ./gradlew "${gradle_args[@]}") 2>&1 | tee "$dir/gradle.log"
    gradle_status=${PIPESTATUS[0]}
    set -e
    if [ "$gradle_status" -ne 0 ]; then
      note "Gradle failed (exit $gradle_status): a test failed that is not an open finding, or the build failed"
      FAIL_REASON="Gradle exit $gradle_status"
    fi
  fi

  # Collect whatever exists, also after a failure: the logs explain it.
  echo
  note "== collecting into $dir"
  ledger_src="$results_src/skip-ledger.tsv"
  if [ -f "$ledger_src" ]; then
    cp -- "$ledger_src" "$dir/skip-ledger.tsv"
  fi
  if [ -d "$results_src" ]; then
    mkdir -p "$dir/junit"
    local x
    for x in "$results_src"/*.xml; do
      [ -f "$x" ] && cp -- "$x" "$dir/junit/"
    done
  fi
  if [ -d "$reports_src" ]; then
    cp -R -- "$reports_src" "$dir/html"
  fi
  if ! "$HERE/collect.sh" "$server" "$dir"; then
    ok=0
    remove_reports "$dir"
    FAIL_REASON="collect.sh failed or found a leak; the copied reports were deleted"
    note "$FAIL_REASON"
  fi
  # The aux logs go to <results>/aux/: a separate folder, so that collect.sh aux
  # does not overwrite the server's containers.txt, dataset.txt and notes.txt,
  # and has its own leak check (collect.sh removes a file it wrote that leaks).
  if [ "$AUX_UP" -eq 1 ] && ! "$HERE/collect.sh" aux "$aux_dir"; then
    ok=0
    remove_reports "$dir"
    FAIL_REASON="collect.sh aux failed or found a leak; the copied reports were deleted"
    note "$FAIL_REASON"
  fi

  # The expected-results guard: only on reports that were kept (no leak), and
  # only when there is a result to compare (a run that stopped before Gradle has
  # none: its own reason is already set). Gradle's failure keeps its reason.
  local check_label="$folder_name" check_line="not run"
  if [ "$server" = "ampache" ] && [ "${AMPACHE_TRANSCODE:-}" = "1" ]; then
    check_label="ampache-transcode"
  fi
  if [ "$ok" -eq 1 ] && [ -d "$dir/junit" ]; then
    expected_check "$server" "$check_label" "$dir"
    check_line="$CHECK_RESULT"
    if [ "$CHECK_FAILED" -eq 1 ] && [ -z "$FAIL_REASON" ]; then
      case "$CHECK_RESULT" in
        "FAIL (no expected-results list"*) FAIL_REASON="no expected-results list for $check_label" ;;
        "FAIL (unexpected skips"*) FAIL_REASON="expected-results check failed: unexpected skips or missing cases (see above)" ;;
        *) FAIL_REASON="expected-results check failed: ${CHECK_RESULT#FAIL (}"; FAIL_REASON="${FAIL_REASON%)}" ;;
      esac
    fi
  fi

  if [ "$KEEP" -eq 0 ]; then
    # proxy and aux first, then the server (stop_stack); a down.sh failure is a warning.
    stop_stack
  else
    note "--keep: $server, aux and the proxy stay up (stop them with: $HERE/down.sh proxy, $HERE/down.sh aux, then $HERE/down.sh $server)"
    AUX_UP=0
    PROXY_UP=0
    CURRENT=""
  fi

  echo
  note "---- summary: $server ----"
  if [ "$ok" -eq 1 ]; then
    if ! summarise "$dir"; then
      if [ -z "$FAIL_REASON" ]; then
        FAIL_REASON="no JUnit report was produced"
      fi
    fi
  else
    echo "  (reports deleted: see above)"
  fi
  echo "  expected-results check: $check_line"
  # The first problems again, so that the summary (the workflow shows only this block) names them.
  if [ "$CHECK_FAILED" -eq 1 ] && [ "$ok" -eq 1 ]; then
    printf '%s\n' "$CHECK_OUTPUT" | grep '^FAIL' | head -n 20 | sed 's/^/    /' || true
  fi
  echo "  elapsed: $((SECONDS - start)) s"
  echo "  results: $dir"
  if [ -n "$FAIL_REASON" ]; then
    echo "  RESULT: FAIL ($FAIL_REASON)"
    return 1
  fi
  echo "  RESULT: PASS"
  return 0
}

# --- main -----------------------------------------------------------------------

main() {
  local target="" arg server status=0 servers

  for arg in "$@"; do
    case "$arg" in
      -h | --help)
        usage
        exit 0
        ;;
      --keep) KEEP=1 ;;
      --record) RECORD=1 ;;
      -*) usage_error "unknown option: $arg" ;;
      *)
        [ -z "$target" ] || usage_error "unexpected argument: $arg"
        target="$arg"
        ;;
    esac
  done
  [ -n "$target" ] || usage_error "missing server"

  if [ "$target" = "all" ]; then
    servers="$RUNNABLE_SERVERS"
    [ "$KEEP" -eq 0 ] || usage_error "--keep makes no sense with all (the next server could not start); name one server"
  else
    case " $RUNNABLE_SERVERS " in
      *" $target "*) servers="$target" ;;
      *) usage_error "unknown server: $target (one of: $RUNNABLE_SERVERS, all)" ;;
    esac
  fi

  command -v docker >/dev/null 2>&1 || die "docker is not installed or not in PATH"
  [ -x "$REPO_ROOT/gradlew" ] || die "no gradlew at $REPO_ROOT: run this script from a checkout of the repository"
  if [ ! -f "$ROOT/dataset/out/manifest.json" ]; then
    echo "error: the dataset is not generated: run $ROOT/dataset/generate.sh first" >&2
    exit 2
  fi
  resolve_android_home
  note "servers: $servers; keep: $KEEP; record: $RECORD; NEXTCLOUD_VARIANT: ${NEXTCLOUD_VARIANT:-(none)}"

  for server in $servers; do
    if run_server "$server"; then
      RESULT_LINES+=("$server: PASS")
    else
      status=1
      RESULT_LINES+=("$server: FAIL ($FAIL_REASON)")
    fi
  done

  echo
  note "================ overall ================"
  for arg in "${RESULT_LINES[@]}"; do
    echo "  $arg"
  done
  exit "$status"
}

main "$@"
