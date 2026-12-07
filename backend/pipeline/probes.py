"""Real public cases a stack must answer like a good release before it is validated or stays live."""

import json
import subprocess
import time
import urllib.error
import urllib.request
from datetime import date, datetime, timedelta
from pathlib import Path
from zoneinfo import ZoneInfo

import rental
from motis import meters_along
from release import LONG_DISTANCE_TRAIN, Release

from pipeline import docker, tiles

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
# Other states, across a state border (Mainz in Rhineland-Palatinate, Wiesbaden in Hesse) and a long route.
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
# Long distance with a change and regional trains across several associations and states.
GERMANY_TRANSIT_PROBES = [
    ((50.9413, 6.9583), (48.1402, 11.5600)),
    ((50.7678, 6.0911), (50.3510, 7.5880)),
    ((50.0013, 8.2589), (50.1071, 8.6638)),
    ((52.5219, 13.4132), (51.0405, 13.7320)),
]
# Bike & Ride: by bicycle from Köln-Lindenthal to a stop, then by train to Bonn Hbf. It needs MOTIS' bicycle streets, which the
# walking probes above do not touch.
BIKE_AND_RIDE_PROBES = [((50.9300, 6.9100), (50.7317, 7.0969))]
# Rental bicycles: short trips across cities with many nextbike and Call a Bike bicycles, where a rental bicycle is quicker than
# the trams; a rental leg in any one of them proves that MOTIS plans with what rental-fetch offers. Asked for now, because MOTIS
# only knows where the bicycles stand now. Köln-Sülz to the Messe (KVB Rad, Call a Bike), Frankfurt-Bornheim to Bockenheim
# (Call a Bike) and Leipzig-Südvorstadt to Reudnitz (nextbike): each took one in three runs on 4.12.2026 at 20:08 to 20:14.
RENTAL_PROBES = [((50.9230, 6.9300), (50.9470, 6.9830)), ((50.1300, 8.7100), (50.1200, 8.6500)), ((51.3200, 12.3700), (51.3350, 12.4100))]
BERLIN = ZoneInfo("Europe/Berlin")
# Köln Hbf to Frankfurt Hbf goes by ICE; regional only it must still be plannable and without any train LONG_DISTANCE_TRAIN
# names; a regional-ticket IC may stay.
REGIONAL_PROBES = [((50.9430, 6.9589), (50.1072, 8.6638))]
TILE_PROBES = [(50.9413, 6.9583), (50.7745, 6.0839), (51.0270, 7.5640)]
# Other continents at a zoom where every land tile exists; only checked when the release carries the whole world.
WORLD_TILE_PROBES = [(35.68, 139.69, 8), (40.71, -74.0, 8), (-33.87, 151.21, 8), (-1.29, 36.82, 8), (-22.91, -43.17, 8), (55.75, 37.62, 8)]
WEDNESDAY = 2
RETRY_SECONDS = 15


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


def trip(start, destination, **options):
    return {"start": {"lat": start[0], "lon": start[1]}, "destination": {"lat": destination[0], "lon": destination[1]}, **options}


def connections(status, body):
    return json.loads(body).get("connections", []) if status == 200 else []


def rides(status, body):
    """The legs of all connections in a transit answer that are not walks."""
    return [leg for connection in connections(status, body) for leg in connection["legs"] if leg["mode"] != "WALK"]


def probe_day(service_days):
    """A Wednesday in the middle of the release's own timetable, so the probes never depend on today's date."""
    first, last = map(date.fromisoformat, service_days)
    middle = first + (last - first) / 2
    wednesday = middle + timedelta(days=(WEDNESDAY - middle.weekday()) % 7)
    return wednesday if wednesday <= last else middle - timedelta(days=(middle.weekday() - WEDNESDAY) % 7)


def search_failures(port, token):
    failures = []
    for query, town in SEARCH_PROBES.items():
        status, body = request(port, "/search", {"query": query}, token=token)
        places = json.loads(body).get("places", []) if status == 200 else []
        if not any(town in (place.get("locality") or "") + place.get("name", "") for place in places):
            failures.append(f"search {query}: {status}, {len(places)} hits")
    return failures


def bicycle_failures(port, token):
    failures = []
    for start, destination in BICYCLE_PROBES + GERMANY_BICYCLE_PROBES:
        status, _ = request(port, "/route", trip(start, destination), token=token)
        if status != 200:
            failures.append(f"bicycle {start} -> {destination}: {status}")
    return failures


def car_failures(port, token=None):
    failures, signposted = [], False
    for start, destination in CAR_PROBES:
        status, body = request(port, "/route", trip(start, destination, mode="car"), token=token)
        if status != 200:
            failures.append(f"car {start} -> {destination}: {status}")
        else:
            signposted = signposted or any(step.get("towards") for step in json.loads(body).get("steps", []))
    # Motorway guidance names the signposted destinations; a graph built without them would still route.
    if not failures and not signposted:
        failures.append("car: no step names a signposted destination")
    return failures


# How far from every stop a point of a ride must lie to show that the ride follows its course between them.
COURSE_METERS = 100


def follows_course(leg):
    """Whether a ride is drawn along its tracks or roads: some point of it lies away from all of its stops. A ride drawn
    straight from stop to stop has its points only at the stops, even when a timetable's shape repeats each of them."""
    coordinates = leg.get("coordinates") or []
    stops = [*coordinates[:1], *coordinates[-1:], *(stop["at"] for stop in leg.get("stops") or [] if stop.get("at"))]
    return any(all(meters_along([point, stop]) > COURSE_METERS for stop in stops) for point in coordinates)


def transit_failures(port, day, token, route_shapes):
    failures, lines, straight = [], set(), set()
    for start, destination in TRANSIT_PROBES + GERMANY_TRANSIT_PROBES:
        status, body = request(port, "/transit", trip(start, destination, date=day.isoformat(), time="08:00"), token=token)
        found = rides(status, body)
        if not found:
            failures.append(f"transit {start} -> {destination} on {day}: {status}")
        for leg in found:
            if leg.get("mode") == "RAIL":
                line = (
                    leg.get("line")
                    or leg.get("tripName")
                    or f"{(leg.get('from') or {}).get('name')} -> {(leg.get('to') or {}).get('name')}"
                )
                lines.add(line)
                if not follows_course(leg):
                    straight.add(line)
    # An import that computed no courses, or kept a timetable's straight ones, draws most lines straight; a single line OSM's
    # tracks cannot be matched to does not stop the release.
    if route_shapes and not lines:
        failures.append("transit: no train to check the courses with")
    elif route_shapes and len(straight) * 2 > len(lines):
        failures.append(
            f"transit: {len(straight)} of {len(lines)} train lines drawn straight from stop to stop: {', '.join(sorted(straight))}"
        )
    return failures


def bike_and_ride_failures(port, day, token):
    failures = []
    for start, destination in BIKE_AND_RIDE_PROBES:
        status, body = request(port, "/transit", trip(start, destination, date=day.isoformat(), time="08:00", bicycle="park"), token=token)
        if not any(
            c["legs"][0]["mode"] == "BICYCLE" and any(leg["mode"] not in ("WALK", "BICYCLE") for leg in c["legs"])
            for c in connections(status, body)
        ):
            failures.append(f"bike and ride {start} -> {destination} on {day}: {status}, none cycled to a ride")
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
    """MOTIS once kept planning without rental bicycles for 25 hours although rental-fetch offered them. Probed only when it
    offers some: with nextbike and Call a Bike both unreachable there is nothing to plan with, and no reason to keep out a release."""
    offered = offered_rentals(project or docker.LIVE_PROJECT)
    if offered is None:
        return ["rental: rental-fetch has listed no systems yet"]
    if not offered:
        return []
    now = datetime.now(BERLIN)
    for start, destination in RENTAL_PROBES:
        status, body = request(
            port,
            "/transit",
            trip(start, destination, date=now.date().isoformat(), time=now.strftime("%H:%M"), bicycle="rental"),
            timeout=120,
            token=token,
        )
        if any("rental" in leg for connection in connections(status, body) for leg in connection["legs"]):
            return []
    return [f"rental: {len(offered)} systems offered, no rental bicycle on {len(RENTAL_PROBES)} trips"]


def regional_failures(port, day, token):
    failures = []
    for start, destination in REGIONAL_PROBES:
        status, body = request(
            port, "/transit", trip(start, destination, date=day.isoformat(), time="08:00", regionalOnly=True), token=token
        )
        found = rides(status, body)
        trains = [leg.get("line") or leg.get("tripName") or "" for leg in found]
        if not found or any(LONG_DISTANCE_TRAIN.fullmatch(train) for train in trains):
            failures.append(f"regional only {start} -> {destination} on {day}: {status}, {trains}")
    return failures


def tile_failures(port, value):
    carried = value.get("tiles", {})
    world = [(0, 0, 0)] if carried.get("file") == "world.pmtiles" else []
    world += WORLD_TILE_PROBES if world and not carried.get("extract") else []
    failures = []
    for lat, lon, zoom in [(lat, lon, 14) for lat, lon in TILE_PROBES] + world:
        x, y = tiles.tile_of(lat, lon, zoom)
        status, body = request(port, f"/tiles/{zoom}/{x}/{y}")
        if status != 200 or not body:
            failures.append(f"tile {zoom}/{x}/{y}: {status}")
    return failures


def probe(port, value, token=None, search=True, project=None):
    """Returns the failures (empty when the release answers like a good one)."""
    planned = Release(value)
    day = probe_day(planned.service_days)
    return [
        *(search_failures(port, token) if search else []),
        *bicycle_failures(port, token),
        *(car_failures(port, token) if planned.graph("car") else []),
        *transit_failures(port, day, token, value.get("routeShapes")),
        *bike_and_ride_failures(port, day, token),
        *(rental_failures(port, project, token) if planned.rental else []),
        *regional_failures(port, day, token),
        *tile_failures(port, value),
    ]


def wait_until_answering(port, value, timeout, token=None, search=True, project=None):
    """The routers need a while to load their data; until then the probes fail, so keep trying until they pass or time runs out."""
    deadline = time.monotonic() + timeout
    while True:
        status, _ = request(port, "/health", timeout=5)
        failures = probe(port, value, token, search, project) if status == 200 else [f"health: {status}"]
        if not failures or time.monotonic() > deadline:
            return failures
        time.sleep(RETRY_SECONDS)
