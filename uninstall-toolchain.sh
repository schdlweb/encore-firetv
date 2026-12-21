#!/bin/bash
# Removes everything the build downloaded (JDK, Android SDK, adb, Gradle and its cache).
# Your Mac is left exactly as before; the app source stays. Run ./build.sh again to re-download.
cd "$(dirname "$0")"
[ -x .toolchain.nosync/sdk/platform-tools/adb ] && .toolchain.nosync/sdk/platform-tools/adb kill-server 2>/dev/null
./gradlew --stop >/dev/null 2>&1 || true
rm -rf .toolchain.nosync .gradle.nosync .kotlin.nosync build.nosync app/build.nosync build
echo "Toolchain removed. adb's key is in ~/.android (delete it too if you don't use adb elsewhere)."
