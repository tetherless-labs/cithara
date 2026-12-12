#!/usr/bin/env bash
# Start the containers of one target. Accounts and the scan are done by
# servers/<name>/init.sh, readiness by servers/<name>/wait.sh.
set -euo pipefail
# shellcheck source=lib.sh
. "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

USAGE="up.sh <target>"
SUMMARY="Start the containers of a target (docker compose up -d)."

select_target "${1:-}"
[ "$#" -le 1 ] || usage_error "unexpected argument: $2"

# On Linux a missing bind-mount source is created by Docker as root, and then
# init.sh (Nextcloud: the cache folder under it) cannot write there. Creating
# the data root as the calling user costs nothing on macOS.
mkdir -p "$DATA_ROOT"

echo "Starting: ${TARGETS[*]}"
run_compose up -d
