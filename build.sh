#!/bin/bash
# Builds the Fire TV APK with the toolchain in .toolchain → build/Encore-FireTV.apk
set -e
cd "$(dirname "$0")"
source ./env.sh
mkdir -p .kotlin.nosync/sessions .kotlin.nosync/errors
./gradlew --project-cache-dir .gradle.nosync --no-daemon -q assembleRelease
mkdir -p build
cp app/build.nosync/outputs/apk/release/app-release.apk build/Encore-FireTV.apk
echo "Built build/Encore-FireTV.apk"
