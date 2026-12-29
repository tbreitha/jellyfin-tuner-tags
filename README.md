# Jellyfin Tuner-Tags – Jellyfin 12.4 Server for Live TV

**[English](#english)** · **[Deutsch](#deutsch)**

Customized **Jellyfin 12.4 media server** (server + web client) focused on **live TV**: tuner tags and channel lists,
fallback channels, multiview, an Emby-style sidebar, a playlist workshop and bug fixes. Shipped as a self-contained
**Ubuntu `.deb`** package and as a **Docker** image.

![Jellyfin Tuner-Tags – Jellyfin 12.4 for live TV: tuner tags, channel lists, fallback channels, multiview](docs/social-preview.png)

**Download:** [latest release](https://github.com/tbreitha/jellyfin-tuner-tags/releases/latest) (`.deb` and Docker image) ·
Apps: [Watchify ATV for Android TV / Fire TV](https://github.com/tbreitha/watchify-atv) ·
[Watchify for Android Auto, phone and tablet](https://github.com/tbreitha/watchify-aa)

## English

A custom variant of **Jellyfin 12.4** (server + web interface) with extensions for live TV, an Emby-style sidebar, a
playlist workshop for music and several bug fixes. Shipped as a **self-contained Ubuntu package** (server, web, FFmpeg
and all libraries in one `.deb`) and as a **Docker image**.

| | |
|---|---|
| Server (this repository) | branch `tuner-tags`, [releases](https://github.com/tbreitha/jellyfin-tuner-tags/releases) (`…-tunertagsN`, the last 5 each) |
| Web interface | [jellyfin-web-tuner-tags](https://github.com/tbreitha/jellyfin-web-tuner-tags), branch `tuner-tags` |
| Android TV app “Watchify ATV” | [watchify-atv](https://github.com/tbreitha/watchify-atv) – IPTV player and Jellyfin client for Android TV, Google TV and Fire TV |
| Phone / Android Auto app “Watchify” | [watchify-aa](https://github.com/tbreitha/watchify-aa) – installation for the car: [ANDROID-AUTO.en.md](https://github.com/tbreitha/watchify-aa/blob/main/ANDROID-AUTO.en.md) |

Jellyfin consists of two projects, so this variant has two repositories: server and packaging here, the web interface in
the second one. The packages in the releases are built from the current state of both. Both apps work with any Jellyfin
server and even without one; with this server they additionally get channel lists by tuner tag and fallback channels.

### Screenshots

| | |
|---|---|
| ![Choose a channel list: all channels, IPTV or SAT](docs/screenshots/server-senderliste-waehlen.png) | ![TV guide showing only the channels of the SAT list](docs/screenshots/server-programm-sat.png) |
| Choose a channel list (tuner tag) | Guide for the selected list only |
| ![Multiview: two channels side by side, each with its own channel list](docs/screenshots/server-multiview.png) | ![Tuner settings with the new “Tags” field](docs/screenshots/server-tuner-tags.png) |
| Multiview with a separate list per picture | Tags per tuner in the live TV settings |

Demo instance with German public broadcasters; the picture shows a test pattern. The web interface is available in
English and German, the screenshots show the German version.

### Features

**Live TV**
- **Tuner tags:** every tuner (e.g. an M3U playlist) gets tags like `IPTV` or `SAT`, and all its channels inherit them.
- **Channel lists:** in live TV you choose the list once (a tag or “All channels”) and it is remembered; switch with the
  button at the bottom right. Applies to programmes, guide, channels and “on now”.
- **Channel logos:** a switch per tuner, “Prefer channel images from guide data” (like Emby). Off by default: logos from
  the M3U are kept, EPG logos are only used for channels without a logo of their own.
- Channel logos are only replaced when the logo address changes – uploaded logos are kept, and the logos are not all
  reloaded with every guide refresh.
- Progress bar of the current programme on the channel tiles.
- **Fallback channels** (“Use fallback channels” in the live TV settings, off by default): if a channel cannot be opened
  or playback breaks off, the same channel from another list is used automatically (e.g. IPTV → SAT), matched by channel name.
- **Multiview:** several channels at once, each picture with its own channel list (only one stream per list is
  possible), sound from the picture you click, double click = full screen, channel selection with logos and current programme.
- Multiview and channel list selection in the sidebar (and in the swipe menu).
- **In the player (browser, phone, tablet):** info bar like on a satellite receiver after every channel change (logo,
  now/next, list, time), channel bar on the left (button in the control bar), **swipe up/down** to change the channel,
  page up/down or channel +/−, channel number entry, **0** or a button = last channel.
- **Channel lists per user:** in the user profile the admin defines which lists a user sees (e.g. a kids profile with
  only one list). Only admins can change this.
- The list selection only shows the tags of the tuners (not Jellyfin's automatic tags such as “Kids”).

**Interface**
- Emby-style sidebar: collapsible, order changed by drag and drop (saved per user).
- Swipe gesture for opening the menu also works with Android gesture navigation (start up to 110 px from the edge).
- The last selected view of each library is remembered (e.g. live TV → channels).
- User settings no longer get lost between several devices.
- A default theme is set on first installation (only if there is no custom branding yet).

**Music: playlist workshop** (based on the add-on by Chello, MIT)
- A separate “Playlist workshop” page in the sidebar, a **“New playlist”** button in music/playlists and **“Edit
  playlist”** in an open music playlist.
- Search as you type across artists, albums (with cover) and titles; one tap adds a title, a whole album or all titles
  of an artist; sort by dragging, shuffle, total duration; open, rename and delete existing playlists.
- **Import** of M3U/M3U8, CSV (e.g. a Spotify export) or text “artist – title”, matched against your own library.
- **Automatic playlists** based on rules (artists, albums, “album contains …”, genres, years, favourites, sorting,
  number), refilled by the scheduled task “Automatische Playlists aktualisieren” (update automatic playlists; every
  6 hours by default).
- Runs entirely in the server with the permissions of the respective user – no extra service, no API key.

### Installation (Ubuntu)

Requires Ubuntu 22.04 or later, amd64. No additional package sources needed.

```sh
# Download the package from the releases first (N = version number, e.g. tunertags34)
sudo dpkg -i jellyfin-tuner-tags_12.4.0+tunertagsN_amd64.deb
```

- Web interface: `http://<server>:8096`
- Service: `systemctl status jellyfin`
- Data: `/var/lib/jellyfin`, settings: `/etc/jellyfin`, logs: `/var/log/jellyfin`, cache: `/var/cache/jellyfin`
- Replaces the official packages `jellyfin`, `jellyfin-server` and `jellyfin-web`; existing data and settings are reused.

**Update:** install the new `.deb` the same way with `sudo dpkg -i …`.
**Remove:** `sudo apt remove jellyfin-tuner-tags` (data is kept) or `sudo apt purge jellyfin-tuner-tags`.
**Back to the official Jellyfin:** install the official package – it replaces this one, your data is kept.

Checksum: `sha256sum -c jellyfin-tuner-tags_12.4.0+tunertagsN_amd64.deb.sha256`

### Installation (Docker)

```sh
# Load the image (from the releases, N = version number)
zstd -dc jellyfin-tuner-tags-docker_12.4.0-tunertagsN_amd64.tar.zst | docker load

# compose.yaml from the releases or packaging/tuner-tags-docker/ – adjust the media path
docker compose up -d
```

- Folders in the container: `/config` (database, settings, logs), `/cache`, `/media` – same layout as the official
  image, existing folders can be reused.
- As a normal user: `user: "1000:1000"` in `compose.yaml`.
- Hardware transcoding (Intel/AMD): pass through `/dev/dri` and add the GID of the `render` group via `group_add`.
- Details: [packaging/tuner-tags-docker/README.md](packaging/tuner-tags-docker/README.md)

### Building it yourself

Check out the server and web repositories next to each other (branch `tuner-tags`):

```sh
git clone -b tuner-tags https://github.com/tbreitha/jellyfin-tuner-tags.git jellyfin
git clone -b tuner-tags https://github.com/tbreitha/jellyfin-web-tuner-tags.git jellyfin-web
REV=10 WEB_NEU=1 ABLAGE=- jellyfin/packaging/tuner-tags-deb/baue-deb.sh .
```

Requires .NET SDK 10, Node.js ≥ 24, python3, curl, gpgv, dpkg-deb; no Docker and no root.
The Docker image is built automatically as well if Docker is available (`DOCKER=0` turns this off).
Installation tests in Ubuntu containers: `packaging/tuner-tags-deb/test/teste-deb.sh <package.deb>`.

### Origin and licence

Based on [Jellyfin](https://github.com/jellyfin/jellyfin) and [jellyfin-web](https://github.com/jellyfin/jellyfin-web)
(version 12.4) – many thanks to the Jellyfin team. This is not an official Jellyfin version; please report bugs here,
not to the Jellyfin project.

Licence: GPL-2.0 like the original, see [LICENSE](LICENSE).

*Keywords: Jellyfin, Jellyfin server, Jellyfin fork, media server, self-hosted, live TV, IPTV, M3U, EPG, XMLTV, DVR,
tuner, channel list, multiview, Docker, Ubuntu, deb, homelab.*

---

## Deutsch

Eigene Variante von **Jellyfin 12.4** (Server + Weboberfläche) mit Erweiterungen für Live TV,
einer Seitenleiste im Emby-Stil, einer Playlist-Werkstatt für Musik und einigen Fehlerbehebungen. Ausgeliefert als
**eigenständiges Ubuntu-Paket** (Server, Web, FFmpeg und alle Bibliotheken in einem `.deb`) und als **Docker-Image**.

| | |
|---|---|
| Server (dieses Repo) | Zweig `tuner-tags`, [Releases](https://github.com/tbreitha/jellyfin-tuner-tags/releases) (`…-tunertagsN`, jeweils die letzten 5) |
| Weboberfläche | [jellyfin-web-tuner-tags](https://github.com/tbreitha/jellyfin-web-tuner-tags), Zweig `tuner-tags` |
| Android-TV-App „Watchify ATV“ | [watchify-atv](https://github.com/tbreitha/watchify-atv) – IPTV-Player und Jellyfin-Client für Android TV / Fire TV |
| Handy-/Android-Auto-App „Watchify“ | [watchify-aa](https://github.com/tbreitha/watchify-aa) – Installation fürs Auto: [ANDROID-AUTO.md](https://github.com/tbreitha/watchify-aa/blob/main/ANDROID-AUTO.md) |

Jellyfin besteht aus zwei Projekten, deshalb hat diese Variante zwei Repos: Server und Paketbau hier, die Weboberfläche
im zweiten. Die Pakete in den Releases werden aus dem jeweils aktuellen Stand beider Repos gebaut. Beide Apps laufen mit
jedem Jellyfin-Server und auch ganz ohne; mit diesem Server kommen Senderlisten nach Tuner-Tags und Ausweichsender dazu.

### Screenshots

| | |
|---|---|
| ![Senderliste wählen: Alle Sender, IPTV oder SAT](docs/screenshots/server-senderliste-waehlen.png) | ![Fernsehprogramm nur mit den Sendern der Liste SAT](docs/screenshots/server-programm-sat.png) |
| Senderliste (Tuner-Tag) wählen | Programm nur für die gewählte Liste |
| ![Multiview: zwei Sender nebeneinander, je Bild eine eigene Senderliste](docs/screenshots/server-multiview.png) | ![Tuner-Einstellungen mit dem neuen Feld „Tags“](docs/screenshots/server-tuner-tags.png) |
| Multiview mit eigener Liste je Bild | Tags je Tuner in den Live-TV-Einstellungen |

Demo-Instanz mit öffentlich-rechtlichen Sendern, im Bild läuft ein Testbild.

### Funktionen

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

### Installation (Ubuntu)

Voraussetzung: Ubuntu 22.04 oder neuer, amd64. Keine weiteren Paketquellen nötig.

```sh
# Paket vorher aus den Releases laden (N = Versionsnummer, z. B. tunertags34)
sudo dpkg -i jellyfin-tuner-tags_12.4.0+tunertagsN_amd64.deb
```

- Weboberfläche: `http://<server>:8096`
- Dienst: `systemctl status jellyfin`
- Daten: `/var/lib/jellyfin`, Einstellungen: `/etc/jellyfin`, Logs: `/var/log/jellyfin`, Cache: `/var/cache/jellyfin`
- Ersetzt die offiziellen Pakete `jellyfin`, `jellyfin-server` und `jellyfin-web`; vorhandene Daten und Einstellungen
  werden weiterverwendet.

**Aktualisieren:** neues `.deb` genauso mit `sudo dpkg -i …` installieren.
**Entfernen:** `sudo apt remove jellyfin-tuner-tags` (Daten bleiben) bzw. `sudo apt purge jellyfin-tuner-tags`.
**Zurück zum offiziellen Jellyfin:** offizielles Paket installieren – es ersetzt dieses Paket, die Daten bleiben.

Prüfsumme: `sha256sum -c jellyfin-tuner-tags_12.4.0+tunertagsN_amd64.deb.sha256`

### Installation (Docker)

```sh
# Image laden (aus den Releases, N = Versionsnummer)
zstd -dc jellyfin-tuner-tags-docker_12.4.0-tunertagsN_amd64.tar.zst | docker load

# compose.yaml aus den Releases bzw. packaging/tuner-tags-docker/ – Medienpfad anpassen
docker compose up -d
```

- Ordner im Container: `/config` (Datenbank, Einstellungen, Logs), `/cache`, `/media` – gleiche Aufteilung wie im
  offiziellen Image, vorhandene Ordner können weiterverwendet werden.
- Als normaler Benutzer: `user: "1000:1000"` in der `compose.yaml`.
- Hardware-Transkodierung (Intel/AMD): `/dev/dri` durchreichen und die GID der Gruppe `render` per `group_add`.
- Details: [packaging/tuner-tags-docker/README.md](packaging/tuner-tags-docker/README.md)

### Selbst bauen

Server- und Web-Repo nebeneinander auschecken (Zweig `tuner-tags`):

```sh
git clone -b tuner-tags https://github.com/tbreitha/jellyfin-tuner-tags.git jellyfin
git clone -b tuner-tags https://github.com/tbreitha/jellyfin-web-tuner-tags.git jellyfin-web
REV=10 WEB_NEU=1 ABLAGE=- jellyfin/packaging/tuner-tags-deb/baue-deb.sh .
```

Benötigt: .NET SDK 10, Node.js ≥ 24, python3, curl, gpgv, dpkg-deb; kein Docker und kein root.
Das Docker-Image wird automatisch mitgebaut, wenn Docker verfügbar ist (`DOCKER=0` schaltet das ab).
Installationstests in Ubuntu-Containern: `packaging/tuner-tags-deb/test/teste-deb.sh <paket.deb>`.

### Grundlage und Lizenz

Basiert auf [Jellyfin](https://github.com/jellyfin/jellyfin) und [jellyfin-web](https://github.com/jellyfin/jellyfin-web)
(Version 12.4) – vielen Dank an das Jellyfin-Team. Dies ist keine offizielle Jellyfin-Version; Fehler bitte hier melden,
nicht beim Jellyfin-Projekt.

Lizenz: GPL-2.0 wie das Original, siehe [LICENSE](LICENSE).
