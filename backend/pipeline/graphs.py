"""Germany-wide street graphs for bicycles and cars: GraphHopper imports them from the Geofabrik extract, and every release that
uses a graph shares it."""

import gzip
import json
import math
import os
import re
import shutil
import subprocess
import sys
import time
import zlib
from array import array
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
# Heights at 1 arc second (about 30 m) from the terrain tiles of the AWS open data registry, where GraphHopper's skadi
# provider looks: one gzipped file of 3601 x 3601 big-endian 16-bit heights per degree, sea included. In Germany they come
# from SRTM and EU-DEM; the sources ask for attribution (NOTICE).
HEIGHTS = {
    "url": "https://elevation-tiles-prod.s3.amazonaws.com/skadi/",
    "license": "Terrain Tiles (AWS open data): EU-DEM (Copernicus), SRTM (USGS) and others, attribution required",
}
TILE_BYTES = 3601 * 3601 * 2
# EU-DEM and SRTM measure the surface, not the ground: buildings in cities and trees in parks stand up to 30 m above the streets,
# which made flat routes climb. An opening (each height lowered to the least within the window, then raised to the greatest of
# those) removes every bump narrower than the window and keeps slopes and valleys; 11 cells are about 330 m north to south and
# 200 m east to west. Measured effect in docs/hosting.md.
GROUND_WINDOW = 11
# Ferry lines in Germany's extract end beyond its bounds, as far as Oslo and Helsinki; the import needs heights for their ends
# too ([west, south, east, north], measured on the extract of 5.12.2026: 30 tiles, all inside). A ferry ending outside it
# rejects the build with the coordinate it found no height for, and the renewal keeps the previous graph.
FERRY_AREA = (10, 54, 25, 60)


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


def tiles(box):
    """The height tiles covering box ([west, south, east, north]), by their path under HEIGHTS["url"]."""
    west, south, east, north = box
    return [
        f"N{lat:02d}/N{lat:02d}E{lon:03d}.hgt.gz"
        for lat in range(math.floor(south), math.floor(north) + 1)
        for lon in range(math.floor(west), math.floor(east) + 1)
    ]


def heights(bounds):
    """The height tiles covering bounds ([west, south, east, north]) in store.ELEVATION, where the offline import reads them;
    downloaded once, for the heights do not change, and kept only when whole. Returns what the graph's info records of them."""
    west, south, east, north = bounds
    if not (0 <= south <= north < 90 and 0 <= west <= east < 180):
        raise Rejected(f"no height tiles for the bounds {bounds}")
    store.ELEVATION.mkdir(parents=True, exist_ok=True)
    os.chown(store.ELEVATION, docker.UNPRIVILEGED, docker.UNPRIVILEGED)
    names = sorted(set(tiles(bounds)) | set(tiles(FERRY_AREA)))
    for name in names:
        path = store.ELEVATION / Path(name).name
        if path.exists():
            continue
        temporary = path.with_name(path.name + ".download")
        print(f"Downloading public bulk data: heights {path.name}", flush=True)
        try:
            sources.download(HEIGHTS["url"] + name, temporary)
            with gzip.open(temporary) as tile:
                surface = tile.read()
        except (OSError, EOFError, zlib.error) as error:
            raise Rejected(f"height tile {name}: {error}") from None
        finally:
            temporary.unlink(missing_ok=True)
            temporary.with_name(temporary.name + ".json").unlink(missing_ok=True)
        if len(surface) != TILE_BYTES:
            raise Rejected(f"height tile {name} is not {TILE_BYTES} bytes")
        # Not the download's name, which a later download would resume from.
        filtered = path.with_name(path.name + ".ground")
        try:
            filtered.write_bytes(gzip.compress(ground(surface), 6))
            filtered.rename(path)
        finally:
            filtered.unlink(missing_ok=True)
    return {**HEIGHTS, "tiles": len(names), "ground_window": GROUND_WINDOW}


def ground(surface):
    """The big-endian square grid of 16-bit heights surface with every bump narrower than GROUND_WINDOW cells removed; within
    half a window of the edge a bump touching it stays when it reaches further in than that, for the tiles are filtered one by
    one."""
    heights = array("h", surface)
    if sys.byteorder == "little":
        heights.byteswap()
    side = math.isqrt(len(heights))
    result = array("h", spread(spread(heights.tolist(), side, min), side, max))
    if sys.byteorder == "little":
        result.byteswap()
    return result.tobytes()


def spread(grid, side, pick):
    """pick over the GROUND_WINDOW x GROUND_WINDOW cells around each cell of the side x side grid (a row-major list), the edge
    rows and columns repeated beyond it."""
    half = GROUND_WINDOW // 2
    width = side + 2 * half
    rows = [grid[start : start + side] for start in range(0, side * side, side)]
    padded = []
    for row in [rows[0]] * half + rows + [rows[-1]] * half:
        padded += [row[0]] * half + row + [row[-1]] * half
    # After both passes each padded cell holds pick over the window that starts there, which is the window around the cell
    # half a window further on: the grid's own cell at the same row and column.
    windowed = along(along(padded, 1, pick), width, pick)
    return [height for start in range(0, side * width, width) for height in windowed[start : start + side]]


def along(cells, offset, pick):
    """pick over GROUND_WINDOW cells offset apart, starting at each cell; doubling the reach keeps it to four passes in C."""
    reach = 1
    while reach < GROUND_WINDOW:
        shift = min(reach, GROUND_WINDOW - reach) * offset
        # A window running past the end of a padded row or of the grid gives a cell the caller cuts off.
        cells = list(map(pick, cells, cells[shift:] + cells[-shift:]))
        reach += shift // offset
    return cells


def import_graph(kind, source, graph, name, elevation=False):
    limits = LIMITS[kind]
    # The importer reads the heights and writes its converted tiles next to them, which it removes when done.
    mounts = ["-v", f"{store.ELEVATION}:/elevation"] if elevation else []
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
                *mounts,
                GRAPHHOPPER_IMAGE,
                "import",
                f"/opt/{CONFIGS[kind]}",
            ],
            capture_output=True,
        )
    except subprocess.CalledProcessError as error:
        # The importer removes its converted tiles (dem*, 25 MB each) only when it finishes.
        for converted in store.ELEVATION.glob("dem*") if elevation else []:
            converted.unlink()
        raise Rejected(f"{kind} graph build failed: {cause(error)}") from None
    if not (graph / "properties").exists():
        raise Rejected(f"{kind} graph missing")


# A thrown exception as Java prints it, not a stack frame ("at …") that names an exception class.
THROWN = re.compile(r"^\s*(Caused by: )?[\w.$]+(Exception|Error)\b")


def cause(error):
    """The last two exceptions the importer names, such as where it found no height tile and why, or its exit code."""
    lines = (error.stderr or b"").decode(errors="replace").splitlines() + (error.stdout or b"").decode(errors="replace").splitlines()
    named = [line.strip() for line in lines if THROWN.match(line)]
    return " / ".join(named[-2:])[:500] if named else f"exit code {error.returncode}"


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
        seconds = {"download": round(time.monotonic() - started)}
        docker.build_image(GRAPHHOPPER_IMAGE, "graphhopper.Dockerfile")
        # The importer runs unprivileged; GraphHopper also needs to write its lock file there when serving.
        os.chown(graph, docker.UNPRIVILEGED, docker.UNPRIVILEGED)
        started = time.monotonic()
        with docker.Peaks(folder) as peaks:
            peaks.names.add(name)
            import_graph(kind, source, graph, name, elevation=bool(elevation))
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
