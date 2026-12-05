"""Measures MOTIS with nextbike's rental bicycles next to the live service and records its answers for the gateway tests.

Runs backend/rental.py's fetch rounds into WORK/rental, then a second MOTIS on the active release's data with the rental folder
(the live config plus the gbfs section data_release.py writes), on 127.0.0.1:PORT only. The live stack is not touched; the test
container is removed at the end. Writes WORK/result.md and WORK/fixtures/<name>.json like tools/motis_fixtures.py.

Usage on the server, as root, with rental.py next to it:
    python3 measure_rental.py
"""

import json
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from datetime import UTC, datetime, timedelta
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import rental

WORK = Path("/root/rental78")
DATA = Path("/opt/open-maps/backend/data")
PORT = 18790
NAME = "om-rental78"
IMAGE = "open-maps-motis:2.11.4"
GBFS = "gbfs:\n  feeds:\n    nextbike:\n      url: /rental/nextbike\n  update_interval: 60\n"
DETAIL = {
    "detailedTransfers": "true",
    "detailedLegs": "true",
    "numItineraries": "6",
    "language": "de",
    "maxPreTransitTime": "1800",
    "maxPostTransitTime": "1800",
}
RENTAL = {
    "preTransitModes": "WALK,RENTAL",
    "postTransitModes": "WALK,RENTAL",
    "preTransitRentalFormFactors": "BICYCLE",
    "postTransitRentalFormFactors": "BICYCLE",
}
# Start and end away from fast stops but near rental stations, in cities with nextbike systems.
CASES = {
    "koeln_lindenthal_bonn": ((50.9300, 6.9100), (50.7317, 7.0969)),
    "koeln_suelz_messe": ((50.9220, 6.9240), (50.9466, 6.9830)),
    "bonn_venusberg_koeln": ((50.7055, 7.0960), (50.9430, 6.9589)),
    "berlin_mitte_potsdam": ((52.5290, 13.3960), (52.3916, 13.0665)),
    "leipzig_plagwitz_hbf": ((51.3260, 12.3290), (51.3455, 12.3820)),
    "duesseldorf_bilk_koeln": ((51.2050, 6.7780), (50.9430, 6.9589)),
    "nuernberg_gostenhof_fuerth": ((49.4500, 11.0600), (49.4700, 10.9900)),
}
lines = []


def log(*parts):
    line = " ".join(str(part) for part in parts)
    print(line, flush=True)
    lines.append(line)


def get(path, params, timeout=60):
    url = f"http://127.0.0.1:{PORT}{path}?{urllib.parse.urlencode(params)}"
    started = time.perf_counter()
    try:
        with urllib.request.urlopen(url, timeout=timeout) as response:
            status, body = response.status, json.load(response)
    except urllib.error.HTTPError as error:
        status, body = error.code, error.read().decode(errors="replace")[:500]
    except Exception as error:
        status, body = str(error)[:120], None
    return status, body, round((time.perf_counter() - started) * 1000)


def memory():
    result = subprocess.run(["docker", "stats", "--no-stream", "--format", "{{.MemUsage}}", NAME], capture_output=True, text=True)
    return result.stdout.strip()


def summary(body):
    if not isinstance(body, dict):
        return [str(body)[:200]]
    out = []
    for item in body.get("itineraries", []):
        legs = []
        for leg in item["legs"]:
            extra = ""
            if leg.get("rental"):
                r = leg["rental"]
                extra = f" [{r.get('systemName')}: {r.get('fromStationName')} -> {r.get('toStationName')}, {r.get('returnConstraint')}]"
            legs.append(
                f"{leg['mode']} {leg.get('routeShortName') or ''} {leg['from'].get('name')} {leg['startTime'][11:16]}->{leg['to'].get('name')} "
                f"{leg['endTime'][11:16]} {round(leg.get('distance') or 0)}m{extra}"
            )
        out.append(f"{item['startTime'][11:16]}-{item['endTime'][11:16]} UTC: " + " | ".join(legs))
    return out


def main():
    WORK.mkdir(exist_ok=True)
    (WORK / "fixtures").mkdir(exist_ok=True)
    active = json.loads((DATA / "releases.json").read_text())["active"]
    release = DATA / "releases" / active
    log("active release", active)
    stopped = threading.Event()
    started = time.monotonic()
    rounds = []
    original_round = rental.round_trip

    def timed_round(root, systems, now):
        begun = time.monotonic()
        original_round(root, systems, now)
        rounds.append(round(time.monotonic() - begun, 1))

    rental.round_trip = timed_round
    fetcher = threading.Thread(target=rental.keep_fetching, args=(str(WORK / "rental"), stopped), daemon=True)
    fetcher.start()
    while not rounds and time.monotonic() - started < 600:
        time.sleep(2)
    manifest = json.loads((WORK / "rental" / "nextbike" / "manifest.json").read_text())
    size = sum(f.stat().st_size for f in (WORK / "rental").rglob("*.json"))
    log("first round", rounds, "s; systems", len(manifest["systems"]), "; files", round(size / 2**20, 1), "MiB")

    config = (release / "motis" / "data" / "config.yml").read_text()
    if "gbfs:" not in config:
        config += GBFS
    (WORK / "config.yml").write_text(config)
    subprocess.run(["docker", "rm", "-f", NAME], capture_output=True)
    subprocess.run(
        [
            "docker",
            "run",
            "-d",
            "--name",
            NAME,
            "--log-driver",
            "json-file",
            "--memory",
            "8g",
            "--cpus",
            "4",
            "--read-only",
            "--tmpfs",
            "/tmp",
            "-p",
            f"127.0.0.1:{PORT}:8080",
            "-v",
            f"{release}:/release:ro",
            "-v",
            f"{WORK / 'config.yml'}:/release/motis/data/config.yml:ro",
            "-v",
            f"{WORK / 'rental'}:/rental:ro",
            "-w",
            "/release/motis",
            IMAGE,
            "server",
        ],
        check=True,
        capture_output=True,
    )
    try:
        begun = time.monotonic()
        now = datetime.now(UTC) + timedelta(minutes=5)
        when = now.strftime("%Y-%m-%dT%H:%M:00Z")
        probe = {"fromPlace": "50.9300,6.9100", "toPlace": "50.7317,7.0969", "time": when, **DETAIL}
        while time.monotonic() - begun < 900:
            status, body, ms = get("/api/v6/plan", probe)
            if status == 200:
                break
            time.sleep(5)
        log("MOTIS answers after", round(time.monotonic() - begun), "s; memory", memory())
        # GBFS loads after the timetable; give it two update intervals.
        time.sleep(150)
        status, providers, ms = get("/api/v1/rentals", {})
        names = (
            sorted(p.get("name") or p.get("id") for p in (providers or {}).get("providers", []))
            if isinstance(providers, dict)
            else providers
        )
        log("rental providers", status, len(names) if isinstance(names, list) else names, names if isinstance(names, list) else "")
        log("memory with rentals", memory())
        for name, (start, end) in CASES.items():
            params = {"fromPlace": f"{start[0]},{start[1]}", "toPlace": f"{end[0]},{end[1]}", "time": when, **DETAIL}
            for kind, extra in (("walk", {}), ("rental", RENTAL)):
                status, body, ms = get("/api/v6/plan", {**params, **extra, "realtimeMode": "OFF"})
                (WORK / "fixtures" / f"rental_{name}_{kind}.json").write_text(
                    json.dumps(
                        {
                            "request": {"path": "/api/v6/plan", "params": {**params, **extra, "realtimeMode": "OFF"}},
                            "status": status,
                            "ms": ms,
                            "body": body,
                        },
                        ensure_ascii=False,
                        indent=1,
                    )
                )
                quickest = (
                    min(
                        (
                            (datetime.fromisoformat(i["endTime"]) - datetime.fromisoformat(i["startTime"])).seconds // 60
                            for i in (body or {}).get("itineraries", [])
                        ),
                        default=None,
                    )
                    if isinstance(body, dict)
                    else None
                )
                log(f"## {name} {kind}: {status}, {ms} ms, quickest {quickest} min")
                for line in summary(body):
                    log("   ", line)
        timings = []
        for _ in range(3):
            for start, end in CASES.values():
                params = {
                    "fromPlace": f"{start[0]},{start[1]}",
                    "toPlace": f"{end[0]},{end[1]}",
                    "time": when,
                    **DETAIL,
                    **RENTAL,
                    "realtimeMode": "OFF",
                }
                timings.append(get("/api/v6/plan", params)[2])
        timings.sort()
        log("rental plan ms: median", timings[len(timings) // 2], "max", timings[-1], "n", len(timings))
        log("fetch rounds s", rounds)
        log("memory at end", memory())
        logs = subprocess.run(["docker", "logs", "--tail", "40", NAME], capture_output=True, text=True)
        log("motis log tail:\n" + (logs.stdout + logs.stderr)[-4000:])
    finally:
        stopped.set()
        subprocess.run(["docker", "rm", "-f", NAME], capture_output=True)
        (WORK / "result.md").write_text("\n".join(lines) + "\n")
        log("removed", NAME, "; result in", WORK / "result.md")


if __name__ == "__main__":
    main()
