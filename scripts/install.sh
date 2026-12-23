#!/usr/bin/env bash
# Install the newest HubVault debug APK and launch it on the connected device.
set -eu
ROOT=$(cd "$(dirname "$0")/.." && pwd)
cd "$ROOT"

APK=$(find app/build/outputs/apk/debug -name '*.apk' -type f 2>/dev/null | sort | tail -n 1 || true)
if [ -z "$APK" ]; then
    echo "No debug APK found. Run scripts/build.sh first." >&2
    exit 1
fi

SERIAL="${ADB_SERIAL:-127.0.0.1:5555}"
if ! adb devices | awk '{print $1}' | grep -qx "$SERIAL"; then
    SERIAL=$(adb devices | awk 'NR>1 && $2=="device" {print $1; exit}')
fi
if [ -z "$SERIAL" ]; then
    echo "No adb device found." >&2
    exit 1
fi

adb -s "$SERIAL" install -r -d "$APK"
adb -s "$SERIAL" shell am force-stop com.codyedwin.hubvault
adb -s "$SERIAL" shell am start -n com.codyedwin.hubvault/.MainActivity
echo "installed on $SERIAL: $APK"
