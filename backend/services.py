"""The own services behind the gateway, one adapter each, all with the same rule: they give an answer, or raise
transit.Unavailable (GraphHopper also transit.NotPlannable for a route it understood but cannot find). Server gets them as one
Services bundle instead of global URLs, so tests hand in their own and a request can never reach the wrong service.
"""

import itertools
import json
import math
import os
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from collections.abc import Callable, Mapping
from dataclasses import dataclass
from typing import Any, Literal, Self

from motis import MotisRouter, meters_along
from release import JSON, Location, Release
from transit import NotPlannable, Unavailable

# Errors reading a service's answer; the client only learns that the service failed.
UNREADABLE = (RuntimeError, ValueError, TypeError, KeyError, AttributeError, IndexError)


def coordinate(lon: Any, lat: Any) -> list[float]:
    if not all(type(value) in (int, float) and math.isfinite(value) for value in (lat, lon)) or not (
        -90 <= lat <= 90 and -180 <= lon <= 180
    ):
        raise ValueError("coordinate")
    return [lon, lat]


class Photon:
    """The own Photon: places and addresses."""

    def __init__(self, url: str) -> None:
        self.url = url

    def features(self, parameters: dict[str, Any]) -> list[JSON]:
        """Photon's GeoJSON features for these query parameters."""
        try:
            with urllib.request.urlopen(f"{self.url}/api?{urllib.parse.urlencode(parameters, doseq=True)}", timeout=10) as response:
                return json.load(response).get("features") or []
        except urllib.error.HTTPError as error:
            error.close()
            raise Unavailable("search") from None
        except (OSError, *UNREADABLE) as error:
            raise Unavailable("search") from error


# GraphHopper's instruction signs; leaving a roundabout is part of its USE_ROUNDABOUT instruction, arrival and via points are no turn.
GRAPHHOPPER_TURNS = {
    -98: "UTURN",
    -8: "UTURN",
    -7: "SLIGHT_LEFT",
    -3: "SHARP_LEFT",
    -2: "LEFT",
    -1: "SLIGHT_LEFT",
    0: "CONTINUE",
    1: "SLIGHT_RIGHT",
    2: "RIGHT",
    3: "SHARP_RIGHT",
    6: "ROUNDABOUT",
    7: "SLIGHT_RIGHT",
    8: "UTURN",
}
GRAPHHOPPER_POINTS = {0: "start", 1: "destination"}
# By car "keep left/right" at forks and motorway exits is its own manoeuvre; for bicycles it stays a slight turn.
CAR_TURNS = {**GRAPHHOPPER_TURNS, -7: "KEEP_LEFT", 7: "KEEP_RIGHT"}
# Signposting by car: the road number, the destinations on the sign, their road number and the motorway junction's name.
CAR_SIGNS = {"street_ref": "ref", "street_destination": "towards", "street_destination_ref": "towardsRef", "motorway_junction": "junction"}


def graphhopper_not_plannable(answer: object, locations: dict[str, Location], release: Release, kind: str = "bicycle") -> JSON:
    """A point is outside only when GraphHopper says so, or cannot place it and it lies beyond the extract."""
    outside: set[str] = set()
    hints = answer.get("hints") if isinstance(answer, dict) else None
    for hint in hints if isinstance(hints, list) else []:
        if not isinstance(hint, dict) or hint.get("point_index") not in GRAPHHOPPER_POINTS:
            continue
        name, details = GRAPHHOPPER_POINTS[hint["point_index"]], str(hint.get("details", ""))
        if details.endswith("PointOutOfBoundsException") or (
            details.endswith("PointNotFoundException") and release.beyond(kind, locations[name])
        ):
            outside.add(name)
    return release.outside(kind, outside) if outside else {"error": "no_route"}


def named(value: object) -> str | None:
    return value.strip() if isinstance(value, str) and value.strip() else None


def graphhopper_step(instruction: JSON, coordinates: list[list[float]], first: bool, car: bool = False) -> JSON | None:
    sign, interval = instruction.get("sign"), instruction.get("interval")
    meters: Any = instruction.get("distance")
    if (
        sign not in GRAPHHOPPER_TURNS
        or not isinstance(interval, list)
        or not interval
        or type(interval[0]) is not int
        or not 0 <= interval[0] < len(coordinates)
    ):
        return None
    if type(meters) not in (int, float) or not math.isfinite(meters) or meters < 0:
        return None
    exit_number = instruction.get("exit_number")
    signs = {key: named(instruction.get(field)) for field, key in CAR_SIGNS.items()} if car else {}
    return {
        "turn": "DEPART" if first else (CAR_TURNS if car else GRAPHHOPPER_TURNS)[sign],
        "street": named(instruction.get("street_name")),
        "at": coordinates[interval[0]],
        "meters": meters,
        **({"exit": str(exit_number)} if sign == 6 and type(exit_number) is int and exit_number > 0 else {}),
        **{key: value for key, value in signs.items() if value},
    }


class GraphHopper:
    """The own GraphHopper with the Germany-wide graph for kind "bicycle" or "car"."""

    def __init__(self, url: str, kind: Literal["bicycle", "car"]) -> None:
        self.url, self.kind = url, kind

    def route(self, release: Release, start: Location, destination: Location) -> JSON:
        """The route in the shape the app reads. release judges whether a point GraphHopper cannot place lies outside the graph."""
        car = self.kind == "car"
        query = urllib.parse.urlencode(
            [
                ("point", f"{start['lat']},{start['lon']}"),
                ("point", f"{destination['lat']},{destination['lon']}"),
                ("profile", "car" if car else "bike"),
                ("locale", "de"),
                ("instructions", "true"),
                ("points_encoded", "false"),
                # Which stretches are motorway: jams count only there, not on a road running alongside.
                *([("details", "road_class")] if car else []),
            ]
        )
        try:
            with urllib.request.urlopen(f"{self.url}/route?{query}", timeout=20) as response:
                answer = json.load(response)
        except urllib.error.HTTPError as error:
            with error:
                if error.code != 400:
                    raise Unavailable(self.kind) from None
                try:
                    answer = json.load(error)
                except ValueError:
                    raise Unavailable(self.kind) from None
            raise NotPlannable(
                graphhopper_not_plannable(answer, {"start": start, "destination": destination}, release, self.kind)
            ) from None
        except (OSError, ValueError) as error:
            raise Unavailable(self.kind) from error
        try:
            return graphhopper_route(answer, car)
        except UNREADABLE as error:
            raise Unavailable(self.kind) from error


def graphhopper_route(answer: JSON, car: bool) -> JSON:
    paths = answer.get("paths") or []
    if not paths:
        raise NotPlannable({"error": "no_route"})
    path = paths[0]
    coordinates = [coordinate(lon, lat) for lon, lat, *_ in path["points"]["coordinates"]]
    meters, seconds = path["distance"], path["time"] / 1000
    instructions = path.get("instructions") or []
    steps = list(
        filter(
            None,
            (graphhopper_step(value, coordinates, index == 0, car) for index, value in enumerate(instructions) if isinstance(value, dict)),
        )
    )
    if len(coordinates) < 2 or not all(type(x) in (int, float) and math.isfinite(x) and x >= 0 for x in [meters, seconds]):
        raise ValueError("route")
    route = {"coordinates": coordinates, "meters": meters, "seconds": seconds, "steps": steps}
    if car:
        route["motorway"] = motorway_stretches(path.get("details"), len(coordinates) - 1)
    return route


def motorway_stretches(details: object, stretches: int) -> list[bool] | None:
    """Per stretch of the route, whether it is motorway, from GraphHopper's road_class details; None when it gave none."""
    classes = details.get("road_class") if isinstance(details, dict) else None
    if not isinstance(classes, list):
        return None
    motorway = [False] * stretches
    for entry in classes:
        if isinstance(entry, list) and len(entry) == 3 and entry[2] == "motorway" and all(type(x) is int for x in entry[:2]):
            motorway[max(0, entry[0]) : min(stretches, entry[1])] = [True] * len(range(max(0, entry[0]), min(stretches, entry[1])))
    return motorway


class Realtime:
    """The own realtime service: whether its delays and cancellations are fresh. It is asked at most every keep seconds, not
    for every request; a service that does not answer counts as not fresh."""

    def __init__(self, url: str, keep: float = 10.0, clock: Callable[[], float] = time.monotonic) -> None:
        self.url, self.keep, self.clock = url, keep, clock
        self.lock = threading.Lock()
        self.known: tuple[float, bool] | None = None

    def fresh(self) -> bool:
        with self.lock:
            if self.known and self.clock() - self.known[0] < self.keep:
                return self.known[1]
        status = self.get("/status")
        fresh = isinstance(status, dict) and status.get("fresh") is True
        with self.lock:
            self.known = (self.clock(), fresh)
        return fresh

    def platforms(self, trips: list[str]) -> Mapping[str, Any]:
        """The platforms DELFI's SIRI deliveries name for these trips (realtime.Snapshots.platforms); none while realtime is not
        fresh (the service then has none) or the service does not answer, since a missing platform is no reason to fail a plan."""
        value = self.get("/platforms?" + urllib.parse.urlencode([("trip", trip) for trip in trips])) if self.fresh() else None
        return value if isinstance(value, dict) else {}

    def get(self, path: str) -> Any:
        """The service's JSON answer, None when it gives none."""
        try:
            with urllib.request.urlopen(f"{self.url}{path}", timeout=2) as response:
                return json.load(response)
        except Exception:
            return None


# A jam's location codes lie on the motorway's axis or at the junction; the route counts as driving through the jam when every
# one of them lies this close to it, in order along it.
JAM_NEAR = 250.0
# ... and when the route between the first and the last is no longer than this share of the straight line plus JAM_DETOUR:
# a route that meets the motorway twice without following it between does not drive through the jam.
JAM_STRETCH = 1.5
JAM_DETOUR = 1000.0
# Older jams are not shown: the fetcher writes a new file every minute while the Mobilithek answers.
JAM_STALE_AFTER = 300.0
# Grid of the jams' points, in degrees: a cell is wider than JAM_NEAR even in the far north, so a stretch of the route only
# needs the points in the cells it touches and their neighbours.
JAM_CELL = 0.01
EARTH_RADIUS = 6_371_000.0

Cell = tuple[int, int]
# The jams' points by cell: (jam, point) indices.
JamCells = dict[Cell, list[tuple[int, int]]]


def cell(lon: float, lat: float) -> Cell:
    return math.floor(lon / JAM_CELL), math.floor(lat / JAM_CELL)


def jam_cells(jams: list[Any]) -> JamCells:
    cells: JamCells = {}
    for index, jam in enumerate(jams):
        try:
            for number, (lon, lat) in enumerate(jam["points"]):
                cells.setdefault(cell(lon, lat), []).append((index, number))
        except (ArithmeticError, *UNREADABLE):
            continue
    return cells


def stretch_hits(
    coordinates: list[list[float]], jams: list[Any], cells: JamCells, motorway: list[bool] | None
) -> dict[tuple[int, int], list[tuple[float, float]]]:
    """For each jam point, (distance, metres along the route) of every motorway stretch of the route (every stretch without
    motorway) that passes within JAM_NEAR. Lengths along the route are flat per stretch, which is what the app measures too,
    give or take a metre per kilometre."""
    hits: dict[tuple[int, int], list[tuple[float, float]]] = {}
    along = 0.0
    for index, (a, b) in enumerate(itertools.pairwise(coordinates)):
        scale = math.cos(math.radians((a[1] + b[1]) / 2)) * math.pi / 180 * EARTH_RADIUS
        lat_scale = math.pi / 180 * EARTH_RADIUS
        length = math.hypot((b[0] - a[0]) * scale, (b[1] - a[1]) * lat_scale)
        (x1, y1), (x2, y2) = cell(min(a[0], b[0]), min(a[1], b[1])), cell(max(a[0], b[0]), max(a[1], b[1]))
        on_motorway = motorway is None or (index < len(motorway) and motorway[index])
        near = (
            [found for x in range(x1 - 1, x2 + 2) for y in range(y1 - 1, y2 + 2) for found in cells.get((x, y), ())] if on_motorway else []
        )
        for key in near:
            place = jams[key[0]]["points"][key[1]]
            ax, ay = (a[0] - place[0]) * scale, (a[1] - place[1]) * lat_scale
            dx, dy = (b[0] - a[0]) * scale, (b[1] - a[1]) * lat_scale
            t = 0.0 if length == 0 else min(1.0, max(0.0, -(ax * dx + ay * dy) / (length * length)))
            distance = math.hypot(ax + t * dx, ay + t * dy)
            if distance <= JAM_NEAR:
                hits.setdefault(key, []).append((distance, along + t * length))
        along += length
    return hits


def jams_on_route(
    coordinates: list[list[float]], jams: list[Any], cells: JamCells | None = None, motorway: list[bool] | None = None
) -> list[JSON]:
    """The jams the route drives through in their direction, in order along it: from and to in metres along the route, the
    delay in seconds, the road and the kind. The opposite carriageway is left out because its points come in reverse order,
    a road alongside because it is no motorway (motorway: per stretch, from motorway_stretches). A route that drives through
    only part of a jam (starting, joining or leaving inside it) does not get it. cells: jam_cells(jams), when the caller keeps it."""
    if not jams:
        return []
    hits = stretch_hits(coordinates, jams, jam_cells(jams) if cells is None else cells, motorway)
    total = sum(metres(a, b) for a, b in itertools.pairwise(coordinates))
    found = []
    for index, jam in enumerate(jams):
        try:
            points, (tail_offset, head_offset) = jam["points"], jam["offsets"]
            places: list[float] = []
            for number in range(len(points)):
                after = places[-1] if places else -1.0
                ahead = [hit for hit in hits.get((index, number), []) if hit[1] > after]
                if not ahead:
                    break
                places.append(min(ahead)[1])
            if len(places) != len(points) or len(places) < 2 or places[-1] - places[0] > meters_along(points) * JAM_STRETCH + JAM_DETOUR:
                continue
            head = min(total, max(0.0, places[-1] - head_offset))
            tail = max(0.0, places[0] + tail_offset)
            if jam["length"]:
                # The queue length is the newer measure; the location codes only say between which junctions it lies.
                tail = max(tail, head - jam["length"])
            if tail >= head or type(jam["delay"]) is not int or jam["delay"] < 0:
                continue
            found.append({"from": round(tail), "to": round(head), "delay": jam["delay"], "road": jam["road"], "kind": jam["kind"]})
        except UNREADABLE:
            continue
    return sorted(found, key=lambda jam: jam["from"])


def metres(a: list[float], b: list[float]) -> float:
    """Distance between two [lon, lat], flat over the short stretch between them."""
    scale = math.cos(math.radians((a[1] + b[1]) / 2))
    return math.radians(math.hypot((b[0] - a[0]) * scale, b[1] - a[1])) * EARTH_RADIUS


class Traffic:
    """The motorway jams traffic.py writes; none while its file is missing, unreadable or older than JAM_STALE_AFTER."""

    def __init__(self, path: str, clock: Callable[[], float] = time.time) -> None:
        self.path, self.clock = path, clock
        self.lock = threading.Lock()
        self.loaded: tuple[int, Any, JamCells] | None = None

    def jams(self) -> tuple[list[Any], JamCells] | None:
        try:
            changed = os.stat(self.path).st_mtime_ns
            with self.lock:
                if not self.loaded or self.loaded[0] != changed:
                    with open(self.path, "rb") as file:
                        value = json.load(file)
                    self.loaded = (changed, value, jam_cells(value["jams"]))
                _, value, cells = self.loaded
            fetched = value["fetched"]
            if type(fetched) not in (int, float) or self.clock() - fetched > JAM_STALE_AFTER or not isinstance(value["jams"], list):
                return None
            return value["jams"], cells
        except (OSError, *UNREADABLE):
            return None

    def on(self, route: JSON, motorway: list[bool] | None = None) -> JSON | None:
        """The jams on a car route and their delay together; None when nothing is known about the jams right now. A broken
        file costs the jams, never the route."""
        known = self.jams()
        if known is None:
            return None
        try:
            found = jams_on_route(route["coordinates"], *known, motorway=motorway)
        except (ArithmeticError, *UNREADABLE):
            return None
        return {"delay": sum(jam["delay"] for jam in found), "jams": found}


class Tiles:
    """The own tile server (Martin) with the world map."""

    def __init__(self, url: str) -> None:
        self.url = url

    def tile(self, z: int, x: int, y: int, gzip: bool) -> tuple[int, bytes, str | None]:
        """Status, body and content encoding of one vector tile; with gzip Martin's compression is passed through. A tile the map
        does not have is empty (204)."""
        upstream = urllib.request.Request(f"{self.url}/{z}/{x}/{y}", headers={"Accept-Encoding": "gzip"} if gzip else {})
        try:
            with urllib.request.urlopen(upstream, timeout=10) as response:
                return response.status, response.read(), response.headers.get("Content-Encoding")
        except urllib.error.HTTPError as error:
            error.close()
            return 204 if error.code == 404 else 502, b"", None
        except OSError as error:
            raise Unavailable("tiles") from error


@dataclass
class Services:
    search: Photon
    bicycle: GraphHopper
    car: GraphHopper
    transit: MotisRouter
    realtime: Realtime
    tiles: Tiles
    traffic: Traffic

    @classmethod
    def of(cls, environment: Mapping[str, str] = os.environ) -> Self:
        """The services of the Compose stack, each under its own name in the internal network unless the environment says else."""

        def url(name: str, default: str) -> str:
            return environment.get(name, default)

        return cls(
            Photon(url("SEARCH_URL", "http://search:2322")),
            GraphHopper(url("BICYCLE_URL", "http://bicycle:8989"), "bicycle"),
            GraphHopper(url("CAR_URL", "http://car:8989"), "car"),
            MotisRouter(url("MOTIS_URL", "http://transit:8080")),
            Realtime(url("REALTIME_URL", "http://realtime:8080")),
            Tiles(url("TILES_URL", "http://tiles:3000/world")),
            Traffic(url("TRAFFIC_FILE", "/traffic/current.json")),
        )
