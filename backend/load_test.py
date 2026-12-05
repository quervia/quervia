"""Longer representative load against the own service: cold and warm pass over fixed public samples, then parallel load.

Prints a Markdown report for the evidence. Only public sample places are sent. Memory is sampled with docker stats only
for a loopback endpoint, so a remote run never reports the containers of this machine. --restart restarts the live services first so the cold pass starts with empty caches.
--pause makes each worker wait between requests like a person; 429 answers of the own rate limit are counted apart.
--web 10,25,50 instead measures visitors of the website in stages of --minutes each: a browser loads a map view as
twelve tiles over six connections at once, zooms and pans, types a search, plans a route; between steps it waits like a
person. A stage stops early once more than 5 % of its requests fail, so the test never keeps an overloaded service busy.
Usage: python3 backend/load_test.py [--endpoint https://host] [--minutes 10] [--workers 4] [--pause 0] [--date YYYY-MM-DD] [--restart]
       python3 backend/load_test.py --web 10,25,50 [--minutes 3] [--think 2,6]
"""

import argparse
import concurrent.futures
import http.client
import json
import random
import statistics
import subprocess
import threading
import time
import urllib.parse
from datetime import date, timedelta

from pipeline.tiles import tile_of
from quality_samples import BICYCLE, POINTS, SEARCHES, TRANSIT

AREA = (50.62, 51.05, 6.05, 7.60)
WORLD = [
    (35.68, 139.69),
    (40.71, -74.0),
    (-33.87, 151.21),
    (-1.29, 36.82),
    (-22.91, -43.17),
    (55.75, 37.62),
    (28.61, 77.21),
    (48.86, 2.35),
    (34.05, -118.24),
    (30.04, 31.24),
    (1.35, 103.82),
    (64.15, -21.94),
]
SERVICES = ("gateway", "search", "bicycle", "transit", "tiles")


def point(name):
    lat, lon = POINTS[name]
    return {"lat": lat, "lon": lon}


def samples(day):
    requests = [("Suche", "POST", "/search", {"query": query}) for queries in SEARCHES.values() for query in queries]
    requests += [("Fahrrad", "POST", "/route", {"start": point(a), "destination": point(b)}) for a, b, _ in BICYCLE]
    requests += [
        ("ÖPNV", "POST", "/transit", {"start": point(a), "destination": point(b), "date": day, "time": "08:00"}) for a, b, _ in TRANSIT
    ]
    return requests


def random_tile(rng):
    """Half of the tiles worldwide, so reads also hit parts of the planet file that are not already in the page cache."""
    if rng.random() < 0.5:
        zoom = rng.randint(10, 14)
        lat, lon = rng.uniform(*AREA[:2]), rng.uniform(*AREA[2:])
    else:
        zoom = rng.randint(2, 14)
        lat, lon = (value + rng.uniform(-0.3, 0.3) for value in rng.choice(WORLD))
    x, y = tile_of(lat, lon, zoom)
    return "Kachel", "GET", f"/tiles/{zoom}/{x}/{y}", None


GERMANY = (47.3, 55.0, 5.9, 15.0)
VIEW_COLUMNS, VIEW_ROWS = 4, 3  # 512-px vector tiles over a 1280 x 800 window
BROWSER_CONNECTIONS = 6  # parallel requests of a browser to one host over HTTP/1.1
VIEW = "Kartenansicht (12 Kacheln, Zeit bis zur letzten)"


def view(lat, lon, zoom):
    """The tiles MapLibre asks for to draw one view of a desktop browser window around a point."""
    x, y = tile_of(lat, lon, zoom)
    return [f"/tiles/{zoom}/{column}/{row}" for column in range(x - 2, x - 2 + VIEW_COLUMNS) for row in range(y - 1, y - 1 + VIEW_ROWS)]


class Visitor:
    """One person on the website: page views of tiles over parallel connections, a search typed in steps, one route."""

    def __init__(self, endpoint, rng, day, requests, think, record):
        self.endpoint, self.rng, self.day, self.requests, self.think, self.record = endpoint, rng, day, requests, think, record
        self.local = threading.local()
        self.tiles = concurrent.futures.ThreadPoolExecutor(BROWSER_CONNECTIONS)

    def client(self):
        if not hasattr(self.local, "client"):
            self.local.client = Client(self.endpoint)
        return self.local.client

    def fetch(self, kind, method, path, body=None):
        status, ms = self.client().send(method, path, body)
        self.record(kind, status, ms)
        return status

    def show(self, lat, lon, zoom):
        started = time.perf_counter()
        statuses = list(self.tiles.map(lambda path: self.fetch("Kachel", "GET", path), view(lat, lon, zoom)))
        # The view is drawn once its last tile is there; a failed tile leaves a hole and counts as a failed view.
        self.record(VIEW, 200 if all(code == 200 for code in statuses) else max(statuses), (time.perf_counter() - started) * 1000)

    def pause(self):
        time.sleep(self.rng.uniform(*self.think))

    def session(self):
        rng = self.rng
        box = AREA if rng.random() < 0.6 else GERMANY
        lat, lon = rng.uniform(*box[:2]), rng.uniform(*box[2:])
        self.show(lat, lon, 11)
        self.pause()
        for zoom in (12, 13):
            self.show(lat, lon, zoom)
            self.pause()
        self.show(lat + rng.uniform(-0.02, 0.02), lon + rng.uniform(-0.03, 0.03), 13)
        self.pause()
        query = rng.choice([query for queries in SEARCHES.values() for query in queries])
        # Suggestions from three letters on, after each pause in typing, then the full query.
        for length in sorted({3, max(3, len(query) // 2), len(query)}):
            self.fetch("Suche", "POST", "/search", {"query": query[:length]})
            time.sleep(0.4)
        self.pause()
        kind, method, path, body = (
            random_transit(rng, self.day) if rng.random() < 0.4 else rng.choice([r for r in self.requests if r[0] == "Fahrrad"])
        )
        self.fetch(kind, method, path, body)
        end = body["destination"]
        self.show(end["lat"], end["lon"], 13)
        self.pause()

    def close(self):
        self.tiles.shutdown()


def web_stage(endpoint, requests, day, visitors, minutes, think):
    results, lock, deadline, stop = [], threading.Lock(), time.time() + minutes * 60, threading.Event()
    sessions, failed, sent = [0], [0], [0]

    def record(kind, status, ms):
        with lock:
            results.append((kind, status, ms))
            if kind == VIEW:
                return
            sent[0] += 1
            failed[0] += status == 0 or status >= 500
            if sent[0] >= 200 and failed[0] > 0.05 * sent[0]:
                stop.set()

    def person(seed):
        visitor = Visitor(endpoint, random.Random(seed), day, requests, think, record)
        try:
            while time.time() < deadline and not stop.is_set():
                visitor.session()
                with lock:
                    sessions[0] += 1
        finally:
            visitor.close()

    started = time.time()
    threads = [threading.Thread(target=person, args=(1000 * visitors + seed,)) for seed in range(visitors)]
    for thread in threads:
        thread.start()
        time.sleep(min(0.5, 10 / visitors))  # arriving over a few seconds, not all in the same millisecond
    for thread in threads:
        thread.join()
    return results, time.time() - started, sessions[0], stop.is_set(), sent[0]


def random_transit(rng, day):
    # Transit covers only Köln–Bonn; the Germany-wide bicycle samples would only measure "outside".
    a, b = rng.sample(sorted(name for name, (lat, lon) in POINTS.items() if 50.4 <= lat <= 51.3 and 5.9 <= lon <= 7.8), 2)
    hour = rng.randint(6, 20)
    return (
        "ÖPNV",
        "POST",
        "/transit",
        {"start": point(a), "destination": point(b), "date": day, "time": f"{hour:02d}:{rng.choice((0, 15, 30, 45)):02d}"},
    )


class Client:
    """One persistent connection per worker, like the app's HTTP client keeps one per host."""

    def __init__(self, endpoint):
        self.url = urllib.parse.urlsplit(endpoint)
        self.connection = None

    def send(self, method, path, body):
        data = json.dumps(body).encode() if body is not None else None
        headers = {"Content-Type": "application/json"} if data else {}
        for attempt in (1, 2):
            if self.connection is None:
                kind = http.client.HTTPSConnection if self.url.scheme == "https" else http.client.HTTPConnection
                self.connection = kind(self.url.netloc, timeout=90)
            started = time.perf_counter()
            try:
                self.connection.request(method, path, data, headers)
                response = self.connection.getresponse()
                response.read()
                return response.status, (time.perf_counter() - started) * 1000
            except (http.client.HTTPException, OSError):
                self.connection.close()
                self.connection = None
                if attempt == 2:
                    return 0, (time.perf_counter() - started) * 1000
        raise AssertionError


def restart_and_wait(endpoint):
    subprocess.run(["docker", "compose", "-p", "open-maps-app", "restart", *SERVICES], check=True, capture_output=True)
    client, deadline = Client(endpoint), time.time() + 900
    while time.time() < deadline:
        # Readiness touches a route outside the samples, so the cold pass still meets cold caches for every sample.
        ready = (
            client.send("POST", "/search", {"query": "Köln"})[0] == 200
            and client.send("POST", "/route", {"start": point("Siegburg Bf"), "destination": point("Euskirchen Bf")})[0] == 200
        )
        if ready:
            return
        time.sleep(2)
    raise SystemExit("Service did not answer within 15 minutes after the restart")


class Memory(threading.Thread):
    def __init__(self):
        super().__init__(daemon=True)
        self.memory, self.cpu, self.stopped = {}, {}, threading.Event()

    def run(self):
        while not self.stopped.is_set():
            result = subprocess.run(
                ["docker", "stats", "--no-stream", "--format", "{{.Name}}\t{{.MemUsage}}\t{{.CPUPerc}}"], capture_output=True, text=True
            )
            for line in result.stdout.splitlines():
                name, usage, cpu = line.split("\t")
                if name.startswith(("open-maps-app-", "open-maps-proxy-")):
                    used = usage.split("/")[0].strip()
                    self.memory[name] = max(self.memory.get(name, (0.0, "")), (to_mib(used), used))
                    self.cpu[name] = max(self.cpu.get(name, 0.0), float(cpu.rstrip("%") or 0))
            self.stopped.wait(10)


def to_mib(value):
    units = {"B": 1 / 2**20, "KiB": 1 / 1024, "MiB": 1, "GiB": 1024}
    for unit in sorted(units, key=len, reverse=True):
        if value.endswith(unit):
            return float(value[: -len(unit)]) * units[unit]
    return 0.0


def percentile(values, share):
    ordered = sorted(values)
    return ordered[min(len(ordered) - 1, int(share * len(ordered)))] if ordered else 0


def table(results):
    lines = ["| Art | Anfragen | Fehler | Gebremst | Median ms | p95 ms | max ms |", "| --- | --- | --- | --- | --- | --- | --- |"]
    for kind in sorted({kind for kind, _, _ in results}):
        times = [ms for k, _, ms in results if k == kind]
        failed = sum(1 for k, status, _ in results if k == kind and (status == 0 or status >= 500))
        limited = sum(1 for k, status, _ in results if k == kind and status == 429)
        lines.append(
            f"| {kind} | {len(times)} | {failed} | {limited} | {statistics.median(times):.0f} | {percentile(times, 0.95):.0f} | {max(times):.0f} |"
        )
    return "\n".join(lines)


def single_pass(endpoint, requests):
    client = Client(endpoint)
    return [(kind, *client.send(method, path, body)) for kind, method, path, body in requests]


def load(endpoint, requests, day, minutes, workers, pause):
    results, lock, deadline = [], threading.Lock(), time.time() + minutes * 60

    def worker(seed):
        rng, client = random.Random(seed), Client(endpoint)
        while time.time() < deadline:
            draw = rng.random()
            kind, method, path, body = random_tile(rng) if draw < 0.6 else random_transit(rng, day) if draw < 0.75 else rng.choice(requests)
            status, ms = client.send(method, path, body)
            with lock:
                results.append((kind, status, ms))
            time.sleep(pause)

    threads = [threading.Thread(target=worker, args=(seed,)) for seed in range(workers)]
    for thread in threads:
        thread.start()
    for thread in threads:
        thread.join()
    return results


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--endpoint", default="http://127.0.0.1:18750")
    parser.add_argument("--minutes", type=float, default=10)
    parser.add_argument("--workers", type=int, default=4)
    parser.add_argument("--pause", type=float, default=0)
    parser.add_argument("--date", default=None)
    parser.add_argument("--restart", action="store_true")
    parser.add_argument("--web", default=None, help="website visitors per stage, e.g. 10,25,50")
    parser.add_argument("--think", default="2,6", help="seconds a visitor waits between steps, from,to")
    options = parser.parse_args()
    today = date.today()
    day = options.date or (today + timedelta(days=(2 - today.weekday()) % 7 or 7)).isoformat()
    endpoint = options.endpoint.rstrip("/")
    memory = Memory()
    if urllib.parse.urlsplit(endpoint).hostname in ("127.0.0.1", "localhost", "::1"):
        memory.start()
    if options.restart:
        restart_and_wait(endpoint)
    requests = samples(day)
    if options.web:
        think = tuple(float(value) for value in options.think.split(","))
        print(f"Endpunkt {endpoint}, ÖPNV-Tag {day}, Website-Besucher, je {options.think} s Pause zwischen den Schritten.\n")
        for visitors in (int(value) for value in options.web.split(",")):
            results, elapsed, sessions, stopped, sent = web_stage(endpoint, requests, day, visitors, options.minutes, think)
            note = ", ABGEBROCHEN: mehr als 5 % Fehler" if stopped else ""
            print(
                f"### {visitors} gleichzeitige Besucher, {elapsed / 60:.1f} min, {sent / elapsed:.1f} Anfragen/s, "
                f"{sessions} Besuche beendet{note}\n\n{table(results)}\n"
            )
            if stopped:
                break
        memory.stopped.set()
        print_memory(memory)
        return
    cold = single_pass(endpoint, requests)
    warm = single_pass(endpoint, requests)
    started = time.time()
    loaded = load(endpoint, requests, day, options.minutes, options.workers, options.pause)
    elapsed = time.time() - started
    memory.stopped.set()
    print(f"Endpunkt {endpoint}, ÖPNV-Tag {day}, {'nach Neustart der Dienste' if options.restart else 'ohne Neustart'}.\n")
    print(f"### Erster Durchlauf ({'kalt' if options.restart else 'Caches nicht geleert'})\n\n{table(cold)}\n")
    print(f"### Zweiter Durchlauf (warm)\n\n{table(warm)}\n")
    pacing = f", je {options.pause:g} s Pause" if options.pause else ""
    print(
        f"### Last: {options.workers} parallele Nutzer{pacing}, {elapsed / 60:.1f} min, {len(loaded) / elapsed:.1f} Anfragen/s"
        f" (60 % Kacheln, davon die Hälfte weltweit, 15 % zufällige ÖPNV-Anfragen, Rest Stichproben)\n\n{table(loaded)}\n"
    )
    print_memory(memory)


def print_memory(memory):
    if memory.memory:
        print("### Spitzen der Dienste (docker stats, alle 10 s)\n")
        for name, (_, used) in sorted(memory.memory.items()):
            print(f"- {name.removeprefix('open-maps-app-').removeprefix('open-maps-')}: {used} RAM, {memory.cpu[name]:.0f} % CPU")


if __name__ == "__main__":
    main()
