# Jellyfin mit Tuner-Tags als Container – aus dem fertigen .deb (Server + Web + FFmpeg + Bibliotheken).
# Bauen: ./baue-image.sh <paket.deb>   (oder: docker build --build-arg DEB=<datei im Kontext> .)
FROM ubuntu:24.04

ARG DEB
ARG VERSION=unbekannt
LABEL org.opencontainers.image.title="jellyfin-tuner-tags" \
      org.opencontainers.image.description="Jellyfin 12.4 mit Tuner-Tags, Seitenleiste und Fixes" \
      org.opencontainers.image.version="${VERSION}" \
      org.opencontainers.image.source="https://github.com/tbreitha/jellyfin-tuner-tags"

ENV DEBIAN_FRONTEND=noninteractive \
    JELLYFIN_DATA_DIR=/config \
    JELLYFIN_CONFIG_DIR=/config/config \
    JELLYFIN_LOG_DIR=/config/log \
    JELLYFIN_CACHE_DIR=/cache \
    JELLYFIN_WEB_DIR=/usr/share/jellyfin/web \
    JELLYFIN_FFMPEG=/usr/lib/jellyfin/ffmpeg/ffmpeg \
    LIBVA_DRIVERS_PATH=/usr/lib/x86_64-linux-gnu/dri \
    TZ=Europe/Berlin

COPY ${DEB} /tmp/jellyfin.deb
# VA-API-Treiber (Intel/AMD) für Hardware-Transkodierung; tzdata/ca-certificates für Zeit und HTTPS
RUN apt-get update \
 && apt-get install -y --no-install-recommends ca-certificates curl tzdata libssl3t64 \
        mesa-va-drivers intel-media-va-driver \
 && DISABLE_JELLYFIN_AUTOSTART=1 apt-get install -y --no-install-recommends /tmp/jellyfin.deb \
 && rm -f /tmp/jellyfin.deb && apt-get clean && rm -rf /var/lib/apt/lists/* \
 && mkdir -p /config /cache /media && chmod 0777 /config /cache

COPY --chmod=0755 entrypoint.sh /usr/local/bin/entrypoint.sh
EXPOSE 8096/tcp 7359/udp
VOLUME ["/config", "/cache"]
HEALTHCHECK --interval=30s --timeout=10s --start-period=90s --retries=3 \
    CMD curl -fsS http://localhost:8096/health || exit 1
ENTRYPOINT ["/usr/local/bin/entrypoint.sh"]
