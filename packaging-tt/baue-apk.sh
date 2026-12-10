#!/bin/bash
# Baut die signierte Release-APK von "Watchify" (früher Moviefy bzw. Jellyfin AA) (Handy/Tablet-App mit Android-Auto-Live-TV).
#   REV=<n> packaging-tt/baue-apk.sh          -> Version <basis>-aa.<n>
# Umgebung: ABLAGE=<ordner> (Standard /mnt/data/Software/jellyfin-tuner-tags/android-aa, "-" = keine Ablage;
#           vorhandene Dateien werden nie überschrieben), KEYS=<ordner mit jellyfin-tt.jks/.pass>
set -euo pipefail
cd "$(dirname "$0")/.."
: "${REV:?REV=<n> angeben}"
BASIS=2.7.1
VERSION="$BASIS-aa.$REV"
KEYS="${KEYS:-$HOME/.android-keys}"
ABLAGE="${ABLAGE:-/mnt/data/Software/jellyfin-tuner-tags/android-aa}"
DATEI="Watchify-${VERSION}.apk"
if [ "$ABLAGE" != - ] && [ -e "$ABLAGE/$DATEI" ]; then echo "$DATEI liegt schon in $ABLAGE – REV erhöhen."; exit 1; fi

export JAVA_HOME="${JAVA_HOME:-/usr/lib/jvm/java-21-openjdk-amd64}" ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
export JELLYFIN_VERSION="$VERSION"
export KEYSTORE_FILE="$KEYS/jellyfin-tt.jks" SIGNING_KEY_ALIAS=jellyfin-tt
KEYSTORE_PASSWORD="$(cat "$KEYS/jellyfin-tt.pass")"; export KEYSTORE_PASSWORD SIGNING_KEY_PASSWORD="$KEYSTORE_PASSWORD"

./gradlew --no-daemon -q :app:assembleProprietaryRelease
APK=$(ls app/build/outputs/apk/proprietary/release/*.apk | head -1)
mkdir -p out && cp "$APK" "out/$DATEI" && ( cd out && sha256sum "$DATEI" > "$DATEI.sha256" )
"$ANDROID_HOME/build-tools/36.0.0/apksigner" verify --print-certs "out/$DATEI" | head -2
echo ">> fertig: out/$DATEI"
if [ "$ABLAGE" != - ]; then
  mkdir -p "$ABLAGE" && cp -n "out/$DATEI" "out/$DATEI.sha256" "$ABLAGE/" && echo ">> abgelegt: $ABLAGE/$DATEI"
fi
