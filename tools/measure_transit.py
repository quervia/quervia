"""Measures transit routers (OTP, MOTIS, GraphHopper-PT) on the live server next to the running service.

Each candidate builds and serves in its own container with a fixed memory and CPU limit; a guard kills the measured
container when the host runs short of memory or disk, so the live service keeps its share. Nothing of the live service
is changed: the Köln–Bonn inputs are copied from the active release, everything else lives under WORK.

Usage on the server (as root, in tmux):
    python3 measure_transit.py sources            # downloads gtfs.de feeds and the Germany OSM extract, records sizes
    python3 measure_transit.py run kb             # all three candidates on Köln–Bonn
    python3 measure_transit.py run de             # all three candidates on Germany
    python3 measure_transit.py run de motis       # a single candidate
    python3 measure_transit.py cleanup [--all]    # removes graphs (and with --all also sources); results stay
Results: WORK/results.jsonl (one JSON object per step) and WORK/result.md (readable summary).
"""

import csv
import hashlib
import io
import json
import os
import shutil
import subprocess
import sys
import tarfile
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import zipfile
from datetime import UTC, date, datetime, timedelta
from pathlib import Path

WORK = Path(os.environ.get("MEASURE_WORK", "/root/measure-transit"))
LIVE = Path(os.environ.get("OPEN_MAPS", "/opt/open-maps")) / "backend" / "data"
SOURCES, RUNS = WORK / "sources", WORK / "runs"
RESULTS, REPORT = WORK / "results.jsonl", WORK / "result.md"
PORT = 18760
CPUS = "6"
# The live service needs about 8 GiB, up to 12 GiB under load; below these the measured container is killed.
MIN_AVAILABLE = 3 * 2**30
MIN_DISK = 60 * 10**9
LIMITS = {"kb": {"build": "8g", "serve": "8g"}, "de": {"build": "16g", "serve": "12g"}}
BUILD_TIMEOUT, READY_TIMEOUT = 4 * 3600, 45 * 60
USER_AGENT = "open-maps-measure"

OTP_IMAGE = "opentripplanner/opentripplanner:2.10.0@sha256:8d54e5c589186707ee365417f2202dc878c451fa3001b8edff07019531100933"
GH_IMAGE = "open-maps-graphhopper:11.1"
MOTIS_BASE = "debian:trixie-slim"
FEEDS = ("fv", "rv", "nv")
GTFS_DE = {feed: f"https://download.gtfs.de/germany/{feed}_free/latest.zip" for feed in FEEDS}
# Looked up only (HEAD); the combined feed would be the alternative to three separate feeds.
GTFS_DE_FULL = "https://download.gtfs.de/germany/free/latest.zip"
OSM_DE = "https://download.geofabrik.de/europe/germany-latest.osm.pbf"
MOTIS_RELEASE = "https://api.github.com/repos/motis-project/motis/releases/latest"

POINTS = {
    "Bonn UN Campus": (50.7200, 7.1150),
    "Köln Zoo": (50.9580, 6.9730),
    "Bonn-Beuel Bf": (50.7383, 7.1273),
    "Bonn Hbf": (50.7317, 7.0969),
    "Euskirchen Bf": (50.6596, 6.7909),
    "Köln Dom": (50.9413, 6.9583),
    "Gummersbach Bf": (51.0270, 7.5640),
    "Siegburg Bf": (50.7935, 7.2027),
    "Aachen Hbf": (50.7678, 6.0911),
    "München Hbf": (48.1402, 11.5600),
    "Hamburg Hbf": (53.5526, 10.0067),
    "Freiburg Hbf": (47.9977, 7.8421),
    "Berlin Alexanderplatz": (52.5219, 13.4132),
    "Dresden Hbf": (51.0405, 13.7320),
    "Koblenz Hbf": (50.3510, 7.5880),
    "Mainz Hbf": (50.0013, 8.2589),
    "Frankfurt Hbf": (50.1071, 8.6638),
    "Flensburg Bf": (54.7745, 9.4369),
    "Garmisch-Partenkirchen Bf": (47.4917, 11.0960),
    "Siegen Hbf": (50.8750, 8.0170),
}
# The same five as quality_samples.py; Germany adds long distance with changes, regional across several associations, rural.
PROBES = {
    "kb": [
        ("Bonn UN Campus", "Köln Zoo"),
        ("Bonn-Beuel Bf", "Bonn Hbf"),
        ("Euskirchen Bf", "Köln Dom"),
        ("Gummersbach Bf", "Siegburg Bf"),
        ("Aachen Hbf", "Köln Dom"),
    ],
    "de": [
        ("Bonn UN Campus", "Köln Zoo"),
        ("Aachen Hbf", "Köln Dom"),
        ("Köln Dom", "München Hbf"),
        ("Hamburg Hbf", "Freiburg Hbf"),
        ("Berlin Alexanderplatz", "Dresden Hbf"),
        ("Aachen Hbf", "Koblenz Hbf"),
        ("Mainz Hbf", "Frankfurt Hbf"),
        ("Gummersbach Bf", "Siegen Hbf"),
        ("Flensburg Bf", "Garmisch-Partenkirchen Bf"),
    ],
}

OTP_QUERY = """query P($from: InputCoordinates!, $to: InputCoordinates!, $date: String!, $time: String!) {
  plan(from: $from, to: $to, date: $date, time: $time, transportModes: [{mode: WALK}, {mode: TRANSIT}], numItineraries: 3) {
    itineraries { startTime endTime legs { mode route { shortName longName } trip { tripShortName } } }
  }
}"""


def log(*parts):
    print(datetime.now(UTC).strftime("%H:%M:%S"), *parts, flush=True)


def record(value):
    value = {"at": datetime.now(UTC).isoformat(timespec="seconds"), **value}
    WORK.mkdir(parents=True, exist_ok=True)
    with RESULTS.open("a") as out:
        out.write(json.dumps(value, ensure_ascii=False) + "\n")
    log(json.dumps(value, ensure_ascii=False)[:600])
    report()


def gib(value):
    return f"{value / 2**30:.1f} GiB" if value is not None else "–"


def sh(*args, check=True, **kw):
    return subprocess.run(args, check=check, capture_output=True, text=True, **kw)


def available():
    for line in Path("/proc/meminfo").read_text().splitlines():
        if line.startswith("MemAvailable:"):
            return int(line.split()[1]) * 1024
    return None


def free_disk():
    return shutil.disk_usage(WORK).free


def folder_bytes(path):
    return sum(f.stat().st_size for f in Path(path).rglob("*") if f.is_file()) if Path(path).exists() else 0


def live_memory():
    out = sh("docker", "stats", "--no-stream", "--format", "{{.Name}} {{.MemUsage}}", check=False).stdout
    return {
        line.split()[0].removeprefix("open-maps-app-"): line.split(" ", 1)[1].split(" / ")[0]
        for line in out.splitlines()
        if line.startswith("open-maps-app-")
    }


def live_health():
    try:
        with urllib.request.urlopen("http://127.0.0.1:18750/health", timeout=5) as response:
            return response.status
    except Exception as error:  # the measurement notes it and goes on; the guard decides about stopping
        return str(error)[:80]


def parse_size(text):
    text = text.strip()
    for unit, factor in (("GiB", 2**30), ("MiB", 2**20), ("KiB", 2**10), ("GB", 10**9), ("MB", 10**6), ("kB", 10**3), ("B", 1)):
        if text.endswith(unit):
            return int(float(text[: -len(unit)]) * factor)
    return 0


class Guard:
    """Samples the measured container every 5 s; kills it when the host runs short of memory or disk."""

    def __init__(self, name):
        self.name, self.peak, self.min_available, self.min_disk, self.killed, self.health_failures = name, 0, None, None, None, 0
        self.stop = threading.Event()
        self.thread = threading.Thread(target=self.watch, daemon=True)

    def __enter__(self):
        self.thread.start()
        return self

    def __exit__(self, *exc):
        self.stop.set()
        self.thread.join()

    def watch(self):
        tick = 0
        while not self.stop.wait(5):
            tick += 1
            memory, disk = available(), free_disk()
            self.min_available = memory if self.min_available is None else min(self.min_available, memory)
            self.min_disk = disk if self.min_disk is None else min(self.min_disk, disk)
            usage = sh("docker", "stats", "--no-stream", "--format", "{{.MemUsage}}", self.name, check=False).stdout.split(" / ")[0]
            if usage:
                self.peak = max(self.peak, parse_size(usage))
            if tick % 6 == 0 and live_health() != 200:
                self.health_failures += 1
            if memory < MIN_AVAILABLE or disk < MIN_DISK:
                self.killed = f"guard: available {gib(memory)}, disk free {disk / 10**9:.0f} GB"
                log(self.killed, "- killing", self.name)
                sh("docker", "kill", self.name, check=False)
                return


def download(url, target):
    request = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
    with urllib.request.urlopen(request, timeout=120) as response, open(target, "wb") as out:
        shutil.copyfileobj(response, out, 1 << 20)
        return response.headers.get("Last-Modified")


def head(url):
    request = urllib.request.Request(url, method="HEAD", headers={"User-Agent": USER_AGENT})
    try:
        with urllib.request.urlopen(request, timeout=30) as response:
            return {
                "status": response.status,
                "bytes": int(response.headers.get("Content-Length") or 0),
                "lastModified": response.headers.get("Last-Modified"),
            }
    except urllib.error.HTTPError as error:
        return {"status": error.code}
    except Exception as error:
        return {"status": str(error)[:80]}


def digest(path, kind="sha256"):
    value = hashlib.new(kind)
    with open(path, "rb") as stream:
        for block in iter(lambda: stream.read(1 << 20), b""):
            value.update(block)
    return value.hexdigest()


def gtfs_stats(path):
    """Counts and the service span of a feed, without unpacking it to disk."""
    with zipfile.ZipFile(path) as feed:

        def rows(name):
            if name not in feed.namelist():
                return
            yield from csv.DictReader(io.TextIOWrapper(feed.open(name), "utf-8-sig", newline=""))

        counts = {name: sum(1 for _ in rows(f"{name}.txt")) for name in ("agency", "routes", "stops", "trips", "stop_times")}
        days = []
        for row in rows("calendar.txt"):
            days += [row["start_date"], row["end_date"]]
        days += [row["date"] for row in rows("calendar_dates.txt") if row.get("exception_type") == "1"]
        info = next(rows("feed_info.txt"), {}) or {}
        return {
            **counts,
            "firstDay": min(days) if days else None,
            "lastDay": max(days) if days else None,
            "unpackedBytes": sum(item.file_size for item in feed.infolist()),
            "files": sorted(feed.namelist()),
            "publisher": info.get("feed_publisher_name"),
            "version": info.get("feed_version"),
        }


def sources():
    SOURCES.mkdir(parents=True, exist_ok=True)
    record(
        {"step": "sources-head", "deFull": head(GTFS_DE_FULL), **{feed: head(url) for feed, url in GTFS_DE.items()}, "osm": head(OSM_DE)}
    )
    for feed, url in GTFS_DE.items():
        target = SOURCES / f"{feed}.zip"
        started = time.monotonic()
        modified = download(url, target)
        record(
            {
                "step": "source",
                "name": f"gtfs.de {feed}",
                "url": url,
                "lastModified": modified,
                "bytes": target.stat().st_size,
                "sha256": digest(target),
                "seconds": round(time.monotonic() - started),
                "stats": gtfs_stats(target),
            }
        )
    target = SOURCES / "germany.osm.pbf"
    started = time.monotonic()
    modified = download(OSM_DE, target)
    expected = (
        urllib.request.urlopen(urllib.request.Request(OSM_DE + ".md5", headers={"User-Agent": USER_AGENT}), timeout=30)
        .read()
        .split()[0]
        .decode()
    )
    actual = digest(target, "md5")
    record(
        {
            "step": "source",
            "name": "OSM Deutschland",
            "url": OSM_DE,
            "lastModified": modified,
            "bytes": target.stat().st_size,
            "md5ok": actual == expected,
            "seconds": round(time.monotonic() - started),
        }
    )
    if actual != expected:
        sys.exit("Germany extract does not match its checksum")


def kb_inputs():
    """The Köln–Bonn inputs of the active live release, copied so the live folder stays untouched."""
    target = SOURCES / "kb"
    if not (target / "region.osm.pbf").exists():
        active = json.loads((LIVE / "releases.json").read_text())["active"]
        target.mkdir(parents=True, exist_ok=True)
        for name in ["region.osm.pbf"] + [f"{feed}.gtfs.zip" for feed in FEEDS]:
            shutil.copyfile(LIVE / "releases" / active / name, target / (name if name == "region.osm.pbf" else name.replace(".gtfs", "")))
        record({"step": "kb-inputs", "release": active, "bytes": folder_bytes(target)})
    return target / "region.osm.pbf", [target / f"{feed}.zip" for feed in FEEDS]


def inputs(area):
    if area == "kb":
        return kb_inputs()
    return SOURCES / "germany.osm.pbf", [SOURCES / f"{feed}.zip" for feed in FEEDS]


def probe_day():
    today = date.today()
    return today + timedelta(days=(2 - today.weekday()) % 7 or 7)


def get(url, body=None, timeout=120):
    request = urllib.request.Request(
        url, json.dumps(body).encode() if body is not None else None, {"Content-Type": "application/json"} if body is not None else {}
    )
    started = time.perf_counter()
    try:
        with urllib.request.urlopen(request, timeout=timeout) as response:
            status, answer = response.status, json.load(response)
    except urllib.error.HTTPError as error:
        status, answer = error.code, error.read().decode(errors="replace")[:300]
    except Exception as error:
        status, answer = str(error)[:120], None
    return status, answer, round((time.perf_counter() - started) * 1000)


# Each candidate: how to build, how to serve, how to ask and how to read the answer.


def otp_build(run, osm, feeds, limit):
    for feed in feeds:
        shutil.copyfile(feed, run / f"{feed.stem}.gtfs.zip")
    shutil.copyfile(osm, run / "osm.pbf")
    (run / "build-config.json").write_text(
        json.dumps(
            {
                "osm": [{"source": "osm.pbf", "osmTagMapping": "germany"}],
                "transitFeeds": [{"type": "gtfs", "feedId": f.stem, "source": f"{f.stem}.gtfs.zip"} for f in feeds],
            }
        )
    )
    return [
        "-e",
        f"JAVA_TOOL_OPTIONS=-Xmx{heap(limit)} -XX:+ExitOnOutOfMemoryError -XX:-HeapDumpOnOutOfMemoryError",
        "-v",
        f"{run}:/var/opentripplanner",
        OTP_IMAGE,
        "--build",
        "--save",
    ], run / "graph.obj"


def otp_serve(run, limit):
    for name in ("osm.pbf", *tuple(p.name for p in run.glob("*.gtfs.zip"))):
        (run / name).unlink(missing_ok=True)
    return [
        "-e",
        f"JAVA_TOOL_OPTIONS=-Xmx{heap(limit)} -XX:+ExitOnOutOfMemoryError -XX:-HeapDumpOnOutOfMemoryError",
        "-v",
        f"{run}:/var/opentripplanner:ro",
        "-p",
        f"127.0.0.1:{PORT}:8080",
        OTP_IMAGE,
        "--load",
        "--serve",
    ]


def otp_ask(start, end, day):
    variables = {"from": {"lat": start[0], "lon": start[1]}, "to": {"lat": end[0], "lon": end[1]}, "date": day.isoformat(), "time": "08:00"}
    status, answer, ms = get(f"http://127.0.0.1:{PORT}/otp/gtfs/v1", {"query": OTP_QUERY, "variables": variables})
    found = []
    if status == 200 and isinstance(answer, dict):
        for item in ((answer.get("data") or {}).get("plan") or {}).get("itineraries") or []:
            rides = [leg for leg in item["legs"] if leg["mode"] != "WALK"]
            lines = " → ".join(
                (leg.get("route") or {}).get("shortName") or (leg.get("trip") or {}).get("tripShortName") or leg["mode"] for leg in rides
            )
            found.append(
                f"{round((item['endTime'] - item['startTime']) / 60000)} min, {max(0, len(rides) - 1)} Umst., {lines or 'nur Fußweg'}"
            )
    return status, found, ms


def gh_config(run, osm, feeds):
    (run / "pt.yml").write_text(f"""graphhopper:
  datareader.file: /source/{osm.name}
  gtfs.file: {",".join(f"/source/{f.name}" for f in feeds)}
  graph.location: /graph
  profiles:
    - name: foot
      custom_model_files: [foot.json]
  profiles_ch: []
  profiles_lm: []
  # GraphHopper 11.1 PT refuses to import without these.
  graph.encoded_values: foot_access, foot_priority, foot_average_speed, hike_rating, country, road_class, foot_road_access, mtb_rating
  import.osm.ignored_highways: motorway,motorway_link,trunk,trunk_link
  graph.dataaccess.default_type: RAM_STORE
server:
  application_connectors:
    - type: http
      port: 8989
      bind_host: 0.0.0.0
  request_log:
    appenders: []
  admin_connectors:
    - type: http
      port: 8990
      bind_host: 127.0.0.1
logging:
  level: WARN
""")
    (run / "graph").mkdir(exist_ok=True)
    os.chown(run / "graph", 65534, 65534)
    source = osm.parent
    for feed in feeds:
        if feed.parent != source:
            raise SystemExit("GraphHopper expects OSM and feeds in one folder")
    return ["-v", f"{source}:/source:ro", "-v", f"{run}/pt.yml:/opt/pt.yml:ro", "-v", f"{run}/graph:/graph"]


def gh_build(run, osm, feeds, limit):
    mounts = gh_config(run, osm, feeds)
    return [
        "-e",
        f"JAVA_TOOL_OPTIONS=-Xmx{heap(limit)} -XX:+ExitOnOutOfMemoryError -XX:-HeapDumpOnOutOfMemoryError",
        *mounts,
        "--entrypoint",
        "java",
        GH_IMAGE,
        "-jar",
        "/opt/graphhopper.jar",
        "import",
        "/opt/pt.yml",
    ], run / "graph" / "properties.txt"


def gh_serve(run, limit, osm=None, feeds=None):
    mounts = gh_config(run, osm, feeds)
    return [
        "-e",
        f"JAVA_TOOL_OPTIONS=-Xmx{heap(limit)} -XX:+ExitOnOutOfMemoryError -XX:-HeapDumpOnOutOfMemoryError",
        *mounts,
        "-p",
        f"127.0.0.1:{PORT}:8989",
        "--entrypoint",
        "java",
        GH_IMAGE,
        "-jar",
        "/opt/graphhopper.jar",
        "server",
        "/opt/pt.yml",
    ]


def berlin(day, clock="08:00"):
    """08:00 in Berlin as UTC, for the APIs that take an instant."""
    offset = 2 if 3 < day.month < 11 else 1
    hours, minutes = map(int, clock.split(":"))
    return datetime(day.year, day.month, day.day, hours - offset, minutes, tzinfo=UTC).strftime("%Y-%m-%dT%H:%M:%SZ")


def gh_ask(start, end, day):
    query = urllib.parse.urlencode(
        [
            ("point", f"{start[0]},{start[1]}"),
            ("point", f"{end[0]},{end[1]}"),
            ("pt.earliest_departure_time", berlin(day)),
            ("pt.limit_solutions", "3"),
            ("locale", "de"),
        ]
    )
    status, answer, ms = get(f"http://127.0.0.1:{PORT}/route-pt?{query}")
    found = []
    if status == 200 and isinstance(answer, dict):
        for path in answer.get("paths", [])[:3]:
            rides = [leg for leg in path.get("legs", []) if leg.get("type") == "pt"]
            lines = " → ".join(leg.get("route_id") or leg.get("trip_headsign") or "pt" for leg in rides)
            found.append(f"{round(path.get('time', 0) / 60000)} min, {max(0, len(rides) - 1)} Umst., {lines or 'nur Fußweg'}")
    return status, found, ms


def motis_binary():
    """The latest MOTIS release, unpacked once under WORK/motis; returns its folder and version."""
    folder = WORK / "motis"
    if not (folder / "motis").exists():
        release = json.load(urllib.request.urlopen(urllib.request.Request(MOTIS_RELEASE, headers={"User-Agent": USER_AGENT}), timeout=30))
        asset = next(a for a in release["assets"] if a["name"] == "motis-linux-amd64.tar.bz2")
        folder.mkdir(parents=True, exist_ok=True)
        download(asset["browser_download_url"], WORK / asset["name"])
        # The server has no bzip2, so tar -xj fails; Python unpacks .tar.bz2 itself.
        with tarfile.open(WORK / asset["name"], "r:bz2") as archive:
            archive.extractall(folder, filter="tar")
        found = next(folder.rglob("motis"))
        if found != folder / "motis":
            for item in found.parent.iterdir():
                item.rename(folder / item.name)
        record({"step": "motis-release", "tag": release["tag_name"], "sha256": digest(WORK / asset["name"])})
    return folder


def motis_build(run, osm, feeds, limit):
    binary = motis_binary()
    data = run / "in"
    data.mkdir(exist_ok=True)
    shutil.copyfile(osm, data / "osm.pbf")
    for feed in feeds:
        shutil.copyfile(feed, data / feed.name)
    # Street routing and footpaths like OTP; no map tiles and no geocoding, those come from the own tiles and Photon.
    datasets = "".join(f"    {f.stem}:\n      path: in/{f.name}\n" for f in feeds)
    (run / "config.yml").write_text(f"""server:
  port: 8080
  web_folder: /opt/motis/ui
osm: in/osm.pbf
timetable:
  first_day: TODAY
  num_days: 40
  with_shapes: true
  extend_missing_footpaths: true
  datasets:
{datasets}street_routing: true
osr_footpath: true
geocoding: false
reverse_geocoding: false
""")
    return ["-v", f"{binary}:/opt/motis:ro", "-v", f"{run}:/run", "-w", "/run", MOTIS_BASE, "/opt/motis/motis", "import"], run / "data"


def motis_serve(run, limit):
    shutil.rmtree(run / "in", ignore_errors=True)
    return [
        "-v",
        f"{WORK / 'motis'}:/opt/motis:ro",
        "-v",
        f"{run}:/run",
        "-w",
        "/run",
        "-p",
        f"127.0.0.1:{PORT}:8080",
        MOTIS_BASE,
        "/opt/motis/motis",
        "server",
    ]


def motis_ask(start, end, day):
    found = []
    for version in ("v5", "v1"):
        query = urllib.parse.urlencode(
            {"fromPlace": f"{start[0]},{start[1]}", "toPlace": f"{end[0]},{end[1]}", "time": berlin(day), "numItineraries": "3"}
        )
        status, answer, ms = get(f"http://127.0.0.1:{PORT}/api/{version}/plan?{query}")
        if status != 404:
            break
    if status == 200 and isinstance(answer, dict):
        for item in answer.get("itineraries", [])[:3]:
            rides = [leg for leg in item.get("legs", []) if leg.get("mode") not in ("WALK", "BIKE", "CAR")]
            lines = " → ".join(leg.get("routeShortName") or leg.get("tripShortName") or leg.get("mode") for leg in rides)
            found.append(
                f"{round(item.get('duration', 0) / 60)} min, {item.get('transfers', max(0, len(rides) - 1))} Umst., {lines or 'nur Fußweg'}"
            )
    return status, found, ms


CANDIDATES = {
    "otp": {"name": "OTP 2.10", "build": otp_build, "serve": otp_serve, "ask": otp_ask},
    "motis": {"name": "MOTIS", "build": motis_build, "serve": motis_serve, "ask": motis_ask},
    "gh": {"name": "GraphHopper 11.1 PT", "build": gh_build, "serve": gh_serve, "ask": gh_ask},
}


def heap(limit):
    """Java heap: the container limit less 2 GiB for the rest of the JVM."""
    return f"{int(limit[:-1]) - 2}g"


def container(name, limit, args, timeout=None, detach=False):
    base = ["docker", "run", "--name", name, "--memory", limit, "--memory-swap", limit, "--cpus", CPUS, "--log-driver", "json-file"]
    if detach:
        return subprocess.run([*base, "-d", *args], check=True, capture_output=True, text=True)
    return subprocess.run([*base, "--network", "none", *args], capture_output=True, text=True, timeout=timeout)


def remove(name):
    sh("docker", "rm", "-f", name, check=False)


def wait_ready(ask, name, guard):
    started = time.monotonic()
    start, end = POINTS["Bonn UN Campus"], POINTS["Köln Zoo"]
    while time.monotonic() - started < READY_TIMEOUT:
        if guard.killed or sh("docker", "inspect", "-f", "{{.State.Running}}", name, check=False).stdout.strip() != "true":
            return None
        status, _, _ = ask(start, end, probe_day())
        if status == 200:
            return round(time.monotonic() - started)
        time.sleep(10)
    return None


def stats(name):
    usage = sh("docker", "stats", "--no-stream", "--format", "{{.MemUsage}}", name, check=False).stdout.split(" / ")[0]
    return parse_size(usage) if usage else None


def measure(area, key):
    candidate, limits = CANDIDATES[key], LIMITS[area]
    run = RUNS / f"{area}-{key}"
    shutil.rmtree(run, ignore_errors=True)
    run.mkdir(parents=True)
    osm, feeds = inputs(area)
    name = f"om-measure-{area}-{key}"
    remove(name)
    result = {
        "step": "measure",
        "area": area,
        "candidate": candidate["name"],
        "limits": limits,
        "availableBefore": available(),
        "diskFreeBefore": free_disk(),
        "live": live_memory(),
    }
    try:
        args, output = candidate["build"](run, osm, feeds, limits["build"])
        started = time.monotonic()
        with Guard(name) as guard:
            try:
                done = container(name, limits["build"], args, timeout=BUILD_TIMEOUT)
                code, tail = done.returncode, (done.stdout + done.stderr)[-1500:]
            except subprocess.TimeoutExpired:
                sh("docker", "kill", name, check=False)
                code, tail = "timeout", ""
        logs = sh("docker", "logs", "--tail", "40", name, check=False)
        remove(name)
        result["build"] = {
            "seconds": round(time.monotonic() - started),
            "exit": code,
            "peakBytes": guard.peak,
            "minAvailable": guard.min_available,
            "killed": guard.killed,
            "liveHealthFailures": guard.health_failures,
            "outputBytes": folder_bytes(run),
            "tail": (tail or logs.stdout + logs.stderr)[-1500:] if code != 0 else None,
        }
        if code != 0 or not output.exists():
            result["outcome"] = "build failed"
            return
        args = candidate["serve"](run, limits["serve"], osm, feeds) if key == "gh" else candidate["serve"](run, limits["serve"])
        result["dataBytes"] = folder_bytes(run)
        with Guard(name) as guard:
            container(name, limits["serve"], args, detach=True)
            ready = wait_ready(candidate["ask"], name, guard)
            serve = {"readySeconds": ready, "memoryAfterLoad": stats(name)}
            if ready is not None:
                day = probe_day()
                answers = []
                for start, end in PROBES[area]:
                    status, found, first = candidate["ask"](POINTS[start], POINTS[end], day)
                    _, _, again = candidate["ask"](POINTS[start], POINTS[end], day)
                    answers.append({"from": start, "to": end, "status": status, "ms": [first, again], "connections": found})
                serve.update({"day": day.isoformat(), "answers": answers, "memoryAfterProbes": stats(name)})
            else:
                logs = sh("docker", "logs", "--tail", "40", name, check=False)
                serve["tail"] = (logs.stdout + logs.stderr)[-1500:]
        serve.update(
            {
                "peakBytes": guard.peak,
                "minAvailable": guard.min_available,
                "killed": guard.killed,
                "liveHealthFailures": guard.health_failures,
            }
        )
        result["serve"] = serve
        result["outcome"] = "ok" if ready is not None else "serve failed"
    except Exception as error:
        result["outcome"] = f"error: {error}"[:300]
    finally:
        remove(name)
        result["availableAfter"] = available()
        record(result)
        # Graphs are large and rebuilt in minutes from the kept sources; only the numbers stay.
        shutil.rmtree(run, ignore_errors=True)


def report():
    lines = ["# ÖPNV-Router: Messung auf dem Server", ""]
    for line in RESULTS.read_text().splitlines() if RESULTS.exists() else []:
        value = json.loads(line)
        if value["step"] == "source":
            lines.append(
                f"- Quelle {value['name']}: {value['bytes'] / 10**6:.0f} MB, Stand {value.get('lastModified')}, {json.dumps(value.get('stats', {}).get('stop_times'))} Halte-Zeiten"
            )
        elif value["step"] == "measure":
            build, serve = value.get("build", {}), value.get("serve", {})
            lines += [
                "",
                f"## {value['candidate']} · {value['area']} · {value['outcome']}",
                f"Bau {build.get('seconds')} s, Spitze {gib(build.get('peakBytes'))} (Grenze {value['limits']['build']}), Daten {value.get('dataBytes', 0) / 10**9:.1f} GB, "
                f"min. frei {gib(build.get('minAvailable'))}{', ' + build['killed'] if build.get('killed') else ''}",
                f"Betrieb: bereit nach {serve.get('readySeconds')} s, {gib(serve.get('memoryAfterLoad'))} nach Laden, {gib(serve.get('memoryAfterProbes'))} nach Stichproben, "
                f"min. frei {gib(serve.get('minAvailable'))}",
                "",
            ]
            for answer in serve.get("answers", []):
                lines.append(
                    f"- {answer['from']} → {answer['to']}: {answer['status']}, {answer['ms'][0]} / {answer['ms'][1]} ms; {'; '.join(answer['connections']) or 'keine Verbindung'}"
                )
            if build.get("tail") or serve.get("tail"):
                lines += ["", "```", (build.get("tail") or serve.get("tail"))[-800:], "```"]
    REPORT.write_text("\n".join(lines) + "\n")


def main():
    WORK.mkdir(parents=True, exist_ok=True)
    command = sys.argv[1] if len(sys.argv) > 1 else "help"
    if command == "sources":
        sources()
    elif command == "run":
        area = sys.argv[2]
        keys = sys.argv[3:] or (["otp", "motis", "gh"] if area == "kb" else ["motis", "otp", "gh"])
        record(
            {"step": "start", "area": area, "candidates": keys, "available": available(), "diskFree": free_disk(), "live": live_memory()}
        )
        for key in keys:
            if available() < MIN_AVAILABLE + 8 * 2**30:
                record({"step": "skipped", "area": area, "candidate": key, "reason": f"only {gib(available())} available"})
                continue
            measure(area, key)
    elif command == "cleanup":
        shutil.rmtree(RUNS, ignore_errors=True)
        if "--all" in sys.argv:
            shutil.rmtree(SOURCES, ignore_errors=True)
            shutil.rmtree(WORK / "motis", ignore_errors=True)
        for name in sh("docker", "ps", "-a", "--format", "{{.Names}}").stdout.split():
            if name.startswith("om-measure-"):
                remove(name)
        print("left:", folder_bytes(WORK), "bytes in", WORK)
    else:
        print(__doc__)


if __name__ == "__main__":
    main()
