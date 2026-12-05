"""Timetables: which GTFS feeds a release plans with, how they are checked, and what is changed in them before MOTIS reads them."""

import csv
import io
import math
import re
import shutil
import zipfile
from datetime import datetime
from email.utils import parsedate_to_datetime
from typing import NamedTuple

from release import LONG_DISTANCE_TRAIN

from pipeline import Rejected

# gtfs.de publishes long-distance, regional and local transit as separate feeds whose agency, route, service and stop ids
# collide, so each stays its own MOTIS dataset; the realtime stream matches all three by trip id.
TRANSIT_FEEDS = ("fv", "rv", "nv")
# Timetables a release can be built from, as the MOTIS datasets each imports. "delfi": DELFI's nationwide timetable, whose stops
# carry IFOPT ids, platforms and levels that MOTIS matches to OSM's platforms exactly, for everything but DB Fernverkehr, which
# stays with gtfs.de's long-distance feed: DELFI's realtime leaves its trains out (0 of 23 running ones on 4.12.2026), gtfs.de's
# has nearly all of them. A release names its timetable in the manifest, and the update builds the next one from the same.
TIMETABLES = {"gtfs.de": TRANSIT_FEEDS, "delfi": ("fv", "delfi")}
DEFAULT_TIMETABLE = "gtfs.de"
DELFI_SOURCE = "delfi.zip"
# DELFI's trips of these operators are the ones gtfs.de's long-distance feed carries; left in, every ICE would run twice.
DELFI_LEFT_OUT_AGENCIES = {"DB Fernverkehr AG", "DB Fernverkehr (Codesharing)"}
# Columns by which a GTFS table refers to a route or a trip; a row that refers to one left out goes with it.
GTFS_REFERENCES = {
    "route_id": "routes",
    "from_route_id": "routes",
    "to_route_id": "routes",
    "trip_id": "trips",
    "from_trip_id": "trips",
    "to_trip_id": "trips",
}
GTFS_REQUIRED = ("agency.txt", "stops.txt", "routes.txt", "trips.txt", "stop_times.txt")
WEEKDAYS = ("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday")
# What a build of each timetable downloads; the other timetables' files are left alone.
TIMETABLE_SOURCES = {
    timetable: {DELFI_SOURCE if feed == "delfi" else f"gtfs-de-{feed}.zip" for feed in feeds} for timetable, feeds in TIMETABLES.items()
}
# The sources whose new publication renews a release of each timetable: realtime only matches the newest timetables of its
# feed, gtfs.de's trip ids change with every publication, and gtfs.de publishes its three feeds together.
PUBLICATIONS = {"gtfs.de": ("gtfs-de-nv.zip",), "delfi": ("gtfs-de-fv.zip", DELFI_SOURCE)}
# gtfs.de gives every train route_type 2, so MOTIS tells an ICE from an RB by nothing; its regional feed also carries FlixTrain,
# night trains and EuroCity lines. Their routes become long-distance trains, which a regional-only search leaves out.
LONG_DISTANCE_TYPE = "102"
# High-speed and long-distance rail in GTFS' extended route types; MOTIS plans both as long distance. DELFI gives them to ICE, IC,
# EC, night trains and FlixTrain, but also to a few regional trains (SÜWEX RE1, RE25 to Cheb, counted 5.12.2026), which a regional
# search must keep: a route of these types named like REGIONAL_TRAIN becomes REGIONAL_TYPE.
LONG_DISTANCE_TYPES = ("101", LONG_DISTANCE_TYPE)
REGIONAL_TRAIN = re.compile(r"(RE|RB|RS|IRE|MEX|S) ?\d+[a-z]?", re.IGNORECASE)
REGIONAL_TYPE = "106"
LONG_DISTANCE_FEEDS = ("fv", "rv")
LONG_DISTANCE_AGENCIES = {"DB Fernverkehr AG", "Flixtrain", "EUROSTAR"}
# gtfs.de puts a few stops where nobody boards. A correction moves one stop of one feed to where its rides really stop, but only
# while the feed still has it by that name within STOP_MOVED_METERS of the point it was found at, so a feed gtfs.de has fixed or
# renumbered is left alone; the manifest says per stop whether it was "moved", "changed" or "missing".
STOP_CORRECTIONS = {
    "nv": {
        # Bonn Hbf: the Stadtbahn 16, 18, 63 and 66 sit on the DB station's point at street level (the regional feed gives its trains
        # the same id). MOTIS matched them to DB platform 4 and routed the transfer to the ZOB 526 m along the tracks to the
        # Kaiserplatz and back. On the underground platform U1 (OSM way 219171305, level -2) MOTIS matches them there and
        # walks through the Maximilianpassage. Only these four lines stop at 1ku8 in the local feed (counted 3.12.2026).
        "1ku8": {"name": "Bonn Hbf", "found": (50.73201, 7.097136), "position": (50.733112, 7.095805)},
    },
}
STOP_MOVED_METERS = 30
REALTIME = {"url": "https://realtime.gtfs.de/realtime-free.pb", "license": "CC BY-SA 4.0, gtfs.de"}
# DELFI's own realtime for the delfi feed: the Mobilithek's offer, pulled through the project's subscription (realtime.py).
DELFI_REALTIME = {"url": "https://mobilithek.info/offers/858688352316981248", "license": "CC BY-SA, DELFI e.V."}
# Shown in the app as is; gtfs.de publishes both without any guarantee of correctness or availability.
TRANSIT_ATTRIBUTION = "Fahrplan- und Echtzeitdaten: gtfs.de, bereitgestellt von DELFI e.V. u. a., CC BY 4.0 und CC BY-SA 4.0, ohne Gewähr"
# DELFI's realtime comes from the Mobilithek offer "DELFI-Realtime GTFS-RT Trip Updates", which names CC BY-SA without a version.
DELFI_ATTRIBUTION = (
    "Fahrplan- und Echtzeitdaten: DELFI e.V., CC BY 4.0 und CC BY-SA; Fernverkehr: gtfs.de, CC BY 4.0 und CC BY-SA 4.0; ohne Gewähr"
)
CHUNK = 1 << 20


def gtfs_day(value):
    return datetime.strptime(value.strip(), "%Y%m%d").date()


def inspect_gtfs(path, today):
    """First and last day with actual service (calendar plus added dates), not only what feed_info claims."""
    try:
        with zipfile.ZipFile(path) as feed:
            if feed.testzip() is not None:
                raise Rejected("GTFS archive damaged")
            names = set(feed.namelist())
            missing = [name for name in GTFS_REQUIRED if name not in names]
            if missing or not names & {"calendar.txt", "calendar_dates.txt"}:
                raise Rejected(f"GTFS incomplete: missing {', '.join(missing) or 'calendar'}")

            def rows(name):
                return csv.DictReader(io.TextIOWrapper(feed.open(name), "utf-8-sig")) if name in names else []

            if next(iter(rows("stop_times.txt")), None) is None:
                raise Rejected("GTFS has no stop times")
            days = []
            for row in rows("calendar.txt"):
                if any(row.get(day) == "1" for day in WEEKDAYS):
                    days += [gtfs_day(row["start_date"]), gtfs_day(row["end_date"])]
            days += [gtfs_day(row["date"]) for row in rows("calendar_dates.txt") if row.get("exception_type") == "1"]
            info = next(iter(rows("feed_info.txt")), {})
    except (zipfile.BadZipFile, OSError, KeyError, ValueError, UnicodeDecodeError) as error:
        raise Rejected(f"GTFS unreadable: {error}") from None
    if not days:
        raise Rejected("GTFS has no service days")
    first, last = min(days), max(days)
    if last < today:
        raise Rejected(f"timetable expired on {last.isoformat()}; the active release stays")
    return {
        "firstDay": first.isoformat(),
        "lastDay": last.isoformat(),
        "feedVersion": (info.get("feed_version") or "").strip() or None,
        "feedStart": (info.get("feed_start_date") or "").strip() or None,
        "feedEnd": (info.get("feed_end_date") or "").strip() or None,
    }


def table(feed, name):
    """The rows of one table of an open feed as dicts, and its header."""
    reader = csv.DictReader(io.TextIOWrapper(feed.open(name), "utf-8-sig", newline=""))
    return list(reader), list(reader.fieldnames or [])


def rewrite(source, target, name, header, rows):
    """Copies a feed with one table replaced by rows."""
    with zipfile.ZipFile(source) as original, zipfile.ZipFile(target, "w", zipfile.ZIP_DEFLATED) as out:
        for member in original.infolist():
            if member.filename == name:
                buffer = io.StringIO()
                writer = csv.DictWriter(buffer, header, lineterminator="\n")
                writer.writeheader()
                writer.writerows(rows)
                out.writestr(name, buffer.getvalue())
            else:
                with original.open(member) as stream, out.open(member.filename, "w", force_zip64=True) as copy:
                    shutil.copyfileobj(stream, copy, CHUNK)


def long_distance_routes(feed, routes, agencies):
    """Ids of the routes a Deutschlandticket does not cover: the whole long-distance feed, and in the regional feed what
    LONG_DISTANCE_AGENCIES run, what LONG_DISTANCE_TRAIN names, and foreign trains that share a number with a DB Fernverkehr
    line (SNCF 82-84, ČD 27, ÖBB 89/90 run their parts of those lines). DELFI marks some itself as high-speed or long-distance
    rail (route_type 101, 102); those count too unless named like a regional train."""
    if feed == "fv":
        return {route["route_id"] for route in routes}

    def name(route):
        return route.get("route_short_name") or ""

    operated = {route["route_id"] for route in routes if agencies.get(route.get("agency_id")) in LONG_DISTANCE_AGENCIES}
    numbers = {name(route) for route in routes if route["route_id"] in operated and name(route).isdigit()}

    def typed(route):
        return route.get("route_type") in LONG_DISTANCE_TYPES and not REGIONAL_TRAIN.fullmatch(name(route))

    return operated | {
        route["route_id"] for route in routes if LONG_DISTANCE_TRAIN.fullmatch(name(route)) or name(route) in numbers or typed(route)
    }


def mark_long_distance(source, target, feed):
    """Copies a gtfs.de feed with LONG_DISTANCE_TYPE on its long-distance routes; returns how many it marked."""
    with zipfile.ZipFile(source) as original:
        agencies = {agency.get("agency_id"): agency.get("agency_name") for agency in table(original, "agency.txt")[0]}
        routes, header = table(original, "routes.txt")
    marked = long_distance_routes(feed, routes, agencies)
    for route in routes:
        if route["route_id"] in marked and route.get("route_type") not in LONG_DISTANCE_TYPES:
            route["route_type"] = LONG_DISTANCE_TYPE
    rewrite(source, target, "routes.txt", header + ([] if "route_type" in header else ["route_type"]), routes)
    return len(marked)


def csv_rows(feed, name):
    """A table of an open feed as lists, header first: DELFI's stop times are too many for a dict per row."""
    return csv.reader(io.TextIOWrapper(feed.open(name), "utf-8-sig", newline=""))


class DelfiTables(NamedTuple):
    agencies: dict
    routes: list
    route_header: list
    operators: set
    left_out: dict


def delfi_left_out(feed):
    """DELFI's agencies and routes, and what DELFI_LEFT_OUT_AGENCIES run: their agency ids, and the route and trip ids to leave out."""
    try:
        agencies = {agency.get("agency_id"): agency.get("agency_name") for agency in table(feed, "agency.txt")[0]}
        rows = csv_rows(feed, "routes.txt")
        header = next(rows, [])
        routes = [dict(zip(header, row)) for row in rows]
        operators = {key for key, name in agencies.items() if name in DELFI_LEFT_OUT_AGENCIES}
        left_out = {"routes": {route["route_id"] for route in routes if route.get("agency_id") in operators}}
        trips = csv_rows(feed, "trips.txt")
        trip_header = next(trips, [])
        route, trip = trip_header.index("route_id"), trip_header.index("trip_id")
        left_out["trips"] = {row[trip] for row in trips if len(row) > max(route, trip) and row[route] in left_out["routes"]}
    except (KeyError, ValueError, UnicodeDecodeError, zipfile.BadZipFile) as error:
        raise Rejected(f"DELFI timetable unreadable: {error}") from None
    if not left_out["trips"]:
        raise Rejected("DELFI timetable names no trips of " + " or ".join(sorted(DELFI_LEFT_OUT_AGENCIES)))
    return DelfiTables(agencies, routes, header, operators, left_out)


def retype_delfi_routes(routes, marked):
    """LONG_DISTANCE_TYPE on the marked routes, REGIONAL_TYPE on the others DELFI types as long distance; returns how many of
    those it made regional."""
    regional = 0
    for route in routes:
        if route["route_id"] in marked and route.get("route_type") not in LONG_DISTANCE_TYPES:
            route["route_type"] = LONG_DISTANCE_TYPE
        elif route["route_id"] not in marked and route.get("route_type") in LONG_DISTANCE_TYPES:
            route["route_type"] = REGIONAL_TYPE
            regional += 1
    return regional


def write_rows(copy, header, rows, as_dicts=False):
    """Streams CSV rows, lists or dicts by header, into an open zip member."""
    stream = io.TextIOWrapper(copy, "utf-8", newline="")
    if as_dicts:
        writer = csv.DictWriter(stream, header, lineterminator="\n")
        writer.writeheader()
    else:
        writer = csv.writer(stream, lineterminator="\n")
        writer.writerow(header)
    writer.writerows(rows)
    stream.flush()
    stream.detach()


def copy_without(original, member, copy, left_out):
    """Copies one member of DELFI's feed, without the rows of a table that refer to a route or trip left out."""
    rows = csv_rows(original, member.filename) if member.filename.endswith(".txt") else None
    header = next(rows, []) if rows else []
    columns = [(index, GTFS_REFERENCES[name]) for index, name in enumerate(header) if name in GTFS_REFERENCES]
    if not columns:
        with original.open(member) as stream:
            shutil.copyfileobj(stream, copy, CHUNK)
        return
    write_rows(copy, header, (row for row in rows if not any(index < len(row) and row[index] in left_out[kind] for index, kind in columns)))


def delfi_feed(source, target):
    """Copies DELFI's timetable without DELFI_LEFT_OUT_AGENCIES' routes, their trips and every row that refers to them (stop times,
    transfers, frequencies), and with LONG_DISTANCE_TYPE on its other long-distance routes and REGIONAL_TYPE on regional trains
    DELFI types as long distance. Returns what it left out and how many routes it marked. Rejected when it names none of those
    operators' trips: their trains would then run twice, once with gtfs.de's realtime and once without."""
    with zipfile.ZipFile(source) as original:
        tables = delfi_left_out(original)
        left_out = tables.left_out
        routes = [route for route in tables.routes if route["route_id"] not in left_out["routes"]]
        marked = long_distance_routes("delfi", routes, tables.agencies)
        regional = retype_delfi_routes(routes, marked)
        with zipfile.ZipFile(target, "w", zipfile.ZIP_DEFLATED) as out:
            for member in original.infolist():
                with out.open(member.filename, "w", force_zip64=True) as copy:
                    if member.filename == "routes.txt":
                        write_rows(copy, tables.route_header, routes, as_dicts=True)
                    else:
                        copy_without(original, member, copy, left_out)
    return {
        "leftOut": {
            "agencies": sorted({tables.agencies[key] for key in tables.operators}),
            "routes": len(left_out["routes"]),
            "trips": len(left_out["trips"]),
        },
        "longDistanceRoutes": len(marked),
        "regionalTrainRoutes": regional,
    }


def apart(a, b):
    """Metres between two (lat, lon) points a few hundred metres apart."""
    return math.hypot((a[0] - b[0]) * 110_574, (a[1] - b[1]) * 111_320 * math.cos(math.radians(a[0])))


def corrected(stop, correction):
    """ "moved" after moving the stop to the correction's position, "changed" when the feed no longer has it as it was found."""
    try:
        here = (float(stop["stop_lat"]), float(stop["stop_lon"]))
    except (KeyError, TypeError, ValueError):
        return "changed"
    if stop.get("stop_name") != correction["name"] or apart(here, correction["found"]) > STOP_MOVED_METERS:
        return "changed"
    stop["stop_lat"], stop["stop_lon"] = (f"{value:.6f}" for value in correction["position"])
    return "moved"


def correct_stops(path, corrections):
    """Moves the stops STOP_CORRECTIONS names for this feed, in place; per stop whether it was "moved", "changed" (another name or
    somewhere else than where it was found) or "missing". The feed is only rewritten when a stop moves."""
    if not corrections:
        return {}
    with zipfile.ZipFile(path) as feed:
        stops, header = table(feed, "stops.txt")
    found = {stop["stop_id"]: stop for stop in stops if stop.get("stop_id") in corrections}
    result = {
        stop_id: corrected(found[stop_id], correction) if stop_id in found else "missing" for stop_id, correction in corrections.items()
    }
    for stop_id, outcome in result.items():
        if outcome != "moved":
            print(f"Stop correction not applied to {path.name} {stop_id}: {outcome}", flush=True)
    if "moved" in result.values():
        partial = path.with_name(path.name + ".partial")
        rewrite(path, partial, "stops.txt", header, stops)
        partial.replace(path)
    return result


def whole_feeds(folder, sources, today, timetable=DEFAULT_TIMETABLE):
    """MOTIS plans in all of Germany, so each feed of the timetable is kept whole (DELFI's without what gtfs.de brings)."""
    feeds = {}
    for feed in TIMETABLES[timetable]:
        kept = folder / f"{feed}.gtfs.zip"
        if feed == "delfi":
            filtered = delfi_feed(folder / DELFI_SOURCE, kept)
            (folder / DELFI_SOURCE).unlink()
        elif feed in LONG_DISTANCE_FEEDS:
            filtered = {"longDistanceRoutes": mark_long_distance(folder / f"gtfs-de-{feed}.zip", kept, feed)}
            (folder / f"gtfs-de-{feed}.zip").unlink()
        else:
            filtered = {"longDistanceRoutes": 0}
            (folder / f"gtfs-de-{feed}.zip").rename(kept)
        moved = correct_stops(kept, STOP_CORRECTIONS.get(feed, {}))
        feeds[feed] = {**inspect_gtfs(kept, today), **filtered, **({"stopCorrections": moved} if moved else {})}
    return timetable_summary(feeds, sources, timetable)


def timetable_summary(feeds, sources, timetable=DEFAULT_TIMETABLE):
    delfi = timetable == "delfi"
    modified = sources.get(DELFI_SOURCE if delfi else "gtfs-de-nv.zip", {}).get("lastModified")
    version = f"{'DELFI' if delfi else 'gtfs.de'} {parsedate_to_datetime(modified).date().isoformat()}" if modified else None
    # The narrowest common span: a day only counts as loaded when all feeds cover it.
    return {
        "source": timetable,
        "firstDay": max(value["firstDay"] for value in feeds.values()),
        "lastDay": min(value["lastDay"] for value in feeds.values()),
        "feedVersion": version,
        "feeds": feeds,
        "attribution": DELFI_ATTRIBUTION if delfi else TRANSIT_ATTRIBUTION,
    }


def timetable_of(value):
    """The timetable a release was built from; releases from before DELFI name none and were built from gtfs.de."""
    source = value.get("timetable", {}).get("source") if isinstance(value.get("timetable"), dict) else None
    return source if source in TIMETABLES else DEFAULT_TIMETABLE
