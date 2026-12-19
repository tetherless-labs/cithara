#!/usr/bin/env bash
# A throw-away test emulator for the offline e2e suite (OUX-4.04), built with the Android SDK's own tools only: sdkmanager, avdmanager
# and emulator. No third-party GitHub Action. Meant for the hosted `ubuntu-latest` runner of .github/workflows/offline-suite.yml, and
# runnable by hand on a Linux machine with KVM.
#
#   ci-emulator.sh start [--allow-macos]   create the AVD, boot it headless, wait for the boot, set the AVD up, check that it is
#                                          ready and usable, print the serial
#   ci-emulator.sh check [--allow-macos]   only the readiness check (step 5), against the already running emulator of the port
#   ci-emulator.sh stop                    save the run's ANR and crash events, then shut the emulator down (adb emu kill)
#   ci-emulator.sh -h | --help
#
# `start` prints exactly one line on standard output, the serial (emulator-5560 by default), and everything else on standard error, so
#   serial="$(tools/api-compat/ci-emulator.sh start)"
# works. When GITHUB_OUTPUT is set it also appends `serial=<serial>` there. `check` prints nothing on standard output.
#
# What start does:
#   1. Checks the host: Linux with a usable /dev/kvm. On a hosted runner enable KVM for the runner user first with the udev rule
#      GitHub documents:
#        echo 'KERNEL=="kvm", GROUP="kvm", MODE="0666", OPTIONS+="static_node=kvm"' | sudo tee /etc/udev/rules.d/99-kvm4all.rules
#        sudo udevadm control --reload-rules && sudo udevadm trigger --name-match=kvm
#   2. Installs the system image `system-images;android-<API>;google_apis;x86_64`, the emulator and the platform tools with sdkmanager
#      (licences accepted), and creates the AVD with avdmanager. A `google_apis` image (not `google_apis_playstore`) because the
#      suite needs `su`: E2E018Test puts firewall rules in through it, and the fault-proxy cases use `adb root`.
#   3. Starts `emulator -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader_indirect -port <port>` in the background, in
#      its own session so that it outlives the step that started it, and waits for `sys.boot_completed` (and for the package manager).
#   4. Sets the AVD up for UI Automator: screen awake (`svc power stayon true`, a very long screen-off timeout), the keyguard
#      dismissed, the three animation scales 0, the soft keyboard not shown for a hardware keyboard, and `adb root`. No MENU key press:
#      it reaches the launcher and opens its options popup.
#   5. The readiness check (also `check`), polled every 2 s for at most CI_EMULATOR_READY_TIMEOUT seconds. Ready when, in one poll:
#      the boot animation is stopped (or the property is empty); the keyguard is not showing; the focused window is the home app's
#      (resolved once with `cmd package resolve-activity`); and `cmd activity wait-for-broadcast-idle` has returned (bounded by the
#      time left; skipped with a note when the host has no `timeout` or the command is unsupported), after which the focus is
#      checked once more. A blocking dialog is a focused window titled `Application Not Responding: <process>` or
#      `Application Error: <process>`. Only an ANR of exactly the home app (never a package starting with com.gesaracino.cithara) is
#      handled, and at most once per check: evidence, `am force-stop <home app>`, `am start -W` of the home intent, keep polling.
#      Any other blocking dialog (another process, a crash, Cithara, a second launcher ANR) is never dismissed: the check fails with
#      the dialog kind and process and the evidence. At the deadline it fails with the last value of each condition. No global
#      setting is changed (hide_error_dialogs, anr_show_background, ...) and CLOSE_SYSTEM_DIALOGS is never sent.
#
# Evidence, in CI_EMULATOR_EVIDENCE_DIR (default results/ci-emulator next to this script; tools/api-compat/results/ is git-ignored and
# uploaded by the workflow): readiness.txt (one appended line per check: time, serial, API, home app, focus, keyguard, boot animation,
# broadcast idle, launcher ANRs handled, elapsed, outcome); after a launcher ANR, a blocking dialog or a timeout also a screenshot and
# the sanitized events (events-<label>-<time>.txt); `stop` writes events-at-stop.txt. Sanitized events are the am_anr and am_crash
# lines of the events log reduced to time, kind, pid, process and the reason up to its first " (" (am_anr) or the exception class
# (am_crash): never the message, file or line, which may hold app data.
#
# The port is NEVER 5554: that serial is the developer's own emulator, and run-e2e.sh refuses it (a connected run uninstalls the app
# on its device). The default is 5560, the port of the other test AVDs (serial emulator-5560).
#
# macOS guard: the developer's Mac has its own AVDs (arm64 images, the developer's emulator on 5554), and this script would add an
# x86_64 AVD it cannot run. On macOS it refuses to start unless asked explicitly, with `--allow-macos` or CI_EMULATOR_ALLOW_MACOS=1
# (and then CI_EMULATOR_ABI=arm64-v8a is usually needed as well). `stop` is always allowed.
#
# Environment (all optional):
#   CI_EMULATOR_API           API level of the image (default 35)
#   CI_EMULATOR_ABI           image ABI (default x86_64)
#   CI_EMULATOR_PORT          console port, even, 5556..5584 (default 5560; 5554 is refused)
#   CI_EMULATOR_AVD           AVD name (default cithara_ci); an AVD of that name is deleted and created again
#   CI_EMULATOR_BOOT_TIMEOUT  seconds to wait for the boot (default 600)
#   CI_EMULATOR_READY_TIMEOUT seconds for the readiness check (default 300)
#   CI_EMULATOR_EVIDENCE_DIR  folder of the readiness evidence (default <this script's folder>/results/ci-emulator)
#   CI_EMULATOR_LOG           the emulator's own log (default $TMPDIR/ci-emulator-<port>.log)
#   CI_EMULATOR_RAM, CI_EMULATOR_CORES   memory in MB (default 3072) and cores (default 2) of the AVD
#   ANDROID_HOME / ANDROID_SDK_ROOT       the Android SDK, with cmdline-tools (sdkmanager, avdmanager)
#
# Exit status: 0 done, 1 a step failed or the emulator is not ready, 2 usage or configuration error (nothing started).
#
# Works with bash 3.2 and Linux. Nothing here prints a secret.
set -euo pipefail

API="${CI_EMULATOR_API:-35}"
ABI="${CI_EMULATOR_ABI:-x86_64}"
PORT="${CI_EMULATOR_PORT:-5560}"
AVD_NAME="${CI_EMULATOR_AVD:-cithara_ci}"
BOOT_TIMEOUT="${CI_EMULATOR_BOOT_TIMEOUT:-600}"
READY_TIMEOUT="${CI_EMULATOR_READY_TIMEOUT:-300}"
EVIDENCE_DIR="${CI_EMULATOR_EVIDENCE_DIR:-$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/results/ci-emulator}"
RAM="${CI_EMULATOR_RAM:-3072}"
CORES="${CI_EMULATOR_CORES:-2}"
FORBIDDEN_PORT="5554"
ALLOW_MACOS="${CI_EMULATOR_ALLOW_MACOS:-0}"

note() { echo "[ci-emulator] $*" >&2; }
die() {
  echo "error: $*" >&2
  exit 1
}
usage() {
  sed -n '2,/^set -euo/p' "${BASH_SOURCE[0]}" | sed -e '$d' -e 's/^# \{0,1\}//' >&2
}
usage_error() {
  echo "error: $*" >&2
  echo "usage: ci-emulator.sh start [--allow-macos] | check [--allow-macos] | stop | --help" >&2
  exit 2
}

SERIAL="emulator-$PORT"
case "$PORT" in
  '' | *[!0-9]*) usage_error "CI_EMULATOR_PORT is not a number: $PORT" ;;
esac
if [ "$PORT" = "$FORBIDDEN_PORT" ]; then
  echo "error: refusing port $FORBIDDEN_PORT: emulator-$FORBIDDEN_PORT is the developer's own emulator" >&2
  exit 2
fi
if [ "$PORT" -lt 5556 ] || [ "$PORT" -gt 5584 ] || [ $((PORT % 2)) -ne 0 ]; then
  usage_error "CI_EMULATOR_PORT must be an even port from 5556 to 5584: $PORT"
fi
case "$API$ABI$AVD_NAME" in
  *[!A-Za-z0-9_.-]*) usage_error "CI_EMULATOR_API, _ABI and _AVD take letters, digits, '_', '.' and '-' only" ;;
esac
case "$BOOT_TIMEOUT$READY_TIMEOUT$RAM$CORES" in
  '' | *[!0-9]*) usage_error "CI_EMULATOR_BOOT_TIMEOUT, _READY_TIMEOUT, _RAM and _CORES are numbers" ;;
esac

# Sets SDK, SDKMANAGER, AVDMANAGER, EMULATOR and ADB.
resolve_sdk() {
  SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
  [ -n "$SDK" ] && [ -d "$SDK" ] || die "no Android SDK: set ANDROID_HOME (the hosted runner sets it)"
  SDKMANAGER="$(command -v sdkmanager || true)"
  [ -n "$SDKMANAGER" ] || SDKMANAGER="$SDK/cmdline-tools/latest/bin/sdkmanager"
  AVDMANAGER="$(command -v avdmanager || true)"
  [ -n "$AVDMANAGER" ] || AVDMANAGER="$SDK/cmdline-tools/latest/bin/avdmanager"
  [ -x "$SDKMANAGER" ] || die "sdkmanager not found: install the SDK command-line tools"
  [ -x "$AVDMANAGER" ] || die "avdmanager not found: install the SDK command-line tools"
  ADB="$(command -v adb || true)"
  [ -n "$ADB" ] || ADB="$SDK/platform-tools/adb"
  EMULATOR="$SDK/emulator/emulator"
}

adb_s() { "$ADB" -s "$SERIAL" "$@"; }

# True when $SERIAL is listed by `adb devices` (in any state).
attached() { "$ADB" devices 2>/dev/null | awk -v s="$SERIAL" '$1 == s { found = 1 } END { exit !found }'; }

# bounded <seconds> <command...>: with `timeout` when the host has it, else without a bound.
bounded() {
  local secs="$1"
  shift
  if command -v timeout >/dev/null 2>&1; then
    timeout "$secs" "$@"
  else
    "$@"
  fi
}

# The am_anr and am_crash lines of the events log, reduced to what holds no app data: date, time, kind, pid, process, and for
# am_anr the reason up to its first " (" (and its first comma), for am_crash the exception class. The fields are
# (user, pid, process, flags, reason, ...) for am_anr and (pid, user, process, flags, exception class, message, ...) for am_crash;
# the message, file and line are dropped.
sanitized_events() {
  adb_s logcat -b events -d 2>/dev/null | tr -d '\r' | awk '
    function cut(s, sep, p) { p = index(s, sep); return p ? substr(s, 1, p - 1) : s }
    { kind = $6; sub(/:$/, "", kind) }
    kind == "am_anr" || kind == "am_crash" {
      p = index($0, "[")
      if (!p) next
      rest = substr($0, p + 1)
      n = 0
      while (n < 4) {
        c = index(rest, ",")
        if (!c) break
        f[++n] = substr(rest, 1, c - 1)
        rest = substr(rest, c + 1)
      }
      if (n < 4) next
      if (kind == "am_anr") detail = cut(cut(cut(rest, " ("), ","), "]")
      else detail = cut(cut(rest, ","), "]")
      print $1, $2, kind, "pid=" (kind == "am_crash" ? f[1] : f[2]), "process=" f[3], detail
    }'
}

# Saves the sanitized events of the run as events-at-stop.txt. Never fails.
save_stop_events() {
  local out="$EVIDENCE_DIR/events-at-stop.txt" events count=0
  mkdir -p "$EVIDENCE_DIR" 2>/dev/null || return 0
  if [ "$("$ADB" -s "$SERIAL" get-state 2>/dev/null || true)" != "device" ]; then
    echo "unavailable: $SERIAL was not online" >"$out" 2>/dev/null || true
    note "$SERIAL is not online: no events saved"
    return 0
  fi
  events="$(sanitized_events || true)"
  if [ -n "$events" ]; then
    printf '%s\n' "$events" >"$out" 2>/dev/null || return 0
    count="$(printf '%s\n' "$events" | wc -l | tr -d ' ')"
  else
    echo "none: no am_anr or am_crash event" >"$out" 2>/dev/null || return 0
  fi
  note "$count ANR/crash event(s) of the run saved to $out"
}

stop_emulator() {
  resolve_sdk
  if [ -x "$ADB" ] && attached; then
    save_stop_events || true
    note "stopping $SERIAL"
    adb_s emu kill >/dev/null 2>&1 || true
    local i=0
    while [ "$i" -lt 30 ] && attached; do
      sleep 1
      i=$((i + 1))
    done
  else
    note "$SERIAL is not running"
  fi
}

# On macOS refuses (exit 2) unless it was asked for explicitly. `start` builds an AVD, `check` may force-stop the launcher.
guard_macos() {
  if [ "$(uname -s)" = "Darwin" ] && [ "$ALLOW_MACOS" != "1" ]; then
    echo "error: this is macOS: the developer's Mac has its own AVDs and this script builds and checks a CI emulator; refusing." >&2
    echo "       Pass --allow-macos (or CI_EMULATOR_ALLOW_MACOS=1) to run it anyway, usually with CI_EMULATOR_ABI=arm64-v8a." >&2
    exit 2
  fi
}

check_host() {
  case "$(uname -s)" in
    Linux) ;;
    Darwin)
      guard_macos
      note "macOS allowed explicitly"
      return 0
      ;;
    *) die "unsupported host: $(uname -s)" ;;
  esac
  if [ "$ABI" = "x86_64" ] || [ "$ABI" = "x86" ]; then
    [ -e /dev/kvm ] || die "no /dev/kvm: the x86_64 emulator needs KVM (see the udev rule in this script's header)"
    [ -r /dev/kvm ] && [ -w /dev/kvm ] || die "/dev/kvm is not readable and writable for $(id -un): add the udev rule of this script's header"
  fi
}

create_avd() {
  local image="system-images;android-${API};google_apis;${ABI}" config
  note "installing $image, emulator, platform-tools"
  yes 2>/dev/null | "$SDKMANAGER" --licenses >/dev/null 2>&1 || true
  "$SDKMANAGER" --install "$image" "emulator" "platform-tools" >&2 || die "sdkmanager could not install $image"
  [ -x "$SDK/emulator/emulator" ] || die "the emulator is not at $SDK/emulator/emulator after sdkmanager"
  ADB="$SDK/platform-tools/adb"
  [ -x "$ADB" ] || die "adb is not at $ADB after sdkmanager"

  # One explicit AVD folder for avdmanager, the emulator and the config.ini lookup below: avdmanager writes under
  # $XDG_CONFIG_HOME/.android/avd when that folder exists (a hosted Ubuntu runner sets XDG_CONFIG_HOME), not under
  # $HOME/.android/avd. ANDROID_AVD_HOME (documented: the folder of all AVD files, searched first) already set by the caller wins.
  export ANDROID_AVD_HOME="${ANDROID_AVD_HOME:-${ANDROID_USER_HOME:-$HOME/.android}/avd}"
  mkdir -p "$ANDROID_AVD_HOME"
  note "creating AVD $AVD_NAME"
  "$AVDMANAGER" delete avd -n "$AVD_NAME" >/dev/null 2>&1 || true
  echo "no" | "$AVDMANAGER" create avd -n "$AVD_NAME" -k "$image" -d pixel_6 --force >&2 || die "avdmanager could not create $AVD_NAME"

  config="$ANDROID_AVD_HOME/$AVD_NAME.avd/config.ini"
  [ -f "$config" ] || die "no AVD config at $config"
  # Later lines win in config.ini: the settings the suite needs. No sound, no camera, no sensors it does not use; a fixed RAM
  # and core count so a runner's size does not change the result; a disk big enough for the dataset's downloads.
  {
    echo "hw.ramSize=$RAM"
    echo "hw.cpu.ncore=$CORES"
    echo "disk.dataPartition.size=6G"
    echo "hw.keyboard=yes"
    echo "hw.audioInput=no"
    echo "hw.audioOutput=no"
    echo "hw.camera.back=none"
    echo "hw.camera.front=none"
    echo "showDeviceFrame=no"
  } >>"$config"
}

start_emulator() {
  local log="${CI_EMULATOR_LOG:-${TMPDIR:-/tmp}/ci-emulator-$PORT.log}" i=0 state boot
  if attached; then
    die "$SERIAL is already attached: stop it first (ci-emulator.sh stop); this script never reuses a running emulator"
  fi
  note "starting $AVD_NAME on port $PORT (log: $log)"
  # Its own session and no controlling terminal: the emulator keeps running after this script and the step that ran it end.
  local detach=(nohup)
  if command -v setsid >/dev/null 2>&1; then
    detach=(nohup setsid)
  fi
  "${detach[@]}" "$EMULATOR" -avd "$AVD_NAME" -port "$PORT" -no-window -no-audio -no-boot-anim -no-snapshot -no-metrics \
    -gpu swiftshader_indirect -memory "$RAM" >"$log" 2>&1 </dev/null &
  EMULATOR_PID=$!
  disown "$EMULATOR_PID" 2>/dev/null || true

  note "waiting for $SERIAL (at most ${BOOT_TIMEOUT} s)"
  while [ "$i" -lt "$BOOT_TIMEOUT" ]; do
    if ! kill -0 "$EMULATOR_PID" 2>/dev/null; then
      tail -n 30 "$log" >&2 || true
      die "the emulator exited during the boot (log above)"
    fi
    state="$("$ADB" -s "$SERIAL" get-state 2>/dev/null || true)"
    if [ "$state" = "device" ]; then
      boot="$(adb_s shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' || true)"
      if [ "$boot" = "1" ] && adb_s shell pm path android >/dev/null 2>&1; then
        note "booted after about $i s"
        return 0
      fi
    fi
    sleep 2
    i=$((i + 2))
  done
  tail -n 30 "$log" >&2 || true
  die "$SERIAL did not finish booting within ${BOOT_TIMEOUT} s (log above)"
}

configure_avd() {
  note "setting the AVD up (screen awake, animations off)"
  adb_s shell svc power stayon true >/dev/null
  adb_s shell settings put system screen_off_timeout 2147483647 >/dev/null
  adb_s shell settings put global window_animation_scale 0 >/dev/null
  adb_s shell settings put global transition_animation_scale 0 >/dev/null
  adb_s shell settings put global animator_duration_scale 0 >/dev/null
  adb_s shell settings put secure show_ime_with_hard_keyboard 0 >/dev/null
  adb_s shell input keyevent KEYCODE_WAKEUP >/dev/null 2>&1 || true
  adb_s shell wm dismiss-keyguard >/dev/null 2>&1 || true
  # The suite and the fault-proxy cases use su and adb root (a google_apis image allows both).
  adb_s root >/dev/null 2>&1 || note "warning: adb root failed: the cases that need su will skip"
  "$ADB" -s "$SERIAL" wait-for-device
  adb_s shell getprop sys.boot_completed >/dev/null
  note "API $(adb_s shell getprop ro.build.version.sdk | tr -d '\r'), $(adb_s shell getprop ro.product.cpu.abi | tr -d '\r'), animation scales $(adb_s shell settings get global window_animation_scale | tr -d '\r')/$(adb_s shell settings get global transition_animation_scale | tr -d '\r')/$(adb_s shell settings get global animator_duration_scale | tr -d '\r')"
}

# Appends one line to readiness.txt from the R_* values of check_ready. Never fails.
record_readiness() {
  local outcome="$1" api
  mkdir -p "$EVIDENCE_DIR" 2>/dev/null || return 0
  api="$(adb_s shell getprop ro.build.version.sdk 2>/dev/null | tr -d '\r' || true)"
  printf '%s serial=%s api=%s home=%s outcome=%s elapsed=%ss launcher_anrs_handled=%s boot_anim=%s keyguard=%s broadcast_idle=%s focus=%s\n' \
    "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$SERIAL" "${api:-?}" "${R_HOME:-?}" "$outcome" "${R_ELAPSED:-0}" "${R_HANDLED:-0}" \
    "${R_ANIM:-?}" "${R_KEYGUARD:-?}" "${R_IDLE:-?}" "${R_FOCUS:-?}" >>"$EVIDENCE_DIR/readiness.txt" 2>/dev/null || true
}

# write_evidence <label>: a screenshot and the sanitized events, in the evidence folder. Sets EVIDENCE_NOTE. Never fails.
write_evidence() {
  local label="$1" ts shot events
  EVIDENCE_NOTE="$EVIDENCE_DIR/readiness.txt"
  if ! mkdir -p "$EVIDENCE_DIR" 2>/dev/null; then
    note "warning: cannot create $EVIDENCE_DIR: no evidence saved"
    return 0
  fi
  ts="$(date -u +%Y%m%dT%H%M%SZ)"
  shot="$EVIDENCE_DIR/screenshot-$label-$ts.png"
  events="$EVIDENCE_DIR/events-$label-$ts.txt"
  if bounded 20 "$ADB" -s "$SERIAL" exec-out screencap -p >"$shot" 2>/dev/null && [ -s "$shot" ]; then
    EVIDENCE_NOTE="$EVIDENCE_NOTE, $shot"
  else
    rm -f "$shot"
    note "warning: no screenshot taken"
  fi
  sanitized_events >"$events" 2>/dev/null || true
  [ -s "$events" ] || echo "none: no am_anr or am_crash event" >"$events" 2>/dev/null || true
  EVIDENCE_NOTE="$EVIDENCE_NOTE, $events"
}

# fail_ready <label> <outcome> <message>: evidence, record, error.
fail_ready() {
  write_evidence "$1"
  record_readiness "$2"
  die "$3 Evidence: $EVIDENCE_NOTE"
}

# The readiness check: see the header, step 5.
check_ready() {
  local start="$SECONDS" remaining rc dump line title kind proc home_line reason
  R_HOME="" R_ANIM="" R_KEYGUARD="" R_IDLE="pending" R_FOCUS="" R_HANDLED=0 R_ELAPSED=0
  note "checking that $SERIAL is ready (at most ${READY_TIMEOUT} s)"

  home_line="$(adb_s shell cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME 2>/dev/null |
    tr -d '\r' | tail -n 1 || true)"
  R_HOME="${home_line%%/*}"
  case "$R_HOME" in
    '' | *[!A-Za-z0-9_.]*)
      R_HOME="${R_HOME:-?}"
      R_ELAPSED=$((SECONDS - start))
      fail_ready home-unresolved "failed: home app not resolved" "the home app of $SERIAL could not be resolved (cmd package resolve-activity printed '${home_line:-nothing}')."
      ;;
  esac

  while :; do
    R_ELAPSED=$((SECONDS - start))
    dump="$(adb_s shell dumpsys window 2>/dev/null | tr -d '\r' || true)"
    line="$(printf '%s\n' "$dump" | grep -m1 'mCurrentFocus=' || true)"
    title=""
    case "$line" in
      *'Window{'*)
        title="${line#*Window\{}"
        title="${title#* }"
        title="${title#* }"
        title="${title%\}*}"
        ;;
    esac
    R_FOCUS="${title:-null}"
    line="$(printf '%s\n' "$dump" | grep -m1 'isKeyguardShowing=' || true)"
    R_KEYGUARD="${line#*isKeyguardShowing=}"
    R_KEYGUARD="${R_KEYGUARD%% *}"
    [ -n "$line" ] || R_KEYGUARD="unknown"
    R_ANIM="$(adb_s shell getprop init.svc.bootanim 2>/dev/null | tr -d '\r' || true)"
    R_ANIM="${R_ANIM:-empty}"

    kind=""
    proc=""
    case "$title" in
      "Application Not Responding: "*)
        kind="Application Not Responding"
        proc="${title#*: }"
        ;;
      "Application Error: "*)
        kind="Application Error"
        proc="${title#*: }"
        ;;
    esac

    if [ -n "$kind" ]; then
      case "$proc" in
        com.gesaracino.cithara*) reason="it belongs to Cithara: Cithara's own crashes and ANRs are never dismissed" ;;
        *)
          if [ "$kind" != "Application Not Responding" ]; then
            reason="only an ANR of the home app is handled, and a crash dialog never is"
          elif [ "$proc" != "$R_HOME" ]; then
            reason="only an ANR of the home app ($R_HOME) is handled"
          elif [ "$R_HANDLED" -ge 1 ]; then
            reason="the home app's ANR was already handled once in this check (force-stop and restart did not help)"
          else
            reason=""
          fi
          ;;
      esac
      case "$R_HOME" in
        com.gesaracino.cithara*) reason="the home app is Cithara: Cithara's own crashes and ANRs are never dismissed" ;;
      esac
      if [ -n "$reason" ]; then
        fail_ready blocking-dialog "failed: blocking dialog" "blocking system dialog on $SERIAL: '$kind' of process '$proc'. It was not dismissed: $reason."
      fi
      # The home app's first ANR: stop its process (the dialog goes with it) and start the home screen again.
      write_evidence launcher-anr
      note "the home app $R_HOME is not responding: evidence in $EVIDENCE_NOTE; stopping it and starting the home screen again (once)"
      adb_s shell am force-stop "$R_HOME" >/dev/null 2>&1 || true
      bounded 30 "$ADB" -s "$SERIAL" shell am start -W -a android.intent.action.MAIN -c android.intent.category.HOME >/dev/null 2>&1 || true
      R_HANDLED=$((R_HANDLED + 1))
      R_IDLE="pending"
    elif { [ "$R_ANIM" = "stopped" ] || [ "$R_ANIM" = "empty" ]; } && [ "$R_KEYGUARD" = "false" ] &&
      [ -n "$title" ] && [ "${title%%/*}" = "$R_HOME" ]; then
      if [ "$R_IDLE" = "pending" ]; then
        remaining=$((READY_TIMEOUT - (SECONDS - start)))
        if [ "$remaining" -lt 1 ]; then
          R_IDLE="timed out"
        elif command -v timeout >/dev/null 2>&1; then
          rc=0
          timeout "$remaining" "$ADB" -s "$SERIAL" shell cmd activity wait-for-broadcast-idle >/dev/null 2>&1 || rc=$?
          if [ "$rc" -eq 0 ]; then
            R_IDLE="idle"
          elif [ "$rc" -eq 124 ]; then
            R_IDLE="timed out"
          else
            R_IDLE="skipped (command failed, status $rc)"
            note "wait-for-broadcast-idle is not usable here (status $rc): treated as satisfied"
          fi
        else
          R_IDLE="skipped (no timeout command)"
          note "no timeout command on this host: wait-for-broadcast-idle not run, treated as satisfied"
        fi
        # The focus is checked again in the next poll before declaring ready.
      elif [ "$R_IDLE" != "timed out" ]; then
        R_ELAPSED=$((SECONDS - start))
        record_readiness ready
        note "ready after about ${R_ELAPSED} s: home app $R_HOME in focus, keyguard $R_KEYGUARD, boot animation $R_ANIM, broadcast idle: $R_IDLE, launcher ANRs handled: $R_HANDLED"
        return 0
      fi
    fi

    R_ELAPSED=$((SECONDS - start))
    if [ "$R_ELAPSED" -ge "$READY_TIMEOUT" ]; then
      fail_ready not-ready "failed: not ready" "$SERIAL is not ready after ${READY_TIMEOUT} s: boot animation '$R_ANIM' (want stopped), keyguard showing '$R_KEYGUARD' (want false), focused window '$R_FOCUS' (want a window of the home app $R_HOME), broadcast idle '$R_IDLE'."
    fi
    sleep 2
  done
}

main() {
  local cmd="${1:-}"
  case "$cmd" in
    -h | --help)
      usage
      exit 0
      ;;
    stop)
      [ "$#" -eq 1 ] || usage_error "stop takes no argument"
      stop_emulator
      exit 0
      ;;
    start | check)
      shift
      while [ "$#" -gt 0 ]; do
        case "$1" in
          --allow-macos) ALLOW_MACOS=1 ;;
          *) usage_error "unknown option: $1" ;;
        esac
        shift
      done
      ;;
    '') usage_error "missing command (start, check or stop)" ;;
    *) usage_error "unknown command: $cmd" ;;
  esac

  if [ "$cmd" = "check" ]; then
    guard_macos
    resolve_sdk
    attached || die "$SERIAL is not attached: start it first (ci-emulator.sh start)"
    check_ready
    exit 0
  fi

  check_host
  resolve_sdk
  create_avd
  start_emulator
  configure_avd
  check_ready
  if [ -n "${GITHUB_OUTPUT:-}" ]; then
    echo "serial=$SERIAL" >>"$GITHUB_OUTPUT"
  fi
  echo "$SERIAL"
}

main "$@"
