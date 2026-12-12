#!/usr/bin/env bash
# Host harness of the host-assisted end-to-end cases (OUX-4.02): watches the `E2e` log tag of one test emulator and does,
# on the host, what each case asks, then answers through a `cithara_e2e_*` setting of the emulator.
#
#   e2e-host-harness.sh <server> <serial> [--screenshot-dir <dir>]
#
# run-e2e.sh --host-harness starts it in the background for the run and stops it at the end; it can also be run by hand next
# to a manual run. <serial> must be an emulator (emulator-NNNN) and never emulator-5554 (the developer's own); a physical
# device is refused. <server> is one of the Docker test servers (navidrome gonic lms ampache nextcloud); the account is the
# USER account of tools/api-compat/.secrets/<server>.env (SECRETS_DIR replaces the folder), and the address must be this
# machine's loopback and not port 4533 (the developer's own Navidrome).
#
# Markers (the message of an `E2e` line; ids are the server's own ids) and what is done:
#   rating-host-four <song>              RatingConflictE2eTest: sets 4 stars on the song, reads it back; setting
#                                        cithara_e2e_rating_host = done
#   rating-host-check-three <song>       the same case: reads the rating; 3 -> cithara_e2e_rating_host = confirmed
#   playlist-host-append <list> <song>   E2E014 offlineRemovalPreservesConcurrentServerAppend: appends the song to the
#                                        playlist, checks it is last; cithara_e2e_playlist_append = done
#   playlist-host-replace <list> <A> <B> <C> <D>
#                                        E2E014 useServerVersion... and applyMyEdit...: replaces the playlist with
#                                        D C B A D C B, checks it; cithara_e2e_playlist_replace = done
#   playlist-conflict-ready              E2E014 (with e2eCaptureConflict): takes a screenshot of the emulator into the
#                                        screenshot folder; cithara_e2e_conflict_capture = done
# A check that fails leaves the setting unset (the case then times out with its own message) and says why on standard
# output. Only the account of the run is used, on the Docker test server, and only the song and playlist the case names.
#
# Credentials: never printed. Every Subsonic call is a POST form read by curl from standard input (--config -), so nothing
# secret is in an argument list or a log. No curl -v. Output lines carry ids and outcomes only, with no key=value pairs.
#
# Works with bash 3.2 (macOS) and Linux. Needs adb, curl, jq and an MD5 tool.
# shellcheck source-path=SCRIPTDIR
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SERVERS="navidrome gonic lms ampache nextcloud"
FORBIDDEN_SERIAL="emulator-5554"
DEVELOPER_PORT="4533"
SECRETS_DIR="${SECRETS_DIR:-$HERE/.secrets}"

say() { echo "[host-harness] $*"; }
die() {
  echo "error: $*" >&2
  exit 2
}

usage() {
  sed -n '2,/^# Works with/p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//' | head -n 40
}

SERVER="" SERIAL="" SHOT_DIR=""
while [ "$#" -gt 0 ]; do
  case "$1" in
    -h | --help)
      usage
      exit 0
      ;;
    --screenshot-dir)
      [ "$#" -ge 2 ] || die "--screenshot-dir needs a value"
      SHOT_DIR="$2"
      shift
      ;;
    -*) die "unknown option: $1" ;;
    *)
      if [ -z "$SERVER" ]; then
        SERVER="$1"
      elif [ -z "$SERIAL" ]; then
        SERIAL="$1"
      else
        die "unexpected argument: $1"
      fi
      ;;
  esac
  shift
done
[ -n "$SERVER" ] || die "missing server"
[ -n "$SERIAL" ] || die "missing serial"
case " $SERVERS " in *" $SERVER "*) ;; *) die "unknown server: $SERVER (one of: $SERVERS)" ;; esac
[ "$SERIAL" != "$FORBIDDEN_SERIAL" ] || die "refusing $FORBIDDEN_SERIAL: it is the developer's own emulator"
case "$SERIAL" in
  emulator-[0-9]*) ;;
  *) die "refusing $SERIAL: the harness works on test emulators (emulator-NNNN) only, never a physical device" ;;
esac
case "$SERIAL" in *[!A-Za-z0-9-]*) die "not a device serial: $SERIAL" ;; esac

for tool in curl jq; do
  command -v "$tool" >/dev/null 2>&1 || die "$tool is not installed"
done
ADB="${E2E_ADB:-}"
if [ -z "$ADB" ]; then
  if command -v adb >/dev/null 2>&1; then
    ADB="$(command -v adb)"
  elif [ -n "${ANDROID_HOME:-}" ] && [ -x "$ANDROID_HOME/platform-tools/adb" ]; then
    ADB="$ANDROID_HOME/platform-tools/adb"
  else
    die "adb is neither in the PATH nor in ANDROID_HOME/platform-tools"
  fi
fi

SECRETS_FILE="$SECRETS_DIR/$SERVER.env"
[ -f "$SECRETS_FILE" ] || die "no secrets file for $SERVER in $SECRETS_DIR"
secret_value() { sed -n "s/^$1='\\(.*\\)'\$/\\1/p" "$SECRETS_FILE" | head -n 1; }
BASE_URL="$(secret_value CLIENT_BASE_URL)"
BASE_URL="${BASE_URL%/}"
TEST_USER="$(secret_value USER_USER)"
TEST_SECRET="$(secret_value USER_SECRET)"
TEST_AUTH="$(secret_value USER_AUTH)"
[ -n "$BASE_URL" ] && [ -n "$TEST_USER" ] && [ -n "$TEST_SECRET" ] || die "the secrets file of $SERVER lacks the address or the USER account"
case "$TEST_AUTH" in token | legacy) ;; *) die "USER_AUTH of $SERVER must be 'token' or 'legacy'" ;; esac
case "$BASE_URL" in
  http://127.0.0.1:* | http://localhost:* | https://127.0.0.1:* | https://localhost:*) ;;
  *) die "the address of $SERVER is not this machine's loopback: the harness only works on the Docker test servers" ;;
esac
PORT="$(printf '%s' "$BASE_URL" | sed -n 's#^[A-Za-z][A-Za-z]*://[^/:]*:\([0-9][0-9]*\).*#\1#p')"
[ "$PORT" != "$DEVELOPER_PORT" ] || die "refusing port $DEVELOPER_PORT: it is the developer's own server"

WORK="$(umask 077 && mktemp -d "${TMPDIR:-/tmp}/e2e-host-harness.XXXXXX")"
BODY="$WORK/body.json"
LOGCAT_PID=""
cleanup() {
  if [ -n "$LOGCAT_PID" ]; then
    kill "$LOGCAT_PID" 2>/dev/null || true
    wait "$LOGCAT_PID" 2>/dev/null || true
  fi
  rm -rf -- "$WORK"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

# --- Subsonic (the pattern of wait-ready.sh) ---------------------------------------------------

md5_hex() {
  if command -v md5sum >/dev/null 2>&1; then
    md5sum | cut -d' ' -f1
  elif command -v md5 >/dev/null 2>&1; then
    md5 -q
  else
    openssl dgst -md5 | sed 's/^.* //'
  fi
}
cfg_escape() {
  local s="$1"
  s="${s//\\/\\\\}"
  s="${s//\"/\\\"}"
  printf '%s' "$s"
}
cfg_param() { printf 'data-urlencode = "%s"\n' "$(cfg_escape "$1=$2")"; }

SUB_HTTP=000
# sub_call <operation> [name=value ...]: one signed POST form; the answer is in $BODY.
sub_call() {
  local op="$1" pair salt token cfg
  shift
  cfg="url = \"$(cfg_escape "$BASE_URL/rest/$op")\""$'\n'
  cfg="$cfg$(cfg_param v 1.16.1)"$'\n'
  cfg="$cfg$(cfg_param c cithara-test-harness)"$'\n'
  cfg="$cfg$(cfg_param f json)"$'\n'
  cfg="$cfg$(cfg_param u "$TEST_USER")"$'\n'
  if [ "$TEST_AUTH" = "token" ]; then
    salt="$(od -An -N8 -tx1 /dev/urandom | tr -d ' \n')"
    token="$(printf '%s%s' "$TEST_SECRET" "$salt" | md5_hex)"
    cfg="$cfg$(cfg_param t "$token")"$'\n'
    cfg="$cfg$(cfg_param s "$salt")"$'\n'
  else
    cfg="$cfg$(cfg_param p "$TEST_SECRET")"$'\n'
  fi
  for pair in "$@"; do
    cfg="$cfg$(cfg_param "${pair%%=*}" "${pair#*=}")"$'\n'
  done
  : >"$BODY"
  SUB_HTTP="$(printf '%s' "$cfg" | curl --silent --max-time 30 --output "$BODY" --write-out '%{http_code}' --config - 2>/dev/null)" || SUB_HTTP=000
}
sub_ok() { [ "$SUB_HTTP" = "200" ] && [ "$(jq -r '."subsonic-response".status // "none"' "$BODY" 2>/dev/null || echo none)" = "ok" ]; }
rating_of() { jq -r '."subsonic-response".song.userRating // 0' "$BODY" 2>/dev/null || echo 0; }
entry_ids() { jq -r '."subsonic-response".playlist.entry[]?.id' "$BODY" 2>/dev/null || true; }

valid_id() {
  case "$1" in
    '' | *[!A-Za-z0-9._:-]*) return 1 ;;
  esac
  [ "${#1}" -le 128 ]
}

# --- device settings --------------------------------------------------------------------------

put_setting() { "$ADB" -s "$SERIAL" shell settings put global "$1" "$2" >/dev/null; }

# --- the markers ------------------------------------------------------------------------------

do_rating_four() {
  local song="$1"
  valid_id "$song" || { say "rating-host-four: not a song id"; return 1; }
  sub_call setRating "id=$song" rating=4
  sub_ok || { say "rating-host-four: the server refused the rating (HTTP $SUB_HTTP)"; return 1; }
  sub_call getSong "id=$song"
  sub_ok && [ "$(rating_of)" = "4" ] || { say "rating-host-four: the song does not read back as four stars"; return 1; }
  put_setting cithara_e2e_rating_host done
  say "rating-host-four: song $song has four stars on the server; answered done"
}

do_rating_check_three() {
  local song="$1" read
  valid_id "$song" || { say "rating-host-check-three: not a song id"; return 1; }
  sub_call getSong "id=$song"
  sub_ok || { say "rating-host-check-three: the server did not answer (HTTP $SUB_HTTP)"; return 1; }
  read="$(rating_of)"
  [ "$read" = "3" ] || { say "rating-host-check-three: the song reads $read stars, not three"; return 1; }
  put_setting cithara_e2e_rating_host confirmed
  say "rating-host-check-three: song $song reads three stars; answered confirmed"
}

do_playlist_append() {
  local list="$1" song="$2" last
  valid_id "$list" && valid_id "$song" || { say "playlist-host-append: not an id"; return 1; }
  sub_call updatePlaylist "playlistId=$list" "songIdToAdd=$song"
  sub_ok || { say "playlist-host-append: the server refused the append (HTTP $SUB_HTTP)"; return 1; }
  sub_call getPlaylist "id=$list"
  last="$(entry_ids | tail -n 1)"
  [ "$last" = "$song" ] || { say "playlist-host-append: the song is not the last entry of the playlist"; return 1; }
  put_setting cithara_e2e_playlist_append done
  say "playlist-host-append: song $song is last in playlist $list; answered done"
}

do_playlist_replace() {
  local list="$1" a="$2" b="$3" c="$4" d="$5" expected got n
  valid_id "$list" && valid_id "$a" && valid_id "$b" && valid_id "$c" && valid_id "$d" || { say "playlist-host-replace: not an id"; return 1; }
  expected="$d $c $b $a $d $c $b"
  # createPlaylist with a playlist id replaces the songs of that playlist.
  sub_call createPlaylist "playlistId=$list" "songId=$d" "songId=$c" "songId=$b" "songId=$a" "songId=$d" "songId=$c" "songId=$b"
  sub_call getPlaylist "id=$list"
  got="$(entry_ids | tr '\n' ' ' | sed 's/ $//')"
  if [ "$got" != "$expected" ]; then
    # Fallback: remove every entry by index and add the new ones in one update.
    n="$(entry_ids | wc -l | tr -d ' ')"
    local args=() i=0
    while [ "$i" -lt "$n" ]; do
      args+=("songIndexToRemove=$i")
      i=$((i + 1))
    done
    sub_call updatePlaylist "playlistId=$list" ${args[@]+"${args[@]}"} "songIdToAdd=$d" "songIdToAdd=$c" "songIdToAdd=$b" "songIdToAdd=$a" "songIdToAdd=$d" "songIdToAdd=$c" "songIdToAdd=$b"
    sub_call getPlaylist "id=$list"
    got="$(entry_ids | tr '\n' ' ' | sed 's/ $//')"
  fi
  [ "$got" = "$expected" ] || { say "playlist-host-replace: the playlist does not read back as the replacement"; return 1; }
  put_setting cithara_e2e_playlist_replace done
  say "playlist-host-replace: playlist $list replaced with seven entries; answered done"
}

do_conflict_capture() {
  local dir="${SHOT_DIR:-$WORK}" file
  mkdir -p "$dir"
  file="$dir/playlist-conflict-card.png"
  "$ADB" -s "$SERIAL" exec-out screencap -p >"$file" 2>/dev/null && [ -s "$file" ] || { rm -f -- "$file"; say "playlist-conflict-ready: the screenshot failed"; return 1; }
  put_setting cithara_e2e_conflict_capture done
  say "playlist-conflict-ready: screenshot saved as playlist-conflict-card.png; answered done"
}

handle() {
  local marker rest
  marker="${1%% *}"
  rest=""
  [ "$1" = "$marker" ] || rest="${1#* }"
  # shellcheck disable=SC2086 # the words of a marker are ids: splitting is intended
  case "$marker" in
    rating-host-four) do_rating_four $rest || true ;;
    rating-host-check-three) do_rating_check_three $rest || true ;;
    playlist-host-append) do_playlist_append $rest || true ;;
    playlist-host-replace) do_playlist_replace $rest || true ;;
    playlist-conflict-ready) do_conflict_capture || true ;;
    *) ;;
  esac
}

# --- the log ------------------------------------------------------------------------------------

state="$("$ADB" -s "$SERIAL" get-state 2>/dev/null || true)"
[ "$state" = "device" ] || die "$SERIAL is not an attached device in state 'device'"
# Cleared once, before any test starts, so that no marker of an older run is read.
"$ADB" -s "$SERIAL" logcat -b main -c >/dev/null 2>&1 || true

# One continuous `logcat` writes into a file; this loop polls the file for new lines and handles each line once. (A
# `read -t` loop on a pipe ended at every timeout on bash 3.2, where a timeout returns 1 like an end of file, and the
# restart skipped the markers written in between.) When adb ends, it is started again with `-T 1` and its lines are
# appended; a line equal to the last one handled right after a restart is taken as the same line.
LOG_FILE="$WORK/logcat.txt"
: >"$LOG_FILE"
start_logcat() {
  "$ADB" -s "$SERIAL" logcat -v raw "$@" -s E2e:I >>"$LOG_FILE" 2>/dev/null &
  LOGCAT_PID=$!
}
start_logcat
say "ready: $SERVER on $SERIAL, watching the E2e markers"

handled=0
last_line=""
restarted=0
while true; do
  total="$(wc -l <"$LOG_FILE" | tr -d ' ')"
  while [ "$handled" -lt "$total" ]; do
    handled=$((handled + 1))
    line="$(sed -n "${handled}p" "$LOG_FILE")"
    line="${line%$'\r'}"
    if [ "$restarted" -eq 1 ]; then
      restarted=0
      [ "$line" != "$last_line" ] || continue
    fi
    last_line="$line"
    handle "$line"
  done
  if ! kill -0 "$LOGCAT_PID" 2>/dev/null; then
    say "the log ended; reading it again"
    wait "$LOGCAT_PID" 2>/dev/null || true
    sleep 1
    start_logcat -T 1
    restarted=1
  fi
  sleep 0.3
done
