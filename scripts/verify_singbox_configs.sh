#!/usr/bin/env bash
set -euo pipefail

EXPECTED_VERSION="1.14.7"
GOLDEN_DIR="app/src/test/resources/golden"

if ! command -v sing-box >/dev/null 2>&1; then
  if [[ -x "/tmp/sing-box-1.14.7-linux-amd64/sing-box" ]]; then
    export PATH="/tmp/sing-box-1.14.7-linux-amd64:$PATH"
  else
    echo "ERROR: sing-box binary not found in PATH. Install sing-box v${EXPECTED_VERSION} to validate golden configs." >&2
    exit 1
  fi
fi

ACTUAL_VERSION=$(sing-box version | head -n1 | grep -oE '[0-9]+\.[0-9]+\.[0-9]+' || true)
if [[ "$ACTUAL_VERSION" != "$EXPECTED_VERSION" ]]; then
  echo "WARNING: Expected sing-box ${EXPECTED_VERSION}, found '${ACTUAL_VERSION}'." >&2
fi

for cfg in "${GOLDEN_DIR}"/*.json; do
  echo "Checking ${cfg}..."
  sing-box check -c "${cfg}"
done

echo "All golden sing-box configs passed check."
