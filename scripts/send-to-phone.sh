#!/usr/bin/env bash
set -euo pipefail

if [[ $# -eq 0 ]]; then
    echo "Usage: $0 <file1> [file2 ...]" >&2
    exit 1
fi

SENT=0
for arg in "$@"; do
    abs_path="$(realpath -e "$arg" 2>/dev/null || true)"
    if [[ -z "$abs_path" || ! -f "$abs_path" ]]; then
        continue
    fi
    resp="$(python3 -c '
import json, sys, urllib.request
req = urllib.request.Request(
    "http://127.0.0.1:8787/pc-send",
    data=json.dumps({"path": sys.argv[1]}).encode(),
    headers={"Content-Type": "application/json"},
)
with urllib.request.urlopen(req, timeout=5) as r:
    print(r.read().decode())
' "$abs_path" 2>/dev/null || true)"
    if [[ "$resp" == *'"ok":true'* ]]; then
        SENT=$((SENT + 1))
        echo "Queued for phone: $(basename "$abs_path")"
    fi
done

if command -v notify-send >/dev/null 2>&1 && [[ $SENT -gt 0 ]]; then
    notify-send --app-name="De Librarian" "Sending to Phone" "Queued $SENT file(s) for De Librarian"
fi
