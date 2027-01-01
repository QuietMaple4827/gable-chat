#!/usr/bin/env bash
# Builds the WhatsApp connector into app/app/libs/wa.aar
set -e
cd "$(dirname "$0")"
export PATH="$HOME/.local/go/bin:${GOPATH:-$HOME/go}/bin:$PATH" GOTOOLCHAIN=local
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"; export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/30.0.16248370"
mkdir -p ../app/app/libs
gomobile bind -target=android/arm64 -androidapi 34 -javapkg io.github.quietmaple4827.gable -trimpath -ldflags="-s -w" -o ../app/app/libs/wa.aar .

# gomobile still records this folder in the library, so overwrite it.
aar="$(cd .. && pwd)/app/app/libs/wa.aar"
work=$(mktemp -d)
(cd "$work" && unzip -q "$aar" jni/arm64-v8a/libgojni.so \
  && python3 -I "$OLDPWD/../scrub-paths.py" jni/arm64-v8a/libgojni.so \
  && zip -q "$aar" jni/arm64-v8a/libgojni.so)
rm -rf "$work"
