#!/usr/bin/env bash
# shellcheck source-path=SCRIPTDIR
# Prepare a started Ampache (DOCKER-008): create the four test accounts, give
# the level-25 and level-5 ones a Subsonic password, switch off everything
# that reaches the internet, optionally switch transcoding on, add the music
# catalogue, scan it, and write the credentials to .secrets/ampache.env
# (git-ignored). No browser and no manual step. Order: up.sh ampache, then this
# script (it runs wait.sh itself).
#
# Safe to run twice: when .secrets/ampache.env exists, every account signs in
# and the catalogue already holds the dataset's songs, only the (idempotent)
# configuration steps run (configuration, sharing, podcast catalogue) and the
# rest is skipped. Sharing and the podcast catalogue (ENV-060) never touch an
# account, a password or the secrets file. After reset.sh the old
# passwords no longer work, so the whole procedure runs again with new ones.
# When the server has users that the secrets file does not match, it stops and
# asks for reset.sh ampache --yes.
#
# Variant for MEDIA-005 (transcoding): AMPACHE_TRANSCODE=1 in .env, or in the
# environment of this script, turns ffmpeg transcoding on (see "5. Transcoding"
# below); 0 or unset turns it off again. Every run applies the chosen value,
# so the variant is switched by running init.sh once more; no scan is needed.
#
# Log privacy. This script prints variable names, HTTP and Subsonic status
# codes and counts, never passwords or request lines; bin/cli prints the
# password of a new account, so its output is discarded. The container side
# keeps no request line with a query string: the Apache access log is replaced
# by an empty configuration (compose.yaml, apache-no-access-log.conf) and
# Ampache's own log is off (config key "debug" is commented out in the
# installed ampache.cfg.php). One exception cannot be changed from here: the
# image script create_mysql_admin_user.sh prints the password of the
# container-internal database user into the container log at the first start
# (entrypoint.sh); that database is not reachable from outside.
#
# Sources (DOCKER_TEST_ENVIRONMENT_DESIGN.md section 8 "Ampache" and 11,
# docs/api/evidence/server-ampache.md, and the image's own files read inside
# the running container); every step below says which.
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=../../lib.sh
. "$HERE/../../lib.sh"

# shellcheck disable=SC2034 # read by lib.sh usage()
USAGE="servers/ampache/init.sh"
# shellcheck disable=SC2034
SUMMARY="Create the Ampache test accounts, catalogue and scan, and write .secrets/ampache.env (idempotent)."

case "${1:-}" in
  -h | --help)
    echo "Usage: $USAGE"
    echo
    echo "$SUMMARY Run after up.sh; it waits for Ampache itself (wait.sh)."
    echo "Set AMPACHE_TRANSCODE=1 in .env for the transcoding variant (MEDIA-005)."
    echo "Needs on the host: docker compose, curl, jq, openssl."
    exit 0
    ;;
esac
[ "$#" -eq 0 ] || usage_error "unexpected argument: $1"

# --- 0. preconditions --------------------------------------------------------

missing=""
for tool in curl jq openssl; do
  command -v "$tool" >/dev/null 2>&1 || missing="$missing $tool"
done
[ -z "$missing" ] ||
  die "missing on this machine:${missing}. Install them (macOS: brew install${missing}; Debian or Ubuntu: apt install${missing})."

select_target ampache
# shellcheck source=server.env
. "$HERE/server.env"

ROLES="ADMIN USER SPECIAL LIMITED"
SECRETS_DIR="$ROOT/.secrets"
SECRETS_FILE="$SECRETS_DIR/ampache.env"
MANIFEST="$ROOT/dataset/out/manifest.json"
SCAN_TIMEOUT="${AMPACHE_SCAN_TIMEOUT:-600}"
TRANSCODE="${AMPACHE_TRANSCODE:-$AMPACHE_TRANSCODE_DEFAULT}"
case "$TRANSCODE" in
  0 | 1) ;;
  *) die "AMPACHE_TRANSCODE must be 0 or 1 (got '${TRANSCODE}')" ;;
esac
# The fixed test password of the special-characters account (design sections 7
# and 11): tests need this exact text; it is test-only.
SPECIAL_PASSWORD='a&b#c+d%41 è'

# A published port bound to 0.0.0.0 is reached through the loopback address.
HOST="$BIND_ADDRESS"
[ "$HOST" != "0.0.0.0" ] || HOST="127.0.0.1"
# What a user types in Cithara for this server.
CLIENT_BASE_URL="http://${HOST}:${AMPACHE_PORT}${BASE_PATH}"
# AMPACHE_IMAGE=repo:8.4.0@sha256:...  ->  8.4.0 (replaced by what ping says)
SERVER_VERSION="${AMPACHE_IMAGE#*:}"
SERVER_VERSION="${SERVER_VERSION%%@*}"

[ -f "$MANIFEST" ] ||
  die "dataset/out is missing: run tools/api-compat/dataset/generate.sh first, then reset.sh ampache --yes and up.sh ampache"
EXPECTED_SONGS="$(jq -r '[.files[] | select(.kind == "audio")] | length' "$MANIFEST")"

WORK="$(mktemp -d)"
trap 'rm -rf -- "$WORK"' EXIT
START="$(date +%s)"
say() { echo "ampache init: $*"; }

# --- helpers -----------------------------------------------------------------

name_of() {
  local v="ACCOUNT_NAME_$1"
  printf '%s' "${!v}"
}
level_of() {
  local v="ACCOUNT_LEVEL_$1"
  printf '%s' "${!v}"
}
auth_of() {
  local v="AUTH_$1"
  printf '%s' "${!v}"
}
secret_of() {
  local v="${1}_SECRET"
  printf '%s' "${!v}"
}

# random_alnum <length>: letters and digits only (design section 7).
random_alnum() {
  local want="$1" out=""
  while [ "${#out}" -lt "$want" ]; do
    out="${out}$(LC_ALL=C dd if=/dev/urandom bs=64 count=1 2>/dev/null | LC_ALL=C tr -dc 'A-Za-z0-9')"
  done
  printf '%s' "${out:0:want}"
}

# md5 of stdin as lower-case hex (Subsonic token sign-in: md5(secret + salt),
# server-ampache.md section 2, AuthenticationManager.php:152-169).
md5_hex() {
  openssl dgst -md5 | awk '{print $NF}'
}

# db <sql>: runs SQL in the container's MariaDB as root (no password, local
# socket only: create_mysql_admin_user.sh of the image), tab separated, no
# header. The statements here contain no secret.
db() {
  run_compose exec -T ampache mysql -uroot -N -B ampache -e "$1"
}

# cli <bin/cli arguments>: Ampache's command line as the web server user
# (design section 8: "as www-data"). Output is discarded by the callers that
# handle passwords.
cli() {
  run_compose exec -T -u www-data ampache php /var/www/bin/cli "$@"
}

# kv <name> <value>: one KEY='value' line (no single quote in a value).
kv() {
  case "$2" in
    *"'"*) die "value of $1 contains a single quote; the secrets file cannot hold it" ;;
  esac
  printf "%s='%s'\n" "$1" "$2"
}

# write_secrets: KEY='value' lines, mode 600, replaced atomically.
write_secrets() {
  local role tmp
  mkdir -p "$SECRETS_DIR"
  tmp="$(umask 077 && mktemp "$SECRETS_DIR/.ampache.env.XXXXXX")"
  {
    kv SERVER ampache
    kv SERVER_VERSION "$SERVER_VERSION"
    kv CLIENT_BASE_URL "$CLIENT_BASE_URL"
    for role in $ROLES; do
      kv "${role}_USER" "$(name_of "$role")"
      kv "${role}_SECRET" "$(secret_of "$role")"
      kv "${role}_AUTH" "$(auth_of "$role")"
    done
  } >"$tmp"
  chmod 600 "$tmp"
  mv -f "$tmp" "$SECRETS_FILE"
}

# subsonic_call <role> <operation> [name=value ...]
# Subsonic call signed in the way the role's AUTH says (token: t and s; legacy:
# p). Sets SUB_HTTP (000 when nothing answered) and leaves the JSON answer in
# $WORK/body.json. A legacy password goes into a file in the private $WORK
# folder and is read by curl from there (name@file), so it is in no argument
# list. curl runs silent (-s): no URL is ever printed.
subsonic_call() {
  local role="$1" op="$2" salt token pair
  shift 2
  local args=(-s -G -o "$WORK/body.json" -w '%{http_code}' --max-time 30
    --data-urlencode "u=$(name_of "$role")" --data-urlencode "v=1.16.1"
    --data-urlencode "c=cithara-test-init" --data-urlencode "f=json")
  if [ "$(auth_of "$role")" = "token" ]; then
    salt="$(random_alnum 12)"
    token="$(printf '%s%s' "$(secret_of "$role")" "$salt" | md5_hex)"
    args+=(--data-urlencode "t=$token" --data-urlencode "s=$salt")
  else
    (umask 077 && printf '%s' "$(secret_of "$role")" >"$WORK/p")
    args+=(--data-urlencode "p@$WORK/p")
  fi
  for pair in "$@"; do
    args+=(--data-urlencode "$pair")
  done
  SUB_HTTP="$(curl "${args[@]}" "${CLIENT_BASE_URL}${SUBSONIC_PATH}/${op}" 2>/dev/null)" || SUB_HTTP=000
  rm -f "$WORK/p"
}
sub_status() { jq -r '."subsonic-response".status // "none"' "$WORK/body.json" 2>/dev/null || echo none; }
sub_error() { jq -r '."subsonic-response".error.code // "none"' "$WORK/body.json" 2>/dev/null || echo none; }
sub_ok() { [ "$SUB_HTTP" = "200" ] && [ "$(sub_status)" = "ok" ]; }

# --- 1. server is up ---------------------------------------------------------

"$HERE/wait.sh"

# --- 2. accounts -------------------------------------------------------------

for role in $ROLES; do
  printf -v "${role}_SECRET" ''
done

# Second-run skip: reuse the secrets file when every account still signs in.
accounts_ok=0
if [ -f "$SECRETS_FILE" ]; then
  accounts_ok=1
  for role in $ROLES; do
    # Written by this script as KEY='value' lines (no quote inside a value).
    printf -v "${role}_SECRET" '%s' "$(sed -n "s/^${role}_SECRET='\(.*\)'\$/\1/p" "$SECRETS_FILE")"
    [ -n "$(secret_of "$role")" ] || accounts_ok=0
  done
  if [ "$accounts_ok" -eq 1 ]; then
    for role in $ROLES; do
      subsonic_call "$role" ping
      sub_ok || accounts_ok=0
    done
  fi
fi

if [ "$accounts_ok" -eq 1 ]; then
  say "accounts already in place (every secret in .secrets/ampache.env signs in)"
else
  existing="$(db 'SELECT COUNT(*) FROM user')"
  [ "$existing" = "0" ] ||
    die "the server already has ${existing} account(s) that .secrets/ampache.env does not match. Run: tools/api-compat/reset.sh ampache --yes, then up.sh ampache and init.sh again"

  # Passwords (design section 7): random alphanumeric, the special one fixed.
  # ADMIN's secret is its account password (Legacy sign-in); SPECIAL's too.
  # USER and LIMITED get a random account password that is not kept (nothing
  # signs in with it: Cithara uses the Subsonic password) and a random
  # Subsonic password, which is their secret.
  # shellcheck disable=SC2034 # secret_of reads <ROLE>_SECRET by name
  {
    ADMIN_SECRET="$(random_alnum 24)"
    USER_SECRET="$(random_alnum 24)"
    SPECIAL_SECRET="$SPECIAL_PASSWORD"
    LIMITED_SECRET="$(random_alnum 24)"
  }

  for role in $ROLES; do
    name="$(name_of "$role")"
    level="$(level_of "$role")"
    case "$(auth_of "$role")" in
      legacy) account_pw="$(secret_of "$role")" ;;
      *) account_pw="$(random_alnum 24)" ;;
    esac
    # bin/cli admin:addUser <name> -p <password> -e <e-mail> -l <level>
    # (design section 8; options read from `admin:addUser --help` in the
    # image). It prints the password: output discarded. The value goes through
    # the environment of docker compose (-e AMPACHE_INIT_PW), not an argument.
    export AMPACHE_INIT_PW="$account_pw"
    # shellcheck disable=SC2016 # the variables expand inside the container
    run_compose exec -T -u www-data -e AMPACHE_INIT_PW ampache sh -c \
      'exec php /var/www/bin/cli admin:addUser "$0" -p "$AMPACHE_INIT_PW" -e "$1" -l "$2"' \
      "$name" "${name}@test.invalid" "$level" >/dev/null 2>&1 ||
      die "bin/cli admin:addUser failed for ${role}"
    unset AMPACHE_INIT_PW
    [ "$(db "SELECT COUNT(*) FROM user WHERE username='${name}' AND access=${level}")" = "1" ] ||
      die "${role} was not created at level ${level}"
    say "account ${role} created (level ${level})"
  done

  # Subsonic password for the token accounts: bin/cli admin:updateUser <name>
  # --subsonic <password> (design section 8; refused for level 100, which is
  # why ADMIN is Legacy; needs secret_key, which the installer wrote). The
  # level-5 guest accepts one too (observed).
  for role in $ROLES; do
    [ "$(auth_of "$role")" = "token" ] || continue
    name="$(name_of "$role")"
    export AMPACHE_INIT_PW
    AMPACHE_INIT_PW="$(secret_of "$role")"
    # shellcheck disable=SC2016 # the variables expand inside the container
    run_compose exec -T -u www-data -e AMPACHE_INIT_PW ampache sh -c \
      'exec php /var/www/bin/cli admin:updateUser "$0" --subsonic "$AMPACHE_INIT_PW"' \
      "$name" >/dev/null 2>&1 ||
      die "bin/cli admin:updateUser --subsonic failed for ${role}"
    unset AMPACHE_INIT_PW
    [ "$(db "SELECT COUNT(*) FROM user WHERE username='${name}' AND subsonic_secret IS NOT NULL")" = "1" ] ||
      die "${role} has no Subsonic password after admin:updateUser"
    say "account ${role}: Subsonic password set by bin/cli"
  done

  # Write the secrets now: from here on a failure must not lose the passwords
  # of accounts that exist.
  subsonic_call ADMIN ping
  sub_ok || die "ADMIN cannot sign in right after creation (HTTP ${SUB_HTTP}, Subsonic error $(sub_error))"
  SERVER_VERSION="$(jq -r '."subsonic-response".serverVersion // empty' "$WORK/body.json")"
  [ -n "$SERVER_VERSION" ] || SERVER_VERSION="${AMPACHE_IMAGE#*:}"
  SERVER_VERSION="${SERVER_VERSION%%@*}"
  write_secrets
  say "wrote .secrets/ampache.env (variables: SERVER SERVER_VERSION CLIENT_BASE_URL and per role _USER _SECRET _AUTH)"
fi
if [ -f "$SECRETS_FILE" ]; then
  SERVER_VERSION="$(sed -n "s/^SERVER_VERSION='\(.*\)'\$/\1/p" "$SECRETS_FILE")"
fi

# --- 3. configuration --------------------------------------------------------

# cfg_apply: stdin holds one operation per line, tab separated:
#   set<TAB>key<TAB>value    uncomment or replace the first "[;]key = ..." line
#                            of ampache.cfg.php (appended when absent)
#   unset<TAB>key            comment the first "key = ..." line out
# The edit runs inside the container as root (the file belongs to root there;
# the web server only reads it) in one awk pass, and says whether it changed
# anything. The file format is the installed ampache.cfg.php (read there).
#
# The script that runs inside the container (POSIX sh and awk), kept in a
# variable so that its quotes stay readable.
read -r -d '' CFG_SCRIPT <<'EOS' || true
cfg=/var/www/config/ampache.cfg.php
ops=$(mktemp); new=$(mktemp)
cat >"$ops"
awk -F"\t" '
  NR == FNR { op[$2] = $1; val[$2] = $3; order[++n] = $2; next }
  {
    key = ""
    if (match($0, /^;?[a-z_0-9]+[ \t]*=/)) {
      key = substr($0, RSTART, RLENGTH); sub(/^;/, "", key); sub(/[ \t]*=$/, "", key)
    }
    if (key in op && !(key in done)) {
      done[key] = 1
      if (op[key] == "set") { print key " = \"" val[key] "\""; next }
      if (substr($0, 1, 1) != ";") { print ";" $0; next }
    }
    print
  }
  END { for (i = 1; i <= n; i++) { k = order[i]; if (op[k] == "set" && !(k in done)) print k " = \"" val[k] "\"" } }
' "$ops" "$cfg" >"$new"
if cmp -s "$new" "$cfg"; then echo unchanged; else cat "$new" >"$cfg"; echo changed; fi
rm -f "$ops" "$new"
EOS

cfg_apply() {
  run_compose exec -T ampache sh -c "$CFG_SCRIPT"
}

# 3a. Nothing may reach the internet (task rule). Facts, all read in the
#     installed configuration and database of the running image:
#     - every plug-in that talks to an outside service (Last.fm, MusicBrainz,
#       Deezer, ...) is "Disabled" after the install (bin/cli admin:listModules);
#     - art_order lists spotify and musicbrainz as outside sources for the art
#       search that the scan runs: reduced to the local ones;
#     - lastfm_api_key ships with a key: emptied;
#     - the system preference "autoupdate" ("Check for Ampache updates
#       automatically", default 1) asks GitHub for the latest version: set to 0.
ops="$(printf 'set\tart_order\tdb,tags,folder\nset\tlastfm_api_key\t\n')"
# 3a'. The Subsonic stream and download calls fetch the audio from Ampache's
#     own play endpoint over HTTP from inside the container (StreamingHandler
#     follow_stream, server-ampache.md section 4 and "Streams also need the
#     server to reach itself over HTTP"). The address is taken from the
#     client's request (127.0.0.1:4604 from the host, a port nothing listens on
#     inside the container): without local_web_path, stream answered HTTP 200
#     with an empty body (observed). The config key documents exactly this case
#     ("access the server from within the same host", ampache.cfg.php.dist).
ops="${ops}"$'\n'"$(printf 'set\tlocal_web_path\thttp://localhost')"
# 3b. Transcoding (MEDIA-005). Off in the installed configuration: no
#     transcode_cmd, no transcode_<type>, so originals are always sent and
#     client-requested transcodes are ignored (server-ampache.md section 6).
#     On: the installer's own "ffmpeg" template (InstallationHelper.php:295-317,
#     via server-ampache.md section 6): transcode_cmd = ffmpeg, encode_target =
#     mp3, and transcode_<type> = allowed for m4a, flac, mpc, ogg and wav; the
#     encode_args_* lines are already in the file. ffmpeg is in the image
#     (/usr/bin/ffmpeg, observed). The user preference "transcode" is
#     "default" (follow the server) and "transcode_bitrate" 128000.
if [ "$TRANSCODE" = "1" ]; then
  ops="${ops}"$'\n'"$(printf 'set\ttranscode_cmd\tffmpeg\nset\tencode_target\tmp3\nset\ttranscode_m4a\tallowed\nset\ttranscode_flac\tallowed\nset\ttranscode_mpc\tallowed\nset\ttranscode_ogg\tallowed\nset\ttranscode_wav\tallowed')"
else
  ops="${ops}"$'\n'"$(printf 'unset\ttranscode_cmd\nunset\tencode_target\nunset\ttranscode_m4a\nunset\ttranscode_flac\nunset\ttranscode_mpc\nunset\ttranscode_ogg\nunset\ttranscode_wav')"
fi
cfg_result="$(printf '%s\n' "$ops" | cfg_apply)" || die "editing ampache.cfg.php failed"
say "configuration: ampache.cfg.php ${cfg_result} (art_order local only, lastfm_api_key empty, transcoding $([ "$TRANSCODE" = "1" ] && echo ON || echo off))"

# The preference exists once as a default (table preference) and once per user
# (user_preference, user -1 is the system row): both set to 0.
db "UPDATE preference SET value='0' WHERE name='autoupdate';
UPDATE user_preference up JOIN preference p ON p.id = up.preference SET up.value='0' WHERE p.name='autoupdate'" >/dev/null
[ "$(db "SELECT COUNT(*) FROM user_preference up JOIN preference p ON p.id = up.preference WHERE p.name='autoupdate' AND up.value<>'0'")" = "0" ] ||
  die "the update check could not be switched off"
say "configuration: update check (autoupdate) off"

# 3c. Sharing (ENV-060). The preference "share" ("Allow Share", default 0)
#     decides whether the Subsonic createShare, updateShare and deleteShare
#     work: with it off they answer error 50 (server-ampache.md section 3,
#     Subsonic ShareHandler: AmpConfig::get('share')). AmpConfig takes the value
#     of the signed-in user's own row, so it is switched on in the default
#     (table preference, which new accounts copy), in the system row (user -1)
#     and in every account's row, like autoupdate above. Plain UPDATEs, run on
#     every start: they touch no account, password or secrets file.
db "UPDATE preference SET value='1' WHERE name='share';
UPDATE user_preference up JOIN preference p ON p.id = up.preference SET up.value='1' WHERE p.name='share'" >/dev/null
[ "$(db "SELECT COUNT(*) FROM user_preference up JOIN preference p ON p.id = up.preference WHERE p.name='share' AND up.value<>'1'")" = "0" ] ||
  die "sharing (preference share) could not be switched on"
say "configuration: sharing (preference share) on for the default, the system row and every account"

# --- 4. catalogue and scan -----------------------------------------------------

songs="$(db 'SELECT COUNT(*) FROM song')"
catalogs="$(db "SELECT COUNT(*) FROM catalog WHERE name='${CATALOG_NAME}'")"
if [ "$songs" = "$EXPECTED_SONGS" ] && [ "$catalogs" = "1" ]; then
  say "catalogue '${CATALOG_NAME}' already scanned (${songs} songs): nothing to do"
else
  if [ "$catalogs" = "0" ]; then
    # bin/cli run:addCatalog <name> <path> <type> (design section 8); the
    # file and folder patterns keep the defaults.
    cli run:addCatalog "$CATALOG_NAME" "$CATALOG_PATH" music >/dev/null 2>&1 || die "bin/cli run:addCatalog failed"
    say "catalogue '${CATALOG_NAME}' created for ${CATALOG_PATH}"
  fi
  # bin/cli run:updateCatalog -a -i -g -s <name>: -a adds the media files,
  # -i also imports playlist files, -g gathers art (local sources only, see
  # 3a), -s scans the folders so that the Subsonic folder views (getIndexes)
  # have their tree (options from `run:updateCatalog --help`, server-ampache.md
  # section 3). The command blocks until it is done (observed); the output
  # lists file names and is reduced to its summary lines.
  say "scanning ${CATALOG_PATH} (${EXPECTED_SONGS} audio files in the manifest) ..."
  scan_log="$WORK/scan.log"
  scan_start="$(date +%s)"
  cli run:updateCatalog -a -i -g -s "$CATALOG_NAME" >"$scan_log" 2>&1 &
  scan_pid=$!
  while kill -0 "$scan_pid" 2>/dev/null; do
    if [ $(($(date +%s) - scan_start)) -ge "$SCAN_TIMEOUT" ]; then
      kill "$scan_pid" 2>/dev/null || true
      die "the scan did not finish within ${SCAN_TIMEOUT} s (logs.sh ampache)"
    fi
    sleep 1
  done
  wait "$scan_pid" || die "bin/cli run:updateCatalog failed (exit status $?)"
  say "scan finished after $(($(date +%s) - scan_start)) s: $(sed 's/\x1b\[[0-9;]*m//g' "$scan_log" | grep -E 'Total Time|Scan finished' | tr -s ' ' | paste -sd ';' - | sed 's/;/; /g')"
  songs="$(db 'SELECT COUNT(*) FROM song')"
fi
[ "$songs" = "$EXPECTED_SONGS" ] ||
  die "the catalogue holds ${songs} songs, the manifest lists ${EXPECTED_SONGS} audio files (see expected.yaml count_adjustments for Ampache)"
say "songs: ${songs} (manifest ${EXPECTED_SONGS}); albums: $(db 'SELECT COUNT(*) FROM album'); artists: $(db 'SELECT COUNT(*) FROM artist')"
say "playlists imported from the dataset's playlist files (user playlists in the database): $(db 'SELECT COUNT(*) FROM playlist')"

# 4b. Podcast catalogue (ENV-060). Subsonic createPodcastChannel needs the
#     "podcast" feature on (ampache.cfg.php "podcast", true in the installed
#     file), an account of level 75 or more (ADMIN, level 100) and at least one
#     catalogue of type podcast that the account may see. Without one,
#     get_catalogs('podcast') holds only the orphan id 0 and the call answers
#     error 70 (OpenSubsonic PodcastHandler, read in the image). bin/cli
#     run:addCatalog takes the media type as its third argument ("podcast");
#     it adds the catalogue to every catalogue filter group, so the accounts
#     (all in the DEFAULT group) see it. The folder must exist and be writable
#     by the web server: the downloaded episodes go there. The folder is made
#     on every run (a re-created container has lost the path, the database
#     remembers it); the catalogue only when it is missing. No account,
#     password or secrets file is touched, and getMusicFolders and the song
#     counts above only look at music catalogues.
run_compose exec -T -u www-data ampache mkdir -p "$PODCAST_CATALOG_PATH" >/dev/null 2>&1 ||
  die "cannot create ${PODCAST_CATALOG_PATH} in the container as www-data"
if [ "$(db "SELECT COUNT(*) FROM catalog WHERE name='${PODCAST_CATALOG_NAME}'")" = "0" ]; then
  cli run:addCatalog "$PODCAST_CATALOG_NAME" "$PODCAST_CATALOG_PATH" podcast >/dev/null 2>&1 ||
    die "bin/cli run:addCatalog (podcast) failed"
  say "podcast catalogue '${PODCAST_CATALOG_NAME}' created for ${PODCAST_CATALOG_PATH}"
else
  say "podcast catalogue '${PODCAST_CATALOG_NAME}' already there"
fi
[ "$(db "SELECT COUNT(*) FROM catalog c JOIN catalog_filter_group_map m ON m.catalog_id = c.id WHERE c.name='${PODCAST_CATALOG_NAME}' AND c.gather_types='podcast' AND m.group_id=0 AND m.enabled=1")" = "1" ] ||
  die "the catalogue '${PODCAST_CATALOG_NAME}' is not an enabled podcast catalogue of the default filter group"

# --- 5. sign-in report -------------------------------------------------------

for role in $ROLES; do
  subsonic_call "$role" ping
  say "${role} signs in with $(auth_of "$role") mode: ping HTTP ${SUB_HTTP}, Subsonic status $(sub_status)"
  sub_ok || die "${role} cannot sign in with the Subsonic API"
done
# Admin-only operation: refreshPodcasts needs access level 75 (server-ampache.md
# section 3): ADMIN is allowed, the others are refused with error 50.
for role in ADMIN USER LIMITED; do
  subsonic_call "$role" refreshPodcasts
  say "${role} refreshPodcasts (needs level 75): HTTP ${SUB_HTTP}, Subsonic status $(sub_status), error code $(sub_error)"
done
subsonic_call USER getMusicFolders
sub_ok || die "getMusicFolders failed for USER (HTTP ${SUB_HTTP})"
say "music folders visible to USER: $(jq -r '."subsonic-response".musicFolders.musicFolder | length' "$WORK/body.json")"
say "done in $(($(date +%s) - START)) s: server ${SERVER_VERSION} at the base URL in CLIENT_BASE_URL (.secrets/ampache.env)"
