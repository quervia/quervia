"""Versioned public data releases for map, search and routing: build, validate, activate, roll back.

A release is built next to the active one from public bulk downloads only, checked, validated on a separate stack and
only then activated. A failing step never replaces the last good release. No user request triggers anything here.

    python3 backend/data_release.py build        # download, check and build a new release (graph, tiles, search)
    python3 backend/data_release.py build --new-bicycle-graph   # the same with a new Germany-wide bicycle graph
    python3 backend/data_release.py build --new-car-graph       # the same with a new Germany-wide car graph
    python3 backend/data_release.py validate ID  # probe the release on a separate stack
    python3 backend/data_release.py activate ID  # switch the live stack, roll back automatically on failure
    python3 backend/data_release.py rollback     # switch back to the previous release
    python3 backend/data_release.py status
    python3 backend/data_release.py prune        # remove releases that are neither active nor previous
    python3 backend/data_release.py update       # on new timetables or a weekly due OSM and search refresh: build, validate, activate;
                                                 # also renews the GeoIP table (geoip.py) once DB-IP publishes a new month
"""

import argparse
import contextlib
import csv
import gzip
import hashlib
import http.client
import io
import json
import math
import os
import re
import secrets
import shutil
import struct
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import zipfile
import zlib
from datetime import UTC, date, datetime, timedelta
from email.utils import parsedate_to_datetime
from pathlib import Path
from zoneinfo import ZoneInfo

import geoip
import rental
from protobuf import fields as protobuf_fields
from release import LONG_DISTANCE_TRAIN, Release
from release import write as write_manifest

ROOT = Path(__file__).resolve().parent
DATA = ROOT / "data"
RELEASES = DATA / "releases"
REGISTRY = DATA / "releases.json"
MAINTENANCE = DATA / "state" / "maintenance"
ENV = ROOT / ".env"
LIVE_PROJECT, VALIDATION_PROJECT = "open-maps-app", "open-maps-validate"
LIVE_PORT, VALIDATION_PORT = 18750, 18751
LEGACY_SEARCH_VOLUME = "open-maps-app_search-data"

# Built from photon.Dockerfile; compose builds the same tag for the search service.
PHOTON_IMAGE = "open-maps-photon:1.3.0"
# Built from graphhopper.Dockerfile; compose builds the same tag for the bicycle and car services.
GRAPHHOPPER_IMAGE = "open-maps-graphhopper:11.1"
# Built from motis.Dockerfile; compose builds the same tag for the transit service.
MOTIS_IMAGE = "open-maps-motis:2.11.4"

# gtfs.de publishes long-distance, regional and local transit as separate feeds whose agency, route, service and stop ids
# collide, so each stays its own MOTIS dataset; the realtime stream matches all three by trip id.
TRANSIT_FEEDS = ("fv", "rv", "nv")
# Timetables a release can be built from, as the MOTIS datasets each imports. "gtfs.de": its three feeds. "delfi": DELFI's
# nationwide timetable, whose stops carry IFOPT ids, platforms and levels that MOTIS matches to OSM's platforms exactly,
# for everything but DB Fernverkehr, which stays with gtfs.de's long-distance feed: DELFI's realtime leaves its trains out (0 of 23
# running ones on 4.12.2026), gtfs.de's has nearly all of them. A release names its timetable in the manifest, and the update
# builds the next one from the same.
TIMETABLES = {"gtfs.de": TRANSIT_FEEDS, "delfi": ("fv", "delfi")}
DEFAULT_TIMETABLE = "gtfs.de"
DELFI_SOURCE = "delfi.zip"
# DELFI's trips of these operators are the ones gtfs.de's long-distance feed carries; left in, every ICE would run twice.
DELFI_LEFT_OUT_AGENCIES = {"DB Fernverkehr AG", "DB Fernverkehr (Codesharing)"}
# Columns by which a GTFS table refers to a route or a trip; a row that refers to one left out goes with it.
GTFS_REFERENCES = {
    "route_id": "routes",
    "from_route_id": "routes",
    "to_route_id": "routes",
    "trip_id": "trips",
    "from_trip_id": "trips",
    "to_trip_id": "trips",
}
# MOTIS plans on Germany's streets; timetable-only releases take the extract over.
GERMANY_OSM_SOURCE = "germany.osm.pbf"
SEARCH_SOURCE = "search.jsonl.zst"
DELFI_URL = "https://www.opendata-oepnv.de/ht/de/datensaetze/sharing?tx_vrrkit_view%5Bsharing%5D=eyJkYXRhc2V0IjoiZGV1dHNjaGxhbmR3ZWl0ZS1zb2xsZmFocnBsYW5kYXRlbi1ndGZzIn0"
# OSM tags of the search dump that Photon keeps for the place view; the gateway reads them in server.place_details.
PLACE_DETAIL_TAGS = ("opening_hours", "phone", "contact:phone", "website", "contact:website", "wheelchair")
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
        for feed in TRANSIT_FEEDS
    },
    # opendata-oepnv.de's sharing link answers 303 with the newest weekly file (<YYYYMMDD>_fahrplaene_gesamtdeutschland_gtfs.zip).
    DELFI_SOURCE: {
        "url": DELFI_URL,
        "license": "CC BY 4.0, DELFI e.V.",
    },
}
# What a build of each timetable downloads; the other timetables' files are left alone.
TIMETABLE_SOURCES = {
    timetable: {DELFI_SOURCE if feed == "delfi" else f"gtfs-de-{feed}.zip" for feed in feeds} for timetable, feeds in TIMETABLES.items()
}
# The sources whose new publication renews a release of each timetable: realtime only matches the newest timetables of its
# feed, gtfs.de's trip ids change with every publication, and gtfs.de publishes its three feeds together.
PUBLICATIONS = {"gtfs.de": ("gtfs-de-nv.zip",), "delfi": ("gtfs-de-fv.zip", DELFI_SOURCE)}
# gtfs.de gives every train route_type 2, so MOTIS tells an ICE from an RB by nothing; its regional feed also carries FlixTrain,
# night trains and EuroCity lines. Their routes become long-distance trains, which a regional-only search leaves out.
LONG_DISTANCE_TYPE = "102"
# High-speed and long-distance rail in GTFS' extended route types; MOTIS plans both as long distance. DELFI gives them to ICE, IC,
# EC, night trains and FlixTrain, but also to a few regional trains (SÜWEX RE1, RE25 to Cheb, counted 5.12.2026), which a regional
# search must keep: a route of these types named like REGIONAL_TRAIN becomes REGIONAL_TYPE.
LONG_DISTANCE_TYPES = ("101", LONG_DISTANCE_TYPE)
REGIONAL_TRAIN = re.compile(r"(RE|RB|RS|IRE|MEX|S) ?\d+[a-z]?", re.IGNORECASE)
REGIONAL_TYPE = "106"
LONG_DISTANCE_FEEDS = ("fv", "rv")
LONG_DISTANCE_AGENCIES = {"DB Fernverkehr AG", "Flixtrain", "EUROSTAR"}
# gtfs.de puts a few stops where nobody boards. A correction moves one stop of one feed to where its rides really stop, but only
# while the feed still has it by that name within STOP_MOVED_METERS of the point it was found at, so a feed gtfs.de has fixed or
# renumbered is left alone; the manifest says per stop whether it was "moved", "changed" or "missing".
STOP_CORRECTIONS = {
    "nv": {
        # Bonn Hbf: the Stadtbahn 16, 18, 63 and 66 sit on the DB station's point at street level (the regional feed gives its trains
        # the same id). MOTIS matched them to DB platform 4 and routed the transfer to the ZOB 526 m along the tracks to the
        # Kaiserplatz and back. On the underground platform U1 (OSM way 219171305, level -2) MOTIS matches them there and
        # walks through the Maximilianpassage. Only these four lines stop at 1ku8 in the local feed (counted 3.12.2026).
        "1ku8": {"name": "Bonn Hbf", "found": (50.73201, 7.097136), "position": (50.733112, 7.095805)},
    },
}
STOP_MOVED_METERS = 30
REALTIME = {"url": "https://realtime.gtfs.de/realtime-free.pb", "license": "CC BY-SA 4.0, gtfs.de"}
# DELFI's own realtime for the delfi feed: the Mobilithek's offer, pulled through the project's subscription (realtime.py).
DELFI_REALTIME = {"url": "https://mobilithek.info/offers/858688352316981248", "license": "CC BY-SA, DELFI e.V."}
# Shown in the app as is; gtfs.de publishes both without any guarantee of correctness or availability.
TRANSIT_ATTRIBUTION = "Fahrplan- und Echtzeitdaten: gtfs.de, bereitgestellt von DELFI e.V. u. a., CC BY 4.0 und CC BY-SA 4.0, ohne Gewähr"
# DELFI's realtime comes from the Mobilithek offer "DELFI-Realtime GTFS-RT Trip Updates", which names CC BY-SA without a version.
DELFI_ATTRIBUTION = (
    "Fahrplan- und Echtzeitdaten: DELFI e.V., CC BY 4.0 und CC BY-SA; Fernverkehr: gtfs.de, CC BY 4.0 und CC BY-SA 4.0; ohne Gewähr"
)
# Rental bicycles: MOTIS releases plan with nextbike's systems in Germany and with Call a Bike, which rental-fetch
# (backend/rental.py) writes into the rental volume once a minute. MOTIS reads each provider as one aggregated GBFS feed from
# its folder there, so the import needs none. Call a Bike comes through MobiData BW, whose terms ask to name the NVBW.
RENTAL = {
    "providers": ["nextbike", "callabike"],
    "folder": "/rental",
    "attribution": "Leihräder: nextbike (CC0 1.0); Call a Bike: Daten und Informationen werden durch die Nahverkehrsgesellschaft "
    "Baden-Württemberg mbH (NVBW) zur Verfügung gestellt, MobiData BW, dl-de/by-2-0. Alle Angaben ohne Gewähr",
}
BICYCLE = DATA / "bicycle"
CAR = DATA / "car"
BICYCLE_SOURCE = {"url": "https://download.geofabrik.de/europe/germany-latest.osm.pbf", "license": "ODbL 1.0, © OpenStreetMap contributors"}
SOURCES[GERMANY_OSM_SOURCE] = BICYCLE_SOURCE
# What each kind of planning covers; bicycles and cars from their graphs. MOTIS plans transit (with its walks) in all of Germany.
PLANNING_AREAS = {"search": "Deutschland", "transit": "Deutschland"}
# Downloads whose publisher puts an MD5 sum next to them.
CHECKSUMMED = (SEARCH_SOURCE, GERMANY_OSM_SOURCE)
# Germany: measured 7.5 minutes and a 13.2 GiB peak for the import. With the routes' courses 2 h 33 min on 4
# threads, within the 16g (the cgroup's peak counts the page cache of the written files, it was never killed). DELFI's timetable
# peaked at 15.2 GiB in the probe of 3.12.2026, too close to 16g.
MOTIS_IMPORT_MEMORY = "20g"
MOTIS_IMPORT_CPUS = 8
# gtfs.de's feeds have no shapes.txt, so without route_shapes every ride is a straight line from stop to stop. MOTIS
# computes each route's course along OSM's tracks and roads and keeps it in these files, which also serve as its cache: an
# import that finds them next to the same OSM extract only computes the routes it does not know yet.
ROUTED_SHAPES = "routed_shapes_*"
# MOTIS 2.11.4 (src/import.cc) keeps the cache only if meta/route_shapes.json names the same cache version and OSM hash; it
# deletes it otherwise. Only these keys are taken over: with the base's timetable hash as well, MOTIS would skip the task
# when the timetable did not change and leave the new release without the courses' other files.
ROUTED_SHAPES_META = ("routed_shapes_ver", "osm", "cache_reuse_old_osm_data")
# MOTIS keeps the street data of at most this many rental systems (2.11.4: 50 unless set). With nextbike's 49 systems in Germany and
# Call a Bike there are exactly 50; one more and MOTIS would compute a system's data again on a request and stop keeping
# its minutely updates.
GBFS_CACHE_SIZE = 200
BICYCLE_AREA = "Deutschland"
CAR_AREA = "Deutschland"
# Streets change slowly and the graph takes about 20 minutes and 12 GB to build, so the nightly refresh renews it monthly.
BICYCLE_MAX_AGE = timedelta(days=27)
# The car graph is imported into mapped files: measured 70 minutes with 5.4 GiB in the heap and 4.2 GiB of page cache the kernel
# can drop, against 65 minutes and 10.5 GiB in the heap (26.11.2026), so the live services keep more room while it builds.
STREET_GRAPHS = {
    "bicycle": {"memory": "16g", "java": "-Xmx13g"},
    "car": {"memory": "10g", "java": "-Xmx6g -Ddw.graphhopper.graph.dataaccess.default_type=MMAP"},
}
GTFS_REQUIRED = ("agency.txt", "stops.txt", "routes.txt", "trips.txt", "stop_times.txt")
WORLD = DATA / "world"
WORLD_INDEX = "https://btrfs.openfreemap.com/dirs.txt"
WORLD_RUNS = "https://btrfs.openfreemap.com/areas/planet"
WORLD_LICENSE = "ODbL 1.0, © OpenMapTiles © OpenStreetMap contributors, built by OpenFreeMap"
WORLD_LAYERS = {"water", "landcover", "landuse", "boundary", "transportation", "transportation_name", "place", "building", "poi"}
PMTILES_IMAGE = "protomaps/go-pmtiles:v1.31.2@sha256:06574f01f55a78f78f887bc7ebf729a5c093c0d6e17d9876300cfcb0758b59d3"
# The download host sits behind Cloudflare, which turns away Python's default user agent.
USER_AGENT = "open-maps-data-release"
# The export of 21.11.2026 held 27.6 million places (Köln–Bonn alone 1.5 million); far fewer means it is cut off or changed.
MIN_SEARCH_PLACES = 20_000_000
# Public places and an address across several states, so a cut-down or shifted dump is noticed.
SEARCH_PROBES = {
    "Bonn Hauptbahnhof": "Bonn",
    "Berlin Hauptbahnhof": "Berlin",
    "Hamburg Hauptbahnhof": "Hamburg",
    "München Marienplatz": "München",
    "Dresden Frauenkirche": "Dresden",
    "Freiburg Münster": "Freiburg",
    "Unter den Linden 1, Berlin": "Berlin",
}
BICYCLE_PROBES = [((50.9413, 6.9583), (50.7317, 7.0969)), ((50.7745, 6.0839), (50.7766, 6.0915))]
# With a Germany-wide graph also other states, across a state border (Mainz in Rhineland-Palatinate, Wiesbaden in Hesse) and a long route.
GERMANY_BICYCLE_PROBES = [
    ((52.5219, 13.4132), (52.5163, 13.3777)),
    ((53.5526, 10.0067), (53.5457, 9.9701)),
    ((48.1402, 11.5600), (48.1374, 11.5755)),
    ((50.0013, 8.2589), (50.0706, 8.2436)),
    ((50.9364, 6.9469), (48.1402, 11.5600)),
]
TRANSIT_PROBES = [((50.7200, 7.1150), (50.9580, 6.9730)), ((50.6600, 6.7880), (50.9430, 6.9590))]
# Within Köln, Köln–Bonn on the A 555, across Germany on motorways, and the longest one, Flensburg to Garmisch.
CAR_PROBES = [
    ((50.9497, 6.9183), (50.9385, 6.9750)),
    ((50.9413, 6.9583), (50.7320, 7.0966)),
    ((50.9413, 6.9583), (48.1374, 11.5755)),
    ((54.7836, 9.4321), (47.4917, 11.0955)),
]
# With MOTIS also long distance with a change and regional trains across several associations and states.
GERMANY_TRANSIT_PROBES = [
    ((50.9413, 6.9583), (48.1402, 11.5600)),
    ((50.7678, 6.0911), (50.3510, 7.5880)),
    ((50.0013, 8.2589), (50.1071, 8.6638)),
    ((52.5219, 13.4132), (51.0405, 13.7320)),
]
# Bike & Ride on MOTIS releases: by bicycle from Köln-Lindenthal to a stop, then by train to Bonn Hbf. It needs MOTIS'
# bicycle streets, which the walking probes above do not touch.
BIKE_AND_RIDE_PROBES = [((50.9300, 6.9100), (50.7317, 7.0969))]
# Rental bicycles: short trips across cities with many nextbike and Call a Bike bicycles, where a rental bicycle is
# quicker than the trams; a rental leg in any one of them proves that MOTIS plans with what rental-fetch offers. Asked for now,
# because MOTIS only knows where the bicycles stand now. Köln-Sülz to the Messe (KVB Rad, Call a Bike), Frankfurt-Bornheim to
# Bockenheim (Call a Bike) and Leipzig-Südvorstadt to Reudnitz (nextbike): each took one in three runs on 4.12.2026 at 20:08 to 20:14.
RENTAL_PROBES = [((50.9230, 6.9300), (50.9470, 6.9830)), ((50.1300, 8.7100), (50.1200, 8.6500)), ((51.3200, 12.3700), (51.3350, 12.4100))]
BERLIN = ZoneInfo("Europe/Berlin")
# Köln Hbf to Frankfurt Hbf goes by ICE; regional only it must still be plannable and without any train LONG_DISTANCE_TRAIN
# names; a regional-ticket IC may stay.
REGIONAL_PROBES = [((50.9430, 6.9589), (50.1072, 8.6638))]
TILE_PROBES = [(50.9413, 6.9583), (50.7745, 6.0839), (51.0270, 7.5640)]
# Other continents at a zoom where every land tile exists; only checked when the release carries the whole world.
WORLD_TILE_PROBES = [(35.68, 139.69, 8), (40.71, -74.0, 8), (-33.87, 151.21, 8), (-1.29, 36.82, 8), (-22.91, -43.17, 8), (55.75, 37.62, 8)]
# gtfs.de publishes on Saturday, mostly around 09:30-10:00 UTC (likely an hour earlier in summer), but on 28.11.2026 already at
# 02:38. The timer polls every 15 minutes in the night hours and every 5 minutes in the morning hours (UTC); update() only asks
# gtfs.de that often until this Saturday's publication is in.
NIGHT_PUBLICATION_HOURS = range(8)
PUBLICATION_HOURS = range(8, 13)
# A timetable-only release keeps the active OSM extract and search index; this renews them at night, at least weekly.
BASE_MAX_AGE = timedelta(days=6)
BASE_REFRESH_HOURS = range(1, 5)
SATURDAY = 5
SERVICES = ("edge", "gateway", "realtime-fetch", "rental-fetch", "realtime", "search", "bicycle", "car", "transit", "tiles")


class Rejected(Exception):
    """This release must not become active; the message says why."""


def run(command, **options):
    return subprocess.run(command, check=True, **options)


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


def gtfs_day(value):
    return datetime.strptime(value.strip(), "%Y%m%d").date()


def inspect_gtfs(path, today):
    """First and last day with actual service (calendar plus added dates), not only what feed_info claims."""
    try:
        with zipfile.ZipFile(path) as feed:
            if feed.testzip() is not None:
                raise Rejected("GTFS archive damaged")
            names = set(feed.namelist())
            missing = [name for name in GTFS_REQUIRED if name not in names]
            if missing or not names & {"calendar.txt", "calendar_dates.txt"}:
                raise Rejected(f"GTFS incomplete: missing {', '.join(missing) or 'calendar'}")

            def rows(name):
                return csv.DictReader(io.TextIOWrapper(feed.open(name), "utf-8-sig")) if name in names else []

            if next(iter(rows("stop_times.txt")), None) is None:
                raise Rejected("GTFS has no stop times")
            days = []
            for row in rows("calendar.txt"):
                if any(row.get(day) == "1" for day in ("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday")):
                    days += [gtfs_day(row["start_date"]), gtfs_day(row["end_date"])]
            days += [gtfs_day(row["date"]) for row in rows("calendar_dates.txt") if row.get("exception_type") == "1"]
            info = next(iter(rows("feed_info.txt")), {})
    except (zipfile.BadZipFile, OSError, KeyError, ValueError, UnicodeDecodeError) as error:
        raise Rejected(f"GTFS unreadable: {error}") from None
    if not days:
        raise Rejected("GTFS has no service days")
    first, last = min(days), max(days)
    if last < today:
        raise Rejected(f"timetable expired on {last.isoformat()}; the active release stays")
    return {
        "firstDay": first.isoformat(),
        "lastDay": last.isoformat(),
        "feedVersion": (info.get("feed_version") or "").strip() or None,
        "feedStart": (info.get("feed_start_date") or "").strip() or None,
        "feedEnd": (info.get("feed_end_date") or "").strip() or None,
    }


def tile_of(lat, lon, zoom):
    scale = 2**zoom
    x = int((lon + 180) / 360 * scale)
    y = int((1 - math.log(math.tan(math.radians(lat)) + 1 / math.cos(math.radians(lat))) / math.pi) / 2 * scale)
    return x, y


def check_pmtiles(path, whole_world=True):
    """Header and layer list of a PMTiles v3 archive, so a cut-off, foreign or wrongly scoped file never becomes a release."""
    try:
        with open(path, "rb") as stream:
            header = stream.read(127)
            fields = struct.unpack("<7sBQQQQQQQQQQQBBBBBBiiiiBii", header)
            magic, version, metadata_offset, metadata_length = fields[0], fields[1], fields[4], fields[5]
            addressed, compression, tile_type, minzoom, maxzoom = fields[10], fields[14], fields[16], fields[17], fields[18]
            bounds = [value / 1e7 for value in fields[19:23]]
            stream.seek(metadata_offset)
            metadata = stream.read(metadata_length)
        metadata = json.loads(gzip.decompress(metadata) if compression == 2 else metadata)
    except (OSError, struct.error, ValueError, EOFError) as error:
        raise Rejected(f"tiles unreadable: {error}") from None
    if magic != b"PMTiles" or version != 3 or tile_type != 1:
        raise Rejected("tiles are not a PMTiles v3 vector archive")
    layers = {layer.get("id") for layer in metadata.get("vector_layers", [])}
    if minzoom != 0 or maxzoom < 14 or not layers >= WORLD_LAYERS:
        raise Rejected(f"tiles cover zoom {minzoom}-{maxzoom}, layers missing: {sorted(WORLD_LAYERS - layers)}")
    if whole_world and (bounds[0] > -179.9 or bounds[1] > -85 or bounds[2] < 179.9 or bounds[3] < 85 or addressed < 100_000_000):
        raise Rejected(f"tiles cover only {bounds} with {addressed} tiles")
    if path.stat().st_size < 1_000_000 or addressed < 1_000:
        raise Rejected(f"only {addressed} tiles")
    return {"minzoom": minzoom, "maxzoom": maxzoom, "bounds": bounds, "addressedTiles": addressed, "osmDate": metadata.get("osm_date")}


def fetch(url):
    try:
        with urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": USER_AGENT}), timeout=60) as response:
            return response.read()
    except (OSError, urllib.error.URLError) as error:
        raise Rejected(f"{url}: {error}") from None


def latest_world_run():
    runs = sorted(line.rsplit("/", 1)[-1] for line in fetch(WORLD_INDEX).decode().split() if line.startswith("areas/planet/"))
    for run_id in reversed(runs):
        try:
            fetch(f"{WORLD_RUNS}/{run_id}/done")
            return run_id
        except Rejected:
            continue
    raise Rejected("no finished world tiles run")


def world_tiles(extract=None):
    """The newest finished OpenFreeMap planet run, downloaded once and shared by every release that uses it."""
    run_id = latest_world_run()
    url = f"{WORLD_RUNS}/{run_id}/tiles.pmtiles"
    WORLD.mkdir(parents=True, exist_ok=True)
    if extract:
        # Only for machines without room for the planet: a bounding box cut from the same run over HTTP range requests.
        target, expected = WORLD / f"{run_id}-{extract.replace(',', '_')}.pmtiles", None
        if not target.exists():
            print(f"Extracting world tiles {run_id} for {extract}", flush=True)
            temporary = target.with_name(target.name + ".download")
            try:
                run(
                    [
                        "docker",
                        "run",
                        "--rm",
                        "--log-driver",
                        "none",
                        "-v",
                        f"{WORLD}:/world",
                        PMTILES_IMAGE,
                        "extract",
                        url,
                        f"/world/{temporary.name}",
                        f"--bbox={extract}",
                        "--maxzoom=14",
                    ],
                    capture_output=True,
                )
            except subprocess.CalledProcessError:
                temporary.unlink(missing_ok=True)
                raise Rejected("world tiles extract failed") from None
            temporary.replace(target)
        expected = sha256(target)
    else:
        sums = {
            name: digest
            for digest, name in (line.split() for line in fetch(f"{WORLD_RUNS}/{run_id}/SHA256SUMS").decode().splitlines() if line.strip())
        }
        target, expected = WORLD / f"{run_id}.pmtiles", sums.get("tiles.pmtiles")
        if not expected:
            raise Rejected(f"world tiles run {run_id} has no checksum")
        if not target.exists():
            print(f"Downloading world tiles {run_id}", flush=True)
            temporary = target.with_name(target.name + ".download")
            download(url, temporary)
            if sha256(temporary) != expected:
                temporary.unlink()
                raise Rejected(f"world tiles {run_id} do not match their checksum")
            temporary.replace(target)
    info = check_pmtiles(target, whole_world=not extract)
    return target, {
        "file": "world.pmtiles",
        "source": "OpenFreeMap",
        "run": run_id,
        "url": url,
        "license": WORLD_LICENSE,
        "extract": extract,
        "sha256": expected,
        "bytes": target.stat().st_size,
        **info,
    }


def request(port, path, body=None, timeout=60, token=None):
    data = json.dumps(body).encode() if body is not None else None
    headers = {"Content-Type": "application/json", **({"X-Maintenance-Probe": token} if token else {})}
    req = urllib.request.Request(f"http://127.0.0.1:{port}{path}", data, headers)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as response:
            return response.status, response.read()
    except urllib.error.HTTPError as error:
        with error:
            return error.code, error.read()
    except (OSError, urllib.error.URLError):
        return None, b""


def probe(port, value, token=None, search=True, project=None):
    """Real public cases; returns the failures (empty when the release answers like a good one)."""
    failures = []
    for query, town in SEARCH_PROBES.items() if search else ():
        status, body = request(port, "/search", {"query": query}, token=token)
        places = json.loads(body).get("places", []) if status == 200 else []
        if not any(town in (place.get("locality") or "") + place.get("name", "") for place in places):
            failures.append(f"search {query}: {status}, {len(places)} hits")
    for start, destination in BICYCLE_PROBES + GERMANY_BICYCLE_PROBES:
        status, _ = request(
            port,
            "/route",
            {"start": {"lat": start[0], "lon": start[1]}, "destination": {"lat": destination[0], "lon": destination[1]}},
            token=token,
        )
        if status != 200:
            failures.append(f"bicycle {start} -> {destination}: {status}")
    planned = Release(value)
    if planned.graph("car"):
        failures += car_failures(port, token)
    # A weekday in the middle of the release's own timetable, so the probe never depends on today's date.
    first, last = map(date.fromisoformat, planned.service_days)
    middle = first + (last - first) / 2
    wednesday = middle + timedelta(days=(2 - middle.weekday()) % 7)
    day = wednesday if wednesday <= last else middle - timedelta(days=(middle.weekday() - 2) % 7)
    courses = []
    for start, destination in TRANSIT_PROBES + GERMANY_TRANSIT_PROBES:
        status, body = request(
            port,
            "/transit",
            {
                "start": {"lat": start[0], "lon": start[1]},
                "destination": {"lat": destination[0], "lon": destination[1]},
                "date": day.isoformat(),
                "time": "08:00",
            },
            token=token,
        )
        rides = (
            [leg for connection in json.loads(body).get("connections", []) for leg in connection["legs"] if leg["mode"] != "WALK"]
            if status == 200
            else []
        )
        if not rides:
            failures.append(f"transit {start} -> {destination} on {day}: {status}")
        # A ride drawn straight from stop to stop has one point per stop: start, the stops passed and the end.
        courses += [len(leg.get("coordinates") or []) > len(leg.get("stops") or []) + 2 for leg in rides]
    # Releases built with the routes' courses; an import that silently computed none would draw straight lines again.
    if value.get("routeShapes") and courses and not any(courses):
        failures.append("transit: no ride follows its tracks or roads")
    for start, destination in BIKE_AND_RIDE_PROBES:
        status, body = request(
            port,
            "/transit",
            {
                "start": {"lat": start[0], "lon": start[1]},
                "destination": {"lat": destination[0], "lon": destination[1]},
                "date": day.isoformat(),
                "time": "08:00",
                "bicycle": "park",
            },
            token=token,
        )
        connections = json.loads(body).get("connections", []) if status == 200 else []
        if not any(
            c["legs"][0]["mode"] == "BICYCLE" and any(leg["mode"] not in ("WALK", "BICYCLE") for leg in c["legs"]) for c in connections
        ):
            failures.append(f"bike and ride {start} -> {destination} on {day}: {status}, none cycled to a ride")
    if planned.rental:
        failures += rental_failures(port, project, token)
    for start, destination in REGIONAL_PROBES:
        status, body = request(
            port,
            "/transit",
            {
                "start": {"lat": start[0], "lon": start[1]},
                "destination": {"lat": destination[0], "lon": destination[1]},
                "date": day.isoformat(),
                "time": "08:00",
                "regionalOnly": True,
            },
            token=token,
        )
        rides = (
            [leg for connection in json.loads(body).get("connections", []) for leg in connection["legs"] if leg["mode"] != "WALK"]
            if status == 200
            else []
        )
        trains = [leg.get("line") or leg.get("tripName") or "" for leg in rides]
        if not rides or any(LONG_DISTANCE_TRAIN.fullmatch(train) for train in trains):
            failures.append(f"regional only {start} -> {destination} on {day}: {status}, {trains}")
    tiles = value.get("tiles", {})
    world = [(0, 0, 0)] if tiles.get("file") == "world.pmtiles" else []
    world += WORLD_TILE_PROBES if world and not tiles.get("extract") else []
    for lat, lon, zoom in [(lat, lon, 14) for lat, lon in TILE_PROBES] + world:
        x, y = tile_of(lat, lon, zoom)
        status, body = request(port, f"/tiles/{zoom}/{x}/{y}")
        if status != 200 or not body:
            failures.append(f"tile {zoom}/{x}/{y}: {status}")
    return failures


def offered_rentals(project):
    """The systems the stack's rental-fetch lists for MOTIS in its volume, without the stand-in it lists when it has none; None
    while it has listed nothing yet."""
    found = subprocess.run(["docker", "volume", "inspect", "-f", "{{ .Mountpoint }}", f"{project}_rental"], capture_output=True, text=True)
    if found.returncode != 0 or not found.stdout.strip():
        return None
    systems = None
    for group in rental.GROUPS:
        try:
            listed = json.loads((Path(found.stdout.strip()) / group / "manifest.json").read_text())["systems"]
        except (OSError, ValueError, KeyError, TypeError):
            continue
        systems = (systems or []) + [
            system["id"] for system in listed if isinstance(system, dict) and system.get("id") not in (None, rental.EMPTY)
        ]
    return systems


def rental_failures(port, project, token=None):
    """MOTIS kept planning without rental bicycles for 25 hours although rental-fetch offered them. Probed only when it
    offers some: with nextbike and Call a Bike both unreachable there is nothing to plan with, and no reason to keep out a release."""
    offered = offered_rentals(project or LIVE_PROJECT)
    if offered is None:
        return ["rental: rental-fetch has listed no systems yet"]
    if not offered:
        return []
    now = datetime.now(BERLIN)
    for start, destination in RENTAL_PROBES:
        status, body = request(
            port,
            "/transit",
            {
                "start": {"lat": start[0], "lon": start[1]},
                "destination": {"lat": destination[0], "lon": destination[1]},
                "date": now.date().isoformat(),
                "time": now.strftime("%H:%M"),
                "bicycle": "rental",
            },
            timeout=120,
            token=token,
        )
        if status == 200 and any("rental" in leg for connection in json.loads(body).get("connections", []) for leg in connection["legs"]):
            return []
    return [f"rental: {len(offered)} systems offered, no rental bicycle on {len(RENTAL_PROBES)} trips"]


def car_failures(port, token=None):
    failures, signposted = [], False
    for start, destination in CAR_PROBES:
        status, body = request(
            port,
            "/route",
            {"start": {"lat": start[0], "lon": start[1]}, "destination": {"lat": destination[0], "lon": destination[1]}, "mode": "car"},
            token=token,
        )
        if status != 200:
            failures.append(f"car {start} -> {destination}: {status}")
        else:
            signposted = signposted or any(step.get("towards") for step in json.loads(body).get("steps", []))
    # Motorway guidance names the signposted destinations; a graph built without them would still route.
    if not failures and not signposted:
        failures.append("car: no step names a signposted destination")
    return failures


def wait_until_answering(port, value, timeout, token=None, search=True, project=None):
    """The routers need a while to load their data; until then the probes fail, so keep trying until they pass or time runs out."""
    deadline = time.monotonic() + timeout
    while True:
        status, _ = request(port, "/health", timeout=5)
        failures = probe(port, value, token, search, project) if status == 200 else [f"health: {status}"]
        if not failures or time.monotonic() > deadline:
            return failures
        time.sleep(15)


def registry():
    return json.loads(REGISTRY.read_text()) if REGISTRY.exists() else {"active": None, "previous": None}


def write_atomically(path, text):
    """The gateway reads the manifest at any time; it must never see a half-written file."""
    temporary = path.with_name(path.name + ".tmp")
    temporary.write_text(text)
    temporary.replace(path)


def save_registry(value):
    write_atomically(REGISTRY, json.dumps(value, indent=2))


def manifest(release):
    return json.loads((RELEASES / release / "manifest.json").read_text())


def save_manifest(release, value):
    write_atomically(RELEASES / release / "manifest.json", json.dumps(value, indent=2, ensure_ascii=False))


def compose_environment(release, port):
    value = manifest(release)
    # Releases from before the world map carry their own regional MBTiles; they still start, but the app's style no longer fits them.
    tiles = value.get("tiles", {}).get("file", "region.mbtiles")
    graph, car = value.get("bicycle", {}).get("graph"), value.get("car", {}).get("graph")
    return {
        "OPEN_MAPS_DATA_DIR": str(RELEASES / release),
        "OPEN_MAPS_SEARCH_VOLUME": value["searchVolume"],
        "OPEN_MAPS_PORT": str(port),
        "OPEN_MAPS_TILES_FILE": tiles,
        "OPEN_MAPS_TILES_SOURCE": tiles.rsplit(".", 1)[0],
        **({"OPEN_MAPS_BICYCLE_DIR": str(BICYCLE / graph / "graph")} if graph else {}),
        **({"OPEN_MAPS_CAR_DIR": str(CAR / car / "graph")} if car else {}),
    }


def stack_services(value, search=True):
    """The services a release runs; one without a car graph plans no car routes, and rental bicycles are fetched only for
    releases whose MOTIS reads them."""
    planned = Release(value)
    return tuple(
        name
        for name in SERVICES
        if (search or name != "search") and (planned.graph("car") or name != "car") and (planned.rental or name != "rental-fetch")
    )


def write_env(release):
    ENV.write_text("".join(f"{key}={value}\n" for key, value in compose_environment(release, LIVE_PORT).items()))


def compose(project, environment, *arguments):
    run(["docker", "compose", "-f", str(ROOT / "compose.yaml"), "-p", project, *arguments], env={**os.environ, **environment})


class Peaks:
    """Samples memory of named containers and the size of a folder while a build step runs."""

    def __init__(self, folder):
        self.folder, self.memory, self.disk, self.names = folder, {}, 0, set()
        self.stopped = threading.Event()
        self.thread = threading.Thread(target=self.sample, daemon=True)

    def __enter__(self):
        self.thread.start()
        return self

    def __exit__(self, *_):
        self.stopped.set()
        self.thread.join()

    def sample(self):
        while not self.stopped.wait(5):
            self.disk = max(self.disk, sum(f.stat().st_size for f in self.folder.rglob("*") if f.is_file()))
            for name in list(self.names):
                result = subprocess.run(
                    ["docker", "stats", "--no-stream", "--format", "{{.MemUsage}}", name], capture_output=True, text=True
                )
                used = result.stdout.split("/")[0].strip()
                units = {"KiB": 2**10, "MiB": 2**20, "GiB": 2**30, "B": 1}
                for unit, factor in units.items():
                    if used.endswith(unit):
                        self.memory[name] = max(self.memory.get(name, 0), int(float(used[: -len(unit)]) * factor))
                        break


def volume_bytes(volume):
    result = subprocess.run(
        ["docker", "run", "--rm", "--network", "none", "--entrypoint", "du", "-v", f"{volume}:/v:ro", PHOTON_IMAGE, "-sb", "/v"],
        capture_output=True,
        text=True,
    )
    return int(result.stdout.split()[0]) if result.returncode == 0 and result.stdout else None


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
        "docker",
        "run",
        "-i",
        "--rm",
        "--name",
        name,
        "--network",
        "none",
        "--log-driver",
        "none",
        "--memory",
        "8g",
        "--cpus",
        "8",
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


def import_search(folder, volume, name, timeout=3 * 3600):
    """Photon index of the whole dump into a fresh volume, without any network."""
    run(["docker", "build", "-q", "-t", PHOTON_IMAGE, "-f", str(ROOT / "photon.Dockerfile"), str(ROOT)], capture_output=True)
    run(["docker", "volume", "create", volume], capture_output=True)
    unpack = subprocess.Popen(["zstd", "-dc", str(folder / SEARCH_SOURCE)], stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
    importer = subprocess.Popen(
        search_import_command(volume, name), stdin=subprocess.PIPE, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL
    )
    timer = threading.Timer(timeout, lambda: subprocess.run(["docker", "rm", "-f", name], capture_output=True))
    timer.start()
    try:
        places = counted_places(unpack.stdout)
        try:
            while True:
                importer.stdin.write(next(places))
        except StopIteration as done:
            kept = done.value
        except BrokenPipeError:
            raise Rejected("search import stopped") from None
        finally:
            unpack.stdout.close()
            with contextlib.suppress(BrokenPipeError):
                importer.stdin.close()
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


def download(url, target, attempts=5):
    """Resumes with range requests until the announced size is complete; a CDN may end a ~90 GB stream early without an error.

    Returns the server's Last-Modified header, if any."""
    temporary = target if target.name.endswith(".download") else target.with_suffix(target.suffix + ".download")
    total = modified = None
    for attempt in range(1, attempts + 1):
        offset = temporary.stat().st_size if temporary.exists() else 0
        headers = {"User-Agent": USER_AGENT, **({"Range": f"bytes={offset}-"} if offset else {})}
        try:
            with (
                urllib.request.urlopen(urllib.request.Request(url, headers=headers), timeout=600) as response,
                temporary.open("ab" if response.status == 206 else "wb") as stream,
            ):
                announced = (
                    response.headers.get("Content-Range", "").rpartition("/")[2]
                    if response.status == 206
                    else response.headers.get("Content-Length")
                )
                total = int(announced) if announced and announced.isdigit() else total
                modified = response.headers.get("Last-Modified") or modified
                shutil.copyfileobj(response, stream, 1 << 20)
        except (OSError, urllib.error.URLError, http.client.HTTPException):
            if attempt == attempts:
                raise
            time.sleep(30)
            continue
        if total is None or temporary.stat().st_size >= total:
            break
    else:
        raise Rejected(f"{url}: only {temporary.stat().st_size} of {total} bytes after {attempts} attempts")
    if temporary != target:
        temporary.replace(target)
    return modified


def sha256(path):
    with open(path, "rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def md5(path):
    with open(path, "rb") as stream:
        return hashlib.file_digest(stream, "md5").hexdigest()


def graph_folder(kind):
    return {"bicycle": BICYCLE, "car": CAR}[kind]


def street_graph(kind, inputs=None):
    """A new Germany-wide bicycle or car graph from the Geofabrik extract, built without network and shared by every release that uses it."""
    graph_id = datetime.now(UTC).strftime("%Y%m%dT%H%M%SZ")
    folder = graph_folder(kind) / f"{graph_id}.partial"
    source, graph, name = folder / f"{kind}.osm.pbf", folder / "graph", f"om-{kind}-{graph_id.lower()}"
    graph.mkdir(parents=True)
    try:
        started = time.monotonic()
        if inputs:
            shutil.copyfile(Path(inputs) / source.name, source)
            modified = None
        else:
            print(f"Downloading public bulk data: Germany for the {kind} graph", flush=True)
            modified = download(BICYCLE_SOURCE["url"], source)
        details = {
            **BICYCLE_SOURCE,
            "sha256": sha256(source),
            "bytes": source.stat().st_size,
            "retrievedAt": datetime.now(UTC).isoformat(),
            "lastModified": modified,
        }
        osm = inspect_pbf(source)
        if not osm["bounds"]:
            raise Rejected(f"{kind} extract names no bounding box")
        seconds = {"download": round(time.monotonic() - started)}
        run(["docker", "build", "-q", "-t", GRAPHHOPPER_IMAGE, "-f", str(ROOT / "graphhopper.Dockerfile"), str(ROOT)], capture_output=True)
        # The importer runs unprivileged; GraphHopper also needs to write its lock file there when serving.
        os.chown(graph, 65534, 65534)
        started = time.monotonic()
        limits = STREET_GRAPHS[kind]
        with Peaks(folder) as peaks:
            peaks.names.add(name)
            try:
                run(
                    [
                        "docker",
                        "run",
                        "--rm",
                        "--name",
                        name,
                        "--network",
                        "none",
                        "--log-driver",
                        "none",
                        "--memory",
                        limits["memory"],
                        "--cpus",
                        "8",
                        "-e",
                        f"JAVA_TOOL_OPTIONS={limits['java']} -XX:-HeapDumpOnOutOfMemoryError",
                        "-v",
                        f"{source}:/source/{kind}.osm.pbf:ro",
                        "-v",
                        f"{graph}:/graph",
                        GRAPHHOPPER_IMAGE,
                        "import",
                        f"/opt/{kind}.yml",
                    ],
                    capture_output=True,
                )
            except subprocess.CalledProcessError:
                raise Rejected(f"{kind} graph build failed") from None
        if not (graph / "properties").exists():
            raise Rejected(f"{kind} graph missing")
        seconds["graph"] = round(time.monotonic() - started)
        source.unlink()
        info = {
            "graph": graph_id,
            "area": {"bicycle": BICYCLE_AREA, "car": CAR_AREA}[kind],
            "source": details,
            "osm": osm,
            "bounds": osm["bounds"],
            "image": GRAPHHOPPER_IMAGE,
            "build": {
                "seconds": seconds,
                "peakMemoryBytes": peaks.memory,
                "graphBytes": sum(f.stat().st_size for f in graph.rglob("*") if f.is_file()),
            },
        }
        (folder / "info.json").write_text(json.dumps(info, indent=2, ensure_ascii=False))
        folder.rename(graph_folder(kind) / graph_id)
    except BaseException:
        shutil.rmtree(folder, ignore_errors=True)
        raise
    print(f"Built {kind} graph {graph_id} from OSM {osm['replicationTimestamp']}")
    return info


def bicycle_graph(inputs=None):
    return street_graph("bicycle", inputs)


def car_graph(inputs=None):
    return street_graph("car", inputs)


def graph_info(kind, graph_id):
    return json.loads((graph_folder(kind) / graph_id / "info.json").read_text())


def long_distance_routes(feed, routes, agencies):
    """Ids of the routes a Deutschlandticket does not cover: the whole long-distance feed, and in the regional feed what
    LONG_DISTANCE_AGENCIES run, what LONG_DISTANCE_TRAIN names, and foreign trains that share a number with a DB Fernverkehr
    line (SNCF 82-84, ČD 27, ÖBB 89/90 run their parts of those lines). DELFI marks some itself as high-speed or long-distance
    rail (route_type 101, 102); those count too unless named like a regional train."""
    if feed == "fv":
        return {route["route_id"] for route in routes}

    def name(route):
        return route.get("route_short_name") or ""

    operated = {route["route_id"] for route in routes if agencies.get(route.get("agency_id")) in LONG_DISTANCE_AGENCIES}
    numbers = {name(route) for route in routes if route["route_id"] in operated and name(route).isdigit()}

    def typed(route):
        return route.get("route_type") in LONG_DISTANCE_TYPES and not REGIONAL_TRAIN.fullmatch(name(route))

    return operated | {
        route["route_id"] for route in routes if LONG_DISTANCE_TRAIN.fullmatch(name(route)) or name(route) in numbers or typed(route)
    }


def mark_long_distance(source, target, feed):
    """Copies a gtfs.de feed with LONG_DISTANCE_TYPE on its long-distance routes; returns how many it marked."""
    with zipfile.ZipFile(source) as original, zipfile.ZipFile(target, "w", zipfile.ZIP_DEFLATED) as out:

        def table(name):
            reader = csv.DictReader(io.TextIOWrapper(original.open(name), "utf-8-sig", newline=""))
            return list(reader), list(reader.fieldnames or [])

        agencies = {agency.get("agency_id"): agency.get("agency_name") for agency in table("agency.txt")[0]}
        routes, header = table("routes.txt")
        marked = long_distance_routes(feed, routes, agencies)
        for route in routes:
            if route["route_id"] in marked and route.get("route_type") not in LONG_DISTANCE_TYPES:
                route["route_type"] = LONG_DISTANCE_TYPE
        for member in original.infolist():
            if member.filename == "routes.txt":
                buffer = io.StringIO()
                writer = csv.DictWriter(buffer, header + ([] if "route_type" in header else ["route_type"]), lineterminator="\n")
                writer.writeheader()
                writer.writerows(routes)
                out.writestr("routes.txt", buffer.getvalue())
            else:
                with original.open(member) as stream, out.open(member.filename, "w", force_zip64=True) as copy:
                    shutil.copyfileobj(stream, copy, 1 << 20)
    return len(marked)


def delfi_feed(source, target):
    """Copies DELFI's timetable without DELFI_LEFT_OUT_AGENCIES' routes, their trips and every row that refers to them (stop times,
    transfers, frequencies), and with LONG_DISTANCE_TYPE on its other long-distance routes and REGIONAL_TYPE on regional trains
    DELFI types as long distance. Returns what it left out and how many routes it marked. Rejected when it names none of those
    operators' trips: their trains would then run twice, once with gtfs.de's realtime and once without."""
    with zipfile.ZipFile(source) as original:

        def reader(name):
            return csv.reader(io.TextIOWrapper(original.open(name), "utf-8-sig", newline=""))

        def table(name):
            rows = reader(name)
            header = next(rows, [])
            return [dict(zip(header, row)) for row in rows], header

        try:
            agencies = {agency.get("agency_id"): agency.get("agency_name") for agency in table("agency.txt")[0]}
            routes, route_header = table("routes.txt")
            left_out_agencies = {key for key, name in agencies.items() if name in DELFI_LEFT_OUT_AGENCIES}
            left_out = {"routes": {route["route_id"] for route in routes if route.get("agency_id") in left_out_agencies}, "trips": set()}
            trips = reader("trips.txt")
            header = next(trips, [])
            route, trip = header.index("route_id"), header.index("trip_id")
            left_out["trips"] = {row[trip] for row in trips if len(row) > max(route, trip) and row[route] in left_out["routes"]}
        except (KeyError, ValueError, UnicodeDecodeError, zipfile.BadZipFile) as error:
            raise Rejected(f"DELFI timetable unreadable: {error}") from None
        if not left_out["trips"]:
            raise Rejected("DELFI timetable names no trips of " + " or ".join(sorted(DELFI_LEFT_OUT_AGENCIES)))
        routes = [route for route in routes if route["route_id"] not in left_out["routes"]]
        marked = long_distance_routes("delfi", routes, agencies)
        regional = 0
        for route in routes:
            if route["route_id"] in marked and route.get("route_type") not in LONG_DISTANCE_TYPES:
                route["route_type"] = LONG_DISTANCE_TYPE
            elif route["route_id"] not in marked and route.get("route_type") in LONG_DISTANCE_TYPES:
                route["route_type"] = REGIONAL_TYPE
                regional += 1
        with zipfile.ZipFile(target, "w", zipfile.ZIP_DEFLATED) as out:
            for member in original.infolist():
                with out.open(member.filename, "w", force_zip64=True) as copy:
                    if member.filename == "routes.txt":
                        stream = io.TextIOWrapper(copy, "utf-8", newline="")
                        writer = csv.DictWriter(stream, route_header, lineterminator="\n")
                        writer.writeheader()
                        writer.writerows(routes)
                        stream.flush()
                        stream.detach()
                        continue
                    rows = reader(member.filename) if member.filename.endswith(".txt") else None
                    header = next(rows, []) if rows else []
                    columns = [(index, GTFS_REFERENCES[name]) for index, name in enumerate(header) if name in GTFS_REFERENCES]
                    if not columns:
                        with original.open(member) as stream:
                            shutil.copyfileobj(stream, copy, 1 << 20)
                        continue
                    stream = io.TextIOWrapper(copy, "utf-8", newline="")
                    writer = csv.writer(stream, lineterminator="\n")
                    writer.writerow(header)
                    writer.writerows(
                        row for row in rows if not any(index < len(row) and row[index] in left_out[kind] for index, kind in columns)
                    )
                    stream.flush()
                    stream.detach()
    return {
        "leftOut": {
            "agencies": sorted({agencies[key] for key in left_out_agencies}),
            "routes": len(left_out["routes"]),
            "trips": len(left_out["trips"]),
        },
        "longDistanceRoutes": len(marked),
        "regionalTrainRoutes": regional,
    }


def correct_stops(path, corrections):
    """Moves the stops STOP_CORRECTIONS names for this feed, in place; per stop whether it was "moved", "changed" (another name or
    somewhere else than where it was found) or "missing". The feed is only rewritten when a stop moves."""
    if not corrections:
        return {}
    with zipfile.ZipFile(path) as feed:
        reader = csv.DictReader(io.TextIOWrapper(feed.open("stops.txt"), "utf-8-sig", newline=""))
        stops, header = list(reader), list(reader.fieldnames or [])
    found = {}
    for stop in stops:
        if stop.get("stop_id") in corrections:
            found[stop["stop_id"]] = stop
    result = {}
    for stop_id, correction in corrections.items():
        stop = found.get(stop_id)
        if stop is None:
            result[stop_id] = "missing"
            continue
        try:
            here = (float(stop["stop_lat"]), float(stop["stop_lon"]))
        except (KeyError, TypeError, ValueError):
            here = None
        if here is None or stop.get("stop_name") != correction["name"] or apart(here, correction["found"]) > STOP_MOVED_METERS:
            result[stop_id] = "changed"
            continue
        stop["stop_lat"], stop["stop_lon"] = (f"{value:.6f}" for value in correction["position"])
        result[stop_id] = "moved"
    for stop_id, outcome in result.items():
        if outcome != "moved":
            print(f"Stop correction not applied to {path.name} {stop_id}: {outcome}", flush=True)
    if "moved" in result.values():
        partial = path.with_name(path.name + ".partial")
        with zipfile.ZipFile(path) as original, zipfile.ZipFile(partial, "w", zipfile.ZIP_DEFLATED) as out:
            for member in original.infolist():
                if member.filename == "stops.txt":
                    buffer = io.StringIO()
                    writer = csv.DictWriter(buffer, header, lineterminator="\n")
                    writer.writeheader()
                    writer.writerows(stops)
                    out.writestr("stops.txt", buffer.getvalue())
                else:
                    with original.open(member) as stream, out.open(member.filename, "w", force_zip64=True) as copy:
                        shutil.copyfileobj(stream, copy, 1 << 20)
        partial.replace(path)
    return result


def apart(a, b):
    """Metres between two (lat, lon) points a few hundred metres apart."""
    return math.hypot((a[0] - b[0]) * 110_574, (a[1] - b[1]) * 111_320 * math.cos(math.radians(a[0])))


def whole_feeds(folder, sources, today, timetable=DEFAULT_TIMETABLE):
    """MOTIS plans in all of Germany, so each feed of the timetable is kept whole (DELFI's without what gtfs.de brings)."""
    feeds = {}
    for feed in TIMETABLES[timetable]:
        kept = folder / f"{feed}.gtfs.zip"
        if feed == "delfi":
            filtered = delfi_feed(folder / DELFI_SOURCE, kept)
            (folder / DELFI_SOURCE).unlink()
        elif feed in LONG_DISTANCE_FEEDS:
            filtered = {"longDistanceRoutes": mark_long_distance(folder / f"gtfs-de-{feed}.zip", kept, feed)}
            (folder / f"gtfs-de-{feed}.zip").unlink()
        else:
            filtered = {"longDistanceRoutes": 0}
            (folder / f"gtfs-de-{feed}.zip").rename(kept)
        corrected = correct_stops(kept, STOP_CORRECTIONS.get(feed, {}))
        feeds[feed] = {**inspect_gtfs(kept, today), **filtered, **({"stopCorrections": corrected} if corrected else {})}
    return timetable_summary(feeds, sources, timetable)


def timetable_summary(feeds, sources, timetable=DEFAULT_TIMETABLE):
    delfi = timetable == "delfi"
    modified = sources.get(DELFI_SOURCE if delfi else "gtfs-de-nv.zip", {}).get("lastModified")
    version = f"{'DELFI' if delfi else 'gtfs.de'} {parsedate_to_datetime(modified).date().isoformat()}" if modified else None
    # The narrowest common span: a day only counts as loaded when all feeds cover it.
    return {
        "source": timetable,
        "firstDay": max(value["firstDay"] for value in feeds.values()),
        "lastDay": min(value["lastDay"] for value in feeds.values()),
        "feedVersion": version,
        "feeds": feeds,
        "attribution": DELFI_ATTRIBUTION if delfi else TRANSIT_ATTRIBUTION,
    }


def timetable_of(value):
    """The timetable a release was built from; releases from before DELFI name none and were built from gtfs.de."""
    source = value.get("timetable", {}).get("source") if isinstance(value.get("timetable"), dict) else None
    return source if source in TIMETABLES else DEFAULT_TIMETABLE


def motis_config(timetable, rental=None):
    """MOTIS' import settings. Paths are where the release folder is mounted, for the import and the transit service alike;
    realtime comes from the own fetcher inside the internal network, per feed. Streets for the walks to and from
    the stops; no tiles and no geocoding, those come from the own tile and search services. With rental, the transit service
    reads rental bicycles from the folder rental-fetch writes; MOTIS copies the config into its data at import, and the server
    reads it from there."""
    first, last = date.fromisoformat(timetable["firstDay"]), date.fromisoformat(timetable["lastDay"])
    datasets = "".join(
        f"    {feed}:\n      path: /release/{feed}.gtfs.zip\n      rt:\n        - url: http://realtime:8080/trip-updates/{feed}\n"
        for feed in TIMETABLES[timetable_of({"timetable": timetable})]
    )
    return (
        f"server:\n  port: 8080\n  web_folder: /opt/motis/ui\nosm: /release/{GERMANY_OSM_SOURCE}\ntimetable:\n"
        f"  first_day: {first.isoformat()}\n  num_days: {(last - first).days + 1}\n  with_shapes: true\n  extend_missing_footpaths: true\n"
        f"  route_shapes:\n    mode: missing\n    n_threads: {MOTIS_IMPORT_CPUS}\n"
        f"  datasets:\n{datasets}street_routing: true\nosr_footpath: true\ngeocoding: false\nreverse_geocoding: false\n"
        + (
            "gbfs:\n  feeds:\n"
            + "".join(f"    {provider}:\n      url: {rental['folder']}/{provider}\n" for provider in rental["providers"])
            + f"  update_interval: 60\n  cache_size: {GBFS_CACHE_SIZE}\n"
            if rental
            else ""
        )
    )


def motis_import(folder, release, peaks, timetable, rental=None, shapes=None):
    """MOTIS reads the release folder read-only and writes its data to motis/data, without network. shapes is the motis/data
    folder of a release built on the same OSM extract, whose computed route courses are copied (MOTIS appends to them) so
    that only new routes are computed."""
    work = folder / "motis"
    work.mkdir()
    (work / "config.yml").write_text(motis_config(timetable, rental))
    # The import runs unprivileged like the service.
    os.chown(work, 65534, 65534)
    if shapes and (shapes / "meta" / "route_shapes.json").exists():
        meta = json.loads((shapes / "meta" / "route_shapes.json").read_text())
        (work / "data" / "meta").mkdir(parents=True)
        (work / "data" / "meta" / "route_shapes.json").write_text(json.dumps({key: meta[key] for key in ROUTED_SHAPES_META if key in meta}))
        for source in sorted(shapes.glob(ROUTED_SHAPES)):
            shutil.copyfile(source, work / "data" / source.name)
        for path in (work / "data", work / "data" / "meta", *(work / "data").rglob("*")):
            os.chown(path, 65534, 65534)
    name = f"om-transit-{release.lower()}"
    peaks.names.add(name)
    try:
        run(
            [
                "docker",
                "run",
                "--rm",
                "--name",
                name,
                "--network",
                "none",
                "--log-driver",
                "none",
                "--memory",
                MOTIS_IMPORT_MEMORY,
                "--cpus",
                str(MOTIS_IMPORT_CPUS),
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
    osm, data = RELEASES / base / GERMANY_OSM_SOURCE, RELEASES / base / "motis" / "data"
    if not (osm.exists() and (folder / GERMANY_OSM_SOURCE).exists() and osm.samefile(folder / GERMANY_OSM_SOURCE) and data.is_dir()):
        return None
    return data


def build(inputs=None, today=None, world=None, extract=None, base=None, bicycle=None, car=None, timetable=DEFAULT_TIMETABLE):
    """A release that plans transit with MOTIS in all of Germany, on whole timetables of the kind TIMETABLES names.
    With base, the OSM extract and search volume of that release are taken over and only timetables and the MOTIS import are new.
    bicycle is the info of the Germany-wide bicycle graph the release uses; car the info of its car graph, or None for a release
    without car routes."""
    if not bicycle:
        # The gateway routes bicycles only with GraphHopper.
        raise Rejected("a release needs the Germany-wide bicycle graph")
    # Before the downloads, so a broken image costs no 5 GB download.
    try:
        run(["docker", "build", "-q", "-t", MOTIS_IMAGE, "-f", str(ROOT / "motis.Dockerfile"), str(ROOT)], capture_output=True)
    except subprocess.CalledProcessError:
        raise Rejected("transit image build failed") from None
    release = datetime.now(UTC).strftime("%Y%m%dT%H%M%SZ")
    folder = RELEASES / f"{release}.partial"
    reused = manifest(base) if base else None
    volume = reused["searchVolume"] if reused else f"open-maps-search-{release.lower()}"
    folder.mkdir(parents=True)
    timings, sources = {}, {}
    try:
        with Peaks(folder) as peaks:
            started = time.monotonic()
            for name, source in SOURCES.items():
                if any(name in names for names in TIMETABLE_SOURCES.values()) and name not in TIMETABLE_SOURCES[timetable]:
                    continue
                modified = None
                # The search dump is deleted once imported; the extract is linked. A base without Germany's extract gives only
                # the search, and Germany's streets are downloaded.
                if reused and name in (GERMANY_OSM_SOURCE, SEARCH_SOURCE) and (name == SEARCH_SOURCE or (RELEASES / base / name).exists()):
                    if (RELEASES / base / name).exists():
                        os.link(RELEASES / base / name, folder / name)
                    if name in reused["sources"]:
                        sources[name] = reused["sources"][name]
                    continue
                if inputs:
                    shutil.copyfile(Path(inputs) / name, folder / name)
                else:
                    print(f"Downloading public bulk data: {name}", flush=True)
                    modified = download(source["url"], folder / name)
                    if name in CHECKSUMMED:
                        expected = fetch(source["url"] + ".md5").split()[0].decode()
                        if md5(folder / name) != expected:
                            raise Rejected(f"{name} does not match its checksum")
                sources[name] = {
                    **source,
                    "sha256": sha256(folder / name),
                    "bytes": (folder / name).stat().st_size,
                    "retrievedAt": datetime.now(UTC).isoformat(),
                    "lastModified": modified,
                }
            timings["download"] = round(time.monotonic() - started)
            osm = inspect_pbf(folder / GERMANY_OSM_SOURCE)
            if not osm["bounds"]:
                # The gateway judges points outside the area by this box.
                raise Rejected("OSM extract names no bounding box")
            started = time.monotonic()
            timetable = whole_feeds(folder, sources, today or date.today(), timetable)
            timings["timetable"] = round(time.monotonic() - started)

            started = time.monotonic()
            motis_import(folder, release, peaks, timetable, RENTAL, shapes_of(base, folder))
            timings["graph"] = round(time.monotonic() - started)

            started = time.monotonic()
            world_file, tiles = world or world_tiles(extract)
            timings["tiles"] = round(time.monotonic() - started)

            if not reused:
                started = time.monotonic()
                peaks.names.add(f"om-search-{release.lower()}")
                search_places = import_search(folder, volume, f"om-search-{release.lower()}")
                (folder / SEARCH_SOURCE).unlink()
                timings["search"] = round(time.monotonic() - started)
        # A taken-over search index covers what it covered when it was built, not what a new full build would cover.
        areas = {**PLANNING_AREAS, "bicycle": bicycle["area"], **({"car": car["area"]} if car else {})}
        if reused:
            areas["search"] = Release(reused).areas.get("search")
        write_manifest(
            folder,
            release,
            datetime.now(UTC).isoformat(),
            sources=sources,
            osm=osm,
            timetable=timetable,
            areas=areas,
            realtime={**REALTIME, **({"delfi": DELFI_REALTIME} if timetable["source"] == "delfi" else {})},
            rental=RENTAL,
            tiles=tiles,
            search_volume=volume,
            bicycle=bicycle,
            car=car,
            images={
                "motis": MOTIS_IMAGE,
                "photon": PHOTON_IMAGE,
                **({"pmtiles": PMTILES_IMAGE} if extract else {}),
                "graphhopper": bicycle["image"],
            },
            build={
                "seconds": timings,
                "peakMemoryBytes": peaks.memory,
                "peakFolderBytes": peaks.disk,
                "releaseBytes": sum(f.stat().st_size for f in folder.rglob("*") if f.is_file()),
                "searchVolumeBytes": reused["build"].get("searchVolumeBytes") if reused else volume_bytes(volume),
                "searchPlaces": reused["build"].get("searchPlaces") if reused else search_places,
            },
            reused_from=base,
        )
        # A hard link, so releases sharing a world tiles run store it once; prune removes runs no release links any more.
        os.link(world_file, folder / "world.pmtiles")
        folder.rename(RELEASES / release)
    except BaseException:
        shutil.rmtree(folder, ignore_errors=True)
        if not reused:
            subprocess.run(["docker", "volume", "rm", "-f", volume], capture_output=True)
        raise
    print(f"Built release {release}: timetable {timetable['firstDay']} to {timetable['lastDay']}, OSM {osm['replicationTimestamp']}")
    return release


def serves_live_search(value):
    active = registry().get("active")
    return bool(active) and active != value["id"] and manifest(active).get("searchVolume") == value["searchVolume"]


def validate(release, timeout=900):
    """Runs the release on its own stack and port next to the live one; the live stack is untouched."""
    value = manifest(release)
    environment = compose_environment(release, VALIDATION_PORT)
    # A second Photon on the volume the live search runs on would corrupt its index; activation probes that search instead.
    search = not serves_live_search(value)
    started = time.monotonic()
    compose(VALIDATION_PROJECT, environment, "up", "-d", "--build", "--quiet-pull", *stack_services(value, search))
    try:
        failures = wait_until_answering(VALIDATION_PORT, value, timeout, search=search, project=VALIDATION_PROJECT)
    finally:
        compose(VALIDATION_PROJECT, environment, "down")
    value["validation"] = {
        "at": datetime.now(UTC).isoformat(),
        "passed": not failures,
        "failures": failures,
        "seconds": round(time.monotonic() - started),
        "searchProbed": search,
    }
    save_manifest(release, value)
    if failures:
        raise Rejected("validation failed: " + "; ".join(failures))
    print(f"Release {release} validated in {value['validation']['seconds']} s")


def switch(release, timeout, token):
    write_env(release)
    started = time.monotonic()
    value = manifest(release)
    services = stack_services(value)
    compose(LIVE_PROJECT, compose_environment(release, LIVE_PORT), "up", "-d", "--build", "--quiet-pull", *services)
    # Services the previous release ran and this one does not: the car graph or rental bicycles.
    unused = [name for name in ("car", "rental-fetch") if name not in services]
    # compose rm without service names removes the whole stack.
    if unused:
        compose(LIVE_PROJECT, compose_environment(release, LIVE_PORT), "rm", "--stop", "--force", *unused)
    return wait_until_answering(LIVE_PORT, manifest(release), timeout, token, project=LIVE_PROJECT), round(time.monotonic() - started)


def activate(release, timeout=900, require_validation=True):
    """Maintenance is announced while services restart; failing probes bring the previous release back."""
    value = manifest(release)
    if not Release(value).plannable:
        # Also refuses a rollback to an OTP release: the gateway could neither route bicycles nor plan transit with it.
        raise Rejected(f"release {release} was not built for MOTIS with a Germany-wide bicycle graph")
    if require_validation and not value.get("validation", {}).get("passed"):
        raise Rejected(f"release {release} is not validated")
    state = registry()
    previous = state["active"]
    MAINTENANCE.parent.mkdir(parents=True, exist_ok=True)
    # Users get the maintenance answer; only the switch's own probes, which know this token, reach the services.
    token = secrets.token_hex(16)
    MAINTENANCE.write_text(token)
    # Stays behind if this process dies mid-switch (host sleep, kill), so status can tell what the stack may be running.
    save_registry({**state, "switchingTo": release})
    try:
        failures, seconds = switch(release, timeout, token)
        if failures:
            if previous and previous != release:
                rollback_failures, rollback_seconds = switch(previous, timeout, token)
                print(
                    f"Rolled back to {previous} in {rollback_seconds} s"
                    + (f", still failing: {rollback_failures}" if rollback_failures else "")
                )
            save_registry(state)
            raise Rejected("activation failed: " + "; ".join(failures))
    finally:
        MAINTENANCE.unlink(missing_ok=True)
    value.setdefault("activations", []).append({"at": datetime.now(UTC).isoformat(), "maintenanceSeconds": seconds})
    save_manifest(release, value)
    save_registry({"active": release, "previous": previous if previous != release else state.get("previous")})
    print(f"Release {release} active; maintenance took {seconds} s")


def rollback(timeout=900):
    state = registry()
    if not state.get("previous"):
        raise Rejected("no previous release")
    activate(state["previous"], timeout, require_validation=False)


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


def publication_check_due(now, last_publication):
    """In the Saturday windows the timer fires every 15 or 5 minutes; once this week's timetables are in, hourly is enough again."""
    if now.weekday() != 5 or (now.hour not in NIGHT_PUBLICATION_HOURS and now.hour not in PUBLICATION_HOURS):
        return True
    return last_publication is None or now - last_publication > timedelta(days=1) or now.minute < 5


def base_refresh_due(now, current, last_attempt):
    # Not in Saturday's night: a new OSM extract computes all routes' courses afresh (about 1.5 hours), and the update
    # would wait that long to take over gtfs.de's new timetables, whose realtime does not match the old ones. Sunday instead.
    if now.hour not in BASE_REFRESH_HOURS or now.weekday() == SATURDAY or last_attempt == now.date().isoformat():
        return False
    retrieved = current.get("sources", {}).get(GERMANY_OSM_SOURCE, {}).get("retrievedAt")
    return not retrieved or now - datetime.fromisoformat(retrieved) >= BASE_MAX_AGE


def reusable_search(active, current):
    # Releases from before Photon carry a Nominatim volume the search service can no longer read.
    return bool(active and current.get("searchVolume") and current.get("images", {}).get("photon") == PHOTON_IMAGE)


def reusable_base(active, current):
    osm = GERMANY_OSM_SOURCE
    return reusable_search(active, current) and bool(current.get("sources", {}).get(osm) and (RELEASES / active / osm).exists())


def active_world(active, current):
    """The map does not need to follow weekly; reusing the active world tiles avoids an 87 GB download."""
    tiles = current.get("tiles", {})
    return (RELEASES / active / "world.pmtiles", tiles) if tiles.get("file") == "world.pmtiles" and not tiles.get("extract") else None


def renewed_graph(kind, current, full, now=None):
    """The active release's bicycle or car graph, renewed in a full refresh once it is BICYCLE_MAX_AGE old. A failed renewal keeps
    the old graph: a month-old street network is no reason to hold back new timetables or a new search index."""
    graph = current.get(kind)
    if not graph or not full:
        return graph
    retrieved = graph.get("source", {}).get("retrievedAt")
    if retrieved and (now or datetime.now(UTC)) - datetime.fromisoformat(retrieved) < BICYCLE_MAX_AGE:
        return graph
    try:
        return street_graph(kind)
    except (Rejected, subprocess.CalledProcessError, OSError) as reason:
        print(f"Keeping {kind} graph {graph.get('graph')}: {reason}")
        return graph


def renew(active, current, base, attempt, timeout):
    prune()
    full = base is None
    bicycle = renewed_graph("bicycle", current, full)
    # Two new graphs would both start fresh on the validation stack and make the night's build twice as long; the car waits for
    # the next full refresh, about a week later.
    car = renewed_graph("car", current, full and bicycle == current.get("bicycle"))
    release = build(world=active_world(active, current), base=base, bicycle=bicycle, car=car, timetable=timetable_of(current))
    # Only a release that got built counts as an attempt: a failed download is tried again on the next run.
    save_registry({**registry(), **attempt})
    validate(release, timeout)
    activate(release, timeout)
    prune()


def publication(values):
    """What lastAttempt records for the PUBLICATIONS of a timetable: one source's Last-Modified as is (as before DELFI), several
    as a list."""
    return values[0] if len(values) == 1 else list(values)


def update(timeout=900, now=None):
    """Follows the publications of the active release's timetable: realtime only matches the newest timetables, and gtfs.de's
    trip ids change with every publication. A new publication only renews timetables and graph; OSM and search follow at night
    once they are BASE_MAX_AGE old. Each publication and each night is attempted once, so a release that fails validation is not
    rebuilt every run."""
    now = now or datetime.now(UTC)
    state = registry()
    active = state.get("active")
    current = manifest(active) if active else {}
    names = PUBLICATIONS[timetable_of(current)]
    known = [current.get("sources", {}).get(name, {}).get("lastModified") for name in names]
    attempted = state.get("lastAttempt")
    seen = [http_date(value) for value in [*known, *(attempted if isinstance(attempted, list) else [attempted])]]
    if publication_check_due(now, max((moment for moment in seen if moment), default=None)):
        announced = publication([published(SOURCES[name]["url"], since=since) for name, since in zip(names, known)])
        if announced not in (publication(known), attempted):
            renew(active, current, active if reusable_base(active, current) else None, {"lastAttempt": announced}, timeout)
            return
        print(f"No new timetables since {announced}")
    if base_refresh_due(now, current, state.get("lastBaseAttempt")):
        renew(active, current, None, {"lastBaseAttempt": now.date().isoformat()}, timeout)


def prune():
    state = registry()
    keep = {state.get("active"), state.get("previous")}

    def search_volume(folder):
        return json.loads((folder / "manifest.json").read_text()).get("searchVolume") if (folder / "manifest.json").exists() else None

    folders = list(RELEASES.iterdir()) if RELEASES.exists() else []
    in_use = {search_volume(folder) for folder in folders if folder.name in keep}
    for folder in folders:
        if folder.name in keep:
            continue
        volume = search_volume(folder)
        shutil.rmtree(folder)
        if volume and volume != LEGACY_SEARCH_VOLUME and volume not in in_use:
            subprocess.run(["docker", "volume", "rm", "-f", volume], capture_output=True)
        print(f"Removed release {folder.name}")
    for tiles in WORLD.glob("*.pmtiles") if WORLD.exists() else []:
        if tiles.stat().st_nlink == 1:
            tiles.unlink()
            print(f"Removed world tiles {tiles.name}")
    manifests = (
        [json.loads((folder / "manifest.json").read_text()) for folder in RELEASES.iterdir() if (folder / "manifest.json").exists()]
        if RELEASES.exists()
        else []
    )
    for kind in ("bicycle", "car"):
        graphs = {value.get(kind, {}).get("graph") for value in manifests}
        for graph in graph_folder(kind).iterdir() if graph_folder(kind).exists() else []:
            # A graph still being built ends in .partial and belongs to that build.
            if graph.name not in graphs and not graph.name.endswith(".partial"):
                shutil.rmtree(graph)
                print(f"Removed {kind} graph {graph.name}")


def status():
    state = registry()
    print(json.dumps({"active": state["active"], "previous": state["previous"], "maintenance": MAINTENANCE.exists()}, indent=2))
    if state.get("switchingTo"):
        print(f"Interrupted switch to {state['switchingTo']}: the live stack may run either release; run activate again.")
    for folder in sorted(RELEASES.iterdir()) if RELEASES.exists() else []:
        if (folder / "manifest.json").exists():
            value = json.loads((folder / "manifest.json").read_text())
            print(
                f"{folder.name}: timetable {timetable_of(value)} {value['timetable']['firstDay']}..{value['timetable']['lastDay']}, OSM {value['osm']['replicationTimestamp']},"
                f" validated {value.get('validation', {}).get('passed')}"
            )


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    build_parser = commands.add_parser("build")
    build_parser.add_argument(
        "--inputs",
        help="folder with the files named in SOURCES (and bicycle.osm.pbf or car.osm.pbf for a new graph) instead of downloading",
    )
    build_parser.add_argument(
        "--world-extract", metavar="W,S,E,N", help="cut this bounding box from the world tiles instead of downloading the planet"
    )
    build_parser.add_argument(
        "--new-bicycle-graph", action="store_true", help="build a new Germany-wide bicycle graph instead of taking over the active one"
    )
    build_parser.add_argument(
        "--new-car-graph", action="store_true", help="build a new Germany-wide car graph instead of taking over the active one"
    )
    build_parser.add_argument(
        "--keep-active-base", action="store_true", help="take over the active release's world tiles, search index and Germany's streets"
    )
    build_parser.add_argument(
        "--timetable",
        choices=sorted(TIMETABLES),
        help="build from this timetable instead of the active release's (gtfs.de without an active release)",
    )
    for name in ("validate", "activate"):
        commands.add_parser(name).add_argument("release")
    commands.add_parser("rollback")
    commands.add_parser("status")
    commands.add_parser("prune")
    commands.add_parser("update")
    arguments = parser.parse_args()
    try:
        if arguments.command == "build":
            active = registry().get("active")
            current = manifest(active) if active else {}
            # Before the graphs, which take up to 70 minutes.
            if arguments.keep_active_base and not reusable_search(active, current):
                raise Rejected("the active release has no search index to take over")
            bicycle = bicycle_graph(arguments.inputs) if arguments.new_bicycle_graph else current.get("bicycle")
            car = car_graph(arguments.inputs) if arguments.new_car_graph else current.get("car")
            keep = arguments.keep_active_base
            build(
                arguments.inputs,
                extract=arguments.world_extract,
                bicycle=bicycle,
                car=car,
                world=active_world(active, current) if keep else None,
                base=active if keep else None,
                timetable=arguments.timetable or timetable_of(current),
            )
        elif arguments.command in ("validate", "activate"):
            {"validate": validate, "activate": activate}[arguments.command](arguments.release)
        else:
            if arguments.command == "update":
                # Rides on the update timer instead of a timer of its own: at most one attempt a day, never failing the update.
                geoip.refresh(DATA / "geoip" / "de.bin")
            {"rollback": rollback, "status": status, "prune": prune, "update": update}[arguments.command]()
    except Rejected as reason:
        sys.exit(f"Rejected: {reason}")


if __name__ == "__main__":
    main()
