#!/usr/bin/env bash
# Generates the test CA and the server certificate of the reverse proxy
# (DOCKER-012) into tools/api-compat/.secrets/proxy/ (git-ignored):
#
#   ca.crt      the test CA: install it on the emulator or phone (README)
#   ca.key      its private key; never leaves this folder
#   server.crt  certificate for the HTTPS ports, signed by the CA
#   server.key  its private key
#   server.san  the subject alternative names the certificate was made for
#
# The certificate covers localhost, 127.0.0.1, 10.0.2.2 (the emulator's
# view of the host) and ADVERTISED_HOST (the host name or LAN address of
# .env, for a phone).
#
# Idempotent: nothing is touched when the files exist. If ADVERTISED_HOST
# changed since, only the server certificate is reissued; the CA (and so
# the device's trust) stays. Delete the folder to start over.
#
# Runs in two places with the same code: as the one-shot proxy-cert service
# of compose.yaml (openssl of the nginx image, before nginx starts), and by
# hand on the host. The host's LibreSSL (macOS) is enough: only options
# common to LibreSSL and OpenSSL are used.
#
# Environment (all optional):
#   CERT_DIR         output folder (default: ../.secrets/proxy of this script)
#   ADVERTISED_HOST  extra name or address (default: read from .env, then
#                    .env.example, in the folder above this script)
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cert_dir="${CERT_DIR:-$here/../.secrets/proxy}"

die() {
  echo "make-cert: $*" >&2
  exit 1
}

command -v openssl >/dev/null 2>&1 || die "openssl is not installed"

# Value of KEY in a plain KEY=value file, without quotes. Empty when absent.
env_value() {
  local file="$1" key="$2"
  [ -f "$file" ] || return 0
  sed -n "s/^${key}=//p" "$file" | tail -n 1 | tr -d "\"'"
}

advertised="${ADVERTISED_HOST-}"
if [ -z "$advertised" ]; then
  for file in "$here/../.env" "$here/../.env.example"; do
    if [ -f "$file" ]; then
      advertised="$(env_value "$file" ADVERTISED_HOST)"
      break
    fi
  done
fi

# subjectAltName entries: "IP:x" for an address, "DNS:x" for a name.
san="DNS:localhost,IP:127.0.0.1,IP:10.0.2.2"
case "$advertised" in
  "" | localhost | 127.0.0.1 | 10.0.2.2) ;;
  *[!0-9a-zA-Z.:-]*) die "ADVERTISED_HOST has characters that are not valid in a host name or address" ;;
  *:*) san="$san,IP:$advertised" ;;
  *[!0-9.]*) san="$san,DNS:$advertised" ;;
  *) san="$san,IP:$advertised" ;;
esac

mkdir -p "$cert_dir"
cert_dir="$(cd "$cert_dir" && pwd)"

have_ca=0
if [ -s "$cert_dir/ca.crt" ] && [ -s "$cert_dir/ca.key" ]; then
  have_ca=1
fi
have_server=0
if [ -s "$cert_dir/server.crt" ] && [ -s "$cert_dir/server.key" ] &&
  [ -f "$cert_dir/server.san" ] && [ "$(cat "$cert_dir/server.san")" = "$san" ]; then
  have_server=1
fi

if [ "$have_ca" -eq 1 ] && [ "$have_server" -eq 1 ]; then
  echo "make-cert: certificates already present in $cert_dir"
  exit 0
fi

# Work in a temporary folder next to the output, then move the files in, so
# that a failure never leaves half a set behind.
tmp="$(mktemp -d "$cert_dir/.make-cert.XXXXXX")"
trap 'rm -rf "$tmp"' EXIT
umask 077

if [ "$have_ca" -eq 0 ]; then
  # A new CA invalidates any server certificate signed by the old one.
  have_server=0
  cat >"$tmp/ca.cnf" <<'EOF'
[req]
distinguished_name = dn
x509_extensions = v3_ca
prompt = no
[dn]
CN = Cithara API test CA
[v3_ca]
basicConstraints = critical,CA:TRUE,pathlen:0
keyUsage = critical,keyCertSign,cRLSign
subjectKeyIdentifier = hash
EOF
  openssl genrsa -out "$tmp/ca.key" 2048
  openssl req -x509 -new -sha256 -days 3650 -key "$tmp/ca.key" \
    -config "$tmp/ca.cnf" -out "$tmp/ca.crt"
  mv "$tmp/ca.key" "$cert_dir/ca.key"
  mv "$tmp/ca.crt" "$cert_dir/ca.crt"
  chmod 600 "$cert_dir/ca.key"
  chmod 644 "$cert_dir/ca.crt"
  echo "make-cert: created the test CA"
fi

if [ "$have_server" -eq 0 ]; then
  cat >"$tmp/server.ext" <<EOF
basicConstraints = critical,CA:FALSE
keyUsage = critical,digitalSignature,keyEncipherment
extendedKeyUsage = serverAuth
subjectKeyIdentifier = hash
authorityKeyIdentifier = keyid
subjectAltName = $san
EOF
  openssl genrsa -out "$tmp/server.key" 2048
  openssl req -new -sha256 -key "$tmp/server.key" -subj "/CN=localhost" \
    -out "$tmp/server.csr"
  openssl x509 -req -sha256 -days 825 -in "$tmp/server.csr" \
    -CA "$cert_dir/ca.crt" -CAkey "$cert_dir/ca.key" \
    -set_serial "0x$(openssl rand -hex 7)" \
    -extfile "$tmp/server.ext" -out "$tmp/server.crt"
  printf '%s' "$san" >"$tmp/server.san"
  mv "$tmp/server.key" "$cert_dir/server.key"
  mv "$tmp/server.crt" "$cert_dir/server.crt"
  mv "$tmp/server.san" "$cert_dir/server.san"
  chmod 600 "$cert_dir/server.key"
  chmod 644 "$cert_dir/server.crt" "$cert_dir/server.san"
  echo "make-cert: created the server certificate for $san"
fi

echo "make-cert: test CA to install on devices: $cert_dir/ca.crt"
