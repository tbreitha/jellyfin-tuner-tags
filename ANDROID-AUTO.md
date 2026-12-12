# Watchify (früher Moviefy bzw. Jellyfin AA) in Android Auto – Installation, damit die App im Auto erscheint

Watchify (die Handy-App aus dem Zweig `android-aa`, früher „Moviefy“ bzw. „Jellyfin AA“) bringt zwei Einträge für Android Auto mit: **„Watchify“** (Projektions-App, geteilter Bildschirm neben Maps; früher „Live TV + Karte“) und **„Watchify Vollbild“** (Car-App-Bibliothek; früher „Live TV Vollbild“). Den Eintrag, den man nicht braucht, kann man unter *Launcher anpassen* ausblenden. Beide erscheinen im Auto **nur**, wenn Android Auto der Installation vertraut. Dieses Dokument erklärt, warum, und wie man die App so installiert, dass sie mit **jeder** Verbindung angezeigt wird: per Kabel, mit beliebigen Wireless-Adaptern oder mit dem kabellosen Android Auto des Autos.

## Kurzfassung

- **Nur „Unbekannte Quellen“ in den Android-Auto-Entwickleroptionen reicht nicht.** Diese Einstellung gilt nur für Medien-, Navigations- und Nachrichten-Apps, nicht für Projektions- und Vollbild-Apps.
- **Lösung ohne Root:** die APK mit **[KingInstaller](https://github.com/fcaronte/KingInstaller)** installieren ([Shizuku](https://github.com/RikkaApps/Shizuku)-Methode mit **[Shizuku-Next](https://github.com/rushiranpise/Shizuku-Next/releases)**). Danach ist die App für Android Auto „aus dem Play Store“ und erscheint überall.
- **Jedes Update genauso installieren.** Ein normales Installieren (Datei antippen, `adb install`) überschreibt den Eintrag, und die App verschwindet wieder aus dem Auto.

## Warum die App fehlt

Android Auto prüft jede App, bevor sie im Launcher erscheint (Log-Tag `CAR.VALIDATOR`). Ausschlaggebend ist, **wer die App installiert hat**. Für Projektions-Apps (`CATEGORY_PROJECTION_OEM`) und Car-App-Bibliothek-Apps (TEMPLATE) gilt:

| Installation | Ergebnis in Android Auto |
| --- | --- |
| APK angetippt oder `adb install` | `Package DENIED; failed all other checks` – App fehlt |
| als Installationsquelle ist der Play Store eingetragen ([KingInstaller](https://github.com/fcaronte/KingInstaller) über [Shizuku-Next](https://github.com/rushiranpise/Shizuku-Next)) | App erscheint |
| Autoradio meldet sich als Googles „Desktop Head Unit“ | alle Prüfungen werden übersprungen – App erscheint |

Den letzten Fall nutzt der **Entwicklermodus des AAWireless-Adapters**: Er meldet sich wie Googles Test-Autoradio (DHU). Deshalb funktionierten Fermata Auto und Watchify lange nur mit AAWireless, aber nicht mit Kabel oder Billig-Adaptern. Das hängt allerdings an einem Schalter, den Google auf seinen Servern steuert, und kann jederzeit aufhören.

Hintergrund und Nachweis (aus dem Code von Android Auto 17.7): [Fermata Auto, Issue #846](https://github.com/AndreyPavlenko/Fermata/issues/846).

## Schritt für Schritt (ohne Root)

### 1. [Shizuku-Next](https://github.com/rushiranpise/Shizuku-Next) einrichten

[KingInstaller](https://github.com/fcaronte/KingInstaller) braucht für die zuverlässige Methode **[Shizuku](https://github.com/RikkaApps/Shizuku)**. Auf neuen Android-Versionen (getestet: Pixel 11, Android 17) ist **[Shizuku-Next](https://github.com/rushiranpise/Shizuku-Next)** zu empfehlen. Das offizielle [Shizuku](https://github.com/RikkaApps/Shizuku) 13.6.0 ließ sich dort nach einem Neustart oft nicht mehr starten (App schließt sich sofort). Geholfen hat nur Deinstallieren und Neuinstallieren.

1. Ein vorhandenes [Shizuku](https://github.com/RikkaApps/Shizuku) **deinstallieren**. [Shizuku-Next](https://github.com/rushiranpise/Shizuku-Next) hat denselben Paketnamen (`moe.shizuku.privileged.api`), ist aber anders signiert.
2. `shizuku-v<version>-next.apk` von den [Shizuku-Next-Releases](https://github.com/rushiranpise/Shizuku-Next/releases) installieren (nicht die `-debug`-Datei).
3. Handy einmal **neu starten**, damit kein alter [Shizuku](https://github.com/RikkaApps/Shizuku)-Dienst mehr läuft.
4. In den Entwickleroptionen **„Kabelloses Debugging“** einschalten, in [Shizuku-Next](https://github.com/rushiranpise/Shizuku-Next) koppeln und starten.
5. Empfohlen: In den Entwickleroptionen „Zeitlimit für ADB-Autorisierung deaktivieren“ einschalten und [Shizuku-Next](https://github.com/rushiranpise/Shizuku-Next) in den Akku-Einstellungen auf „Nicht eingeschränkt“ stellen.

Nach jedem Neustart des Handys muss [Shizuku-Next](https://github.com/rushiranpise/Shizuku-Next) neu gestartet werden (ohne Root geht das nur über kabelloses Debugging). Für den **Betrieb im Auto ist das egal**. [Shizuku](https://github.com/RikkaApps/Shizuku) wird nur zum **Installieren** gebraucht.

### 2. Watchify mit [KingInstaller](https://github.com/fcaronte/KingInstaller) über [Shizuku-Next](https://github.com/rushiranpise/Shizuku-Next) installieren

1. [KingInstaller](https://github.com/fcaronte/KingInstaller) installieren und ihm in [Shizuku-Next](https://github.com/rushiranpise/Shizuku-Next) die Berechtigung erteilen.
2. Falls Watchify (bzw. Moviefy oder Jellyfin AA) schon installiert ist: zuerst unter *Einstellungen → Android Auto → Einstellungen exportieren* sichern (ab aa.19), dann **deinstallieren**, damit die Neuinstallation einen frischen Installationseintrag bekommt. Nach der Neuinstallation mit *Einstellungen importieren* zurückholen (TV-Listen (M3U), Favoriten, Fahrt-Sperre, Ton-Versatz). Die Server-Anmeldung wird nicht gesichert.
3. `jellyfin-AA-<version>.apk` (der Dateiname bleibt wegen der Update-Funktion so) mit [KingInstaller](https://github.com/fcaronte/KingInstaller) installieren: zuerst die klassische Methode, sonst mit dem Schalter **„Shizuku Trick“**.
4. Ab aa.19 zeigt die App den Installationsweg selbst an: *Einstellungen → Android Auto → Installation für Android Auto* („✓ Richtig installiert“ bzw. „⚠ Normal installiert“). Ist sie falsch installiert, warnt sie zusätzlich einmal beim Start.
5. In Android Auto unter **Launcher anpassen** prüfen, dass „Watchify“ (und bei Bedarf „Watchify Vollbild“) eingeschaltet ist.

### 3. Prüfen (optional, per adb)

```
adb shell dumpsys package de.koweco.jellyfin.mobile | grep -E "installerPackageName|initiatingPackageName"
```

Richtig ist:

```
installerPackageName=com.android.vending
initiatingPackageName=com.google.android.packageinstaller
```

Steht dort `initiatingPackageName=com.android.shell` oder `installerPackageName=null`, wurde die App normal installiert und erscheint im Auto nur mit AAWireless im Entwicklermodus. Ein `adb install -i com.android.vending` hilft **nicht**, weil Android Auto den Auslöser der Installation (hier die Shell) prüft.

### 4. Updates

Neue Versionen **immer mit [KingInstaller](https://github.com/fcaronte/KingInstaller)** über die vorhandene App installieren. Ab aa.19 geht das aus der App heraus: Sie sucht beim Start (höchstens alle 12 Stunden) oder unter *Einstellungen → Android Auto → Nach Updates suchen* auf GitHub nach einer neuen Version, lädt sie, prüft die Prüfsumme und übergibt sie direkt an [KingInstaller](https://github.com/fcaronte/KingInstaller) ([Shizuku-Next](https://github.com/rushiranpise/Shizuku-Next) muss laufen). Dabei bleiben die Einstellungen erhalten, und der Play-Store-Eintrag bleibt bestehen. Ein Update auf anderem Weg (Datei antippen, `adb install`, Update aus einem anderen Store) macht den Eintrag kaputt. Dann fehlt die App im Auto wieder, bis sie erneut mit [KingInstaller](https://github.com/fcaronte/KingInstaller) installiert wird.

## Getestet

Pixel 11 Pro, Android 17, Android Auto 17.x, Audi A5 (12,3″, 1920 × 720):

| Verbindung | normal installiert | mit [KingInstaller](https://github.com/fcaronte/KingInstaller) über [Shizuku-Next](https://github.com/rushiranpise/Shizuku-Next) |
| --- | --- | --- |
| AAWireless (Entwicklermodus) | ✓ | ✓ |
| USB-Kabel | ✗ | ✓ |
| No-Name-Wireless-Adapter | ✗ | ✓ |

Für **Fermata Auto** gilt dasselbe. Vor dem Neuinstallieren unter *Einstellungen → Export preferences* die Einstellungen sichern.

## Hinweis

Video während der Fahrt nur für Beifahrer und Mitfahrer hinten. Die Fahrerin oder der Fahrer darf in Deutschland während der Fahrt kein Video ansehen (§ 23 Abs. 1a StVO). Die Fahrt-Sperre der App kann das Bild während der Fahrt ausblenden.
