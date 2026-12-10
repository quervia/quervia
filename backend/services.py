"""The own services behind the gateway, one adapter each, all with the same rule: they give an answer, or raise
transit.Unavailable (GraphHopper also transit.NotPlannable for a route it understood but cannot find). Server gets them as one
Services bundle instead of global URLs, so tests hand in their own and a request can never reach the wrong service.
"""

import itertools
import json
import math
import os
import re
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from collections.abc import Callable, Mapping
from dataclasses import dataclass
from typing import Any, Literal, Self, TypeVar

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


def graphhopper_step(
    instruction: JSON, coordinates: list[list[float]], first: bool, car: bool = False, classes: list[str | None] | None = None
) -> JSON | None:
    """One manoeuvre in the shape the app reads. With the road class of each stretch (classes), a step onto a way without a
    name says what kind of way it is ("way", see way_kind)."""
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
    street = named(instruction.get("street_name"))
    way = way_kind(classes[interval[0]]) if classes and not street and interval[0] < len(classes) else None
    return {
        "turn": "DEPART" if first else (CAR_TURNS if car else GRAPHHOPPER_TURNS)[sign],
        "street": street,
        "at": coordinates[interval[0]],
        "meters": meters,
        **({"exit": str(exit_number)} if sign == 6 and type(exit_number) is int and exit_number > 0 else {}),
        **{key: value for key, value in signs.items() if value},
        **({"way": way} if way else {}),
    }


# What GraphHopper is asked to name per stretch of a route; see graphhopper_route.
CAR_DETAILS = ("road_class",)
BICYCLE_DETAILS = ("road_class", "car_access")
# The kinds of way an unnamed step leads onto, by road class; any other road class is a "road".
WAY_KINDS = {
    "cycleway": "cycleway",
    "path": "path",
    "footway": "path",
    "pedestrian": "path",
    "bridleway": "path",
    "steps": "path",
    "track": "track",
    "service": "service",
}
# Road classes of ways that are not roads; see add_ways.
BICYCLE_WAYS = {road_class for road_class, kind in WAY_KINDS.items() if kind in ("cycleway", "path", "track")}
# The share of a bicycle route GraphHopper may say nothing about for the split into ways for bicycles and roads.
UNKNOWN_SHARE = 0.2
T = TypeVar("T")

# A ring of [lon, lat], closed.
Area = list[list[float]]
# GraphHopper's road classes as its details name them; anything else is left out of the custom model's expression.
ROAD_CLASS = re.compile(r"[a-z_]+")
# Planning around a closure across Germany took up to 23 s (measured 7.12.2026); the route through the closure, with the
# closure named, is the better answer than none.
AVOID_TIMEOUT = 8.0


class GraphHopper:
    """The own GraphHopper with the Germany-wide graph for kind "bicycle" or "car"."""

    def __init__(self, url: str, kind: Literal["bicycle", "car"]) -> None:
        self.url, self.kind = url, kind

    def route(self, release: Release, start: Location, destination: Location, avoid: list[tuple[Area, str | None]] | None = None) -> JSON:
        """The route in the shape the app reads. release judges whether a point GraphHopper cannot place lies outside the graph.
        avoid: areas the route must not touch (closure_areas); such a route is planned without contraction hierarchies, over the
        car graph's landmarks, which takes seconds instead of milliseconds across Germany, so it is asked only when needed and
        given up after AVOID_TIMEOUT."""
        car = self.kind == "car"
        query = urllib.parse.urlencode(
            [
                ("point", f"{start['lat']},{start['lon']}"),
                ("point", f"{destination['lat']},{destination['lon']}"),
                ("profile", "car" if car else "bike"),
                ("locale", "de"),
                ("instructions", "true"),
                ("points_encoded", "false"),
                # By car which stretches are motorway: jams count only there, not on a road running alongside. By bicycle which
                # stretches are closed to cars, and what kind of way an unnamed step leads onto.
                *(("details", detail) for detail in (CAR_DETAILS if car else BICYCLE_DETAILS)),
            ]
        )
        request: str | urllib.request.Request = f"{self.url}/route?{query}"
        if avoid:
            # GraphHopper reads a POST from its body alone, where the points are [lon, lat].
            body = {
                "points": [[start["lon"], start["lat"]], [destination["lon"], destination["lat"]]],
                "profile": "car" if car else "bike",
                "locale": "de",
                "instructions": True,
                "points_encoded": False,
                "details": list(CAR_DETAILS if car else BICYCLE_DETAILS),
                "ch.disable": True,
                "custom_model": avoiding(avoid),
            }
            request = urllib.request.Request(
                f"{self.url}/route", data=json.dumps(body).encode(), headers={"Content-Type": "application/json"}
            )
        try:
            with urllib.request.urlopen(request, timeout=AVOID_TIMEOUT if avoid else 20) as response:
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
            return graphhopper_route(answer, car, heights=not car and bool((release.graph("bicycle") or {}).get("elevation")))
        except UNREADABLE as error:
            raise Unavailable(self.kind) from error


def avoiding(areas: list[tuple[Area, str | None]]) -> JSON:
    """GraphHopper's custom model that blocks the roads of the closed class touching one of the areas: a bridge or a side road
    crossing the closed stretch stays open, for it may be the way around. Raising a road's cost is all a request may do on top
    of the landmarks, and blocking is that."""
    ids = [f"closed{index}" for index in range(len(areas))]
    by_class: dict[str | None, list[str]] = {}
    for id, (_, road_class) in zip(ids, areas, strict=True):
        by_class.setdefault(road_class if road_class and ROAD_CLASS.fullmatch(road_class) else None, []).append(id)
    return {
        "areas": {
            "type": "FeatureCollection",
            "features": [
                {"type": "Feature", "id": id, "properties": {}, "geometry": {"type": "Polygon", "coordinates": [area]}}
                for id, (area, _) in zip(ids, areas, strict=True)
            ],
        },
        "priority": [
            {
                "if": f"({' || '.join(f'in_{id}' for id in members)})" + (f" && road_class == {road_class.upper()}" if road_class else ""),
                "multiply_by": "0",
            }
            for road_class, members in by_class.items()
        ],
    }


def graphhopper_route(answer: JSON, car: bool, heights: bool = False) -> JSON:
    """heights: whether the graph knows heights; GraphHopper says a route on one without climbs nothing (0 m)."""
    paths = answer.get("paths") or []
    if not paths:
        raise NotPlannable({"error": "no_route"})
    path = paths[0]
    coordinates = [coordinate(lon, lat) for lon, lat, *_ in path["points"]["coordinates"]]
    meters, seconds = path["distance"], path["time"] / 1000
    instructions = path.get("instructions") or []
    classes = road_classes(path.get("details"), len(coordinates) - 1)
    steps = list(
        filter(
            None,
            (
                graphhopper_step(value, coordinates, index == 0, car, None if car else classes)
                for index, value in enumerate(instructions)
                if isinstance(value, dict)
            ),
        )
    )
    if len(coordinates) < 2 or not all(type(x) in (int, float) and math.isfinite(x) and x >= 0 for x in [meters, seconds]):
        raise ValueError("route")
    route = {"coordinates": coordinates, "meters": meters, "seconds": seconds, "steps": steps}
    if car:
        route["classes"] = classes
        return route
    add_ways(route, classes, per_stretch(path.get("details"), "car_access", len(coordinates) - 1, bool))
    if heights:
        add_climb(route, path)
    return route


def add_climb(route: JSON, path: JSON) -> None:
    """Adds to a bicycle route the metres it climbs ("upMeters") and descends ("downMeters"), whole metres, when GraphHopper
    gives both."""
    up, down = (metres_of(path.get(key)) for key in ("ascend", "descend"))
    if up is not None and down is not None:
        route |= {"upMeters": round(up), "downMeters": round(down)}


def metres_of(value: object) -> float | None:
    """A finite, non-negative number of metres from GraphHopper, else None."""
    if isinstance(value, bool) or not isinstance(value, int | float):
        return None
    return float(value) if math.isfinite(value) and value >= 0 else None


def road_classes(details: object, stretches: int) -> list[str | None] | None:
    """Per stretch of the route, its road class from GraphHopper's road_class details, such as motorway or primary; None when
    it gave none."""
    return per_stretch(details, "road_class", stretches, str)


def per_stretch(details: object, name: str, stretches: int, kind: type[T]) -> list[T | None] | None:
    """Per stretch of the route, the value of one of GraphHopper's path details ([first point, last point, value] entries);
    None for a stretch it names nothing for, and None for all when it gave no such detail."""
    entries = details.get(name) if isinstance(details, dict) else None
    if not isinstance(entries, list):
        return None
    values: list[T | None] = [None] * stretches
    for entry in entries:
        if isinstance(entry, list) and len(entry) == 3 and all(type(x) is int for x in entry[:2]) and type(entry[2]) is kind:
            first, last = max(0, entry[0]), min(stretches, entry[1])
            values[first:last] = [entry[2]] * len(range(first, last))
    return values


def way_kind(road_class: str | None) -> str | None:
    """The kind of way a stretch is, as the app names an unnamed one: a cycleway, a path (also a footway, pedestrian zone,
    bridleway or steps where bicycles may go), a track, a service road or any other road; None when unknown."""
    return None if road_class is None else WAY_KINDS.get(road_class, "road")


def add_ways(route: JSON, classes: list[str | None] | None, car_access: list[bool | None] | None) -> None:
    """Adds to a bicycle route the metres on ways for bicycles ("bikeMeters") and on roads shared with cars ("roadMeters"),
    which add up to its length. A way for bicycles is a cycleway, path, footway, pedestrian zone, bridleway, steps or track
    that cars may not use. Roads closed to cars only in the direction ridden (one-way streets open to bicycles both ways) or
    only to through traffic still carry cars, so they count as roads, as does any stretch GraphHopper says nothing about.
    With more than a fifth of the route unknown the split is left out rather than promising too much."""
    lengths = [metres(a, b) for a, b in itertools.pairwise(route["coordinates"])]
    total = sum(lengths)
    if classes is None or car_access is None or total <= 0:
        return
    stretches = list(zip(lengths, classes, car_access, strict=True))
    known = sum(length for length, road_class, access in stretches if road_class is not None and access is not None)
    if known < (1 - UNKNOWN_SHARE) * total:
        return
    car_free = sum(length for length, road_class, access in stretches if access is False and road_class in BICYCLE_WAYS)
    bike = float(round(route["meters"] * car_free / total))
    route |= {"bikeMeters": bike, "roadMeters": round(route["meters"] - bike, 3)}


def motorway_stretches(classes: list[str | None] | None) -> list[bool] | None:
    """Per stretch, whether it is motorway; None when the classes are unknown."""
    return None if classes is None else [value == "motorway" for value in classes]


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
            places = passed(hits, index, jam["points"])
            if places is None:
                continue
            tail_offset, head_offset = jam["offsets"]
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


def passed(hits: dict[tuple[int, int], list[tuple[float, float]]], index: int, points: list[Any]) -> list[float] | None:
    """Metres along the route where it passes each of a jam's or closure's points, in their order; None when it does not pass
    them all in order, or strays between the first and the last (JAM_STRETCH)."""
    places: list[float] = []
    for number in range(len(points)):
        after = places[-1] if places else -1.0
        ahead = [hit for hit in hits.get((index, number), []) if hit[1] > after]
        if not ahead:
            return None
        places.append(min(ahead)[1])
    if len(places) < 2 or places[-1] - places[0] > meters_along(points) * JAM_STRETCH + JAM_DETOUR:
        return None
    return places


def incidents_on_route(coordinates: list[list[float]], incidents: list[Any], cells: JamCells, motorway: list[bool] | None) -> list[JSON]:
    """Closures or notices (roadworks, accidents) the route drives through in their direction, in order along it, matched like
    jams_on_route: id, from and to in metres along the route, road, kind and the publication's own text."""
    if not incidents:
        return []
    # A motorway incident must lie on the route's motorway, not on a road alongside; one on another road anywhere.
    on_motorway = stretch_hits(coordinates, incidents, cells, motorway)
    anywhere = stretch_hits(coordinates, incidents, cells, None) if motorway is not None else on_motorway
    total = sum(metres(a, b) for a, b in itertools.pairwise(coordinates))
    found = []
    for index, incident in enumerate(incidents):
        try:
            hits = on_motorway if motorway_road(incident["road"]) else anywhere
            places = passed(hits, index, incident["points"])
            if places is None:
                continue
            start_offset, end_offset = incident["offsets"]
            start, end = max(0.0, places[0] + start_offset), min(total, max(0.0, places[-1] - end_offset))
            # A stretch so short its offsets overlap is still on the route, at its first point.
            end = max(start, end)
            found.append(
                {
                    "id": incident["id"],
                    "from": round(start),
                    "to": round(end),
                    "road": incident["road"],
                    "kind": incident["kind"],
                    "text": incident["text"],
                }
            )
        except UNREADABLE:
            continue
    return sorted(found, key=lambda incident: incident["from"])


def motorway_road(road: object) -> bool:
    return isinstance(road, str) and road.startswith("A")


# Width either side of the closed carriageway that its area covers: the carriageway of the other direction lies 15 m and more
# away, and it stays open.
CLOSED_HALF_WIDTH = 4.0
# The first and last metres of a closure stay out of its area: junction ramps leave and join there, and a closure's ends are
# placed to a few tens of metres.
CLOSED_MARGIN = 60.0


def closure_areas(
    coordinates: list[list[float]], closures: list[JSON], classes: list[str | None] | None = None
) -> list[tuple[Area, str | None]]:
    """A narrow rectangle around each stretch of the route inside a closure (from incidents_on_route), so that only the closed
    carriageway is blocked and not the other direction or the junctions at its ends. A closure shorter than both margins keeps
    its middle stretch. classes: the road class of each stretch, which the area then blocks alone."""
    areas: list[tuple[Area, str | None]] = []
    along = 0.0
    spans = []
    for closure in closures:
        start, end = closure["from"], closure["to"]
        margin = min(CLOSED_MARGIN, (end - start) / 3)
        spans.append((start + margin, end - margin))
    for index, (a, b) in enumerate(itertools.pairwise(coordinates)):
        length = metres(a, b)
        if length > 0 and any(start < along + length and along < end for start, end in spans):
            areas.append((rectangle(a, b), classes[index] if classes and index < len(classes) else None))
        along += length
    return areas


def rectangle(a: list[float], b: list[float]) -> Area:
    """The ring CLOSED_HALF_WIDTH either side of the stretch from a to b."""
    scale = math.cos(math.radians((a[1] + b[1]) / 2))
    x, y = (b[0] - a[0]) * scale, b[1] - a[1]
    norm = math.hypot(x, y)
    width = math.degrees(CLOSED_HALF_WIDTH / EARTH_RADIUS) / norm
    across = [-y * width / scale, x * width]
    corners = [[a[0] + across[0], a[1] + across[1]], [b[0] + across[0], b[1] + across[1]]]
    corners += [[b[0] - across[0], b[1] - across[1]], [a[0] - across[0], a[1] - across[1]]]
    return [*corners, corners[0]]


def metres(a: list[float], b: list[float]) -> float:
    """Distance between two [lon, lat], flat over the short stretch between them."""
    scale = math.cos(math.radians((a[1] + b[1]) / 2))
    return math.radians(math.hypot((b[0] - a[0]) * scale, b[1] - a[1])) * EARTH_RADIUS


class Feed:
    """A file traffic.py writes, with lists of lines of points under keys; nothing while the file is missing, unreadable or
    older than JAM_STALE_AFTER. The file is read again only when it changed, and each list keeps its grid of points."""

    def __init__(self, path: str, keys: tuple[str, ...], clock: Callable[[], float] = time.time) -> None:
        self.path, self.keys, self.clock = path, keys, clock
        self.lock = threading.Lock()
        self.loaded: tuple[int, Any, dict[str, JamCells]] | None = None

    def lists(self) -> dict[str, tuple[list[Any], JamCells]] | None:
        try:
            changed = os.stat(self.path).st_mtime_ns
            with self.lock:
                if not self.loaded or self.loaded[0] != changed:
                    with open(self.path, "rb") as file:
                        value = json.load(file)
                    self.loaded = (changed, value, {key: jam_cells(value[key]) for key in self.keys})
                _, value, cells = self.loaded
            fetched = value["fetched"]
            if type(fetched) not in (int, float) or self.clock() - fetched > JAM_STALE_AFTER:
                return None
            if not all(isinstance(value[key], list) for key in self.keys):
                return None
            return {key: (value[key], cells[key]) for key in self.keys}
        except (OSError, *UNREADABLE):
            return None


class Traffic(Feed):
    """The motorway jams of Die Autobahn GmbH."""

    def __init__(self, path: str, clock: Callable[[], float] = time.time) -> None:
        super().__init__(path, ("jams",), clock)

    def on(self, route: JSON, motorway: list[bool] | None = None) -> JSON | None:
        """The jams on a car route and their delay together; None when nothing is known about the jams right now. A broken
        file costs the jams, never the route."""
        known = self.lists()
        if known is None:
            return None
        try:
            found = jams_on_route(route["coordinates"], *known["jams"], motorway=motorway)
        except (ArithmeticError, *UNREADABLE):
            return None
        return {"delay": sum(jam["delay"] for jam in found), "jams": found}


class Incidents(Feed):
    """The closures and the roadworks and accidents of the traffic information centre NRW."""

    def __init__(self, path: str, clock: Callable[[], float] = time.time) -> None:
        super().__init__(path, ("closures", "notices"), clock)

    def on(self, route: JSON, motorway: list[bool] | None = None) -> dict[str, list[JSON]] | None:
        """The closures and notices on a car route; None when nothing is known about them right now."""
        known = self.lists()
        if known is None:
            return None
        try:
            return {key: incidents_on_route(route["coordinates"], *known[key], motorway) for key in self.keys}
        except (ArithmeticError, *UNREADABLE):
            return None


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
    incidents: Incidents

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
            Incidents(url("INCIDENTS_FILE", "/traffic/nrw.json")),
        )
