"""The transit data of a release: MOTIS imports Germany's streets and the timetable's feeds into the release folder."""

import json
import os
import shutil
import subprocess
from datetime import date

from pipeline import Rejected, docker, feeds, sources, store

MOTIS_IMAGE = "open-maps-motis:2.11.4"
# Germany: measured 7.5 minutes and a 13.2 GiB peak for the import. With the routes' courses 2 h 33 min on 4 threads, within
# the 16g (the cgroup's peak counts the page cache of the written files, it was never killed). DELFI's timetable peaked at
# 15.2 GiB in the probe of 3.12.2026, too close to 16g.
MOTIS_IMPORT_MEMORY = "20g"
MOTIS_IMPORT_CPUS = 8
# gtfs.de's feeds have no shapes.txt, so without route_shapes every ride is a straight line from stop to stop. MOTIS computes
# each route's course along OSM's tracks and roads and keeps it in these files, which also serve as its cache: an import that
# finds them next to the same OSM extract only computes the routes it does not know yet.
ROUTED_SHAPES = "routed_shapes_*"
# MOTIS 2.11.4 (src/import.cc) keeps the cache only if meta/route_shapes.json names the same cache version and OSM hash; it
# deletes it otherwise. Only these keys are taken over: with the base's timetable hash as well, MOTIS would skip the task
# when the timetable did not change and leave the new release without the courses' other files.
ROUTED_SHAPES_META = ("routed_shapes_ver", "osm", "cache_reuse_old_osm_data")
# MOTIS keeps the street data of at most this many rental systems (2.11.4: 50 unless set). With nextbike's 49 systems in Germany
# and Call a Bike there are exactly 50; one more and MOTIS would compute a system's data again on a request and stop keeping
# its minutely updates.
GBFS_CACHE_SIZE = 200
# MOTIS plans with nextbike's systems in Germany and with Call a Bike, which rental-fetch (backend/rental.py) writes into the
# rental volume once a minute. MOTIS reads each provider as one aggregated GBFS feed from its folder there, so the import needs
# none. Call a Bike comes through MobiData BW, whose terms ask to name the NVBW.
RENTAL = {
    "providers": ["nextbike", "callabike"],
    "folder": "/rental",
    "attribution": "Leihräder: nextbike (CC0 1.0); Call a Bike: Daten und Informationen werden durch die Nahverkehrsgesellschaft "
    "Baden-Württemberg mbH (NVBW) zur Verfügung gestellt, MobiData BW, dl-de/by-2-0. Alle Angaben ohne Gewähr",
}


def build_image():
    """Before the downloads, so a broken image costs no 5 GB download."""
    try:
        docker.build_image(MOTIS_IMAGE, "motis.Dockerfile")
    except subprocess.CalledProcessError:
        raise Rejected("transit image build failed") from None


def motis_config(timetable, rental=None):
    """MOTIS' import settings. Paths are where the release folder is mounted, for the import and the transit service alike;
    realtime comes from the own fetcher inside the internal network, per feed. Streets for the walks to and from
    the stops; no tiles and no geocoding, those come from the own tile and search services. With rental, the transit service
    reads rental bicycles from the folder rental-fetch writes; MOTIS copies the config into its data at import, and the server
    reads it from there."""
    first, last = date.fromisoformat(timetable["firstDay"]), date.fromisoformat(timetable["lastDay"])
    datasets = "".join(
        f"    {feed}:\n      path: /release/{feed}.gtfs.zip\n      rt:\n        - url: http://realtime:8080/trip-updates/{feed}\n"
        for feed in feeds.TIMETABLES[feeds.timetable_of({"timetable": timetable})]
    )
    gbfs = (
        "gbfs:\n  feeds:\n"
        + "".join(f"    {provider}:\n      url: {rental['folder']}/{provider}\n" for provider in rental["providers"])
        + f"  update_interval: 60\n  cache_size: {GBFS_CACHE_SIZE}\n"
        if rental
        else ""
    )
    return (
        f"server:\n  port: 8080\n  web_folder: /opt/motis/ui\nosm: /release/{sources.GERMANY_OSM_SOURCE}\ntimetable:\n"
        f"  first_day: {first.isoformat()}\n  num_days: {(last - first).days + 1}\n  with_shapes: true\n  extend_missing_footpaths: true\n"
        f"  route_shapes:\n    mode: missing\n    n_threads: {MOTIS_IMPORT_CPUS}\n"
        f"  datasets:\n{datasets}street_routing: true\nosr_footpath: true\ngeocoding: false\nreverse_geocoding: false\n" + gbfs
    )


def take_over_shapes(shapes, data):
    """Copies the computed route courses of another import (MOTIS appends to them), so that only new routes are computed."""
    meta = json.loads((shapes / "meta" / "route_shapes.json").read_text())
    (data / "meta").mkdir(parents=True)
    (data / "meta" / "route_shapes.json").write_text(json.dumps({key: meta[key] for key in ROUTED_SHAPES_META if key in meta}))
    for source in sorted(shapes.glob(ROUTED_SHAPES)):
        shutil.copyfile(source, data / source.name)
    for path in (data, data / "meta", *data.rglob("*")):
        os.chown(path, docker.UNPRIVILEGED, docker.UNPRIVILEGED)


def motis_import(folder, release, peaks, timetable, rental=None, shapes=None):
    """MOTIS reads the release folder read-only and writes its data to motis/data, without network. shapes is the motis/data
    folder of a release built on the same OSM extract, whose route courses are taken over."""
    work = folder / "motis"
    work.mkdir()
    (work / "config.yml").write_text(motis_config(timetable, rental))
    # The import runs unprivileged like the service.
    os.chown(work, docker.UNPRIVILEGED, docker.UNPRIVILEGED)
    if shapes and (shapes / "meta" / "route_shapes.json").exists():
        take_over_shapes(shapes, work / "data")
    name = f"om-transit-{release.lower()}"
    peaks.names.add(name)
    try:
        docker.run(
            [
                *docker.offline(name, MOTIS_IMPORT_MEMORY, str(MOTIS_IMPORT_CPUS)),
                "-v",
                f"{folder}:/release:ro",
                "-v",
                f"{work}:/release/motis",
                "-w",
                "/release/motis",
                MOTIS_IMAGE,
                "import",
            ],
            capture_output=True,
        )
    except subprocess.CalledProcessError:
        raise Rejected("transit import failed") from None
    if not (work / "data" / "tt.bin").exists():
        raise Rejected("transit data missing")


def shapes_of(base, folder):
    """The base's computed route courses, when the new release links the base's OSM extract: MOTIS only reuses them for the
    same streets and tracks, and a new extract once a week starts them afresh, which also keeps them from growing forever."""
    if not base:
        return None
    osm, data = store.RELEASES / base / sources.GERMANY_OSM_SOURCE, store.RELEASES / base / "motis" / "data"
    linked = folder / sources.GERMANY_OSM_SOURCE
    if not (osm.exists() and linked.exists() and osm.samefile(linked) and data.is_dir()):
        return None
    return data
