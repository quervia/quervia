"""Checks the running local stack for traces of user requests, using synthetic markers only.

Sends search, bicycle, car and transit requests (including failing ones) whose text and coordinates carry fresh random
markers, also as the forwarded sender address the rate limit sees, then looks for those markers wherever the stack can write: container logs, files changed in the container
layers, log directories and the search index. Exit code 1 if a marker is found anywhere.
Usage: python3 backend/privacy_check.py [https://host], the optional endpoint sends the requests through the TLS proxy.
"""

import json
import secrets
import subprocess
import sys
import urllib.error
import urllib.request
from datetime import date

Body = dict[str, object] | bytes

LOOPBACK = "http://127.0.0.1:18750"
GATEWAY = sys.argv[1].rstrip("/") if len(sys.argv) > 1 else LOOPBACK
CONTAINERS = {
    service: f"open-maps-app-{service}-1"
    for service in ("edge", "gateway", "realtime-fetch", "realtime", "search", "bicycle", "transit", "tiles")
}
# Only releases with a car graph run the car service and the jams' fetcher, and only releases with rental bicycles run
# their fetcher.
OPTIONAL = {service: f"open-maps-app-{service}-1" for service in ("car", "rental-fetch", "traffic-fetch")}
PROXY = "open-maps-proxy-proxy-1"
WATCHED = {
    "search": ["/tmp", "/photon"],
    # The only writable place of the bicycle service besides /tmp is its graph folder, where GraphHopper keeps its lock file.
    "bicycle": ["/tmp", "/graph"],
    "car": ["/tmp", "/graph"],
    "transit": ["/tmp"],
    "tiles": ["/tmp"],
    "gateway": ["/tmp"],
    "realtime-fetch": ["/tmp", "/snapshot"],
    "rental-fetch": ["/tmp", "/rental"],
    "traffic-fetch": ["/tmp", "/traffic"],
    "realtime": ["/tmp"],
    "edge": ["/tmp"],
    "proxy": ["/data", "/config"],
}


def send(path: str, body: Body, endpoint: str = GATEWAY, sender: str | None = None) -> int:
    data = body if isinstance(body, bytes) else json.dumps(body).encode()
    headers = {"Content-Type": "application/json"} | ({"X-Forwarded-For": sender} if sender else {})
    request = urllib.request.Request(endpoint + path, data, headers)
    try:
        with urllib.request.urlopen(request, timeout=60) as response:
            return int(response.status)
    except urllib.error.HTTPError as error:
        error.close()
        return error.code


def locate(endpoint: str, sender: str) -> int:
    """The rough place of the start view: a GET whose only content is the forwarded sender address."""
    request = urllib.request.Request(endpoint + "/locate", headers={"X-Forwarded-For": sender})
    try:
        with urllib.request.urlopen(request, timeout=60) as response:
            return int(response.status)
    except urllib.error.HTTPError as error:
        error.close()
        return error.code


def requests(text: str, lat: float, lon: float) -> list[tuple[str, Body]]:
    inside = {"lat": lat, "lon": lon}
    station = {"lat": 50.7317, "lon": 7.0969}
    outside = {"lat": 48.1 + lat % 0.01, "lon": 11.5}
    abroad = {"lat": 48.2 + lat % 0.01, "lon": 16.37}
    return [
        ("/search", {"query": text}),
        ("/search", {"query": text, "near": inside}),
        ("/search", {"query": text + "\u0007"}),
        ("/place", {"name": text, "point": inside}),
        ("/place", {"name": text + "\u0007", "point": inside}),
        ("/route", {"start": inside, "destination": station}),
        ("/route", {"start": inside, "destination": outside}),
        ("/route", {"start": inside, "destination": abroad}),
        ("/route", {"start": inside, "destination": station, "mode": "car"}),
        ("/route", {"start": inside, "destination": abroad, "mode": "car"}),
        ("/route", {"start": inside, "destination": station, "mode": "walk"}),
        ("/route", {"start": inside, "destination": abroad, "mode": "walk"}),
        ("/transit", {"start": inside, "destination": station, "date": date.today().isoformat(), "time": "08:00"}),
        ("/transit", {"start": inside, "destination": station, "date": "2020-01-15", "time": "08:00", "arriveBy": True}),
        ("/transit", {"start": inside, "destination": station, "date": text, "time": "08:00"}),
        ("/departures", {"point": inside, "name": text}),
        ("/departures", {"stop": text, "date": "2020-01-15", "time": "08:00"}),
        ("/route", f'{{"start": {{"lat": {lat}, "lon": {lon}}}, "destination": "{text}"'.encode()),
    ]


def running(name: str) -> bool:
    return subprocess.run(["docker", "inspect", "-f", "{{.State.Running}}", name], capture_output=True, text=True).stdout.strip() == "true"


def changed_files(name: str) -> list[str]:
    result = subprocess.run(["docker", "diff", name], capture_output=True, text=True, check=True)
    return [line[2:] for line in result.stdout.splitlines() if line[:1] in "AC" and not line[2:].startswith(("/proc", "/sys", "/dev"))]


def read_only_mounts(name: str) -> list[str]:
    result = subprocess.run(
        ["docker", "inspect", "-f", "{{range .Mounts}}{{if not .RW}}{{println .Destination}}{{end}}{{end}}", name],
        capture_output=True,
        text=True,
        check=True,
    )
    return [line for line in result.stdout.splitlines() if line]


def hits(name: str, markers: list[str], paths: list[str]) -> list[str]:
    pattern = " ".join(f"-e '{marker}'" for marker in markers)
    # Nothing at runtime can write to read-only mounts, and they hold the 87 GB world tiles that would take hours to scan.
    skip = " -o ".join(f"-path {mount!r}" for mount in read_only_mounts(name))
    walk = f'find "$p" \\( {skip} \\) -prune -o -type f' if skip else 'find "$p" -type f'
    # Short options only: BusyBox grep in the Alpine-based containers rejects --no-messages and would find nothing.
    script = (
        f'for p in {" ".join(repr(p) for p in paths)}; do [ -f "$p" ] || [ -d "$p" ] && '
        f"{walk} -exec grep -lsF {pattern} {{}} + 2> /dev/null; done; true"
    )
    result = subprocess.run(["docker", "exec", "-u", "0", name, "sh", "-c", script], capture_output=True, text=True)
    if result.stderr.strip():
        sys.exit(f"File search in {name} failed: {result.stderr.strip()}")
    return sorted({line for line in result.stdout.splitlines() if line})


def main() -> None:
    token = secrets.token_hex(6)
    digits = f"{secrets.randbelow(10**5):05d}"
    text, lat, lon = f"Synthetisch omsynth{token}", float(f"50.94{digits}37"), 6.9583
    # Documentation ranges, so a hit can only come from this check; the TLS proxy replaces the header with the real sender.
    sender = f"198.51.100.{secrets.randbelow(254) + 1}, 2001:db8:{secrets.token_hex(2)}::{secrets.token_hex(2)}"
    markers = [f"omsynth{token}", f"50.94{digits}", *sender.replace(" ", "").split(",")]
    probes = requests(text, lat, lon)
    statuses = [send(path, body) for path, body in probes]
    transit = [status for (path, _), status in zip(probes, statuses, strict=True) if path == "/transit"]
    statuses += [send(path, body, LOOPBACK, address) for address in sender.split(", ") for path, body in probes[:3]]
    statuses += [locate(LOOPBACK, address) for address in sender.split(", ")]
    print(f"Sent {len(statuses)} synthetic requests, answers {statuses}")
    found = []
    containers = (
        CONTAINERS | {service: name for service, name in OPTIONAL.items() if running(name)} | ({"proxy": PROXY} if running(PROXY) else {})
    )
    for service, name in containers.items():
        logs = subprocess.run(["docker", "logs", name], capture_output=True, text=True)
        readable = logs.returncode == 0
        in_logs = readable and any(marker in logs.stdout + logs.stderr for marker in markers)
        files = hits(name, markers, changed_files(name) + WATCHED.get(service, []))
        print(
            f"{service}: container log {'readable' if readable else 'not kept'}{', MARKER FOUND' if in_logs else ''};"
            f" marker in files: {files or 'none'}"
        )
        found += ([f"{service}: container log"] if in_logs else []) + [f"{service}: {path}" for path in files]
    if found:
        print("Synthetic request content was kept:\n  " + "\n  ".join(found))
        sys.exit(1)
    if 200 not in transit:
        sys.exit(f"No successful /transit probe (HTTP statuses {transit})")
    print("No synthetic search text, coordinate or sender address found in logs, changed container files or the search index.")


if __name__ == "__main__":
    main()
