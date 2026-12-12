#!/usr/bin/env bash
# Emulator network rules for fault injection (OUX-0.03). Test AVDs only.
#
#   emulator-rules.sh <serial> nat-on <port>     send the app's traffic for 10.0.2.2:<port> to the fault proxy
#   emulator-rules.sh <serial> reject-on <port>  refuse connections to 10.0.2.2:<port> (TCP reset)   (fault F2)
#   emulator-rules.sh <serial> drop-on <port>    black-hole packets to 10.0.2.2:<port>               (fault F3)
#   emulator-rules.sh <serial> rules-off         remove every rule this script manages
#   emulator-rules.sh <serial> status            list them ("no rules" when none)
#
# nat-on adds, in the nat table:
#   iptables -t nat -I OUTPUT -p tcp -d 10.0.2.2 --dport <port> -j DNAT --to-destination 10.0.2.2:4599
# so the app keeps its configured address while the fault proxy (host port 4599) sits in between.
# reject-on and drop-on add, in the filter table:
#   iptables -I OUTPUT -p tcp -d 10.0.2.2 --dport <port> -j REJECT --reject-with tcp-reset   (or -j DROP)
# Order of the kernel: the nat table runs first, so after nat-on the filter rules see the post-DNAT
# port 4599. To refuse or drop the proxied traffic, use reject-on 4599 / drop-on 4599 (not the
# server port). Without nat-on, use the server port itself.
#
# Managed rules (what rules-off removes and status lists): filter OUTPUT rules to 10.0.2.2 with
# REJECT --reject-with tcp-reset or DROP, and nat OUTPUT rules to 10.0.2.2 with DNAT to 10.0.2.2:4599.
# Any other rule is never touched.
#
# The serial is mandatory, must be an emulator, and is never emulator-5554 (the developer's own
# emulator). Runs `adb root` first (an emulator image without Google Play services allows it).
# adb comes from the PATH, then ANDROID_HOME, then sdk.dir of local.properties, then the usual SDK
# folders. Works with the bash 3.2 of macOS and with Linux. Exit 0 ok, 1 error, 2 usage error.
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$HERE/../../.." && pwd)"
FORBIDDEN_SERIAL="emulator-5554"
HOST="10.0.2.2"
PROXY_PORT="4599"
ADB=""
SERIAL=""

usage() {
  cat >&2 <<'EOF'
usage: emulator-rules.sh <serial> nat-on <port> | reject-on <port> | drop-on <port> | rules-off | status
  <serial>  an emulator started for tests, for example emulator-5560 (never emulator-5554)
  <port>    the server port as the app sees it (4533, 4601, ...); after nat-on the filter
            rules see port 4599, so reject-on 4599 / drop-on 4599 act on the proxied traffic
EOF
}

usage_error() {
  echo "error: $*" >&2
  usage
  exit 2
}

die() {
  echo "error: $*" >&2
  exit 1
}

resolve_adb() {
  local sdk="" props="$REPO_ROOT/local.properties" cand
  if command -v adb >/dev/null 2>&1; then
    ADB="$(command -v adb)"
    return 0
  fi
  if [ -f "$props" ]; then
    sdk="$(sed -n 's/^sdk\.dir=//p' "$props" | head -n 1)"
  fi
  for cand in "${ANDROID_HOME:-}" "$sdk" "$HOME/Library/Android/sdk" "$HOME/Android/Sdk"; do
    if [ -n "$cand" ] && [ -x "$cand/platform-tools/adb" ]; then
      ADB="$cand/platform-tools/adb"
      return 0
    fi
  done
  die "adb is neither in the PATH nor in an Android SDK (set ANDROID_HOME)"
}

# Runs a command on the device and strips the carriage returns of adb shell.
dev() {
  "$ADB" -s "$SERIAL" shell "$@" | tr -d '\r'
}

ipt() {
  dev iptables "$@"
}

ensure_root() {
  local state i uid
  state="$("$ADB" -s "$SERIAL" get-state 2>/dev/null || true)"
  [ "$state" = "device" ] || die "$SERIAL is not an attached device in state 'device' (adb says: ${state:-nothing})"
  "$ADB" -s "$SERIAL" root >/dev/null 2>&1 || die "adb root failed on $SERIAL (a Google Play image does not allow it)"
  "$ADB" -s "$SERIAL" wait-for-device
  i=0
  while [ "$i" -lt 20 ]; do
    uid="$("$ADB" -s "$SERIAL" shell id -u 2>/dev/null | tr -d '\r' || true)"
    [ "$uid" = "0" ] && return 0
    sleep 1
    i=$((i + 1))
  done
  die "adb shell on $SERIAL did not become root"
}

# Prints the managed rules, one per line, as "<table> <iptables -S line>".
list_rules() {
  local line
  while IFS= read -r line; do
    case "$line" in
      "-A OUTPUT "*"-d $HOST/32 "*"-j DNAT --to-destination $HOST:$PROXY_PORT"*) echo "nat $line" ;;
    esac
  done < <(ipt -t nat -S OUTPUT)
  while IFS= read -r line; do
    case "$line" in
      "-A OUTPUT "*"-d $HOST/32 "*"-j REJECT --reject-with tcp-reset"*) echo "filter $line" ;;
      "-A OUTPUT "*"-d $HOST/32 "*"-j DROP"*) echo "filter $line" ;;
    esac
  done < <(ipt -S OUTPUT)
}

check_port() {
  case "${1:-}" in
    '' | *[!0-9]*) usage_error "<port> must be a number" ;;
  esac
  if [ "$1" -lt 1 ] || [ "$1" -gt 65535 ]; then
    usage_error "<port> out of range"
  fi
}

cmd_on() {
  local kind="$1" port="$2"
  check_port "$port"
  ensure_root
  case "$kind" in
    nat-on)
      ipt -t nat -C OUTPUT -p tcp -d "$HOST" --dport "$port" -j DNAT --to-destination "$HOST:$PROXY_PORT" >/dev/null 2>&1 ||
        ipt -t nat -I OUTPUT -p tcp -d "$HOST" --dport "$port" -j DNAT --to-destination "$HOST:$PROXY_PORT"
      ;;
    reject-on)
      ipt -C OUTPUT -p tcp -d "$HOST" --dport "$port" -j REJECT --reject-with tcp-reset >/dev/null 2>&1 ||
        ipt -I OUTPUT -p tcp -d "$HOST" --dport "$port" -j REJECT --reject-with tcp-reset
      ;;
    drop-on)
      ipt -C OUTPUT -p tcp -d "$HOST" --dport "$port" -j DROP >/dev/null 2>&1 ||
        ipt -I OUTPUT -p tcp -d "$HOST" --dport "$port" -j DROP
      ;;
  esac
  echo "$kind $port: done on $SERIAL; current rules:"
  cmd_status_body
}

cmd_status_body() {
  local rules
  rules="$(list_rules)"
  if [ -z "$rules" ]; then
    echo "no rules"
  else
    echo "$rules"
  fi
}

cmd_rules_off() {
  local rounds=0 entry table rest
  local -a args
  ensure_root
  while [ "$rounds" -lt 100 ]; do
    entry="$(list_rules)"
    [ -n "$entry" ] || break
    entry="${entry%%$'\n'*}" # first rule only
    table="${entry%% *}"
    rest="${entry#* }"
    rest="-D${rest#-A}"
    # shellcheck disable=SC2206 # the line comes from iptables -S: plain words, split on purpose
    args=($rest)
    if [ "$table" = "nat" ]; then
      ipt -t nat "${args[@]}"
    else
      ipt "${args[@]}"
    fi
    rounds=$((rounds + 1))
  done
  if [ -n "$(list_rules)" ]; then
    die "rules are still present after $rounds deletions"
  fi
  echo "rules off on $SERIAL: no rules"
}

main() {
  [ "$#" -ge 2 ] || usage_error "missing arguments"
  SERIAL="$1"
  local cmd="$2"
  if [ "$SERIAL" = "$FORBIDDEN_SERIAL" ]; then
    die "refusing $FORBIDDEN_SERIAL: it is the developer's own emulator; use a test AVD, for example emulator-5560"
  fi
  case "$SERIAL" in
    emulator-[0-9]*) ;;
    *) usage_error "the serial must be an emulator (emulator-<port>), not '$SERIAL': a phone is never a target of these rules" ;;
  esac
  case "$cmd" in
    nat-on | reject-on | drop-on)
      [ "$#" -eq 3 ] || usage_error "$cmd needs exactly one <port>"
      resolve_adb
      cmd_on "$cmd" "$3"
      ;;
    rules-off)
      [ "$#" -eq 2 ] || usage_error "rules-off takes no argument"
      resolve_adb
      cmd_rules_off
      ;;
    status)
      [ "$#" -eq 2 ] || usage_error "status takes no argument"
      resolve_adb
      ensure_root
      cmd_status_body
      ;;
    *) usage_error "unknown command: $cmd" ;;
  esac
}

main "$@"
