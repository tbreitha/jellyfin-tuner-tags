#!/usr/bin/env python3
"""Lädt Ubuntu-Pakete (amd64) ohne apt/Root herunter – mit Prüfung wie apt:
InRelease-Signatur per gpgv gegen den Ubuntu-Archivschlüssel, dann SHA256 der Paketliste und jedes .deb.

Aufruf: ubuntu-debs.py <suite> <cache-ordner> <paket> [<paket> ...]
Ausgabe (stdout): je Zeile "<paket> <pfad-zur-deb-datei>" (neueste Version aus suite, -updates, -security).
"""
import hashlib, lzma, os, re, subprocess, sys, urllib.request

ARCHIV = "http://archive.ubuntu.com/ubuntu"
SCHLUESSEL = "/usr/share/keyrings/ubuntu-archive-keyring.gpg"
BEREICHE = ("main", "universe")


def laden(url, versuche=4):
    """Lädt eine Datei; bei Zeitüberschreitung/Netzfehler bis zu 4 Versuche mit Pause."""
    import time
    for n in range(1, versuche + 1):
        try:
            with urllib.request.urlopen(url, timeout=90) as r:
                return r.read()
        except Exception as fehler:  # noqa: BLE001 – Netzwerkfehler aller Art erneut versuchen
            if n == versuche:
                raise
            print(f"Download-Versuch {n} fehlgeschlagen ({fehler}), neuer Versuch …", file=sys.stderr)
            time.sleep(5 * n)


def sha256(daten):
    return hashlib.sha256(daten).hexdigest()


def release_pruefen(suite, cache):
    roh = laden(f"{ARCHIV}/dists/{suite}/InRelease")
    pfad = os.path.join(cache, f"{suite}.InRelease")
    open(pfad, "wb").write(roh)
    erg = subprocess.run(["gpgv", "--keyring", SCHLUESSEL, pfad], capture_output=True)
    if erg.returncode != 0:
        sys.exit(f"Signatur von {suite}/InRelease ungültig:\n{erg.stderr.decode()}")
    text = roh.decode()
    teil = text.split("SHA256:", 1)[1]
    summen = {}
    for z in teil.splitlines()[1:]:
        if not z.startswith(" "):
            break
        s, _groesse, name = z.split()
        summen[name] = s
    return summen


def vergleich(a, b):
    """Debian-Versionsvergleich (vereinfacht, genügt für Updates einer Suite)."""
    def teile(v):
        return [int(x) if x.isdigit() else x for x in re.split(r"(\d+)", v)]
    ta, tb = teile(a), teile(b)
    for x, y in zip(ta, tb):
        if x == y:
            continue
        if isinstance(x, int) and isinstance(y, int):
            return (x > y) - (x < y)
        return (str(x) > str(y)) - (str(x) < str(y))
    return (len(ta) > len(tb)) - (len(ta) < len(tb))


def main():
    suite, cache, *pakete = sys.argv[1:]
    os.makedirs(cache, exist_ok=True)
    gesucht = set(pakete)
    bestes = {}
    for s in (suite, f"{suite}-updates", f"{suite}-security"):
        summen = release_pruefen(s, cache)
        for bereich in BEREICHE:
            name = f"{bereich}/binary-amd64/Packages.xz"
            roh = laden(f"{ARCHIV}/dists/{s}/{name}")
            if sha256(roh) != summen.get(name):
                sys.exit(f"Prüfsumme falsch: {s}/{name}")
            for block in lzma.decompress(roh).decode().split("\n\n"):
                f = dict(re.findall(r"^([A-Za-z0-9-]+): (.*)$", block, re.M))
                p = f.get("Package")
                if p in gesucht and (p not in bestes or vergleich(f["Version"], bestes[p]["Version"]) > 0):
                    bestes[p] = f
    fehlt = gesucht - set(bestes)
    if fehlt:
        sys.exit("nicht gefunden: " + ", ".join(sorted(fehlt)))
    for p in pakete:
        f = bestes[p]
        ziel = os.path.join(cache, os.path.basename(f["Filename"]))
        if not (os.path.exists(ziel) and sha256(open(ziel, "rb").read()) == f["SHA256"]):
            daten = laden(f"{ARCHIV}/{f['Filename']}")
            if sha256(daten) != f["SHA256"]:
                sys.exit(f"Prüfsumme falsch: {f['Filename']}")
            open(ziel, "wb").write(daten)
        print(p, ziel)


if __name__ == "__main__":
    main()
