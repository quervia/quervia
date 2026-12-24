"""A data release as the gateway plans with it: the manifest that data_release.py writes and server.py reads.

This module is the only place that knows how planning facts sit in manifest.json. data_release.py build writes a manifest with
write(); the gateway loads the active one once per request with Release.load() and asks that Release what it can plan, so a
request never mixes two releases however often the file changes meanwhile. What data_release.py keeps only for itself (sources,
build figures, validation, activations, search volume) is written here too but read there.
"""

import json
import os
import re
from collections.abc import Iterable
from typing import Any, NotRequired, Self, TypedDict

MANIFEST = "manifest.json"
KINDS = ("search", "bicycle", "car", "transit")
TRANSIT_ROUTER = "motis"
# Trains a Deutschlandticket does not cover, by name: in the release's timetable (data_release.py marks their routes) and in the
# probe that checks a regional-only search. IC lines in the regional feed are ordered by the states and take regional tickets
# (IC 17, 35, 56, 87), so IC is not one of them. gtfs.de writes "ICE78" and MOTIS shows "ICE 78".
LONG_DISTANCE_TRAIN = re.compile(r"(ICE|ECE?|ECM|EN|NJ|RJX?|TGV|TGD|THA|FLX)( ?\d+)?|\d+N")

# A JSON object as json.loads gives it.
JSON = dict[str, Any]


class Location(TypedDict):
    """A point as a request carries it; a start or destination may name the stop or say it is a station."""

    lat: float
    lon: float
    stop: NotRequired[str]
    station: NotRequired[bool]


def write(
    folder: str | os.PathLike[str],
    release: str,
    created_at: str,
    *,
    sources: JSON,
    osm: JSON,
    timetable: JSON,
    areas: dict[str, str],
    realtime: JSON,
    rental: JSON,
    tiles: JSON,
    search_volume: str,
    bicycle: JSON,
    car: JSON | None,
    images: dict[str, str],
    build: JSON,
    reused_from: str | None = None,
) -> None:
    """Writes the manifest of a release built for MOTIS into its folder; areas names what search, bicycle, transit and (with
    car) the car cover. The folder is not live yet, so the file needs no atomic replace."""
    value = {
        "id": release,
        "createdAt": created_at,
        "sources": sources,
        "osm": osm,
        "timetable": timetable,
        # The single area of releases from before the split; app versions up to 0.3 still read it.
        "planningArea": areas["transit"],
        "planningAreas": areas,
        "realtime": realtime,
        "transitRouter": TRANSIT_ROUTER,
        "rental": rental,
        "routeShapes": True,
        "tiles": tiles,
        "searchVolume": search_volume,
        "bicycle": bicycle,
        **({"car": car} if car else {}),
        "images": images,
        "build": build,
        **({"reusedFrom": reused_from} if reused_from else {}),
    }
    with open(os.path.join(folder, MANIFEST), "w", encoding="utf-8") as stream:
        json.dump(value, stream, indent=2, ensure_ascii=False)


def _dict(value: object) -> JSON:
    return value if isinstance(value, dict) else {}


def _text(value: object) -> str | None:
    return value.strip() if isinstance(value, str) and value.strip() else None


def _box(value: object) -> list[float] | None:
    """West, south, east, north, or None when the manifest gives no such box."""
    return value if isinstance(value, list) and len(value) == 4 and all(type(part) in (int, float) for part in value) else None


class Release:
    """What one release can plan. Built from the manifest's content and never changed afterwards; a missing or unreadable
    manifest gives a release that plans nothing and has no public status."""

    def __init__(self, value: object) -> None:
        self.found = isinstance(value, dict)
        self._value = _dict(value)

    @classmethod
    def load(cls, folder: str | os.PathLike[str]) -> Self:
        try:
            with open(os.path.join(folder, MANIFEST), encoding="utf-8") as stream:
                return cls(json.load(stream))
        except (OSError, ValueError):
            return cls(None)

    @property
    def transit(self) -> bool:
        """Whether transit can be planned: only releases built for MOTIS (OTP is gone)."""
        return self._value.get("transitRouter") == TRANSIT_ROUTER

    def graph(self, kind: str) -> JSON | None:
        """The GraphHopper graph for "bicycle" or "car" as the manifest describes it, or None when the release has none."""
        graph = self._value.get(kind) if kind in ("bicycle", "car") else None
        return graph if isinstance(graph, dict) else None

    @property
    def plannable(self) -> bool:
        """Whether the gateway can plan with the release at all: MOTIS for transit and a Germany-wide bicycle graph."""
        return self.transit and self.graph("bicycle") is not None

    @property
    def rental(self) -> bool:
        """Rental bicycles: only MOTIS releases built with them read them; older ones would plan without and say nothing."""
        return self.transit and isinstance(self._value.get("rental"), dict)

    @property
    def regional_only(self) -> bool:
        """Whether long-distance trains can be left out: only releases whose feeds mark them; before that gtfs.de's ICE and RB
        look alike."""
        feeds = _dict(self._value.get("timetable")).get("feeds")
        return self.transit and isinstance(feeds, dict) and any(_dict(feed).get("longDistanceRoutes") for feed in feeds.values())

    @property
    def service_days(self) -> list[str] | None:
        """First and last day of the loaded timetable, or None when the manifest does not say."""
        timetable = _dict(self._value.get("timetable"))
        first, last = timetable.get("firstDay"), timetable.get("lastDay")
        return [first, last] if isinstance(first, str) and isinstance(last, str) and first <= last else None

    @property
    def areas(self) -> dict[str, str]:
        """What search, bicycle, car and transit cover by name; releases from before the split name one area for all but the car."""
        areas = self._value.get("planningAreas")
        if isinstance(areas, dict):
            return {kind: areas[kind] for kind in KINDS if isinstance(areas.get(kind), str)}
        area = self._value.get("planningArea")
        return dict.fromkeys(("search", "bicycle", "transit"), area) if isinstance(area, str) else {}

    def beyond(self, kind: str, location: Location) -> bool:
        """Whether a point lies outside the box the kind is planned in: transit in the OSM extract MOTIS was built from, bicycle
        and car in their graph's. Without a known box nothing counts as outside."""
        box = _box(_dict(self._value.get("osm")).get("bounds")) if kind == "transit" else _box(_dict(self.graph(kind)).get("bounds"))
        if not box:
            return False
        west, south, east, north = box
        return not (west <= location["lon"] <= east and south <= location["lat"] <= north)

    def points_beyond(self, kind: str, start: Location, destination: Location) -> list[str]:
        """The names of start and destination that lie beyond the kind's box, as outside takes them."""
        return [name for name, location in {"start": start, "destination": destination}.items() if self.beyond(kind, location)]

    def outside(self, kind: str, points: Iterable[str]) -> JSON:
        """The client-facing reason for start or destination (the names in points) lying outside what the kind covers."""
        area = self.areas.get(kind)
        return {"error": "outside_area", "points": sorted(points), **({"area": area} if area else {})}

    def status(self) -> JSON | None:
        """What /status tells about the release: only what the manifest states, nothing is guessed when it is missing."""
        if not self.found:
            return None
        value = self._value
        timetable, osm, tiles = _dict(value.get("timetable")), _dict(value.get("osm")), _dict(value.get("tiles"))
        return {
            "id": value.get("id"),
            "timetable": {key: timetable.get(key) for key in ("firstDay", "lastDay", "feedVersion")},
            "osmTimestamp": osm.get("replicationTimestamp"),
            "mapDate": tiles.get("osmDate"),
            "planningArea": value.get("planningArea"),
            **({"planningAreas": self.areas} if self.areas else {}),
            "transitAttribution": timetable.get("attribution"),
            "regionalOnly": self.regional_only,
            # Whether POST /route takes the mode "walk"; a gateway from before it says nothing.
            **({"walk": True} if self.transit else {}),
            **({"rental": {"attribution": _text(_dict(value.get("rental")).get("attribution"))}} if self.rental else {}),
            # Bicycle routes say how far they climb, so the app credits the heights.
            **({"heights": True} if (self.graph("bicycle") or {}).get("elevation") else {}),
        }
