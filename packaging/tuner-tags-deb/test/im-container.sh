set -e
export DEBIAN_FRONTEND=noninteractive
. /etc/os-release; echo "===== $PRETTY_NAME"
echo "-- dpkg -i auf nacktem Container-Image (ohne Netz-Nachinstallation):"
dpkg -i /deb/*.deb >/tmp/d1.log 2>&1 && echo "   OK" || { echo "   fehlt:"; grep -E "hängt ab von|depends on" /tmp/d1.log | sed 's/^/   /'; }
dpkg -s jellyfin-tuner-tags | grep -E "^Status"
id jellyfin; ls -ld /var/lib/jellyfin /etc/jellyfin
su -s /bin/sh jellyfin -c "set -a; . /etc/default/jellyfin; set +a; cd /var/lib/jellyfin && /usr/bin/jellyfin \$JELLYFIN_WEB_OPT \$JELLYFIN_FFMPEG_OPT --datadir \$JELLYFIN_DATA_DIR --configdir \$JELLYFIN_CONFIG_DIR --logdir \$JELLYFIN_LOG_DIR --cachedir \$JELLYFIN_CACHE_DIR" >/tmp/jf.log 2>&1 &
echo "-- libssl im System: $(ls /usr/lib/x86_64-linux-gnu/libssl.so.3 2>/dev/null || echo keine → mitgelieferte)"
apt-get update -qq >/dev/null 2>&1; apt-get install -y -qq --no-install-recommends curl >/dev/null 2>&1 || true
for i in $(seq 1 40); do curl -sf localhost:8096/System/Info/Public >/dev/null && break; sleep 2; done
echo "-- Server: $(curl -s localhost:8096/System/Info/Public | head -c 160)"
echo "-- Web: HTTP $(curl -s -o /dev/null -w %{http_code} localhost:8096/web/index.html)"
grep -E "FFmpeg: |FTL|SkiaSharp|libSkia|ICU|Startup complete|EncoderAppPath" /tmp/jf.log | cut -c1-170 | head -6
echo "-- ffmpeg: $(/usr/lib/jellyfin/ffmpeg/ffmpeg -version | head -1 | cut -c1-60)"
echo "-- Tags-Endpunkt vorhanden: HTTP $(curl -s -o /dev/null -w %{http_code} localhost:8096/LiveTv/ChannelTags) (401 = existiert, braucht Anmeldung)"
echo "-- Entfernen (dpkg -r):"; dpkg -r jellyfin-tuner-tags >/dev/null 2>&1 && echo "   OK, Daten noch da: $(ls /var/lib/jellyfin | head -3 | tr '\n' ' ')"
