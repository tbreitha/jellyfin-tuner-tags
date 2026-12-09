# Jellyfin Tuner-Tags

Eigene Variante von **Jellyfin 12.4** (Server + Weboberfläche) mit Erweiterungen für Live TV,
einer Seitenleiste im Emby-Stil und einigen Fehlerbehebungen. Ausgeliefert als **eigenständiges
Ubuntu-Paket** (Server, Web, FFmpeg und alle Bibliotheken in einem `.deb`) und als **Docker-Image**.
Dazu gibt es die passende **Android-TV-App „Moviefy ATV“** (früher „Jellyfin TT“) für die Bedienung mit der Fernbedienung
und **„Moviefy“** für Handy, Tablet und **Android Auto** (Live TV, eigene M3U-Listen, Pluto TV, YouTube und Mediathek im Auto).

| | |
|---|---|
| Server (dieses Repo) | Zweig `tuner-tags` |
| Weboberfläche | [jellyfin-web-tuner-tags](https://github.com/tbreitha/jellyfin-web-tuner-tags), Zweig `tuner-tags` |
| Android-TV-App „Moviefy ATV“ | Zweig [`android-tv`](https://github.com/tbreitha/jellyfin-tuner-tags/tree/android-tv) |
| Handy/Android-Auto-App „Moviefy“ | Zweig [`android-aa`](https://github.com/tbreitha/jellyfin-tuner-tags/tree/android-aa) – Installation fürs Auto: [ANDROID-AUTO.md](https://github.com/tbreitha/jellyfin-tuner-tags/blob/android-aa/ANDROID-AUTO.md) |
| Pakete | [Releases](https://github.com/tbreitha/jellyfin-tuner-tags/releases) – `.deb`, Docker-Image (`.tar.zst`), `compose.yaml`, TV-App und Handy-/Auto-App (`.apk`) |

## Funktionen

**Live TV**
- **Tuner-Tags:** Jeder Tuner (z. B. M3U-Liste) bekommt Tags wie `IPTV` oder `SAT`, alle Kanäle erben sie.
- **Senderlisten:** In Live TV wählt man einmal die Liste (Tag oder „Alle Sender“), sie wird gemerkt;
  umschalten über den Knopf unten rechts. Gilt für Sendungen, Guide, Kanäle und „Jetzt im TV“.
- **Senderlogos:** Schalter je Tuner „Senderlogos aus den EPG-Daten bevorzugen“ (wie Emby). Standard aus:
  Logos aus der M3U bleiben, EPG-Logos nur für Sender ohne eigenes Logo.
- Senderlogos werden nur ersetzt, wenn sich die Logo-Adresse ändert – hochgeladene Logos bleiben erhalten,
  kein Neuladen aller Logos bei jeder Guide-Aktualisierung.
- Fortschrittsbalken der laufenden Sendung auf den Kanal-Kacheln.
- **Ausweichsender** (Schalter in den Live-TV-Einstellungen, Standard aus): Lässt sich ein Sender nicht öffnen
  oder bricht die Wiedergabe ab, wird automatisch derselbe Sender einer anderen Liste genommen (z. B. IPTV → SAT),
  Zuordnung über den Sendernamen.
- **Multiview:** mehrere Sender gleichzeitig, je Bild eine eigene Senderliste (pro Liste ist nur ein Stream möglich),
  Ton auf dem angeklickten Bild, Doppelklick = Vollbild, Senderauswahl mit Logos und laufender Sendung.
- Multiview und Senderlisten-Auswahl in der Seitenleiste (und im Wisch-Menü).
- **Im Player (Browser, Handy, Tablet):** Infoleiste wie beim Sat-Receiver nach jedem Umschalten (Logo, jetzt/danach,
  Liste, Uhrzeit), Senderleiste links (Knopf in der Steuerleiste), **Wischen hoch/runter** schaltet den Sender,
  Bild auf/ab bzw. Kanal +/−, Zifferneingabe der Sendernummer, **0** bzw. Knopf = letzter Sender.
- **Senderlisten pro Benutzer:** Der Admin legt im Benutzerprofil fest, welche Listen ein Benutzer sieht
  (z. B. Kinderprofil nur mit einer Liste). Nur Admins können das ändern.
- Die Listen-Auswahl zeigt nur Tags der Tuner (nicht Jellyfins automatische Tags wie „Kids“).

**Oberfläche**
- Seitenleiste wie bei Emby: ein-/ausklappbar, Reihenfolge per Drag & Drop (wird pro Benutzer gespeichert).
- Wischgeste zum Öffnen des Menüs auch mit Android-Gestensteuerung (Start bis 110 px vom Rand).
- Zuletzt gewählte Ansicht je Bibliothek wird gemerkt (z. B. Live TV → Kanäle).
- Benutzereinstellungen gehen zwischen mehreren Geräten nicht mehr verloren.
- Standard-Theme wird bei der Erstinstallation eingetragen (nur wenn noch kein eigenes Branding existiert).

**Musik: Playlist-Werkstatt** (nach dem Add-on von Chello, MIT)
- Eigene Seite „Playlist-Werkstatt“ in der Seitenleiste, Knopf **„Neue Playlist“** bei Musik/Playlists und
  **„Playlist bearbeiten“** in einer geöffneten Musik-Playlist.
- Suche beim Tippen über Künstler, Alben (mit Cover) und Titel; ein Tipp fügt einen Titel, ein ganzes Album oder alle
  Titel eines Künstlers hinzu; Sortieren per Ziehen, Mischen, Gesamtdauer; vorhandene Listen öffnen, umbenennen, löschen.
- **Import** von M3U/M3U8, CSV (z. B. Spotify-Export) oder Text „Künstler – Titel“, Abgleich mit der eigenen Bibliothek.
- **Automatische Playlists** nach Regeln (Künstler, Alben, „Album enthält …“, Genres, Jahre, Favoriten, Sortierung, Anzahl),
  neu befüllt durch die geplante Aufgabe „Automatische Playlists aktualisieren“ (Standard alle 6 Stunden).
- Läuft komplett im Server mit den Rechten des jeweiligen Benutzers – kein Zusatzdienst, kein API-Schlüssel.

## Installation (Ubuntu)

Voraussetzung: Ubuntu 22.04 oder neuer, amd64. Keine weiteren Paketquellen nötig.

```sh
# Paket aus den Releases laden, z. B. tunertags28
sudo dpkg -i jellyfin-tuner-tags_12.4.0+tunertags28_amd64.deb
```

- Weboberfläche: `http://<server>:8096`
- Dienst: `systemctl status jellyfin`
- Daten: `/var/lib/jellyfin`, Einstellungen: `/etc/jellyfin`, Logs: `/var/log/jellyfin`, Cache: `/var/cache/jellyfin`
- Ersetzt die offiziellen Pakete `jellyfin`, `jellyfin-server` und `jellyfin-web`; vorhandene Daten und Einstellungen
  werden weiterverwendet.

**Aktualisieren:** neues `.deb` genauso mit `sudo dpkg -i …` installieren.
**Entfernen:** `sudo apt remove jellyfin-tuner-tags` (Daten bleiben) bzw. `sudo apt purge jellyfin-tuner-tags`.
**Zurück zum offiziellen Jellyfin:** offizielles Paket installieren – es ersetzt dieses Paket, die Daten bleiben.

Prüfsumme: `sha256sum -c jellyfin-tuner-tags_12.4.0+tunertags28_amd64.deb.sha256`

## Installation (Docker)

```sh
# Image laden (aus den Releases)
zstd -dc jellyfin-tuner-tags-docker_12.4.0-tunertags28_amd64.tar.zst | docker load

# compose.yaml aus den Releases bzw. packaging/tuner-tags-docker/ – Medienpfad anpassen
docker compose up -d
```

- Ordner im Container: `/config` (Datenbank, Einstellungen, Logs), `/cache`, `/media` – gleiche Aufteilung wie im
  offiziellen Image, vorhandene Ordner können weiterverwendet werden.
- Als normaler Benutzer: `user: "1000:1000"` in der `compose.yaml`.
- Hardware-Transkodierung (Intel/AMD): `/dev/dri` durchreichen und die GID der Gruppe `render` per `group_add`.
- Details: [packaging/tuner-tags-docker/README.md](packaging/tuner-tags-docker/README.md)

## Android-TV-App „Moviefy ATV“

![Obere Leiste von Moviefy ATV](docs/screenshots/moviefy-atv-leiste.png)

![Pluto TV in Moviefy ATV: Kategorien und Sender mit Programm](docs/screenshots/moviefy-atv-pluto.png)

Basiert auf [Jellyfin for Android TV](https://github.com/jellyfin/jellyfin-androidtv) 0.20.1 und nutzt die
Erweiterungen dieses Servers. **Eine App für alle Geräte:** auf dem Fernseher die TV-Oberfläche, auf Handy und Tablet
(Touch) die Weboberfläche des Servers im Vollbild – beim ersten Start wird nach der Serveradresse gefragt. Wird **neben** der offiziellen App installiert (eigene App-Kennung `de.koweco.jellyfin.tv`).

- **Live TV öffnet die Kanalansicht:** Senderlogos im 5:3-Format, laufende Sendung mit Uhrzeit und Fortschritt;
  nach dem Schauen steht der Fokus wieder auf dem zuletzt gesehenen Sender.
- **Senderleiste beim Fernsehen:** Zurück blendet links eine halbtransparente Senderliste ein (Logo, laufende und
  nächste Sendung); ▲▼ wählen, OK schaltet um, zweimal Zurück führt zur Kanalansicht.
- **Kanal +/−** schaltet in der gewählten Liste weiter (bei offener Senderleiste: seitenweise blättern),
  **0** springt zum zuletzt gesehenen Sender (hin und her), **Zifferntasten** wählen die Sendernummer.
- **Infoleiste wie beim Sat-Receiver:** nach jedem Umschalten unten mittig Logo, Nummer und Name, laufende Sendung
  mit Fortschritt, nächste Sendung mit Startzeit, gewählte Liste und Uhrzeit.
- **Senderliste wählen** (Tuner-Tags, z. B. IPTV/SAT) – Kanäle, Guide und Übersicht zeigen nur diese Liste.
- **Multiview** in der oberen Leiste: zwei Sender nebeneinander, ◀ ▶ wechselt Bild und Ton, OK öffnet die
  Senderauswahl mit Logo und EPG.
- **Ausweichsender** über den Server (Schalter in den Live-TV-Einstellungen des Servers).
- **Pluto TV** in der oberen Leiste: Kategorien und Sender mit Logo und Programm, direkt von Pluto (ohne Server).
- **Timeshift, Aufnahme aus dem EPG und Erinnerungen** für Live TV; **Update-Funktion** über die Releases.

**Installation:** `jellyfin-tt-tv_<version>.apk` aus den Releases auf den Fernseher bringen (USB-Stick mit Dateimanager,
„Downloader“-App oder `adb install jellyfin-tt-tv_<version>.apk`) und installieren; „Unbekannte Quellen“ muss für die
installierende App erlaubt sein. Bauen: Zweig `android-tv`, `REV=<n> packaging-tt/baue-apk.sh` (JDK 21, Android-SDK,
eigener Signierschlüssel).

## Handy- und Android-Auto-App „Moviefy“

Basiert auf [Jellyfin for Android](https://github.com/jellyfin/jellyfin-android) und bringt Live TV, eigene
M3U-Listen, Pluto TV, YouTube und die Mediathek ins Auto – mit großen Kacheln und Knöpfen für die Bedienung am
Autodisplay, Sprachbefehlen („Hey Google, spiele ZDF auf Moviefy“) und automatischem Neuverbinden im Funkloch.
Video während der Fahrt nur für Mitfahrer (§ 23 Abs. 1a StVO).

| | |
|---|---|
| ![Übersicht](docs/screenshots/moviefy-auto-uebersicht.png) | ![Live TV](docs/screenshots/moviefy-auto-live-tv.png) |
| Übersicht | Live TV mit Programm |
| ![Pluto TV – Kategorien](docs/screenshots/moviefy-auto-pluto-kategorien.png) | ![Pluto TV – alle Sender](docs/screenshots/moviefy-auto-pluto-sender.png) |
| Pluto TV – Kategorien | Pluto TV – alle Sender mit Programm |
| ![TV-Listen](docs/screenshots/moviefy-auto-tv-listen.png) | |
| Eigene TV-Listen (M3U) | |

**Installation fürs Auto:** mit KingInstaller über Shizuku-Next, sonst erscheint die App nur mit AAWireless im
Entwicklermodus – Anleitung: [ANDROID-AUTO.md](https://github.com/tbreitha/jellyfin-tuner-tags/blob/android-aa/ANDROID-AUTO.md).
Auf Geräten ohne KingInstaller (z. B. Tablet) wird ganz normal installiert.

Screenshots aus der Android-Auto-Testumgebung (Desktop Head Unit) bzw. vom Fernseher; Pluto TV ist eine Marke der
Paramount Global, Moviefy ist kein offizieller Jellyfin- oder Pluto-TV-Client.

## Selbst bauen

Server- und Web-Repo nebeneinander auschecken (Zweig `tuner-tags`):

```sh
git clone -b tuner-tags https://github.com/tbreitha/jellyfin-tuner-tags.git jellyfin
git clone -b tuner-tags https://github.com/tbreitha/jellyfin-web-tuner-tags.git jellyfin-web
REV=10 WEB_NEU=1 ABLAGE=- jellyfin/packaging/tuner-tags-deb/baue-deb.sh .
```

Benötigt: .NET SDK 10, Node.js ≥ 24, python3, curl, gpgv, dpkg-deb; kein Docker und kein root.
Das Docker-Image wird automatisch mitgebaut, wenn Docker verfügbar ist (`DOCKER=0` schaltet das ab).
Installationstests in Ubuntu-Containern: `packaging/tuner-tags-deb/test/teste-deb.sh <paket.deb>`.

## Grundlage und Lizenz

Basiert auf [Jellyfin](https://github.com/jellyfin/jellyfin) und [jellyfin-web](https://github.com/jellyfin/jellyfin-web)
(Version 12.4) – vielen Dank an das Jellyfin-Team. Dies ist keine offizielle Jellyfin-Version; Fehler bitte hier melden,
nicht beim Jellyfin-Projekt.

Lizenz: GPL-2.0 wie das Original, siehe [LICENSE](LICENSE).
