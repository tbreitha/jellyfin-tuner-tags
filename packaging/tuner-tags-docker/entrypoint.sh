#!/bin/sh
# Startet Jellyfin im Container. Läuft als der Benutzer, den compose mit "user:" vorgibt (Standard root).
set -e
mkdir -p "$JELLYFIN_CONFIG_DIR" "$JELLYFIN_LOG_DIR" "$JELLYFIN_CACHE_DIR"
# Standard-Theme nur beim ersten Start eintragen (eine vorhandene Branding-Einstellung bleibt unberührt)
if [ ! -e "$JELLYFIN_CONFIG_DIR/branding.xml" ] && [ -f /usr/share/jellyfin/branding/branding.xml ]; then
  cp /usr/share/jellyfin/branding/branding.xml "$JELLYFIN_CONFIG_DIR/branding.xml"
  echo "Standard-Theme eingetragen (änderbar unter Dashboard → Branding)"
fi
exec /usr/lib/jellyfin/jellyfin-start \
  --datadir "$JELLYFIN_DATA_DIR" --configdir "$JELLYFIN_CONFIG_DIR" --logdir "$JELLYFIN_LOG_DIR" \
  --cachedir "$JELLYFIN_CACHE_DIR" --webdir "$JELLYFIN_WEB_DIR" --ffmpeg "$JELLYFIN_FFMPEG" "$@"
