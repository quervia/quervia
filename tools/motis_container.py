"""Serves the active release's MOTIS in a second container next to the live service on the server, for motis_fixtures.py.

The container reads the release folder read-only, like the live service, and plans by timetable alone: realtime feeds and
rental bicycles are left out of its config. It has a fixed memory and CPU limit, and a guard kills it when the host runs short
of memory, so the live service keeps its share.
"""

import contextlib
import json
import os
import subprocess
import threading
import time
import urllib.error
import urllib.request
from datetime import UTC, datetime
from pathlib import Path

WORK = Path("/root/motis-fixtures")
LIVE = Path(os.environ.get("OPEN_MAPS", "/opt/open-maps")) / "backend" / "data"
LIVE_TRANSIT = "open-maps-app-transit-1"
NAME = "om-fixtures-motis"
PORT = 18760
CPUS = "4"
# Serving Germany takes about 3 GiB; the live service has the same limit.
LIMIT = "6g"
# The live service needs about 8 GiB, up to 12 GiB under load; below this the container is killed.
MIN_AVAILABLE = 3 * 2**30
READY_TIMEOUT = 15 * 60


def log(*parts):
    print(datetime.now(UTC).strftime("%H:%M:%S"), *parts, flush=True)


def sh(*args, check=True):
    return subprocess.run(args, check=check, capture_output=True, text=True)


def available():
    for line in Path("/proc/meminfo").read_text().splitlines():
        if line.startswith("MemAvailable:"):
            return int(line.split()[1]) * 1024
    return None


class Guard:
    """Checks the host every 5 s; kills the container when the host runs short of memory."""

    def __init__(self, name):
        self.name, self.killed = name, None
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
            memory = available()
            if memory < MIN_AVAILABLE:
                self.killed = f"guard: available {memory / 2**30:.1f} GiB"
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


def active_release():
    """The folder and manifest of the release the live service serves."""
    folder = LIVE / "releases" / json.loads((LIVE / "releases.json").read_text())["active"]
    return folder, json.loads((folder / "manifest.json").read_text())


def without(config, *keys):
    """The YAML text without the named keys and everything below them: deeper indented lines and blank lines in between."""
    dropped, kept, skipping = {f"{key}:" for key in keys}, [], None
    for line in config.splitlines():
        indent = len(line) - len(line.lstrip())
        if skipping is not None and (not line.strip() or indent > skipping):
            continue
        skipping = indent if line.strip() in dropped else None
        if skipping is None:
            kept.append(line)
    return "\n".join(kept) + "\n"


def remove():
    sh("docker", "rm", "-f", NAME, check=False)


def wait_ready(guard):
    """MOTIS opens its port once its data is loaded, so any HTTP status, here 400 for a plan without places, means it is
    ready; get() gives the error text instead of a status while the port is closed."""
    started = time.monotonic()
    while time.monotonic() - started < READY_TIMEOUT:
        if guard.killed or sh("docker", "inspect", "-f", "{{.State.Running}}", NAME, check=False).stdout.strip() != "true":
            return False
        if isinstance(get(f"http://127.0.0.1:{PORT}/api/v6/plan")[0], int):
            log(f"MOTIS answers after {round(time.monotonic() - started)} s")
            return True
        time.sleep(5)
    return False


@contextlib.contextmanager
def running(release):
    """MOTIS on the release's imported data, with the live service's image, for as long as the block runs; removed afterwards."""
    image = sh("docker", "inspect", "-f", "{{.Config.Image}}", LIVE_TRANSIT).stdout.strip()
    WORK.mkdir(parents=True, exist_ok=True)
    config = WORK / "config.yml"
    config.write_text(without((release / "motis" / "data" / "config.yml").read_text(), "rt", "gbfs"))
    remove()
    try:
        # Read-only and unprivileged like the live service (see backend/compose.yaml).
        sh(
            *(
                "docker",
                "run",
                "-d",
                "--name",
                NAME,
                "--memory",
                LIMIT,
                "--memory-swap",
                LIMIT,
                "--cpus",
                CPUS,
                "--log-driver",
                "json-file",
            ),
            *("--read-only", "--tmpfs", "/tmp", "--cap-drop", "ALL", "--security-opt", "no-new-privileges:true"),
            *("-p", f"127.0.0.1:{PORT}:8080", "-v", f"{release}:/release:ro", "-v", f"{config}:/release/motis/data/config.yml:ro"),
            *("-w", "/release/motis", image, "server"),
        )
        with Guard(NAME) as guard:
            if not wait_ready(guard):
                logs = sh("docker", "logs", "--tail", "20", NAME, check=False)
                raise SystemExit(f"MOTIS did not become ready: {guard.killed or logs.stdout + logs.stderr}")
            yield
            # A container the guard killed answers nothing more; the recordings after that would only hold refused connections.
            if guard.killed:
                raise SystemExit(guard.killed)
    finally:
        remove()
