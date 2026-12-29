#!/usr/bin/env bash
# Builds the signed release APK. Usage: tools/build.sh VERSION   (a whole number, higher than the last release)
#   UNFEED_KEYSTORE=/path/unfeed.p12  UNFEED_KEYSTORE_PASS_FILE=/path/signing.pass
set -euo pipefail
cd "$(dirname "$0")/.."
export UNFEED_VERSION=${1:?Give a version number}
: "${UNFEED_KEYSTORE:?Set it to the signing key, see docs/BUILDING.md}" "${UNFEED_KEYSTORE_PASS_FILE:?}"
export UNFEED_KEYSTORE UNFEED_KEYSTORE_PASS_FILE ANDROID_HOME=${ANDROID_HOME:-/opt/android-sdk}
git submodule update --init --depth 1
[ -f app/libs/unfeedcore.aar ] || core/build-android.sh
./gradlew -q :app:assembleRelease
mkdir -p build
cp app/build/outputs/apk/release/app-release.apk "build/Unfeed-$UNFEED_VERSION.apk"
"$ANDROID_HOME"/build-tools/36.0.0/apksigner verify --print-certs "build/Unfeed-$UNFEED_VERSION.apk" | grep SHA-256
ls -la "build/Unfeed-$UNFEED_VERSION.apk"
