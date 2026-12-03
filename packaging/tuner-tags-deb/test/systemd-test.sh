set -e
echo "===== systemd (Ubuntu 24.04)"
dpkg -i /deb/*.deb >/tmp/i.log 2>&1; grep -E "Standard-Theme|installiert" /tmp/i.log
for i in $(seq 1 40); do curl -sf localhost:8096/System/Info/Public >/dev/null && break; sleep 2; done
echo "-- Dienst: $(systemctl is-enabled jellyfin) / $(systemctl is-active jellyfin)"
THEMA=""
for i in $(seq 1 30); do   # der Server liefert in den ersten Sekunden noch eine Startseite statt JSON
  THEMA=$(curl -s localhost:8096/Branding/Configuration | python3 -c 'import json,sys;c=json.loads(sys.stdin.read().lstrip("\ufeff"))["CustomCss"];print(len(c),"Zeichen", "identisch" if c.strip()==open("/usr/share/jellyfin/branding/theme.css").read().strip() else "ANDERS")' 2>/dev/null) && break
  sleep 2
done
echo "-- Theme: ${THEMA:-keine Antwort}"
P=$(systemctl show -p MainPID --value jellyfin); echo "-- Bibliotheken: $(grep -oE '/[^ ]*(libssl|jemalloc|libicuuc|libfontconfig)[^ ]*' /proc/$P/maps | sort -u | tr '\n' ' ')"
systemctl restart jellyfin; sleep 15; echo "-- nach Neustart: $(systemctl is-active jellyfin)"
dpkg -i /deb/*.deb >/dev/null 2>&1; sleep 20; echo "-- nach erneuter Installation: $(systemctl is-active jellyfin)"
dpkg -P jellyfin-tuner-tags >/dev/null 2>&1; echo "-- nach purge: $(ls -d /var/lib/jellyfin /etc/jellyfin 2>/dev/null | wc -l) Datenordner, Benutzer $(id jellyfin >/dev/null 2>&1 && echo vorhanden || echo entfernt)"
