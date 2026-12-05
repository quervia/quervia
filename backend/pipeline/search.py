"""The search index: Photon imports GraphHopper's dump of Germany into a Docker volume of the release's own."""

import contextlib
import subprocess
import threading

from pipeline import Rejected, docker, sources

PHOTON_IMAGE = "open-maps-photon:1.3.0"
# OSM tags of the search dump that Photon keeps for the place view; the gateway reads them in server.place_details.
PLACE_DETAIL_TAGS = ("opening_hours", "phone", "contact:phone", "website", "contact:website", "wheelchair")
# The export of 21.11.2026 held 27.6 million places (Köln–Bonn alone 1.5 million); far fewer means it is cut off or changed.
MIN_SEARCH_PLACES = 20_000_000
IMPORT_HOURS = 3


def counted_places(lines):
    """Passes the dump through unchanged; returns how many places it held."""
    kept = 0
    for line in lines:
        kept += b'"type":"Place"' in line[:40]
        yield line
    return kept


def search_import_command(volume, name):
    """Photon keeps none of the dump's other OSM tags unless asked; only those the place view shows are kept."""
    return [
        *docker.offline(name, "8g", "8", stdin=True),
        "-e",
        "JAVA_TOOL_OPTIONS=-Xmx5g -XX:-HeapDumpOnOutOfMemoryError",
        "-v",
        f"{volume}:/photon",
        PHOTON_IMAGE,
        "import",
        "-import-file",
        "-",
        "-languages",
        "de,en",
        "-extra-tags",
        ",".join(PLACE_DETAIL_TAGS),
        "-data-dir",
        "/photon",
    ]


def feed(unpack, importer):
    """Pipes the unpacked dump into the importer; returns how many places it held."""
    places = counted_places(unpack.stdout)
    try:
        while True:
            importer.stdin.write(next(places))
    except StopIteration as done:
        return done.value
    except BrokenPipeError:
        raise Rejected("search import stopped") from None
    finally:
        unpack.stdout.close()
        with contextlib.suppress(BrokenPipeError):
            importer.stdin.close()


def import_search(folder, volume, name, timeout=IMPORT_HOURS * 3600):
    """Photon index of the whole dump into a fresh volume, without any network."""
    docker.build_image(PHOTON_IMAGE, "photon.Dockerfile")
    docker.run(["docker", "volume", "create", volume], capture_output=True)
    unpack = subprocess.Popen(["zstd", "-dc", str(folder / sources.SEARCH_SOURCE)], stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
    importer = subprocess.Popen(
        search_import_command(volume, name), stdin=subprocess.PIPE, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL
    )
    timer = threading.Timer(timeout, lambda: subprocess.run(["docker", "rm", "-f", name], capture_output=True))
    timer.start()
    try:
        kept = feed(unpack, importer)
        if unpack.wait() != 0:
            raise Rejected("search dump unreadable")
        if importer.wait() != 0:
            raise Rejected("search import failed")
    finally:
        timer.cancel()
        unpack.kill()
        importer.kill()
    if kept < MIN_SEARCH_PLACES:
        raise Rejected(f"only {kept} places in the search dump")
    return kept


def volume_bytes(volume):
    result = subprocess.run(
        ["docker", "run", "--rm", "--network", "none", "--entrypoint", "du", "-v", f"{volume}:/v:ro", PHOTON_IMAGE, "-sb", "/v"],
        capture_output=True,
        text=True,
    )
    return int(result.stdout.split()[0]) if result.returncode == 0 and result.stdout else None


def reusable_search(active, current):
    # Releases from before Photon carry a Nominatim volume the search service can no longer read.
    return bool(active and current.get("searchVolume") and current.get("images", {}).get("photon") == PHOTON_IMAGE)
