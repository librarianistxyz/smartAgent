#!/usr/bin/env bash
set -euo pipefail

PORT="${DE_LIBRARIAN_PORT:-8787}"
ROTATE=""
if [[ "${1:-}" == "--rotate" ]]; then
    ROTATE="?rotate=1"
fi

RESP="$(curl -fsSL "http://127.0.0.1:${PORT}/pair/local${ROTATE}")"
URI="$(python3 -c 'import sys,json; print(json.load(sys.stdin)["uri"])' <<< "$RESP")"
HOST="$(python3 -c 'import sys,json; print(json.load(sys.stdin)["host"])' <<< "$RESP")"
NAME="$(python3 -c 'import sys,json; print(json.load(sys.stdin)["hostname"])' <<< "$RESP")"

echo "==> De Librarian Pairing (${NAME} @ ${HOST}:${PORT})"
echo "==> Scan this QR code in the De Librarian Android app (Scan tab):"
echo ""
if command -v qrencode >/dev/null 2>&1; then
    qrencode -t ANSIUTF8 "$URI"
else
    echo "    (Install 'qrencode' for a terminal QR code, e.g. sudo apt install qrencode)"
fi
echo ""
echo "Pairing URI:"
echo "  $URI"
