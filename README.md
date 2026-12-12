# Watchify – IPTV Player & Jellyfin Client for Android TV, Fire TV and Android Auto

**Standalone IPTV player** for M3U/M3U8 playlists with XMLTV EPG – no server needed – plus a full Jellyfin client and
the **Jellyfin Tuner-Tags** server fork for live TV.

![Watchify – Jellyfin Tuner-Tags: Android TV, Fire TV and Android Auto apps with IPTV/M3U player, EPG and live TV](docs/social-preview.png)

## About (English)

### 📺 Standalone IPTV player
Both apps play your own **IPTV playlists (M3U / M3U8, HLS)** directly – **no Jellyfin server, no account, no backend**:
- Playlist groups become categories; channels show logo, number, the current and next programme with progress.
- **EPG / TV guide** from the playlist's XMLTV address (`url-tvg` / `x-tvg-url`, also `.xml.gz`).
- **Android TV / Fire TV:** add a playlist by scanning a **QR code** with your phone (a small web page served by the TV)
  or type it in with the remote; channel list and guide over the running picture, programme details, last-channel
  button (double OK).
- **Android Auto:** your IPTV channels on the car display, with channel list and guide.
- The apps ship **no channel lists** of their own – they play what you add.

### 🎬 Jellyfin client and server
**Jellyfin Tuner-Tags** is a customized **Jellyfin 12.4 media server** focused on **live TV**, shipped as a
self-contained Ubuntu `.deb` package and as a **Docker** image, plus two Android apps:

- **Watchify ATV** – a **Jellyfin client for Android TV and Fire TV** with a set-top-box style live TV experience:
  channel list and **EPG / TV guide** over the running picture, programme details, last-channel button,
  timeshift and multiview. It includes a standalone **IPTV player for M3U playlists with XMLTV EPG** (add playlists by
  QR code from your phone) and free streaming channels from **Pluto TV, Samsung TV Plus and Rakuten TV** – it even
  works **without a Jellyfin server**.
- **Watchify** – a **Jellyfin client for phones, tablets and Android Auto**: watch live TV, IPTV (M3U), free TV
  channels, German public broadcasters (ARD, ZDF), RTL+, Joyn, YouTube, Prime Video and Disney+ and your Jellyfin
  library on the car display (for passengers – an optional drive lock shows video only while parked).

**Server features:** tuner tags and channel lists (e.g. IPTV vs. satellite), fallback channels, Emby-style sidebar
for the web client, playlist workshop and bug fixes.

**Download:** APKs, `.deb` and Docker image are on the [Releases](https://github.com/tbreitha/jellyfin-tuner-tags/releases)
page. Source code: server on branch `tuner-tags`, Android TV app on branch
[`android-tv`](https://github.com/tbreitha/jellyfin-tuner-tags/tree/android-tv), phone / Android Auto app on branch
[`android-aa`](https://github.com/tbreitha/jellyfin-tuner-tags/tree/android-aa). The documentation below is in German.

*Keywords: IPTV player, IPTV client, M3U player, M3U8 player, standalone IPTV app, Android TV IPTV, Fire TV IPTV,
Android Auto IPTV, Jellyfin, Jellyfin client, Android TV, Google TV, Fire TV, Android Auto, IPTV, M3U, M3U8, HLS, EPG, XMLTV,
live TV, TV guide, Pluto TV, Samsung TV Plus, Rakuten TV, media server, Docker, Kotlin, Jetpack Compose.*

---

## Über das Projekt (Deutsch)

Eigene Variante von **Jellyfin 12.4** (Server + Weboberfläche) mit Erweiterungen für Live TV,
einer Seitenleiste im Emby-Stil, einer Playlist-Werkstatt für Musik und einigen Fehlerbehebungen. Ausgeliefert als
**eigenständiges Ubuntu-Paket** (Server, Web, FFmpeg und alle Bibliotheken in einem `.deb`) und als **Docker-Image**.
Dazu gibt es zwei Apps – beide sind auch ein **eigenständiger IPTV-Player** für M3U-Listen mit EPG, ganz ohne Server:

- **„Watchify ATV“** (früher Moviefy ATV bzw. Jellyfin TT) für Android TV und Fire TV – Bedienung mit der Fernbedienung,
  Live TV wie beim Sat-Receiver, ein **eigener IPTV-Player für M3U-Listen**, dazu Pluto TV, Samsung TV Plus und
  Rakuten TV. Läuft auch **ganz ohne Jellyfin-Server**.
- **„Watchify“** (früher Moviefy bzw. Jellyfin AA) für Handy, Tablet und **Android Auto** – Live TV, eigene M3U-Listen,
  kostenlose Sender, ARD/ZDF/RTL+/Joyn, **Prime Video**, **Disney+**, YouTube und die Jellyfin-Mediathek im Auto.

| | |
|---|---|
| Server (dieses Repo) | Zweig `tuner-tags` |
| Weboberfläche | [jellyfin-web-tuner-tags](https://github.com/tbreitha/jellyfin-web-tuner-tags), Zweig `tuner-tags` |
| Android-TV-App „Watchify ATV“ | Zweig [`android-tv`](https://github.com/tbreitha/jellyfin-tuner-tags/tree/android-tv) |
| Handy-/Android-Auto-App „Watchify“ | Zweig [`android-aa`](https://github.com/tbreitha/jellyfin-tuner-tags/tree/android-aa) – Installation fürs Auto: [ANDROID-AUTO.md](https://github.com/tbreitha/jellyfin-tuner-tags/blob/android-aa/ANDROID-AUTO.md) |
| Pakete | [Releases](https://github.com/tbreitha/jellyfin-tuner-tags/releases) – je App eigene Releases (Server `…-tunertagsN`, Fernseher `…-tt.N`, Handy/Auto `…-aa.N`), jeweils die letzten 5 |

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

## Android-TV-App „Watchify ATV“

![Obere Leiste von Watchify ATV: Startseite, Suche, Live TV, Multiview, TV-Listen (markiert), Pluto TV, Samsung TV Plus, Rakuten TV](docs/screenshots/watchify-atv-leiste.png)

Basiert auf [Jellyfin for Android TV](https://github.com/jellyfin/jellyfin-androidtv) 0.20.1 und nutzt die
Erweiterungen dieses Servers. **Eine App für alle Geräte:** auf dem Fernseher die TV-Oberfläche, auf Handy und Tablet
(Touch) die Weboberfläche des Servers im Vollbild – beim ersten Start wird nach der Serveradresse gefragt. Wird
**neben** der offiziellen App installiert (eigene App-Kennung `de.koweco.jellyfin.tv`).

**Live TV wie beim Sat-Receiver**
- **Kanalansicht:** Senderlogos im 5:3-Format, laufende Sendung mit Uhrzeit und Fortschritt; nach dem Schauen steht der
  Fokus wieder auf dem zuletzt gesehenen Sender.
- **Tasten beim Fernsehen:** OK = Infokasten, ▲▼ = Sender wechseln, ◀ = Senderliste, ▶ = Player-Leiste,
  Zurück = beenden. **Kanal +/−** schaltet in der gewählten Liste weiter, **0** springt zum zuletzt gesehenen Sender,
  **Zifferntasten** wählen die Sendernummer.
- **Senderliste links** über dem laufenden Bild (halbtransparent mit Verlauf): Logo, laufende und nächste Sendung;
  ▶ öffnet das **Programm (EPG)** des markierten Senders, OK auf einer Sendung zeigt die **Sendungsdetails**
  (Bild, ganzer Text).
- Aus den Sendungsdetails: **umschalten**, **erinnern** (Hinweis kurz vor Beginn), **aufnehmen** bzw.
  **Serie aufnehmen** über den DVR des Servers.
- **Infoleiste** nach jedem Umschalten unten mittig: Logo, Nummer und Name, laufende Sendung mit Fortschritt,
  nächste Sendung, gewählte Liste und Uhrzeit.
- **Timeshift:** Live TV anhalten und innerhalb der laufenden Sitzung zurückspulen.
- **Schnelles Umschalten:** Die Nachbarsender werden im Hintergrund vorbereitet.
- **Senderliste wählen** (Tuner-Tags, z. B. IPTV/SAT) – Kanäle, Guide und Übersicht zeigen nur diese Liste.
- **Multiview:** zwei Sender nebeneinander, ◀ ▶ wechselt Bild und Ton, OK öffnet die Senderauswahl mit Logo und EPG.
- **Ausweichsender** über den Server (Schalter in den Live-TV-Einstellungen des Servers).

**TV-Listen – eigener IPTV-Player für M3U-Listen**

| | |
|---|---|
| ![TV-Listen: Gruppen der Liste als Kategorien, Sender mit Logo, laufender und nächster Sendung](docs/screenshots/watchify-atv-tv-listen.png) | ![TV-Listen verwalten: Liste per QR-Code mit dem Handy oder am Fernseher eintragen](docs/screenshots/watchify-atv-tv-listen-verwalten.png) |
| Eigene Senderliste mit Programm | Liste per QR-Code oder Fernbedienung eintragen |

- **„TV-Listen“** steht als erster Knopf in der oberen Leiste und ist beim Start der App markiert – einmal OK und das
  eigene Fernsehen läuft.
- Spielt **eigene M3U-Listen** direkt vom Stream ab, ohne Umweg über einen Server. Die Gruppen der Liste werden zu
  Kategorien, die Sender erscheinen mit Logo, Nummer, laufender Sendung, Fortschritt und nächster Sendung.
- **Programm (EPG)** aus der in der Liste angegebenen XMLTV-Adresse (`url-tvg` bzw. `x-tvg-url`, auch gepackt als `.gz`).
- **Liste eintragen ohne Tipperei:** QR-Code mit dem Handy scannen – es öffnet sich eine kleine Seite, die direkt vom
  Fernseher kommt; dort Name und Adresse einfügen, fertig. Alternativ am Fernseher eintippen.
- Mehrere Listen gleichzeitig; verwalten über „TV-Listen verwalten“ am Ende der Kategorien.
- Die App bringt **keine eigenen Senderlisten** mit – sie spielt nur ab, was man selbst einträgt.

**Kostenlose Sender**

![Samsung TV Plus in Watchify ATV: Kategorien und Sender mit Programm](docs/screenshots/watchify-atv-samsung.png)

- **Pluto TV**, **Samsung TV Plus** und **Rakuten TV** haben je einen eigenen Knopf in der oberen Leiste:
  Kategorien links (eigenes Symbol je Kategorie), Sender rechts mit Logo, laufender Sendung, Restzeit und Fortschritt.
  Die Streams kommen direkt vom Anbieter.

**Fernsehen wie beim Receiver – auch bei TV-Listen und den kostenlosen Sendern**

| | |
|---|---|
| ![Senderliste links über dem laufenden Bild, rechts das Programm des markierten Senders](docs/screenshots/watchify-atv-senderliste-programm.png) | ![Sendungsdetails mit dem ganzen Beschreibungstext](docs/screenshots/watchify-atv-sendungsdetails.png) |
| ◀ Senderliste, ▶ Programm – das Bild läuft weiter | OK auf eine Sendung: Details mit ganzem Text |

- **▲▼** bzw. Kanal +/− schaltet innerhalb der Kategorie, **OK** blendet die Info ein.
- **◀** öffnet die Senderliste über dem laufenden Bild, **▶** zeigt das Programm des markierten Senders.
- **OK auf einer Sendung** öffnet die Details mit Zeit, Titel, Episode, Fortschritt und dem ganzen Beschreibungstext;
  bei laufenden Sendungen schaltet OK direkt um.
- **2× OK schnell hintereinander** springt zum zuletzt gesehenen Sender – und wieder zurück.

**Auch ohne Jellyfin-Server**
- **Kein Server eingetragen:** Die App startet direkt mit TV-Listen, Pluto TV, Samsung TV Plus und Rakuten TV.
- **Server eingetragen, aber nicht erreichbar** (z. B. unterwegs): gleicher Bereich mit kurzem Hinweis; „Erneut
  verbinden“ oben rechts meldet mit der letzten Anmeldung wieder an.
- Einen Server kann man jederzeit später eintragen – ab dem nächsten Start geht es dann wieder mit ihm los.

**Sonstiges**
- Obere Leiste mit farbigen Symbolkacheln (Startseite, Suche, Live TV, Multiview, TV-Listen, Pluto TV, Samsung TV Plus,
  Rakuten TV); der Name erscheint beim Markieren, das gerade offene Angebot hat einen orangen Strich.
- Wechselnde Film- und Serien-Hintergründe, wenn ein Element kein eigenes Hintergrundbild hat.
- **Update-Funktion:** sucht beim Start (höchstens alle 12 Stunden) und unter Einstellungen → „Nach Updates suchen“
  in den Releases nach einer neueren Version.

**Installation:** `Watchify-ATV_<version>.apk` aus den Releases auf den Fernseher bringen (USB-Stick mit Dateimanager,
„Downloader“-App oder `adb install Watchify-ATV_<version>.apk`) und installieren; „Unbekannte Quellen“ muss für die
installierende App erlaubt sein. Bauen: Zweig `android-tv`, `REV=<n> packaging-tt/baue-apk.sh` (JDK 21, Android-SDK,
eigener Signierschlüssel).

## Handy- und Android-Auto-App „Watchify“

Basiert auf [Jellyfin for Android](https://github.com/jellyfin/jellyfin-android) und bringt Fernsehen, Mediatheken und
Streaming-Dienste ins Auto – mit großen Kacheln und Knöpfen für die Bedienung am Autodisplay.

| | |
|---|---|
| ![Übersicht](docs/screenshots/watchify-auto-uebersicht.png) | ![Live TV](docs/screenshots/watchify-auto-live-tv.png) |
| Übersicht – Kacheln frei anordnen | Live TV mit Programm |
| ![ARD Mediathek](docs/screenshots/watchify-auto-ard-mediathek.png) | ![Pluto TV – alle Sender](docs/screenshots/watchify-auto-pluto-sender.png) |
| ARD Mediathek mit Suche | Pluto TV – Sender mit Programm |
| ![Pluto TV – Kategorien](docs/screenshots/watchify-auto-pluto-kategorien.png) | ![TV-Listen](docs/screenshots/watchify-auto-tv-listen.png) |
| Pluto TV – Kategorien | Eigene TV-Listen (M3U) |

**Zwei Einträge in Android Auto**
- **„Watchify“** läuft im geteilten Bildschirm neben der Karte, **„Watchify Vollbild“** nutzt das ganze Display.
- Beide teilen sich Übersicht, Einstellungen und Wiedergabe – es spielt immer nur einer.

**Was es im Auto gibt**
- **Live TV** vom Jellyfin-Server mit Senderlisten (Tuner-Tags), Logos, laufender Sendung und Infoleiste.
- **Eigene TV-Listen (M3U)** ganz ohne Jellyfin-Server, mit Gruppen und EPG aus der Liste (XMLTV).
- **Kostenlose Sender:** Pluto TV, Samsung TV Plus, Rakuten TV – mit Kategorien und Programm.
- **Mediatheken:** ARD, ZDF, RTL+ (mit eigenem Abo), Joyn – Live-Sender und Mediathek, jeweils mit **Suche**.
- **Prime Video** und **Disney+** über den offiziellen Web-Player mit dem eigenen Abo (Anmeldung einmal am Handy).
  Die Entschlüsselung übernimmt Android selbst, es wird nichts umgangen. Netflix geht auf diesem Weg nicht.
- **YouTube** (angemeldet mit dem Google-Konto, Abos und Premium).
- **Netzkino** und **JustWatch TV** (kostenlose Filme).
- **Jellyfin-Mediathek:** Filme, Serien, Musik und Playlists – Weiterschauen, Nächste Folge, Neu, A–Z, Favoriten,
  Suche; Fortschritt wird an den Server gemeldet.
- **Zuletzt gesehen** und **Favoriten** über alle Quellen hinweg.

**Bedienung**
- **Aufgeräumte Übersicht:** auf jedem Autodisplay 3 Reihen gleich großer Kacheln, linksbündig; lange Namen werden
  mit „…“ gekürzt, damit alle Logos gleich groß bleiben.
- **Kacheln selbst anordnen:** im geteilten Bildschirm eine Kachel gedrückt halten und ziehen; am Handy unter
  Einstellungen → Android Auto → „Kacheln im Auto anordnen“ auch ausblenden und zurücksetzen.
- **Senderliste halbtransparent** über dem laufenden Bild, das Programm bleibt sichtbar.
- Bedienleiste mit Senderliste, Kanal −/+, letztem Sender, Stopp und Bildformat (Einpassen/Zoom/Strecken);
  Lenkradtasten schalten den Sender.
- **Sprachbefehle:** „Hey Google, spiele ZDF auf Watchify“ – auch Filme und Serien aus der Mediathek.
- **Tonversatz** einstellbar (±2 s), falls Bild und Ton auseinanderlaufen.
- **Funkloch:** automatisches Neuverbinden, abgebrochene Sender starten von selbst wieder.
- Ohne erreichbaren Jellyfin-Server funktioniert alles, was den Server nicht braucht.

**Fahrt-Sperre:** In den Einstellungen gibt es den Schalter „Fahrt-Sperre (Bild nur im Stand)“. Ist er eingeschaltet,
läuft während der Fahrt nur der Ton. Standard ist aus – Video während der Fahrt ist nur für Mitfahrer gedacht,
der Fahrer darf es nicht ansehen (§ 23 Abs. 1a StVO).

**Am Handy:** Einstellungen → Android Auto – Anmeldungen (RTL+, Joyn, YouTube, Prime Video, Disney+), eigene M3U-Listen,
Kachelreihenfolge, Tonversatz, Fahrt-Sperre, Export/Import der Einstellungen und Update über [KingInstaller](https://github.com/fcaronte/KingInstaller) (mit [Shizuku-Next](https://github.com/rushiranpise/Shizuku-Next)).

**Installation fürs Auto:** mit [KingInstaller](https://github.com/fcaronte/KingInstaller) über [Shizuku-Next](https://github.com/rushiranpise/Shizuku-Next), sonst erscheint die App nur mit AAWireless im
Entwicklermodus – Anleitung: [ANDROID-AUTO.md](https://github.com/tbreitha/jellyfin-tuner-tags/blob/android-aa/ANDROID-AUTO.md).
Auf Geräten ohne [KingInstaller](https://github.com/fcaronte/KingInstaller) (z. B. Tablet) wird ganz normal installiert.

Screenshots aus der Android-Auto-Testumgebung (Desktop Head Unit) bzw. vom Fernseher-Emulator; die TV-Listen-Bilder
zeigen eine Beispielliste mit öffentlich-rechtlichen Sendern, im Hintergrund läuft ein Testbild. Pluto TV, Samsung TV
Plus, Rakuten TV, Prime Video, Disney+ und die übrigen genannten Dienste sind Marken ihrer jeweiligen Inhaber;
Watchify ist kein offizieller Client dieser Dienste und auch kein offizieller Jellyfin-Client.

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
