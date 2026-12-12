#!/usr/bin/env bash
# Initialise a running Navidrome (DOCKER-004): create the test accounts,
# write their credentials to .secrets/navidrome.env, run a full scan of the
# dataset and wait for it to finish. Order: up.sh navidrome, wait.sh, init.sh
# (servers/README.md).
#
# Safe to run twice: when .secrets/navidrome.env still matches the server it
# is reused and only what is missing is created; the scan is repeated. When
# the server has users but the secrets do not match (data kept, secrets lost
# or the other way round) it stops and asks for reset.sh navidrome --yes.
#
# Prints variable names and HTTP and Subsonic status codes, never passwords,
# tokens or request lines with a query string. Needs curl, jq and openssl.
#
# Sources (DOCKER_TEST_ENVIRONMENT_DESIGN.md section 8 "Navidrome" and
# docs/api/evidence/server-navidrome.md); every call below says which:
#   - first admin: POST /auth/createAdmin {"username","password"}, accepted
#     only while no user exists (server/auth.go:109-146);
#   - sign-in for the native API: POST /auth/login, then the header
#     X-ND-Authorization: Bearer <token> (design section 8);
#   - more users: native API POST /api/user (design section 8);
#   - Subsonic sign-in in token mode: t = md5(password + salt), any salt
#     (evidence section 2, middlewares.go:203-205);
#   - startScan is admin only, getScanStatus any user (evidence section 3).
# shellcheck source-path=SCRIPTDIR
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=../../lib.sh
. "$HERE/../../lib.sh"
# shellcheck disable=SC2034 # read by load_env in lib.sh
TARGETS=(navidrome)
load_env # BIND_ADDRESS, NAVIDROME_PORT, DATA_ROOT
# shellcheck source=server.env
. "$HERE/server.env"

SECRETS_DIR="$ROOT/.secrets"
SECRETS_FILE="$SECRETS_DIR/navidrome.env"
MANIFEST="$ROOT/dataset/out/manifest.json"
SCAN_TIMEOUT="${NAVIDROME_SCAN_TIMEOUT:-300}"
# The fixed test password of the special-characters account (design section
# 7 and 11): tests need this exact text; it is test-only.
SPECIAL_PASSWORD='a&b#c+d%41 è'

for tool in curl jq openssl; do
  command -v "$tool" >/dev/null 2>&1 || die "$tool is not installed"
done

host="${BIND_ADDRESS:-127.0.0.1}"
case "$host" in
  0.0.0.0 | "::" | "[::]" | "") host="127.0.0.1" ;;
esac
# What a user types in Cithara for this server.
CLIENT_BASE_URL="http://$host:${NAVIDROME_PORT}${NAVIDROME_BASE_PATH}"

WORK="$(mktemp -d)"
trap 'rm -rf -- "$WORK"' EXIT
BODY="$WORK/body"
HEADERS="$WORK/headers"
CODE=""

# ---------------------------------------------------------------------------
# HTTP helpers. Responses go to files, nothing is echoed; curl runs silent
# (-s) so that no URL is ever printed, not even on an error.
# ---------------------------------------------------------------------------

# native_call <method> <path> <token|-> [body]
# Sets CODE, writes the answer to $BODY and the headers to $HEADERS. With a
# 4th argument "body" the JSON request body is the file $REQUEST (written by
# json_request, in the private temporary folder), so passwords stay out of
# the argument list.
REQUEST="$WORK/request"
native_call() {
  local method="$1" path="$2" token="$3" with_body="${4:-}"
  local args=(-s -o "$BODY" -D "$HEADERS" -w '%{http_code}' --max-time 60 -X "$method")
  if [ "$token" != "-" ]; then
    args+=(-H "X-ND-Authorization: Bearer $token")
  fi
  if [ "$with_body" = "body" ]; then
    args+=(-H 'Content-Type: application/json' --data-binary "@$REQUEST")
  fi
  CODE="$(curl "${args[@]}" "$CLIENT_BASE_URL$path" 2>/dev/null)" || CODE="000"
}

md5_hex() {
  # Hash of stdin; openssl is on every host that runs these scripts.
  openssl dgst -md5 | awk '{print $NF}'
}

# sub_call <user> <password> <operation> [name=value ...]
# Subsonic call in token mode. Sets CODE and writes the JSON answer to $BODY.
sub_call() {
  local user="$1" secret="$2" op="$3" salt token pair
  shift 3
  salt="$(openssl rand -hex 8)"
  token="$(printf '%s%s' "$secret" "$salt" | md5_hex)"
  local args=(-s -G -o "$BODY" -w '%{http_code}' --max-time 60
    --data-urlencode "u=$user" --data-urlencode "t=$token" --data-urlencode "s=$salt"
    --data-urlencode "v=1.16.1" --data-urlencode "c=cithara-init" --data-urlencode "f=json")
  for pair in "$@"; do
    args+=(--data-urlencode "$pair")
  done
  CODE="$(curl "${args[@]}" "$CLIENT_BASE_URL$NAVIDROME_SUBSONIC_PATH/$op" 2>/dev/null)" || CODE="000"
}

sub_status() {
  jq -r '."subsonic-response".status // "none"' "$BODY" 2>/dev/null || echo none
}

random_secret() {
  # Random alphanumeric (design section 7): base64 without its symbols.
  openssl rand -base64 33 | tr -d '+/=\n'
}

# ---------------------------------------------------------------------------
# Secrets file
# ---------------------------------------------------------------------------
kv() {
  case "$2" in
    *"'"*) die "value of $1 contains a single quote; the secrets file cannot hold it" ;;
  esac
  printf "%s='%s'\n" "$1" "$2"
}

write_secrets() {
  local tmp
  mkdir -p "$SECRETS_DIR"
  tmp="$(umask 077 && mktemp "$SECRETS_DIR/.navidrome.env.XXXXXX")"
  {
    kv SERVER navidrome
    kv SERVER_VERSION "$SERVER_VERSION"
    kv CLIENT_BASE_URL "$CLIENT_BASE_URL"
    kv ADMIN_USER "$NAVIDROME_ADMIN_USER"
    kv ADMIN_SECRET "$ADMIN_SECRET"
    kv ADMIN_AUTH token
    kv USER_USER "$NAVIDROME_USER_USER"
    kv USER_SECRET "$USER_SECRET"
    kv USER_AUTH token
    kv SPECIAL_USER "$NAVIDROME_SPECIAL_USER"
    kv SPECIAL_SECRET "$SPECIAL_PASSWORD"
    kv SPECIAL_AUTH token
  } >"$tmp"
  chmod 600 "$tmp"
  mv -f "$tmp" "$SECRETS_FILE"
}

# ---------------------------------------------------------------------------
# 1. Admin: reuse the secrets file when it matches, else create the first
#    admin. login <user> <password> sets TOKEN on success.
# ---------------------------------------------------------------------------
TOKEN=""
login() {
  jq -n --arg u "$1" --arg p "$2" '{username: $u, password: $p}' >"$REQUEST"
  native_call POST /auth/login - body
  if [ "$CODE" = "200" ]; then
    TOKEN="$(jq -r '.token // empty' "$BODY")"
    [ -n "$TOKEN" ] || return 1
    return 0
  fi
  return 1
}

ADMIN_SECRET=""
USER_SECRET=""
REUSED=0
if [ -f "$SECRETS_FILE" ]; then
  # Written by this script as KEY='value' lines (no quote inside a value).
  ADMIN_SECRET="$(sed -n "s/^ADMIN_SECRET='\(.*\)'\$/\1/p" "$SECRETS_FILE")"
  USER_SECRET="$(sed -n "s/^USER_SECRET='\(.*\)'\$/\1/p" "$SECRETS_FILE")"
  if [ -n "$ADMIN_SECRET" ] && [ -n "$USER_SECRET" ] && login "$NAVIDROME_ADMIN_USER" "$ADMIN_SECRET"; then
    REUSED=1
    echo "admin: signed in with the existing .secrets/navidrome.env (ADMIN_USER, ADMIN_SECRET)"
  fi
fi

if [ "$REUSED" -eq 0 ]; then
  ADMIN_SECRET="$(random_secret)"
  USER_SECRET="$(random_secret)"
  # POST /auth/createAdmin works only while no user exists (server/auth.go:109-146).
  jq -n --arg u "$NAVIDROME_ADMIN_USER" --arg p "$ADMIN_SECRET" '{username: $u, password: $p}' >"$REQUEST"
  native_call POST /auth/createAdmin - body
  case "$CODE" in
    2??) echo "admin: first admin created (createAdmin HTTP $CODE)" ;;
    *) die "createAdmin refused (HTTP $CODE): the server already has users that .secrets/navidrome.env does not match. Run: tools/api-compat/reset.sh navidrome --yes, then up.sh, wait.sh and init.sh again" ;;
  esac
  login "$NAVIDROME_ADMIN_USER" "$ADMIN_SECRET" || die "admin sign-in failed right after createAdmin (HTTP $CODE)"
fi
ADMIN_TOKEN="$TOKEN"

# Server version as the Subsonic API states it.
sub_call "$NAVIDROME_ADMIN_USER" "$ADMIN_SECRET" ping
[ "$CODE" = "200" ] && [ "$(sub_status)" = "ok" ] || die "admin ping failed (HTTP $CODE, status $(sub_status))"
SERVER_VERSION="$(jq -r '."subsonic-response".serverVersion // "unknown"' "$BODY")"

# Write the secrets now: from here on a failure must not lose the passwords
# of accounts that already exist.
write_secrets
echo "secrets: wrote .secrets/navidrome.env (SERVER SERVER_VERSION CLIENT_BASE_URL ADMIN_USER ADMIN_SECRET ADMIN_AUTH USER_USER USER_SECRET USER_AUTH SPECIAL_USER SPECIAL_SECRET SPECIAL_AUTH)"

# ---------------------------------------------------------------------------
# 2. The first scan (ND_SCANNER_SCANONSTARTUP) ran before any admin existed:
#    let it finish, so that the full scan below is the only one running.
# ---------------------------------------------------------------------------
scan_field() { # scan_field <jq expression on the scanStatus object>
  jq -r ".\"subsonic-response\".scanStatus | $1" "$BODY" 2>/dev/null || echo ""
}

# scan_poll sets SCANNING (true|false), LAST_SCAN and SCAN_COUNT.
scan_poll() {
  sub_call "$NAVIDROME_ADMIN_USER" "$ADMIN_SECRET" getScanStatus
  [ "$CODE" = "200" ] && [ "$(sub_status)" = "ok" ] || die "getScanStatus failed (HTTP $CODE, status $(sub_status))"
  SCANNING="$(scan_field '.scanning')"
  LAST_SCAN="$(scan_field '.lastScan // ""')"
  SCAN_COUNT="$(scan_field '.count // 0')"
}

deadline=$(($(date +%s) + SCAN_TIMEOUT))
while :; do
  scan_poll
  if [ "$SCANNING" = "false" ] && [ -n "$LAST_SCAN" ]; then
    break
  fi
  if [ "$(date +%s)" -ge "$deadline" ]; then
    echo "scan: no finished start-up scan after ${SCAN_TIMEOUT} s, going on with a full scan"
    break
  fi
  sleep 2
done

# ---------------------------------------------------------------------------
# 3. The other accounts: native API POST /api/user (design section 8).
#    GET /api/user lists the users (admin only); create what is missing.
# ---------------------------------------------------------------------------
native_call GET "/api/user?_start=0&_end=100" "$ADMIN_TOKEN"
[ "$CODE" = "200" ] || die "listing the users failed (HTTP $CODE)"
EXISTING_USERS="$(jq -r '.[].userName' "$BODY")"

create_user() { # create_user <user name> <password>
  if printf '%s\n' "$EXISTING_USERS" | grep -qxF -- "$1"; then
    echo "user: $1 exists already"
    return 0
  fi
  jq -n --arg u "$1" --arg p "$2" \
    '{userName: $u, name: $u, email: "", password: $p, isAdmin: false}' >"$REQUEST"
  native_call POST /api/user "$ADMIN_TOKEN" body
  case "$CODE" in
    2??) echo "user: created $1 (HTTP $CODE, regular user)" ;;
    *) die "creating $1 failed (HTTP $CODE)" ;;
  esac
}

create_user "$NAVIDROME_USER_USER" "$USER_SECRET"
create_user "$NAVIDROME_SPECIAL_USER" "$SPECIAL_PASSWORD"

# ---------------------------------------------------------------------------
# 4. Full scan, now that an admin exists (playlist files need an owner), and
#    wait. startScan is admin only; fullScan=true rescans every file. The
#    scan status alone is not trusted (it may say "not scanning" just after
#    the request): the scan is done when it is idle, lastScan moved and the
#    count was the same on two polls.
# ---------------------------------------------------------------------------
scan_poll
BEFORE_LAST_SCAN="$LAST_SCAN"
sub_call "$NAVIDROME_ADMIN_USER" "$ADMIN_SECRET" startScan fullScan=true
[ "$CODE" = "200" ] && [ "$(sub_status)" = "ok" ] || die "startScan failed (HTTP $CODE, status $(sub_status))"
echo "scan: full scan requested (startScan HTTP $CODE, status ok)"

scan_start="$(date +%s)"
deadline=$((scan_start + SCAN_TIMEOUT))
previous_count=-1
stable=0
while :; do
  sleep 2
  scan_poll
  if [ "$SCANNING" = "false" ] && [ -n "$LAST_SCAN" ] && [ "$LAST_SCAN" != "$BEFORE_LAST_SCAN" ] &&
    [ "$SCAN_COUNT" -gt 0 ]; then
    if [ "$SCAN_COUNT" = "$previous_count" ]; then
      stable=$((stable + 1))
    else
      stable=0
    fi
    previous_count="$SCAN_COUNT"
    if [ "$stable" -ge 1 ]; then
      break
    fi
  fi
  if [ "$(date +%s)" -ge "$deadline" ]; then
    die "the scan did not finish within ${SCAN_TIMEOUT} s (scanning=$SCANNING, count=$SCAN_COUNT); see: tools/api-compat/logs.sh navidrome"
  fi
done
echo "scan: finished after $(($(date +%s) - scan_start)) s, scan status count $SCAN_COUNT"

# ---------------------------------------------------------------------------
# 5. Report (information, no check of the counts: wait-ready.sh of DOCKER-011
#    compares them with the manifest and expected.yaml).
# ---------------------------------------------------------------------------
total_of() { # total_of <native path>: X-Total-Count of a list
  native_call GET "$1?_start=0&_end=1" "$ADMIN_TOKEN"
  if [ "$CODE" = "200" ]; then
    awk 'tolower($1) == "x-total-count:" {gsub("\r", "", $2); print $2}' "$HEADERS"
  else
    echo "unavailable (HTTP $CODE)"
  fi
}
echo "library: songs $(total_of /api/song), albums $(total_of /api/album), artists $(total_of /api/artist)"
if [ -f "$MANIFEST" ]; then
  echo "manifest: $(jq -r '[.files[] | select(.kind == "audio")] | length' "$MANIFEST" 2>/dev/null || echo '?') audio files"
fi

sub_call "$NAVIDROME_ADMIN_USER" "$ADMIN_SECRET" getPlaylists
if [ "$CODE" = "200" ] && [ "$(sub_status)" = "ok" ]; then
  echo "playlists (owner, songCount, readonly): $(jq -r '[."subsonic-response".playlists.playlist // [] | .[] | "\(.name) [\(.owner), \(.songCount), \(.readonly // false)]"] | join("; ")' "$BODY")"
fi

# ---------------------------------------------------------------------------
# 6. Every account signs in with the Subsonic API in token mode.
# ---------------------------------------------------------------------------
check_login() { # check_login <role> <user> <password>
  sub_call "$2" "$3" ping
  echo "signin: $1 ping in token mode: HTTP $CODE, Subsonic status $(sub_status)"
  [ "$CODE" = "200" ] && [ "$(sub_status)" = "ok" ] || die "$1 cannot sign in with the Subsonic API"
}
check_login ADMIN "$NAVIDROME_ADMIN_USER" "$ADMIN_SECRET"
check_login USER "$NAVIDROME_USER_USER" "$USER_SECRET"
check_login SPECIAL "$NAVIDROME_SPECIAL_USER" "$SPECIAL_PASSWORD"

# The second account is not an admin (acceptance): startScan must be refused.
sub_call "$NAVIDROME_USER_USER" "$USER_SECRET" startScan
echo "signin: USER startScan (admin only): HTTP $CODE, Subsonic status $(sub_status), error code $(jq -r '."subsonic-response".error.code // "none"' "$BODY")"

echo "init done: server $SERVER_VERSION at the base URL in CLIENT_BASE_URL (.secrets/navidrome.env)"
