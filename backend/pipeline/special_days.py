"""Days on which DELFI's timetable is wrong for an operator although the operator's own association publishes the right one: the
service of these days is taken from the VRS feed, and what still looks wrong is reported. Nothing here ever stops an update."""

import collections
import csv
import itertools
import re
import statistics
import zipfile
import zlib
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


class Operator(NamedTuple):
    vrs: str
    # Only these lines, where the VRS names or covers the operator's other lines differently; None: all of them.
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
# holidays run a plain Sunday, which DELFI has right.
SPECIAL_DAYS = {"1224", "1231", "0101"}
# On any other day only lines DELFI lost altogether come from the VRS, of at least this many trips: DELFI's GTFS-RT knows a trip by
# DELFI's id, so replacing one costs it that realtime.
LOST_LINE_TRIPS = 50
# A VRS day with less than this share of DELFI's trips is taken for a gap in the VRS feed, not for a special timetable.
MIN_SHARE = 0.6
# On-demand taxi buses, which the VRS feed leaves out: DELFI's stay.
ON_DEMAND = "715"
DAYS_BACK, DAYS_AHEAD = 8, 60
# The check: an operator this large has not stopped for a day by itself, and this much of its trips differing is worth a look.
REPORT_TRIPS = 100
REPORT_SHARE = 0.1
SPECIAL = "special timetable"
UNREADABLE = (OSError, EOFError, KeyError, ValueError, IndexError, csv.Error, zipfile.BadZipFile, zlib.error, Rejected)


class Route(NamedTuple):
    agency: str
    key: str
    line: str
    kind: str


class Trip(NamedTuple):
    route: str
    service: str
    headsign: str


@dataclass
class Timetable:
    """What the comparison needs of a feed: its routes, on which days of the window each service runs, how many trips each route
    has per service, and the trips of the operators in question."""

    routes: dict[str, Route]
    services: dict[str, frozenset[str]]
    counts: collections.Counter[tuple[str, str]]
    trips: dict[str, Trip]

    def per_day(self) -> dict[str, dict[str, collections.Counter[str]]]:
        """Trips per operator, day and line key, without on-demand ones."""
        found: dict[str, dict[str, collections.Counter[str]]] = collections.defaultdict(
            lambda: collections.defaultdict(collections.Counter)
        )
        for (route, service), count in self.counts.items():
            agency, key, _, kind = self.routes[route]
            if kind != ON_DEMAND:
                for day in self.services.get(service, ()):
                    found[agency][day][key] += count
        return found


@dataclass
class Patch:
    """What delfi_feed changes while it copies DELFI's tables: another service for trips by route and service, and rows to append
    per table, as dicts by column."""

    services: dict[tuple[str, str], str] = field(default_factory=dict)
    added: dict[str, list[dict[str, str]]] = field(default_factory=lambda: collections.defaultdict(list))
    report: dict[str, Any] = field(default_factory=dict)

    def touches(self, name: str) -> bool:
        return bool(self.added.get(name)) or (name == "trips.txt" and bool(self.services))

    def rows(self, name: str, header: list[str], rows: Iterable[list[str]]) -> Iterator[list[str]]:
        if name == "trips.txt" and self.services:
            route, service = header.index("route_id"), header.index("service_id")
            for row in rows:
                if len(row) > max(route, service):
                    row[service] = self.services.get((row[route], row[service]), row[service])
                yield row
        else:
            yield from rows
        for added in self.added.get(name, ()):
            yield [added.get(column, "") for column in header]


def day_name(day: date) -> str:
    return day.strftime("%Y%m%d")


def columns(feed: zipfile.ZipFile, name: str, *wanted: str, only: Container[str] | None = None) -> Iterator[list[str]]:
    """The wanted columns of a table, "" for one it does not have; with only, of the rows whose first wanted column is in it,
    which spares a list for each of DELFI's many stop times."""
    rows = feeds.csv_rows(feed, name)
    header: list[str] = next(rows, [])
    places = [header.index(column) if column in header else None for column in wanted]
    for row in rows:
        if only is not None and (places[0] is None or places[0] >= len(row) or row[places[0]] not in only):
            continue
        yield ["" if place is None or place >= len(row) else row[place] for place in places]


def running_days(feed: zipfile.ZipFile, days: list[date]) -> dict[str, frozenset[str]]:
    found: dict[str, set[str]] = collections.defaultdict(set)
    names = {day_name(day): day.weekday() for day in days}
    if "calendar.txt" in feed.namelist():
        for service, first, last, *weekdays in columns(feed, "calendar.txt", "service_id", "start_date", "end_date", *feeds.WEEKDAYS):
            found[service].update(day for day, weekday in names.items() if first <= day <= last and weekdays[weekday] == "1")
    if "calendar_dates.txt" in feed.namelist():
        for service, day, kind in columns(feed, "calendar_dates.txt", "service_id", "date", "exception_type"):
            if day in names:
                (found[service].add if kind == "1" else found[service].discard)(day)
    return {service: frozenset(running) for service, running in found.items()}


def read(feed: zipfile.ZipFile, days: list[date], operators: set[str]) -> Timetable:
    agencies = dict(columns(feed, "agency.txt", "agency_id", "agency_name"))
    routes = {
        # DELFI's route ids of the VRS region are the VRS' own with the route type appended.
        route: Route(agencies.get(agency, ""), re.sub(r"_\w+$", "", route) if route.startswith("de:vrs:") else route, line, kind)
        for route, agency, line, kind in columns(feed, "routes.txt", "route_id", "agency_id", "route_short_name", "route_type")
    }
    counts: collections.Counter[tuple[str, str]] = collections.Counter()
    trips = {}
    for trip, route, service, headsign in columns(feed, "trips.txt", "trip_id", "route_id", "service_id", "trip_headsign"):
        if route in routes:
            counts[route, service] += 1
            if routes[route].agency in operators and routes[route].kind != ON_DEMAND:
                trips[trip] = Trip(route, service, headsign)
    return Timetable(routes, running_days(feed, days), counts, trips)


Times = dict[str, tuple[int, int]]


def times(rows: Iterable[list[str]]) -> Times:
    """First departure and last arrival of each trip from rows of (trip, arrival, departure, …)."""
    found: Times = {}
    for trip, arrival, departure, *_ in rows:
        if arrival and departure:
            first, last = found.get(trip, (1 << 30, -1))
            found[trip] = min(first, minutes(departure)), max(last, minutes(arrival))
    return found


Signatures = dict[tuple[str, str, str], collections.Counter[tuple[int, int]]]


def signatures(timetable: Timetable, clock: Times, days: set[str]) -> Signatures:
    """Per operator, day and line key when its trips start and end."""
    found: Signatures = collections.defaultdict(collections.Counter)
    for trip, (route, service, _) in timetable.trips.items():
        agency, key, _, _ = timetable.routes[route]
        for day in timetable.services.get(service, frozenset()) & days if trip in clock else ():
            found[agency, day, key][clock[trip]] += 1
    return found


def carried_by_others(per_day: dict[str, dict[str, collections.Counter[str]]], operator: str, day: str, key: str) -> bool:
    """Whether DELFI has the line that day under another operator's name: it is not lost, and the VRS' trips would double it."""
    return any(key in days[day] for agency, days in per_day.items() if agency != operator and day in days)


# Per operator and day to take from the VRS the line keys DELFI lost, or None on a special day.
Chosen = dict[str, dict[str, set[str] | None]]
Taken = dict[str, set[tuple[str, str]]]


def days_to_replace(delfi: Timetable, vrs: Timetable, first: str) -> tuple[Chosen, list[str]]:
    """The days whose service comes from the VRS, and why a due day was left with DELFI."""
    ours, theirs = delfi.per_day(), vrs.per_day()
    chosen: Chosen = {}
    refused = []
    for operator, (vrs_name, lines) in OPERATORS.items():
        chosen[operator] = {}
        for day in sorted(set(ours[operator]) | set(theirs[vrs_name])):
            before, after = ours[operator][day], theirs[vrs_name][day]
            gone = {key for key, count in after.items() if count >= LOST_LINE_TRIPS and not before[key]}
            lost = set() if lines else {key for key in gone if not carried_by_others(ours, operator, day, key)}
            special = day[4:] in SPECIAL_DAYS
            if day < first or not (special or lost):
                continue
            if after.total() < MIN_SHARE * before.total():
                refused.append(f"{operator} {day}: VRS has {after.total()} trips, DELFI {before.total()}; kept DELFI's")
            else:
                chosen[operator][day] = None if special else lost
    return chosen, refused


def differing(timetable: Timetable, delfi: Signatures, vrs: Signatures, chosen: Chosen, names: dict[str, str]) -> Taken:
    """Per operator the days and line keys to take from the VRS: on a special day those whose trips differ, else the lost ones.
    The others stay DELFI's, with its through rides from one trip into the next and its own realtime."""
    found: Taken = collections.defaultdict(set)
    per_day = timetable.per_day()
    for operator, days in chosen.items():
        vrs_name, lines = OPERATORS[operator]
        keys = {(day, key) for agency, day, key in delfi if agency == operator} | {
            (day, key) for agency, day, key in vrs if agency == vrs_name
        }
        for day, key in keys:
            if day not in days:
                continue
            lost = days[day]
            if lost is None:
                wanted = (
                    (lines is None or names[key] in lines)
                    and delfi.get((operator, day, key)) != vrs.get((vrs_name, day, key))
                    and not carried_by_others(per_day, operator, day, key)
                )
            else:
                wanted = key in lost
            if wanted:
                found[operator].add((day, key))
    return found


class Services:
    """Ids for new services, one per distinct value."""

    def __init__(self, prefix: str) -> None:
        self.prefix = prefix
        self.ids: dict[Any, str] = {}

    def of(self, value: Any) -> str:
        return self.ids.setdefault(value, f"{self.prefix}{len(self.ids) + 1}")


def without(delfi_feed: zipfile.ZipFile, delfi: Timetable, taken: Taken, patch: Patch) -> None:
    """DELFI's trips of the lines and days taken from the VRS get a copy of their service that leaves these days out."""
    copies = Services("without-vrs-")
    for route, service in delfi.counts:
        agency, key, _, kind = delfi.routes[route]
        days = frozenset(day for day in delfi.services.get(service, ()) if (day, key) in taken.get(agency, ()))
        if days and kind != ON_DEMAND:
            patch.services[route, service] = copies.of((service, days))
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


STOP_TIME = ("trip_id", "arrival_time", "departure_time", "stop_id", "stop_sequence", "stop_headsign", "pickup_type", "drop_off_type")


def take(
    delfi_feed: zipfile.ZipFile,
    vrs_feed: zipfile.ZipFile,
    delfi: Timetable,
    vrs: Timetable,
    stop_times: dict[str, list[list[str]]],
    taken: Taken,
    patch: Patch,
) -> None:
    """The VRS' trips of the lines and days taken, on DELFI's routes and stops: one line stays one line, and changes at a stop
    stay the same."""
    operators = {operator.vrs: name for name, operator in OPERATORS.items()}
    agency_ids = {name: key for key, name in columns(delfi_feed, "agency.txt", "agency_id", "agency_name")}
    known = {(route.agency, route.key, route.kind): name for name, route in delfi.routes.items()}
    services, routes, used = Services("vrs-"), {}, set()
    for number, (trip, (route, service, headsign)) in enumerate(vrs.trips.items(), 1):
        agency, key, line, kind = vrs.routes[route]
        operator = operators[agency]
        days = frozenset(day for day in vrs.services.get(service, ()) if (day, key) in taken.get(operator, ()))
        if not days:
            continue
        ours = known.get((operator, key, kind))
        if ours is None:
            ours = f"{key}_{kind}"
            routes[ours] = {"route_id": ours, "agency_id": agency_ids[operator], "route_short_name": line, "route_type": kind}
        name = f"vrs-{number}"
        patch.added["trips.txt"].append({"route_id": ours, "service_id": services.of(days), "trip_id": name, "trip_headsign": headsign})
        for row in stop_times[trip]:
            patch.added["stop_times.txt"].append({**dict(zip(STOP_TIME, row)), "trip_id": name})
            used.add(row[STOP_TIME.index("stop_id")])
    patch.added["routes.txt"] += routes.values()
    patch.added["calendar_dates.txt"] += [
        {"service_id": service, "date": day, "exception_type": "1"} for days, service in services.ids.items() for day in sorted(days)
    ]
    patch.added["stops.txt"] += missing_stops(delfi_feed, vrs_feed, used)


def missing_stops(delfi_feed: zipfile.ZipFile, vrs_feed: zipfile.ZipFile, used: set[str]) -> list[dict[str, str]]:
    """The few platforms DELFI does not list, named like DELFI's other stops of their station so that MOTIS groups them."""

    def station(stop: str) -> str:
        return ":".join(stop.split(":")[:3])

    listed = dict(columns(delfi_feed, "stops.txt", "stop_id", "stop_name"))
    missing = used - set(listed)
    stations = {station(stop) for stop in missing}
    names = {station(stop): name for stop, name in listed.items() if station(stop) in stations}
    added = [
        {"stop_id": stop, "stop_name": names.get(station(stop), name), "stop_lat": lat, "stop_lon": lon, "location_type": "0"}
        for stop, name, lat, lon in columns(vrs_feed, "stops.txt", "stop_id", "stop_name", "stop_lat", "stop_lon")
        if stop in missing
    ]
    if len(added) < len(missing):
        raise Rejected("VRS trips call at stops the VRS does not list")
    return added


def replace(delfi_feed: zipfile.ZipFile, vrs_feed: zipfile.ZipFile, delfi: Timetable, vrs: Timetable, first: str) -> Patch:
    chosen, refused = days_to_replace(delfi, vrs, first)
    days = {day for each in chosen.values() for day in each}
    patch = Patch(report={"replaced": {}, "refused": refused})
    if not days:
        return patch
    if "calendar_dates.txt" not in delfi_feed.namelist():
        raise Rejected("DELFI has no calendar_dates.txt to change")
    stop_times: dict[str, list[list[str]]] = collections.defaultdict(list)
    for row in columns(vrs_feed, "stop_times.txt", *STOP_TIME, only=vrs.trips):
        stop_times[row[0]].append(row)
    rows = columns(delfi_feed, "stop_times.txt", "trip_id", "arrival_time", "departure_time", only=delfi.trips)
    ours = signatures(delfi, times(rows), days)
    clock = times(itertools.chain.from_iterable(stop_times.values()))
    if len(clock) < len(vrs.trips):
        raise Rejected(f"{len(vrs.trips) - len(clock)} VRS trips have no times")
    theirs = signatures(vrs, clock, days)
    names = {route.key: route.line for timetable in (vrs, delfi) for route in timetable.routes.values()}
    taken = differing(delfi, ours, theirs, chosen, names)
    without(delfi_feed, delfi, taken, patch)
    take(delfi_feed, vrs_feed, delfi, vrs, stop_times, taken, patch)
    vrs_lines = {route.key: route.line for route in vrs.routes.values()}
    for operator, lost_by_day in chosen.items():
        for day, lost in lost_by_day.items():
            keys = {key for each, key in taken.get(operator, ()) if each == day}
            if keys:
                patch.report["replaced"].setdefault(operator, {})[day] = {
                    "reason": SPECIAL if lost is None else f"DELFI lacks line {', '.join(sorted(vrs_lines[key] for key in lost))}",
                    "lines": sorted({names[key] for key in keys}),
                    "delfiTrips": sum(ours.get((operator, day, key), collections.Counter()).total() for key in keys),
                    "vrsTrips": sum(theirs.get((OPERATORS[operator].vrs, day, key), collections.Counter()).total() for key in keys),
                }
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
    ours = delfi.per_day()
    theirs: dict[str, collections.Counter[str]] = collections.defaultdict(collections.Counter)
    for days in vrs.per_day().values():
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


def vrs_problem(path: Path, modified: str | None, today: date) -> str | None:
    if not path.exists():
        return "not downloaded"
    published = parsedate_to_datetime(modified).date() if modified else today
    return f"published {published}, too old" if today - published > VRS_MAX_AGE else None


def prepare(folder: Path, today: date, sources: dict[str, Any]) -> Patch:
    """The changes for the DELFI feed in folder, and the report, also printed: what was replaced and what looks wrong. Without a
    usable VRS feed DELFI's timetable stays as it is."""
    days = [today + timedelta(days=offset) for offset in range(-DAYS_BACK, DAYS_AHEAD)]
    # Yesterday's service day still runs in the night.
    first = day_name(today - timedelta(days=1))
    patch, vrs, problem = Patch(), None, None
    try:
        with zipfile.ZipFile(folder / feeds.DELFI_SOURCE) as delfi_feed:
            delfi = read(delfi_feed, days, set(OPERATORS))
            try:
                problem = vrs_problem(folder / feeds.VRS_SOURCE, sources.get(feeds.VRS_SOURCE, {}).get("lastModified"), today)
                if not problem:
                    with zipfile.ZipFile(folder / feeds.VRS_SOURCE) as vrs_feed:
                        vrs = read(vrs_feed, days, {operator.vrs for operator in OPERATORS.values()})
                        patch = replace(delfi_feed, vrs_feed, delfi, vrs, first)
            except UNREADABLE as error:
                patch, vrs, problem = Patch(), None, f"unreadable: {error}"
            patch.report["vanished"] = vanished(delfi, first)
            if vrs:
                patch.report["deviating"] = deviating(delfi, vrs, patch.report["replaced"], first)
    except UNREADABLE as error:
        # delfi_feed reads the same file next and rejects the release if it is broken.
        return Patch(report={"problem": f"timetable check failed: {error}"})
    if problem:
        patch.report["problem"] = f"VRS feed {problem}; every operator keeps DELFI's timetable"
    return patch


def report_lines(report: dict[str, Any]) -> list[str]:
    lines = [f"Timetable check: {report['problem']}"] if report.get("problem") else []
    lines += [f"Timetable check: {each}" for each in report.get("refused", ())]
    for operator, days in report.get("replaced", {}).items():
        reasons: dict[str, list[str]] = collections.defaultdict(list)
        for day, value in days.items():
            reasons[value["reason"]].append(f"{day} ({value['delfiTrips']} -> {value['vrsTrips']} trips)")
        lines += [f"From VRS: {operator}, {reason}: {', '.join(each)}" for reason, each in reasons.items()]
    lines += [f"Timetable check: {operator} has no trips on {', '.join(days)}" for operator, days in report.get("vanished", {}).items()]
    for operator, days in report.get("deviating", {}).items():
        numbers = ", ".join(f"{day} ({ours}/{theirs})" for day, (ours, theirs) in days.items())
        lines.append(f"Timetable check: {operator} differs between DELFI and VRS on {numbers}")
    return lines
