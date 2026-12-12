#!/usr/bin/env bash
# Stop a target and delete its data. DESTRUCTIVE: asks for confirmation
# unless --yes is given. Deletes only <DATA_ROOT>/<target> (DATA_ROOT from
# .env, never empty or "/").
set -euo pipefail
# shellcheck source=lib.sh
. "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

USAGE="reset.sh <target> [--yes]"
SUMMARY="Stop a target and delete its data (asks first, unless --yes)."

yes=0
target_arg=""
for arg in "$@"; do
  case "$arg" in
    --yes) yes=1 ;;
    -h | --help) usage; exit 0 ;;
    -*) usage_error "unknown option: $arg" ;;
    *)
      [ -z "$target_arg" ] || usage_error "unexpected argument: $arg"
      target_arg="$arg"
      ;;
  esac
done

select_target "$target_arg"

echo "This stops ${TARGETS[*]} and deletes:"
for target in "${TARGETS[@]}"; do
  echo "  $DATA_ROOT/$target"
done

if [ "$yes" -ne 1 ]; then
  answer=""
  printf 'Type "yes" to continue: ' >&2
  read -r answer || true
  [ "$answer" = "yes" ] || die "aborted, nothing was deleted"
fi

run_compose down
for target in "${TARGETS[@]}"; do
  rm -rf -- "${DATA_ROOT:?}/${target:?}" ||
    die "could not delete $DATA_ROOT/$target (files owned by a container user may need sudo)"
done
echo "Reset done: ${TARGETS[*]}"
