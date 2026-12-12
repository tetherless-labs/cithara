#!/usr/bin/env bash
# Generic readiness check of a test server (DOCKER-011): waits until the server
# is really ready for tests, in three steps:
#   1. liveness: the Subsonic endpoint answers (an unauthenticated ping gets a
#      Subsonic envelope, whatever its status);
#   2. sign-in: a Subsonic ping with the test account (role USER, cithara-user)
#      from .secrets/<server>.env succeeds;
#   3. counts: the number of albums (getAlbumList2, paged) and of songs (the
#      songs of every album, getAlbum) equal the dataset's manifest after the
#      server's adjustments in dataset/expected.yaml (count_adjustments).
# Scan status is never trusted (Navidrome, Gonic and LMS may report "not
# scanning" just after a scan was requested): counts decide.
#
# Order of the environment (servers/README.md): up.sh <server>, servers/<server>/
# wait.sh (liveness of the container, done by init.sh too), servers/<server>/
# init.sh (accounts, secrets, scan), then this script. It does not call wait.sh
# or init.sh; it needs the secrets file that init.sh wrote.
#
# Expected counts: albums = counts.albums of expected.yaml + the numeric
# components of the server's album adjustments; songs = the manifest's
# audio_files + the numeric components of its song adjustments. A component
# whose delta is "unknown" is reported and not counted: when it is the reason
# the counts differ, the script says so and does not guess.
#
# Credentials: never printed. Every Subsonic call is a POST form (no query
# string, so none in any access or error log) and curl reads its whole request
# (URL, user, password or token and salt) from standard input (--config -), so
# nothing secret is in an argument list or in the process list. No curl -v, no
# trace. The script prints no server log line either (LMS logs failed calls
# with their token and salt, FU-31; Nextcloud Music logs URLs with p, FU-37).
#
# Works with bash 3.2 (macOS) and Linux. Needs curl, jq, awk and an MD5 tool.
# shellcheck source-path=SCRIPTDIR
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=lib.sh
. "$HERE/lib.sh" # ROOT and die

show_usage() {
  cat <<EOF
Usage: wait-ready.sh <server> [--timeout <seconds>] [--details]

Wait until <server> is ready for tests: Subsonic liveness, a successful ping of
the test account (.secrets/<server>.env), then album and song counts equal to
the dataset manifest after the server's adjustments (dataset/expected.yaml).
Prints the time taken. On timeout exits 1 with the last observed counts.

Servers: navidrome gonic lms ampache nextcloud

Options:
  --timeout <seconds>  give up after this many seconds (default 300, or
                       WAIT_READY_TIMEOUT)
  --details            also print the song count of every album at the end
  -h, --help           this text

Exit status: 0 ready, 1 not ready (timeout, or the test account does not sign
in), 2 usage or configuration error.

Environment (optional): EXPECTED_FILE and MANIFEST_FILE replace
dataset/expected.yaml and dataset/out/manifest.json (to try proposed values).
SECRETS_DIR replaces the folder of the secrets files (default .secrets).
EOF
}

bad_usage() {
  echo "error: $*" >&2
  show_usage >&2
  exit 2
}

config_error() {
  echo "error: $*" >&2
  exit 2
}

# --- arguments ---------------------------------------------------------------

SERVER=""
TIMEOUT="${WAIT_READY_TIMEOUT:-300}"
DETAILS=0
while [ "$#" -gt 0 ]; do
  case "$1" in
    -h | --help)
      show_usage
      exit 0
      ;;
    --timeout)
      [ "$#" -ge 2 ] || bad_usage "--timeout needs a number of seconds"
      TIMEOUT="$2"
      shift 2
      ;;
    --timeout=*)
      TIMEOUT="${1#--timeout=}"
      shift
      ;;
    --details)
      DETAILS=1
      shift
      ;;
    -*) bad_usage "unknown option: $1" ;;
    *)
      [ -z "$SERVER" ] || bad_usage "unexpected argument: $1"
      SERVER="$1"
      shift
      ;;
  esac
done
[ -n "$SERVER" ] || bad_usage "server name missing"
case "$TIMEOUT" in
  '' | *[!0-9]*) bad_usage "the timeout must be a whole number of seconds" ;;
esac

# Name of the server in expected.yaml.
case "$SERVER" in
  navidrome | gonic | lms | ampache) YAML_KEY="$SERVER" ;;
  nextcloud) YAML_KEY="nextcloud-music" ;;
  *) bad_usage "unknown server: $SERVER" ;;
esac

for tool in curl jq awk; do
  command -v "$tool" >/dev/null 2>&1 || config_error "$tool is not installed"
done

EXPECTED="${EXPECTED_FILE:-$ROOT/dataset/expected.yaml}"
MANIFEST="${MANIFEST_FILE:-$ROOT/dataset/out/manifest.json}"
SECRETS_FILE="${SECRETS_DIR:-$ROOT/.secrets}/$SERVER.env" # SECRETS_DIR as in collect.sh and run-e2e.sh (a worktree has no .secrets)
[ -f "$EXPECTED" ] || config_error "expected.yaml not found: $EXPECTED"
[ -f "$MANIFEST" ] || config_error "the dataset manifest is missing: run tools/api-compat/dataset/generate.sh first"
[ -f "$SECRETS_FILE" ] || config_error "no .secrets/$SERVER.env: run tools/api-compat/servers/$SERVER/init.sh first"

# --- expected counts -----------------------------------------------------------

# Nominal numbers of expected.yaml and the dataset's own totals.
YAML_DATASET_VERSION="$(awk '/^dataset_version:/ {print $2; exit}' "$EXPECTED")"
YAML_ALBUMS="$(awk '/^counts:/ {s = 1; next} s && /^[^ #]/ {s = 0} s && /^  albums:[ ]+[0-9]+/ {print $2; exit}' "$EXPECTED")"
YAML_TRACKS="$(awk '
  /^counts:/ {s = 1; next}
  s && /^[^ #]/ {s = 0}
  s && /^  tracks:/ {sub(/.*total: */, ""); sub(/[^0-9].*/, ""); print; exit}' "$EXPECTED")"
MANIFEST_SONGS="$(jq -r '.totals.audio_files // empty' "$MANIFEST" 2>/dev/null || true)"
MANIFEST_VERSION="$(jq -r '.dataset.version // empty' "$MANIFEST" 2>/dev/null || true)"
for pair in "dataset_version:$YAML_DATASET_VERSION" "counts.albums:$YAML_ALBUMS" "counts.tracks.total:$YAML_TRACKS" \
  "manifest totals.audio_files:$MANIFEST_SONGS" "manifest dataset.version:$MANIFEST_VERSION"; do
  case "${pair#*:}" in
    '' | *[!0-9]*) config_error "cannot read ${pair%%:*} from expected.yaml or the manifest" ;;
  esac
done
[ "$YAML_DATASET_VERSION" = "$MANIFEST_VERSION" ] ||
  config_error "dataset version differs: expected.yaml says $YAML_DATASET_VERSION, the manifest $MANIFEST_VERSION (regenerate dataset/out)"
[ "$YAML_TRACKS" = "$MANIFEST_SONGS" ] ||
  config_error "counts.tracks.total ($YAML_TRACKS) differs from the manifest's audio_files ($MANIFEST_SONGS): regenerate dataset/out"

# count_adjustments of the server, one line per entry:
#   <albums|songs>|DOCUMENTED|<documented_delta>||
#   <albums|songs>|<spec_id>|<delta>|<status>|<settled_by>
adjustment_lines() {
  awk -v want="$YAML_KEY" '
    function val(s, key,   p, r) {
      p = index(s, key ": ")
      if (p == 0) return ""
      r = substr(s, p + length(key) + 2)
      sub(/[,}].*/, "", r)
      return r
    }
    /^count_adjustments:/ {in_s = 1; next}
    in_s && /^[^ #]/ {in_s = 0}
    !in_s {next}
    /^  [A-Za-z0-9-]+:[ ]*$/ {srv = $1; sub(/:$/, "", srv); kind = ""; next}
    srv != want {next}
    /^    (albums|songs):[ ]*$/ {kind = $1; sub(/:$/, "", kind); next}
    /^      documented_delta:/ {print kind "|DOCUMENTED|" $2 "||"; next}
    /^        - \{/ {
      line = $0; why = ""
      p = index(line, "settled_by: \"")
      if (p > 0) {why = substr(line, p + 13); sub(/".*/, "", why)}
      q = index(line, ", evidence:"); if (q > 0) line = substr(line, 1, q - 1)
      q = index(line, ", settled_by:"); if (q > 0) line = substr(line, 1, q - 1)
      print kind "|" val(line, "spec_id") "|" val(line, "delta") "|" val(line, "status") "|" why
    }' "$EXPECTED"
}

ALB_SUM=0
SNG_SUM=0
ALB_DOC=""
SNG_DOC=""
UNSETTLED=""
NL='
'
while IFS='|' read -r kind id delta status why; do
  [ -n "$kind" ] || continue
  if [ "$id" = "DOCUMENTED" ]; then
    case "$kind" in
      albums) ALB_DOC="$delta" ;;
      songs) SNG_DOC="$delta" ;;
    esac
    continue
  fi
  delta="${delta#+}"
  if [ "$status" != "unknown" ] && [[ $delta =~ ^-?[0-9]+$ ]]; then
    case "$kind" in
      albums) ALB_SUM=$((ALB_SUM + delta)) ;;
      songs) SNG_SUM=$((SNG_SUM + delta)) ;;
    esac
  else
    UNSETTLED="${UNSETTLED}  ${kind}: ${id} (${why:-no settled_by given})${NL}"
  fi
done <<EOF
$(adjustment_lines)
EOF
[ -n "$ALB_DOC" ] && [ -n "$SNG_DOC" ] ||
  config_error "expected.yaml has no count_adjustments (albums and songs) for $YAML_KEY"
{ [ "$ALB_DOC" = "$ALB_SUM" ] && [ "$SNG_DOC" = "$SNG_SUM" ]; } ||
  config_error "expected.yaml is inconsistent for $YAML_KEY: documented_delta (albums $ALB_DOC, songs $SNG_DOC) differs from the sum of its numeric components (albums $ALB_SUM, songs $SNG_SUM)"

EXP_ALBUMS=$((YAML_ALBUMS + ALB_SUM))
EXP_SONGS=$((MANIFEST_SONGS + SNG_SUM))

# --- secrets -----------------------------------------------------------------

# secret_value <KEY>: the value of KEY='value' in the secrets file (values never
# contain a single quote). Kept in a shell variable only.
secret_value() {
  sed -n "s/^$1='\\(.*\\)'\$/\\1/p" "$SECRETS_FILE" | head -n 1
}

BASE_URL="$(secret_value CLIENT_BASE_URL)"
BASE_URL="${BASE_URL%/}"
TEST_USER="$(secret_value USER_USER)"
TEST_SECRET="$(secret_value USER_SECRET)"
TEST_AUTH="$(secret_value USER_AUTH)"
[ -n "$BASE_URL" ] && [ -n "$TEST_USER" ] && [ -n "$TEST_SECRET" ] ||
  config_error ".secrets/$SERVER.env lacks CLIENT_BASE_URL, USER_USER or USER_SECRET: run servers/$SERVER/init.sh"
case "$TEST_AUTH" in
  token | legacy) ;;
  *) config_error ".secrets/$SERVER.env: USER_AUTH must be 'token' or 'legacy'" ;;
esac

# --- Subsonic calls ----------------------------------------------------------

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
BODY="$WORK/body.json"

md5_hex() {
  if command -v md5sum >/dev/null 2>&1; then
    md5sum | cut -d' ' -f1
  elif command -v md5 >/dev/null 2>&1; then
    md5 -q
  else
    openssl dgst -md5 | sed 's/^.* //'
  fi
}

# cfg_escape <text>: text for a double-quoted value of a curl config file.
cfg_escape() {
  local s="$1"
  s="${s//\\/\\\\}"
  s="${s//\"/\\\"}"
  printf '%s' "$s"
}

# cfg_param <name> <value>: one data-urlencode line of a curl config file.
cfg_param() {
  printf 'data-urlencode = "%s"\n' "$(cfg_escape "$1=$2")"
}

# sub_call <operation> [name=value ...]
# One Subsonic call as a POST form, signed with the test account when SIGNED=1.
# The request (URL included) goes to curl on standard input, never in an
# argument list. Sets SUB_HTTP (000 when nothing answered); the answer is in
# $BODY. curl runs silent: no URL is printed.
SIGNED=1
SUB_HTTP=000
sub_call() {
  local op="$1" pair salt token cfg
  shift
  cfg="url = \"$(cfg_escape "$BASE_URL/rest/$op")\""$'\n'
  cfg="$cfg$(cfg_param v 1.16.1)"$'\n'
  cfg="$cfg$(cfg_param c cithara-test-ready)"$'\n'
  cfg="$cfg$(cfg_param f json)"$'\n'
  if [ "$SIGNED" -eq 1 ]; then
    cfg="$cfg$(cfg_param u "$TEST_USER")"$'\n'
    if [ "$TEST_AUTH" = "token" ]; then
      salt="$(od -An -N8 -tx1 /dev/urandom | tr -d ' \n')"
      token="$(printf '%s%s' "$TEST_SECRET" "$salt" | md5_hex)"
      cfg="$cfg$(cfg_param t "$token")"$'\n'
      cfg="$cfg$(cfg_param s "$salt")"$'\n'
    else
      cfg="$cfg$(cfg_param p "$TEST_SECRET")"$'\n'
    fi
  fi
  for pair in "$@"; do
    cfg="$cfg$(cfg_param "${pair%%=*}" "${pair#*=}")"$'\n'
  done
  : >"$BODY"
  SUB_HTTP="$(printf '%s' "$cfg" | curl --silent --max-time 30 --output "$BODY" \
    --write-out '%{http_code}' --config - 2>/dev/null)" || SUB_HTTP=000
}

sub_status() { jq -r '."subsonic-response".status // "none"' "$BODY" 2>/dev/null || echo none; }
sub_error() { jq -r '."subsonic-response".error.code // "none"' "$BODY" 2>/dev/null || echo none; }
sub_ok() { [ "$SUB_HTTP" = "200" ] && [ "$(sub_status)" = "ok" ]; }
# A Subsonic envelope in the answer, whatever its status.
sub_answers() { [ "$(jq -r 'has("subsonic-response")' "$BODY" 2>/dev/null || echo false)" = "true" ]; }

# --- counts ------------------------------------------------------------------

OBS_ALBUMS=""
OBS_SONGS=""
OBS_NOTE=""

# poll_counts: counts albums (getAlbumList2, paged until an empty page) and the
# songs of each album (getAlbum). Returns 1, with OBS_NOTE set, when any call
# fails (the library may still be scanning); sets OBS_ALBUMS and OBS_SONGS only
# for a complete pass. Writes "<songs><TAB><name>" per album to $WORK/details.
poll_counts() {
  local offset=0 pages=0 n before after id songs total=0 name
  : >"$WORK/ids"
  : >"$WORK/details"
  while :; do
    sub_call getAlbumList2 type=alphabeticalByName size=500 "offset=$offset"
    if ! sub_ok; then
      OBS_NOTE="getAlbumList2 failed (HTTP $SUB_HTTP, Subsonic status $(sub_status), error $(sub_error))"
      return 1
    fi
    n="$(jq -r '[."subsonic-response".albumList2.album[]?] | length' "$BODY" 2>/dev/null || echo 0)"
    [ "$n" -gt 0 ] || break
    before="$(sort -u "$WORK/ids" | wc -l | tr -d ' ')"
    jq -r '."subsonic-response".albumList2.album[]?.id' "$BODY" >>"$WORK/ids"
    after="$(sort -u "$WORK/ids" | wc -l | tr -d ' ')"
    if [ "$after" = "$before" ]; then
      OBS_NOTE="getAlbumList2 repeats albums: the server does not honour offset"
      return 1
    fi
    offset=$((offset + n))
    pages=$((pages + 1))
    if [ "$pages" -ge 200 ]; then
      OBS_NOTE="getAlbumList2 did not end after 200 pages"
      return 1
    fi
  done
  OBS_ALBUMS="$(sort -u "$WORK/ids" | wc -l | tr -d ' ')"
  while IFS= read -r id; do
    [ -n "$id" ] || continue
    sub_call getAlbum "id=$id"
    if ! sub_ok; then
      OBS_NOTE="getAlbum failed (HTTP $SUB_HTTP, Subsonic status $(sub_status), error $(sub_error))"
      OBS_ALBUMS=""
      return 1
    fi
    songs="$(jq -r '[.["subsonic-response"].album.song[]?] | length' "$BODY" 2>/dev/null || echo 0)"
    name="$(jq -r '.["subsonic-response"].album.name // "?"' "$BODY" 2>/dev/null || echo '?')"
    printf '%s\t%s\n' "$songs" "$name" >>"$WORK/details"
    total=$((total + songs))
  done <<EOF
$(sort -u "$WORK/ids")
EOF
  OBS_SONGS="$total"
  OBS_NOTE=""
}

print_unsettled() {
  if [ -n "$UNSETTLED" ]; then
    echo "unsettled in expected.yaml (reported, not counted; a recording run settles them):"
    printf '%s' "$UNSETTLED"
  fi
}

print_details() {
  if [ "$DETAILS" -eq 1 ] && [ -s "$WORK/details" ]; then
    echo "songs per album (getAlbum):"
    sort -t "$(printf '\t')" -k2 "$WORK/details" | awk -F '\t' '{printf "  %5d  %s\n", $1, $2}'
  fi
}

# --- wait --------------------------------------------------------------------

echo "$SERVER: waiting for readiness (timeout ${TIMEOUT} s); expected albums $EXP_ALBUMS (nominal $YAML_ALBUMS, adjustment $ALB_SUM), songs $EXP_SONGS (manifest $MANIFEST_SONGS, adjustment $SNG_SUM)"
print_unsettled

SECONDS=0
STEP="liveness"
LAST_STATE=""
LIVE_AT=""
PING_AT=""
AUTH_FAILS=0

while :; do
  if [ -z "$LIVE_AT" ]; then
    SIGNED=0
    sub_call ping
    SIGNED=1
    if sub_answers; then
      LIVE_AT="$SECONDS"
      echo "$SERVER: alive after ${LIVE_AT} s (HTTP $SUB_HTTP)"
      STEP="sign-in"
    else
      OBS_NOTE="no Subsonic answer yet (HTTP $SUB_HTTP)"
    fi
  fi

  if [ -n "$LIVE_AT" ] && [ -z "$PING_AT" ]; then
    sub_call ping
    if sub_ok; then
      PING_AT="$SECONDS"
      echo "$SERVER: ping of the test account ok after ${PING_AT} s"
      STEP="counts"
      OBS_NOTE=""
      AUTH_FAILS=0
    else
      OBS_NOTE="ping failed (HTTP $SUB_HTTP, Subsonic status $(sub_status), error $(sub_error))"
      case "$(sub_error)" in
        40 | 41 | 42 | 43 | 44) AUTH_FAILS=$((AUTH_FAILS + 1)) ;;
        *) AUTH_FAILS=0 ;;
      esac
      if [ "$AUTH_FAILS" -ge 3 ]; then
        echo "$SERVER: NOT READY: the test account does not sign in ($OBS_NOTE); waiting will not help (repeated failures can throttle the account): run servers/$SERVER/init.sh" >&2
        exit 1
      fi
    fi
  fi

  if [ -n "$PING_AT" ]; then
    if poll_counts; then
      state="albums $OBS_ALBUMS songs $OBS_SONGS"
      if [ "$state" != "$LAST_STATE" ]; then
        echo "$SERVER: observed $state (expected albums $EXP_ALBUMS songs $EXP_SONGS) at ${SECONDS} s"
        LAST_STATE="$state"
      fi
      if [ "$OBS_ALBUMS" -eq "$EXP_ALBUMS" ] && [ "$OBS_SONGS" -eq "$EXP_SONGS" ]; then
        echo "$SERVER: READY after ${SECONDS} s: albums $OBS_ALBUMS, songs $OBS_SONGS, equal to the expected counts"
        print_details
        exit 0
      fi
    fi
  fi

  if [ "$SECONDS" -ge "$TIMEOUT" ]; then
    break
  fi
  sleep 2
done

{
  echo "$SERVER: NOT READY: timeout after ${TIMEOUT} s while waiting for: $STEP"
  if [ -n "$OBS_ALBUMS" ] && [ -n "$OBS_SONGS" ]; then
    echo "last observed counts: albums $OBS_ALBUMS (expected $EXP_ALBUMS), songs $OBS_SONGS (expected $EXP_SONGS)"
  elif [ -n "$LAST_STATE" ]; then
    echo "last complete counts: $LAST_STATE (expected albums $EXP_ALBUMS songs $EXP_SONGS)"
  else
    echo "last observed counts: none (expected albums $EXP_ALBUMS, songs $EXP_SONGS)"
  fi
  [ -z "$OBS_NOTE" ] || echo "last problem: $OBS_NOTE"
  if [ -n "$UNSETTLED" ] && [ -n "$LAST_STATE" ]; then
    echo "the difference may come from the unsettled cases above: expected.yaml has no value for them yet"
  fi
  print_details
} >&2
exit 1
