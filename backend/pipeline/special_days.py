"""Days on which DELFI's timetable is wrong for an operator although the operator's own association publishes the right one: the
service of these days is taken from the VRS feed, and what still looks wrong is reported. Nothing here ever stops an update."""

import collections
import functools
import re
import statistics
import traceback
import zipfile
from collections.abc import Container, Iterable, Iterator
from dataclasses import dataclass, field
from datetime import date, timedelta
from email.utils import parsedate_to_datetime
from pathlib import Path
from typing import Any, NamedTuple

from realtime import minutes

from pipeline import Rejected, feeds

# The VRS publishes every night; an older file may lack the special timetables just as DELFI does.
VRS_MAX_AGE = timedelta(days=7)
# Unpacked, twice what it was in December 2026: what is read of it stays in memory.
VRS_MAX_BYTES = 1_000_000_000


class Operator(NamedTuple):
    vrs: str
    # Only these lines, where the VRS lacks other lines of the operator; None: all of them.
    lines: frozenset[str] | None = None


# By DELFI's agency name. Only operators whose service in both feeds was compared: the VRS lacks trips of others, and on normal
# days also some of these (Bonn's line 63), so never the whole region and never every day.
OPERATORS = {
    "Stadtwerke Bonn": Operator("SWB Stadtwerke Bonn Verkehrs GmbH"),
    "Kölner VB": Operator("KVB Kölner Verkehrs-Betriebe AG"),
    # They cross Bonn's centre, where all service pauses around midnight on New Year's Eve.
    "RSVG": Operator("RSVG Rhein-Sieg-Verkehrsgesellschaft mbH", frozenset({"536", "537", "550", "551"})),
}
# Christmas Eve and New Year's Eve, a Saturday by day with a timetable of its own at night, and New Year's Day. The other public
# holidays run a plain Sunday, which DELFI has right; Carnival and Easter 2027 were the same in both feeds in December 2026.
SPECIAL_DAYS = {"1224", "1231", "0101"}
# On any other day only lines DELFI lost altogether come from the VRS, of at least this many trips: DELFI's GTFS-RT knows a trip by
# DELFI's id, so replacing one costs it that realtime.
LOST_LINE_TRIPS = 50
# A VRS day with less than this share of DELFI's trips is taken for a gap in the VRS feed, not for a special timetable; so is a
# single line, if the VRS usually has as few of it.
MIN_SHARE = 0.6
# On-demand taxi buses, which the VRS feed leaves out: DELFI's stay.
ON_DEMAND = "715"
DAYS_BACK, DAYS_AHEAD = 8, 60
# The check: an operator this large has not stopped for a day by itself, and this much of its trips differing is worth a look.
REPORT_TRIPS = 100
REPORT_SHARE = 0.1
SPECIAL = "special timetable"
# Of every id made here.
PREFIX = "vrs-"
REGION = "de:vrs:"


class Route(NamedTuple):
    agency: str
    key: str
    line: str
    kind: str


class Trip(NamedTuple):
    route: str
    service: str
    headsign: str


class Ride(NamedTuple):
    """When a trip starts, in minutes of its service day, and its stations, each with the minutes from the start to its arrival
    and departure. Two trips with the same ride on the same day are one, whatever their ids, lines and operators."""

    start: int
    calls: tuple[tuple[str, int, int], ...]


@dataclass
class Timetable:
    """What the comparison needs of a feed: its operators and routes, on which days of the window each service runs, how many trips each route
    has per service, and the region's trips."""

    agencies: dict[str, str]
    routes: dict[str, Route]
    services: dict[str, frozenset[str]]
    counts: collections.Counter[tuple[str, str]]
    trips: dict[str, Trip]

    def per_day(self, by: str) -> dict[str, dict[str, collections.Counter[str]]]:
        """Trips per operator, day and "line" or line "key", without on-demand ones."""
        found: dict[str, dict[str, collections.Counter[str]]] = collections.defaultdict(
            lambda: collections.defaultdict(collections.Counter)
        )
        for (route, service), count in self.counts.items():
            if self.routes[route].kind != ON_DEMAND:
                for day in self.services.get(service, ()):
                    found[self.routes[route].agency][day][getattr(self.routes[route], by)] += count
        return found


@dataclass
class Patch:
    """What delfi_feed changes while it copies DELFI's tables: another service for single trips, and rows to append per table, as
    dicts by column."""

    services: dict[str, str] = field(default_factory=dict)
    added: dict[str, list[dict[str, str]]] = field(default_factory=lambda: collections.defaultdict(list))
    report: dict[str, Any] = field(default_factory=dict)

    def changes(self) -> bool:
        return bool(self.services or any(self.added.values()))

    def give_up(self, error: Exception) -> None:
        """Leaves DELFI's timetable as it is, and says why."""
        if not isinstance(error, Rejected):
            traceback.print_exception(error)
        self.services.clear()
        self.added.clear()
        problem = f"{type(error).__name__}: {error}; every operator keeps DELFI's timetable"
        self.report = {"problem": problem, "vanished": self.report.get("vanished", {})}

    def touches(self, name: str) -> bool:
        return bool(self.added.get(name)) or (name == "trips.txt" and bool(self.services))

    def rows(self, name: str, header: list[str], rows: Iterable[list[str]]) -> Iterator[list[str]]:
        if name == "trips.txt" and self.services:
            trip, service = header.index("trip_id"), header.index("service_id")
            for row in rows:
                if len(row) > max(trip, service):
                    row[service] = self.services.get(row[trip], row[service])
                yield row
        else:
            yield from rows
        for added in self.added.get(name, ()):
            yield [added.get(column, "") for column in header]


def day_name(day: date) -> str:
    return day.strftime("%Y%m%d")


def is_day(value: str) -> bool:
    try:
        return day_name(feeds.gtfs_day(value)) == value
    except ValueError:
        return False


def next_to(day: str) -> list[str]:
    """The day with the one before and after: a trip at 24:30 may be one at 00:30 of the next service day in the other feed."""
    return [day_name(feeds.gtfs_day(day) + timedelta(days=offset)) for offset in (-1, 0, 1)]


def station(stop: str) -> str:
    return ":".join(stop.split(":")[:3])


MAY_LACK = {"trip_headsign", "stop_headsign", "pickup_type", "drop_off_type", "platform_code"}


def columns(feed: zipfile.ZipFile, name: str, *wanted: str, only: Container[str] | None = None) -> Iterator[list[str]]:
    """The wanted columns of a table, "" for one of MAY_LACK it does not have; with only, of the rows whose first wanted column is in
    it, which spares a list for each of DELFI's many stop times."""
    rows = feeds.csv_rows(feed, name)
    header: list[str] = next(rows, [])
    if lost := [column for column in wanted if column not in header and column not in MAY_LACK]:
        raise Rejected(f"{name} has no {', '.join(lost)}")
    places = [header.index(column) if column in header else None for column in wanted]
    for row in rows:
        if only is not None and (places[0] is None or places[0] >= len(row) or row[places[0]] not in only):
            continue
        yield ["" if place is None or place >= len(row) else row[place] for place in places]


CALENDAR = ("service_id", "start_date", "end_date", *feeds.WEEKDAYS)
CALENDAR_DATES = ("service_id", "date", "exception_type")


def running_days(calendar: Iterable[list[str]], exceptions: Iterable[list[str]], days: list[date]) -> dict[str, frozenset[str]]:
    found: dict[str, set[str]] = collections.defaultdict(set)
    names = {day_name(day): day.weekday() for day in days}
    for service, first, last, *weekdays in calendar:
        found[service].update(day for day, weekday in names.items() if first <= day <= last and weekdays[weekday] == "1")
    for service, day, kind in exceptions:
        if not re.fullmatch(r"\d{8}", day) or kind not in ("1", "2"):
            raise Rejected(f"calendar_dates.txt has the unknown date or type {day!r}, {kind!r}")
        if day in names:
            (found[service].add if kind == "1" else found[service].discard)(day)
    return {service: frozenset(running) for service, running in found.items()}


def read(feed: zipfile.ZipFile, days: list[date]) -> Timetable:
    agencies = dict(columns(feed, "agency.txt", "agency_id", "agency_name"))
    routes = {
        # DELFI's route ids of the VRS region are the VRS' own with the route type appended.
        route: Route(agencies.get(agency, ""), re.sub(r"_\w+$", "", route) if route.startswith(REGION) else route, line, kind)
        for route, agency, line, kind in columns(feed, "routes.txt", "route_id", "agency_id", "route_short_name", "route_type")
    }
    region = {route for route, value in routes.items() if route.startswith(REGION) or value.agency in OPERATORS}
    counts: collections.Counter[tuple[str, str]] = collections.Counter()
    trips = {}
    for trip, route, service, headsign in columns(feed, "trips.txt", "trip_id", "route_id", "service_id", "trip_headsign"):
        if any(value.startswith(PREFIX) for value in (trip, route, service)):
            raise Rejected(f"the feed has ids that start with {PREFIX}")
        if route in routes:
            counts[route, service] += 1
            if route in region and routes[route].kind != ON_DEMAND:
                trips[trip] = Trip(route, service, headsign)
    names = feed.namelist()
    calendar = columns(feed, "calendar.txt", *CALENDAR) if "calendar.txt" in names else ()
    exceptions = columns(feed, "calendar_dates.txt", *CALENDAR_DATES) if "calendar_dates.txt" in names else ()
    return Timetable(agencies, routes, running_days(calendar, exceptions, days), counts, trips)


STOP_TIME = ("trip_id", "arrival_time", "departure_time", "stop_id", "stop_sequence", "stop_headsign", "pickup_type", "drop_off_type")


def rides(rows: Iterable[list[str]], trips: Iterable[str]) -> dict[str, Ride]:
    """The ride of each trip from rows of STOP_TIME; Rejected when a trip has none that a planner could follow."""
    calls: dict[str, list[tuple[str, int, int]]] = collections.defaultdict(list)
    last: dict[str, int] = {}
    for trip, arrival, departure, stop, sequence, *_ in rows:
        times = minutes(arrival), minutes(departure)
        if (calls[trip] and (int(sequence) <= last[trip] or times[0] < calls[trip][-1][2])) or times[1] < times[0]:
            raise Rejected(f"the stop times of trip {trip} are out of order")
        last[trip] = int(sequence)
        calls[trip].append((station(stop), *times))
    # Thousands of trips share a few courses.
    shared: dict[Any, Any] = {}
    found = {}
    for trip in trips:
        if len(calls.get(trip, ())) < 2:
            raise Rejected(f"trip {trip} has no two stops")
        start = calls[trip][0][2]
        course = tuple((place, arrival - start, departure - start) for place, arrival, departure in calls.pop(trip))
        found[trip] = Ride(start, shared.setdefault(course, course))
    return found


@functools.cache
def midnight(day: str) -> int:
    """In minutes since the calendar began, so that 24:30 is 00:30 of the next service day."""
    return int(feeds.gtfs_day(day).toordinal()) * 1440


# When, in minutes since the calendar began, and along which stations a trip runs.
Moment = tuple[int, tuple[tuple[str, int, int], ...]]


def at(day: str, ride: Ride) -> Moment:
    return midnight(day) + ride.start, ride.calls


@dataclass
class Side:
    """One feed's trips around the days in question."""

    timetable: Timetable
    rides: dict[str, Ride]
    on: dict[str, list[str]]

    def route(self, trip: str) -> Route:
        return self.timetable.routes[self.timetable.trips[trip].route]

    def of(self, agency: str, day: str, lines: Container[str] | None) -> list[str]:
        routes = ((trip, self.route(trip)) for trip in self.on.get(day, ()))
        return [trip for trip, route in routes if route.agency == agency and (lines is None or route.line in lines)]

    def split(self, trips: Iterable[str], routes: Container[str]) -> tuple[list[str], list[str]]:
        """The trips on these routes, and the others."""
        parts: tuple[list[str], list[str]] = [], []
        for trip in trips:
            parts[self.timetable.trips[trip].route not in routes].append(trip)
        return parts

    def lacking(self, other: "Side", agency: str, day: str, lines: Container[str] | None) -> list[str]:
        """The operator's trips on the day whose ride the other feed does not have."""
        there = {at(each, other.rides[trip]) for each in next_to(day) for trip in other.on.get(each, ())}
        return [trip for trip in self.of(agency, day, lines) if at(day, self.rides[trip]) not in there]


def side(feed: zipfile.ZipFile, timetable: Timetable, days: set[str]) -> Side:
    on = collections.defaultdict(list)
    for trip, value in timetable.trips.items():
        for day in timetable.services.get(value.service, frozenset()) & days:
            on[day].append(trip)
    wanted = {trip for trips in on.values() for trip in trips}
    return Side(timetable, rides(columns(feed, "stop_times.txt", *STOP_TIME, only=wanted), wanted), on)


# Per operator and day to take from the VRS the lines DELFI lost, or None on a special day.
Chosen = dict[str, dict[str, set[str] | None]]
# Per operator and day the trips.
Trips = dict[tuple[str, str], list[str]]
# Per operator and special day the routes of both feeds whose trips stay DELFI's.
Kept = dict[tuple[str, str], set[str]]


def days_to_replace(delfi: Timetable, vrs: Timetable, first: str) -> tuple[Chosen, list[str]]:
    """The days whose service comes from the VRS, and why a due day was left with DELFI."""
    ours, theirs = delfi.per_day("line"), vrs.per_day("line")
    # A trip lost from the file with its stop times leaves at most its service behind: whose it was, nobody knows.
    used = {service for _, service in vrs.counts}
    empty = {day: service for service, days in sorted(vrs.services.items()) if service not in used for day in days}
    chosen: Chosen = {}
    refused = []
    for operator, (vrs_name, lines) in OPERATORS.items():
        chosen[operator] = {}
        for day in sorted(set(ours[operator]) | set(theirs[vrs_name])):
            before, after = ours[operator][day], theirs[vrs_name][day]
            lost = set() if lines else {line for line, count in after.items() if count >= LOST_LINE_TRIPS and not before[line]}
            special = day[4:] in SPECIAL_DAYS
            if day < first or not (special or lost):
                continue
            if after.total() < MIN_SHARE * before.total():
                refused.append(kept(operator, day, f"VRS has {after.total()} trips, DELFI {before.total()}"))
            elif day in empty:
                refused.append(kept(operator, day, f"the VRS feed has no trips for service {empty[day]} of that day"))
            else:
                chosen[operator][day] = None if special else lost
    return chosen, refused


def usual_gaps(delfi: Timetable, vrs: Timetable, chosen: Chosen) -> tuple[Kept, list[str]]:
    """The lines the VRS has far fewer trips of than DELFI on a special day, and on most days, and why: it leaves out about every
    second trip of Bonn's line 63. Fewer trips on that day alone are a special timetable. A line counts as the same with the same
    route id or name: DELFI calls the VRS' N3 "E", and an id may change."""
    ours, theirs, named = delfi.per_day("key"), vrs.per_day("key"), vrs.per_day("line")
    lines: Kept = {}
    reasons = []
    for operator, days in chosen.items():
        vrs_name, only = OPERATORS[operator]
        names = {route.key: route.line for route in delfi.routes.values() if route.agency == operator}
        for key, line in sorted(names.items()):
            # On each day DELFI runs the line: how many trips the VRS has, and how many DELFI.
            trips = {
                day: (max(theirs[vrs_name][day][key], named[vrs_name][day][line]), count)
                for day, per_line in ours[operator].items()
                if (count := per_line[key])
            }
            normal = [there / here for day, (there, here) in trips.items() if day[4:] not in SPECIAL_DAYS]
            if (only is not None and line not in only) or not normal or statistics.median(normal) >= MIN_SHARE:
                continue
            for day, lost in days.items():
                there, here = trips.get(day, (0, 0))
                # Without a single trip in the VRS nothing tells whether it has the line under another name: see faults.
                if lost is None and 0 < there < MIN_SHARE * here:
                    lines.setdefault((operator, day), set()).update(
                        name
                        for timetable, agency in ((delfi, operator), (vrs, vrs_name))
                        for name, route in timetable.routes.items()
                        if route.agency == agency and (route.key == key or (timetable is vrs and route.line == line))
                    )
                    reasons.append(kept(operator, day, f"line {line}: VRS has {there} trips, DELFI {here}, and as few on most days"))
    return lines, reasons


def kept(operator: str, day: str, reason: str) -> str:
    return f"{operator} {day}: {reason}; kept DELFI's"


def exchange(delfi: Side, vrs: Side, chosen: Chosen, gaps: Kept) -> tuple[Trips, Trips]:
    """DELFI's trips that go, on special days only, and the VRS' trips that come: those whose ride the other feed lacks. All others
    stay DELFI's, with its realtime and its through rides from one trip into the next, and so do all of the lines in gaps."""
    going, coming = {}, {}
    for operator, days in chosen.items():
        vrs_name, lines = OPERATORS[operator]
        for day, lost in days.items():
            stay = gaps.get((operator, day), ())
            going[operator, day] = delfi.split(delfi.lacking(vrs, operator, day, lines), stay)[1] if lost is None else []
            coming[operator, day] = vrs.split(vrs.lacking(delfi, vrs_name, day, lines if lost is None else lost), stay)[1]
    return going, coming


def per_trip(trips: Trips) -> dict[str, frozenset[str]]:
    """The days of each trip."""
    found = collections.defaultdict(set)
    for (_, day), each in trips.items():
        for trip in each:
            found[trip].add(day)
    return {trip: frozenset(days) for trip, days in found.items()}


class Services:
    """Ids for new services, one per distinct value."""

    def __init__(self, prefix: str) -> None:
        self.prefix = prefix
        self.ids: dict[Any, str] = {}

    def of(self, value: Any) -> str:
        return self.ids.setdefault(value, f"{self.prefix}{len(self.ids) + 1}")


def without(delfi_feed: zipfile.ZipFile, delfi: Timetable, going: Trips, patch: Patch) -> None:
    """DELFI's trips that go on some days get a copy of their service that leaves these days out."""
    copies = Services(f"{PREFIX}without-")
    for trip, days in per_trip(going).items():
        patch.services[trip] = copies.of((delfi.trips[trip].service, days))
    originals = collections.defaultdict(list)
    for (service, days), copy in copies.ids.items():
        originals[service].append((days, copy))
    if "calendar.txt" in delfi_feed.namelist():
        for row in feeds.dict_rows(delfi_feed, "calendar.txt"):
            for _, copy in originals.get(row["service_id"], ()):
                patch.added["calendar.txt"].append({**row, "service_id": copy})
    for row in feeds.dict_rows(delfi_feed, "calendar_dates.txt") if originals else ():
        for days, copy in originals.get(row["service_id"], ()):
            if row["date"] not in days:
                patch.added["calendar_dates.txt"].append({**row, "service_id": copy})
    for (_, days), copy in copies.ids.items():
        patch.added["calendar_dates.txt"] += [{"service_id": copy, "date": day, "exception_type": "2"} for day in sorted(days)]


def take(delfi_feed: zipfile.ZipFile, vrs_feed: zipfile.ZipFile, delfi: Timetable, vrs: Timetable, coming: Trips, patch: Patch) -> None:
    """The VRS' trips that come, on DELFI's routes and stops: one line stays one line, and changes at a stop stay the same."""
    operators = {operator.vrs: name for name, operator in OPERATORS.items()}
    agency_ids = {name: key for key, name in delfi.agencies.items()}
    # By name, not by id: DELFI calls the route of Bonn's N3 "E" and that of the 537 "536".
    known = {(route.agency, route.line, route.kind): name for name, route in delfi.routes.items()}
    services, names, used = Services(f"{PREFIX}on-"), {}, set()
    for number, (trip, days) in enumerate(per_trip(coming).items(), 1):
        route, _, headsign = vrs.trips[trip]
        agency, key, line, kind = vrs.routes[route]
        operator = operators[agency]
        ours = known.get((operator, line, kind))
        if ours is None:
            ours = known[operator, line, kind] = f"{PREFIX}{key}_{kind}"
            patch.added["routes.txt"].append(
                {"route_id": ours, "agency_id": agency_ids[operator], "route_short_name": line, "route_type": kind}
            )
        names[trip] = f"{PREFIX}{number}"
        patch.added["trips.txt"].append(
            {"route_id": ours, "service_id": services.of(days), "trip_id": names[trip], "trip_headsign": headsign}
        )
    for row in columns(vrs_feed, "stop_times.txt", *STOP_TIME, only=names):
        patch.added["stop_times.txt"].append({**dict(zip(STOP_TIME, row)), "trip_id": names[row[0]]})
        used.add(row[STOP_TIME.index("stop_id")])
    patch.added["calendar_dates.txt"] += [
        {"service_id": service, "date": day, "exception_type": "1"} for days, service in services.ids.items() for day in sorted(days)
    ]
    patch.added["stops.txt"] += missing_stops(delfi_feed, vrs_feed, used)


def missing_stops(delfi_feed: zipfile.ZipFile, vrs_feed: zipfile.ZipFile, used: set[str]) -> list[dict[str, str]]:
    """The few platforms DELFI does not list, named like DELFI's other stops of their station so that MOTIS groups them."""
    listed = dict(columns(delfi_feed, "stops.txt", "stop_id", "stop_name"))
    missing = used - set(listed)
    stations = {station(stop) for stop in missing}
    names = {station(stop): name for stop, name in listed.items() if station(stop) in stations}
    added = []
    for stop, name, lat, lon, platform in columns(vrs_feed, "stops.txt", "stop_id", "stop_name", "stop_lat", "stop_lon", "platform_code"):
        if stop in missing:
            if not (-90 <= float(lat) <= 90 and -180 <= float(lon) <= 180):
                raise Rejected(f"stop {stop} lies nowhere")
            place = {"stop_lat": lat, "stop_lon": lon, "location_type": "0", "platform_code": platform}
            added.append({"stop_id": stop, "stop_name": names.get(station(stop), name), **place})
    if len(added) < len(missing):
        raise Rejected("VRS trips call at stops the VRS does not list")
    return added


def faults(delfi: Side, vrs: Side, patch: Patch, chosen: Chosen, gaps: Kept, days: list[date]) -> dict[tuple[str, str], str]:
    """What is wrong with the timetable the patch leaves, per operator and day, read from the patch's own rows and not from how
    trips were chosen: a line leaves a stop in one direction more often at one time than in either feed, a line of DELFI's has no
    trip left, trips of the VRS are missing, or on a special day trips are left that it does not have; of the lines in gaps, DELFI's
    trips count instead of the VRS'."""

    def table(name: str, wanted: Iterable[str]) -> Iterator[list[str]]:
        return ([row.get(column, "") for column in wanted] for row in patch.added.get(name, ()))

    timetable = delfi.timetable
    routes = {name: (route.agency, route.line) for name, route in timetable.routes.items()}
    for route, agency, line in table("routes.txt", ("route_id", "agency_id", "route_short_name")):
        routes[route] = timetable.agencies[agency], line
    services = timetable.services | running_days(table("calendar.txt", CALENDAR), table("calendar_dates.txt", CALENDAR_DATES), days)
    old = {trip: (*routes[value.route], value.service) for trip, value in timetable.trips.items() if trip in delfi.rides}
    new = {trip: (*routes[route], service) for trip, route, service in table("trips.txt", ("trip_id", "route_id", "service_id"))}
    left = {trip: (agency, line, patch.services.get(trip, service)) for trip, (agency, line, service) in old.items()} | new
    after = delfi.rides | rides(table("stop_times.txt", STOP_TIME), new)

    def leaving(line: str, day: str, ride: Ride) -> tuple[str, str, str, int]:
        return line, ride.calls[0][0], ride.calls[1][0], midnight(day) + ride.start

    suspects = {
        leaving(line, day, after[trip]): (agency, day) for trip, (agency, line, service) in new.items() for day in services[service]
    }

    def often(trips: dict[str, tuple[str, str, str]], of: dict[str, Ride], running: dict[str, frozenset[str]]) -> Any:
        return collections.Counter(
            key
            for trip, (_, line, service) in trips.items()
            for day in running.get(service, ())
            if (key := leaving(line, day, of[trip])) in suspects
        )

    theirs = {trip: ("", vrs.route(trip).line, vrs.timetable.trips[trip].service) for trip in vrs.rides}
    in_delfi, in_vrs = often(old, delfi.rides, timetable.services), often(theirs, vrs.rides, vrs.timetable.services)
    found = {}
    for key, count in often(left, after, services).items():
        if count > max(1, in_delfi[key], in_vrs[key]):
            line, stop, _, start = key
            found[suspects[key]] = f"line {line} would leave {stop} {count} times at {start % 1440 // 60:02}:{start % 60:02}"
    before: dict[tuple[str, str], set[str]] = collections.defaultdict(set)
    remaining: dict[tuple[str, str], set[str]] = collections.defaultdict(set)
    for trips, running, lines in ((old, timetable.services, before), (left, services, remaining)):
        for agency, line, service in trips.values():
            for day in running.get(service, ()):
                lines[agency, day].add(line)
    for operator, chosen_days in chosen.items():
        for day in chosen_days:
            if gone := before[operator, day] - remaining[operator, day]:
                found[operator, day] = f"line {', '.join(sorted(gone))} would have no trip"
    result: dict[str, list[tuple[str, str, Moment]]] = collections.defaultdict(list)
    for trip, (agency, line, service) in left.items():
        for day in services.get(service, ()):
            result[day].append((agency, line, at(day, after[trip])))
    for operator, chosen_days in chosen.items():
        vrs_name, lines = OPERATORS[operator]
        for day, lost in chosen_days.items():
            runs = {moment for each in next_to(day) for *_, moment in result[each]}
            promised = {at(each, vrs.rides[trip]) for each in next_to(day) for trip in vrs.on.get(each, ())}
            stay = gaps.get((operator, day), ())
            ours = {at(day, delfi.rides[trip]) for trip in delfi.split(delfi.of(operator, day, lines), stay)[0]}
            due = vrs.split(vrs.of(vrs_name, day, lines if lost is None else lost), stay)[1]
            missing = sum(at(day, vrs.rides[trip]) not in runs for trip in due) + len(ours - runs)
            others = [moment for agency, line, moment in result[day] if agency == operator and (lines is None or line in lines)]
            surplus = sum(moment not in promised and moment not in ours for moment in others) if lost is None else 0
            if missing or surplus:
                found.setdefault((operator, day), f"{missing} trips of the VRS are missing and {surplus} it does not have are left")
    return found


def check_whole(feed: zipfile.ZipFile, routes: Container[str]) -> None:
    """Rejects a feed that lost rows: each trip with stop times, and each route and service with trips must be listed. A service that
    calendar_dates.txt only takes days from has lost its row in calendar.txt."""
    names = feed.namelist()
    services = set()
    for service, first, last in columns(feed, "calendar.txt", *CALENDAR[:3]) if "calendar.txt" in names else ():
        if not (is_day(first) and is_day(last) and first <= last):
            raise Rejected(f"calendar.txt has service {service} run from {first!r} to {last!r}")
        services.add(service)
    if "calendar_dates.txt" in names:
        services |= {service for service, _, kind in columns(feed, "calendar_dates.txt", *CALENDAR_DATES) if kind == "1"}
    if undefined := {service for (service,) in columns(feed, "trips.txt", "service_id")} - services:
        raise Rejected(f"{len(undefined)} services with trips are missing in the calendar")
    trips = dict(columns(feed, "trips.txt", "trip_id", "route_id"))
    if homeless := sum(route not in routes for route in trips.values()):
        raise Rejected(f"{homeless} trips run on routes missing in routes.txt")
    if unknown := {trip for (trip,) in columns(feed, "stop_times.txt", "trip_id")} - trips.keys():
        raise Rejected(f"{len(unknown)} trips with stop times are missing in trips.txt")


def from_vrs(delfi_feed: zipfile.ZipFile, delfi: Timetable, path: Path, days: list[date], first: str) -> Patch:
    with zipfile.ZipFile(path) as vrs_feed:
        if sum(member.file_size for member in vrs_feed.infolist()) > VRS_MAX_BYTES:
            raise Rejected(f"it unpacks to more than {VRS_MAX_BYTES} bytes")
        vrs = read(vrs_feed, days)
        check_whole(vrs_feed, vrs.routes)
        chosen, refused = days_to_replace(delfi, vrs, first)
        gaps, reasons = usual_gaps(delfi, vrs, chosen)
        refused += reasons
        around = {each for by_day in chosen.values() for day in by_day for each in next_to(day)}
        patch = Patch()
        going: Trips = {}
        coming: Trips = {}
        if around:
            if "calendar_dates.txt" not in delfi_feed.namelist():
                raise Rejected("DELFI has no calendar_dates.txt to change")
            ours, theirs = side(delfi_feed, delfi, around), side(vrs_feed, vrs, around)
            wrong = None
            while wrong is None or wrong:
                patch = Patch()
                going, coming = exchange(ours, theirs, chosen, gaps)
                without(delfi_feed, delfi, going, patch)
                take(delfi_feed, vrs_feed, delfi, vrs, coming, patch)
                wrong = faults(ours, theirs, patch, chosen, gaps, days)
                for (operator, day), reason in wrong.items():
                    refused.append(kept(operator, day, reason))
                    del chosen[operator][day]
    replaced: dict[str, dict[str, Any]] = {}
    for operator, day in going:
        gone, come = going[operator, day], coming[operator, day]
        if gone or come:
            lost = chosen[operator][day]
            replaced.setdefault(operator, {})[day] = {
                "reason": SPECIAL if lost is None else f"DELFI lacks line {', '.join(sorted(lost))}",
                "lines": sorted({ours.route(trip).line for trip in gone} | {theirs.route(trip).line for trip in come}),
                "removed": len(gone),
                "added": len(come),
            }
    patch.report = {"replaced": replaced, "refused": refused, "deviating": deviating(delfi, vrs, replaced, first)}
    return patch


def vanished(delfi: Timetable, first: str) -> dict[str, list[str]]:
    """Operators without a single trip on a day although they run on the Sundays before and after it and on most days of the same
    weekday."""
    totals: dict[str, collections.Counter[str]] = collections.defaultdict(collections.Counter)
    for (route, service), count in delfi.counts.items():
        for day in delfi.services.get(service, ()):
            totals[delfi.routes[route].agency][day] += count
    days = sorted({day for each in totals.values() for day in each})
    # Parsed once: there are hundreds of operators.
    dates = {day: feeds.gtfs_day(day) for day in days}
    found = {}
    for agency, per_day in totals.items():
        gaps = []
        for day in days:
            if day < first or per_day[day]:
                continue
            at = dates[day]
            sunday = at - timedelta(days=at.isoweekday() % 7 or 7)
            around = day_name(sunday), day_name(sunday + timedelta(days=14 if at.isoweekday() == 7 else 7))
            weekday = [per_day[each] > 0 for each in days if dates[each].weekday() == at.weekday()]
            if sum(weekday) * 2 <= len(weekday):
                continue
            if all(per_day[each] >= REPORT_TRIPS for each in around):
                gaps.append(day)
        if gaps:
            found[agency] = gaps
    return found


def deviating(delfi: Timetable, vrs: Timetable, replaced: dict[str, dict[str, Any]], first: str) -> dict[str, dict[str, list[int]]]:
    """Per operator the days on which its trips in DELFI and VRS differ much more than they usually do, with both numbers. The usual
    difference counts as known: the VRS leaves out some lines of some operators."""
    ours = delfi.per_day("key")
    theirs: dict[str, collections.Counter[str]] = collections.defaultdict(collections.Counter)
    for days in vrs.per_day("key").values():
        for day, lines in days.items():
            theirs[day].update(lines)
    shared = set().union(*theirs.values()) if theirs else set()
    found: dict[str, dict[str, list[int]]] = {}
    for agency, days in ours.items():
        keys = {key for lines in days.values() for key in lines} & shared
        shares, numbers = {}, {}
        for day in sorted(theirs) if keys else ():
            pairs = [(days[day][key] if day in days else 0, theirs[day][key]) for key in keys]
            numbers[day] = [sum(pair[0] for pair in pairs), sum(pair[1] for pair in pairs)]
            if max(numbers[day]):
                shares[day] = sum(abs(a - b) for a, b in pairs) / max(numbers[day])
        usual = statistics.median(shares.values()) if shares else 0
        striking = {
            day: numbers[day]
            for day, share in shares.items()
            if day >= first and day not in replaced.get(agency, {}) and share > usual + REPORT_SHARE and max(numbers[day]) >= REPORT_TRIPS
        }
        if striking:
            found[agency] = striking
    return found


def prepare(folder: Path, today: date, sources: dict[str, Any]) -> Patch:
    """The changes for the DELFI feed in folder, and the report: what was replaced and what looks wrong. Whatever goes wrong here,
    DELFI's timetable stays as it is and the report names it; a broken DELFI feed is rejected by delfi_feed, which reads it next."""
    days = [today + timedelta(days=offset) for offset in range(-DAYS_BACK, DAYS_AHEAD)]
    # Yesterday's service day still runs in the night.
    first = day_name(today - timedelta(days=1))
    gaps: dict[str, list[str]] = {}
    try:
        with zipfile.ZipFile(folder / feeds.DELFI_SOURCE) as delfi_feed:
            delfi = read(delfi_feed, days)
            gaps = vanished(delfi, first)
            path, modified = folder / feeds.VRS_SOURCE, sources.get(feeds.VRS_SOURCE, {}).get("lastModified")
            if not path.exists():
                raise Rejected("the VRS feed was not downloaded")
            if modified and today - (published := parsedate_to_datetime(modified).date()) > VRS_MAX_AGE:
                raise Rejected(f"the VRS feed of {published} is too old")
            patch = from_vrs(delfi_feed, delfi, path, days, first)
    except Exception as error:
        patch = Patch()
        patch.give_up(error)
    patch.report["vanished"] = gaps
    return patch


def report_lines(report: dict[str, Any]) -> list[str]:
    lines = [f"Timetable check: {report['problem']}"] if report.get("problem") else []
    lines += [f"Timetable check: {each}" for each in report.get("refused", ())]
    for operator, days in report.get("replaced", {}).items():
        reasons: dict[str, list[str]] = collections.defaultdict(list)
        for day, value in days.items():
            reasons[value["reason"]].append(f"{day} (-{value['removed']} +{value['added']} trips)")
        lines += [f"From VRS: {operator}, {reason}: {', '.join(each)}" for reason, each in reasons.items()]
    lines += [f"Timetable check: {operator} has no trips on {', '.join(days)}" for operator, days in report.get("vanished", {}).items()]
    for operator, days in report.get("deviating", {}).items():
        numbers = ", ".join(f"{day} ({ours}/{theirs})" for day, (ours, theirs) in days.items())
        lines.append(f"Timetable check: {operator} differs between DELFI and VRS on {numbers}")
    return lines
