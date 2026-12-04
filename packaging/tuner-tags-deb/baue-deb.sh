#!/bin/bash
# Baut ein eigenständiges Ubuntu-Paket „jellyfin-tuner-tags“ (Server + Web + FFmpeg + Bibliotheken).
# Ohne Docker und ohne Root: braucht nur dotnet (SDK 10), node/npm (>= 24), python3, curl, gpgv, dpkg-deb.
# Quellen nebeneinander:
#   <basis>/jellyfin        (dieses Repo, Zweig tuner-tags)
#   <basis>/jellyfin-web    (Zweig tuner-tags)
# Aufruf: packaging/tuner-tags-deb/baue-deb.sh [basis]
#   Umgebung: REV=<n> Paketrevision (Standard 1), WEB_NEU=1 Weboberfläche neu bauen,
#             ARBEIT=<ordner> für Zwischenstände/Cache/Ausgabe (Standard: <basis>/..)
#             ABLAGE=<ordner> zusätzliche Ablage des fertigen Pakets (Standard: /mnt/data/Software/jellyfin-tuner-tags,
#                    falls vorhanden; ABLAGE=- schaltet ab). Vorhandene Dateien werden nie überschrieben.
#             DOCKER=0 kein Docker-Image bauen (Standard: bauen, wenn Docker nutzbar ist –
#                    ../tuner-tags-docker/baue-image.sh, Image-Datei landet ebenfalls in ABLAGE)
# Ergebnis: $ARBEIT/deb-out/jellyfin-tuner-tags_<version>_amd64.deb  →  Installation: dpkg -i <datei>
set -euo pipefail
HIER="$(cd "$(dirname "$0")" && pwd)"
BASIS="${1:-$(cd "$HIER/../../.." && pwd)}"
ARBEIT="${ARBEIT:-$(cd "$BASIS/.." && pwd)}"
REV="${REV:-1}"
FFMPEG_VER="8.1.3-2"
FFMPEG_SHA="1df84d04c4322902dba81c290508cdf3d89524d210b9fe03154bea6c4e3bfbb6"
# libva für das portable FFmpeg (braucht >= 2.22, z. B. vaMapBuffer2; Ubuntu 24.04 hat 2.20 -> VAAPI brach ab).
# Aus dem offiziellen jellyfin-ffmpeg8-Paket für jammy (glibc 2.34), Prüfsumme aus der signierten Jellyfin-Paketquelle.
LIBVA_DEB="jellyfin-ffmpeg8_8.1.3-2-jammy_amd64.deb"
LIBVA_SHA="48ed3742040dda6ec1d0189a049366a851d4f9ea979a3b02b1ee0ef1758329c6"
LIB_SUITE="jammy"   # Ubuntu 22.04 = älteste unterstützte Version → Bibliotheken laufen auch auf neueren
LIB_PAKETE="libfontconfig1 libfreetype6 libpng16-16 libexpat1 libbrotli1 libuuid1 libicu70 libjemalloc2 libssl3 fonts-dejavu-core"

SRV="$BASIS/jellyfin"; WEB="$BASIS/jellyfin-web"
BAU="$ARBEIT/deb-build"; CACHE="$ARBEIT/cache"; AUS="$ARBEIT/deb-out"
JF_VER="$(grep -oP 'AssemblyVersion\("\K[0-9]+\.[0-9]+\.[0-9]+' "$SRV/SharedVersion.cs")"
VERSION="${JF_VER}+tunertags${REV}"
echo ">> Paketversion $VERSION"
ABLAGE="${ABLAGE:-/mnt/data/Software/jellyfin-tuner-tags}"
[ "$ABLAGE" = - ] || [ -d "$ABLAGE" ] || ABLAGE=-
if [ "$ABLAGE" != - ] && [ -e "$ABLAGE/jellyfin-tuner-tags_${VERSION}_amd64.deb" ]; then
  echo "Revision $REV liegt schon in $ABLAGE – bitte REV erhöhen (nichts wird überschrieben)."; exit 1
fi
for w in dotnet node npm python3 curl gpgv dpkg-deb xz; do command -v $w >/dev/null || { echo "fehlt: $w"; exit 1; }; done
rm -rf "$BAU"; mkdir -p "$BAU" "$AUS" "$CACHE/debs"
WURZEL="$BAU/root"

echo ">> Server (self-contained linux-x64)"
( cd "$SRV" && dotnet publish Jellyfin.Server/Jellyfin.Server.csproj -c Release -r linux-x64 --self-contained \
    -p:DebugSymbols=false -p:DebugType=none -o "$BAU/server" >"$BAU/server.log" 2>&1 ) \
  || { tail -30 "$BAU/server.log"; exit 1; }

echo ">> Weboberfläche"
if [ ! -f "$WEB/dist/index.html" ] || [ -n "${WEB_NEU:-}" ]; then
  ( cd "$WEB" && npm ci --no-audit --no-fund >"$BAU/web.log" 2>&1 && npm run build:production >>"$BAU/web.log" 2>&1 ) \
    || { tail -30 "$BAU/web.log"; exit 1; }
fi

echo ">> FFmpeg $FFMPEG_VER (portable, statisch)"
FF="$CACHE/jellyfin-ffmpeg_${FFMPEG_VER}_portable_linux64-gpl.tar.xz"
[ -f "$FF" ] || curl -fsSL -o "$FF" "https://github.com/jellyfin/jellyfin-ffmpeg/releases/download/v${FFMPEG_VER}/jellyfin-ffmpeg_${FFMPEG_VER}_portable_linux64-gpl.tar.xz"
echo "$FFMPEG_SHA  $FF" | sha256sum -c --quiet

echo ">> libva aus $LIBVA_DEB"
LV="$CACHE/$LIBVA_DEB"
[ -f "$LV" ] || curl -fsSL -o "$LV" "https://repo.jellyfin.org/ubuntu/pool/main/j/jellyfin-ffmpeg/$LIBVA_DEB"
echo "$LIBVA_SHA  $LV" | sha256sum -c --quiet

echo ">> Bibliotheken aus Ubuntu $LIB_SUITE (Signatur + SHA256 geprüft)"
python3 "$HIER/ubuntu-debs.py" "$LIB_SUITE" "$CACHE/debs" $LIB_PAKETE > "$BAU/debs.txt"
mkdir -p "$BAU/x"
while read -r paket datei; do
  mkdir -p "$BAU/x/$paket"; dpkg-deb -x "$datei" "$BAU/x/$paket"
done < "$BAU/debs.txt"
mkdir -p "$BAU/libs/lib" "$BAU/libs/lib-ssl" "$BAU/libs/fonts" "$BAU/libs/copyright"
finde() { find "$BAU/x" -path "*/x86_64-linux-gnu/$1*" \( -type f -o -type l \) | sort | head -1; }
for l in libfontconfig.so.1 libfreetype.so.6 libpng16.so.16 libexpat.so.1 libbrotlidec.so.1 libbrotlicommon.so.1 \
         libuuid.so.1 libicuuc.so.70 libicui18n.so.70 libicudata.so.70 libjemalloc.so.2; do
  q="$(finde "$l")"; [ -n "$q" ] || { echo "Bibliothek fehlt: $l"; exit 1; }
  cp -L "$q" "$BAU/libs/lib/$l"
done
for l in libssl.so.3 libcrypto.so.3; do q="$(finde "$l")"; cp -L "$q" "$BAU/libs/lib-ssl/$l"; done
mkdir -p "$BAU/x/libva" && dpkg-deb -x "$LV" "$BAU/x/libva"
for l in libva.so.2 libva-drm.so.2; do
  cp -L "$BAU/x/libva/usr/lib/jellyfin-ffmpeg/lib/$l" "$BAU/libs/lib/$l" || { echo "libva fehlt: $l"; exit 1; }
done
mkdir -p "$BAU/libs/copyright/libva" && cp "$BAU/x/libva/usr/share/doc/jellyfin-ffmpeg8/copyright" "$BAU/libs/copyright/libva/" 2>/dev/null || true
cp "$BAU"/x/fonts-dejavu-core/usr/share/fonts/truetype/dejavu/*.ttf "$BAU/libs/fonts/"
for p in $LIB_PAKETE; do
  mkdir -p "$BAU/libs/copyright/$p"; cp "$BAU/x/$p/usr/share/doc/$p/copyright" "$BAU/libs/copyright/$p/" 2>/dev/null || true
done
cp "$BAU/debs.txt" "$BAU/libs/copyright/PAKETVERSIONEN.txt"; sed -i "s#$CACHE/debs/##" "$BAU/libs/copyright/PAKETVERSIONEN.txt"

echo ">> Paketbaum"
mkdir -p "$WURZEL"/{DEBIAN,usr/lib/jellyfin,usr/share/jellyfin,usr/bin,etc/default,lib/systemd/system,usr/share/doc/jellyfin-tuner-tags}
cp -a "$BAU/server" "$WURZEL/usr/lib/jellyfin/bin"
cp -a "$WEB/dist" "$WURZEL/usr/share/jellyfin/web"
mkdir -p "$WURZEL/usr/lib/jellyfin/ffmpeg"; tar -xJf "$FF" -C "$WURZEL/usr/lib/jellyfin/ffmpeg"
cp -a "$BAU/libs/lib" "$WURZEL/usr/lib/jellyfin/lib"
cp -a "$BAU/libs/lib-ssl" "$WURZEL/usr/lib/jellyfin/lib-ssl"
install -m 755 "$HIER/debian/jellyfin-start" "$WURZEL/usr/lib/jellyfin/jellyfin-start"
mkdir -p "$WURZEL/usr/lib/jellyfin/fonts"; cp -a "$BAU/libs/fonts/." "$WURZEL/usr/lib/jellyfin/fonts/"
cp "$HIER/debian/fonts.conf" "$WURZEL/usr/lib/jellyfin/fonts/fonts.conf"
cp -a "$BAU/libs/copyright" "$WURZEL/usr/share/doc/jellyfin-tuner-tags/bundled-libs"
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
if [ "$ABLAGE" != - ]; then
  cp -n "$DEB" "$DEB.sha256" "$ABLAGE/" && ( cd "$ABLAGE" && sha256sum -c --quiet "$(basename "$DEB").sha256" ) \
    && echo ">> abgelegt: $ABLAGE/$(basename "$DEB")"
fi

# Docker-Image aus demselben Paket (gleicher Stand wie das .deb)
if [ "${DOCKER:-1}" != 0 ]; then
  if docker info >/dev/null 2>&1; then
    if ! ABLAGE="$ABLAGE" "$HIER/../tuner-tags-docker/baue-image.sh" "$DEB" >"$BAU/docker.log" 2>&1; then
      tail -20 "$BAU/docker.log"; echo "Docker-Image fehlgeschlagen (Log: $BAU/docker.log)"; exit 1
    fi
    grep '^>>' "$BAU/docker.log"
  else
    echo ">> Docker nicht nutzbar – kein Image gebaut (DOCKER=0 blendet diesen Hinweis aus)"
  fi
fi
