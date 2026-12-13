# Jellyfin Tuner-Tags – Jellyfin 12.4 Server for Live TV

Customized **Jellyfin 12.4 media server** (server + web client) focused on **live TV**: tuner tags and channel lists,
fallback channels, multiview, an Emby-style sidebar, a playlist workshop and bug fixes. Shipped as a self-contained
**Ubuntu `.deb`** package and as a **Docker** image.

![Jellyfin Tuner-Tags – Jellyfin 12.4 for live TV: tuner tags, channel lists, fallback channels, multiview](docs/social-preview.png)

## Apps

The Android apps now live in their own repositories:

| App | Repository |
|---|---|
| **Watchify ATV** – standalone IPTV player (M3U + EPG) and Jellyfin client for **Android TV, Google TV and Fire TV** | [tbreitha/watchify-atv](https://github.com/tbreitha/watchify-atv) |
| **Watchify** – IPTV, live TV and Jellyfin for **Android Auto**, phones and tablets | [tbreitha/watchify-aa](https://github.com/tbreitha/watchify-aa) |

Both apps work with any Jellyfin server and even without one; with this server they additionally get channel lists by
tuner tag and fallback channels.

## Source code / Quellcode

Jellyfin consists of two projects, so this fork has two repositories – the packages in the
[Releases](https://github.com/tbreitha/jellyfin-tuner-tags/releases) are built from both (same state):

| Part | Repository |
|---|---|
| Server (C#/.NET), packaging (`.deb`, Docker), releases | this repository, branch `tuner-tags` |
| Web client (JavaScript/React) | [tbreitha/jellyfin-web-tuner-tags](https://github.com/tbreitha/jellyfin-web-tuner-tags), branch `tuner-tags` |

Jellyfin besteht aus zwei Projekten, deshalb hat diese Variante zwei Repos: Server und Paketbau hier, die
Weboberfläche in [jellyfin-web-tuner-tags](https://github.com/tbreitha/jellyfin-web-tuner-tags). Beide stehen unter
der GPL-2.0; die Pakete in den Releases werden aus dem jeweils aktuellen Stand beider Repos gebaut.

## About (English)

- **Tuner tags:** every tuner (e.g. an M3U playlist or an HDHomeRun tuner) gets tags like `IPTV` or `SAT`; channels inherit them.
- **Channel lists:** pick a list once in live TV (tag or “all channels”) – programmes, guide, channels and “on now”
  only show that list. Per-user channel lists set by the admin (e.g. a kids profile).
- **Fallback channels:** if a channel fails, the same channel from another list is used automatically.
- **Multiview** in the web client, channel switching by swipe, number keys and last channel, set-top-box info bar.
- **Emby-style sidebar**, **playlist workshop** for music (import M3U/CSV, smart playlists) and various fixes.
- Replaces the official `jellyfin` packages; existing data and settings are reused.

*Keywords: Jellyfin, Jellyfin server, Jellyfin fork, media server, self-hosted, live TV, IPTV, M3U, EPG, XMLTV, DVR,
tuner, channel list, multiview, Docker, Ubuntu, deb, homelab.*

The documentation below is in German.

---

## Über das Projekt (Deutsch)

Eigene Variante von **Jellyfin 12.4** (Server + Weboberfläche) mit Erweiterungen für Live TV,
einer Seitenleiste im Emby-Stil, einer Playlist-Werkstatt für Musik und einigen Fehlerbehebungen. Ausgeliefert als
**eigenständiges Ubuntu-Paket** (Server, Web, FFmpeg und alle Bibliotheken in einem `.deb`) und als **Docker-Image**.

| | |
|---|---|
| Server (dieses Repo) | Zweig `tuner-tags`, [Releases](https://github.com/tbreitha/jellyfin-tuner-tags/releases) (`…-tunertagsN`, jeweils die letzten 5) |
| Weboberfläche | [jellyfin-web-tuner-tags](https://github.com/tbreitha/jellyfin-web-tuner-tags), Zweig `tuner-tags` |
| Android-TV-App „Watchify ATV“ | [watchify-atv](https://github.com/tbreitha/watchify-atv) – IPTV-Player und Jellyfin-Client für Android TV / Fire TV |
| Handy-/Android-Auto-App „Watchify“ | [watchify-aa](https://github.com/tbreitha/watchify-aa) – Installation fürs Auto: [ANDROID-AUTO.md](https://github.com/tbreitha/watchify-aa/blob/main/ANDROID-AUTO.md) |

## Screenshots

| | |
|---|---|
| ![Senderliste wählen: Alle Sender, IPTV oder SAT](docs/screenshots/server-senderliste-waehlen.png) | ![Fernsehprogramm nur mit den Sendern der Liste SAT](docs/screenshots/server-programm-sat.png) |
| Senderliste (Tuner-Tag) wählen | Programm nur für die gewählte Liste |
| ![Multiview: zwei Sender nebeneinander, je Bild eine eigene Senderliste](docs/screenshots/server-multiview.png) | ![Tuner-Einstellungen mit dem neuen Feld „Tags“](docs/screenshots/server-tuner-tags.png) |
| Multiview mit eigener Liste je Bild | Tags je Tuner in den Live-TV-Einstellungen |

Demo-Instanz mit öffentlich-rechtlichen Sendern, im Bild läuft ein Testbild.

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
# Paket aus den Releases laden (neueste Version: tunertags28)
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
