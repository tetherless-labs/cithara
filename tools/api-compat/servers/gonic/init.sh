#!/usr/bin/env bash
# shellcheck source-path=SCRIPTDIR
# Prepare a started Gonic: change the built-in admin's password and rename it,
# create the test accounts, put the dataset's playlist files where Gonic reads
# them, and write the credentials to .secrets/gonic.env (git-ignored).
# Safe to run twice: it skips what already exists. The first library scan is
# done by the server itself (GONIC_SCAN_AT_START_ENABLED in compose.yaml).
#
# Sources (docs/api/plans/DOCKER_TEST_ENVIRONMENT_DESIGN.md sections 7, 8, 11
# and docs/api/evidence/server-gonic.md): built-in admin/admin, forms of the
# admin web UI, account roles, playlist storage.
# Scripts print variable names, never values, and no request line.
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=../../lib.sh
. "$HERE/../../lib.sh"

# shellcheck disable=SC2034 # read by lib.sh usage()
USAGE="servers/gonic/init.sh"
# shellcheck disable=SC2034
SUMMARY="Create the Gonic test accounts and write .secrets/gonic.env (idempotent)."

case "${1:-}" in
  -h | --help)
    echo "Usage: $USAGE"
    echo
    echo "$SUMMARY Run after up.sh; it waits for Gonic itself (wait.sh)."
    exit 0
    ;;
esac
[ "$#" -eq 0 ] || usage_error "unexpected argument: $1"

select_target gonic
# shellcheck source=server.env
. "$HERE/server.env"

ROLES="ADMIN USER SPECIAL LIMITED"
SECRETS_DIR="$ROOT/.secrets"
SECRETS_FILE="$SECRETS_DIR/gonic.env"
DATASET_MUSIC="$ROOT/dataset/out/music"

# Fixed on purpose: the encoding tests need exactly this text (design section 7).
# Test-only account on a throw-away server.
SPECIAL_PASSWORD='a&b#c+d%41 è'
# The built-in account of a new database (README.md:31, db/migrations.go:159-173).
BUILTIN_ADMIN_NAME="admin"
BUILTIN_ADMIN_PASSWORD="admin"
# Gonic assigns user ids in creation order: the built-in admin is 1, so the
# first account created here (cithara-user) is 2. Playlist files live under
# <playlists-path>/<user id>/ (docs/api/evidence/server-gonic.md section 8).
PLAYLIST_OWNER_ROLE="USER"
PLAYLIST_OWNER_ID=2
# Mount point of the dataset inside the container (compose.yaml). Gonic keeps
# the absolute path of each song in an m3u, and a path relative to the music
# folder does not resolve (observed on v0.23.0), so the copy gets this prefix.
CONTAINER_MUSIC="/music"
CONTAINER_PLAYLISTS="/playlists"

# A published port bound to 0.0.0.0 is reached through the loopback address.
HOST="$BIND_ADDRESS"
[ "$HOST" != "0.0.0.0" ] || HOST="127.0.0.1"
BASE_URL="http://${HOST}:${GONIC_PORT}"
# GONIC_IMAGE=repo:v0.23.0@sha256:...  ->  0.23.0
SERVER_VERSION="${GONIC_IMAGE#*:}"
SERVER_VERSION="${SERVER_VERSION%%@*}"
SERVER_VERSION="${SERVER_VERSION#v}"

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
START="$(date +%s)"

say() { echo "gonic init: $*"; }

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

# random_alnum <length>: letters and digits only.
random_alnum() {
  local want="$1" out=""
  while [ "${#out}" -lt "$want" ]; do
    out="${out}$(LC_ALL=C dd if=/dev/urandom bs=64 count=1 2>/dev/null | LC_ALL=C tr -dc 'A-Za-z0-9')"
  done
  printf '%s' "${out:0:want}"
}

# md5 of stdin as lower-case hex (Subsonic token sign-in: md5(password + salt)).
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

# subsonic_call <role> <endpoint> [curl args]: token sign-in. Sets SUB_HTTP
# (000 when nothing answered) and leaves the body in $WORK/body.json. Never
# prints the request line.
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
  [ "$SUB_HTTP" = "200" ] && grep -q '"status":"ok"' "$WORK/body.json"
}

# Admin web UI (cookie session; forms read in docs/api/evidence/server-gonic.md
# and checked against the running server).
JAR="$WORK/cookies"

# web_login <name> <password>: 0 when the server redirects to /admin/home.
web_login() {
  local redirect
  rm -f "$JAR"
  redirect="$(curl -s --max-time 15 -c "$JAR" -o /dev/null -w '%{redirect_url}' \
    --data-urlencode "username=$1" --data-urlencode "password=$2" \
    "${BASE_URL}/admin/login_do" 2>/dev/null)" || return 1
  [ "${redirect%/admin/home}" != "$redirect" ]
}

# web_post <path> [curl args]: HTTP code of a form post in the open session.
web_post() {
  local path="$1"
  shift
  curl -s --max-time 15 -b "$JAR" -c "$JAR" -o /dev/null -w '%{http_code}' "$@" \
    "${BASE_URL}/admin/${path}" 2>/dev/null || echo 000
}

# --- 0. preconditions --------------------------------------------------------

[ -f "$ROOT/dataset/out/manifest.json" ] ||
  die "dataset/out is missing: run tools/api-compat/dataset/generate.sh first, then reset.sh gonic --yes and up.sh gonic"
command -v curl >/dev/null 2>&1 || die "curl is not installed"

# --- 1. server is up and has scanned -----------------------------------------

"$HERE/wait.sh"

# --- 2. secrets: reuse the file when complete, else generate -----------------

for role in $ROLES; do
  printf -v "${role}_USER" ''
  printf -v "${role}_SECRET" ''
done
complete=0
if [ -f "$SECRETS_FILE" ]; then
  # shellcheck source=/dev/null
  . "$SECRETS_FILE"
  complete=1
  for role in $ROLES; do
    [ "$(user_var "$role")" = "$(name_of "$role")" ] || complete=0
    [ -n "$(secret_of "$role")" ] || complete=0
  done
  [ "$SPECIAL_SECRET" = "$SPECIAL_PASSWORD" ] || complete=0
fi
if [ "$complete" -eq 1 ]; then
  say "reusing the secrets file"
else
  # Random, alphanumeric (design section 7); the special account is fixed.
  for role in ADMIN USER LIMITED; do
    printf -v "${role}_SECRET" '%s' "$(random_alnum 24)"
  done
  SPECIAL_SECRET="$SPECIAL_PASSWORD"
  # Written before the server is changed, so that a failure half way leaves the
  # new admin password on record.
  write_secrets
  say "generated new passwords (variable names in .secrets/gonic.env)"
fi

# --- 3. admin: change the built-in password, then rename ---------------------

admin_name="$(name_of ADMIN)"
admin_secret="$(secret_of ADMIN)"
if web_login "$admin_name" "$admin_secret"; then
  say "admin account already prepared"
else
  if web_login "$BUILTIN_ADMIN_NAME" "$admin_secret"; then
    :
  elif web_login "$BUILTIN_ADMIN_NAME" "$BUILTIN_ADMIN_PASSWORD"; then
    # POST /admin/change_password_do?user=<name>, fields password_one and
    # password_two; the session stays valid afterwards.
    code="$(web_post "change_password_do?user=${BUILTIN_ADMIN_NAME}" \
      --data-urlencode "password_one=${admin_secret}" --data-urlencode "password_two=${admin_secret}")"
    [ "$code" = "303" ] || die "changing the built-in admin password failed (HTTP ${code})"
    web_login "$BUILTIN_ADMIN_NAME" "$admin_secret" ||
      die "cannot sign in to the admin web UI after the password change"
    say "built-in admin password changed"
  else
    die "cannot sign in to the admin web UI as '${admin_name}' or as the built-in admin: the data folder holds another state; run reset.sh gonic --yes"
  fi
  # POST /admin/change_username_do?user=<name>, field username.
  code="$(web_post "change_username_do?user=${BUILTIN_ADMIN_NAME}" \
    --data-urlencode "username=${admin_name}")"
  [ "$code" = "303" ] || die "renaming the built-in admin failed (HTTP ${code})"
  web_login "$admin_name" "$admin_secret" || die "cannot sign in to the admin web UI as the renamed admin"
  say "built-in admin renamed to ${admin_name}"
fi

# --- 4. the other accounts ---------------------------------------------------

for role in USER SPECIAL LIMITED; do
  subsonic_call "$role" ping
  if sub_ok; then
    say "account ${role} exists"
    continue
  fi
  # POST /admin/create_user_do, fields username, password_one, password_two.
  # Creating an existing name answers 500, so a user with another password
  # shows up as a failed sign-in right after.
  secret="$(secret_of "$role")"
  code="$(web_post create_user_do --data-urlencode "username=$(name_of "$role")" \
    --data-urlencode "password_one=${secret}" --data-urlencode "password_two=${secret}")"
  [ "$code" = "303" ] || die "creating the ${role} account failed (HTTP ${code}); an account of that name may exist with another password: run reset.sh gonic --yes"
  say "account ${role} created"
done

# --- 5. playlists ------------------------------------------------------------

# Gonic reads m3u/m3u8 files from <playlists-path>/<user id>/ (server-gonic.md
# section 8); it does not read the music folder for them. The dataset's
# .nsp (smart playlist) has no meaning for Gonic and is not copied.
imported=0
for src in "$DATASET_MUSIC"/Playlists/*.m3u8 "$DATASET_MUSIC"/Playlists/*.m3u; do
  [ -f "$src" ] || continue
  file="$(basename "$src")"
  if run_compose exec -T gonic test -f "${CONTAINER_PLAYLISTS}/${PLAYLIST_OWNER_ID}/${file}" >/dev/null 2>&1; then
    say "playlist file '${file}' already in place"
    imported=$((imported + 1))
    continue
  fi
  # Entry lines of the dataset are relative to the music folder; keep comment
  # lines and blank lines, make the others absolute inside the container.
  # The single quotes are for the shell inside the container ($1 to $3 are its arguments).
  # shellcheck disable=SC2016
  sed -e '/^#/b' -e '/^$/b' -e '/^\//b' -e "s#^#${CONTAINER_MUSIC}/#" "$src" |
    run_compose exec -T gonic sh -c 'mkdir -p "$1/$2" && cat > "$1/$2/$3"' _ \
      "$CONTAINER_PLAYLISTS" "$PLAYLIST_OWNER_ID" "$file"
  say "playlist file '${file}' copied for user id ${PLAYLIST_OWNER_ID} (paths made absolute under ${CONTAINER_MUSIC})"
  imported=$((imported + 1))
done
if [ "$imported" -gt 0 ]; then
  subsonic_call "$PLAYLIST_OWNER_ROLE" getPlaylists
  if sub_ok && grep -q "\"owner\":\"$(name_of "$PLAYLIST_OWNER_ROLE")\"" "$WORK/body.json"; then
    say "playlists are visible to ${PLAYLIST_OWNER_ROLE} (HTTP ${SUB_HTTP})"
  else
    die "the playlist files are not visible to the ${PLAYLIST_OWNER_ROLE} account: its user id is not ${PLAYLIST_OWNER_ID}; run reset.sh gonic --yes and start again"
  fi
fi

# --- 6. scan ------------------------------------------------------------------

# The scan at start is not trusted: on a fresh database it sometimes runs
# before the migrations are visible and loses tracks (see wait.sh). startScan
# (admin only, incremental, background) repairs that. Completion is read from
# the log line "finished scan in ...", because getScanStatus can say
# "not scanning" right after the request (design section 9).
count_scans() {
  run_compose logs --no-color --no-log-prefix gonic 2>/dev/null | grep -c 'finished scan in' || true
}
scans_before="$(count_scans)"
subsonic_call ADMIN startScan
sub_ok || die "startScan failed (HTTP ${SUB_HTTP})"
scan_deadline=$(($(date +%s) + 120))
scan_line=""
while [ "$(date +%s)" -lt "$scan_deadline" ]; do
  if [ "$(count_scans)" -gt "$scans_before" ]; then
    scan_line="$(run_compose logs --no-color --no-log-prefix gonic 2>/dev/null | grep 'finished scan in' | tail -n 1 || true)"
    break
  fi
  sleep 1
done
[ -n "$scan_line" ] || die "the scan started by init did not finish within 120 s"
case "$scan_line" in
  *"(0 err)"*) say "scan: ${scan_line#* * }" ;;
  *) die "the scan reported errors: ${scan_line#* * }" ;;
esac

# --- 7. final record and sign-in report --------------------------------------

write_secrets
for role in $ROLES; do
  subsonic_call "$role" ping
  sub_ok || die "${role} cannot sign in with the Subsonic API (HTTP ${SUB_HTTP})"
  say "${role} signs in (ping HTTP ${SUB_HTTP}, status ok, $(auth_of "$role") mode)"
done
subsonic_call ADMIN getScanStatus
sub_ok || die "getScanStatus failed (HTTP ${SUB_HTTP})"
count="$(grep -o '"count":[0-9]*' "$WORK/body.json" | head -n 1 | cut -d: -f2)"
say "library: ${count:-unknown} songs scanned"
say "wrote .secrets/gonic.env (variables: SERVER SERVER_VERSION CLIENT_BASE_URL and per role _USER _SECRET _AUTH)"
say "done in $(($(date +%s) - START)) s"
