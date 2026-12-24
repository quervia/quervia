"""The public bulk downloads a release is built from: where they come from, how they are fetched and checked."""

import hashlib
import http.client
import json
import os
import re
import shutil
import time
import urllib.error
import urllib.request
import zlib
from datetime import UTC, datetime
from email.utils import parsedate_to_datetime
from pathlib import Path

from protobuf import fields as protobuf_fields

from pipeline import Rejected, feeds, store

# MOTIS plans on Germany's streets; timetable-only releases take the extract over.
GERMANY_OSM_SOURCE = "germany.osm.pbf"
SEARCH_SOURCE = "search.jsonl.zst"
DELFI_URL = "https://www.opendata-oepnv.de/ht/de/datensaetze/sharing?tx_vrrkit_view%5Bsharing%5D=eyJkYXRhc2V0IjoiZGV1dHNjaGxhbmR3ZWl0ZS1zb2xsZmFocnBsYW5kYXRlbi1ndGZzIn0"
GERMANY_OSM = {"url": "https://download.geofabrik.de/europe/germany-latest.osm.pbf", "license": "ODbL 1.0, © OpenStreetMap contributors"}
SOURCES = {
    # GraphHopper's weekly Photon export of Germany; the search takes all of it.
    SEARCH_SOURCE: {
        "url": "https://download1.graphhopper.com/public/europe/germany/photon-dump-germany-1.0-latest.jsonl.zst",
        "license": "ODbL 1.0, © OpenStreetMap contributors, Photon-Export von GraphHopper",
    },
    **{
        f"gtfs-de-{feed}.zip": {
            "url": f"https://download.gtfs.de/germany/{feed}_free/latest.zip",
            "license": "CC BY 4.0, gtfs.de, Daten bereitgestellt von DELFI e.V.",
        }
        for feed in feeds.TRANSIT_FEEDS
    },
    # opendata-oepnv.de's sharing link answers 303 with the newest weekly file (<YYYYMMDD>_fahrplaene_gesamtdeutschland_gtfs.zip).
    feeds.DELFI_SOURCE: {"url": DELFI_URL, "license": "CC BY 4.0, DELFI e.V."},
    # The VRS' timetable without regional trains, renewed every night.
    feeds.VRS_SOURCE: {
        "url": "https://download.vrs.de/gtfs/google_transit_goR.zip",
        "license": "Datenlizenz Deutschland Zero 2.0, Verkehrsverbund Rhein-Sieg GmbH",
    },
    GERMANY_OSM_SOURCE: GERMANY_OSM,
}
# Downloads whose publisher puts an MD5 sum next to them.
CHECKSUMMED = (SEARCH_SOURCE, GERMANY_OSM_SOURCE)
# Downloads a release is built without when they fail, and what each may cost at most: a server that sends slowly or without end must
# not hold up the timetable. The VRS' feed had 38 MB in December 2026.
OPTIONAL = {feeds.VRS_SOURCE: {"attempts": 2, "seconds": 600, "most": 200_000_000}}
# How long such a download waits for a silent server, and any download before the next attempt.
SILENCE, RETRY_AFTER = 60, 30
# The download hosts sit behind Cloudflare, which turns away Python's default user agent.
USER_AGENT = "open-maps-data-release"


def fetch(url):
    try:
        with urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": USER_AGENT}), timeout=60) as response:
            return response.read()
    except (OSError, urllib.error.URLError) as error:
        raise Rejected(f"{url}: {error}") from None


def receive(response, stream, url, deadline, most):
    """Copies a response until the deadline (time.monotonic) and up to most bytes; read1 returns as soon as anything arrives, and
    fails after SILENCE seconds without."""
    block = None
    while block != b"":
        block = response.read1(1 << 20)
        stream.write(block)
        if time.monotonic() > deadline:
            raise Rejected(f"{url}: too slow, {stream.tell()} bytes so far")
        if stream.tell() > most:
            raise Rejected(f"{url}: more than {most} bytes")


def download(url, target, attempts=5, seconds=None, most=None):
    """A CDN may end a ~90 GB stream early without an error.
    Resume with a strong ETag or Last-Modified, otherwise restart from zero.

    With seconds and most, it is Rejected when it takes longer in all or is larger. Returns the server's Last-Modified header, if
    any."""
    deadline = time.monotonic() + seconds if seconds else None
    temporary = target if target.name.endswith(".download") else target.with_suffix(target.suffix + ".download")
    metadata = temporary.with_name(temporary.name + ".json")
    resume = json.loads(metadata.read_text()) if metadata.exists() else {}
    if resume.get("url") != url:
        resume = {}
    for attempt in range(1, attempts + 1):
        offset = temporary.stat().st_size if temporary.exists() else 0
        total = resume.get("total")
        headers = {"User-Agent": USER_AGENT}
        if offset and resume.get("validator") and (total is None or offset < total):
            headers.update({"Range": f"bytes={offset}-", "If-Range": resume["validator"]})
        try:
            timeout = SILENCE if deadline else 600
            with urllib.request.urlopen(urllib.request.Request(url, headers=headers), timeout=timeout) as response:
                if response.status == 206:
                    span = re.fullmatch(r"bytes (\d+)-(\d+)/(\d+)", response.headers.get("Content-Range", ""))
                    if "Range" not in headers or not span or int(span[1]) != offset or not offset <= int(span[2]) < int(span[3]):
                        raise Rejected(f"{url}: invalid Content-Range for offset {offset}")
                    previous_total = total
                    total = int(span[3])
                    if previous_total is not None and total != previous_total:
                        resume = {}
                        metadata.unlink(missing_ok=True)
                        continue
                    mode = "ab"
                elif response.status == 200:
                    length = response.headers.get("Content-Length")
                    total = int(length) if length and length.isascii() and length.isdecimal() else None
                    modified = response.headers.get("Last-Modified")
                    etag = response.headers.get("ETag", "")
                    validator = etag if etag and not etag.startswith("W/") else modified
                    resume = {"url": url, "validator": validator, "modified": modified}
                    mode = "wb"
                else:
                    raise Rejected(f"{url}: unexpected HTTP status {response.status}")
                resume["total"] = total
                with temporary.open(mode) as stream:
                    store.write_atomically(metadata, json.dumps(resume))
                    if deadline:
                        receive(response, stream, url, deadline, most)
                    else:
                        shutil.copyfileobj(response, stream, 1 << 20)
        except (OSError, urllib.error.URLError, http.client.HTTPException) as error:
            reset_range = isinstance(error, urllib.error.HTTPError) and error.code == 416
            if reset_range:
                resume = {}
                metadata.unlink(missing_ok=True)
            if attempt == attempts or (deadline and time.monotonic() + RETRY_AFTER > deadline):
                raise
            if not reset_range:
                time.sleep(RETRY_AFTER)
            continue
        if total is None or temporary.stat().st_size == total:
            break
    else:
        raise Rejected(f"{url}: received {temporary.stat().st_size} of {total} bytes after {attempts} attempts")
    metadata.unlink(missing_ok=True)
    if temporary != target:
        temporary.replace(target)
    return resume["modified"]


def published(url, since=None):
    """Last-Modified of a source as its server announces it now, without downloading it; unchanged when it answers 304."""
    headers = {"User-Agent": USER_AGENT, **({"If-Modified-Since": since} if since else {})}
    try:
        with urllib.request.urlopen(urllib.request.Request(url, method="HEAD", headers=headers), timeout=60) as response:
            return response.headers.get("Last-Modified")
    except urllib.error.HTTPError as error:
        if error.code == 304 and since:
            return since
        raise Rejected(f"{url}: {error}") from None
    except (OSError, urllib.error.URLError) as error:
        raise Rejected(f"{url}: {error}") from None


def http_date(value):
    try:
        return parsedate_to_datetime(value) if value else None
    except (TypeError, ValueError):
        return None


def sha256(path):
    with open(path, "rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def md5(path):
    with open(path, "rb") as stream:
        return hashlib.file_digest(stream, "md5").hexdigest()


def described(source, path, modified):
    """A downloaded or copied source as the manifest records it."""
    return {
        **source,
        "sha256": sha256(path),
        "bytes": path.stat().st_size,
        "retrievedAt": datetime.now(UTC).isoformat(),
        "lastModified": modified,
    }


def obtain(name, source, folder, inputs=None):
    """One source into the release folder: copied from inputs, or downloaded and checked against its MD5 where the publisher
    has one. Returns its Last-Modified, None for a copy."""
    if inputs:
        shutil.copyfile(Path(inputs) / name, folder / name)
        return None
    print(f"Downloading public bulk data: {name}", flush=True)
    modified = download(source["url"], folder / name, **OPTIONAL.get(name, {}))
    if name in CHECKSUMMED:
        expected = fetch(source["url"] + ".md5").split()[0].decode()
        if md5(folder / name) != expected:
            raise Rejected(f"{name} does not match its checksum")
    return modified


def download_all(folder, timetable, inputs=None, base=None):
    """The sources of a release of this timetable into folder; base is (folder, manifest) of a release whose OSM extract and
    search are taken over: its extract is linked and the search dump not fetched at all, since the base's index is reused. A
    base without Germany's extract gives only the search, and Germany's streets are downloaded. Returns what the manifest
    records per source."""
    others = set().union(*feeds.TIMETABLE_SOURCES.values()) - feeds.TIMETABLE_SOURCES[timetable]
    recorded = {}
    for name, source in SOURCES.items():
        if name in others:
            continue
        if base and (name == SEARCH_SOURCE or (name == GERMANY_OSM_SOURCE and (base[0] / name).exists())):
            if (base[0] / name).exists():
                os.link(base[0] / name, folder / name)
            if name in base[1]["sources"]:
                recorded[name] = base[1]["sources"][name]
            continue
        try:
            modified = obtain(name, source, folder, inputs)
        except Exception as error:
            if name not in OPTIONAL:
                raise
            print(f"Building without {name}: {type(error).__name__}: {error}", flush=True)
            for left in folder.glob(f"{name}*"):
                left.unlink()
            continue
        recorded[name] = described(source, folder / name, modified)
    return recorded


def zigzag(value):
    return (value >> 1) ^ -(value & 1)


def inspect_pbf(path):
    """Reads the OSM header block: proves the file is an OSM extract and gives its data timestamp and bounding box."""
    try:
        with open(path, "rb") as stream:
            header = stream.read(int.from_bytes(stream.read(4), "big"))
            blob_header = dict(protobuf_fields(header))
            if blob_header.get(1) != b"OSMHeader":
                raise ValueError("no OSM header")
            blob = dict(protobuf_fields(stream.read(blob_header[3])))
            block = zlib.decompress(blob[3]) if 3 in blob else blob[1]
            header_block = dict(protobuf_fields(block))
        if Path(path).stat().st_size < 1_000_000:
            raise ValueError("too small")
    except (OSError, ValueError, KeyError, zlib.error) as error:
        raise Rejected(f"OSM extract unreadable: {error}") from None
    timestamp = header_block.get(32)
    box = {number: zigzag(value) / 1e9 for number, value in protobuf_fields(header_block[1])} if 1 in header_block else {}
    return {
        "replicationTimestamp": datetime.fromtimestamp(timestamp, UTC).isoformat() if timestamp else None,
        "writingProgram": header_block.get(16, b"").decode(errors="replace") or None,
        "bounds": [box[1], box[4], box[2], box[3]] if len(box) == 4 else None,
    }
