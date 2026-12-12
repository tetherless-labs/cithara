#!/usr/bin/env bash
# Shared by up.sh, down.sh, reset.sh and logs.sh. Source it; do not run it.
# Works with bash 3.2 (macOS) and Linux. The caller sets USAGE and SUMMARY
# (and uses set -euo pipefail) before calling select_target.

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT="cithara-test"
ALL_TARGETS=(navidrome gonic lms ampache nextcloud proxy aux)

usage() {
  cat <<EOF
Usage: ${USAGE}

${SUMMARY}

Targets: navidrome gonic lms ampache nextcloud proxy aux all
  all = every target that already has a compose file.
EOF
}

die() {
  echo "error: $*" >&2
  exit 1
}

usage_error() {
  echo "error: $*" >&2
  usage >&2
  exit 2
}

# Compose file of a target: servers/<name>/, or proxy/ and aux/.
compose_file_for() {
  case "$1" in
    proxy | aux) echo "$ROOT/$1/compose.yaml" ;;
    *) echo "$ROOT/servers/$1/compose.yaml" ;;
  esac
}

# Sets DATA_ROOT to an absolute path without a trailing slash. Refuses an
# empty or "/" value, and any ".." component, because reset.sh deletes in it.
resolve_data_root() {
  local root="${DATA_ROOT-./.data}"
  while [ "${root%/}" != "$root" ]; do
    root="${root%/}"
  done
  [ -n "$root" ] || die "DATA_ROOT in .env is empty or '/': refusing to use it"
  case "$root" in
    *..*) die "DATA_ROOT must not contain '..'" ;;
    /*) ;;
    *) root="$ROOT/${root#./}" ;;
  esac
  DATA_ROOT="$root"
  export DATA_ROOT
}

# source_env_file <file>: exports the KEY=value lines of a plain env file, but
# a variable that is already set in the caller's environment (even to an empty
# value) keeps the caller's value: "AMPACHE_TRANSCODE=1 ./init.sh" beats the
# file, which only supplies defaults. bash 3.2: no associative arrays.
source_env_file() {
  local file="$1" name i
  local kept_names=() kept_values=()
  while IFS= read -r name; do
    if [ -n "${!name+x}" ]; then
      kept_names+=("$name")
      kept_values+=("${!name}")
    fi
  done < <(sed -n 's/^[[:space:]]*\(export[[:space:]][[:space:]]*\)\{0,1\}\([A-Za-z_][A-Za-z0-9_]*\)=.*/\2/p' "$file")
  set -a
  # shellcheck source=/dev/null
  . "$file"
  set +a
  i=0
  while [ "$i" -lt "${#kept_names[@]}" ]; do
    export "${kept_names[$i]}=${kept_values[$i]}"
    i=$((i + 1))
  done
}

# Exports .env (or .env.example when .env is missing) and the versions.env
# of every selected target, so that Compose can interpolate them. Values
# already set in the caller's environment win over these files.
load_env() {
  local file="$ROOT/.env" target versions
  [ -f "$file" ] || file="$ROOT/.env.example"
  source_env_file "$file"
  for target in "${TARGETS[@]}"; do
    versions="$(dirname "$(compose_file_for "$target")")/versions.env"
    if [ -f "$versions" ]; then
      source_env_file "$versions"
    fi
  done
  resolve_data_root
}

# select_target <name>: validates the name (exit 2 when missing or unknown,
# exit 1 when no compose file exists yet), then sets TARGETS, loads the
# environment and sets COMPOSE_ARGS.
select_target() {
  local name="${1:-}" target known file
  case "$name" in
    "") usage_error "missing target" ;;
    -h | --help)
      usage
      exit 0
      ;;
  esac

  TARGETS=()
  if [ "$name" = "all" ]; then
    for target in "${ALL_TARGETS[@]}"; do
      if [ -f "$(compose_file_for "$target")" ]; then
        TARGETS+=("$target")
      else
        echo "skip: $target has no compose file yet" >&2
      fi
    done
    [ "${#TARGETS[@]}" -gt 0 ] ||
      die "no target has a compose file yet (server folders are added by DOCKER-004 to DOCKER-010)"
  else
    known=0
    for target in "${ALL_TARGETS[@]}"; do
      if [ "$target" = "$name" ]; then
        known=1
      fi
    done
    [ "$known" -eq 1 ] || usage_error "unknown target: $name"
    [ -f "$(compose_file_for "$name")" ] ||
      die "'$name' is not defined yet: no compose file in its folder (server folders are added by DOCKER-004 to DOCKER-010)"
    TARGETS=("$name")
  fi

  load_env
  COMPOSE_ARGS=(--project-name "$PROJECT" -f "$ROOT/compose.base.yaml")
  for target in "${TARGETS[@]}"; do
    file="$(compose_file_for "$target")"
    COMPOSE_ARGS+=(-f "$file")
    # Opt-in variant (DOCKER-010): see servers/nextcloud/compose.ffmpeg.yaml.
    if [ "$target" = "nextcloud" ]; then
      case "${NEXTCLOUD_VARIANT:-}" in
        "") ;;
        ffmpeg) COMPOSE_ARGS+=(-f "$ROOT/servers/nextcloud/compose.ffmpeg.yaml") ;;
        *) die "unknown NEXTCLOUD_VARIANT '${NEXTCLOUD_VARIANT}' (only 'ffmpeg' exists; leave it empty for the default)" ;;
      esac
    fi
  done
}

# run_compose <docker compose arguments>: runs against the selected files.
# Containers of other targets in the same project are not orphans.
run_compose() {
  command -v docker >/dev/null 2>&1 || die "docker is not installed or not in PATH"
  COMPOSE_IGNORE_ORPHANS=true docker compose "${COMPOSE_ARGS[@]}" "$@"
}
