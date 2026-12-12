#!/usr/bin/env bash
# Show the container logs of one target. Extra arguments go to
# "docker compose logs" (for example -f or --tail 100).
set -euo pipefail
# shellcheck source=lib.sh
. "$(dirname "${BASH_SOURCE[0]}")/lib.sh"

USAGE="logs.sh <target> [docker compose logs options]"
SUMMARY="Show the container logs of a target (docker compose logs)."

select_target "${1:-}"
shift

run_compose logs "$@"
