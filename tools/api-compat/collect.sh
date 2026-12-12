#!/usr/bin/env bash
# Collect the logs and facts of a test target into a folder, with every known
# credential leak filtered out (DOCKER-014). Also generates versions.md.
#
#   collect.sh <target|all> [<output folder>]
#   collect.sh --versions            print versions.md on standard output
#
# Targets are the ones of up.sh (navidrome gonic lms ampache nextcloud proxy
# aux). Default folder: results/<YYYY-MM-DD>/<target>/ (git-ignored); with
# "all" and an explicit folder, one sub-folder per target. Containers that
# were stopped but not removed are collected too; a target with no container
# gets only the facts (versions, dataset). Safe to run any number of times.
#
# What is written per target folder:
#   <service>.log       docker compose logs of every service, filtered
#   containers.txt      service, state, exit code, image reference (tag and
#                       digest as pinned) and image id of every container
#   dataset.txt         dataset name and version, and the manifest's SHA-256
#   ampache-app/*.log   Ampache's own log files (only when it writes any)
#   notes.txt           what was filtered, what the server keeps off
# Nextcloud's own log (nextcloud.log) is switched off by init.sh (logfile
# /dev/null), so there is nothing to collect from it (FU-37).
#
# Filters, applied to every log line (see FILTER_SED and filter_stream):
#   - lines with "with params": LMS logs every failed Subsonic call with its
#     parameters, token and salt included (FU-31); the line is replaced;
#   - the internal MariaDB password that the Ampache image prints once at its
#     first start (FU-36): the value after -p / --password in a mysql command;
#   - query strings: everything after "?" in a URL or request line is removed
#     (AGENTS.md:239); any remaining u, p, t, s, apiKey, password, token or
#     salt parameter has its value masked (Nextcloud Music logs request URLs
#     with p, FU-37);
#   - Authorization headers, Bearer tokens and JWTs;
#   - the value of every secret in .secrets/*.env (all keys except SERVER,
#     SERVER_VERSION, CLIENT_BASE_URL, *_USER and *_AUTH), the content of the
#     files in <DATA_ROOT>/*/secrets/ and the URL-encoded forms of both. They
#     are compared as literal text and never printed.
# After filtering, every file of the target folder is searched again for the
# secret values and for unmasked credential parameters. A match exits 1, names
# the file (never the value) and removes it when collect.sh wrote it; a file
# that something else wrote there is left in place and must be deleted by hand.
# So runners can call this script on exit and keep the folder.
#
# Exit status: 0 collected and clean, 1 a problem or a leak, 2 usage error.
# Works with bash 3.2 (macOS) and Linux. Needs docker compose; jq is used for
# the URL-encoded forms and the dataset version when it is installed.
#
# The functions can be sourced (the main program runs only when the script is
# executed): filter_stream and verify_folder are tested that way.
# shellcheck source-path=SCRIPTDIR
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=lib.sh
. "$HERE/lib.sh"

# Where the credentials are. Overridable for tests.
SECRETS_DIR="${SECRETS_DIR:-$ROOT/.secrets}"

# Set by main: a private temporary folder, the file of secret values (one per
# line) and the list of files this run wrote.
WORK_DIR=""
PATTERNS_FILE=""
WRITTEN_FILE=""

# lib.sh's usage() (called by usage_error) is replaced by this script's text.
usage() {
  show_usage
}

show_usage() {
  cat <<EOF
Usage: collect.sh <target|all> [<output folder>]
       collect.sh --versions

Copy the container logs and facts of a target into a folder, with credentials
filtered out, and check that no secret value is left in it.

Targets: ${ALL_TARGETS[*]} all
Default folder: $ROOT/results/<date>/<target> (git-ignored). With "all" and an
explicit folder, each target gets its own sub-folder.

  --versions   print versions.md (generated from the versions.env files and
               the pinned images of proxy/ and aux/) on standard output:
               collect.sh --versions > versions.md

Exit status: 0 collected and clean, 1 a problem or a leak, 2 usage error.
EOF
}

# --- versions.md -----------------------------------------------------------------

# print_versions: the text of versions.md. No date, so the output is the same
# until a pinned version changes (diff it against the committed file).
print_versions() {
  local target file line key value ref digest rest tag repo name
  cat <<'EOF'
# Pinned versions of the test environment

Generated from the `versions.env` file of each server folder and from the pinned images in `proxy/compose.yaml`, `aux/compose.yaml` and `dataset/Dockerfile`. Do not edit by hand: change the source file, then regenerate:

```sh
tools/api-compat/collect.sh --versions > tools/api-compat/versions.md
```

`diff <(tools/api-compat/collect.sh --versions) tools/api-compat/versions.md` shows whether the committed file is current. Procedure for moving to a newer version: "Updating a server version" in [README.md](README.md).

## Server images

| Server | Variable | Image | Tag | Digest | Source |
|---|---|---|---|---|---|
EOF
  for target in navidrome gonic lms ampache nextcloud; do
    file="$ROOT/servers/$target/versions.env"
    [ -f "$file" ] || continue
    while IFS= read -r line || [ -n "$line" ]; do
      case "$line" in
        [A-Z]*_IMAGE=*) ;;
        *) continue ;;
      esac
      key="${line%%=*}"
      ref="${line#*=}"
      digest="${ref#*@}"
      rest="${ref%@*}"
      tag="${rest##*:}"
      repo="${rest%:*}"
      echo "| ${target} | \`${key}\` | \`${repo}\` | \`${tag}\` | \`${digest}\` | \`servers/${target}/versions.env\` |"
    done <"$file"
  done

  cat <<'EOF'

## Other pinned values of the server folders

| Server | Variable | Value |
|---|---|---|
EOF
  for target in navidrome gonic lms ampache nextcloud; do
    file="$ROOT/servers/$target/versions.env"
    [ -f "$file" ] || continue
    while IFS= read -r line || [ -n "$line" ]; do
      case "$line" in
        [A-Z]*_IMAGE=*) continue ;;
        [A-Z]*=*) ;;
        *) continue ;;
      esac
      echo "| ${target} | \`${line%%=*}\` | \`${line#*=}\` |"
    done <"$file"
  done

  cat <<'EOF'

## Images pinned in the compose files and the generator

| Used by | Image | Digest | Source |
|---|---|---|---|
EOF
  for name in proxy aux; do
    file="$ROOT/$name/compose.yaml"
    [ -f "$file" ] || continue
    # The same image can be used by several services: list it once per file.
    while IFS= read -r line; do
      ref="${line#*image:}"
      ref="${ref# }"
      echo "| ${name} | \`${ref%@*}\` | \`${ref#*@}\` | \`${name}/compose.yaml\` |"
    done < <(grep -E '^[[:space:]]*image:[[:space:]]*[^$ ]+@sha256:' "$file" | awk '!seen[$0]++')
  done
  file="$ROOT/dataset/Dockerfile"
  if [ -f "$file" ]; then
    while IFS= read -r line; do
      ref="${line#FROM }"
      echo "| dataset generator (base) | \`${ref%@*}\` | \`${ref#*@}\` | \`dataset/Dockerfile\` |"
    done < <(grep -E '^FROM [^ ]+@sha256:' "$file")
  fi
}

# --- filtering -------------------------------------------------------------------

# One sed command per line (POSIX extended regular expressions, so the same
# script runs on macOS and Linux). Order matters: a line with failed-call
# parameters goes first, then the password, query strings and headers.
FILTER_SED=""
# read -d '' (not $(cat <<EOF)): bash 3.2 mis-parses quotes inside $(...).
read -r -d '' FILTER_SED <<'EOF' || true
s/^(20[0-9][0-9]-[0-9][0-9]-[0-9][0-9]T[0-9:.]+Z )?.*with params.*/\1[line dropped by collect.sh: failed-call parameters (LMS, FU-31)]/
/[Mm][Yy][Ss][Qq][Ll]/s/(-p|--password=|--password )[^[:space:]'"]+/\1[masked]/g
/[Mm][Yy][Ss][Qq][Ll]/s/([Pp][Aa][Ss][Ss][Ww][Oo][Rr][Dd][[:space:]]*[=:][[:space:]]*)[^[:space:]'"]+/\1[masked]/g
s/(\/[^[:space:]"'<>?]*)\?[^[:space:]"'<>]+/\1?[query removed]/g
s/(^|\?|&|;|\{|,|[[:space:]]|\\u0026)(u|p|t|s|[aA][pP][iI][kK][eE][yY]|password|token|salt)=[^&"'<>\\[:space:]]*/\1\2=[masked]/g
s/([Aa]uthorization["']?[:=][[:space:]]*).*/\1[masked]/
s/([Bb]earer[[:space:]]+)[A-Za-z0-9._~+\/=-]+/\1[masked]/g
s/eyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]*/[masked jwt]/g
EOF

# filter_stream: standard input to standard output through FILTER_SED, then
# the literal secret values of PATTERNS_FILE are replaced (awk, byte-wise, no
# regular expression: values with & # % or spaces need no escaping).
filter_stream() {
  if [ -n "$PATTERNS_FILE" ] && [ -s "$PATTERNS_FILE" ]; then
    LC_ALL=C sed -E -e "$FILTER_SED" | LC_ALL=C awk -v pf="$PATTERNS_FILE" '
      BEGIN {
        n = 0
        while ((getline l < pf) > 0) { if (length(l) > 0) { pat[++n] = l } }
        close(pf)
      }
      {
        line = $0
        for (i = 1; i <= n; i++) {
          p = pat[i]; plen = length(p); out = ""; rest = line
          while ((k = index(rest, p)) > 0) {
            out = out substr(rest, 1, k - 1) "[masked secret]"
            rest = substr(rest, k + plen)
          }
          line = out rest
        }
        print line
      }'
  else
    LC_ALL=C sed -E -e "$FILTER_SED"
  fi
}

# write_filtered <destination>: standard input, filtered, to a file this run
# owns (it is removed again if the final check finds a secret in it).
write_filtered() {
  local dest="$1"
  mkdir -p "$(dirname "$dest")"
  filter_stream >"$dest"
  echo "$dest" >>"$WRITTEN_FILE"
}

# write_plain <destination>: standard input to a file this run owns, without
# the log filters (facts that hold no credentials; still checked at the end).
write_plain() {
  local dest="$1"
  mkdir -p "$(dirname "$dest")"
  cat >"$dest"
  echo "$dest" >>"$WRITTEN_FILE"
}

# add_pattern <value>: the value, and its URL-encoded forms, into PATTERNS_FILE.
# Values shorter than 4 characters are not usable as a search text.
add_pattern() {
  local value="$1" encoded
  [ "${#value}" -ge 4 ] || return 0
  printf '%s\n' "$value" >>"$PATTERNS_FILE"
  if command -v jq >/dev/null 2>&1; then
    encoded="$(jq -rn --arg v "$value" '$v | @uri')"
    if [ "$encoded" != "$value" ]; then
      printf '%s\n' "$encoded" >>"$PATTERNS_FILE"
      # Form encoding writes a space as "+".
      printf '%s\n' "${encoded//%20/+}" >>"$PATTERNS_FILE"
    fi
  fi
}

# read_data_file <file>: the content of a file under the data folder. On Linux
# the containers create these files as root (the Nextcloud secrets with mode
# 600), so the plain read fails there. Only with COLLECT_USE_SUDO=1 (CI, where
# sudo needs no password) it then tries "sudo -n"; elsewhere it never calls sudo.
read_data_file() {
  cat -- "$1" 2>/dev/null && return 0
  [ "${COLLECT_USE_SUDO:-0}" = "1" ] || return 1
  sudo -n cat -- "$1" 2>/dev/null
}

# build_patterns: fills PATTERNS_FILE from .secrets/*.env and the secret files
# some servers keep under the data folder. Nothing is printed.
build_patterns() {
  local file line key value
  : >"$PATTERNS_FILE"
  for file in "$SECRETS_DIR"/*.env; do
    [ -f "$file" ] || continue
    while IFS= read -r line || [ -n "$line" ]; do
      case "$line" in
        [A-Z]*_*=* | SERVER=*) ;;
        *) continue ;;
      esac
      key="${line%%=*}"
      case "$key" in
        SERVER | SERVER_VERSION | CLIENT_BASE_URL | *_USER | *_AUTH) continue ;;
      esac
      value="${line#*=}"
      value="${value#\'}"
      value="${value%\'}"
      add_pattern "$value"
    done <"$file"
  done
  # Nextcloud: passwords of the database and of the admin (nextcloud-secrets).
  for file in "${DATA_ROOT:-/nonexistent}"/*/secrets/*; do
    [ -f "$file" ] || continue
    value="$(read_data_file "$file" || true)"
    add_pattern "$value"
  done
  # One value per line: a multi-line value would split into pieces, which is
  # still safe (each piece is searched).
  return 0
}

# verify_folder <folder>: 0 when no file holds a secret value or an unmasked
# credential parameter. Prints only file names. A file this run wrote is
# removed; any other is left in place.
verify_folder() {
  local dir="$1" bad=0 file
  local hits="$WORK_DIR/hits"
  : >"$hits"
  if [ -s "$PATTERNS_FILE" ]; then
    LC_ALL=C grep -rlaF -f "$PATTERNS_FILE" -- "$dir" >>"$hits" 2>/dev/null || true
  fi
  # u, p, t, s, apiKey in a query position whose value was not masked. Text
  # files only (-I): screenshots and other binaries are searched for secret
  # values above, not for this pattern.
  LC_ALL=C grep -rlIE '(\?|&|;)(u|p|t|s|[aA][pP][iI][kK][eE][yY])=[^][&"[:space:]]' -- "$dir" >>"$hits" 2>/dev/null || true
  sort -u "$hits" | while IFS= read -r file; do
    [ -n "$file" ] || continue
    if grep -qxF -- "$file" "$WRITTEN_FILE" 2>/dev/null; then
      rm -f -- "$file"
      echo "LEAK: ${file#"$dir"/} still matches a secret or a credential parameter after filtering; removed" >&2
    else
      echo "LEAK: ${file#"$dir"/} matches a secret or a credential parameter and was not written by collect.sh; delete it" >&2
    fi
    echo x >>"$WORK_DIR/bad"
  done
  [ ! -e "$WORK_DIR/bad" ] || bad=1
  rm -f -- "$WORK_DIR/bad"
  return "$bad"
}

# --- collecting ------------------------------------------------------------------

# collect_target <name> <folder>: logs and facts of one target.
collect_target() {
  local name="$1" dir="$2" service id manifest ver count=0 file base
  select_target "$name"
  mkdir -p "$dir"

  # Services of this target that have a container, running or stopped (other
  # targets' containers of the same project are not this target's).
  local defined services="" ids="" found
  defined="$(run_compose config --services)" ||
    die "docker compose config failed for $name"
  for service in $defined; do
    found="$(run_compose ps -a -q "$service")" ||
      die "docker compose ps failed for $name (is the Docker daemon running?)"
    if [ -n "$found" ]; then
      services="$services $service"
      ids="$ids $found"
    fi
  done

  # Ampache (FU-36): the image prints its internal MariaDB password once. The
  # sed rules mask it by shape; taking the value itself as a secret too makes
  # the final check prove it is gone. The value is never printed.
  if [ "$name" = "ampache" ]; then
    local internal_pw
    internal_pw="$(run_compose logs --no-color --no-log-prefix ampache 2>&1 |
      sed -n -E 's/.*mysql -u[A-Za-z0-9_]+ -p([^[:space:]]+).*/\1/p' | head -n 1 || true)"
    if [ -n "$internal_pw" ]; then
      add_pattern "$internal_pw"
    fi
  fi

  for service in $services; do
    run_compose logs --no-color --no-log-prefix --timestamps "$service" 2>&1 |
      write_filtered "$dir/$service.log" ||
      die "could not collect the log of $service (a failed filter leaves an incomplete file: delete $dir)"
    count=$((count + 1))
  done

  {
    echo "# service state exit-code image-reference image-id"
    for id in $ids; do
      docker inspect --format \
        '{{index .Config.Labels "com.docker.compose.service"}} {{.State.Status}} {{.State.ExitCode}} {{.Config.Image}} {{.Image}}' "$id"
    done
  } | write_plain "$dir/containers.txt"

  manifest="$ROOT/dataset/out/manifest.json"
  {
    if [ -f "$manifest" ]; then
      if command -v jq >/dev/null 2>&1; then
        ver="$(jq -r '"dataset \(.dataset.name) version \(.dataset.version)"' "$manifest")"
      else
        ver="dataset (jq missing: version not read)"
      fi
      echo "$ver"
      if command -v shasum >/dev/null 2>&1; then
        echo "manifest.json sha256 $(shasum -a 256 "$manifest" | cut -d' ' -f1)"
      else
        echo "manifest.json sha256 $(sha256sum "$manifest" | cut -d' ' -f1)"
      fi
    else
      echo "dataset not generated (dataset/out/manifest.json missing)"
    fi
  } | write_plain "$dir/dataset.txt"

  # Ampache's own log files (bind mount of /var/log/ampache). Off by default.
  if [ "$name" = "ampache" ]; then
    for file in "$DATA_ROOT"/ampache/log/*; do
      [ -f "$file" ] || continue
      base="$(basename "$file")"
      read_data_file "$file" | write_filtered "$dir/ampache-app/$base" ||
        die "could not collect $file"
    done
  fi

  {
    echo "target: $name"
    echo "services collected: ${count}"
    echo "filters: failed-call parameter lines (LMS), Ampache internal database password,"
    echo "  query strings, u/p/t/s/apiKey values, Authorization and Bearer values, JWTs,"
    echo "  the values in .secrets/*.env and in the data folders' secrets"
    echo "not collected: nextcloud.log (switched off by init.sh), Apache access logs (kept"
    echo "  without query strings by the compose files)"
  } | write_plain "$dir/notes.txt"

  echo "collected $name: $count service log(s) into $dir"
}

main() {
  local arg="${1:-}" out="${2:-}" target date base dir status=0 targets
  case "$arg" in
    "") usage_error "missing target" ;;
    -h | --help)
      show_usage
      exit 0
      ;;
    --versions)
      [ "$#" -eq 1 ] || usage_error "--versions takes no argument"
      print_versions
      exit 0
      ;;
    -*) usage_error "unknown option: $arg" ;;
  esac
  [ "$#" -le 2 ] || usage_error "unexpected argument: $3"

  if [ "$arg" = "all" ]; then
    targets=("${ALL_TARGETS[@]}")
  else
    local known=0
    for target in "${ALL_TARGETS[@]}"; do
      [ "$target" = "$arg" ] && known=1
    done
    [ "$known" -eq 1 ] || usage_error "unknown target: $arg"
    targets=("$arg")
  fi

  # .env (or .env.example): DATA_ROOT for the secret files of the servers.
  # shellcheck disable=SC2034 # read by load_env in lib.sh
  TARGETS=(navidrome)
  load_env

  umask 077
  WORK_DIR="$(mktemp -d "${TMPDIR:-/tmp}/api-compat-collect.XXXXXX")"
  # WORK_DIR is expanded now on purpose: the trap runs after the function ends.
  # shellcheck disable=SC2064
  trap "rm -rf -- '$WORK_DIR'" EXIT
  PATTERNS_FILE="$WORK_DIR/patterns"
  WRITTEN_FILE="$WORK_DIR/written"
  : >"$WRITTEN_FILE"
  # The filter must compile: a failing sed would otherwise leave empty logs.
  printf 'probe\n' | LC_ALL=C sed -E -e "$FILTER_SED" >/dev/null ||
    die "internal error: the sed filter script does not compile"
  build_patterns
  umask 022

  date="$(date +%Y-%m-%d)"
  for target in "${targets[@]}"; do
    if [ "$arg" = "all" ]; then
      if [ ! -f "$(compose_file_for "$target")" ]; then
        echo "skip: $target has no compose file" >&2
        continue
      fi
      base="${out:-$ROOT/results/$date}"
      dir="$base/$target"
    else
      dir="${out:-$ROOT/results/$date/$target}"
    fi
    # A failing target (the shell exits inside select_target on an error) must
    # not stop the others: run it in a subshell.
    if ! (collect_target "$target" "$dir"); then
      status=1
      continue
    fi
    [ -d "$dir" ] || continue
    verify_folder "$dir" || status=1
  done
  exit "$status"
}

if [ "${BASH_SOURCE[0]}" = "$0" ]; then
  main "$@"
fi
