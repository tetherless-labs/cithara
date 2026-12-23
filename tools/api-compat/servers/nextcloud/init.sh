#!/usr/bin/env bash
# shellcheck source-path=SCRIPTDIR
# Prepare a started Nextcloud: switch off everything that reaches the internet,
# set the trusted domains, install the Music app offline, create the test user,
# give the admin and the user a Music API password, copy the dataset into the
# files of each of them (Music's libraries are per account: the administrator
# test account needs its own to run the cases that need music), scan it (occ
# files:scan, then occ music:scan), and write the
# credentials to .secrets/nextcloud.env (git-ignored). No browser, no manual step.
# Safe to run twice: when every account still signs in and the library holds
# songs, it only re-checks the trusted domains and does nothing else.
#
# Procedure and every fact below: docs/api/plans/DOCKER_TEST_ENVIRONMENT_DESIGN.md
# sections 6, 7, 8 ("Nextcloud Music"), 11 and 13, and
# docs/api/evidence/server-nextcloud-music.md (token sign-in refused with 41;
# only the SHA-256 of the API password is stored, in oc_music_ampache_users).
# Scripts print variable names, never values, and no request line with a query
# string (the Subsonic calls are POST forms, so there is none).
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=../../lib.sh
. "$HERE/../../lib.sh"

# shellcheck disable=SC2034 # read by lib.sh usage()
USAGE="servers/nextcloud/init.sh"
# shellcheck disable=SC2034
SUMMARY="Set up Nextcloud Music (offline app install, accounts, API passwords, dataset, scans) and write .secrets/nextcloud.env (idempotent)."

case "${1:-}" in
  -h | --help)
    echo "Usage: $USAGE"
    echo
    echo "$SUMMARY Run after up.sh; it waits for the install itself (wait.sh --liveness)."
    echo "Needs on the host: docker compose, curl, jq, shasum or sha256sum."
    echo "The Music release archive is downloaded once into <DATA_ROOT>/cache/nextcloud/"
    echo "(the one outside request besides Docker Hub) and checked against its SHA-256."
    exit 0
    ;;
esac
[ "$#" -eq 0 ] || usage_error "unexpected argument: $1"

# --- 0. preconditions --------------------------------------------------------

missing=""
for tool in curl jq; do
  command -v "$tool" >/dev/null 2>&1 || missing="$missing $tool"
done
command -v sha256sum >/dev/null 2>&1 || command -v shasum >/dev/null 2>&1 || missing="$missing shasum"
[ -z "$missing" ] ||
  die "missing on this machine:${missing}. Install them (macOS: brew install${missing}; Debian or Ubuntu: apt install curl jq coreutils)."

select_target nextcloud
# shellcheck source=server.env
. "$HERE/server.env"

ROLES="ADMIN USER"
SECRETS_DIR="$ROOT/.secrets"
SECRETS_FILE="$SECRETS_DIR/nextcloud.env"
DATASET_DIR="$ROOT/dataset/out"
CACHE_DIR="$DATA_ROOT/cache/nextcloud"
ARCHIVE="$CACHE_DIR/nc-music-${NEXTCLOUD_MUSIC_VERSION}.tar.gz"
APPS_DIR="/var/www/html/custom_apps"
# Container side of the dataset mount and the user's folder for it
# (compose.yaml; design section 6: init.sh copies the dataset into
# data/<user>/files/Music).
DATASET_IN_CONTAINER="/dataset/music"
# Music's API password: the characters and the length its own settings page
# uses (SettingController.php:40-43: length 12, URL-safe charset without
# look-alike characters).
API_PASSWORD_CHARSET='abcdefghijkmnopqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789'
API_PASSWORD_LENGTH=12

# A published port bound to 0.0.0.0 is reached through the loopback address.
HOST="$BIND_ADDRESS"
[ "$HOST" != "0.0.0.0" ] || HOST="127.0.0.1"
BASE_URL="http://${HOST}:${NEXTCLOUD_PORT}"
CLIENT_BASE_URL="${BASE_URL}${SUBSONIC_PATH}"

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
START="$(date +%s)"

say() { echo "nextcloud init: $*"; }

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
web_of() {
  local v="${1}_WEB_PASSWORD"
  printf '%s' "${!v}"
}

# random_chars <charset> <length>
random_chars() {
  local charset="$1" want="$2" out=""
  while [ "${#out}" -lt "$want" ]; do
    out="${out}$(LC_ALL=C dd if=/dev/urandom bs=256 count=1 2>/dev/null | LC_ALL=C tr -dc "$charset")"
  done
  printf '%s' "${out:0:want}"
}
random_alnum() { random_chars 'A-Za-z0-9' "$1"; }

sha256_hex() {
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum | cut -d' ' -f1
  else
    shasum -a 256 | cut -d' ' -f1
  fi
}

# md5 of stdin as lower-case hex (the Subsonic token md5(password + salt)).
md5_hex() {
  if command -v md5sum >/dev/null 2>&1; then
    md5sum | cut -d' ' -f1
  elif command -v md5 >/dev/null 2>&1; then
    md5 -q
  else
    openssl md5 -r | cut -d' ' -f1
  fi
}

# occ <arguments>: as www-data, the user the web server runs as. Output and
# the exit status are occ's. stdin is closed so that exec never waits for it.
occ() {
  run_compose exec -T -u www-data nextcloud php occ "$@" </dev/null
}

# user_exists <login>: occ prints an error (not JSON) for an unknown user.
user_exists() {
  local out
  out="$(occ user:info --output=json "$1" 2>/dev/null || true)"
  [ "$(printf '%s' "$out" | jq -r '.user_id // empty' 2>/dev/null || true)" = "$1" ]
}

# occ_pw <password> <arguments>: like occ, with the password in OC_PASS
# (--password-from-env). The value goes through the environment of this
# process, not through a command line.
occ_pw() {
  local pw="$1"
  shift
  OC_PASS="$pw" run_compose exec -T -u www-data -e OC_PASS nextcloud php occ "$@" </dev/null
}

# in_nextcloud <command...>: any command in the nextcloud container as www-data.
in_nextcloud() {
  run_compose exec -T -u www-data nextcloud "$@" </dev/null
}

# sql: reads SQL from stdin and runs it on Nextcloud's database as the
# application's database user (the password is read inside the container from
# the file nextcloud-secrets wrote); tab-separated rows, no header.
sql() {
  # shellcheck disable=SC2016 # the $(...) must expand inside the container
  run_compose exec -T nextcloud-db sh -c 'MYSQL_PWD="$(cat /run/secrets/db_password)" exec mariadb -unextcloud nextcloud -N -B'
}

# write_secrets: KEY='value' lines (no single quote in any value), mode 600.
write_secrets() {
  local role tmp
  mkdir -p "$SECRETS_DIR"
  tmp="$SECRETS_FILE.tmp.$$"
  for role in $ROLES; do
    case "$(secret_of "$role")$(name_of "$role")$(web_of "$role")" in
      *\'*) die "a value of ${role} contains a single quote: cannot be written to the secrets file" ;;
    esac
  done
  (
    umask 077
    {
      printf "SERVER='%s'\n" "$SERVER"
      printf "SERVER_VERSION='%s'\n" "$NEXTCLOUD_MUSIC_VERSION"
      printf "CLIENT_BASE_URL='%s'\n" "$CLIENT_BASE_URL"
      for role in $ROLES; do
        printf "%s_USER='%s'\n" "$role" "$(name_of "$role")"
        printf "%s_SECRET='%s'\n" "$role" "$(secret_of "$role")"
        printf "%s_AUTH='%s'\n" "$role" "$(auth_of "$role")"
        # Extra (not part of the common contract): the Nextcloud login
        # password of the account, for the web UI and WebDAV.
        printf "%s_WEB_PASSWORD='%s'\n" "$role" "$(web_of "$role")"
      done
    } >"$tmp"
  )
  mv "$tmp" "$SECRETS_FILE"
}

# subsonic_call <role> <endpoint> [curl args]: Legacy sign-in (u and p) as a
# POST form, so no query string exists. Sets SUB_HTTP (000 when nothing
# answered) and leaves the body in $WORK/body.json.
subsonic_call() {
  local role="$1" endpoint="$2"
  shift 2
  SUB_HTTP="$(curl -s --max-time 60 -o "$WORK/body.json" -w '%{http_code}' \
    --data-urlencode "u=$(name_of "$role")" --data-urlencode "p=$(secret_of "$role")" \
    --data-urlencode "c=cithara-test-init" --data-urlencode "v=1.16.1" \
    --data-urlencode "f=json" "$@" \
    "${CLIENT_BASE_URL}/rest/${endpoint}" 2>/dev/null)" || SUB_HTTP=000
}

# sub_ok: the last call answered HTTP 200 with status ok.
sub_ok() {
  [ "$SUB_HTTP" = "200" ] &&
    [ "$(jq -r '."subsonic-response".status // empty' "$WORK/body.json" 2>/dev/null)" = "ok" ]
}

# sub_error_code: the Subsonic error code of the last call, empty if none.
sub_error_code() {
  jq -r '."subsonic-response".error.code // empty' "$WORK/body.json" 2>/dev/null
}

# token_error_code <role>: sends the Subsonic token (t and s) of the role's
# API password and prints the Subsonic error code the server answers (41).
token_error_code() {
  local role="$1" salt token
  salt="$(random_alnum 12)"
  token="$(printf '%s%s' "$(secret_of "$role")" "$salt" | md5_hex)"
  SUB_HTTP="$(curl -s --max-time 60 -o "$WORK/body.json" -w '%{http_code}' \
    --data-urlencode "u=$(name_of "$role")" --data-urlencode "t=$token" \
    --data-urlencode "s=$salt" --data-urlencode "c=cithara-test-init" \
    --data-urlencode "v=1.16.1" --data-urlencode "f=json" \
    "${CLIENT_BASE_URL}/rest/ping" 2>/dev/null)" || SUB_HTTP=000
  sub_error_code
}

# --- trusted domains -----------------------------------------------------------

# ensure_trusted_domains: sets Nextcloud's trusted_domains to exactly the names
# of design sections 8 and 13: localhost, 127.0.0.1, the emulator's 10.0.2.2
# and ADVERTISED_HOST, plus the same three with the ports of the proxy (HTTP and
# HTTPS), whose Host header carries the port (proxy/README.md). Observed in
# DOCKER-009: Nextcloud 34 ignores the port when it compares, so the plain
# names are enough for every route; the port entries are kept because the
# proxy notes ask for them. Duplicates are dropped, so a rerun after a change
# of ADVERTISED_HOST in .env gives the new list.
ensure_trusted_domains() {
  local hosts h p entry i=0 current wanted=""
  hosts="localhost 127.0.0.1 10.0.2.2 ${ADVERTISED_HOST}"
  for h in $hosts; do
    case " $wanted " in *" $h "*) ;; *) wanted="$wanted $h" ;; esac
  done
  for p in "$PROXY_HTTP_PORT_NEXTCLOUD" "$PROXY_TLS_PORT_NEXTCLOUD"; do
    for h in localhost 10.0.2.2 "$ADVERTISED_HOST"; do
      entry="${h}:${p}"
      case " $wanted " in *" $entry "*) ;; *) wanted="$wanted $entry" ;; esac
    done
  done
  current="$(occ config:system:get trusted_domains 2>/dev/null | tr '\n' ' ' || true)"
  current="${current% }"
  # shellcheck disable=SC2086 # intentional word splitting of the list
  if [ "$current" = "${wanted# }" ]; then
    return 0
  fi
  # The old entries first (indexes from the highest), then the new list.
  local count
  count="$(occ config:system:get trusted_domains 2>/dev/null | grep -c . || true)"
  i=$((count - 1))
  while [ "$i" -ge 0 ]; do
    occ config:system:delete trusted_domains "$i" >/dev/null 2>&1 || true
    i=$((i - 1))
  done
  i=0
  for entry in $wanted; do
    occ config:system:set trusted_domains "$i" --value="$entry" >/dev/null
    i=$((i + 1))
  done
  say "trusted domains set ($i entries)"
}

# check_trusted_domains: Nextcloud answers status.php with HTTP 200 for each
# name (400 means an untrusted domain), and with 400 for a name that is not
# listed (a control).
check_trusted_domains() {
  local h code
  for h in localhost 10.0.2.2 "$ADVERTISED_HOST" \
    "10.0.2.2:${PROXY_TLS_PORT_NEXTCLOUD}" "localhost:${PROXY_TLS_PORT_NEXTCLOUD}" \
    "10.0.2.2:${PROXY_HTTP_PORT_NEXTCLOUD}" "${ADVERTISED_HOST}:${PROXY_TLS_PORT_NEXTCLOUD}"; do
    code="$(curl -s --max-time 10 -o /dev/null -w '%{http_code}' -H "Host: $h" "${BASE_URL}${LIVENESS_PATH}" 2>/dev/null || true)"
    [ "$code" = "200" ] || die "Nextcloud answers HTTP ${code} for the host name '${h}': it is not a trusted domain"
  done
  code="$(curl -s --max-time 10 -o /dev/null -w '%{http_code}' -H "Host: untrusted.invalid" "${BASE_URL}${LIVENESS_PATH}" 2>/dev/null || true)"
  [ "$code" = "400" ] || die "control failed: an unlisted host name got HTTP ${code} (expected 400)"
  say "trusted domains: localhost, 10.0.2.2, ADVERTISED_HOST and the proxy entries answer HTTP 200; an unlisted name answers 400"
}

# --- 1. server is up -----------------------------------------------------------

[ -f "$DATASET_DIR/manifest.json" ] ||
  die "dataset/out is missing: run tools/api-compat/dataset/generate.sh first, then reset.sh nextcloud --yes and up.sh nextcloud"
MANIFEST_FILES="$(jq -r '.totals.files' "$DATASET_DIR/manifest.json")"
MANIFEST_AUDIO="$(jq -r '.totals.audio_files' "$DATASET_DIR/manifest.json")"

"$HERE/wait.sh" --liveness
run_compose exec -T nextcloud true </dev/null >/dev/null 2>&1 ||
  die "the nextcloud container is not running: up.sh nextcloud"

# --- 2. second-run skip ------------------------------------------------------

for role in $ROLES; do
  # '%s' '': bash 3.2 leaves the variable unset when the format prints nothing.
  printf -v "${role}_USER" '%s' ''
  printf -v "${role}_SECRET" '%s' ''
  printf -v "${role}_WEB_PASSWORD" '%s' ''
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

songs_in_db() {
  printf "SELECT COUNT(*) FROM oc_music_tracks WHERE user_id = '%s';\n" "${1:-$LIBRARY_OWNER}" | sql
}

if [ "$accounts_ok" -eq 1 ] && [ "$(songs_in_db)" -gt 0 ] && [ "$(songs_in_db "$(name_of ADMIN)")" -gt 0 ]; then
  say "accounts, API passwords and the scanned library are already in place (every account signs in): nothing to do"
  ensure_trusted_domains
  check_trusted_domains
  say "done in $(($(date +%s) - START)) s (skipped)"
  exit 0
fi

# --- 3. internet off, trusted domains --------------------------------------------

user_exists "$(name_of ADMIN)" ||
  die "the admin '$(name_of ADMIN)' does not exist: the unattended install did not use NEXTCLOUD_ADMIN_USER (compose.yaml). reset.sh nextcloud --yes, up.sh nextcloud"

# Every key below stops a request to an outside server (acceptance: nothing
# may reach the internet). Source for each: the Nextcloud config.sample.php
# of the pinned image (/var/www/html/config/config.sample.php) and occ.
#   updatechecker             asks updates.nextcloud.com for the latest version
#   appstoreenabled           the app store (apps.nextcloud.com)
#   has_internet_connection   the connectivity checks of the admin overview
#   check_for_working_wellknown_setup  self requests of the admin overview
#   integrity.check.scheduled the daily code-integrity job (local only; off to keep the logs quiet)
#   enable_previews           previews of files, including remote content
#   lookup_server             publishing user data to lookup.nextcloud.com
#   skeletondirectory, templatedirectory  no sample files (a Nextcloud intro video would be scanned)
#   allow_local_remote_servers  the Music app may subscribe to http://feed/feed.xml
#                             (docs/api/evidence/server-nextcloud-music.md; aux/README.md)
#   default_language          English placeholders ("Unknown artist") in Music
#   logfile /dev/null         see the comment after the loop
for setting in \
  "updatechecker:false:boolean" \
  "appstoreenabled:false:boolean" \
  "has_internet_connection:false:boolean" \
  "check_for_working_wellknown_setup:false:boolean" \
  "integrity.check.scheduled:false:boolean" \
  "enable_previews:false:boolean" \
  "lookup_server::string" \
  "skeletondirectory::string" \
  "templatedirectory::string" \
  "allow_local_remote_servers:true:boolean" \
  "default_language:en:string" \
  "logfile:/dev/null:string"; do
  IFS=: read -r key value type <<<"$setting"
  occ config:system:set "$key" --value="$value" --type="$type" >/dev/null
done
# Log privacy (AGENTS.md:239, contract section 2): Nextcloud's own log
# (nextcloud.log, JSON) writes the full "url" of a request with its query
# string, and Music logs warnings such as "Request <op> is not supported" and
# error traces (with generated values in the arguments). Cithara's Legacy
# sign-in puts the API password in the query string, so the log would hold
# passwords. Observed in DOCKER-009. The file is therefore /dev/null: this
# server keeps no application log (Apache's access log is set up without the
# query string in apache-logformat.conf).
occ config:system:set loglevel --value=2 --type=integer >/dev/null
# No background job mode that runs on page requests: jobs would only call the
# internet (news, app store, update check).
occ background:cron >/dev/null
ensure_trusted_domains

# Apps that call out or publish data (design requirement: nothing reaches the
# internet): update notification, announcements feed, telemetry, first run
# wizard (video from the internet), support (subscription check), weather,
# recommendations, password policy (its
# Have-I-Been-Pwned check calls api.pwnedpasswords.com).
enabled_apps="$(occ app:list --output=json | jq -r '.enabled | keys[]')"
for app in updatenotification nextcloud_announcements survey_client firstrunwizard \
  support weather_status recommendations password_policy; do
  if printf '%s\n' "$enabled_apps" | grep -qx "$app"; then
    occ app:disable "$app" >/dev/null || die "occ app:disable ${app} failed"
  fi
done
# lookup_server_connector and appstore cannot be disabled (occ refuses: "can't
# be disabled", observed in DOCKER-009). Their outside calls are off through
# the lookup_server and appstoreenabled settings above.
say "internet access switched off (settings and apps); trusted domains set"

# --- 4. the Music app, offline ----------------------------------------------------

# Download once, check the SHA-256 before every use.
verify_archive() {
  [ -f "$ARCHIVE" ] && [ "$(sha256_hex <"$ARCHIVE")" = "$NEXTCLOUD_MUSIC_SHA256" ]
}
if ! verify_archive; then
  mkdir -p "$CACHE_DIR"
  rm -f "$ARCHIVE"
  say "downloading the Music ${NEXTCLOUD_MUSIC_VERSION} release archive (once; the only request outside Docker Hub)"
  curl -fsSL --max-time 300 -o "$ARCHIVE.part" "$NEXTCLOUD_MUSIC_URL" ||
    die "could not download the Music archive (${NEXTCLOUD_MUSIC_URL%/*}/...); a copy can be placed at ${ARCHIVE#"$ROOT"/}"
  mv "$ARCHIVE.part" "$ARCHIVE"
  verify_archive || {
    rm -f "$ARCHIVE"
    die "the downloaded Music archive does not match NEXTCLOUD_MUSIC_SHA256 in versions.env: refusing to use it"
  }
fi
say "Music ${NEXTCLOUD_MUSIC_VERSION} archive present and its SHA-256 matches"

installed_version="$(in_nextcloud sh -c "sed -n 's:.*<version>\\(.*\\)</version>.*:\\1:p' ${APPS_DIR}/music/appinfo/info.xml 2>/dev/null | head -n 1" || true)"
if [ -z "$installed_version" ]; then
  # tar as www-data, from stdin (the archive's top folder is "music").
  run_compose exec -T -u www-data nextcloud tar -xz -C "$APPS_DIR" <"$ARCHIVE"
  say "Music extracted into custom_apps"
elif [ "$installed_version" != "$NEXTCLOUD_MUSIC_VERSION" ]; then
  die "custom_apps holds Music ${installed_version}, versions.env says ${NEXTCLOUD_MUSIC_VERSION}: reset.sh nextcloud --yes and start again"
fi
if ! occ app:list --output=json | jq -r '.enabled | keys[]' | grep -qx music; then
  occ app:enable music >/dev/null
fi
[ "$(occ app:list --output=json | jq -r '.enabled.music // empty')" = "$NEXTCLOUD_MUSIC_VERSION" ] ||
  die "Music ${NEXTCLOUD_MUSIC_VERSION} is not enabled"
say "Music ${NEXTCLOUD_MUSIC_VERSION} enabled"

# --- 5. accounts ------------------------------------------------------------------

# The admin exists since the install; its Nextcloud password is the one
# nextcloud-secrets wrote.
ADMIN_WEB_PASSWORD="$(run_compose exec -T nextcloud cat /run/secrets/admin_password </dev/null)"
[ -n "$ADMIN_WEB_PASSWORD" ] || die "the admin password file is empty"

if user_exists "$LIBRARY_OWNER" && [ -n "$(web_of USER)" ]; then
  say "account USER already exists"
else
  USER_WEB_PASSWORD="$(random_alnum 24)"
  if user_exists "$LIBRARY_OWNER"; then
    occ_pw "$USER_WEB_PASSWORD" user:resetpassword --password-from-env "$LIBRARY_OWNER" >/dev/null
  else
    occ_pw "$USER_WEB_PASSWORD" user:add --password-from-env --display-name="Cithara User" "$LIBRARY_OWNER" >/dev/null
  fi
  say "account USER created or its password renewed"
fi
occ user:setting "$LIBRARY_OWNER" core lang en >/dev/null
# The library is the user's folder Music (design section 8, "Library").
occ user:setting "$LIBRARY_OWNER" music path "/${LIBRARY_FOLDER}/" >/dev/null

# API passwords: the SHA-256 of the password in oc_music_ampache_users
# (user_id, description, hash), as the app's own CI does; the HTTP route of the
# settings page does not work without a browser session (observed in
# DOCKER-009: Basic authentication gives HTTP 500). A password already in the
# secrets file is kept when its hash is still in the table.
for role in $ROLES; do
  login="$(name_of "$role")"
  keep=0
  if [ -n "$(secret_of "$role")" ]; then
    hash="$(printf '%s' "$(secret_of "$role")" | sha256_hex)"
    [ "$(printf "SELECT COUNT(*) FROM oc_music_ampache_users WHERE user_id='%s' AND hash='%s';\n" "$login" "$hash" | sql)" = "1" ] && keep=1
  fi
  if [ "$keep" -eq 0 ]; then
    printf -v "${role}_SECRET" '%s' "$(random_chars "$API_PASSWORD_CHARSET" "$API_PASSWORD_LENGTH")"
    printf -v "${role}_USER" '%s' "$login"
    hash="$(printf '%s' "$(secret_of "$role")" | sha256_hex)"
    printf "DELETE FROM oc_music_ampache_users WHERE user_id='%s';\nINSERT INTO oc_music_ampache_users (user_id, description, hash) VALUES ('%s', 'cithara test server', '%s');\n" \
      "$login" "$login" "$hash" | sql
    say "API password of ${role} stored (SHA-256 in the database)"
  else
    say "API password of ${role} kept"
  fi
done
write_secrets
say "credentials written to .secrets/nextcloud.env (variables: SERVER SERVER_VERSION CLIENT_BASE_URL and per role _USER _SECRET _AUTH _WEB_PASSWORD)"

# --- 6. dataset and scans ----------------------------------------------------------

# One library per account, the same dataset: the user's (the one wait-ready.sh and the integration
# suites read) and the administrator's (the end-to-end cases that need music, run with --role ADMIN).
scan_out="$WORK/files-scan.txt"
for library_login in "$LIBRARY_OWNER" "$(name_of ADMIN)"; do
  library_dir="/var/www/html/data/${library_login}/files/${LIBRARY_FOLDER}"
  # files:scan first creates the account's home folder the way Nextcloud wants it
  # (a folder made by hand first gave "mkdir(): File exists" in DOCKER-009).
  occ files:scan "$library_login" >/dev/null
  in_nextcloud sh -c "mkdir -p '${library_dir}' && cp -a '${DATASET_IN_CONTAINER}/.' '${library_dir}/'"
  copied="$(in_nextcloud sh -c "find '${library_dir}' -type f | wc -l" | tr -d '[:space:]')"
  [ "$copied" = "$MANIFEST_FILES" ] ||
    die "the dataset copy for ${library_login} has ${copied} files, the manifest lists ${MANIFEST_FILES}"
  say "dataset copied into the files of ${library_login}/${LIBRARY_FOLDER} (${copied} files)"

  occ files:scan "$library_login" >"$scan_out" 2>&1 || die "occ files:scan failed"
  grep -q '^Error' "$scan_out" && die "occ files:scan reported an error"
  say "files:scan done for ${library_login}"

  # music:scan indexes the audio files of the account's library path; it blocks
  # until finished. Its output lists file paths only.
  scan_start="$(date +%s)"
  occ music:scan "$library_login" >"$scan_out" 2>&1 || die "occ music:scan failed"
  say "music:scan for ${library_login} done in $(($(date +%s) - scan_start)) s: $(grep -E '^Added or updated' "$scan_out" | head -n 1)"
done

# --- 7. report ------------------------------------------------------------------------

for role in $ROLES; do
  subsonic_call "$role" ping
  sub_ok || die "${role} cannot sign in with the Music API password (HTTP ${SUB_HTTP}, Subsonic error '$(sub_error_code)')"
  say "${role} signs in (ping HTTP ${SUB_HTTP}, status ok, $(auth_of "$role") mode)"
done
code="$(token_error_code USER)"
[ "$code" = "41" ] ||
  die "a token sign-in did not answer error 41 (HTTP ${SUB_HTTP}, Subsonic error '${code}')"
say "token sign-in is refused with error 41 (HTTP ${SUB_HTTP}), as documented"
check_trusted_domains

songs="$(songs_in_db)"
albums="$(printf "SELECT COUNT(*) FROM oc_music_albums WHERE user_id='%s';\n" "$LIBRARY_OWNER" | sql)"
artists="$(printf "SELECT COUNT(*) FROM oc_music_artists WHERE user_id='%s';\n" "$LIBRARY_OWNER" | sql)"
say "library of ${LIBRARY_OWNER}: ${songs} songs, ${albums} albums, ${artists} artists in Music's tables (manifest: ${MANIFEST_AUDIO} audio files; the difference is Nextcloud Music's, see dataset/expected.yaml)"
say "done in $(($(date +%s) - START)) s"
