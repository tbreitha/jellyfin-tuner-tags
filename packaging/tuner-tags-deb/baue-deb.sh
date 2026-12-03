#!/bin/bash
# Baut ein eigenständiges Ubuntu-Paket „jellyfin-tuner-tags“ (Server + Web + FFmpeg + Bibliotheken).
# Läuft auf einem Docker-Host; braucht die Quellen nebeneinander:
#   <basis>/jellyfin        (dieses Repo, Zweig tuner-tags)
#   <basis>/jellyfin-web    (Zweig tuner-tags)
# Aufruf: packaging/tuner-tags-deb/baue-deb.sh [basis] [ausgabe]
# Ergebnis: <ausgabe>/jellyfin-tuner-tags_<version>_amd64.deb  →  Installation: dpkg -i <datei>
set -euo pipefail
HIER="$(cd "$(dirname "$0")" && pwd)"
BASIS="${1:-$(cd "$HIER/../../.." && pwd)}"
AUS="${2:-$BASIS/deb-out}"
REV="${REV:-1}"
FFMPEG_VER="8.1.3-2"
FFMPEG_SHA="1df84d04c4322902dba81c290508cdf3d89524d210b9fe03154bea6c4e3bfbb6"
LIB_DISTRO="ubuntu:22.04"   # älteste unterstützte Ubuntu-Version → Bibliotheken laufen auch auf neueren

SRV="$BASIS/jellyfin"; WEB="$BASIS/jellyfin-web"; ARB="$BASIS/deb-build"
JF_VER="$(grep -oP 'AssemblyVersion\("\K[0-9]+\.[0-9]+\.[0-9]+' "$SRV/SharedVersion.cs")"
VERSION="${JF_VER}+tunertags${REV}"
echo ">> Paketversion $VERSION"
rm -rf "$ARB"; mkdir -p "$ARB" "$AUS" "$BASIS/.cache"
WURZEL="$ARB/root"

echo ">> Server (self-contained linux-x64)"
docker run --rm -v "$BASIS":/w -v "$BASIS/.cache/nuget":/root/.nuget -w /w/jellyfin mcr.microsoft.com/dotnet/sdk:10.0 \
  dotnet publish Jellyfin.Server/Jellyfin.Server.csproj -c Release -r linux-x64 --self-contained \
  -p:DebugSymbols=false -p:DebugType=none -o /w/deb-build/server >/dev/null

echo ">> Weboberfläche"
if [ ! -f "$WEB/dist/index.html" ] || [ -n "${WEB_NEU:-}" ]; then
  docker run --rm -v "$WEB":/w -v "$BASIS/.cache/npm":/root/.npm -w /w node:24 sh -c "npm ci --no-audit --no-fund >/dev/null && npm run build:production >/dev/null"
fi

echo ">> FFmpeg $FFMPEG_VER (portable, statisch)"
FF="$BASIS/.cache/jellyfin-ffmpeg_${FFMPEG_VER}_portable_linux64-gpl.tar.xz"
[ -f "$FF" ] || curl -fsSL -o "$FF" "https://github.com/jellyfin/jellyfin-ffmpeg/releases/download/v${FFMPEG_VER}/jellyfin-ffmpeg_${FFMPEG_VER}_portable_linux64-gpl.tar.xz"
echo "$FFMPEG_SHA  $FF" | sha256sum -c --quiet

echo ">> Bibliotheken aus $LIB_DISTRO (fontconfig, ICU, jemalloc, DejaVu-Schrift)"
mkdir -p "$ARB/libs"
docker run --rm -v "$ARB/libs":/aus "$LIB_DISTRO" bash -c '
  set -e; export DEBIAN_FRONTEND=noninteractive
  apt-get update -qq && apt-get install -y -qq --no-install-recommends libfontconfig1 libfreetype6 libicu70 libjemalloc2 libssl3 fonts-dejavu-core >/dev/null
  mkdir -p /aus/lib /aus/fonts
  for l in libfontconfig.so.1 libfreetype.so.6 libpng16.so.16 libexpat.so.1 libbrotlidec.so.1 libbrotlicommon.so.1 \
           libuuid.so.1 libicuuc.so.70 libicui18n.so.70 libicudata.so.70 libjemalloc.so.2; do
    cp -L "$(ldconfig -p | awk -v n="$l" "\$1==n && /x86-64/{print \$NF; exit}")" /aus/lib/
  done
  mkdir -p /aus/lib-ssl; cp -L /usr/lib/x86_64-linux-gnu/libssl.so.3 /usr/lib/x86_64-linux-gnu/libcrypto.so.3 /aus/lib-ssl/
  cp /usr/share/fonts/truetype/dejavu/*.ttf /aus/fonts/
  for d in libfontconfig1 libfreetype6 libicu70 libjemalloc2 libpng16-16 libexpat1 libbrotli1 libssl3 fonts-dejavu-core; do
    mkdir -p /aus/copyright/$d; cp /usr/share/doc/$d/copyright /aus/copyright/$d/ 2>/dev/null || true
  done
  chmod -R a+rX /aus'

echo ">> Paketbaum"
mkdir -p "$WURZEL"/{DEBIAN,usr/lib/jellyfin,usr/share/jellyfin,usr/bin,etc/default,lib/systemd/system,usr/share/doc/jellyfin-tuner-tags}
cp -a "$ARB/server" "$WURZEL/usr/lib/jellyfin/bin"
cp -a "$WEB/dist" "$WURZEL/usr/share/jellyfin/web"
mkdir -p "$WURZEL/usr/lib/jellyfin/ffmpeg"; tar -xJf "$FF" -C "$WURZEL/usr/lib/jellyfin/ffmpeg"
cp -a "$ARB/libs/lib" "$WURZEL/usr/lib/jellyfin/lib"
cp -a "$ARB/libs/lib-ssl" "$WURZEL/usr/lib/jellyfin/lib-ssl"
install -m 755 "$HIER/debian/jellyfin-start" "$WURZEL/usr/lib/jellyfin/jellyfin-start"
mkdir -p "$WURZEL/usr/lib/jellyfin/fonts"; cp -a "$ARB/libs/fonts/." "$WURZEL/usr/lib/jellyfin/fonts/"
cp "$HIER/debian/fonts.conf" "$WURZEL/usr/lib/jellyfin/fonts/fonts.conf"
cp -a "$ARB/libs/copyright" "$WURZEL/usr/share/doc/jellyfin-tuner-tags/bundled-libs"
cp "$SRV/LICENSE" "$WURZEL/usr/share/doc/jellyfin-tuner-tags/copyright"
# Standard-Theme (wie Produktivserver): fertige branding.xml, postinst übernimmt sie nur ohne vorhandene
mkdir -p "$WURZEL/usr/share/jellyfin/branding"
cp "$HIER/debian/branding/theme.css" "$WURZEL/usr/share/jellyfin/branding/theme.css"
python3 - "$HIER/debian/branding/theme.css" > "$WURZEL/usr/share/jellyfin/branding/branding.xml" <<'PY'
import sys
from xml.sax.saxutils import escape
css = open(sys.argv[1], encoding="utf-8").read()
print('<?xml version="1.0" encoding="utf-8"?>')
print('<BrandingOptions xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xmlns:xsd="http://www.w3.org/2001/XMLSchema">')
print('  <LoginDisclaimer />')
print('  <CustomCss>' + escape(css) + '</CustomCss>')
print('  <SplashscreenEnabled>false</SplashscreenEnabled>')
print('</BrandingOptions>')
PY
cp "$HIER/debian/README" "$WURZEL/usr/share/doc/jellyfin-tuner-tags/README"
ln -s /usr/lib/jellyfin/jellyfin-start "$WURZEL/usr/bin/jellyfin"
cp "$HIER/debian/jellyfin.default" "$WURZEL/etc/default/jellyfin"
cp "$HIER/debian/jellyfin.service" "$WURZEL/lib/systemd/system/jellyfin.service"
for s in preinst postinst prerm postrm; do install -m 755 "$HIER/debian/$s" "$WURZEL/DEBIAN/$s"; done
echo "/etc/default/jellyfin" > "$WURZEL/DEBIAN/conffiles"
GROESSE=$(du -sk --exclude=DEBIAN "$WURZEL" | cut -f1)
sed -e "s/@VERSION@/$VERSION/" -e "s/@SIZE@/$GROESSE/" "$HIER/debian/control" > "$WURZEL/DEBIAN/control"
( cd "$WURZEL" && find . -path ./DEBIAN -prune -o -type f -print0 | sort -z | xargs -0 md5sum | sed 's#  \./#  #' > DEBIAN/md5sums )
chmod -R u+rwX,go+rX,go-w "$WURZEL"

DEB="$AUS/jellyfin-tuner-tags_${VERSION}_amd64.deb"
dpkg-deb --root-owner-group -Zxz --build "$WURZEL" "$DEB" >/dev/null
( cd "$AUS" && sha256sum "$(basename "$DEB")" > "$(basename "$DEB").sha256" )
echo ">> fertig: $DEB ($(du -h "$DEB" | cut -f1))"
