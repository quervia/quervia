"""Timetables: which GTFS feeds a release plans with, how they are checked, and what is changed in them before MOTIS reads them."""

import csv
import io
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
# The Cologne-Bonn association's own timetable, which replaces single days of DELFI's (special_days.py); a release does without it
# when it cannot be had.
VRS_SOURCE = "vrs.zip"
# DELFI's trips of these operators are the ones gtfs.de's long-distance feed carries; left in, every ICE would run twice.
DELFI_LEFT_OUT_AGENCIES = {"DB Fernverkehr AG", "DB Fernverkehr (Codesharing)"}
# Most of DELFI's shapes are straight from stop to stop: the stations' points and nothing between them, each inner one twice as
# the end of one stretch and the start of the next. MOTIS computes a route's course along OSM's tracks and roads only when a trip
# of it has no shape, so such a shape draws the ride straight. A shape made only of such two-point stretches, or whose every point
# lies at a stop (within about two cells of this grid in degrees, ~20 to 45 m), is left out and its trips lose the reference;
# shapes with a real course stay.
STOP_CELL_DEGREES = 0.0002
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
TIMETABLE_SOURCES["delfi"].add(VRS_SOURCE)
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
    reader = dict_rows(feed, name)
    return list(reader), list(reader.fieldnames or [])


def dict_rows(feed, name):
    """A table of an open feed as dicts, one at a time."""
    return csv.DictReader(io.TextIOWrapper(feed.open(name), "utf-8-sig", newline=""))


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


def stop_cell(lat, lon):
    """A grid cell as one int: a set of about two million tuples would take a few hundred MB more."""
    return round(lat / STOP_CELL_DEGREES) * 10_000_000 + round(lon / STOP_CELL_DEGREES)


def stop_cells(feed):
    """The grid cells of a feed's stops and of those next to them."""
    rows = csv_rows(feed, "stops.txt")
    header = next(rows, [])
    lat, lon = header.index("stop_lat"), header.index("stop_lon")
    cells = set()
    for row in rows:
        try:
            cell = stop_cell(float(row[lat]), float(row[lon]))
        except (IndexError, ValueError):
            continue
        cells.update(cell + dy * 10_000_000 + dx for dy in (-1, 0, 1) for dx in (-1, 0, 1))
    return cells


def straight_shapes(feed):
    """The ids of the shapes in a feed that run straight from stop to stop: made only of two-point stretches, or with every point
    at one of its stops. A shape whose points are not in sequence is never taken for one of two-point stretches."""
    if "shapes.txt" not in feed.namelist():
        return set()
    cells = stop_cells(feed)
    rows = csv_rows(feed, "shapes.txt")
    header = next(rows, [])
    key, lat, lon, order = (header.index(name) for name in ("shape_id", "shape_pt_lat", "shape_pt_lon", "shape_pt_sequence"))
    # Per shape: its points so far, the last point and its sequence number, while it is still made of two-point stretches.
    stretches, courses, away = {}, set(), set()
    for row in rows:
        try:
            shape, point, sequence = row[key], (float(row[lat]), float(row[lon])), float(row[order])
        except (IndexError, ValueError):
            continue
        if stop_cell(*point) not in cells:
            away.add(shape)
        if shape in courses:
            continue
        count, last, before = stretches.get(shape, (0, None, None))
        # Every point after the first stretch's end starts a new stretch, so it repeats the one before.
        if before is not None and (sequence <= before or (count % 2 == 0 and point != last)):
            courses.add(shape)
            continue
        stretches[shape] = (count + 1, point, sequence)
    straight = {shape for shape, (count, _, _) in stretches.items() if shape not in courses and count % 2 == 0}
    return straight | (set(stretches) | courses) - away


class DelfiTables(NamedTuple):
    agencies: dict
    routes: list
    route_header: list
    operators: set
    left_out: dict


def delfi_left_out(feed):
    """DELFI's agencies and routes, what DELFI_LEFT_OUT_AGENCIES run (their agency ids, and the route and trip ids to leave out),
    and the shapes that run straight from stop to stop."""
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
        left_out["shapes"] = straight_shapes(feed)
    except (KeyError, IndexError, ValueError, UnicodeDecodeError, zipfile.BadZipFile) as error:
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


def copy_without(original, member, copy, left_out, patch=None):
    """Copies one member of DELFI's feed, without the rows of a table that refer to a route or trip left out, and without the
    shapes left out: their points go, and the trips keep no reference to them. patch (special_days.Patch) changes what is kept."""
    rows = csv_rows(original, member.filename) if member.filename.endswith(".txt") else None
    header = next(rows, []) if rows else []
    columns = [(index, GTFS_REFERENCES[name]) for index, name in enumerate(header) if name in GTFS_REFERENCES]
    shape = header.index("shape_id") if "shape_id" in header and left_out["shapes"] else None
    blank = member.filename == "trips.txt"
    patched = patch is not None and patch.touches(member.filename)
    if not columns and shape is None and not patched:
        with original.open(member) as stream:
            shutil.copyfileobj(stream, copy, CHUNK)
        return

    def kept():
        for row in rows:
            unshaped = shape is not None and shape < len(row) and row[shape] in left_out["shapes"]
            if any(index < len(row) and row[index] in left_out[kind] for index, kind in columns) or (unshaped and not blank):
                continue
            if unshaped:
                row[shape] = ""
            yield row

    write_rows(copy, header, patch.rows(member.filename, header, kept()) if patched else kept())


def delfi_feed(source, target, patch=None):
    """Copies DELFI's timetable without DELFI_LEFT_OUT_AGENCIES' routes, their trips and every row that refers to them (stop times,
    transfers, frequencies), without the shapes that run straight from stop to stop (STOP_CELL_DEGREES), and with LONG_DISTANCE_TYPE on its other long-distance routes and REGIONAL_TYPE on regional trains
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
                        added = patch.added.get("routes.txt", ()) if patch else ()
                        write_rows(copy, tables.route_header, [*routes, *added], as_dicts=True)
                    else:
                        copy_without(original, member, copy, left_out, patch)
    return {
        "leftOut": {
            "agencies": sorted({tables.agencies[key] for key in tables.operators}),
            "routes": len(left_out["routes"]),
            "trips": len(left_out["trips"]),
        },
        "longDistanceRoutes": len(marked),
        "regionalTrainRoutes": regional,
        "straightShapes": len(left_out["shapes"]),
    }


def changed_delfi_feed(source, target, today, patch):
    """delfi_feed with the changes of patch, and the service days of the result. Whatever DELFI's feed or its changes are like: where
    these do not go in, the feed is made without them."""
    try:
        return delfi_feed(source, target, patch), inspect_gtfs(target, today)
    except Exception as error:
        if patch is None or not patch.changes():
            raise
        patch.give_up(error)
        return delfi_feed(source, target), inspect_gtfs(target, today)


def whole_feeds(folder, sources, today, timetable=DEFAULT_TIMETABLE, patch=None):
    """MOTIS plans in all of Germany, so each feed of the timetable is kept whole (DELFI's without what gtfs.de brings, and with
    the changes of patch, a special_days.Patch)."""
    feeds = {}
    for feed in TIMETABLES[timetable]:
        kept, inspected = folder / f"{feed}.gtfs.zip", None
        if feed == "delfi":
            filtered, inspected = changed_delfi_feed(folder / DELFI_SOURCE, kept, today, patch)
            (folder / DELFI_SOURCE).unlink()
        elif feed in LONG_DISTANCE_FEEDS:
            filtered = {"longDistanceRoutes": mark_long_distance(folder / f"gtfs-de-{feed}.zip", kept, feed)}
            (folder / f"gtfs-de-{feed}.zip").unlink()
        else:
            filtered = {"longDistanceRoutes": 0}
            (folder / f"gtfs-de-{feed}.zip").rename(kept)
        feeds[feed] = {**(inspected or inspect_gtfs(kept, today)), **filtered}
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
