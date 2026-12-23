#!/usr/bin/env bash
# Build the debug APK. Works on-device (arm64) and on a desktop.
#
#   scripts/build.sh                  # debug APK
#   scripts/build.sh :app:testDebugUnitTest
#   AAPT2=/path/to/aapt2 scripts/build.sh
set -eu

ROOT=$(cd "$(dirname "$0")/.." && pwd)
cd "$ROOT"

if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/java" ]; then
    export JAVA_HOME
else
    for candidate in /usr/lib/jvm/java-21-openjdk-* /usr/lib/jvm/java-17-openjdk-*; do
        if [ -x "$candidate/bin/java" ]; then
            export JAVA_HOME="$candidate"
            break
        fi
    done
fi

# Refresh local.properties when the SDK moved (common after a filesystem move).
SDK=""
[ -f local.properties ] && SDK=$(sed -n 's/^sdk\.dir=//p' local.properties | head -n 1)
if [ -z "$SDK" ] || [ ! -d "$SDK" ]; then
    scripts/setup-env.sh --write
fi

ARGS=()
AAPT2="${AAPT2:-}"
if [ -z "$AAPT2" ]; then
    SDK=$(sed -n 's/^sdk\.dir=//p' local.properties | head -n 1)
    if [ -d "$SDK/build-tools" ]; then
        BT=$(find "$SDK/build-tools" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -n 1)
        HOST=$(uname -m)
        if [ -x "$BT/aapt2" ] && { [ "$HOST" = "aarch64" ] || [ "$HOST" = "arm64" ]; }; then
            AAPT2="$BT/aapt2"
        fi
    fi
fi
if [ -n "$AAPT2" ]; then
    ARGS+=("-Pandroid.aapt2FromMavenOverride=$AAPT2")
fi

echo "JAVA_HOME=${JAVA_HOME:-<default>}"
echo "aapt2=${AAPT2:-<AGP bundled>}"

# Default task is a debug APK; any explicit task replaces it.
if [ "$#" -eq 0 ]; then
    set -- :app:assembleDebug
fi
exec ./gradlew "$@" "${ARGS[@]}" -Dorg.gradle.workers.max=2
