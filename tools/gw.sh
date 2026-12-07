#!/usr/bin/env bash
# Runs ./gradlew with the user-space toolchain from docs/server-setup-wsl.md section 9.
# Usage: tools/gw.sh test assembleDebug lint
export JAVA_HOME="${JAVA_HOME:-$HOME/android/jdk}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/android/sdk}"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH"
cd "$(dirname "$0")/.." && exec ./gradlew "$@"
