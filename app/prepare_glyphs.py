"""Bundle the map's label glyphs into the app so no font CDN is contacted at runtime.

Public bulk download with a pinned checksum. Only Latin ranges carry glyphs; every other range gets an empty but valid
PBF, so MapLibre never sees a missing resource for rare characters.
"""

import hashlib
import io
import sys
import urllib.request
import zipfile
from pathlib import Path

URL = "https://github.com/openmaptiles/fonts/releases/download/v2.0/noto-sans.zip"
SHA256 = "d117316544b43a5dde7ee761b36e17701e9f85574e181d76a74814240fdbaf34"
LICENSE_URL = "https://raw.githubusercontent.com/notofonts/latin-greek-cyrillic/main/OFL.txt"
FONTS = ("Noto Sans Regular", "Noto Sans Bold")
# Basic Latin to Latin Extended-B, Latin Extended Additional, General Punctuation (dashes, German quotes).
WITH_GLYPHS = {0, 256, 512, 7680, 8192}
TARGET = Path(__file__).resolve().parent / "src/main/assets/glyphs"


def empty_range(font, start):
    def field(number, value):
        data = value.encode() if isinstance(value, str) else value
        return bytes([number << 3 | 2, len(data)]) + data

    return field(1, field(1, font) + field(2, f"{start}-{start + 255}"))


def main():
    archive = urllib.request.urlopen(URL, timeout=120).read()
    if hashlib.sha256(archive).hexdigest() != SHA256:
        sys.exit("Glyph archive checksum mismatch")
    with zipfile.ZipFile(io.BytesIO(archive)) as fonts:
        for font in FONTS:
            folder = TARGET / font
            folder.mkdir(parents=True, exist_ok=True)
            for start in range(0, 65536, 256):
                name = f"{start}-{start + 255}.pbf"
                data = fonts.read(f"{font}/{name}") if start in WITH_GLYPHS else empty_range(font, start)
                (folder / name).write_bytes(data)
    (TARGET / "OFL.txt").write_bytes(urllib.request.urlopen(LICENSE_URL, timeout=60).read())
    print(f"Glyphs for {', '.join(FONTS)} written to {TARGET}")


if __name__ == "__main__":
    main()
