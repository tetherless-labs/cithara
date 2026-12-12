#!/usr/bin/env bash
# Stop and remove the containers of one target. Data is kept.
set -euo pipefail
# shellcheck source=lib.sh
. "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

USAGE="down.sh <target>"
SUMMARY="Stop and remove the containers of a target; its data is kept."

select_target "${1:-}"
[ "$#" -le 1 ] || usage_error "unexpected argument: $2"

echo "Stopping: ${TARGETS[*]}"
run_compose down
