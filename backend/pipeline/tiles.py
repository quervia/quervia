"""World map tiles: OpenFreeMap's planet runs, downloaded once and linked into every release that uses a run."""

import gzip
import json
import math
import struct
import subprocess

from pipeline import Rejected, docker, sources, store

WORLD_INDEX = "https://btrfs.openfreemap.com/dirs.txt"
WORLD_RUNS = "https://btrfs.openfreemap.com/areas/planet"
WORLD_LICENSE = "ODbL 1.0, © OpenMapTiles © OpenStreetMap contributors, built by OpenFreeMap"
WORLD_LAYERS = {"water", "landcover", "landuse", "boundary", "transportation", "transportation_name", "place", "building", "poi"}
PMTILES_IMAGE = "protomaps/go-pmtiles:v1.31.2@sha256:06574f01f55a78f78f887bc7ebf729a5c093c0d6e17d9876300cfcb0758b59d3"
PMTILES_HEADER = "<7sBQQQQQQQQQQQBBBBBBiiiiBii"
GZIP = 2
VECTOR_TILES = 1


def tile_of(lat, lon, zoom):
    scale = 2**zoom
    x = int((lon + 180) / 360 * scale)
    y = int((1 - math.log(math.tan(math.radians(lat)) + 1 / math.cos(math.radians(lat))) / math.pi) / 2 * scale)
    return x, y


def check_pmtiles(path, whole_world=True):
    """Header and layer list of a PMTiles v3 archive, so a cut-off, foreign or wrongly scoped file never becomes a release."""
    try:
        with open(path, "rb") as stream:
            fields = struct.unpack(PMTILES_HEADER, stream.read(struct.calcsize(PMTILES_HEADER)))
            magic, version, metadata_offset, metadata_length = fields[0], fields[1], fields[4], fields[5]
            addressed, compression, tile_type, minzoom, maxzoom = fields[10], fields[14], fields[16], fields[17], fields[18]
            bounds = [value / 1e7 for value in fields[19:23]]
            stream.seek(metadata_offset)
            metadata = stream.read(metadata_length)
        metadata = json.loads(gzip.decompress(metadata) if compression == GZIP else metadata)
    except (OSError, struct.error, ValueError, EOFError) as error:
        raise Rejected(f"tiles unreadable: {error}") from None
    if magic != b"PMTiles" or version != 3 or tile_type != VECTOR_TILES:
        raise Rejected("tiles are not a PMTiles v3 vector archive")
    layers = {layer.get("id") for layer in metadata.get("vector_layers", [])}
    if minzoom != 0 or maxzoom < 14 or not layers >= WORLD_LAYERS:
        raise Rejected(f"tiles cover zoom {minzoom}-{maxzoom}, layers missing: {sorted(WORLD_LAYERS - layers)}")
    if whole_world and (bounds[0] > -179.9 or bounds[1] > -85 or bounds[2] < 179.9 or bounds[3] < 85 or addressed < 100_000_000):
        raise Rejected(f"tiles cover only {bounds} with {addressed} tiles")
    if path.stat().st_size < 1_000_000 or addressed < 1_000:
        raise Rejected(f"only {addressed} tiles")
    return {"minzoom": minzoom, "maxzoom": maxzoom, "bounds": bounds, "addressedTiles": addressed, "osmDate": metadata.get("osm_date")}


def latest_world_run():
    runs = sorted(line.rsplit("/", 1)[-1] for line in sources.fetch(WORLD_INDEX).decode().split() if line.startswith("areas/planet/"))
    for run_id in reversed(runs):
        try:
            sources.fetch(f"{WORLD_RUNS}/{run_id}/done")
            return run_id
        except Rejected:
            continue
    raise Rejected("no finished world tiles run")


def cut(run_id, url, box):
    """Only for machines without room for the planet: a bounding box cut from the same run over HTTP range requests."""
    target = store.WORLD / f"{run_id}-{box.replace(',', '_')}.pmtiles"
    if not target.exists():
        print(f"Extracting world tiles {run_id} for {box}", flush=True)
        temporary = target.with_name(target.name + ".download")
        command = ["docker", "run", "--rm", "--log-driver", "none", "-v", f"{store.WORLD}:/world", PMTILES_IMAGE, "extract", url]
        try:
            docker.run([*command, f"/world/{temporary.name}", f"--bbox={box}", "--maxzoom=14"], capture_output=True)
        except subprocess.CalledProcessError:
            temporary.unlink(missing_ok=True)
            raise Rejected("world tiles extract failed") from None
        temporary.replace(target)
    return target, sources.sha256(target)


def planet(run_id, url):
    """The whole run, downloaded and checked against the run's SHA256SUMS."""
    lines = sources.fetch(f"{WORLD_RUNS}/{run_id}/SHA256SUMS").decode().splitlines()
    sums = {name: digest for digest, name in (line.split() for line in lines if line.strip())}
    target, expected = store.WORLD / f"{run_id}.pmtiles", sums.get("tiles.pmtiles")
    if not expected:
        raise Rejected(f"world tiles run {run_id} has no checksum")
    if target.exists():
        if sources.sha256(target) != expected:
            target.unlink()
            raise Rejected(f"removed cached world tiles {target} because they do not match their checksum")
    else:
        print(f"Downloading world tiles {run_id}", flush=True)
        temporary = target.with_name(target.name + ".download")
        sources.download(url, temporary)
        if sources.sha256(temporary) != expected:
            temporary.unlink()
            raise Rejected(f"world tiles {run_id} do not match their checksum")
        temporary.replace(target)
    return target, expected


def world_tiles(box=None):
    """The newest finished OpenFreeMap planet run, or the bounding box W,S,E,N of it; returns the file and what the manifest
    records of it."""
    run_id = latest_world_run()
    url = f"{WORLD_RUNS}/{run_id}/tiles.pmtiles"
    store.WORLD.mkdir(parents=True, exist_ok=True)
    target, expected = cut(run_id, url, box) if box else planet(run_id, url)
    info = check_pmtiles(target, whole_world=not box)
    return target, {
        "file": "world.pmtiles",
        "source": "OpenFreeMap",
        "run": run_id,
        "url": url,
        "license": WORLD_LICENSE,
        "extract": box,
        "sha256": expected,
        "bytes": target.stat().st_size,
        **info,
    }


def active_world(active, current):
    """The map does not need to follow weekly; reusing the active world tiles avoids an 87 GB download."""
    tiles = current.get("tiles", {})
    if tiles.get("file") == "world.pmtiles" and not tiles.get("extract"):
        path = store.RELEASES / active / "world.pmtiles"
        if not tiles.get("sha256") or sources.sha256(path) != tiles["sha256"]:
            raise Rejected(f"world tiles of {active} do not match their checksum")
        return path, tiles
    return None
