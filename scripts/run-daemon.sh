#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
BIN="$ROOT_DIR/daemon/target/release/smart-scanner-daemon"

if [[ ! -x "$BIN" ]]; then
    echo "==> Building smart-scanner-daemon..."
    (cd "$ROOT_DIR/daemon" && cargo build --release)
fi

exec "$BIN" "$@"
