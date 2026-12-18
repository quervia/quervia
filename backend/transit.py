"""Public transport planning: which connections one request gets, whichever router finds them.

plan() is the only entry. It judges the request against the active release (area, timetable span, what the release can plan),
picks how to ask the router (as planned, as the timetable runs with the cancelled trips beside, or with rental bicycles on either
side), drops what is not worth taking and answers in the shape the app and the website read. The router sits behind a small port:
place() turns a request's start or end into a Place, plan() finds connections for a Query, trip() tells how one ride runs. In
production that is MOTIS (motis.py); tests use a stand-in with ready-made connections.
"""

import math
from collections.abc import Mapping, Sequence
from concurrent.futures import Future, ThreadPoolExecutor
from dataclasses import dataclass, replace
from typing import Any, Literal, Protocol, TypedDict

from release import JSON, Location, Release

# Rental bicycles alone: up to MOTIS' own 30 minutes, in which a bicycle rides less than 10 km on the road; further apart as
# the crow flies it never finds one, so it is not asked (Berlin to Potsdam: 7 s of work for none).
RENTAL_DIRECT_METERS = 10_000
# How the first stop is reached and the last one left; see Query.
Access = Literal["park", "rental", "rental_start", "rental_destination", "rental_alone"]
# What a request asks for on a bicycle: Bike & Ride ("park") or rental bicycles at both ends ("rental").
Bicycle = Literal["park", "rental"]
# Which timetable the router plans by: as planned, as it runs (with realtime), or as planned with realtime noted beside.
Timetable = Literal["planned", "running", "annotated"]


class NotPlannable(Exception):
    """A request the own services understood but cannot plan; carries the client-facing reason."""

    def __init__(self, body: JSON) -> None:
        super().__init__(body["error"])
        self.body = body


class Unavailable(Exception):
    """An own service gave no usable answer; the client only learns that planning failed."""


class TimedOut(Unavailable):
    """An own service did not answer before its deadline."""


class OutsideSchedule(Exception):
    """The router has no timetable for the time asked; days are the first and last day it has loaded."""

    def __init__(self, days: list[str] | None) -> None:
        super().__init__("outside_schedule")
        self.days = days


def distance(a: Mapping[str, Any], b: Mapping[str, Any]) -> float:
    """Metres between two points with lat and lon, flat over the short distances this is used for."""
    return math.hypot((a["lat"] - b["lat"]) * 110_574, (a["lon"] - b["lon"]) * 111_320 * math.cos(math.radians(a["lat"])))


@dataclass(frozen=True)
class Place:
    """Where a plan starts or ends: the point, and the stop the router starts from there, if any. named marks a stop the client
    sent (a guided connection searched again from the stop it gets off at); a router that no longer knows it plans from the
    point instead."""

    location: Location
    stop: str | None = None
    named: bool = False

    @property
    def point(self) -> bool:
        return self.stop is None


@dataclass(frozen=True)
class Query:
    """One question to the router. access is how the first stop is reached and the last one left: on foot (None), by own bicycle
    to the first stop ("park", Bike & Ride), with a rental bicycle on both sides ("rental"), only at the start ("rental_start") or
    only at the destination ("rental_destination"), or the whole way by rental bicycle as well ("rental_alone")."""

    start: Place
    destination: Place
    date: str
    time: str
    arrive_by: bool = False
    regional: bool = False
    access: Access | None = None


@dataclass
class Connection:
    """One connection. legs are already in the shape the app reads; transfers only rank connections and are never sent."""

    departure: int
    arrival: int
    transfers: int
    cancelled: bool
    legs: list[JSON]

    @property
    def millis(self) -> int:
        return self.arrival - self.departure

    def json(self) -> JSON:
        return {"departure": self.departure, "arrival": self.arrival, "cancelled": self.cancelled, "legs": self.legs}


class Cycling(TypedDict):
    """The whole way by own bicycle."""

    seconds: int
    meters: int


@dataclass
class Plan:
    """The router's answer: connections, and with a bicycle at hand the quickest way without any ride: cycling (seconds and
    meters by own bicycle, asked with access "park") or alone (the rental bicycle the whole way, asked with "rental_alone")."""

    connections: list[Connection]
    cycling: Cycling | None = None
    alone: Connection | None = None


class Router(Protocol):
    """The port to the router; MotisRouter in production."""

    def place(self, location: Location) -> Place: ...

    def plan(self, query: Query, timetable: Timetable) -> Plan: ...

    def trip(self, trip: str, boarding: str, alighting: str) -> JSON: ...


def plan(
    release: Release,
    router: Router,
    live: bool,
    start: Location,
    destination: Location,
    date: str,
    time: str,
    arrive_by: bool = False,
    bicycle: Bicycle | None = None,
    regional: bool = False,
) -> JSON:
    """Connections from start to destination (points as the request carries them) leaving at date and time, or with arrive_by
    arriving by then. bicycle is None, "park" or "rental", regional leaves out what a Deutschlandticket does not cover, live says
    whether the realtime feed is fresh. Raises NotPlannable with the client's reason, Unavailable when the router fails."""
    # Only releases built for MOTIS can be planned with (OTP is gone).
    if not release.transit:
        raise Unavailable("transit")
    if regional and not release.regional_only:
        raise NotPlannable({"error": "regional_unavailable"})
    if bicycle == "rental" and not release.rental:
        raise NotPlannable({"error": "rental_unavailable"})
    # The area and the timetable span come from the release, so they are judged before asking.
    outside = [name for name, location in {"start": start, "destination": destination}.items() if release.beyond("transit", location)]
    if outside:
        raise NotPlannable(release.outside("transit", outside))
    days = release.service_days
    if days and not days[0] <= date <= days[1]:
        raise NotPlannable({"error": "outside_schedule", "serviceDays": days})
    # By bicycle the ride starts at the point itself: from a train stop MOTIS would plan without the bicycle.
    query = Query(
        Place(start) if bicycle == "park" else router.place(start), router.place(destination), date, time, arrive_by, regional, bicycle
    )
    try:
        if bicycle == "rental":
            connections, found, cycling = by_rental(router, query, live)
        elif live:
            connections, found, cycling = as_running(router, query)
        else:
            answer = router.plan(query, "planned")
            found, cycling = answer.connections, answer.cycling
            connections = worth_taking(quicker(found, cycling), arrive_by)
    except OutsideSchedule as reason:
        raise NotPlannable({"error": "outside_schedule", "serviceDays": days or reason.days}) from None
    if not connections:
        if found and cycling:
            raise NotPlannable({"error": "cycling_faster", "cycling": cycling})
        raise NotPlannable({"error": "no_connection"})
    return {"schedule": "realtime" if live else "planned", "connections": [connection.json() for connection in connections]}


# Shared across transit requests so concurrent plans reuse threads and bound upstream fan-out instead of spawning a pool per request.
PLAN_WORKERS = ThreadPoolExecutor(max_workers=12, thread_name_prefix="transit-plan")


def _gather(futures: Sequence[Future[Plan]]) -> list[Plan]:
    try:
        return [future.result() for future in futures]
    except BaseException:
        for future in futures:
            future.cancel()
        raise


def as_running(router: Router, query: Query) -> tuple[list[Connection], list[Connection], Cycling | None]:
    """The running connections come from the timetable as it runs: only there do a delayed ride and the whole connection carry the
    same times. Annotated, the router plans by the timetable as planned, so a connection keeps its planned times while its rides
    are late; that answer only shows which trips were cancelled, and those are listed between the running ones."""
    running, annotated = _gather((PLAN_WORKERS.submit(router.plan, query, "running"), PLAN_WORKERS.submit(router.plan, query, "annotated")))
    found = [c for c in running.connections if not c.cancelled]
    connections = worth_taking(quicker(found, running.cycling), query.arrive_by)
    cancelled = quicker([c for c in annotated.connections if c.cancelled], running.cycling)
    if connections and cancelled:
        first, last = min(c.departure for c in connections), max(c.departure for c in connections)
        shown = [c for c in cancelled if first <= c.departure <= last]
        connections = sorted(connections + shown, key=lambda c: (c.departure, c.arrival))
    return connections, found, running.cycling


def by_rental(router: Router, query: Query, live: bool) -> tuple[list[Connection], list[Connection], None]:
    """A rental bicycle is only ever a suggestion beside the connections on foot, which already list the cancelled trips; asked with
    rentals MOTIS takes seconds, so it is asked only as the timetable runs.

    MOTIS prepares the start's side and then the destination's, and with rentals each side takes seconds where a system is large
    (nextbike Berlin 2 to 4 s a side). Between two points the bicycle is asked for at the start in one plan and at the
    destination in another, both at once, so the answer takes as long as the slower side instead of both. A connection with a
    rental bicycle at both ends is left out; on the routes measured (1.12.2026) it was at most a minute quicker than the best
    with one. A chosen station takes no rental bicycle anyway (MOTIS only rents from a point), so there one plan does it. The
    whole way by rental bicycle is asked at once in a third plan; in Berlin asking it with one of the sides made the
    suggestion 9 to 12 s instead of 5 (measured 2.12.2026)."""
    timetable: Timetable = "running" if live else "planned"
    if not (query.start.point and query.destination.point):
        found, alone = router.plan(query, timetable).connections, None
    else:
        near = distance(query.start.location, query.destination.location) <= RENTAL_DIRECT_METERS
        sides: tuple[Access, ...] = ("rental_start", "rental_destination") + (("rental_alone",) if near else ())
        answers = _gather([PLAN_WORKERS.submit(router.plan, replace(query, access=side), timetable) for side in sides])
        found = [connection for answer in answers[:2] for connection in answer.connections]
        alone = answers[2].alone if near else None
    if alone:
        # A rental bicycle and then a ride that take as long as the rental bicycle alone only add a wait and a stop or two.
        found = [c for c in found if c.millis < alone.millis] + [alone]
    return worth_taking(found, query.arrive_by), found, None


def quicker(connections: list[Connection], cycling: Cycling | None) -> list[Connection]:
    """With the bicycle at hand, a connection that takes as long as cycling the whole way is not worth taking."""
    return connections if not cycling else [c for c in connections if c.millis < cycling["seconds"] * 1000]


def worth_taking(connections: list[Connection], arrive_by: bool) -> list[Connection]:
    """Leaves out a connection when another one leaves no earlier, arrives no later and changes no more often.
    Of the rest the three that arrive first (with arrive_by: leave last), shown in the order they leave.
    MOTIS lists by departure, so its first three are often slow direct rides before the fast one."""

    def key(c: Connection) -> tuple[int, int, int]:
        return c.departure, c.arrival, c.transfers

    kept: list[Connection] = []
    for connection in connections:
        dominated = any(
            other.departure >= connection.departure
            and other.arrival <= connection.arrival
            and other.transfers <= connection.transfers
            and key(other) != key(connection)
            for other in connections
        )
        if not dominated and all(key(c) != key(connection) for c in kept):
            kept.append(connection)
    kept.sort(key=lambda c: (-c.departure, c.arrival, c.transfers) if arrive_by else (c.arrival, -c.departure, c.transfers))
    return sorted(kept[:3], key=lambda c: (c.departure, c.arrival))
