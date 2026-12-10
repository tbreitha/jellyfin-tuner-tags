#!/bin/bash
# Baut die signierte Release-APK von "Watchify ATV" (früher Moviefy ATV / Jellyfin TT; Android-TV-App mit Tuner-Tags-Erweiterungen).
# Zusätzlich liegt in out/ eine Kopie unter dem alten Namen jellyfin-tt-tv_<version>.apk: die Update-Suche bis tt.28
# erkennt nur diesen – beim Release beide Dateien anhängen.
#   REV=<n> packaging-tt/baue-apk.sh          -> Version 0.20.1-tt.<n>
# Umgebung: ABLAGE=<ordner> (Standard /mnt/data/Software/jellyfin-tuner-tags/android-tv, "-" = keine Ablage;
#           vorhandene Dateien werden nie überschrieben), KEYS=<ordner mit jellyfin-tt.jks/.pass>
set -euo pipefail
cd "$(dirname "$0")/.."
: "${REV:?REV=<n> angeben}"
BASIS=0.20.1
VERSION="$BASIS-tt.$REV"
KEYS="${KEYS:-$HOME/.android-keys}"
ABLAGE="${ABLAGE:-/mnt/data/Software/jellyfin-tuner-tags/android-tv}"
DATEI="Watchify-ATV_${VERSION}.apk"
ALT="jellyfin-tt-tv_${VERSION}.apk"
if [ "$ABLAGE" != - ] && [ -e "$ABLAGE/$DATEI" ]; then echo "$DATEI liegt schon in $ABLAGE – REV erhöhen."; exit 1; fi

export JAVA_HOME="${JAVA_HOME:-/usr/lib/jvm/java-21-openjdk-amd64}" ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
export JELLYFIN_VERSION="$VERSION"
export KEYSTORE_FILE="$KEYS/jellyfin-tt.jks" SIGNING_KEY_ALIAS=jellyfin-tt
KEYSTORE_PASSWORD="$(cat "$KEYS/jellyfin-tt.pass")"; export KEYSTORE_PASSWORD SIGNING_KEY_PASSWORD="$KEYSTORE_PASSWORD"

./gradlew --no-daemon -q :app:assembleRelease
APK=$(ls app/build/outputs/apk/release/*.apk | head -1)
mkdir -p out && cp "$APK" "out/$DATEI" && cp "$APK" "out/$ALT" && ( cd out && sha256sum "$DATEI" > "$DATEI.sha256" && sha256sum "$ALT" > "$ALT.sha256" )
"$ANDROID_HOME/build-tools/36.0.0/apksigner" verify --print-certs "out/$DATEI" | head -2
echo ">> fertig: out/$DATEI"
if [ "$ABLAGE" != - ]; then
  mkdir -p "$ABLAGE" && cp -n "out/$DATEI" "out/$DATEI.sha256" "$ABLAGE/" && echo ">> abgelegt: $ABLAGE/$DATEI"
fi
