#!/bin/bash
# Installationstests für das .deb mit Docker (Standard: auf diesem Rechner, sonst per SSH auf einem Docker-Host):
#  1) dpkg -i auf nackten Ubuntu-Images 22.04 / 24.04 / rolling – Server, Web, FFmpeg, Deinstallation
#  2) echtes systemd (24.04): Dienst aktiv, Standard-Theme, Neustart, Aktualisierung, purge
# Danach werden die Test-Images wieder gelöscht.
# Aufruf: test/teste-deb.sh <paket.deb> [lokal|ssh-ziel]
set -euo pipefail
DEB="$(readlink -f "$1")"; ZIEL="${2:-lokal}"; HIER="$(cd "$(dirname "$0")" && pwd)"
if [ "$ZIEL" = lokal ]; then
  R="$(mktemp -d "${TMPDIR:-/tmp}/deb-tests.XXXXXX")"
  mkdir -p "$R/deb"; cp "$DEB" "$R/deb/"; cp "$HIER/im-container.sh" "$HIER/systemd-test.sh" "$R/"
  auf_host() { bash -s; }
else
  R=/opt/deb-tests
  ssh "$ZIEL" "rm -r $R 2>/dev/null; mkdir -p $R/deb"
  scp -q "$DEB" "$ZIEL:$R/deb/"; scp -q "$HIER/im-container.sh" "$HIER/systemd-test.sh" "$ZIEL:$R/"
  auf_host() { ssh "$ZIEL" bash -s; }
fi
auf_host <<SKRIPT
set -e; cd $R
for img in ubuntu:22.04 ubuntu:24.04 ubuntu:rolling; do
  docker run --rm -v $R/deb:/deb:ro -v $R/im-container.sh:/t.sh:ro \$img bash /t.sh 2>&1 | grep -vE "Pulling|Digest|Status: Down|Verifying|Download complete|Pull complete|Already exists|debconf"
done
if ! docker image inspect jf-systemd-test >/dev/null 2>&1; then
  mkdir -p sd && printf 'FROM ubuntu:24.04\nRUN apt-get update -qq && apt-get install -y -qq systemd systemd-sysv curl python3 >/dev/null && rm -rf /var/lib/apt/lists/*\nSTOPSIGNAL SIGRTMIN+3\nCMD ["/sbin/init"]\n' > sd/Dockerfile
  docker build -q -t jf-systemd-test sd >/dev/null
fi
docker rm -f jf-sd >/dev/null 2>&1 || true
docker run -d --name jf-sd --privileged --cgroupns=host -v /sys/fs/cgroup:/sys/fs/cgroup:rw -v $R/deb:/deb:ro -v $R/systemd-test.sh:/s.sh:ro --tmpfs /run --tmpfs /run/lock jf-systemd-test >/dev/null
sleep 6; docker exec jf-sd bash /s.sh; docker rm -f jf-sd >/dev/null
cd /; rm -r $R
# Docker-Host sauber hinterlassen: nur die Test-Images entfernen (andere Dienste bleiben unberührt)
docker rmi jf-systemd-test ubuntu:22.04 ubuntu:24.04 ubuntu:rolling >/dev/null 2>&1 || true
docker builder prune -f >/dev/null 2>&1 || true
SKRIPT
