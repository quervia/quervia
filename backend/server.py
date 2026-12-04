"""Own planning endpoint. Only fixed local upstreams, no request/access logging."""
import hashlib
import hmac
import ipaddress
import json
import math
import os
import re
import secrets
import threading
import time
import unicodedata
from datetime import date as date_type, datetime, timedelta
from zoneinfo import ZoneInfo
import urllib.error
import urllib.parse
import urllib.request
from concurrent.futures import ThreadPoolExecutor
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import geoip

OTP_URL = os.environ.get("OTP_URL", "http://otp:8080/otp/gtfs/v1")
# Releases whose manifest names MOTIS as transit router plan transit there; older ones keep OTP.
MOTIS_URL = os.environ.get("MOTIS_URL", "http://transit:8080")
TILES_URL = os.environ.get("TILES_URL", "http://tiles:3000/world")
SEARCH_URL = os.environ.get("SEARCH_URL", "http://search:2322")
BICYCLE_URL = os.environ.get("BICYCLE_URL", "http://bicycle:8989")
CAR_URL = os.environ.get("CAR_URL", "http://car:8989")
REALTIME_URL = os.environ.get("REALTIME_URL", "http://realtime:8080")
TILE_PATH = re.compile(r"/tiles/(\d{1,2})/(\d{1,7})/(\d{1,7})\Z")
BERLIN = ZoneInfo("Europe/Berlin")
RELEASE_DIR = os.environ.get("RELEASE_DIR", "/release")
STATE_DIR = os.environ.get("STATE_DIR", "/state")
ENDPOINTS = {"FROM": "start", "TO": "destination"}
# Burst size and refill per second for one sender. Measured on the VPS (#20): about 3.4 transit plans/s saturate four
# OTP cores, so one sender gets a small share of that; a map view needs up to a few hundred tiles at once.
# A guided connection asks for its live state about once a minute; the bucket leaves room for a few riders behind one address.
LIMITS = {"transit": (10, 0.2), "route": (20, 0.5), "search": (60, 3.0), "place": (60, 3.0), "trips": (10, 0.1), "tiles": (600, 30.0),
          # The app asks once when it starts without a known position (#186).
          "locate": (10, 0.1)}
FORGET_AFTER = 300


def point(value):
    if not isinstance(value, dict):
        raise ValueError("point")
    lat, lon = value.get("lat"), value.get("lon")
    if (type(lat) not in (float, int) or type(lon) not in (float, int)
            or not math.isfinite(lat) or not math.isfinite(lon)
            or not -90 <= lat <= 90 or not -180 <= lon <= 180):
        raise ValueError("point")
    return {"lat": lat, "lon": lon}


def transit_point(value):
    """A transit start or destination; "station": true marks a station the person chose by name, not a point on the map. "stop"
    names the stop itself by its MOTIS id: a guided connection searched again from the stop the rider gets off at (#163)."""
    location = point(value)
    station = value.get("station", False)
    if type(station) is not bool:
        raise ValueError("station")
    stop = value.get("stop")
    if stop is not None and (not isinstance(stop, str) or not TRIP_ID.fullmatch(stop)):
        raise ValueError("stop")
    return location | ({"station": True} if station else {}) | ({"stop": stop} if stop else {})


def decode_polyline(encoded, precision=5):
    """Google's polyline format; OTP encodes with 5 decimals, MOTIS states its precision per line."""
    if type(precision) is not int or not 1 <= precision <= 7:
        raise ValueError("geometry")
    factor = 10 ** precision
    coords, index, lat, lon = [], 0, 0, 0
    while index < len(encoded):
        changes = []
        for _ in range(2):
            result, shift = 0, 0
            while True:
                if index >= len(encoded) or shift > 30:
                    raise ValueError("geometry")
                byte = ord(encoded[index]) - 63
                index += 1
                if not 0 <= byte <= 63:
                    raise ValueError("geometry")
                result |= (byte & 31) << shift
                shift += 5
                if byte < 32:
                    break
            changes.append(~(result >> 1) if result & 1 else result >> 1)
        lat += changes[0]
        lon += changes[1]
        point({"lat": lat / factor, "lon": lon / factor})
        coords.append([lon / factor, lat / factor])
    return coords


class NotPlannable(Exception):
    """A plan OTP answered without any itinerary; carries the client-facing reason."""

    def __init__(self, body):
        super().__init__(body["error"])
        self.body = body


def otp(query, variables=None):
    payload = {"query": query, "variables": variables or {}}
    request = urllib.request.Request(OTP_URL, data=json.dumps(payload).encode(), headers={"Content-Type": "application/json"})
    with urllib.request.urlopen(request, timeout=20) as response:
        data = json.load(response)
    if data.get("errors"):
        raise RuntimeError("upstream")
    return data.get("data") or {}


def service_days():
    """First and last day of the loaded timetable, or None when OTP does not say."""
    try:
        span = otp("{ serviceTimeRange { start end } }").get("serviceTimeRange") or {}
        start, end = span.get("start"), span.get("end")
        if type(start) is not int or type(end) is not int or not 0 < start < end:
            return None
        # end is the exclusive end of the last service day.
        return [datetime.fromtimestamp(start, BERLIN).date().isoformat(), datetime.fromtimestamp(end - 1, BERLIN).date().isoformat()]
    except Exception:
        return None


def routing_errors(plan):
    return [error for error in plan.get("routingErrors") or [] if isinstance(error, dict)]


def active_manifest():
    """The active release's manifest, or an empty one when it cannot be read."""
    try:
        with open(os.path.join(RELEASE_DIR, "manifest.json"), encoding="utf-8") as stream:
            manifest = json.load(stream)
    except (OSError, ValueError):
        return {}
    return manifest if isinstance(manifest, dict) else {}


def planning_areas(manifest):
    """What search, bicycle, car and transit cover; releases from before the split name one area for all but the car."""
    areas = manifest.get("planningAreas")
    if isinstance(areas, dict):
        return {kind: areas.get(kind) for kind in ("search", "bicycle", "car", "transit") if isinstance(areas.get(kind), str)}
    area = manifest.get("planningArea")
    return {kind: area for kind in ("search", "bicycle", "transit")} if isinstance(area, str) else {}


def planning_bounds():
    """West, south, east, north of the active release's OSM extract, or None when its manifest does not say."""
    try:
        bounds = (active_manifest().get("osm") or {}).get("bounds")
    except AttributeError:
        return None
    return bounds if isinstance(bounds, list) and len(bounds) == 4 and all(type(value) in (int, float) for value in bounds) else None


def outside_area(location, bounds):
    west, south, east, north = bounds
    return not (west <= location["lon"] <= east and south <= location["lat"] <= north)


def not_plannable(plan, nothing, locations, kind):
    """Only reasons OTP itself reports are passed on; everything else stays the plain "nothing found".

    A point outside comes with the name of the area this kind of planning covers, when the release states it.

    Timetables keep whole trips, so far-away stops widen OTP's own bounds; a point OTP cannot place on the streets then
    counts as outside only when it also lies outside the extract the streets come from."""
    errors = routing_errors(plan)
    bounds = planning_bounds()
    outside = sorted({ENDPOINTS[error.get("inputField")] for error in errors if error.get("inputField") in ENDPOINTS and (
        error.get("code") == "OUTSIDE_BOUNDS"
        or (error.get("code") == "LOCATION_NOT_FOUND" and bounds and outside_area(locations[ENDPOINTS[error["inputField"]]], bounds)))})
    if outside:
        area = planning_areas(active_manifest()).get(kind)
        return {"error": "outside_area", "points": outside, **({"area": area} if area else {})}
    if any(error.get("code") == "OUTSIDE_SERVICE_PERIOD" for error in errors):
        days = service_days()
        return {"error": "outside_schedule", **({"serviceDays": days} if days else {})}
    return {"error": nothing}


BICYCLE_QUERY = """query Bicycle($from: InputCoordinates!, $to: InputCoordinates!) {
  plan(from: $from, to: $to, transportModes: [{mode: BICYCLE}], numItineraries: 1) {
    routingErrors { code inputField }
    itineraries { duration legs { distance legGeometry { points } steps { distance relativeDirection streetName bogusName exit lat lon } } }
  }
}"""

TURNS = {"DEPART": "DEPART", "CONTINUE": "CONTINUE", "SLIGHTLY_LEFT": "SLIGHT_LEFT", "LEFT": "LEFT", "HARD_LEFT": "SHARP_LEFT",
         "SLIGHTLY_RIGHT": "SLIGHT_RIGHT", "RIGHT": "RIGHT", "HARD_RIGHT": "SHARP_RIGHT", "UTURN_LEFT": "UTURN", "UTURN_RIGHT": "UTURN",
         "CIRCLE_CLOCKWISE": "ROUNDABOUT", "CIRCLE_COUNTERCLOCKWISE": "ROUNDABOUT"}
# OTP names unnamed ways after their kind in English; the app speaks German, and unknown kinds stay unnamed.
UNNAMED_WAYS = {"path": "Weg", "bike path": "Radweg", "service road": "Zufahrt", "underpass": "Unterführung", "footbridge": "Brücke",
                "bridge": "Brücke", "tunnel": "Tunnel", "steps": "Treppe", "sidewalk": "Gehweg", "track": "Feldweg",
                "road": "Straße", "ramp": "Rampe", "open area": "Platz", "parking lot": "Parkplatz", "platform": "Bahnsteig"}


def step(value):
    """One manoeuvre for turn-by-turn guidance, or None when OTP gives no usable position."""
    lat, lon, meters = value.get("lat"), value.get("lon"), value.get("distance")
    if not all(type(x) in (int, float) and math.isfinite(x) for x in [lat, lon, meters]):
        return None
    name = value.get("streetName") if isinstance(value.get("streetName"), str) else None
    street = UNNAMED_WAYS.get(name) if value.get("bogusName") else name
    exit_number = value.get("exit") if isinstance(value.get("exit"), str) and value.get("exit").isdigit() else None
    return {"turn": TURNS.get(value.get("relativeDirection"), "CONTINUE"), "street": street, "at": [lon, lat], "meters": meters,
            **({"exit": exit_number} if exit_number else {})}


# GraphHopper's instruction signs; leaving a roundabout is part of its USE_ROUNDABOUT instruction, arrival and via points are no turn.
GRAPHHOPPER_TURNS = {-98: "UTURN", -8: "UTURN", -7: "SLIGHT_LEFT", -3: "SHARP_LEFT", -2: "LEFT", -1: "SLIGHT_LEFT", 0: "CONTINUE",
                     1: "SLIGHT_RIGHT", 2: "RIGHT", 3: "SHARP_RIGHT", 6: "ROUNDABOUT", 7: "SLIGHT_RIGHT", 8: "UTURN"}
GRAPHHOPPER_POINTS = {0: "start", 1: "destination"}
# By car "keep left/right" at forks and motorway exits is its own manoeuvre; for bicycles it stays a slight turn.
CAR_TURNS = {**GRAPHHOPPER_TURNS, -7: "KEEP_LEFT", 7: "KEEP_RIGHT"}
# Signposting by car: the road number, the destinations on the sign, their road number and the motorway junction's name.
CAR_SIGNS = {"street_ref": "ref", "street_destination": "towards", "street_destination_ref": "towardsRef", "motorway_junction": "junction"}
ROUTE_MODES = ("bicycle", "car")


def graphhopper_not_plannable(answer, locations, bounds, kind="bicycle"):
    """Like OTP: a point is outside only when GraphHopper says so, or cannot place it and it lies beyond the extract."""
    outside = set()
    hints = answer.get("hints") if isinstance(answer, dict) else None
    for hint in hints if isinstance(hints, list) else []:
        if not isinstance(hint, dict) or hint.get("point_index") not in GRAPHHOPPER_POINTS:
            continue
        name, details = GRAPHHOPPER_POINTS[hint["point_index"]], str(hint.get("details", ""))
        if details.endswith("PointOutOfBoundsException") or (details.endswith("PointNotFoundException") and bounds and outside_area(locations[name], bounds)):
            outside.add(name)
    if outside:
        area = planning_areas(active_manifest()).get(kind)
        return {"error": "outside_area", "points": sorted(outside), **({"area": area} if area else {})}
    return {"error": "no_route"}


def named(value):
    return value.strip() if isinstance(value, str) and value.strip() else None


def graphhopper_step(instruction, coordinates, first, car=False):
    sign, interval, meters = instruction.get("sign"), instruction.get("interval"), instruction.get("distance")
    if sign not in GRAPHHOPPER_TURNS or not isinstance(interval, list) or not interval or type(interval[0]) is not int or not 0 <= interval[0] < len(coordinates):
        return None
    if type(meters) not in (int, float) or not math.isfinite(meters) or meters < 0:
        return None
    exit_number = instruction.get("exit_number")
    signs = {key: named(instruction.get(field)) for field, key in CAR_SIGNS.items()} if car else {}
    return {"turn": "DEPART" if first else (CAR_TURNS if car else GRAPHHOPPER_TURNS)[sign], "street": named(instruction.get("street_name")),
            "at": coordinates[interval[0]], "meters": meters,
            **({"exit": str(exit_number)} if sign == 6 and type(exit_number) is int and exit_number > 0 else {}),
            **{key: value for key, value in signs.items() if value}}


def graphhopper_route(start, destination, graph, mode="bicycle"):
    """Germany-wide bicycle or car route from the own GraphHopper; bicycle routes in the same shape as an OTP route."""
    car = mode == "car"
    query = urllib.parse.urlencode([("point", f"{start['lat']},{start['lon']}"), ("point", f"{destination['lat']},{destination['lon']}"),
                                    ("profile", "car" if car else "bike"), ("locale", "de"), ("instructions", "true"), ("points_encoded", "false")])
    try:
        with urllib.request.urlopen(f"{CAR_URL if car else BICYCLE_URL}/route?{query}", timeout=20) as response:
            answer = json.load(response)
    except urllib.error.HTTPError as error:
        with error:
            if error.code != 400:
                raise RuntimeError("upstream") from None
            answer = json.load(error)
        bounds = graph.get("bounds")
        valid = isinstance(bounds, list) and len(bounds) == 4 and all(type(value) in (int, float) for value in bounds)
        raise NotPlannable(graphhopper_not_plannable(answer, {"start": start, "destination": destination}, bounds if valid else None, mode))
    paths = answer.get("paths") or []
    if not paths:
        raise NotPlannable({"error": "no_route"})
    path = paths[0]
    coordinates = []
    for lon, lat, *_ in path["points"]["coordinates"]:
        point({"lat": lat, "lon": lon})
        coordinates.append([lon, lat])
    meters, seconds = path["distance"], path["time"] / 1000
    instructions = path.get("instructions") or []
    steps = list(filter(None, (graphhopper_step(value, coordinates, index == 0, car) for index, value in enumerate(instructions) if isinstance(value, dict))))
    if len(coordinates) < 2 or not all(type(x) in (int, float) and math.isfinite(x) and x >= 0 for x in [meters, seconds]):
        raise RuntimeError("upstream")
    return {"coordinates": coordinates, "meters": meters, "seconds": seconds, "steps": steps}


def route(start, destination, mode="bicycle"):
    if mode == "car":
        car = active_manifest().get("car")
        # The app offers the car only where /status names its area; a shared link or a rollback can still ask for it.
        if not isinstance(car, dict):
            raise NotPlannable({"error": "no_car"})
        return graphhopper_route(start, destination, car, "car")
    # Releases with a Germany-wide bicycle graph route bicycles there; older ones still route them with OTP.
    bicycle = active_manifest().get("bicycle")
    if isinstance(bicycle, dict):
        return graphhopper_route(start, destination, bicycle)
    plan = otp(BICYCLE_QUERY, {"from": point(start), "to": point(destination)}).get("plan") or {}
    itineraries = plan.get("itineraries") or []
    if not itineraries:
        raise NotPlannable(not_plannable(plan, "no_route", {"start": start, "destination": destination}, "bicycle"))
    itinerary = itineraries[0]
    coordinates, meters, steps = [], 0, []
    for leg in itinerary["legs"]:
        meters += leg["distance"]
        steps.extend(filter(None, map(step, leg.get("steps") or [])))
        geometry = decode_polyline(leg["legGeometry"]["points"])
        if coordinates and geometry and coordinates[-1] == geometry[0]:
            geometry = geometry[1:]
        coordinates.extend(geometry)
    seconds = itinerary["duration"]
    if len(coordinates) < 2 or not all(math.isfinite(x) and x >= 0 for x in [meters, seconds]):
        raise RuntimeError("upstream")
    return {"coordinates": coordinates, "meters": meters, "seconds": seconds, "steps": steps}


TRANSIT_QUERY = """query Transit($from: InputCoordinates!, $to: InputCoordinates!, $date: String!, $time: String!, $arriveBy: Boolean!,
                 $omitCanceled: Boolean!) {
  plan(from: $from, to: $to, date: $date, time: $time, arriveBy: $arriveBy, omitCanceled: $omitCanceled,
       transportModes: [{mode: WALK}, {mode: TRANSIT}], numItineraries: 3) {
    routingErrors { code inputField }
    itineraries {
      startTime endTime duration
      legs {
        mode startTime endTime distance headsign serviceDate
        from { name stop { gtfsId name platformCode } }
        to { name stop { gtfsId name platformCode } }
        route { shortName longName }
        trip { gtfsId tripShortName }
        intermediatePlaces { name lat lon arrival { scheduledTime estimated { time } } }
        steps { distance relativeDirection streetName bogusName exit lat lon }
        start { estimated { delay } }
        end { estimated { delay } }
        tripOnServiceDate { realTimeTripState { canceled } }
        legGeometry { points }
      }
    }
  }
}"""


def departure(date, time):
    """Local date/time in the data region (Europe/Berlin); OTP interprets it in the feed's own time zone.

    OTP's legacy plan() resolves date+time like java.time's ZonedDateTime.of(date, time, feedZone): a time in the
    spring-forward gap is moved forward by the gap length, a time in the autumn overlap gets the earlier (summer
    time) offset. The app therefore never sends a planned time from a gap or overlap (the user has to pick an
    unambiguous one) and maps "now" inside the repeated hour conservatively before it gets here.
    """
    if not isinstance(date, str) or not isinstance(time, str):
        raise ValueError("time")
    if not re.fullmatch(r"\d{4}-\d{2}-\d{2}", date) or not re.fullmatch(r"\d{2}:\d{2}", time):
        raise ValueError("time")
    datetime.strptime(f"{date} {time}", "%Y-%m-%d %H:%M")
    return date, time


def strict_bool(value, name):
    """Strict JSON boolean; no truthy strings or numbers."""
    if type(value) is not bool:
        raise ValueError(name)
    return value


def text(value):
    return value.strip() if isinstance(value, str) and value.strip() else None


def stop(place):
    """Only real stops are named; OTP's generic Origin/Destination placeholders stay unnamed."""
    stop_data = (place or {}).get("stop")
    if not stop_data:
        return None
    name = text(stop_data.get("name")) or text(place.get("name"))
    return {"name": name, "platform": text(stop_data.get("platformCode")), "id": text(stop_data.get("gtfsId"))} if name else None


def iso_millis(value):
    try:
        return int(datetime.fromisoformat(value).timestamp() * 1000)
    except (TypeError, ValueError):
        return None


def passed_stop(place):
    """A stop the vehicle passes on the way, with its live arrival when there is one; without position or time it is left out."""
    lat, lon, arrival = place.get("lat"), place.get("lon"), place.get("arrival") or {}
    if not all(type(x) in (int, float) and math.isfinite(x) for x in [lat, lon]):
        return None
    scheduled = iso_millis(arrival.get("scheduledTime"))
    if scheduled is None:
        return None
    live = iso_millis((arrival.get("estimated") or {}).get("time"))
    return {"name": text(place.get("name")), "at": [lon, lat], "arrival": live or scheduled, "live": live is not None}


def timestamp(value):
    if type(value) is not int or value <= 0:
        raise RuntimeError("upstream")
    return value


# Java's Duration.toString signs each part ("PT-1M-30S"); a leading minus is accepted as well.
ISO_DURATION = re.compile(r"(-)?P(?:(-?\d+)D)?(?:T(?:(-?\d+)H)?(?:(-?\d+)M)?(?:(-?\d+)(?:\.\d+)?S)?)?")


def delay(time):
    """Seconds of OTP's realtime estimate, or None when the trip has no live data at that stop."""
    estimated = (time or {}).get("estimated")
    if not estimated:
        return None
    match = ISO_DURATION.fullmatch(estimated.get("delay") or "")
    if not match or not any(match.groups()[1:]):
        raise RuntimeError("upstream")
    sign, *parts = match.groups()
    total = sum(int(part or 0) * factor for part, factor in zip(parts, (86400, 3600, 60, 1)))
    return -total if sign else total


def realtime_available():
    try:
        with urllib.request.urlopen(f"{REALTIME_URL}/status", timeout=2) as response:
            return json.load(response).get("fresh") is True
    except Exception:
        return False


def transit_leg(leg):
    route_data, trip = leg.get("route") or {}, leg.get("trip") or {}
    meters = leg.get("distance")
    if type(meters) not in (int, float) or not math.isfinite(meters) or meters < 0:
        raise RuntimeError("upstream")
    mode = leg.get("mode")
    if not isinstance(mode, str) or not mode:
        raise RuntimeError("upstream")
    start, end = timestamp(leg.get("startTime")), timestamp(leg.get("endTime"))
    if end < start:
        raise RuntimeError("upstream")
    trip_state = ((leg.get("tripOnServiceDate") or {}).get("realTimeTripState") or {})
    return {
        "mode": mode,
        "line": text(route_data.get("shortName")),
        "lineName": text(route_data.get("longName")),
        "tripName": text(trip.get("tripShortName")),
        "headsign": text(leg.get("headsign")),
        "from": stop(leg.get("from")),
        "to": stop(leg.get("to")),
        "departure": start,
        "arrival": end,
        "departureDelay": None if mode == "WALK" else delay(leg.get("start")),
        "arrivalDelay": None if mode == "WALK" else delay(leg.get("end")),
        "cancelled": trip_state.get("canceled") is True,
        "meters": meters,
        "coordinates": decode_polyline((leg.get("legGeometry") or {}).get("points") or ""),
        "steps": list(filter(None, map(step, leg.get("steps") or []))) if mode == "WALK" else [],
        "stops": [] if mode == "WALK" else list(filter(None, map(passed_stop, leg.get("intermediatePlaces") or []))),
        **({} if mode == "WALK" else {"trip": text(trip.get("gtfsId")), "serviceDate": text(leg.get("serviceDate"))}),
    }


def connections_of(plan):
    connections = []
    for itinerary in (plan.get("itineraries") or [])[:3]:
        legs = [transit_leg(leg) for leg in itinerary.get("legs") or []]
        if not legs:
            raise RuntimeError("upstream")
        connections.append({
            "departure": timestamp(itinerary.get("startTime")),
            "arrival": timestamp(itinerary.get("endTime")),
            "cancelled": any(leg["cancelled"] for leg in legs),
            "legs": legs,
        })
    return connections


TRIP_QUERY = """query Trip($id: String!, $date: String!) {
  trip(id: $id) { stoptimesForDate(serviceDate: $date) {
    stop { gtfsId } scheduledArrival realtimeArrival scheduledDeparture realtimeDeparture realtimeState } }
}"""
TRIP_ID = re.compile(r"[A-Za-z0-9_.:-]{1,80}")
SERVICE_DATE = re.compile(r"\d{4}-\d{2}-\d{2}")


def trip_requests(body):
    trips = body.get("trips") if isinstance(body, dict) else None
    if not isinstance(trips, list) or not 1 <= len(trips) <= 6:
        raise ValueError("trips")
    requests = []
    for item in trips:
        values = [item.get(key) if isinstance(item, dict) else None for key in ("trip", "serviceDate", "from", "to")]
        if not all(isinstance(v, str) for v in values) or not SERVICE_DATE.fullmatch(values[1]) \
                or not all(TRIP_ID.fullmatch(v) for v in values[:1] + values[2:]):
            raise ValueError("trip")
        requests.append(values)
    return requests


def trip_status(trip, service_date, boarding, alighting):
    """The live state of one ride for a guided connection: cancelled, and delays at the boarding and alighting stop."""
    if motis_router():
        return motis_trip_status(trip, boarding, alighting)
    times = ((otp(TRIP_QUERY, {"id": trip, "date": service_date}).get("trip") or {}).get("stoptimesForDate")) or []
    by_stop = {((t.get("stop") or {}).get("gtfsId")): t for t in times}
    def shift(stop_id, kind):
        t = by_stop.get(stop_id)
        if not t or t.get("realtimeState") in (None, "SCHEDULED"):
            return None
        scheduled, live = t.get(f"scheduled{kind}"), t.get(f"realtime{kind}")
        return live - scheduled if type(scheduled) is int and type(live) is int else None
    states = {t.get("realtimeState") for t in (by_stop.get(boarding), by_stop.get(alighting)) if t}
    return {
        "cancelled": bool(states & {"CANCELED", "SKIPPED"}),
        "departureDelay": shift(boarding, "Departure"),
        "arrivalDelay": shift(alighting, "Arrival"),
    }


def bicycle_access(value):
    """How the first stop is reached: on foot (None), by bicycle, which is left there ("park", Bike & Ride, #78), or also with a
    rental bicycle, to the first stop and from the last ("rental", #78)."""
    if value is None or (isinstance(value, str) and value in BICYCLE_ACCESS):
        return value
    raise ValueError("bicycle")


def transit(start, destination, date, time, latest_arrival=False, bicycle=None, regional=False):
    """With latest_arrival, OTP searches backwards: itineraries arrive at or before date/time. regional leaves out what a
    Deutschlandticket does not cover."""
    if regional and not regional_only(active_manifest()):
        raise NotPlannable({"error": "regional_unavailable"})
    if bicycle == "rental" and not rental_available(active_manifest()):
        raise NotPlannable({"error": "rental_unavailable"})
    if motis_router():
        return motis_transit(start, destination, date, time, latest_arrival, bicycle, regional)
    if bicycle:
        # OTP releases are only kept for a rollback (#95); their graphs hold no bicycle parkings, so OTP finds no Bike & Ride.
        raise NotPlannable({"error": "no_connection"})
    variables = {"from": point(start), "to": point(destination), "date": date, "time": time, "arriveBy": latest_arrival}
    live = realtime_available()
    plan = otp(TRANSIT_QUERY, variables | {"omitCanceled": not live}).get("plan") or {}
    connections = connections_of(plan)
    cancelled = [c for c in connections if c["cancelled"]]
    if cancelled:
        # A cancelled trip may have taken the place of a running one among the three; those come from a second search.
        plan = otp(TRANSIT_QUERY, variables | {"omitCanceled": True}).get("plan") or {}
        connections = connections_of(plan)
        if connections:
            first, last = min(c["departure"] for c in connections), max(c["departure"] for c in connections)
            connections = sorted(connections + [c for c in cancelled if first <= c["departure"] <= last],
                                 key=lambda c: (c["departure"], c["arrival"]))
    rides = any(leg["mode"] != "WALK" for connection in connections for leg in connection["legs"])
    # Outside the loaded timetable OTP may still offer a pure walk, which is no answer to a transit request.
    no_timetable = any(error.get("code") == "OUTSIDE_SERVICE_PERIOD" for error in routing_errors(plan))
    if not connections or (no_timetable and not rides):
        raise NotPlannable(not_plannable(plan, "no_connection", {"start": start, "destination": destination}, "transit"))
    # Skipped single stops stay out of OTP's answer; legs carry delays only where live data exists.
    return {"schedule": "realtime" if live else "planned", "connections": connections}


# MOTIS (releases whose manifest says "transitRouter": "motis"): the same answers to the app from MOTIS' REST interface.
MOTIS_MODES = {"HIGHSPEED_RAIL": "RAIL", "LONG_DISTANCE": "RAIL", "NIGHT_RAIL": "RAIL", "REGIONAL_RAIL": "RAIL", "REGIONAL_FAST_RAIL": "RAIL",
               "SUBURBAN": "RAIL", "RAIL": "RAIL", "SUBWAY": "SUBWAY", "METRO": "SUBWAY", "TRAM": "TRAM", "BUS": "BUS", "COACH": "COACH",
               "FERRY": "FERRY", "FUNICULAR": "FUNICULAR", "AERIAL_LIFT": "GONDOLA", "AREAL_LIFT": "GONDOLA", "CABLE_CAR": "CABLE_CAR",
               "WALK": "WALK", "BIKE": "BICYCLE", "RENTAL": "BICYCLE"}
# Bike & Ride: by bicycle to the first stop instead of on foot. MOTIS knows no bicycle parkings, the bicycle stays at the stop;
# without requireBikeTransport no ride has to carry it. Later stops are reached on foot as before.
# With the bicycle MOTIS also plans the whole way by bicycle; a connection that takes longer is a detour (#137).
# Rental bicycles (#78): on foot or with a rental bicycle to the first stop and from the last one; MOTIS picks it up at a station
# or a free-floating one and leaves it where the system allows. No cargo bicycles, scooters or cars. The whole way by rental bicycle
# is asked as well (#269): without it MOTIS has to ride something and adds a minute by bus behind a rental ride that passes the
# destination; a connection that takes as long as riding the rental bicycle the whole way is left out, and that ride comes along.
# MOTIS searches the streets once per rental system within reach, in both directions, and that search grows with the square of
# the time allowed: with 30 minutes a rental suggestion took 5 to 15 s in Köln, Berlin and München (#196, measured 1.12.2026).
# 20 minutes halve that and kept every suggestion that was quicker than the connections on foot on 11 routes in 9 cities; 15
# minutes lost some (München, Frankfurt). The connections on foot are asked separately and keep their 30 minutes.
MOTIS_RENTAL_ACCESS_SECONDS = 1200
BICYCLE_ACCESS = {"park": {"preTransitModes": "BIKE", "directModes": "BIKE"},
                  "rental": {"preTransitModes": "WALK,RENTAL", "postTransitModes": "WALK,RENTAL",
                             "preTransitRentalFormFactors": "BICYCLE", "postTransitRentalFormFactors": "BICYCLE",
                             "maxPreTransitTime": str(MOTIS_RENTAL_ACCESS_SECONDS),
                             "maxPostTransitTime": str(MOTIS_RENTAL_ACCESS_SECONDS)}}
# The whole way by rental bicycle is asked in a plan of its own beside both sides (#269): in Berlin asking it with one of them made
# the suggestion 9 to 12 s instead of 5 (measured 2.12.2026). Up to MOTIS' own 30 minutes, in which a bicycle rides less than 10 km
# on the road; further apart as the crow flies it never finds one, so it is not asked (Berlin to Potsdam: 7 s of work for none).
RENTAL_DIRECT = {"directModes": "RENTAL", "directRentalFormFactors": "BICYCLE", "maxDirectTime": "1800",
                 "preTransitModes": "WALK", "postTransitModes": "WALK"}
RENTAL_DIRECT_METERS = 10_000
# Regional transit only: every transit mode MOTIS 2.11 knows but the long-distance trains (HIGHSPEED_RAIL, LONG_DISTANCE,
# NIGHT_RAIL), coaches and planes; RAIL and TRANSIT would take those in again.
REGIONAL_MODES = "TRAM,SUBWAY,METRO,FERRY,BUS,REGIONAL_FAST_RAIL,REGIONAL_RAIL,SUBURBAN,FUNICULAR,AERIAL_LIFT,AREAL_LIFT,CABLE_CAR,OTHER"
# MOTIS is asked for more than three and the slower ones are left out, so the three shown are worth taking.
MOTIS_ITINERARIES = 6
# Walks to the first and from the last stop up to 30 minutes, like OTP; MOTIS' own 15 minutes missed the S6 at Leverkusen (#90).
MOTIS_ACCESS_SECONDS = 1800
# Unnamed walking steps shorter than this are no manoeuvre of their own.
MOTIS_JOG_METERS = 15
# MOTIS' answer to a time outside the loaded timetable, e.g. "... outside of loaded timetable window [2026-11-25 00:00, 2027-01-05 00:00[".
MOTIS_WINDOW = re.compile(r"outside of loaded timetable window \[(\d{4}-\d{2}-\d{2}) [\d:]+, (\d{4}-\d{2}-\d{2}) ([\d:]+)\[")


def motis_router():
    return active_manifest().get("transitRouter") == "motis"


def rental_available(manifest):
    """Only MOTIS releases built with rentals read them; older ones would plan without and say nothing."""
    return manifest.get("transitRouter") == "motis" and isinstance(manifest.get("rental"), dict)


def https_link(value):
    link = text(value)
    if not link or len(link) > 500:
        return None
    parts = urllib.parse.urlsplit(link)
    return link if parts.scheme == "https" and parts.hostname and not parts.username and not parts.password else None


def motis_rental(value):
    """What the app shows of a rental bicycle: the system, where to pick it up and leave it (None where it stands free), and a
    web link to it. Links come from the operator's feed, so only plain https ones are passed on."""
    value = value if isinstance(value, dict) else {}
    return {"system": text(value.get("systemName")) or text(value.get("systemId")),
            "pickUp": text(value.get("fromStationName")), "dropOff": text(value.get("toStationName")),
            "electric": value.get("propulsionType") in ("ELECTRIC_ASSIST", "ELECTRIC"),
            "returnTo": {"ANY_STATION": "station", "ROUNDTRIP_STATION": "same_station"}.get(value.get("returnConstraint")),
            "link": https_link(value.get("rentalUriWeb")) or https_link(value.get("url"))}


def regional_only(manifest):
    """Only releases whose feeds mark long-distance routes can leave them out; before that gtfs.de's ICE and RB look alike."""
    feeds = (manifest.get("timetable") or {}).get("feeds")
    return manifest.get("transitRouter") == "motis" and isinstance(feeds, dict) and \
        any(isinstance(feed, dict) and feed.get("longDistanceRoutes") for feed in feeds.values())


def motis(path, params):
    """MOTIS' answer as (status, body); an unreadable error body becomes an empty one."""
    url = f"{MOTIS_URL}{path}?{urllib.parse.urlencode(params)}"
    try:
        with urllib.request.urlopen(url, timeout=20) as response:
            return response.status, json.load(response)
    except urllib.error.HTTPError as error:
        with error:
            try:
                return error.code, json.load(error)
            except ValueError:
                return error.code, {}


def instant(value):
    """MOTIS times are ISO 8601 with offset or Z; milliseconds like OTP's."""
    if not isinstance(value, str):
        raise RuntimeError("upstream")
    try:
        moment = datetime.fromisoformat(value)
    except ValueError:
        raise RuntimeError("upstream") from None
    if moment.tzinfo is None:
        raise RuntimeError("upstream")
    return int(moment.timestamp() * 1000)


def motis_time(date, time):
    """Local date/time in Europe/Berlin as an instant; like OTP the earlier offset in the autumn overlap (the app never sends one)."""
    local = datetime.strptime(f"{date} {time}", "%Y-%m-%d %H:%M").replace(tzinfo=BERLIN, fold=0)
    return local.astimezone(ZoneInfo("UTC")).strftime("%Y-%m-%dT%H:%M:%SZ")


def motis_geometry(line):
    if not isinstance(line, dict) or not isinstance(line.get("points"), str) or not line["points"]:
        return []
    return decode_polyline(line["points"], line.get("precision", 5))


def meters_along(coordinates):
    total = 0.0
    for (lon1, lat1), (lon2, lat2) in zip(coordinates, coordinates[1:]):
        x = math.radians(lon2 - lon1) * math.cos(math.radians((lat1 + lat2) / 2))
        total += 6371000 * math.hypot(x, math.radians(lat2 - lat1))
    return total


def bearing(a, b):
    """Compass direction from one [lon, lat] to the next, in degrees."""
    x = math.radians(b[0] - a[0]) * math.cos(math.radians((a[1] + b[1]) / 2))
    return math.degrees(math.atan2(x, math.radians(b[1] - a[1])))


def turn_between(coming, going):
    """The turn from one direction into the next; MOTIS 2.11 names only stairs and lifts, every other step goes straight on."""
    angle = (going - coming + 540) % 360 - 180
    side = "RIGHT" if angle > 0 else "LEFT"
    size = abs(angle)
    return "CONTINUE" if size < 25 else f"SLIGHT_{side}" if size < 60 else side if size < 135 else f"SHARP_{side}" if size < 170 else "UTURN"


def heading(line, backwards=False):
    points = line[::-1] if backwards else line
    other = next((p for p in points[1:] if p != points[0]), None)
    if other is None:
        return None
    return bearing(other, points[0]) if backwards else bearing(points[0], other)


def motis_steps(values):
    """The manoeuvres of a walk or ride; MOTIS gives each step its own line, which starts where the manoeuvre is.
    The turn comes from the bend between the steps. Steps straight on along the same street are one, and short unnamed
    jogs, such as across a station hall, go into the step before, so the turn after them is the whole bend."""
    steps, previous = [], None
    for value in values if isinstance(values, list) else []:
        if not isinstance(value, dict):
            continue
        line, meters = motis_geometry(value.get("polyline")), value.get("distance")
        if not line or type(meters) not in (int, float) or not math.isfinite(meters) or meters < 0:
            continue
        street = text(value.get("streetName"))
        exit_number = value.get("exit") if isinstance(value.get("exit"), str) and value.get("exit").isdigit() else None
        named = value.get("relativeDirection")
        if named in TURNS and named not in ("CONTINUE", "DEPART"):
            turn = TURNS[named]
        elif not steps:
            turn = "DEPART"
        else:
            coming, going = heading(previous, backwards=True), heading(line)
            turn = "CONTINUE" if coming is None or going is None else turn_between(coming, going)
        if steps and not exit_number and turn not in ("DEPART", "ROUNDABOUT") and (
                (turn == "CONTINUE" and street in (None, steps[-1]["street"])) or (street is None and meters < MOTIS_JOG_METERS)):
            steps[-1]["meters"] += meters
            if turn == "CONTINUE":
                previous = line
            continue
        steps.append({"turn": turn, "street": street, "at": line[0], "meters": meters, **({"exit": exit_number} if exit_number else {})})
        previous = line
    return steps


# gtfs.de names stops "<town> <stop>", so a stop named like its town reads "Wesseling Wesseling", and headsigns copy that (#136).
# Only whole words of three letters or more count: "L ü b b e c k e" is spaced out, not doubled.
DOUBLED_WORD = re.compile(r"(?<![^\s/])(\w[\w.-]{2,})\s+\1(?=[\s,/]|$)")


HEX_COLOUR = re.compile(r"#?([0-9a-fA-F]{6})")


def line_colour(value):
    """A line's colour as the timetable data carries it ("c00000"), as "#c00000"; anything that is no such colour is left out."""
    match = HEX_COLOUR.fullmatch(value.strip()) if isinstance(value, str) else None
    return "#" + match.group(1).lower() if match else None


# Which kind of train a RAIL leg is, so the app can colour a line without its own colour like its kind (#208). gtfs.de gives every
# train route_type 2 (MOTIS: REGIONAL_RAIL); data_release.py marks long-distance routes 102 (LONG_DISTANCE), none as S-Bahn.
# Names fill the gaps: an S-Bahn line is "S" and a number in every German network, and an IC in the regional feed is still an IC.
RAIL_SERVICES = {"HIGHSPEED_RAIL": "LONG_DISTANCE", "LONG_DISTANCE": "LONG_DISTANCE", "NIGHT_RAIL": "LONG_DISTANCE", "SUBURBAN": "SUBURBAN"}
SUBURBAN_LINE = re.compile(r"S ?\d+[A-Z]?")
LONG_DISTANCE_NAME = re.compile(r"(ICE|IC|ECE?|ECM|EN|NJ|RJX?|TGV|TGD|THA|FLX)( ?\d+)?|\d+N")


def rail_service(motis_mode, line, trip_name):
    """LONG_DISTANCE, SUBURBAN or REGIONAL for a train."""
    if motis_mode in RAIL_SERVICES:
        return RAIL_SERVICES[motis_mode]
    if line and SUBURBAN_LINE.fullmatch(line):
        return "SUBURBAN"
    if any(name and LONG_DISTANCE_NAME.fullmatch(name) for name in (line, trip_name)):
        return "LONG_DISTANCE"
    return "REGIONAL"


def stop_name(value):
    name = text(value)
    return DOUBLED_WORD.sub(r"\1", name) if name else name


def motis_stop(place):
    """Only real stops are named; the start and end coordinates of a walk are not."""
    if not isinstance(place, dict) or not text(place.get("stopId")):
        return None
    name = stop_name(place.get("name"))
    return {"name": name, "platform": motis_track(place.get("track")) or motis_track(place.get("scheduledTrack")), "id": text(place.get("stopId"))} if name else None


def motis_track(value):
    """gtfs.de names no platform for many bus stops as "-"."""
    track = text(value)
    return track if track and track.strip("-– ") else None


def motis_passed_stop(place, live):
    lat, lon = place.get("lat"), place.get("lon")
    if not all(type(x) in (int, float) and math.isfinite(x) for x in [lat, lon]):
        return None
    try:
        scheduled = instant(place.get("scheduledArrival") or place.get("scheduledDeparture"))
        actual = instant(place.get("arrival") or place.get("departure"))
    except RuntimeError:
        return None
    return {"name": stop_name(place.get("name")), "at": [lon, lat], "arrival": actual if live else scheduled, "live": live}


def motis_delay(actual, scheduled, live):
    return (instant(actual) - instant(scheduled)) // 1000 if live else None


def motis_leg(leg, local_dates):
    mode = MOTIS_MODES.get(leg.get("mode"))
    if not mode:
        raise RuntimeError("upstream")
    start, end = instant(leg.get("startTime")), instant(leg.get("endTime"))
    if end < start:
        raise RuntimeError("upstream")
    coordinates = motis_geometry(leg.get("legGeometry"))
    meters = leg.get("distance")
    if meters is None:
        meters = meters_along(coordinates)
    if type(meters) not in (int, float) or not math.isfinite(meters) or meters < 0:
        raise RuntimeError("upstream")
    walking = mode in ("WALK", "BICYCLE")
    live = leg.get("realTime") is True
    return {
        "mode": mode,
        "line": text(leg.get("routeShortName")),
        "lineName": text(leg.get("routeLongName")),
        "tripName": text(leg.get("tripShortName")),
        "headsign": stop_name(leg.get("headsign")),
        "from": motis_stop(leg.get("from")),
        "to": motis_stop(leg.get("to")),
        "departure": start,
        "arrival": end,
        "departureDelay": None if walking else motis_delay(leg["startTime"], leg.get("scheduledStartTime"), live),
        "arrivalDelay": None if walking else motis_delay(leg["endTime"], leg.get("scheduledEndTime"), live),
        "cancelled": leg.get("cancelled") is True,
        "meters": meters,
        "coordinates": coordinates,
        "steps": motis_steps(leg.get("steps")) if walking else [],
        "stops": [] if walking else list(filter(None, (motis_passed_stop(place, live) for place in leg.get("intermediateStops") or []
                                                       if isinstance(place, dict)))),
        # MOTIS trip ids carry their own service day; the app sends this date back with /trips, where it is not needed.
        **({} if walking else {"trip": text(leg.get("tripId")), "serviceDate": local_dates(start)}),
        # The operator's own line colours, where its timetable data has them; the app falls back to one colour per vehicle type.
        **({} if walking else {"color": line_colour(leg.get("routeColor")), "textColor": line_colour(leg.get("routeTextColor"))}),
        **({"service": rail_service(leg.get("mode"), text(leg.get("routeShortName")), text(leg.get("tripShortName")))} if mode == "RAIL" else {}),
        **({"rental": motis_rental(leg.get("rental"))} if leg.get("mode") == "RENTAL" else {}),
    }


# A transfer walk is drawn the way MOTIS routes it through OSM from the two stops' points, which gtfs.de sometimes puts in the wrong
# place: Bonn Hbf's underground Stadtbahn sits on the DB station's point at street level, so the way to the ZOB went 526 m along the
# tracks to the Kaiserplatz and back, 140 m apart as the crow flies and timed with the station's 2 minutes (#313). Stairs and
# underpasses make short walks inside a station up to eight times their straight line (recorded: 84 m for 11 m at Berlin Westkreuz),
# but never more than about 180 m longer; a way twice as long and over 200 m longer is a detour from a misplaced stop.
TRANSFER_DETOUR_FACTOR = 2.0
TRANSFER_DETOUR_METERS = 200.0


def motis_transfer_walk(raw, leg):
    """A transfer walk drawn as a clear detour is shown as the straight line between its two stops instead."""
    ends = [raw.get("from"), raw.get("to")]
    if not all(isinstance(end, dict) and all(type(end.get(key)) in (int, float) and math.isfinite(end[key]) for key in ("lat", "lon"))
               for end in ends):
        return leg
    straight = distance(*ends)
    if leg["meters"] <= max(straight * TRANSFER_DETOUR_FACTOR, straight + TRANSFER_DETOUR_METERS):
        return leg
    return leg | {"coordinates": [[end["lon"], end["lat"]] for end in ends], "meters": float(round(straight)), "steps": []}


def motis_connections(itineraries):
    local = lambda millis: datetime.fromtimestamp(millis / 1000, BERLIN).date().isoformat()
    connections = []
    for itinerary in itineraries:
        if not isinstance(itinerary, dict):
            raise RuntimeError("upstream")
        raw = [leg for leg in itinerary.get("legs") or [] if isinstance(leg, dict)]
        legs = [motis_leg(leg, local) for leg in raw]
        if not legs:
            raise RuntimeError("upstream")
        for index in range(1, len(legs) - 1):
            if legs[index]["mode"] == "WALK" and all(legs[side]["mode"] not in ("WALK", "BICYCLE") for side in (index - 1, index + 1)):
                legs[index] = motis_transfer_walk(raw[index], legs[index])
        transfers = itinerary.get("transfers")
        if type(transfers) is not int:
            transfers = max(0, sum(leg["mode"] not in ("WALK", "BICYCLE") for leg in legs) - 1)
        connections.append({"departure": instant(itinerary.get("startTime")), "arrival": instant(itinerary.get("endTime")),
                            "transfers": transfers, "cancelled": any(leg["cancelled"] for leg in legs), "legs": legs})
    return connections


def motis_fastest_cycling(direct):
    """The quickest way by bicycle alone from MOTIS' direct answer, as seconds and meters; None when it has none."""
    rides = []
    for itinerary in direct if isinstance(direct, list) else []:
        legs = itinerary.get("legs") if isinstance(itinerary, dict) else None
        if not legs or not all(isinstance(leg, dict) and leg.get("mode") == "BIKE" for leg in legs):
            continue
        try:
            seconds = (instant(itinerary.get("endTime")) - instant(itinerary.get("startTime"))) // 1000
        except RuntimeError:
            continue
        meters = sum(leg.get("distance") for leg in legs if type(leg.get("distance")) in (int, float) and math.isfinite(leg.get("distance")))
        if seconds > 0:
            rides.append({"seconds": seconds, "meters": round(meters)})
    return min(rides, key=lambda ride: ride["seconds"], default=None)


def motis_rental_ride(direct):
    """The quickest way with a rental bicycle alone from MOTIS' direct answer, as a connection; None when it has none. MOTIS also
    lists the way on foot there, which the connections on foot already cover."""
    rides = []
    for itinerary in direct if isinstance(direct, list) else []:
        legs = itinerary.get("legs") if isinstance(itinerary, dict) else None
        if not isinstance(legs, list) or not any(isinstance(leg, dict) and leg.get("mode") == "RENTAL" for leg in legs):
            continue
        try:
            rides += motis_connections([itinerary])
        except (RuntimeError, ValueError):
            continue
    return min(rides, key=lambda ride: ride["arrival"] - ride["departure"], default=None)


def worth_taking(connections, latest_arrival):
    """Leaves out a connection when another one leaves no earlier, arrives no later and changes no more often.
    Of the rest the three that arrive first (with latest_arrival: leave last), shown in the order they leave.
    MOTIS lists by departure, so its first three are often slow direct rides before the fast one."""
    def key(c):
        return c["departure"], c["arrival"], c["transfers"]
    kept = []
    for connection in connections:
        dominated = any(other["departure"] >= connection["departure"] and other["arrival"] <= connection["arrival"]
                        and other["transfers"] <= connection["transfers"] and key(other) != key(connection) for other in connections)
        if not dominated and all(key(c) != key(connection) for c in kept):
            kept.append(connection)
    kept.sort(key=lambda c: (-c["departure"], c["arrival"], c["transfers"]) if latest_arrival else (c["arrival"], -c["departure"], c["transfers"]))
    kept = sorted(kept[:3], key=lambda c: (c["departure"], c["arrival"]))
    for connection in kept:
        connection.pop("transfers", None)
    return kept


def manifest_service_days():
    timetable = active_manifest().get("timetable") or {}
    first, last = timetable.get("firstDay"), timetable.get("lastDay")
    return [first, last] if isinstance(first, str) and isinstance(last, str) and first <= last else None


def motis_window(answer):
    """The days of the loaded timetable from MOTIS' error; the window ends before its last instant, so midnight leaves that day out."""
    error = answer.get("error") if isinstance(answer, dict) else None
    window = MOTIS_WINDOW.search(error) if isinstance(error, str) else None
    if not window:
        return None
    last = date_type.fromisoformat(window[2])
    if window[3].strip("0:") == "":
        last -= timedelta(days=1)
    return [window[1], last.isoformat()]


MOTIS_RAIL_FEEDS = ("fv_", "rv_")
MOTIS_STATION_METERS = 250


def motis_place(location):
    """Where MOTIS starts or ends. A chosen station goes in as its nearest train stop: MOTIS ties the walk to a stop to a platform
    level, and where trams below and trains above share one stop (Bonn Hbf, #106) the station point never reaches the trains."""
    coordinate = f"{location['lat']},{location['lon']}"
    if location.get("stop"):
        return location["stop"]
    if not location.get("station"):
        return coordinate
    lat, lon = location["lat"], location["lon"]
    dlat = MOTIS_STATION_METERS / 110_574
    dlon = MOTIS_STATION_METERS / (111_320 * math.cos(math.radians(lat)))
    status, stops = motis("/api/v6/map/stops", {"min": f"{lat - dlat},{lon - dlon}", "max": f"{lat + dlat},{lon + dlon}"})
    if status != 200 or not isinstance(stops, list):
        return coordinate
    near = []
    for stop in stops:
        if not isinstance(stop, dict) or not isinstance(stop.get("stopId"), str) or not stop["stopId"].startswith(MOTIS_RAIL_FEEDS):
            continue
        if type(stop.get("lat")) not in (int, float) or type(stop.get("lon")) not in (int, float):
            continue
        meters = distance(location, stop)
        if meters <= MOTIS_STATION_METERS:
            near.append((meters, stop["stopId"]))
    return min(near)[1] if near else coordinate


def motis_transit(start, destination, date, time, latest_arrival, bicycle=None, regional=False):
    """Transit by MOTIS: the area and the timetable span come from the manifest, so they are judged before asking."""
    locations = {"start": start, "destination": destination}
    bounds = planning_bounds()
    outside = sorted(name for name, location in locations.items() if bounds and outside_area(location, bounds))
    if outside:
        area = planning_areas(active_manifest()).get("transit")
        raise NotPlannable({"error": "outside_area", "points": outside, **({"area": area} if area else {})})
    days = manifest_service_days()
    if days and not days[0] <= date <= days[1]:
        raise NotPlannable({"error": "outside_schedule", "serviceDays": days})
    # By bicycle the ride starts at the point itself: from a train stop MOTIS would plan without the bicycle.
    params = {"fromPlace": f"{start['lat']},{start['lon']}" if bicycle == "park" else motis_place(start), "toPlace": motis_place(destination), "time": motis_time(date, time),
              "arriveBy": "true" if latest_arrival else "false", "numItineraries": str(MOTIS_ITINERARIES), "detailedTransfers": "true",
              "detailedLegs": "true", "maxPreTransitTime": str(MOTIS_ACCESS_SECONDS), "maxPostTransitTime": str(MOTIS_ACCESS_SECONDS),
              "language": "de", **BICYCLE_ACCESS.get(bicycle, {}), **({"transitModes": REGIONAL_MODES} if regional else {})}
    live = realtime_available()

    def ask(mode, query=params):
        status, answer = motis("/api/v6/plan", query | {"realtimeMode": mode})
        loaded = motis_window(answer) if status == 400 else None
        if loaded:
            raise NotPlannable({"error": "outside_schedule", "serviceDays": days or loaded})
        if status in (400, 404) and start.get("stop") and query["fromPlace"] == start["stop"]:
            # A stop MOTIS does not know (a newer timetable since the connection was planned): from its point instead. MOTIS answers
            # an unknown stop id with 404 "Could not find timetable location" (#176).
            status, answer = motis("/api/v6/plan", query | {"realtimeMode": mode, "fromPlace": f"{start['lat']},{start['lon']}"})
        if status != 200 or not isinstance(answer, dict):
            raise RuntimeError("upstream")
        connections = motis_connections(answer.get("itineraries") or [])
        if query.get("directModes") == "RENTAL":
            return connections, motis_rental_ride(answer.get("direct"))
        cycling = motis_fastest_cycling(answer.get("direct")) if bicycle else None
        return connections, cycling

    def quicker(connections, cycling):
        """With the bicycle at hand, a connection that takes as long as cycling the whole way is not worth taking."""
        return connections if not cycling else [c for c in connections if c["arrival"] - c["departure"] < cycling["seconds"] * 1000]

    # A rental bicycle is only ever a suggestion beside the connections on foot, which already list the cancelled trips; asked with
    # rentals MOTIS takes seconds (#78), so it is asked only as it runs.
    if live and bicycle != "rental":
        # The running connections come from the timetable as it runs: only there do a delayed ride and the whole connection carry the
        # same times. Annotated, MOTIS plans by the timetable as planned, so a connection keeps its planned times while its rides are
        # late; that answer only shows which trips were cancelled, and those are listed between the running ones.
        with ThreadPoolExecutor(2) as pool:
            running, annotated = pool.submit(ask, "REALTIME"), pool.submit(ask, "REALTIME_ANNOTATION_ONLY")
            (running, cycling), (annotated, _) = running.result(), annotated.result()
        found = [c for c in running if not c["cancelled"]]
        connections = worth_taking(quicker(found, cycling), latest_arrival)
        cancelled = quicker([c for c in annotated if c["cancelled"]], cycling)
        if connections and cancelled:
            first, last = min(c["departure"] for c in connections), max(c["departure"] for c in connections)
            shown = [c for c in cancelled if first <= c["departure"] <= last]
            for connection in shown:
                connection.pop("transfers", None)
            connections = sorted(connections + shown, key=lambda c: (c["departure"], c["arrival"]))
    elif bicycle == "rental":
        found, ride = rental_connections(ask, params, "REALTIME" if live else "OFF", start, destination)
        if ride:
            # A rental bicycle and then a ride that take as long as the rental bicycle alone only add a wait and a stop or two (#269).
            found = [c for c in found if c["arrival"] - c["departure"] < ride["arrival"] - ride["departure"]] + [ride]
        connections, cycling = worth_taking(found, latest_arrival), None
    else:
        found, cycling = ask("REALTIME" if live else "OFF")
        connections = worth_taking(quicker(found, cycling), latest_arrival)
    if not connections:
        if found and cycling:
            raise NotPlannable({"error": "cycling_faster", "cycling": cycling})
        raise NotPlannable({"error": "no_connection"})
    return {"schedule": "realtime" if live else "planned", "connections": connections}


def rental_connections(ask, params, mode, start, destination):
    """MOTIS prepares the start's side and then the destination's, and with rentals each side takes seconds where a system is large
    (#196: nextbike Berlin 2 to 4 s a side). Between two points the bicycle is asked for at the start in one plan and at the
    destination in another, both at once, so the answer takes as long as the slower side instead of both. A connection with a
    rental bicycle at both ends is left out; on the routes measured (1.12.2026) it was at most a minute quicker than the best
    with one. A chosen station takes no rental bicycle anyway (MOTIS only rents from a point), so there one plan does it.
    Returns the connections and the quickest ride with the rental bicycle alone (#269), asked at once in a third plan."""
    at_points = params["fromPlace"] == f"{start['lat']},{start['lon']}" and params["toPlace"] == f"{destination['lat']},{destination['lon']}"
    if not at_points:
        return ask(mode)[0], None
    near = distance(start, destination) <= RENTAL_DIRECT_METERS
    with ThreadPoolExecutor(3) as pool:
        sides = [pool.submit(ask, mode, params | {"postTransitModes": "WALK"}), pool.submit(ask, mode, params | {"preTransitModes": "WALK"})]
        alone = pool.submit(ask, mode, params | RENTAL_DIRECT) if near else None
        found = [connection for side in sides for connection in side.result()[0]]
        return found, alone.result()[1] if alone else None


def motis_trip_status(trip, boarding, alighting):
    status, answer = motis("/api/v6/trip", {"tripId": trip})
    if status in (400, 404):
        return {"cancelled": False, "departureDelay": None, "arrivalDelay": None}
    if status != 200 or not isinstance(answer, dict):
        raise RuntimeError("upstream")
    legs = [leg for leg in answer.get("legs") or [] if isinstance(leg, dict) and leg.get("tripId") == trip] or \
        [leg for leg in answer.get("legs") or [] if isinstance(leg, dict)]
    places = {}
    for leg in legs:
        for place in [leg.get("from")] + list(leg.get("intermediateStops") or []) + [leg.get("to")]:
            if isinstance(place, dict) and text(place.get("stopId")):
                places.setdefault(place["stopId"], (place, leg.get("realTime") is True, leg.get("cancelled") is True))

    def shift(stop_id, kind):
        place, live, _ = places.get(stop_id, ({}, False, False))
        actual, scheduled = place.get(kind.lower()), place.get(f"scheduled{kind}")
        return motis_delay(actual, scheduled, live) if live and actual and scheduled else None

    chosen = [places[s] for s in (boarding, alighting) if s in places]
    return {"cancelled": any(cancelled or place.get("cancelled") is True for place, _, cancelled in chosen),
            "departureDelay": shift(boarding, "Departure"), "arrivalDelay": shift(alighting, "Arrival")}


def validated_query(value):
    if not isinstance(value, str):
        raise ValueError("query")
    text = value.strip()
    if not 2 <= len(text) <= 200 or any(ord(char) < 32 or ord(char) == 127 for char in text):
        raise ValueError("query")
    return text


# A phone number as OSM writes it: digits, a leading plus, spaces and the usual separators.
PHONE = re.compile(r"\+?[0-9][0-9 ()/.\-]{2,30}")
WHEELCHAIR = {"yes": "yes", "designated": "yes", "limited": "limited", "no": "no"}


def detail_text(extra, keys, limit):
    """The first of the keys with a usable value; OSM separates several values with ";", only the first is shown."""
    for key in keys:
        value = extra.get(key)
        if not isinstance(value, str):
            continue
        value = value.split(";")[0].strip() if key != "opening_hours" else value.strip()
        if value and len(value) <= limit and not any(ord(char) < 32 or ord(char) == 127 for char in value):
            return value
    return None


def place_details(extra):
    """Opening hours, phone, website and wheelchair access of a place, as far as OSM has them (#170); Photon keeps only the
    tags data_release.PLACE_DETAIL_TAGS names. Values are checked here, so the app gets nothing it would have to distrust."""
    if not isinstance(extra, dict):
        return {}
    details = {}
    hours = detail_text(extra, ("opening_hours",), 255)
    if hours:
        details["openingHours"] = hours
    phone = detail_text(extra, ("phone", "contact:phone"), 40)
    if phone and PHONE.fullmatch(phone):
        details["phone"] = phone
    website = detail_text(extra, ("website", "contact:website"), 255)
    if website and "://" not in website and re.match(r"(?i)www\.", website):
        website = "https://" + website
    if website:
        try:
            parts = urllib.parse.urlsplit(website)
            if parts.scheme.lower() in ("http", "https") and parts.hostname and not parts.username and " " not in website:
                details["website"] = website
        except ValueError:
            pass
    wheelchair = WHEELCHAIR.get(extra.get("wheelchair")) if isinstance(extra.get("wheelchair"), str) else None
    if wheelchair:
        details["wheelchair"] = wheelchair
    return details


def place(feature, labels=None):
    """With labels (category -> word), an unnamed place is called by its kind and its street goes to the locality."""
    properties = feature.get("properties") or {}
    street = " ".join(part for part in (properties.get("street"), properties.get("housenumber")) if part)
    label = (labels or {}).get(f"osm.{properties.get('osm_key')}.{properties.get('osm_value')}")
    name = properties.get("name") or label or street
    lon, lat = feature["geometry"]["coordinates"][:2]
    coordinates = point({"lat": float(lat), "lon": float(lon)})
    if not name:
        raise ValueError("name")
    near = properties.get("locality") or properties.get("district")
    town = properties.get("city")
    nameless = not properties.get("name") and label
    locality = ", ".join(dict.fromkeys(part for part in (street if nameless else None, near, town) if part and part != name)) or None
    details = place_details(properties.get("extra"))
    return {"name": name, "locality": locality, "category": properties.get("osm_key"), "type": properties.get("osm_value"), **coordinates,
            **({"details": details} if details else {})}


def distance(a, b):
    return math.hypot((a["lat"] - b["lat"]) * 110_574, (a["lon"] - b["lon"]) * 111_320 * math.cos(math.radians(a["lat"])))


def folded(text):
    """Lower case without accents or umlaut dots and with single spaces, so "Cafés", "cafes" and "CAFÉS" are one word."""
    decomposed = unicodedata.normalize("NFKD", text.casefold())
    return " ".join("".join(char for char in decomposed if not unicodedata.combining(char)).split())


def category_terms(path):
    """Search word -> Photon categories, and category -> its first word as the name of unnamed places, from the same list
    Photon loads as classification terms."""
    with open(path, encoding="utf-8") as stream:
        entries = json.load(stream)["classification_terms"]
    terms, labels = {}, {}
    for entry in entries:
        category = f"osm.{entry['key']}.{entry['value']}"
        labels.setdefault(category, entry["terms"][0])
        for term in entry["terms"]:
            terms.setdefault(folded(term), []).append(category)
    return terms, labels


CATEGORY_TERMS, CATEGORY_LABELS = category_terms(os.environ.get("SEARCH_TERMS", os.path.join(os.path.dirname(os.path.abspath(__file__)), "search_terms.json")))
# "Apotheke in der Nähe" asks for the same as "Apotheke"; "Cafés in Ehrenfeld" names the place to look around.
NEARBY = re.compile(r" (?:in der nahe|in meiner nahe|in der umgebung|hier|nahebei|near me|nearby)\Z")
# Only plain prepositions: "Café im Hof" or "Restaurant am Markt" are more likely names than "cafés in the town of Hof".
AROUND = re.compile(r"(.+?) (?:in|bei|nahe) (.+)")
# Places a category search may be centred on; streets and houses would pull in every shop on that street's name.
AROUND_LAYERS = ["city", "district", "locality"]


def category_request(text):
    """The categories and the place to look around (None: near the user) when the text names a kind of place, else None."""
    words = NEARBY.sub("", folded(text))
    if words in CATEGORY_TERMS:
        return CATEGORY_TERMS[words], None
    around = AROUND.fullmatch(words)
    if around and around.group(1) in CATEGORY_TERMS:
        return CATEGORY_TERMS[around.group(1)], around.group(2)
    return None


def photon_features(parameters):
    try:
        with urllib.request.urlopen(f"{SEARCH_URL}/api?{urllib.parse.urlencode(parameters, doseq=True)}", timeout=10) as response:
            return json.load(response).get("features") or []
    except urllib.error.HTTPError as error:
        error.close()
        raise RuntimeError("upstream") from None


def places_of(features, labels=None):
    places = []
    for feature in features:
        try:
            places.append(place(feature, labels))
        except (KeyError, TypeError, ValueError, IndexError):
            continue
    return places


def photon(parameters, labels=None):
    return places_of(photon_features(parameters), labels)


def distinct(places, metres):
    """One entry per name within the given distance: long streets and stops come in pieces, a shop as node and building."""
    kept = []
    for candidate in places:
        same = next((other for other in kept if other["name"] == candidate["name"] and distance(other, candidate) < metres), None)
        if same is None:
            kept.append(candidate)
        elif candidate.get("details") and not same.get("details"):
            # Opening hours are often on the shop's node while the building ranks first.
            same["details"] = candidate["details"]
    return kept


def rounded(near):
    # Rounded to about a kilometre: enough to rank nearby places first, not enough to locate anyone.
    return {"lat": round(near["lat"], 2), "lon": round(near["lon"], 2)}


def nearby(categories, center):
    """The closest places of these categories within about 3 km of the rounded centre, or within about 13 km when fewer
    than three are that close.

    Photon only gets the rounded centre; the order by distance to the exact one happens here."""
    approximate, places = rounded(center), []
    for reach in (0.03, 0.12):
        span = reach / math.cos(math.radians(approximate["lat"]))
        box = (approximate["lon"] - span, approximate["lat"] - reach, approximate["lon"] + span, approximate["lat"] + reach)
        found = photon({"include": ",".join(categories), **approximate, "zoom": 16, "location_bias_scale": 0, "limit": 40,
                        "lang": "de", "bbox": ",".join(f"{value:.4f}" for value in box)}, CATEGORY_LABELS)
        # The wider box holds everything the narrower one did, so its answer replaces the first.
        places = distinct(sorted(found, key=lambda hit: distance(center, hit)), 50)[:8] or places
        if len(places) >= 3:
            break
    return places


# Stops, platforms and their lifts carry the town in their name ("Oper Köln") without being the place that is meant.
STOP_PARTS = {("highway", "bus_stop"), ("highway", "platform"), ("highway", "elevator"), ("railway", "platform"), ("railway", "tram_stop"),
              ("railway", "subway_entrance"), ("railway", "stop"), ("public_transport", "platform"), ("public_transport", "stop_position")}
# Small words of town names that never start the town's own adjective ("Frankfurt am Main", "Bad Honnef").
TOWN_FILLERS = {"am", "an", "der", "im", "in", "bei", "ob", "vor", "bad", "st", "sankt"}


def words(text):
    return re.findall(r"\w+", folded(text))


def town_stems(town):
    """The beginnings that name a town inside a place's name: "Köln" for "Kölner Dom", "Aach" for "Aachener Dom", "Münch" for
    "Münchner Freiheit"."""
    stems = set()
    for word in words(town):
        if word in TOWN_FILLERS or len(word) < 3:
            continue
        stems.add(word[:-2] if word.endswith("en") and len(word) > 5 else word)
    return stems


def town_landmark(text, near, features, parameters):
    """The town's own place of that name for a single word, or None: in Köln "Dom" means the Kölner Dom and "Zoo" the Kölner Zoo.

    Photon ranks a place named exactly like the word (kiosk "Dom") far above "Kölner Dom", which then misses the list even with
    40 hits; with the town added it comes first (#180). The town is the one of the closest hit, so Photon learns nothing new
    about the user."""
    query = words(text)
    if len(query) != 1 or len(query[0]) < 3 or any(char.isdigit() for char in query[0]):
        return None
    towns = []
    for feature in features:
        try:
            town = feature["properties"].get("city")
            lon, lat = feature["geometry"]["coordinates"][:2]
            gap = distance(near, {"lat": float(lat), "lon": float(lon)})
        except (AttributeError, KeyError, TypeError, ValueError, IndexError):
            continue
        if isinstance(town, str) and town.strip() and gap <= 10_000:
            towns.append((gap, town.strip()))
    if not towns:
        return None
    town = min(towns)[1]
    stems = town_stems(town)
    if not stems or any(word.startswith(stem) for word in query for stem in stems):
        return None
    try:
        answer = photon_features({**parameters, "q": f"{text} {town}"})
    except (RuntimeError, OSError, ValueError):
        # The plain answer still stands; only the town's own place is missing from it.
        return None
    for feature in answer:
        properties = feature.get("properties") if isinstance(feature, dict) else None
        if not isinstance(properties, dict):
            continue
        if (properties.get("osm_key"), properties.get("osm_value")) in STOP_PARTS or properties.get("osm_key") == "public_transport":
            continue
        # Only Photon's best answer counts: further down come shops like "Motel One Köln-Neumarkt", not the town's Neumarkt.
        found = places_of([feature])
        if not found:
            return None
        name = words(found[0]["name"])
        named_for_town = any(word.startswith(stem) for word in name if word not in query for stem in stems)
        if set(query) <= set(name) and named_for_town and distance(near, found[0]) <= 30_000:
            return found[0]
        return None
    return None


def search(text, near=None):
    request = category_request(text)
    if request:
        categories, where = request
        if where:
            # The place's own coordinates are public; only the user's position is withheld beyond about a kilometre.
            found = photon({"q": where, "limit": 1, "lang": "de", "layer": AROUND_LAYERS, **({**rounded(near), "zoom": 12} if near else {})})
            center = found[0] if found else None
        else:
            center = near
        places = nearby(categories, center) if center else []
        if places:
            return places
    # "Hbf" is how stations are written on signs; the index only knows the full word.
    text = re.sub(r"(?i)\bhbf\b", "Hauptbahnhof", text)
    parameters = {"q": text, "limit": 12, "lang": "de"}
    if near:
        parameters |= {**rounded(near), "zoom": 14, "location_bias_scale": 0.1}
    features = photon_features(parameters)
    places = places_of(features)
    landmark = town_landmark(text, near, features, parameters) if near else None
    return distinct(([landmark] if landmark else []) + places, 500)[:8]


def place_at(name, near):
    """The search entry of a place tapped on the map: the same name within about 100 m of its symbol, or None.

    Only the public place's own position goes to Photon, never the user's."""
    reach = 0.001
    span = reach / math.cos(math.radians(near["lat"]))
    box = (near["lon"] - span, near["lat"] - reach, near["lon"] + span, near["lat"] + reach)
    found = photon({"q": name, "lat": round(near["lat"], 3), "lon": round(near["lon"], 3), "zoom": 18, "location_bias_scale": 0, "limit": 10,
                    "lang": "de", "bbox": ",".join(f"{value:.4f}" for value in box)})
    wanted = folded(name)
    matches = [hit for hit in found if folded(hit["name"]) == wanted and distance(hit, near) <= 120]
    if not matches:
        return None
    # A shop is often both a node and a building; the one with details and then the closer one is meant.
    best = min(matches, key=lambda hit: (not hit.get("details"), distance(hit, near)))
    details = next((hit["details"] for hit in matches if hit.get("details")), None)
    return {**best, **({"details": details} if details else {})}


def maintenance():
    """Set by data_release.py while services switch to another data release."""
    return os.path.exists(os.path.join(STATE_DIR, "maintenance"))


def maintenance_probe(token):
    """The switch's own probes carry the random token written into the maintenance flag; nobody else passes."""
    try:
        with open(os.path.join(STATE_DIR, "maintenance"), encoding="ascii") as stream:
            expected = stream.read().strip()
    except (OSError, ValueError):
        return False
    return bool(expected) and isinstance(token, str) and hmac.compare_digest(token, expected)


def data_status():
    """Only what the active release's manifest states; nothing is guessed when it is missing."""
    try:
        with open(os.path.join(RELEASE_DIR, "manifest.json"), encoding="utf-8") as stream:
            manifest = json.load(stream)
        timetable, osm, tiles = manifest.get("timetable") or {}, manifest.get("osm") or {}, manifest.get("tiles") or {}
        release = {
            "id": manifest.get("id"),
            "timetable": {key: timetable.get(key) for key in ("firstDay", "lastDay", "feedVersion")},
            "osmTimestamp": osm.get("replicationTimestamp"),
            "mapDate": tiles.get("osmDate"),
            "planningArea": manifest.get("planningArea"),
            **({"planningAreas": areas} if (areas := planning_areas(manifest)) else {}),
            "transitAttribution": timetable.get("attribution"),
            "regionalOnly": regional_only(manifest),
            **({"rental": {"attribution": text((manifest.get("rental") or {}).get("attribution"))}} if rental_available(manifest) else {}),
        }
    except (OSError, ValueError, AttributeError):
        release = None
    return {"maintenance": maintenance(), "release": release, "realtime": realtime_available()}


class RateLimiter:
    """Token buckets per sender, only in memory. Senders are kept as digests under a key that dies with the process."""

    def __init__(self, clock=time.monotonic):
        self.clock, self.key, self.lock = clock, secrets.token_bytes(32), threading.Lock()
        self.buckets, self.swept = {}, clock()

    def sender(self, address):
        ip = ipaddress.ip_address(address.strip())
        if ip.version == 6 and ip.ipv4_mapped:
            ip = ip.ipv4_mapped
        # One IPv6 subscriber usually holds a whole /64, so per-address buckets would not slow anyone down.
        network = ipaddress.ip_network(f"{ip}/64", strict=False) if ip.version == 6 else ip
        return hmac.new(self.key, str(network).encode(), hashlib.sha256).digest()[:16]

    def allow(self, kind, address):
        """None if allowed, otherwise the seconds after which the next request of this kind gets through."""
        capacity, rate = LIMITS[kind]
        now = self.clock()
        with self.lock:
            if now - self.swept > 60:
                self.buckets = {key: value for key, value in self.buckets.items() if now - value[1] <= FORGET_AFTER}
                self.swept = now
            key = (self.sender(address), kind)
            tokens, updated = self.buckets.get(key, (capacity, now))
            tokens = min(capacity, tokens + (now - updated) * rate)
            if tokens < 1:
                self.buckets[key] = (tokens, now)
                return math.ceil((1 - tokens) / rate)
            self.buckets[key] = (tokens - 1, now)
            return None


LIMITER = RateLimiter()
GEOIP = geoip.Table()


def rough_place(forwarded):
    """The city of the address the TLS proxy saw (#186), or None. Only that address is looked up, never one a client names,
    so the gateway is no lookup service for other addresses. Nothing about it is kept."""
    if not forwarded:
        return None
    found = GEOIP.lookup(forwarded.split(",")[-1])
    return {"lat": found[0], "lon": found[1]} if found else None


class Handler(BaseHTTPRequestHandler):
    # Seconds a connection may stay silent while the gateway reads a request or writes its answer (#321). Without it a
    # request that announces a body and never sends it holds its thread for good, and every connection gets one.
    timeout = 15

    # Never call the default HTTP access logger: request paths can contain viewed tile coordinates.
    def log_message(self, *_):
        pass

    def respond(self, status, body, content_type="application/json", encoding=None, headers=()):
        if not isinstance(body, bytes):
            body = json.dumps(body).encode()
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        if encoding:
            self.send_header("Content-Encoding", encoding)
        for name, value in headers:
            self.send_header(name, value)
        self.end_headers()
        try:
            self.wfile.write(body)
        except (BrokenPipeError, ConnectionResetError):
            pass

    def limited(self, kind):
        """Only the TLS proxy sets X-Forwarded-For; without it the request came from the server itself (loopback port)."""
        forwarded = self.headers.get("X-Forwarded-For")
        if not forwarded:
            return False
        try:
            wait = LIMITER.allow(kind, forwarded.split(",")[-1])
        except ValueError:
            wait = None
        if wait is None:
            return False
        self.respond(429, {"error": "rate_limited"}, headers=[("Retry-After", str(wait))])
        return True

    def do_GET(self):
        if self.path == "/health":
            self.respond(200, {"status": "up"})
            return
        if self.path == "/status":
            self.respond(200, data_status())
            return
        if self.path == "/locate":
            if not self.limited("locate"):
                self.respond(200, {"place": rough_place(self.headers.get("X-Forwarded-For"))})
            return
        match = TILE_PATH.fullmatch(self.path)
        if not match:
            self.respond(404, {"error": "not_found"})
            return
        z, x, y = map(int, match.groups())
        if z > 14 or x >= 2**z or y >= 2**z:
            self.respond(400, {"error": "invalid_tile"})
            return
        if self.limited("tiles"):
            return
        try:
            # World tiles reach several hundred KB; pass Martin's gzip through instead of inflating it for the client.
            gzip = "gzip" in (self.headers.get("Accept-Encoding") or "")
            upstream = urllib.request.Request(f"{TILES_URL}/{z}/{x}/{y}", headers={"Accept-Encoding": "gzip"} if gzip else {})
            with urllib.request.urlopen(upstream, timeout=10) as response:
                self.respond(response.status, response.read(), "application/x-protobuf", response.headers.get("Content-Encoding"))
        except urllib.error.HTTPError as error:
            self.respond(204 if error.code == 404 else 502, b"", "application/x-protobuf")
        except Exception:
            self.respond(502, {"error": "tiles_unavailable"})

    def json_body(self):
        size = int(self.headers.get("Content-Length", "0"))
        if not 0 < size <= 4096:
            raise ValueError("length")
        body = json.loads(self.rfile.read(size))
        if not isinstance(body, dict):
            raise ValueError("body")
        return body

    def do_POST(self):
        handler = {"/route": self.post_route, "/search": self.post_search, "/place": self.post_place, "/transit": self.post_transit,
                   "/trips": self.post_trips}.get(self.path)
        if not handler:
            self.respond(404, {"error": "not_found"})
            return
        if maintenance() and not maintenance_probe(self.headers.get("X-Maintenance-Probe")):
            self.respond(503, {"error": "maintenance"})
            return
        if self.limited(self.path.strip("/")):
            return
        try:
            body = self.json_body()
        except (ValueError, TypeError):
            self.respond(400, {"error": "invalid_request"})
            return
        handler(body)

    def post_route(self, body):
        try:
            start, destination = point(body.get("start")), point(body.get("destination"))
            mode = body.get("mode", "bicycle")
            if mode not in ROUTE_MODES:
                raise ValueError("mode")
        except (ValueError, TypeError):
            self.respond(400, {"error": "invalid_request"})
            return
        try:
            self.respond(200, route(start, destination, mode))
        except NotPlannable as reason:
            self.respond(422, reason.body)
        except Exception:
            self.respond(502, {"error": "routing_unavailable"})

    def post_transit(self, body):
        try:
            start, destination = transit_point(body.get("start")), transit_point(body.get("destination"))
            date, time = departure(body.get("date"), body.get("time"))
            latest_arrival = strict_bool(body.get("arriveBy", False), "arriveBy")
            bicycle = bicycle_access(body.get("bicycle"))
            regional = strict_bool(body.get("regionalOnly", False), "regionalOnly")
        except (ValueError, TypeError):
            self.respond(400, {"error": "invalid_request"})
            return
        try:
            self.respond(200, transit(start, destination, date, time, latest_arrival, bicycle, regional))
        except NotPlannable as reason:
            self.respond(422, reason.body)
        except Exception:
            self.respond(502, {"error": "routing_unavailable"})

    def post_trips(self, body):
        try:
            requests = trip_requests(body)
        except (ValueError, TypeError, AttributeError):
            self.respond(400, {"error": "invalid_request"})
            return
        try:
            self.respond(200, {"live": realtime_available(), "trips": [trip_status(*request) for request in requests]})
        except Exception:
            self.respond(502, {"error": "routing_unavailable"})

    def post_search(self, body):
        try:
            text = validated_query(body.get("query"))
            near = point(body["near"]) if body.get("near") is not None else None
        except ValueError:
            self.respond(400, {"error": "invalid_request"})
            return
        try:
            self.respond(200, {"places": search(text, near)})
        except Exception:
            self.respond(502, {"error": "search_unavailable"})


    def post_place(self, body):
        try:
            name = validated_query(body.get("name"))
            near = point(body.get("point"))
        except ValueError:
            self.respond(400, {"error": "invalid_request"})
            return
        try:
            self.respond(200, {"place": place_at(name, near)})
        except Exception:
            self.respond(502, {"error": "search_unavailable"})


class Server(ThreadingHTTPServer):
    def handle_error(self, request, client_address):
        """The default prints a traceback whose locals can hold request content; the client already got its answer."""


if __name__ == "__main__":
    Server((os.environ.get("BIND_HOST", "0.0.0.0"), int(os.environ.get("PORT", "8080"))), Handler).serve_forever()
