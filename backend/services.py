"""The own services behind the gateway, one adapter each, all with the same rule: they give an answer, or raise
transit.Unavailable (GraphHopper also transit.NotPlannable for a route it understood but cannot find). Server gets them as one
Services bundle instead of global URLs, so tests hand in their own and a request can never reach the wrong service.
"""

import bisect
import http.client
import itertools
import json
import math
import os
import re
import threading
import time
import urllib.parse
from collections.abc import Callable, Mapping
from dataclasses import dataclass
from typing import Any, Literal, Self, TypeVar

from motis import MIN_COS_LAT, HttpPool, MotisRouter, finite_non_negative, meters_along, valid_coordinate
from release import JSON, Location, Release
from transit import NotPlannable, Unavailable

# Errors reading a service's answer; the client only learns that the service failed.
UNREADABLE = (RuntimeError, ValueError, TypeError, KeyError, AttributeError, IndexError, OverflowError)


def coordinate(lon: Any, lat: Any) -> list[float]:
    if not valid_coordinate(lat, lon):
        raise ValueError("coordinate")
    return [lon, lat]


class Photon:
    """The own Photon: places and addresses."""

    def __init__(self, url: str) -> None:
        self.url = url
        self._pool = HttpPool(url)

    def features(self, parameters: dict[str, Any]) -> list[JSON]:
        """Photon's GeoJSON features for these query parameters."""
        try:
            status, data, _ = self._pool.request("GET", f"/api?{urllib.parse.urlencode(parameters, doseq=True)}", timeout=10)
            if status != 200:
                raise Unavailable("search")
            features = json.loads(data).get("features") or []
            return features if isinstance(features, list) else []
        except Unavailable:
            raise
        except (OSError, http.client.HTTPException, *UNREADABLE) as error:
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
    if not finite_non_negative(meters):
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
CAR_DETAILS = ("road_class", "road_class_link", "edge_id")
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


@dataclass(frozen=True)
class Closed:
    """A spot of a closed road (closure_areas), and the kind of road blocked there: its road class and whether it is a slip
    road, each None when unknown."""

    area: Area
    road_class: str | None = None
    link: bool | None = None


# GraphHopper's road classes as its details name them; anything else is left out of the custom model's expression.
ROAD_CLASS = re.compile(r"[a-z_]+")
# Planning around a closure across Germany took up to 23 s (measured 7.12.2026); the route through the closure, with the
# closure named, is the better answer than none.
AVOID_TIMEOUT = 8.0


class GraphHopper:
    """The own GraphHopper with the Germany-wide graph for kind "bicycle" or "car"."""

    def __init__(self, url: str, kind: Literal["bicycle", "car"]) -> None:
        self.url, self.kind = url, kind
        self._pool = HttpPool(url)

    def route(self, release: Release, start: Location, destination: Location, avoid: list[Closed] | None = None) -> JSON:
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
        method = "GET"
        path = f"/route?{query}"
        payload: bytes | None = None
        headers: dict[str, str] | None = None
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
            method = "POST"
            path = "/route"
            payload = json.dumps(body).encode()
            headers = {"Content-Type": "application/json"}
        try:
            status, data, _ = self._pool.request(
                method,
                path,
                body=payload,
                headers=headers,
                timeout=AVOID_TIMEOUT if avoid else 20,
                retry_stale=True,
            )
        except (OSError, http.client.HTTPException) as error:
            raise Unavailable(self.kind) from error
        if status == 400:
            try:
                answer = json.loads(data)
            except ValueError:
                raise Unavailable(self.kind) from None
            raise NotPlannable(
                graphhopper_not_plannable(answer, {"start": start, "destination": destination}, release, self.kind)
            ) from None
        if status != 200:
            raise Unavailable(self.kind)
        try:
            answer = json.loads(data)
            return graphhopper_route(answer, car, heights=bool((release.graph(self.kind) or {}).get("elevation")))
        except UNREADABLE as error:
            raise Unavailable(self.kind) from error


def avoiding(spots: list[Closed]) -> JSON:
    """GraphHopper's custom model that blocks the roads of the closed kind touching one of the spots: a bridge or a side road
    crossing there stays open, for it may be the way around. Raising a road's cost is all a request may do on top of the
    landmarks, and blocking is that."""
    ids = [f"closed{index}" for index in range(len(spots))]
    by_kind: dict[str, list[str]] = {}
    for id, spot in zip(ids, spots, strict=True):
        known = spot.road_class if spot.road_class and ROAD_CLASS.fullmatch(spot.road_class) else None
        kind = f" && road_class == {known.upper()}" if known else ""
        kind += "" if spot.link is None else (" && road_class_link" if spot.link else " && !road_class_link")
        by_kind.setdefault(kind, []).append(id)
    return {
        "areas": {
            "type": "FeatureCollection",
            "features": [
                {"type": "Feature", "id": id, "properties": {}, "geometry": {"type": "Polygon", "coordinates": [spot.area]}}
                for id, spot in zip(ids, spots, strict=True)
            ],
        },
        "priority": [
            {"if": f"({' || '.join(f'in_{id}' for id in members)}){kind}", "multiply_by": "0"} for kind, members in by_kind.items()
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
    if len(coordinates) < 2 or not (finite_non_negative(meters) and finite_non_negative(seconds)):
        raise ValueError("route")
    route: JSON = {"coordinates": coordinates, "meters": meters, "seconds": seconds, "steps": steps}
    if car:
        route["classes"] = classes
        route["links"] = per_stretch(path.get("details"), "road_class_link", len(coordinates) - 1, bool)
        route["edges"] = per_stretch(path.get("details"), "edge_id", len(coordinates) - 1, int)
        return route
    add_ways(route, classes, per_stretch(path.get("details"), "car_access", len(coordinates) - 1, bool))
    if heights:
        add_climb(route, path)
    return route


def add_climb(route: JSON, path: JSON) -> None:
    """Adds to a bicycle route the metres it climbs ("upMeters") and descends ("downMeters"), whole metres, when GraphHopper
    gives both."""
    up, down = path.get("ascend"), path.get("descend")
    if finite_non_negative(up) and finite_non_negative(down):
        route |= {"upMeters": round(up), "downMeters": round(down)}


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
        self._pool = HttpPool(url, max_idle=2)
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
            status, data, _ = self._pool.request("GET", path, timeout=2)
            return json.loads(data) if status == 200 else None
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
            # Where a line is drawn, it is what a route is compared with.
            for number, (lon, lat) in enumerate(jam.get("line") or jam["points"]):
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
            places = passed(hits_of(hits, index, jam["points"]), jam["points"])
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


def hits_of(hits: dict[tuple[int, int], list[tuple[float, float]]], index: int, points: list[Any]) -> dict[int, list[tuple[float, float]]]:
    """The hits (stretch_hits) of one jam or closure with these points, by the number of the point."""
    return {number: hits.get((index, number), []) for number in range(len(points))}


def passed(hits: dict[int, list[tuple[float, float]]], points: list[Any], detour: float = JAM_DETOUR) -> list[float] | None:
    """Metres along the route where it passes each of a jam's or closure's points, in their order; None when it does not pass
    them all in order, or strays between the first and the last (JAM_STRETCH, detour)."""
    places: list[float] = []
    for number in range(len(points)):
        after = places[-1] if places else -1.0
        ahead = [hit for hit in hits.get(number, []) if hit[1] > after]
        if not ahead:
            return None
        places.append(min(ahead)[1])
    if len(places) < 2 or places[-1] - places[0] > meters_along(points) * JAM_STRETCH + detour:
        return None
    return places


# How far beside a route a closure's or notice's drawn line may lie, and how much their directions may differ. Of the 530
# closures of 25.12.2026 a car route can drive through, 92 % lay within 8 m of it and 96 % within 20 m.
LINE_NEAR = 20.0
LINE_TURN = math.cos(math.radians(40))
# The route and the line are compared in steps of this many metres, shorter ones for a line of a few metres.
LINE_STEP = 5.0
# The line's direction at a place is taken over this many metres either side, so that a small kink in the drawing does not turn it.
LINE_HEADING = 10.0
# Between two junctions a route cannot leave the road it is on. So it drives on the closed road where it runs beside the line,
# without a break, from the start of the edge or of the line to the end of either, give or take LINE_ENDS metres. Where the two
# part on the way along an edge they are two roads that share a mouth, such as a slip road and its motorway, or the closed road
# and a way around it, whose junctions the road graph leaves out with the closed road.
LINE_ENDS = 25.0
# A break of up to this many metres is a flaw of the drawing.
LINE_BREAK = 50.0
# ... and so is one after the route ran beside the line for this long, which no slip road does, or for this share of the edge or
# of the line.
LINE_ENOUGH = 400.0
LINE_SHARE = 0.8
# Fewer metres in a row beside the line (or than a third of a shorter one) can come from a drawing that reaches past the junction
# where the route turns off. More count wherever they are: at the start, at the destination and between two turns there is a
# barrier too.
LINE_FOLLOWS = 15.0
# So short a piece counts only this close to the line on average: a street over a tunnel's mouth or beside a ramp runs along it for
# some 20 m too, but 11 m and more aside, where the pieces really on the closed road lay within 7 m (25.12.2026).
LINE_SHORT = 30.0
LINE_CLOSE = 10.0
# A slip road counts for a closed main carriageway, and the other way round, only when the route covers this share of the line:
# beside its mouth a slip road runs along the motorway for up to 200 m.
OTHER_KIND = 0.6
# How near the route must pass both ends of a stretch known by these alone, and how much longer than straight it may run between.
ENDS_NEAR = 30.0
ENDS_DETOUR = 100.0


@dataclass(frozen=True)
class Roads:
    """What GraphHopper says about each stretch of a car route: its road class, whether it is a slip road, and which edge of
    the graph (a road from junction to junction) it belongs to; None for what it does not say."""

    classes: list[str | None] | None = None
    links: list[bool | None] | None = None
    edges: list[int | None] | None = None

    @classmethod
    def of(cls, route: JSON) -> Self:
        """Takes them out of the route, for they are not for the client."""
        return cls(route.pop("classes", None), route.pop("links", None), route.pop("edges", None))


# An edge of the route by its number (Course.edge), and from and to in metres along the route.
Span = tuple[int, float, float]
# A place that blocks an edge: metres along the route, and half the length and width of its area.
Spot = tuple[float, float]


@dataclass
class Run:
    """Where the route runs beside a line on one edge: from and to in metres along the route, the line's places at both, and the
    metres between the two all along."""

    edge: int
    first: float
    last: float
    entered: int
    left: int
    aside: list[float]


class Course:
    """A car route prepared for finding the closures on it."""

    def __init__(self, coordinates: list[list[float]], roads: Roads) -> None:
        self.coordinates, self.roads = coordinates, roads
        self.along = list(itertools.accumulate((metres(a, b) for a, b in itertools.pairwise(coordinates)), initial=0.0))
        # Per stretch the number of its edge, counted along the route: an edge driven twice is two.
        edges: list[int | None] = roads.edges or [None] * (len(coordinates) - 1)
        self.edge = list(itertools.accumulate((a != b for a, b in itertools.pairwise(edges)), initial=0))
        self.bounds: dict[int, tuple[float, float]] = {}
        for index, number in enumerate(self.edge):
            self.bounds[number] = (self.bounds.get(number, (self.along[index], 0.0))[0], self.along[index + 1])
        self.cells: dict[Cell, list[int]] = {}
        for index, (a, b) in enumerate(itertools.pairwise(coordinates)):
            (x1, y1), (x2, y2) = cell(min(a[0], b[0]), min(a[1], b[1])), cell(max(a[0], b[0]), max(a[1], b[1]))
            for key in itertools.product(range(x1, x2 + 1), range(y1, y2 + 1)):
                self.cells.setdefault(key, []).append(index)

    def place(self, along: float) -> list[float]:
        """[lon, lat] this many metres along the route."""
        index = min(max(bisect.bisect_right(self.along, along) - 1, 0), len(self.coordinates) - 2)
        a, b = self.coordinates[index], self.coordinates[index + 1]
        length = self.along[index + 1] - self.along[index]
        share = 0.0 if length == 0 else min(1.0, (along - self.along[index]) / length)
        return [a[0] + (b[0] - a[0]) * share, a[1] + (b[1] - a[1]) * share]

    def spot(self, edge: int, wanted: float) -> Spot:
        """Where an area blocks this edge, near the wanted metre of the route: one place closes the whole edge, so it keeps off the
        ends, where other streets meet it (SPOT_CLEAR). GraphHopper looks at an edge only when the area reaches the box around
        the edge's two ends, so one in the bend of a loop or a winding road would block nothing."""
        start, end = self.bounds[edge]
        ends = (self.place(start), self.place(end))
        (west, east), (south, north) = (sorted(point[axis] for point in ends) for axis in (0, 1))
        pieces = max(2, math.ceil((end - start) / 2))
        places = [start + (end - start) * piece / pieces for piece in range(1, pieces)]
        # Half as wide as the way to the junction; wider, and at last just across the junction, only where a bend leaves no other
        # place.
        for share in (0.5, 0.7, 0.9, 1.25):
            seen = []
            for along in places:
                clear = min(along - start, end - along)
                half = min(CLOSED_HALF_WIDTH, clear * share)
                (lon, lat), reach = self.place(along), math.degrees(half / EARTH_RADIUS) * 0.9
                if west - reach <= lon <= east + reach and south - reach <= lat <= north + reach:
                    seen.append((-min(clear, SPOT_CLEAR), abs(along - wanted), (along, half)))
            if seen:
                return min(seen)[2]
        return wanted, CLOSED_HALF_WIDTH

    def candidates(self, cells: JamCells) -> set[int]:
        """The incidents with a point in or next to a cell of the route."""
        return {
            index
            for x, y in {(x + dx, y + dy) for x, y in self.cells for dx in (-1, 0, 1) for dy in (-1, 0, 1)} & cells.keys()
            for index, _ in cells[x, y]
        }

    def beside(self, line: list[list[float]], both: bool, step: float) -> tuple[dict[int, list[tuple[float, float, int, float]]], int]:
        """Where the route runs beside the line in its direction (with both, in either), comparing the two in pieces of step
        metres: per edge and in route order, from and to in metres along the route, the number of the line's place there and the
        metres to it. Also how many places the line has."""
        origin, scale = line[0], math.cos(math.radians(line[0][1]))

        def flat(point: list[float]) -> tuple[float, float]:
            return (math.radians(point[0] - origin[0]) * scale * EARTH_RADIUS, math.radians(point[1] - origin[1]) * EARTH_RADIUS)

        samples = headed(stepped([flat(point) for point in line], step), max(1, math.ceil(LINE_HEADING / step)))
        grid: dict[Cell, list[int]] = {}
        for number, (x, y, _, _) in enumerate(samples):
            grid.setdefault((math.floor(x / LINE_NEAR), math.floor(y / LINE_NEAR)), []).append(number)

        def beside(x: float, y: float, dx: float, dy: float) -> tuple[int, float] | None:
            """The nearest place of the line beside this one of the route, when the line runs the same way there. A place clearly
            farther off does not count instead: on a winding road the other leg of a bend runs the opposite way."""
            column, row = math.floor(x / LINE_NEAR), math.floor(y / LINE_NEAR)
            near = [n for i in (-1, 0, 1) for j in (-1, 0, 1) for n in grid.get((column + i, row + j), ())]
            ranked = sorted((math.hypot(samples[n][0] - x, samples[n][1] - y), n) for n in near)
            for distance, number in ranked:
                if distance > min(LINE_NEAR, ranked[0][0] + LINE_STEP):
                    break
                sx, sy, hx, hy = samples[number]
                turn = hx * dx + hy * dy
                # Past the line's end its last place stays the nearest, but the route is no longer beside it.
                if (abs(turn) if both else turn) >= LINE_TURN and abs((x - sx) * hx + (y - sy) * hy) <= step:
                    return number, distance
            return None

        near_cells = {(x + dx, y + dy) for x, y in (cell(*point) for point in line) for dx in (-1, 0, 1) for dy in (-1, 0, 1)}
        west, east = min(x for x, *_ in samples) - LINE_NEAR, max(x for x, *_ in samples) + LINE_NEAR
        south, north = min(y for _, y, *_ in samples) - LINE_NEAR, max(y for _, y, *_ in samples) + LINE_NEAR
        # Per edge, in order: where the route runs beside the line, and beside which of its places.
        beside_line: dict[int, list[tuple[float, float, int, float]]] = {}
        for index in sorted({index for key in near_cells for index in self.cells.get(key, ())}):
            (ax, ay), (bx, by) = flat(self.coordinates[index]), flat(self.coordinates[index + 1])
            run = math.hypot(bx - ax, by - ay)
            if run == 0 or max(ax, bx) < west or min(ax, bx) > east or max(ay, by) < south or min(ay, by) > north:
                continue
            pieces = math.ceil(run / step)
            for piece in range(pieces):
                share = (piece + 0.5) / pieces
                nearest = beside(ax + (bx - ax) * share, ay + (by - ay) * share, (bx - ax) / run, (by - ay) / run)
                if nearest is None:
                    continue
                begin, piece_length = self.along[index], (self.along[index + 1] - self.along[index]) / pieces
                found = (begin + piece_length * piece, begin + piece_length * (piece + 1), *nearest)
                beside_line.setdefault(self.edge[index], []).append(found)

        return beside_line, len(samples)

    def follows(self, line: list[list[float]], both: bool, slip: bool | None) -> list[Span]:
        """Where the route drives along the line in its direction (with both, in either), for each edge that does: where it runs
        beside the line (beside) without parting from it (LINE_ENDS), without the other kind of road than a named one (OTHER_KIND),
        when these edges together make more than a few metres in a row (LINE_FOLLOWS)."""
        length = meters_along(line)
        if length <= 0:
            return []
        step = min(LINE_STEP, length / 4)
        beside_line, count = self.beside(line, both, step)
        # The runs beside the line without a break.
        runs: list[Run] = []
        for edge, places in beside_line.items():
            for start, end, number, distance in places:
                if runs and runs[-1].edge == edge and start - runs[-1].last <= LINE_BREAK:
                    runs[-1].last, runs[-1].left = end, number
                    runs[-1].aside.append(distance)
                else:
                    runs.append(Run(edge, start, end, number, number, [distance]))

        def covered(runs: list[Run]) -> float:
            """The share of the line these runs lie beside."""
            return min(1.0, sum(abs(run.left - run.entered) + 1 for run in runs) / count)

        def fills(run: Run) -> bool:
            """Whether it is long enough to be a drive on the closed road wherever it lies."""
            start, end = self.bounds[run.edge]
            return run.last - run.first >= min(LINE_ENOUGH, LINE_SHARE * (end - start)) or covered([run]) >= LINE_SHARE

        def reaches(run: Run) -> bool:
            """Whether it begins and ends where the edge or the line does."""
            (start, end), entered, left = self.bounds[run.edge], run.entered, run.left
            if left < entered:
                # Driven against the way it is drawn.
                entered, left = count - 1 - entered, count - 1 - left
            begins = min(run.first - start, entered * step) <= LINE_ENDS
            return begins and min(end - run.last, (count - 1 - left) * step) <= LINE_ENDS

        runs = [run for run in runs if fills(run) or reaches(run)]
        links = self.roads.links
        if slip is not None and links and covered(runs) < OTHER_KIND:
            link = {self.edge[index]: value for index, value in enumerate(links)}
            runs = [run for run in runs if link[run.edge] is not (not slip)]
        # Runs that follow each other make one drive, for a junction may part it into edges of a few metres. Others are judged apart:
        # a way around leaves just before the closure and comes back just behind it, where a drawing often reaches a bit too far.
        drives: list[list[Run]] = []
        for run in runs:
            if drives and run.first - drives[-1][-1].last <= LINE_BREAK:
                drives[-1].append(run)
            else:
                drives.append([run])
        enough = min(LINE_FOLLOWS, length / 3)
        closed: list[Run] = []
        for drive in drives:
            driven = sum(run.last - run.first for run in drive)
            aside = [distance for run in drive for distance in run.aside]
            if driven < enough or (driven < LINE_SHORT and sum(aside) / len(aside) > LINE_CLOSE):
                continue
            # The few metres a drawing reaches past the junction do not close the road there.
            closed += [run for run in drive if fills(run) or run.last - run.first >= enough] or drive
        return [(run.edge, run.first, run.last) for run in closed]


def stepped(line: list[tuple[float, float]], step: float) -> list[tuple[float, float]]:
    """The line with places at most step apart."""
    places = [line[0]]
    for (ax, ay), (bx, by) in itertools.pairwise(line):
        pieces = math.ceil(math.hypot(bx - ax, by - ay) / step)
        places += [(ax + (bx - ax) * n / pieces, ay + (by - ay) * n / pieces) for n in range(1, pieces + 1)]
    return places


def headed(places: list[tuple[float, float]], reach: int) -> list[tuple[float, float, float, float]]:
    """Each place with the direction the line has there, taken over reach places either side."""
    found = []
    for index, (x, y) in enumerate(places):
        (ax, ay), (bx, by) = places[max(0, index - reach)], places[min(len(places) - 1, index + reach)]
        norm = math.hypot(bx - ax, by - ay) or 1.0
        found.append((x, y, (bx - ax) / norm, (by - ay) / norm))
    return found


def incidents_on_route(
    coordinates: list[list[float]], incidents: list[Any], cells: JamCells, roads: Roads, course: Course | None = None
) -> list[JSON]:
    """Closures or notices (roadworks, accidents) the route drives through in their direction, in order along it: id, from and
    to in metres along the route, road, kind and the publication's own text; "spots" (Course.spot, one per closed edge) is for
    closure_areas, not for the client. An incident with a drawn line counts when the route follows it, one known by its ends
    when it passes both closely, and one placed by location codes, which lie at the junctions, like a jam.
    course: Course(coordinates, roads), when the caller keeps it."""
    if not incidents:
        return []
    course = Course(coordinates, roads) if course is None else course
    chosen = course.candidates(cells)
    coded = {index for index in chosen if "line" not in incidents[index]}
    hits: dict[tuple[int, int], list[tuple[float, float]]] = {}
    motorway: dict[tuple[int, int], list[tuple[float, float]]] = {}
    if coded:
        few = {key: kept for key, value in cells.items() if (kept := [item for item in value if item[0] in coded])}
        hits = stretch_hits(coordinates, incidents, few, None)
        # A motorway incident must lie on the route's motorway, not on a road alongside.
        motorway = stretch_hits(coordinates, incidents, few, motorway_stretches(roads.classes))
    found = []
    for index in chosen:
        incident = incidents[index]
        try:
            if index in coded:
                spans = coded_spans(course, motorway if motorway_road(incident["road"]) else hits, index, incident)
                margin = CLOSED_MARGIN
            else:
                spans, margin = course.follows(incident["line"], bool(incident.get("both")), incident.get("slip")), 0.0
            if not spans:
                continue
            start, end = spans[0][1], spans[-1][2]
            margin = min(margin, (end - start) / 3)
            inner = [(edge, max(a, start + margin), min(b, end - margin)) for edge, a, b in spans]
            found.append(
                {
                    "id": incident["id"],
                    "from": round(start),
                    "to": round(end),
                    "road": incident["road"],
                    "kind": incident["kind"],
                    "text": incident["text"],
                    "spots": [course.spot(edge, (a + b) / 2) for edge, a, b in inner if a <= b],
                }
            )
        except UNREADABLE:
            continue
    return sorted(found, key=lambda incident: incident["from"])


def coded_spans(course: Course, hits: dict[tuple[int, int], list[tuple[float, float]]], index: int, incident: JSON) -> list[Span]:
    """Where the route's edges lie inside an incident without a drawn line; nothing when it does not drive through it."""
    points, offsets, ends = incident["points"], incident["offsets"], incident.get("placed") == "ends"
    own = {number: [hit for hit in value if not ends or hit[0] <= ENDS_NEAR] for number, value in hits_of(hits, index, points).items()}
    detour = ENDS_DETOUR if ends else JAM_DETOUR
    places = passed(own, points, detour)
    if places is None and incident.get("both"):
        offsets = offsets[::-1]
        places = passed({len(points) - 1 - number: value for number, value in own.items()}, points[::-1], detour)
    if places is None:
        return []
    start, end = max(0.0, places[0] + offsets[0]), min(course.along[-1], max(0.0, places[-1] - offsets[1]))
    # A stretch so short its offsets overlap is still on the route, at its first point.
    end = max(start, end)
    return [(edge, max(start, a), min(end, b)) for edge, (a, b) in course.bounds.items() if a <= end and b >= start]


def motorway_road(road: object) -> bool:
    # Bavarian districts name their roads "AIC7" or "AN50".
    return isinstance(road, str) and re.match(r"A ?\d", road) is not None


# Half the length and width of the spot that blocks a closed road: the carriageway of the other direction lies 15 m and more
# away, and it stays open.
CLOSED_HALF_WIDTH = 4.0
# The first and last metres of a closure without a drawn line are not blocked: junction ramps leave and join there, and its
# ends are placed to a few tens of metres.
CLOSED_MARGIN = 60.0
# A spot keeps this far from the ends of its edge where it can.
SPOT_CLEAR = 15.0


def closure_areas(coordinates: list[list[float]], closures: list[JSON], roads: Roads) -> list[Closed]:
    """A small square on the route at each spot of the closures (from incidents_on_route), so that only the closed road is
    blocked: one spot closes an edge from junction to junction, and away from its ends no side street touches it (Course.spot)."""
    spots = sorted({spot for closure in closures for spot in closure["spots"]})
    found: list[Closed] = []
    along, stretches = 0.0, enumerate(itertools.pairwise(coordinates))
    index, (a, b) = next(stretches)
    for spot, half in spots:
        while (length := metres(a, b)) == 0 or along + length < spot:
            following = next(stretches, None)
            if following is None:
                return found
            along += length
            index, (a, b) = following
        found.append(
            Closed(
                square(a, b, (spot - along) / length, half),
                roads.classes[index] if roads.classes else None,
                roads.links[index] if roads.links else None,
            )
        )
    return found


def square(a: list[float], b: list[float], share: float, half: float) -> Area:
    """The ring half metres around the place at this share of the stretch from a to b, turned along it."""
    scale = max(MIN_COS_LAT, math.cos(math.radians((a[1] + b[1]) / 2)))
    x, y = (b[0] - a[0]) * scale, b[1] - a[1]
    size = math.degrees(half / EARTH_RADIUS) / math.hypot(x, y)
    x, y = x * size, y * size
    lon, lat = a[0] + (b[0] - a[0]) * share, a[1] + (b[1] - a[1]) * share
    ring = [[lon + (i * x - j * y) / scale, lat + i * y + j * x] for i, j in ((-1, 1), (1, 1), (1, -1), (-1, -1))]
    return [*ring, ring[0]]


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
    """The closures and the roadworks and accidents of the traffic information centre NRW and the cities."""

    def __init__(self, path: str, clock: Callable[[], float] = time.time) -> None:
        super().__init__(path, ("closures", "notices"), clock)

    def on(self, route: JSON, roads: Roads) -> dict[str, list[JSON]] | None:
        """The closures and notices on a car route; None when nothing is known about them right now."""
        known = self.lists()
        if known is None:
            return None
        try:
            course = Course(route["coordinates"], roads)
            return {key: incidents_on_route(course.coordinates, *known[key], roads, course) for key in self.keys}
        except (ArithmeticError, *UNREADABLE):
            return None


class Tiles:
    """The own tile server (Martin) with the world map."""

    def __init__(self, url: str) -> None:
        self.url = url
        self._pool = HttpPool(url)

    def tile(self, z: int, x: int, y: int, gzip: bool) -> tuple[int, bytes, str | None]:
        """Status, body and content encoding of one vector tile; with gzip Martin's compression is passed through. A tile the map
        does not have is empty (204)."""
        headers = {"Accept-Encoding": "gzip"} if gzip else {}
        try:
            status, data, response_headers = self._pool.request("GET", f"/{z}/{x}/{y}", headers=headers, timeout=10)
        except (OSError, http.client.HTTPException) as error:
            raise Unavailable("tiles") from error
        if status == 404:
            return 204, b"", None
        if status >= 400:
            return 502, b"", None
        return status, data, response_headers.get("content-encoding")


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
