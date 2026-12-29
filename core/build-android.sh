#!/usr/bin/env bash
# Builds app/libs/unfeedcore.aar from the Go code. Usage: core/build-android.sh [android/arm64,android/amd64]
set -euo pipefail
cd "$(dirname "$0")"
TARGETS=${1:-android/arm64,android/amd64}
export ANDROID_HOME=${ANDROID_HOME:-/opt/android-sdk}
export ANDROID_NDK_HOME=${ANDROID_NDK_HOME:-$ANDROID_HOME/ndk/29.0.14206865}
BIN=$PWD/.bin; mkdir -p "$BIN" ../app/libs
GOBIN=$BIN go install golang.org/x/mobile/cmd/gomobile golang.org/x/mobile/cmd/gobind
PATH=$BIN:$PATH gomobile bind -target="$TARGETS" -androidapi 29 -javapkg app.unfeed.go -trimpath -ldflags="-s -w -buildid=" -o ../app/libs/unfeedcore.aar ./igcore ./wacore
rm -f ../app/libs/unfeedcore-sources.jar
ls -la ../app/libs
