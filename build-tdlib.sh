#!/usr/bin/env bash
# Builds TDLib (Telegram's library) for the phone only (arm64), using the JSON interface.
set -e
ROOT="$(dirname "$(readlink -f "$0")")"
cd "$ROOT/third_party/td/example/android"
# PHP is only needed for TDLib's Java interface, which we don't use.
sed -i 's/ perl php sed / perl sed /' check-environment.sh
sed -i 's/for ABI in arm64-v8a armeabi-v7a x86_64 x86 ; do/for ABI in arm64-v8a ; do/' build-openssl.sh
SDK="${ANDROID_HOME:-$HOME/Android/Sdk}"; NDK=30.0.16248370
export PATH="$SDK/cmake/4.4.5/bin:$PATH"
[ -e third-party/openssl/arm64-v8a/lib/libssl.a ] || { rm -rf third-party/openssl; ./build-openssl.sh "$SDK" $NDK third-party/openssl openssl-3.5.10; }
./build-tdlib.sh "$SDK" $NDK third-party/openssl c++_static JSONJava 34 arm64-v8a
# Copy the results into the app.
APP="../../../../app/app/src/main"
mkdir -p "$APP/jniLibs" "$APP/java/org/drinkless/tdlib"
cp -r tdlib/libs/arm64-v8a "$APP/jniLibs/"
cp tdlib/java/org/drinkless/tdlib/JsonClient.java "$APP/java/org/drinkless/tdlib/"

# Keep the builder's folder names out of the library.
python3 -I "$ROOT/scrub-paths.py" "$ROOT/app/app/src/main/jniLibs/arm64-v8a/libtdjsonjava.so"
