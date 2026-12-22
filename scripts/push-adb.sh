#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
APK="$ROOT_DIR/android/smart-scanner.apk"

if [[ ! -f "$APK" ]]; then
    echo "ERROR: APK not found at $APK. Run scripts/build-apk.sh first." >&2
    exit 1
fi

echo "==> Connected ADB devices:"
adb devices -l

echo "==> Installing $APK..."
adb install -r -g "$APK"

echo "==> Launching Smart Scanner..."
adb shell am start -n com.smartscanner.app/.MainActivity
echo "==> Done!"
