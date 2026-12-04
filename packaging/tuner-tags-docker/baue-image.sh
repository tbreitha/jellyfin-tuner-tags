#!/bin/bash
# Baut das Docker-Image jellyfin-tuner-tags aus dem fertigen .deb und speichert es optional als Datei.
# Aufruf: packaging/tuner-tags-docker/baue-image.sh <paket.deb>
#   Umgebung: ABLAGE=<ordner> Image zusätzlich als .tar.zst ablegen (Standard: /mnt/data/Software/jellyfin-tuner-tags,
#             falls vorhanden; ABLAGE=- schaltet ab). Vorhandene Dateien werden nie überschrieben.
# Laden auf einem anderen Rechner: zstd -dc <datei>.tar.zst | docker load
set -euo pipefail
DEB="$(readlink -f "${1:?Aufruf: baue-image.sh <paket.deb>}")"
HIER="$(cd "$(dirname "$0")" && pwd)"
VERSION="$(dpkg-deb -f "$DEB" Version)"; TAG="${VERSION/+/-}"
ABLAGE="${ABLAGE:-/mnt/data/Software/jellyfin-tuner-tags}"
[ "$ABLAGE" = - ] || [ -d "$ABLAGE" ] || ABLAGE=-
DATEI="jellyfin-tuner-tags-docker_${TAG}_amd64.tar.zst"
if [ "$ABLAGE" != - ] && [ -e "$ABLAGE/$DATEI" ]; then echo "$DATEI liegt schon in $ABLAGE – nichts überschrieben."; exit 1; fi
K="$(mktemp -d)"; trap 'rm -r "$K"' EXIT
cp "$HIER/Dockerfile" "$HIER/entrypoint.sh" "$K/"; cp "$DEB" "$K/jellyfin.deb"
echo ">> Image jellyfin-tuner-tags:$TAG"
docker build --pull -t "jellyfin-tuner-tags:$TAG" -t jellyfin-tuner-tags:latest \
  --build-arg DEB=jellyfin.deb --build-arg VERSION="$VERSION" "$K"
if [ "$ABLAGE" != - ]; then
  echo ">> speichern: $ABLAGE/$DATEI"
  docker save "jellyfin-tuner-tags:$TAG" jellyfin-tuner-tags:latest | zstd -T0 -10 -q > "$K/$DATEI"
  (cd "$K" && sha256sum "$DATEI" > "$DATEI.sha256")
  cp -n "$K/$DATEI" "$K/$DATEI.sha256" "$ABLAGE/"
fi
echo ">> fertig: jellyfin-tuner-tags:$TAG"
