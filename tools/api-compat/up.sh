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

# Same reason for the proxy's certificate folder (bind-mounted by
# proxy/compose.yaml, written as root by its proxy-cert service): created here
# as the calling user, the files root writes into it can still be removed by
# that user (the workflow's cleanup of .secrets). up.sh is the one entry point
# for CI and local use, and "all" includes the proxy.
for target in "${TARGETS[@]}"; do
  if [ "$target" = "proxy" ]; then
    mkdir -p "$ROOT/.secrets/proxy"
  fi
done

echo "Starting: ${TARGETS[*]}"
run_compose up -d
