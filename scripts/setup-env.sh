#!/usr/bin/env bash
# Detect the local Android SDK / JDK / aapt2 and write local.properties.
#
# This project is developed on the phone itself (arm64) as well as potentially
# on a desktop. No SDK path is committed to the repository; this script is the
# only place that knows where the local SDK lives.
#
# Usage:
#   scripts/setup-env.sh           # print the detected environment
#   scripts/setup-env.sh --write   # also (re)write local.properties
set -eu

ROOT=$(cd "$(dirname "$0")/.." && pwd)
WRITE=0
[ "${1:-}" = "--write" ] && WRITE=1

SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
if [ -z "$SDK" ] && [ -f "$ROOT/local.properties" ]; then
    SDK=$(sed -n 's/^sdk\.dir=//p' "$ROOT/local.properties" | head -n 1)
fi

for candidate in \
    "$HOME/android-sdk" \
    "$HOME/Android/Sdk" \
    "/root/android-sdk" \
    "/opt/android-sdk" \
    "/usr/local/lib/android/sdk"
do
    if [ -z "$SDK" ] && [ -d "$candidate" ]; then
        SDK="$candidate"
    fi
done

if [ -z "$SDK" ] || [ ! -d "$SDK" ]; then
    echo "error: Android SDK not found." >&2
    echo "Set ANDROID_SDK_ROOT=/path/to/sdk or install the SDK, then retry." >&2
    exit 1
fi

if [ "$WRITE" -eq 1 ]; then
    printf 'sdk.dir=%s\n' "$SDK" > "$ROOT/local.properties"
    echo "wrote $ROOT/local.properties"
fi

echo "Android SDK : $SDK"
if [ -d "$SDK/platforms/android-34" ]; then
    echo "platform    : android-34 present"
else
    echo "platform    : WARNING android-34 missing (compileSdk 34)" >&2
fi

BUILD_TOOLS=""
if [ -d "$SDK/build-tools" ]; then
    BUILD_TOOLS=$(find "$SDK/build-tools" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -n 1)
fi
if [ -n "$BUILD_TOOLS" ]; then
    echo "build-tools : $BUILD_TOOLS"
else
    echo "build-tools : WARNING none found" >&2
fi

# aapt2: AGP ships an x86_64 binary. On arm64 hosts we must point at the SDK's
# arm64 binary. If AAPT2 is exported, it always wins.
AAPT2="${AAPT2:-}"
if [ -z "$AAPT2" ] && [ -n "$BUILD_TOOLS" ] && [ -x "$BUILD_TOOLS/aapt2" ]; then
    HOST=$(uname -m)
    if [ "$HOST" = "aarch64" ] || [ "$HOST" = "arm64" ]; then
        AAPT2="$BUILD_TOOLS/aapt2"
    fi
fi
if [ -n "$AAPT2" ]; then
    echo "aapt2       : $AAPT2"
    echo "  build with: -Pandroid.aapt2FromMavenOverride=$AAPT2"
else
    echo "aapt2       : use AGP bundled x86_64 binary"
fi

# Prefer a modern JDK (AGP 8.6 supports 17/21; this device has 21 and 25).
if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/java" ]; then
    echo "JAVA_HOME   : $JAVA_HOME"
else
    for candidate in /usr/lib/jvm/java-21-openjdk-* /usr/lib/jvm/java-17-openjdk-*; do
        if [ -x "$candidate/bin/java" ]; then
            echo "JAVA_HOME   : $candidate (export this)"
            break
        fi
    done
fi

if command -v adb >/dev/null 2>&1; then
    echo "adb         : $(command -v adb)"
else
    echo "adb         : not found (install android-tools-adb for device deploys)" >&2
fi
