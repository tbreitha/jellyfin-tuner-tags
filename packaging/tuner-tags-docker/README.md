# Jellyfin (Tuner-Tags) as a Docker container / als Docker-Container

**[English](#english)** · **[Deutsch](#deutsch)**

## English

The image is built from the finished `.deb` (server, web, FFmpeg incl. VA-API/QSV, libraries), based on Ubuntu 24.04.

### Building
```sh
packaging/tuner-tags-docker/baue-image.sh deb-out/jellyfin-tuner-tags_12.4.0+tunertagsN_amd64.deb
```
Result: `jellyfin-tuner-tags:12.4.0-tunertagsN` and `:latest`, plus
`jellyfin-tuner-tags-docker_<version>_amd64.tar.zst` in the output folder (never overwritten).

### Loading and starting it on another machine
```sh
zstd -dc jellyfin-tuner-tags-docker_12.4.0-tunertagsN_amd64.tar.zst | docker load
docker compose up -d        # compose.yaml from this folder, adjust the media path
```

### Folders
| Container | Content |
|---|---|
| `/config` | Database, settings (`/config/config`), logs (`/config/log`), metadata |
| `/cache`  | Cache |
| `/media`  | Media (mount your own paths) |

The layout matches the official Jellyfin image; its `/config` and `/cache` can be reused directly.
On first start the default theme is set if there is no `branding.xml` yet.

### Notes
- As a normal user: `user: "1000:1000"` in compose.yaml; the folders must belong to this user.
- Hardware transcoding: pass through `/dev/dri` and add the GID of the `render` group via `group_add`.
- Health check: `http://localhost:8096/health` (Docker status `healthy`).

---

## Deutsch

Das Image wird aus dem fertigen `.deb` gebaut (Server, Web, FFmpeg inkl. VA-API/QSV, Bibliotheken), Basis Ubuntu 24.04.

### Bauen
```sh
packaging/tuner-tags-docker/baue-image.sh deb-out/jellyfin-tuner-tags_12.4.0+tunertagsN_amd64.deb
```
Ergebnis: `jellyfin-tuner-tags:12.4.0-tunertagsN` und `:latest`, zusätzlich als
`jellyfin-tuner-tags-docker_<version>_amd64.tar.zst` in der Ablage (nie überschrieben).

### Auf einem anderen Rechner laden und starten
```sh
zstd -dc jellyfin-tuner-tags-docker_12.4.0-tunertagsN_amd64.tar.zst | docker load
docker compose up -d        # compose.yaml aus diesem Ordner, Medienpfad anpassen
```

### Ordner
| Container | Inhalt |
|---|---|
| `/config` | Datenbank, Einstellungen (`/config/config`), Logs (`/config/log`), Metadaten |
| `/cache`  | Zwischenspeicher |
| `/media`  | Medien (eigene Pfade einbinden) |

Die Aufteilung entspricht dem offiziellen Jellyfin-Image; dessen `/config` und `/cache` können direkt weiterverwendet werden.
Beim ersten Start wird das Standard-Theme eingetragen, wenn es noch keine `branding.xml` gibt.

### Hinweise
- Als normaler Benutzer: `user: "1000:1000"` in der compose.yaml, die Ordner müssen diesem Benutzer gehören.
- Hardware-Transkodierung: `/dev/dri` durchreichen und die GID der Gruppe `render` per `group_add` angeben.
- Gesundheitsprüfung: `http://localhost:8096/health` (Docker-Status `healthy`).
