#!/usr/bin/env bash
# Launches PulseOJ Judge Worker Node (WorkerAppLauncher).

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=_common.sh
source "${SCRIPT_DIR}/_common.sh"

launch_frontend_app "com.vku.pulseoj.frontend.WorkerAppLauncher" "Judge Worker" "$@"
