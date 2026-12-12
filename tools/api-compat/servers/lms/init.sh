#!/usr/bin/env bash
# shellcheck source-path=SCRIPTDIR
# Prepare a started LMS: create the three test accounts, give each its
# Subsonic API key, add the media library, scan it, and write the credentials
# to .secrets/lms.env (git-ignored). No browser and no manual step.
# Safe to run twice: when .secrets/lms.env exists and every key still signs in,
# and the library already holds songs, it does nothing. After reset.sh the old
# keys no longer work, so the whole procedure runs again with new keys.
#
# Procedure and every fact below: docs/api/plans/DOCKER_TEST_ENVIRONMENT_DESIGN.md
# section 8, subsection "Initialisation (DOCKER-006)" (tested on LMS 3.82.0),
# docs/api/evidence/server-lms.md, and the LMS v3.82.0 source cited per step.
# Scripts print variable names, never values, and no request line.
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=../../lib.sh
. "$HERE/../../lib.sh"

# shellcheck disable=SC2034 # read by lib.sh usage()
USAGE="servers/lms/init.sh"
# shellcheck disable=SC2034
SUMMARY="Create the LMS test accounts, API keys and library, scan, and write .secrets/lms.env (idempotent)."

case "${1:-}" in
  -h | --help)
    echo "Usage: $USAGE"
    echo
    echo "$SUMMARY Run after up.sh; it waits for LMS itself (wait.sh)."
    echo "Needs on the host: docker compose, curl, jq, sqlite3, uuidgen."
    exit 0
    ;;
esac
[ "$#" -eq 0 ] || usage_error "unexpected argument: $1"

# --- 0. preconditions --------------------------------------------------------

# Host tools (design section 8, "Procedure for init.sh"): sqlite3 writes the
# keys and the library, uuidgen makes the keys, jq reads the Subsonic answers.
missing=""
for tool in curl jq sqlite3 uuidgen; do
  command -v "$tool" >/dev/null 2>&1 || missing="$missing $tool"
done
[ -z "$missing" ] ||
  die "missing on this machine:${missing}. Install them (macOS: brew install${missing}; Debian or Ubuntu: apt install curl jq sqlite3 uuid-runtime)."

select_target lms
# shellcheck source=server.env
. "$HERE/server.env"

ROLES="ADMIN USER LIMITED"
SECRETS_DIR="$ROOT/.secrets"
SECRETS_FILE="$SECRETS_DIR/lms.env"
DATASET_DIR="$ROOT/dataset/out"
DATA="$DATA_ROOT/lms"
DB="$DATA/lms.db"

# db_version of LMS 3.82.0 (src/libs/database/impl/Migration.cpp:41,
# LMS_DATABASE_VERSION). The inserts below depend on this schema.
EXPECTED_DB_VERSION=117
# Where the dataset is mounted (compose.yaml) and how the library is named.
# The path has no trailing slash, as MediaLibrary::setPath normalises it
# (src/libs/database/impl/objects/MediaLibrary.cpp).
LIBRARY_PATH="/music"
LIBRARY_NAME="Music"
# The first user created through the header becomes the admin
# (AuthServiceBase.cpp:36-64), so ADMIN is created first.
SCAN_TIMEOUT="${LMS_SCAN_TIMEOUT:-300}"

# A published port bound to 0.0.0.0 is reached through the loopback address.
HOST="$BIND_ADDRESS"
[ "$HOST" != "0.0.0.0" ] || HOST="127.0.0.1"
BASE_URL="http://${HOST}:${LMS_PORT}"
# LMS_IMAGE=repo:3.82.0@sha256:...  ->  3.82.0
SERVER_VERSION="${LMS_IMAGE#*:}"
SERVER_VERSION="${SERVER_VERSION%%@*}"

WORK="$(mktemp -d)"
START="$(date +%s)"
STOPPED=0
# If the script stops while the container is stopped for the database step,
# start it again, so the environment is not left half way.
cleanup() {
  rm -rf "$WORK"
  if [ "$STOPPED" -eq 1 ]; then
    run_compose start lms >/dev/null 2>&1 || true
  fi
}
trap cleanup EXIT

say() { echo "lms init: $*"; }

# --- helpers ---------------------------------------------------------------

name_of() {
  local v="ACCOUNT_NAME_$1"
  printf '%s' "${!v}"
}
auth_of() {
  local v="AUTH_$1"
  printf '%s' "${!v}"
}
user_var() {
  local v="${1}_USER"
  printf '%s' "${!v}"
}
secret_of() {
  local v="${1}_SECRET"
  printf '%s' "${!v}"
}

# random_alnum <length>: letters and digits only (salts).
random_alnum() {
  local want="$1" out=""
  while [ "${#out}" -lt "$want" ]; do
    out="${out}$(LC_ALL=C dd if=/dev/urandom bs=64 count=1 2>/dev/null | LC_ALL=C tr -dc 'A-Za-z0-9')"
  done
  printf '%s' "${out:0:want}"
}

# md5 of stdin as lower-case hex (Subsonic token sign-in: md5(key + salt),
# server-lms.md section 2).
md5_hex() {
  if command -v md5sum >/dev/null 2>&1; then
    md5sum | cut -d' ' -f1
  elif command -v md5 >/dev/null 2>&1; then
    md5 -q
  else
    openssl md5 -r | cut -d' ' -f1
  fi
}

# write_secrets: KEY='value' lines (no single quote in any value), mode 600.
write_secrets() {
  local role tmp
  mkdir -p "$SECRETS_DIR"
  tmp="$SECRETS_FILE.tmp.$$"
  for role in $ROLES; do
    case "$(secret_of "$role")$(name_of "$role")" in
      *\'*) die "a value of ${role} contains a single quote: cannot be written to the secrets file" ;;
    esac
  done
  (
    umask 077
    {
      printf "SERVER='%s'\n" "$SERVER"
      printf "SERVER_VERSION='%s'\n" "$SERVER_VERSION"
      printf "CLIENT_BASE_URL='%s'\n" "$BASE_URL"
      for role in $ROLES; do
        printf "%s_USER='%s'\n" "$role" "$(name_of "$role")"
        printf "%s_SECRET='%s'\n" "$role" "$(secret_of "$role")"
        printf "%s_AUTH='%s'\n" "$role" "$(auth_of "$role")"
      done
    } >"$tmp"
  )
  mv "$tmp" "$SECRETS_FILE"
}

# subsonic_call <role> <endpoint> [curl args]: token sign-in with the role's
# API key. Sets SUB_HTTP (000 when nothing answered) and leaves the body in
# $WORK/body.json. Never prints the request line.
subsonic_call() {
  local role="$1" endpoint="$2" salt token
  shift 2
  salt="$(random_alnum 12)"
  token="$(printf '%s%s' "$(secret_of "$role")" "$salt" | md5_hex)"
  SUB_HTTP="$(curl -s --max-time 15 -G -o "$WORK/body.json" -w '%{http_code}' \
    --data-urlencode "u=$(name_of "$role")" --data-urlencode "t=$token" \
    --data-urlencode "s=$salt" --data-urlencode "c=cithara-test-init" \
    --data-urlencode "v=1.16.1" --data-urlencode "f=json" "$@" \
    "${BASE_URL}${SUBSONIC_PATH}/${endpoint}" 2>/dev/null)" || SUB_HTTP=000
}

# sub_ok: the last subsonic_call answered HTTP 200 with status ok.
sub_ok() {
  [ "$SUB_HTTP" = "200" ] &&
    [ "$(jq -r '."subsonic-response".status // empty' "$WORK/body.json" 2>/dev/null)" = "ok" ]
}

# sub_error_code: the Subsonic error code of the last call, empty if none.
sub_error_code() {
  jq -r '."subsonic-response".error.code // empty' "$WORK/body.json" 2>/dev/null
}

# create_user <login>: the http-headers backend creates the user when the Wt
# application starts, not on the first "GET /": that request returns only the
# JavaScript bootstrap page with a session token (wtd=...), and the user
# appears on the second request, the same header with wtd and js=no
# (LmsApplication.cpp:270 calls processEnv from init;
# HttpHeadersEnvService.cpp:37-48 reads the header). Repeating it for an
# existing user changes nothing.
create_user() {
  local login="$1" wtd
  wtd="$(curl -s --max-time 15 -H "X-Forwarded-User: $login" "${BASE_URL}/" 2>/dev/null |
    grep -o -m1 -E 'wtd=[A-Za-z0-9]+' | head -n 1 || true)"
  wtd="${wtd#wtd=}"
  [ -n "$wtd" ] || die "no Wt session started for ${login}: is LMS configured with authentication-backend = \"http-headers\"?"
  curl -s --max-time 15 -o /dev/null -G -H "X-Forwarded-User: $login" \
    --data-urlencode "wtd=$wtd" --data-urlencode "js=no" "${BASE_URL}/" 2>/dev/null ||
    die "the second request for ${login} failed"
}

# db <sql>: runs SQL against lms.db (container stopped only).
db() {
  sqlite3 -bail "$DB" "$1"
}

# scan_count: how many scans have finished since the container was created.
# startScan and getScanStatus are not an end signal (startScan answers
# "scanning false" at once, design section 8); the log line
# "[DB UPDATER] Scan complete. Changes = N (added = A, ...)"
# (ScannerService.cpp:403) is.
scan_count() {
  run_compose logs --no-color --no-log-prefix lms 2>/dev/null | grep -c 'DB UPDATER\] Scan complete' || true
}

# --- 1. server is up ---------------------------------------------------------

[ -f "$DATASET_DIR/manifest.json" ] ||
  die "dataset/out is missing: run tools/api-compat/dataset/generate.sh first, then reset.sh lms --yes and up.sh lms"

"$HERE/wait.sh"

# --- 2. second-run skip ------------------------------------------------------

for role in $ROLES; do
  printf -v "${role}_USER" ''
  printf -v "${role}_SECRET" ''
done
accounts_ok=0
if [ -f "$SECRETS_FILE" ]; then
  # shellcheck source=/dev/null
  . "$SECRETS_FILE"
  accounts_ok=1
  for role in $ROLES; do
    [ "$(user_var "$role")" = "$(name_of "$role")" ] || accounts_ok=0
    [ -n "$(secret_of "$role")" ] || accounts_ok=0
  done
  if [ "$accounts_ok" -eq 1 ]; then
    for role in $ROLES; do
      subsonic_call "$role" ping
      sub_ok || accounts_ok=0
    done
  fi
fi

# songs_in_library: songs the admin can list through search3 with an empty
# query (LMS answers an empty query with all songs, paged; server-lms.md
# section 7). Only used to see whether a scan already happened.
songs_seen() {
  subsonic_call ADMIN search3 --data-urlencode "query=" --data-urlencode "songCount=1" \
    --data-urlencode "artistCount=0" --data-urlencode "albumCount=0"
  sub_ok || {
    echo 0
    return 0
  }
  jq -r '(."subsonic-response".searchResult3.song // []) | length' "$WORK/body.json"
}

need_scan=1
if [ "$accounts_ok" -eq 1 ]; then
  say "accounts and API keys already in place (every key signs in)"
  if [ "$(songs_seen)" -gt 0 ]; then
    need_scan=0
    say "library already scanned: nothing to do"
  fi
else
  # --- 3. users ---------------------------------------------------------------

  for role in $ROLES; do
    create_user "$(name_of "$role")"
    say "account ${role} created or already there"
  done

  # --- 4. stop: the WAL is checkpointed on a clean stop -----------------------

  # Never write to the database of a running container (design section 8).
  run_compose stop lms >/dev/null
  STOPPED=1
  [ -f "$DB" ] || die "no database at ${DB}"
  [ ! -s "$DB-wal" ] ||
    die "the database still has a write-ahead log after the stop: not writing to it. Start and stop LMS again, then rerun init.sh"
  [ -w "$DB" ] ||
    die "${DB} is not writable by this user (a Linux host with root-owned or uid 100 files): see LMS_RUN_AS in servers/lms/compose.yaml, then reset.sh lms --yes"
  dbver="$(db 'SELECT db_version FROM version_info;')"
  [ "$dbver" = "$EXPECTED_DB_VERSION" ] ||
    die "LMS database version is '${dbver}', this script knows ${EXPECTED_DB_VERSION} (LMS 3.82.0): re-read the tables auth_token and media_library before changing it (design section 12)"
  [ "$(db "SELECT type FROM user WHERE login_name='$(name_of ADMIN)';")" = "1" ] ||
    die "$(name_of ADMIN) is not an admin: another user existed before it. Run reset.sh lms --yes and start again"
  [ "$(db "SELECT count(*) FROM user WHERE login_name IN ('$(name_of USER)','$(name_of LIMITED)') AND type=0;")" = "2" ] ||
    die "the regular accounts are missing or are admins: run reset.sh lms --yes and start again"

  # --- 5. API keys and the library --------------------------------------------

  # Columns as AuthToken::persist writes them (AuthToken.hpp:63-71): domain
  # 'subsonic', the key in clear text (a lower-case UUID, as
  # SubsonicSettingsView.cpp:214-232 makes it), no expiry, no use limit
  # (main.cpp:484-487). The settings page clears the user's old keys before
  # it creates one, so the old ones are deleted here too (a rerun after a
  # failure does not leave several keys).
  sql="BEGIN;"
  for role in $ROLES; do
    key="$(uuidgen | tr '[:upper:]' '[:lower:]')"
    printf -v "${role}_SECRET" '%s' "$key"
    printf -v "${role}_USER" '%s' "$(name_of "$role")"
    sql="${sql}
DELETE FROM auth_token WHERE domain='subsonic' AND user_id=(SELECT id FROM user WHERE login_name='$(name_of "$role")');
INSERT INTO auth_token(version,domain,value,expiry,use_count,last_used,max_use_count,user_id)
  SELECT 0,'subsonic','${key}',NULL,0,NULL,NULL,id FROM user WHERE login_name='$(name_of "$role")';"
  done
  # Libraries exist only in the database (MediaLibrary.hpp:60-65). One row.
  sql="${sql}
INSERT INTO media_library(version,path,name)
  SELECT 0,'${LIBRARY_PATH}','${LIBRARY_NAME}'
  WHERE NOT EXISTS (SELECT 1 FROM media_library WHERE path='${LIBRARY_PATH}');
COMMIT;"
  db "$sql"
  write_secrets
  say "API keys stored in the database and in .secrets/lms.env (variables: SERVER SERVER_VERSION CLIENT_BASE_URL and per role _USER _SECRET _AUTH)"
  [ "$(db "SELECT count(*) FROM auth_token WHERE domain='subsonic';")" -ge 3 ] ||
    die "the API key rows were not written"

  # --- 6. start again ---------------------------------------------------------

  run_compose start lms >/dev/null
  STOPPED=0
  "$HERE/wait.sh"
  for role in $ROLES; do
    subsonic_call "$role" ping
    sub_ok || die "${role} cannot sign in with its new API key (HTTP ${SUB_HTTP}, Subsonic error '$(sub_error_code)')"
  done
fi

# --- 7. scan -------------------------------------------------------------------

if [ "$need_scan" -eq 1 ]; then
  # No scan runs by itself ("Auto scan disabled!", ScannerService.cpp:329-330).
  # startScan is admin only (MediaLibraryScanning.cpp:60-67) and only requests
  # a scan.
  scans_before="$(scan_count)"
  subsonic_call ADMIN startScan
  sub_ok || die "startScan failed (HTTP ${SUB_HTTP}, Subsonic error '$(sub_error_code)')"
  scan_deadline=$(($(date +%s) + SCAN_TIMEOUT))
  scan_line=""
  while [ "$(date +%s)" -lt "$scan_deadline" ]; do
    if [ "$(scan_count)" -gt "$scans_before" ]; then
      scan_line="$(run_compose logs --no-color --no-log-prefix lms 2>/dev/null | grep 'DB UPDATER\] Scan complete' | tail -n 1 || true)"
      break
    fi
    sleep 1
  done
  [ -n "$scan_line" ] || die "the scan started by init did not finish within ${SCAN_TIMEOUT} s (logs.sh lms)"
  say "scan: ${scan_line#*Scan complete. }"
fi

# --- 8. final record and sign-in report ----------------------------------------

for role in $ROLES; do
  subsonic_call "$role" ping
  sub_ok || die "${role} cannot sign in with the Subsonic API (HTTP ${SUB_HTTP})"
  say "${role} signs in (ping HTTP ${SUB_HTTP}, status ok, $(auth_of "$role") mode)"
done
subsonic_call USER getMusicFolders
sub_ok || die "getMusicFolders failed (HTTP ${SUB_HTTP})"
say "music folders visible to USER: $(jq -r '."subsonic-response".musicFolders.musicFolder | length' "$WORK/body.json")"
# Not called here: the refusal of an admin-only operation for LIMITED (error 50,
# observed). LMS logs the parameters of every failed Subsonic call, the sign-in
# token included, so init.sh does not provoke one. That LIMITED is a regular
# user (type 0) was checked in the database above.
say "done in $(($(date +%s) - START)) s"
