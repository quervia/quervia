"""Germany-wide street graphs for bicycles and cars: GraphHopper imports them from the Geofabrik extract, and every release that
uses a graph shares it."""

import json
import os
import shutil
import subprocess
import time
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
CONFIGS = {"bicycle": "bicycle.yml", "car": LANDMARKS_CONFIG}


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


def import_graph(kind, source, graph, name):
    limits = LIMITS[kind]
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
