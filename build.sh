#!/usr/bin/env bash
# Builds either variant of MG4 Navigator. Nothing is compiled in from your machine unless you put it there.
#
#   ./build.sh            personal build, the version in app/build.gradle (1.52 / 63), uses keys.local.properties
#                         if you created one
#   ./build.sh public     the public release: version 1.0 / 39, no keys at all, applicationId com.mkilany.nav
#
# Both produce an UNSIGNED APK. The head unit only installs APKs signed with the platform key it trusts, so sign it
# yourself before copying it across:
#
#   zipalign -p 4 app-universal-release-unsigned.apk aligned.apk
#   apksigner sign --key platform.pk8 --cert platform.x509.pem --min-sdk-version 21 \
#       --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled false \
#       --out MG4Nav.apk aligned.apk
#
# Keys, if you want TomTom search/traffic or the Open Charge Map refresh at build time, go in keys.local.properties
# at the root of this tree (it is in .gitignore, never commit it):
#
#   tomtom=YOUR_TOMTOM_KEY
#   ocm=YOUR_OCM_KEY
#
# A build with no keys file is fine: the app then asks each user for their own key in Settings > Map.
set -e
cd "$(dirname "$0")"

MODE="${1:-personal}"
APPID="${APP_ID:-nav}"
GRADLE="./gradlew --no-daemon -PappId=$APPID"

if [ "$MODE" = "public" ]; then
  VN=$(grep -o 'versionName "[^"]*"' app/build.gradle | head -1 | sed 's/.*"\(.*\)"/\1/')
  VC=$(grep -o 'versionCode [0-9]*' app/build.gradle | head -1 | awk '{print $2}')
  echo "public build: 1.0 / 39 (tree says $VN / $VC, restored at the end)"
  sed -i.bak 's/const val PUBLIC = false/const val PUBLIC = true/' app/src/main/java/com/mkilany/mg4nav/BuildVariant.kt
  # one sed, one backup: two -i.bak runs would make the second backup the already-edited file
  sed -i.bak -e "s/versionName \"$VN\"/versionName \"1.0\"/" -e "s/versionCode $VC/versionCode 39/" app/build.gradle
  restore() {
    mv app/src/main/java/com/mkilany/mg4nav/BuildVariant.kt.bak app/src/main/java/com/mkilany/mg4nav/BuildVariant.kt
    mv app/build.gradle.bak app/build.gradle
  }
  trap restore EXIT
  $GRADLE -PnoKeys=1 :app:assembleUniversalRelease
  cp app/build/outputs/apk/universal/release/app-universal-release-unsigned.apk MG4Nav-1.0-39-unsigned.apk
  echo "done: MG4Nav-1.0-39-unsigned.apk (versionName 1.0, versionCode 39, no keys)"
else
  echo "personal build: the version in app/build.gradle"
  $GRADLE :app:assembleUniversalRelease
  cp app/build/outputs/apk/universal/release/app-universal-release-unsigned.apk MG4Nav-personal-unsigned.apk
  echo "done: MG4Nav-personal-unsigned.apk"
fi

echo
echo "Sign it with a key your head unit accepts, then copy it to the stick:"
echo "  zipalign -p 4 MG4Nav-*-unsigned.apk aligned.apk"
echo "  apksigner sign --key platform.pk8 --cert platform.x509.pem --min-sdk-version 21 \\"
echo "      --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled false \\"
echo "      --out MG4Nav.apk aligned.apk"
