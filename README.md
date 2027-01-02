<img src="docs/icon.svg" width="72" alt="">

# Gable Chat

**All your chats, under one roof.** WhatsApp, Telegram and, if you like, your texts together on Android. Free, with no paywalls and no ads. It works entirely on your phone: no Gable computer in between, no tracking, no Google services.

**Unofficial client.** Not affiliated with WhatsApp or Telegram. WhatsApp can ban a number for using unofficial apps. Use at your own risk.

Needs Android 14 or newer on a 64-bit (arm64) phone, and your own Telegram API ID and hash from https://my.telegram.org.

## Build
Go, gomobile, Gradle 9.9, Android SDK (platform 37, build-tools 37.0.0, NDK 30.0.16248370, CMake 4.4.5) and gperf.

    git clone https://github.com/tdlib/td third_party/td
    git -C third_party/td checkout 61f2c63ee8aa0020f00d1d937b3eefb47a466767
    ./build-tdlib.sh
    ./wa/build.sh
    echo "sdk.dir=$HOME/Android/Sdk" > app/local.properties
    (cd app && gradle assembleRelease)

## Licence
GPL-3.0-or-later. Uses TDLib (Boost licence), whatsmeow (MPL-2.0) and libsignal (GPL-3.0).
