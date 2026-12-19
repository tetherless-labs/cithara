#!/usr/bin/env bash
# A throw-away test emulator for the offline e2e suite (OUX-4.04), built with the Android SDK's own tools only: sdkmanager, avdmanager
# and emulator. No third-party GitHub Action. Meant for the hosted `ubuntu-latest` runner of .github/workflows/offline-suite.yml, and
# runnable by hand on a Linux machine with KVM.
#
#   ci-emulator.sh start [--allow-macos]   create the AVD, boot it headless, wait for the boot, set the AVD up, print the serial
#   ci-emulator.sh stop                    shut the emulator down (adb emu kill)
#   ci-emulator.sh -h | --help
#
# `start` prints exactly one line on standard output, the serial (emulator-5560 by default), and everything else on standard error, so
#   serial="$(tools/api-compat/ci-emulator.sh start)"
# works. When GITHUB_OUTPUT is set it also appends `serial=<serial>` there.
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
#      dismissed, the three animation scales 0, the soft keyboard not shown for a hardware keyboard, and `adb root`.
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
#   CI_EMULATOR_LOG           the emulator's own log (default $TMPDIR/ci-emulator-<port>.log)
#   CI_EMULATOR_RAM, CI_EMULATOR_CORES   memory in MB (default 3072) and cores (default 2) of the AVD
#   ANDROID_HOME / ANDROID_SDK_ROOT       the Android SDK, with cmdline-tools (sdkmanager, avdmanager)
#
# Exit status: 0 done, 1 a step failed, 2 usage or configuration error (nothing started).
#
# Works with bash 3.2 and Linux. Nothing here prints a secret.
set -euo pipefail

API="${CI_EMULATOR_API:-35}"
ABI="${CI_EMULATOR_ABI:-x86_64}"
PORT="${CI_EMULATOR_PORT:-5560}"
AVD_NAME="${CI_EMULATOR_AVD:-cithara_ci}"
BOOT_TIMEOUT="${CI_EMULATOR_BOOT_TIMEOUT:-600}"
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
  echo "usage: ci-emulator.sh start [--allow-macos] | stop | --help" >&2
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
case "$BOOT_TIMEOUT$RAM$CORES" in
  '' | *[!0-9]*) usage_error "CI_EMULATOR_BOOT_TIMEOUT, _RAM and _CORES are numbers" ;;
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

stop_emulator() {
  resolve_sdk
  if [ -x "$ADB" ] && attached; then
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

check_host() {
  case "$(uname -s)" in
    Linux) ;;
    Darwin)
      if [ "$ALLOW_MACOS" != "1" ]; then
        echo "error: this is macOS: the developer's Mac has its own AVDs and this script builds a CI emulator; refusing." >&2
        echo "       Pass --allow-macos (or CI_EMULATOR_ALLOW_MACOS=1) to run it anyway, usually with CI_EMULATOR_ABI=arm64-v8a." >&2
        exit 2
      fi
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
  adb_s shell input keyevent 82 >/dev/null 2>&1 || true
  # The suite and the fault-proxy cases use su and adb root (a google_apis image allows both).
  adb_s root >/dev/null 2>&1 || note "warning: adb root failed: the cases that need su will skip"
  "$ADB" -s "$SERIAL" wait-for-device
  adb_s shell getprop sys.boot_completed >/dev/null
  note "API $(adb_s shell getprop ro.build.version.sdk | tr -d '\r'), $(adb_s shell getprop ro.product.cpu.abi | tr -d '\r'), animation scales $(adb_s shell settings get global window_animation_scale | tr -d '\r')/$(adb_s shell settings get global transition_animation_scale | tr -d '\r')/$(adb_s shell settings get global animator_duration_scale | tr -d '\r')"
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
    start)
      shift
      while [ "$#" -gt 0 ]; do
        case "$1" in
          --allow-macos) ALLOW_MACOS=1 ;;
          *) usage_error "unknown option: $1" ;;
        esac
        shift
      done
      ;;
    '') usage_error "missing command (start or stop)" ;;
    *) usage_error "unknown command: $cmd" ;;
  esac

  check_host
  resolve_sdk
  create_avd
  start_emulator
  configure_avd
  if [ -n "${GITHUB_OUTPUT:-}" ]; then
    echo "serial=$SERIAL" >>"$GITHUB_OUTPUT"
  fi
  echo "$SERIAL"
}

main "$@"
