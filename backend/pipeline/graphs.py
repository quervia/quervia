"""Germany-wide street graphs for bicycles and cars: GraphHopper imports them from the Geofabrik extract, and every release that
uses a graph shares it."""

import json
import math
import os
import shutil
import subprocess
import time
import urllib.error
import urllib.request
from datetime import UTC, datetime, timedelta
from pathlib import Path

from pipeline import Rejected, docker, sources, store

GRAPHHOPPER_IMAGE = "open-maps-graphhopper:11.1"
AREAS = {"bicycle": "Deutschland", "car": "Deutschland"}
# Streets change slowly and a graph takes about 20 minutes and 12 GB to build, so the nightly refresh renews it monthly.
MAX_AGE = timedelta(days=27)
# The car graph is imported into mapped files: measured 70 minutes with 5.4 GiB in the heap and 4.2 GiB of page cache the kernel
# can drop, against 65 minutes and 10.5 GiB in the heap (26.11.2026), so the live services keep more room while it builds.
LIMITS = {
    "bicycle": {"memory": "16g", "java": "-Xmx13g"},
    "car": {"memory": "10g", "java": "-Xmx6g -Ddw.graphhopper.graph.dataaccess.default_type=MMAP"},
}


# Car graphs are built with landmarks, so the gateway can plan around closures (graphs measured 7.12.2026: 37 minutes and
# 1.1 GB more, 4 GiB at the peak).
LANDMARKS_CONFIG = "car-landmarks.yml"
# Bicycle graphs are built with heights, so a route goes around a climb when that is quicker and says how far it climbs.
ELEVATION_CONFIG = "bicycle-elevation.yml"
CONFIGS = {"bicycle": ELEVATION_CONFIG, "car": LANDMARKS_CONFIG}
# NASA's SRTM heights at 1 arc second, mirrored by OpenTopography, where GraphHopper's srtmgl1 provider looks: one file of
# 3601 x 3601 big-endian 16-bit heights per degree. Tiles that are all sea do not exist (404).
SRTM = {
    "url": "https://cloud.sdsc.edu/v1/AUTH_opentopography/Raster/SRTM_GL1/SRTM_GL1_srtm/North/North_30_60/",
    "license": "public domain, NASA SRTM GL1 via OpenTopography",
}
TILE_BYTES = 3601 * 3601 * 2


def extract(kind, source, inputs=None):
    """Germany's OSM extract for a graph at source, copied from inputs or downloaded; returns what the graph's info records of it
    and of its OSM header."""
    if inputs:
        shutil.copyfile(Path(inputs) / source.name, source)
        modified = None
    else:
        print(f"Downloading public bulk data: Germany for the {kind} graph", flush=True)
        modified = sources.download(sources.GERMANY_OSM["url"], source)
    details = sources.described(sources.GERMANY_OSM, source, modified)
    osm = sources.inspect_pbf(source)
    if not osm["bounds"]:
        raise Rejected(f"{kind} extract names no bounding box")
    return details, osm


def tile_name(lat, lon):
    return f"N{lat:02d}E{lon:03d}.hgt"


def heights(bounds):
    """The SRTM tiles covering bounds ([west, south, east, north]) in store.ELEVATION, where the offline import reads them;
    downloaded once, for the heights do not change. A tile of sea is kept as a file of zeros (sea level, sparse on disk), so
    GraphHopper finds every tile and never reaches for the network. Returns what the graph's info records of them."""
    west, south, east, north = bounds
    if not (30 <= south <= north < 60 and 0 <= west <= east < 180):
        raise Rejected(f"no SRTM tiles for the bounds {bounds}")
    store.ELEVATION.mkdir(parents=True, exist_ok=True)
    names = [
        tile_name(lat, lon)
        for lat in range(math.floor(south), math.floor(north) + 1)
        for lon in range(math.floor(west), math.floor(east) + 1)
    ]
    for name in names:
        path = store.ELEVATION / name
        if path.exists() and path.stat().st_size == TILE_BYTES:
            continue
        temporary = path.with_suffix(".download")
        try:
            urllib.request.urlopen(
                urllib.request.Request(SRTM["url"] + name, method="HEAD", headers={"User-Agent": sources.USER_AGENT}), timeout=60
            ).close()
        except urllib.error.HTTPError as error:
            if error.code != 404:
                raise Rejected(f"SRTM tile {name}: {error}") from None
            with temporary.open("wb") as stream:
                stream.truncate(TILE_BYTES)
        except OSError as error:
            raise Rejected(f"SRTM tile {name}: {error}") from None
        else:
            print(f"Downloading public bulk data: SRTM heights {name}", flush=True)
            sources.download(SRTM["url"] + name, temporary)
            if temporary.stat().st_size != TILE_BYTES:
                temporary.unlink()
                raise Rejected(f"SRTM tile {name} is not {TILE_BYTES} bytes")
        temporary.rename(path)
    # A file of zeros written for sea takes no blocks on disk.
    return {**SRTM, "tiles": len(names), "sea": [name for name in names if (store.ELEVATION / name).stat().st_blocks == 0]}


def import_graph(kind, source, graph, name):
    limits = LIMITS[kind]
    # The importer reads the heights and writes its converted tiles next to them, which it removes when done.
    elevation = ["-v", f"{store.ELEVATION}:/elevation"] if CONFIGS[kind] == ELEVATION_CONFIG else []
    try:
        docker.run(
            [
                *docker.offline(name, limits["memory"], "8"),
                "-e",
                f"JAVA_TOOL_OPTIONS={limits['java']} -XX:-HeapDumpOnOutOfMemoryError",
                "-v",
                f"{source}:/source/{kind}.osm.pbf:ro",
                "-v",
                f"{graph}:/graph",
                *elevation,
                GRAPHHOPPER_IMAGE,
                "import",
                f"/opt/{CONFIGS[kind]}",
            ],
            capture_output=True,
        )
    except subprocess.CalledProcessError:
        raise Rejected(f"{kind} graph build failed") from None
    if not (graph / "properties").exists():
        raise Rejected(f"{kind} graph missing")


def street_graph(kind, inputs=None):
    """A new Germany-wide bicycle or car graph from the Geofabrik extract, built without network; returns its info."""
    graph_id = datetime.now(UTC).strftime("%Y%m%dT%H%M%SZ")
    folder = store.graph_folder(kind) / f"{graph_id}.partial"
    source, graph, name = folder / f"{kind}.osm.pbf", folder / "graph", f"om-{kind}-{graph_id.lower()}"
    graph.mkdir(parents=True)
    try:
        started = time.monotonic()
        details, osm = extract(kind, source, inputs)
        elevation = heights(osm["bounds"]) if CONFIGS[kind] == ELEVATION_CONFIG else None
        if elevation:
            os.chown(store.ELEVATION, docker.UNPRIVILEGED, docker.UNPRIVILEGED)
        seconds = {"download": round(time.monotonic() - started)}
        docker.build_image(GRAPHHOPPER_IMAGE, "graphhopper.Dockerfile")
        # The importer runs unprivileged; GraphHopper also needs to write its lock file there when serving.
        os.chown(graph, docker.UNPRIVILEGED, docker.UNPRIVILEGED)
        started = time.monotonic()
        with docker.Peaks(folder) as peaks:
            peaks.names.add(name)
            import_graph(kind, source, graph, name)
        seconds["graph"] = round(time.monotonic() - started)
        source.unlink()
        info = {
            "graph": graph_id,
            "area": AREAS[kind],
            "source": details,
            "osm": osm,
            "bounds": osm["bounds"],
            "image": GRAPHHOPPER_IMAGE,
            **({"landmarks": True} if CONFIGS[kind] == LANDMARKS_CONFIG else {}),
            **({"elevation": elevation} if elevation else {}),
            "build": {"seconds": seconds, "peakMemoryBytes": peaks.memory, "graphBytes": docker.folder_bytes(graph)},
        }
        (folder / "info.json").write_text(json.dumps(info, indent=2, ensure_ascii=False))
        folder.rename(store.graph_folder(kind) / graph_id)
    except BaseException:
        shutil.rmtree(folder, ignore_errors=True)
        raise
    print(f"Built {kind} graph {graph_id} from OSM {osm['replicationTimestamp']}")
    return info


def renewed(kind, current, full, now=None):
    """The active release's bicycle or car graph, renewed in a full refresh once it is MAX_AGE old. A failed renewal keeps the
    old graph: a month-old street network is no reason to hold back new timetables or a new search index."""
    graph = current.get(kind)
    if not graph or not full:
        return graph
    retrieved = graph.get("source", {}).get("retrievedAt")
    if retrieved and (now or datetime.now(UTC)) - datetime.fromisoformat(retrieved) < MAX_AGE:
        return graph
    try:
        return street_graph(kind)
    except (Rejected, subprocess.CalledProcessError, OSError) as reason:
        print(f"Keeping {kind} graph {graph.get('graph')}: {reason}")
        return graph
