#!/bin/sh
# Builds an unsigned universal release APK.
# Needs JDK 17, Android SDK 34 and Gradle 8.5 or newer (the wrapper downloads Gradle).
set -e
./gradlew :app:assembleUniversalRelease
echo "Unsigned APK: app/build/outputs/apk/universal/release/app-universal-release-unsigned.apk"
