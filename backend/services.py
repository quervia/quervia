"""The own services behind the gateway, one adapter each, all with the same rule: they give an answer, or raise
transit.Unavailable (GraphHopper also transit.NotPlannable for a route it understood but cannot find). Server gets them as one
Services bundle instead of global URLs, so tests hand in their own and a request can never reach the wrong service.
"""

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

from motis import MotisRouter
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
    return {"coordinates": coordinates, "meters": meters, "seconds": seconds, "steps": steps}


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
        )
