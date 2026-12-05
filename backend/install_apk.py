#!/usr/bin/env python3
"""Puts a tester APK on quervia.de/app (docs/release.md). Runs on the server, reads a tar from stdin.

    ssh root@HOST 'python3 /opt/open-maps/backend/install_apk.py' < apk.tar

The tar is what scripts/publish-apk.sh packs: quervia-<version>.apk, its .sha256 and latest.json (scripts/release-apk.sh).
Everything is checked before anything is visible: names, the checksum against the file and latest.json, the size.
latest.json moves last, so the page (web/src/download.ts) names the new version only once its APK is complete. The
previous APK stays so a running download does not break; older ones, all uploaded by this script, are removed.
"""

from __future__ import annotations

import hashlib
import json
import os
import re
import shutil
import sys
import tarfile
import tempfile
from pathlib import Path

DOWNLOADS = Path(os.environ.get("QUERVIA_DOWNLOADS", "/opt/open-maps/web/downloads"))
NAME = re.compile(r"^quervia-[0-9A-Za-z.+-]{1,40}\.apk$")
# A whole APK is around 50 MB; anything far above is not one.
MAX_BYTES = 500_000_000


class Refused(Exception):
    pass


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as file:
        for block in iter(lambda: file.read(1 << 20), b""):
            digest.update(block)
    return digest.hexdigest()


def unpack(stream, into: Path) -> None:
    """Only plain files with the expected names, nothing else from the archive reaches the disk."""
    with tarfile.open(fileobj=stream, mode="r|") as archive:
        for member in archive:
            name = member.name.removeprefix("./")
            if member.isdir() and name in ("", "."):
                continue
            if (
                not member.isfile()
                or "/" in name
                or not (NAME.match(name) or NAME.match(name.removesuffix(".sha256")) or name == "latest.json")
            ):
                raise Refused(f"unerwarteter Eintrag im Archiv: {member.name!r}")
            if member.size > MAX_BYTES:
                raise Refused(f"{name} ist mit {member.size} Bytes zu groß")
            source = archive.extractfile(member)
            with (into / name).open("wb") as target:
                shutil.copyfileobj(source, target)


def check(folder: Path) -> dict:
    try:
        release = json.loads((folder / "latest.json").read_text(encoding="utf-8"))
    except (OSError, ValueError) as error:
        raise Refused(f"latest.json fehlt oder ist kein JSON: {error}") from error
    file = release.get("file")
    if not isinstance(file, str) or not NAME.match(file) or file != f"quervia-{release.get('version')}.apk":
        raise Refused(f"latest.json nennt keine passende APK: {file!r}")
    apk = folder / file
    if not apk.is_file():
        raise Refused(f"{file} fehlt im Archiv")
    actual = sha256(apk)
    try:
        listed = (folder / f"{file}.sha256").read_text(encoding="utf-8").split()
    except OSError:
        raise Refused(f"{file}.sha256 fehlt im Archiv") from None
    if listed != [actual, file]:
        raise Refused(f"{file} passt nicht zu {file}.sha256")
    if release.get("sha256") != actual:
        raise Refused("latest.json nennt eine andere SHA-256")
    if release.get("bytes") != apk.stat().st_size:
        raise Refused("latest.json nennt eine andere Größe")
    if not isinstance(release.get("versionCode"), int) or not re.fullmatch(r"\d{4}-\d{2}-\d{2}", str(release.get("date"))):
        raise Refused("latest.json ohne versionCode oder Datum")
    return release


def previous_file() -> str | None:
    try:
        file = json.loads((DOWNLOADS / "latest.json").read_text(encoding="utf-8")).get("file")
    except (OSError, ValueError, AttributeError):
        return None
    return file if isinstance(file, str) and NAME.match(file) else None


def install(stream) -> dict:
    DOWNLOADS.mkdir(parents=True, exist_ok=True)
    DOWNLOADS.chmod(0o755)
    # A hidden folder next to the published files: the proxy never serves it (backend/Caddyfile, hide .*), and the
    # final moves stay on one file system.
    with tempfile.TemporaryDirectory(prefix=".upload-", dir=DOWNLOADS) as temporary:
        upload = Path(temporary)
        unpack(stream, upload)
        release = check(upload)
        keep = {release["file"], previous_file()}
        for name in (release["file"], f"{release['file']}.sha256", "latest.json"):
            (upload / name).chmod(0o644)
            os.replace(upload / name, DOWNLOADS / name)
    for apk in DOWNLOADS.glob("quervia-*.apk"):
        if apk.name not in keep and NAME.match(apk.name):
            apk.unlink()
            (DOWNLOADS / f"{apk.name}.sha256").unlink(missing_ok=True)
    if sha256(DOWNLOADS / release["file"]) != release["sha256"]:
        raise Refused("nach dem Verschieben stimmt die SHA-256 nicht mehr")
    return release


def main() -> int:
    try:
        release = install(sys.stdin.buffer)
    except (Refused, tarfile.TarError) as error:
        print(f"FEHLER: {error}", file=sys.stderr)
        return 1
    print(f"{release['file']} ({release['bytes']} Bytes, SHA-256 {release['sha256']}) liegt in {DOWNLOADS}")
    print("Dateien:", " ".join(sorted(path.name for path in DOWNLOADS.iterdir() if not path.name.startswith("."))))
    print("install-ok")
    return 0


if __name__ == "__main__":
    sys.exit(main())
