"""Compares MOTIS with the live OTP on many Köln–Bonn routes and load-tests MOTIS.

OTP is asked through the live gateway on the loopback port (read-only, a few hundred requests in total); MOTIS runs in its
own container from the inputs measure_transit.py keeps, with the same limits and memory guard.

Usage on the server (as root, in tmux, next to measure_transit.py):
    python3 compare_transit.py quality            # MOTIS Köln–Bonn against live OTP, many routes and times
    python3 compare_transit.py load kb [minutes]  # load test on MOTIS Köln–Bonn (4 parallel users, default 5 min)
    python3 compare_transit.py load de [minutes]  # the same on MOTIS Germany
Results: WORK/compare.jsonl, WORK/compare.md
"""

import json
import random
import shutil
import statistics
import sys
import threading
import time
import urllib.parse
from datetime import UTC, date, datetime, timedelta
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import measure_transit as m

COMPARE, COMPARE_REPORT = m.WORK / "compare.jsonl", m.WORK / "compare.md"
GATEWAY = "http://127.0.0.1:18750"
BERLIN_OFFSET = timedelta(hours=1)  # December

PLACES = {
    "Köln Hbf": (50.9430, 6.9589),
    "Köln Neumarkt": (50.9364, 6.9469),
    "Köln Messe/Deutz": (50.9409, 6.9752),
    "Köln Zoo": (50.9580, 6.9730),
    "Köln-Ehrenfeld Bf": (50.9516, 6.9175),
    "Köln-Kalk Post": (50.9380, 7.0060),
    "Köln Universität": (50.9270, 6.9290),
    "Köln-Porz Markt": (50.8840, 7.0560),
    "Köln-Chorweiler": (51.0220, 6.8990),
    "Köln/Bonn Flughafen": (50.8790, 7.1220),
    "Köln-Mülheim Wiener Platz": (50.9640, 7.0040),
    "Leverkusen Mitte": (51.0190, 6.9930),
    "Bergisch Gladbach S": (50.9900, 7.1310),
    "Bonn Hbf": (50.7317, 7.0969),
    "Bonn-Beuel Bf": (50.7383, 7.1273),
    "Bonn UN Campus": (50.7200, 7.1150),
    "Bonn-Bad Godesberg Bf": (50.6840, 7.1560),
    "Bonn Venusberg Uniklinik": (50.7000, 7.1000),
    "Bonn-Duisdorf Bf": (50.7140, 7.0480),
    "Siegburg Bf": (50.7935, 7.2027),
    "Troisdorf Bf": (50.8150, 7.1560),
    "Brühl Bf": (50.8300, 6.9000),
    "Frechen": (50.9120, 6.8130),
    "Euskirchen Bf": (50.6596, 6.7909),
    "Gummersbach Bf": (51.0270, 7.5640),
    "Aachen Hbf": (50.7678, 6.0911),
    "Düren Bf": (50.8090, 6.4820),
    "Bad Honnef Markt": (50.6440, 7.2270),
    "Königswinter": (50.6740, 7.1920),
    "Rheinbach Bf": (50.6250, 6.9490),
    "Meckenheim": (50.6280, 7.0230),
    "Bergheim Bf": (50.9550, 6.6400),
    "Kerpen-Horrem": (50.9140, 6.7110),
    "Hennef Bf": (50.7750, 7.2830),
    "Wipperfürth": (51.1170, 7.3980),
    "Waldbröl": (50.8770, 7.6150),
}
ROUTES = [
    ("Bonn UN Campus", "Köln Zoo"),
    ("Köln Hbf", "Bonn Hbf"),
    ("Köln Neumarkt", "Köln-Chorweiler"),
    ("Köln-Ehrenfeld Bf", "Köln-Kalk Post"),
    ("Köln Universität", "Köln Messe/Deutz"),
    ("Köln-Porz Markt", "Köln Zoo"),
    ("Köln/Bonn Flughafen", "Köln Neumarkt"),
    ("Köln-Mülheim Wiener Platz", "Köln Universität"),
    ("Leverkusen Mitte", "Köln Hbf"),
    ("Bergisch Gladbach S", "Köln-Ehrenfeld Bf"),
    ("Bonn-Beuel Bf", "Bonn Venusberg Uniklinik"),
    ("Bonn-Bad Godesberg Bf", "Bonn-Duisdorf Bf"),
    ("Bonn Hbf", "Köln/Bonn Flughafen"),
    ("Siegburg Bf", "Köln Messe/Deutz"),
    ("Troisdorf Bf", "Bonn UN Campus"),
    ("Brühl Bf", "Bonn Hbf"),
    ("Frechen", "Köln Messe/Deutz"),
    ("Euskirchen Bf", "Bonn Hbf"),
    ("Gummersbach Bf", "Köln Hbf"),
    ("Aachen Hbf", "Bonn Hbf"),
    ("Düren Bf", "Köln Universität"),
    ("Bad Honnef Markt", "Köln Neumarkt"),
    ("Königswinter", "Bonn Venusberg Uniklinik"),
    ("Rheinbach Bf", "Köln Hbf"),
    ("Meckenheim", "Siegburg Bf"),
    ("Bergheim Bf", "Köln Zoo"),
    ("Kerpen-Horrem", "Bonn-Bad Godesberg Bf"),
    ("Hennef Bf", "Köln-Kalk Post"),
    ("Wipperfürth", "Köln Hbf"),
    ("Waldbröl", "Bonn Hbf"),
    ("Euskirchen Bf", "Gummersbach Bf"),
    ("Aachen Hbf", "Köln-Porz Markt"),
]
# Weekday rush hour, midday, evening, late night, Saturday, Sunday morning; all a week ahead, beyond any realtime data.
TIMES = [
    (date(2026, 12, 2), "08:00"),
    (date(2026, 12, 2), "13:00"),
    (date(2026, 12, 2), "18:00"),
    (date(2026, 12, 2), "22:30"),
    (date(2026, 12, 5), "10:00"),
    (date(2026, 12, 6), "07:00"),
]


def record(value):
    value = {"at": datetime.now(UTC).isoformat(timespec="seconds"), **value}
    with COMPARE.open("a") as out:
        out.write(json.dumps(value, ensure_ascii=False) + "\n")
    m.log(json.dumps(value, ensure_ascii=False)[:400])


def instant(day, clock):
    hours, minutes = map(int, clock.split(":"))
    return datetime(day.year, day.month, day.day, hours, minutes, tzinfo=UTC) - BERLIN_OFFSET


def otp(start, end, day, clock):
    body = {
        "start": dict(zip(("lat", "lon"), PLACES[start])),
        "destination": dict(zip(("lat", "lon"), PLACES[end])),
        "date": day.isoformat(),
        "time": clock,
    }
    status, answer, ms = m.get(GATEWAY + "/transit", body)
    found = []
    if status == 200 and isinstance(answer, dict):
        for item in answer.get("connections", []):
            rides = [leg for leg in item["legs"] if leg["mode"] != "WALK"]
            found.append(
                {
                    "dep": item["departure"] // 1000,
                    "arr": item["arrival"] // 1000,
                    "transfers": max(0, len(rides) - 1),
                    "lines": [leg.get("line") or leg.get("tripName") or leg["mode"] for leg in rides],
                }
            )
    return status, found, ms


def motis(start, end, day, clock, window=None):
    params = {
        "fromPlace": "{},{}".format(*PLACES[start]),
        "toPlace": "{},{}".format(*PLACES[end]),
        "time": instant(day, clock).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "numItineraries": "3",
    }
    if window:
        params["searchWindow"] = str(window)
    status, answer, ms = m.get(f"http://127.0.0.1:{m.PORT}/api/v5/plan?{urllib.parse.urlencode(params)}")
    found = []
    if status == 200 and isinstance(answer, dict):
        for item in answer.get("itineraries", []):
            rides = [leg for leg in item.get("legs", []) if leg.get("mode") not in ("WALK", "BIKE", "CAR")]
            found.append(
                {
                    "dep": int(datetime.fromisoformat(item["startTime"]).timestamp()),
                    "arr": int(datetime.fromisoformat(item["endTime"]).timestamp()),
                    "transfers": item.get("transfers", max(0, len(rides) - 1)),
                    "lines": [leg.get("routeShortName") or leg.get("tripShortName") or leg.get("mode") for leg in rides],
                }
            )
    return status, found, ms


def best(found, after):
    """Earliest arrival among connections that leave at or after the asked time, and only real rides."""
    usable = [c for c in found if c["dep"] >= after - 60 and c["lines"]]
    return min(usable, key=lambda c: (c["arr"], c["transfers"])) if usable else None


def start_motis(area):
    """Builds and serves MOTIS for the area in the measure container; returns the container name and the guard."""
    osm, feeds = m.inputs(area)
    run = m.RUNS / f"{area}-motis-compare"
    shutil.rmtree(run, ignore_errors=True)
    run.mkdir(parents=True)
    name = f"om-measure-{area}-motis"
    m.remove(name)
    limits = m.LIMITS[area]
    args, _ = m.motis_build(run, osm, feeds, limits["build"])
    started = time.monotonic()
    with m.Guard(name) as guard:
        done = m.container(name, limits["build"], args, timeout=m.BUILD_TIMEOUT)
    m.remove(name)
    record(
        {
            "step": "motis-build",
            "area": area,
            "seconds": round(time.monotonic() - started),
            "exit": done.returncode,
            "peakBytes": guard.peak,
            "minAvailable": guard.min_available,
            "killed": guard.killed,
        }
    )
    if done.returncode != 0:
        raise SystemExit((done.stdout + done.stderr)[-1500:])
    guard = m.Guard(name).__enter__()
    m.container(name, limits["serve"], m.motis_serve(run, limits["serve"]), detach=True)
    if m.wait_ready(m.motis_ask, name, guard) is None:
        guard.__exit__()
        m.remove(name)
        raise SystemExit("MOTIS did not become ready")
    return name, guard, run


def stop_motis(name, guard, run):
    guard.__exit__()
    m.remove(name)
    shutil.rmtree(run, ignore_errors=True)


def quality():
    live = m.get(GATEWAY + "/status")[1] or {}
    record({"step": "quality-start", "liveRelease": (live.get("release") or {}).get("id"), "kbRelease": kb_release()})
    name, guard, run = start_motis("kb")
    try:
        for start, end in ROUTES:
            for day, clock in TIMES:
                after = int(instant(day, clock).timestamp())
                o_status, o_found, o_ms = otp(start, end, day, clock)
                n_status, n_found, n_ms = motis(start, end, day, clock)
                w_status, w_found, _ = motis(start, end, day, clock, window=3600)
                o_best, n_best, w_best = best(o_found, after), best(n_found, after), best(w_found, after)
                record(
                    {
                        "step": "pair",
                        "from": start,
                        "to": end,
                        "day": day.isoformat(),
                        "time": clock,
                        "otp": {"status": o_status, "ms": o_ms, "best": o_best, "all": o_found},
                        "motis": {"status": n_status, "ms": n_ms, "best": n_best, "all": n_found},
                        "motis3600": {"status": w_status, "best": w_best, "all": w_found},
                    }
                )
                time.sleep(0.2)
        record(
            {
                "step": "quality-memory",
                "motisBytes": m.stats(name),
                "peakBytes": guard.peak,
                "minAvailable": guard.min_available,
                "liveHealthFailures": guard.health_failures,
                "killed": guard.killed,
            }
        )
    finally:
        stop_motis(name, guard, run)
    summary()


def kb_release():
    marker = m.RESULTS.read_text() if m.RESULTS.exists() else ""
    for line in marker.splitlines():
        value = json.loads(line)
        if value.get("step") == "kb-inputs":
            return value.get("release")
    return None


def summary():
    pairs = [json.loads(line) for line in COMPARE.read_text().splitlines() if '"step": "pair"' in line]
    lines = ["# MOTIS gegen OTP, Köln–Bonn", "", f"{len(pairs)} Anfragen ({len(ROUTES)} Strecken × {len(TIMES)} Zeitpunkte).", ""]
    counts = {"both": 0, "only_otp": 0, "only_motis": 0, "none": 0, "motis_later": [], "motis_earlier": [], "equal": 0, "window_fixes": 0}
    rows = []
    for pair in pairs:
        o, n, w = pair["otp"]["best"], pair["motis"]["best"], pair["motis3600"]["best"]
        if o and n:
            counts["both"] += 1
            delta = round((n["arr"] - o["arr"]) / 60)
            if delta > 2:
                counts["motis_later"].append(delta)
                if w and w["arr"] <= o["arr"] + 120:
                    counts["window_fixes"] += 1
                rows.append((delta, pair))
            elif delta < -2:
                counts["motis_earlier"].append(-delta)
                rows.append((delta, pair))
            else:
                counts["equal"] += 1
        elif o:
            counts["only_otp"] += 1
            rows.append((999, pair))
        elif n:
            counts["only_motis"] += 1
            rows.append((-999, pair))
        else:
            counts["none"] += 1
    o_ms = [p["otp"]["ms"] for p in pairs]
    n_ms = [p["motis"]["ms"] for p in pairs]
    lines += [
        f"- Beide finden eine Verbindung: {counts['both']}; nur OTP: {counts['only_otp']}; nur MOTIS: {counts['only_motis']}; keiner: {counts['none']}",
        f"- Gleiche Ankunft (±2 min): {counts['equal']}",
        f"- MOTIS kommt später an: {len(counts['motis_later'])} (Median {statistics.median(counts['motis_later']) if counts['motis_later'] else 0} min, "
        f"max {max(counts['motis_later'], default=0)} min); davon mit searchWindow 3600 behoben: {counts['window_fixes']}",
        f"- MOTIS kommt früher an: {len(counts['motis_earlier'])} (Median {statistics.median(counts['motis_earlier']) if counts['motis_earlier'] else 0} min, "
        f"max {max(counts['motis_earlier'], default=0)} min)",
        f"- Antwortzeit Median OTP über Gateway {statistics.median(o_ms) if o_ms else '–'} ms, MOTIS direkt {statistics.median(n_ms) if n_ms else '–'} ms",
        "",
        "## Abweichungen",
        "",
        "| Strecke | Zeit | OTP | MOTIS | MOTIS 60 min Fenster |",
        "| --- | --- | --- | --- | --- |",
    ]

    def text(c):
        if not c:
            return "–"
        dep = datetime.fromtimestamp(c["dep"], UTC) + BERLIN_OFFSET
        arr = datetime.fromtimestamp(c["arr"], UTC) + BERLIN_OFFSET
        return f"{dep:%H:%M}–{arr:%H:%M}, {c['transfers']} Umst., {' → '.join(str(x) for x in c['lines'])}"

    for _delta, pair in sorted(rows, key=lambda item: -abs(item[0])):
        lines.append(
            f"| {pair['from']} → {pair['to']} | {pair['day']} {pair['time']} | {text(pair['otp']['best'])} | {text(pair['motis']['best'])} | "
            f"{text(pair['motis3600']['best'])} |"
        )
    COMPARE_REPORT.write_text("\n".join(lines) + "\n")
    print("\n".join(lines))


def load(area, minutes):
    name, guard, run = start_motis(area)
    places = list(PLACES) if area == "kb" else list(m.POINTS)
    lookup = PLACES if area == "kb" else m.POINTS
    timings, errors, lock = [], [], threading.Lock()
    deadline = time.monotonic() + minutes * 60

    def user(seed):
        rng = random.Random(seed)
        while time.monotonic() < deadline:
            start, end = rng.sample(places, 2)
            day, clock = rng.choice(TIMES)
            params = {
                "fromPlace": "{},{}".format(*lookup[start]),
                "toPlace": "{},{}".format(*lookup[end]),
                "time": instant(day, clock).strftime("%Y-%m-%dT%H:%M:%SZ"),
                "numItineraries": "3",
            }
            status, _, ms = m.get(f"http://127.0.0.1:{m.PORT}/api/v5/plan?{urllib.parse.urlencode(params)}", timeout=60)
            with lock:
                (timings if status == 200 else errors).append(ms if status == 200 else status)

    try:
        threads = [threading.Thread(target=user, args=(seed,)) for seed in range(4)]
        for thread in threads:
            thread.start()
        for thread in threads:
            thread.join()
        timings.sort()
        record(
            {
                "step": "load",
                "area": area,
                "minutes": minutes,
                "users": 4,
                "requests": len(timings) + len(errors),
                "errors": len(errors),
                "errorKinds": sorted({str(e) for e in errors})[:5],
                "medianMs": statistics.median(timings) if timings else None,
                "p95Ms": timings[int(len(timings) * 0.95)] if timings else None,
                "maxMs": timings[-1] if timings else None,
                "perSecond": round((len(timings) + len(errors)) / (minutes * 60), 1),
                "memoryAfter": m.stats(name),
                "peakBytes": guard.peak,
                "minAvailable": guard.min_available,
                "liveHealthFailures": guard.health_failures,
                "killed": guard.killed,
            }
        )
    finally:
        stop_motis(name, guard, run)


def main():
    command = sys.argv[1] if len(sys.argv) > 1 else "help"
    if command == "quality":
        quality()
    elif command == "load":
        load(sys.argv[2], int(sys.argv[3]) if len(sys.argv) > 3 else 5)
    elif command == "summary":
        summary()
    else:
        print(__doc__)


if __name__ == "__main__":
    main()
