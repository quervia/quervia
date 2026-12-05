"""Builds and serves MOTIS for Köln–Bonn in a container next to the live service on the server, for motis_fixtures.py.

The container has a fixed memory and CPU limit, and a guard kills it when the host runs short of memory or disk, so the
live service keeps its share. The live service is not changed: the Köln–Bonn inputs are copied from the active release,
everything else lives under WORK.
"""

import contextlib
import json
import os
import shutil
import subprocess
import tarfile
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from datetime import UTC, date, datetime, timedelta
from pathlib import Path

WORK = Path(os.environ.get("MEASURE_WORK", "/root/measure-transit"))
LIVE = Path(os.environ.get("OPEN_MAPS", "/opt/open-maps")) / "backend" / "data"
SOURCES, RUNS = WORK / "sources", WORK / "runs"
PORT = 18760
CPUS = "6"
# The live service needs about 8 GiB, up to 12 GiB under load; below these the container is killed.
MIN_AVAILABLE = 3 * 2**30
MIN_DISK = 60 * 10**9
LIMIT = "8g"
BUILD_TIMEOUT, READY_TIMEOUT = 4 * 3600, 45 * 60
USER_AGENT = "open-maps-measure"
MOTIS_BASE = "debian:trixie-slim"
MOTIS_RELEASE = "https://api.github.com/repos/motis-project/motis/releases/latest"
FEEDS = ("fv", "rv", "nv")
NAME = "om-measure-kb-motis"
READY_PROBE = ((50.7200, 7.1150), (50.9580, 6.9730))


def log(*parts):
    print(datetime.now(UTC).strftime("%H:%M:%S"), *parts, flush=True)


def sh(*args, check=True, **kw):
    return subprocess.run(args, check=check, capture_output=True, text=True, **kw)


def available():
    for line in Path("/proc/meminfo").read_text().splitlines():
        if line.startswith("MemAvailable:"):
            return int(line.split()[1]) * 1024
    return None


def parse_size(text):
    text = text.strip()
    for unit, factor in (("GiB", 2**30), ("MiB", 2**20), ("KiB", 2**10), ("GB", 10**9), ("MB", 10**6), ("kB", 10**3), ("B", 1)):
        if text.endswith(unit):
            return int(float(text[: -len(unit)]) * factor)
    return 0


class Guard:
    """Samples the container every 5 s; kills it when the host runs short of memory or disk."""

    def __init__(self, name):
        self.name, self.peak, self.killed = name, 0, None
        self.stop = threading.Event()
        self.thread = threading.Thread(target=self.watch, daemon=True)

    def __enter__(self):
        self.thread.start()
        return self

    def __exit__(self, *exc):
        self.stop.set()
        self.thread.join()

    def watch(self):
        while not self.stop.wait(5):
            memory, disk = available(), shutil.disk_usage(WORK).free
            usage = sh("docker", "stats", "--no-stream", "--format", "{{.MemUsage}}", self.name, check=False).stdout.split(" / ")[0]
            if usage:
                self.peak = max(self.peak, parse_size(usage))
            if memory < MIN_AVAILABLE or disk < MIN_DISK:
                self.killed = f"guard: available {memory / 2**30:.1f} GiB, disk free {disk / 10**9:.0f} GB"
                log(self.killed, "- killing", self.name)
                sh("docker", "kill", self.name, check=False)
                return


def get(url, timeout=120):
    """Status, parsed JSON answer and milliseconds; never raises, so a fixture also records failures."""
    started = time.perf_counter()
    try:
        with urllib.request.urlopen(url, timeout=timeout) as response:
            status, answer = response.status, json.load(response)
    except urllib.error.HTTPError as error:
        status, answer = error.code, error.read().decode(errors="replace")[:300]
    except Exception as error:
        status, answer = str(error)[:120], None
    return status, answer, round((time.perf_counter() - started) * 1000)


def kb_inputs():
    """The Köln–Bonn inputs of the active live release, copied once so the live folder stays untouched."""
    target = SOURCES / "kb"
    if not (target / "region.osm.pbf").exists():
        # Releases built for all of Germany carry no Köln–Bonn extract; only one from before them can fill the copy.
        active = json.loads((LIVE / "releases.json").read_text())["active"]
        if not (LIVE / "releases" / active / "region.osm.pbf").exists():
            raise SystemExit(f"release {active} has no region.osm.pbf; put the Köln–Bonn inputs into {target}")
        target.mkdir(parents=True, exist_ok=True)
        for name in ["region.osm.pbf"] + [f"{feed}.gtfs.zip" for feed in FEEDS]:
            shutil.copyfile(LIVE / "releases" / active / name, target / (name if name == "region.osm.pbf" else name.replace(".gtfs", "")))
        log(f"copied the Köln–Bonn inputs of release {active}")
    return target / "region.osm.pbf", [target / f"{feed}.zip" for feed in FEEDS]


def motis_binary():
    """The latest MOTIS release, unpacked once under WORK/motis."""
    folder = WORK / "motis"
    if not (folder / "motis").exists():
        request = urllib.request.Request(MOTIS_RELEASE, headers={"User-Agent": USER_AGENT})
        release = json.load(urllib.request.urlopen(request, timeout=30))
        asset = next(a for a in release["assets"] if a["name"] == "motis-linux-amd64.tar.bz2")
        folder.mkdir(parents=True, exist_ok=True)
        download = urllib.request.Request(asset["browser_download_url"], headers={"User-Agent": USER_AGENT})
        with urllib.request.urlopen(download, timeout=120) as response, open(WORK / asset["name"], "wb") as out:
            shutil.copyfileobj(response, out, 1 << 20)
        # The server has no bzip2, so tar -xj fails; Python unpacks .tar.bz2 itself.
        with tarfile.open(WORK / asset["name"], "r:bz2") as archive:
            archive.extractall(folder, filter="tar")
        found = next(folder.rglob("motis"))
        if found != folder / "motis":
            for item in found.parent.iterdir():
                item.rename(folder / item.name)
        log(f"MOTIS {release['tag_name']}")
    return folder


def import_arguments(run, osm, feeds):
    binary = motis_binary()
    data = run / "in"
    data.mkdir(exist_ok=True)
    shutil.copyfile(osm, data / "osm.pbf")
    for feed in feeds:
        shutil.copyfile(feed, data / feed.name)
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
    return ["-v", f"{binary}:/opt/motis:ro", "-v", f"{run}:/run", "-w", "/run", MOTIS_BASE, "/opt/motis/motis", "import"]


def serve_arguments(run):
    shutil.rmtree(run / "in", ignore_errors=True)
    motis = f"{WORK / 'motis'}:/opt/motis:ro"
    return ["-v", motis, "-v", f"{run}:/run", "-w", "/run", "-p", f"127.0.0.1:{PORT}:8080", MOTIS_BASE, "/opt/motis/motis", "server"]


def container(limit, args, timeout=None, detach=False):
    base = ["docker", "run", "--name", NAME, "--memory", limit, "--memory-swap", limit, "--cpus", CPUS, "--log-driver", "json-file"]
    if detach:
        return subprocess.run([*base, "-d", *args], check=True, capture_output=True, text=True)
    return subprocess.run([*base, "--network", "none", *args], capture_output=True, text=True, timeout=timeout)


def remove():
    sh("docker", "rm", "-f", NAME, check=False)


def answers(day):
    """Whether MOTIS plans the ready probe on 08:00 Berlin time of day."""
    (start, end), offset = READY_PROBE, 2 if 3 < day.month < 11 else 1
    instant = datetime(day.year, day.month, day.day, 8 - offset, tzinfo=UTC).strftime("%Y-%m-%dT%H:%M:%SZ")
    query = urllib.parse.urlencode({"fromPlace": f"{start[0]},{start[1]}", "toPlace": f"{end[0]},{end[1]}", "time": instant})
    return get(f"http://127.0.0.1:{PORT}/api/v6/plan?{query}")[0] == 200


def wait_ready(guard):
    started, today = time.monotonic(), date.today()
    wednesday = today + timedelta(days=(2 - today.weekday()) % 7 or 7)
    while time.monotonic() - started < READY_TIMEOUT:
        if guard.killed or sh("docker", "inspect", "-f", "{{.State.Running}}", NAME, check=False).stdout.strip() != "true":
            return False
        if answers(wednesday):
            return True
        time.sleep(10)
    return False


@contextlib.contextmanager
def running():
    """MOTIS Köln–Bonn, built and served for as long as the block runs; removed afterwards."""
    osm, feeds = kb_inputs()
    run = RUNS / "kb-motis-compare"
    shutil.rmtree(run, ignore_errors=True)
    run.mkdir(parents=True)
    remove()
    arguments = import_arguments(run, osm, feeds)
    started = time.monotonic()
    with Guard(NAME) as guard:
        done = container(LIMIT, arguments, timeout=BUILD_TIMEOUT)
    remove()
    log(f"MOTIS import: exit {done.returncode} after {round(time.monotonic() - started)} s, peak {guard.peak / 2**30:.1f} GiB")
    if done.returncode != 0:
        raise SystemExit((done.stdout + done.stderr)[-1500:])
    try:
        with Guard(NAME) as guard:
            container(LIMIT, serve_arguments(run), detach=True)
            if not wait_ready(guard):
                raise SystemExit("MOTIS did not become ready")
            yield
    finally:
        remove()
        shutil.rmtree(run, ignore_errors=True)
