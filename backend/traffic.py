"""Fetches the motorway traffic jams of Die Autobahn GmbH once a minute (`traffic.py`) and writes them, each as a line of
points, to the volume the gateway reads (services.Traffic). Like realtime-fetch it reaches the internet, takes no requests and
sends nothing that depends on a user.

The jams come from the Mobilithek subscription "Verkehrsmeldungen BAB" as DATEX II 2.0. A jam names its place only by ALERT-C
location codes (method 4): the head at the primary location, the tail at the secondary one, each moved by an offset in metres.
The codes are those of the German TMC location code list (LCL) of the BASt (CC BY 4.0), which `traffic.py lcl <zip> <out>`
turns once into the compact table this service reads.

A jam ends by leaving the publication; there are no end records. Nor are there coordinates, road numbers or names in it.

The closures, roadworks and accidents come from the Mobilithek subscription of the traffic information centre NRW (VIZ.NRW) as
DATEX II 2.2, also a whole publication every minute. Each situation there carries a German text, and its place both as ALERT-C
codes of the same table and as TPEG coordinates from start to end in the direction of travel, and nearly always as a line drawn
along the road, which a route is compared with first; it affects one direction or, marked so, both. Much of it is planned for
later; only what holds now is written. One that leaves the road open to cars is a notice (partial_closures.py).

Municipal subscriptions (CITY_SUBSCRIPTIONS) add the reports of some cities, placed by the coordinates of a street section
(a linear element or a GML line) without a direction; a section counts in the order it is drawn. A city report the national
one already covers (same situation id, or both ends within about 100 m in the same direction) is left out.

NRW's own publication of the works off its motorways (ROADWORKS_SUBSCRIPTION, off unless set) adds the county and municipal
roads, every five minutes. It marks a road closed on one side like one closed altogether, so there the text and the lanes left
decide what closes a road (nrw_works.py); everything else is a notice.

Bavaria's publication of its roadworks (BAVARIA_SUBSCRIPTION, off unless set) adds that state's roads in the same way. A report
there speaks for one direction, whose line it draws; the other direction has a report of its own (bavaria_works.py).

Saxony's (SAXONY_SUBSCRIPTION, off unless set) adds that state's. A situation there holds each closed stretch once per direction,
and what the works are stands in a record beside it (saxony_works.py).

Mecklenburg-Vorpommern's (MECKLENBURG_SUBSCRIPTION, off unless set) adds the current works on that state's roads. It calls a road
closed only in words and draws each site once, in coordinates of its own (mecklenburg_works.py).

Every delivery is read once, when it arrives, as a stream and one delivery at a time. Kept is only what can be published within
HORIZON, together with the times it holds; what holds now is chosen from that every minute, also while a delivery stays
unchanged. The text of the delivery is dropped, so an unchanged one is asked for in full again every REREAD, long before
something beyond HORIZON begins."""

import contextlib
import csv
import functools
import gzip
import hashlib
import io
import itertools
import json
import math
import os
import re
import sys
import threading
import time
import xml.etree.ElementTree as ET
import zipfile
from datetime import UTC, datetime
from typing import NamedTuple

import bavaria_works
import mecklenburg_works
import nrw_works
import partial_closures
import realtime
import saxony_works
import siri

# Verkehrsmeldungen BAB (Die Autobahn GmbH des Bundes), DATEX II 2.0, a new publication every minute.
FEED_URL = os.environ.get("TRAFFIC_FEED_URL", realtime.SUBSCRIPTION + "1065994902495264768")
TRAFFIC_FILE = os.environ.get("TRAFFIC_FILE", "/traffic/current.json")
# VIZ.NRW Germany (offer 648516815296524288), DATEX II 2.2, a new publication every minute.
INCIDENTS_URL = os.environ.get("INCIDENTS_FEED_URL", realtime.SUBSCRIPTION + "1067151290533642240")
# Municipal DATEX II 2.2 publications that add what VIZ.NRW lacks, in priority order (README and NOTICE name their licences).
CITY_SUBSCRIPTIONS = (
    "1071188096782872576",  # Stadt Leipzig
    "1071188141578035200",  # Stadt Köln, roadworks
    "1071188024179445760",  # Stadt Köln, events
    "1071188140164366336",  # Verkehrsmanagementzentrale Bremen, roadworks
    "1071188131411046400",  # Stadt Köln, city roadworks
    "1071188088536866816",  # Stadt Kassel
    "1071188072241807360",  # Stadt Flensburg
    "1071188148205039616",  # Stadt Rüsselsheim am Main
    "1071188063299551232",  # Stadt Karlsruhe
    "1071188034090606592",  # Landkreis Heidekreis
)
# Works off the motorways in NRW (offer 648508602333433856), DATEX II 2.2: the number of the operator's own subscription.
ROADWORKS_SUBSCRIPTION = os.environ.get("NRW_ROADWORKS_SUBSCRIPTION", "").strip()
# Bavaria's roadworks (offer 110000000002507001), DATEX II 2.2: likewise.
BAVARIA_SUBSCRIPTION = os.environ.get("BAVARIA_ROADWORKS_SUBSCRIPTION", "").strip()
# Saxony's roadworks (offer 608439575154401280), DATEX II 2.0: likewise.
SAXONY_SUBSCRIPTION = os.environ.get("SAXONY_ROADWORKS_SUBSCRIPTION", "").strip()
# Mecklenburg-Vorpommern's current roadworks (offer 110000000002802000), DATEX II 2.0: likewise.
MECKLENBURG_SUBSCRIPTION = os.environ.get("MECKLENBURG_ROADWORKS_SUBSCRIPTION", "").strip()
# These publications answer only under this form of address.
ROADWORKS_URL = "https://mobilithek.info:8443/mobilithek/api/v1.0/subscription/{0}/clientPullService?subscriptionID={0}"
INCIDENTS_FILE = os.environ.get("INCIDENTS_FILE", "/traffic/nrw.json")
# The records a driver is told about on the way, by their kind element; a jam comes from the motorway feed with its delay, a
# lane closure from the roadworks it belongs to.
NOTICE_KINDS = ("accidentType", "roadMaintenanceType", "constructionWorkType", "vehicleObstructionType", "obstructionType")
MANAGEMENT = "roadOrCarriagewayOrLaneManagementType"
ROAD = re.compile(r"[ABLK] ?\d+")
# Congestion becomes a notice only on a named road off the motorways; the motorway feed knows the delay there.
QUEUES = ("stationaryTraffic", "queuingTraffic", "slowTraffic")
LOCAL_ROAD = re.compile(r"[BLK] ?\d+[a-z]?\b")
LCL_FILE = os.environ.get("TRAFFIC_LCL", "/lcl/lcl.json")
INTERVAL = 60
# The Mobilithek took up to 30 s to answer this subscription (7.12.2026).
TIMEOUT = 60
# Seconds ahead a report may begin and still be kept, and how old a reading may get before the delivery is asked for in full.
HORIZON = 14 * 24 * 3600
REREAD = 24 * 3600
# A city's delivery counts until this many seconds after it was last fetched or confirmed unchanged.
CITY_KEPT = 300
# NRW's and Bavaria's works change a few times an hour and are entered days ahead. Two fetches in a row may fail and the third
# take its whole TIMEOUT before they are dropped.
ROADWORKS_INTERVAL = 300
ROADWORKS_KEPT = 1200
# Saxony publishes every three hours. As above, two fetches in a row may fail.
SAXONY_INTERVAL = 1800
SAXONY_KEPT = 7200
# Mecklenburg-Vorpommern is asked as often, but issues a new publication only when a report changes, however often that is said to
# be: in December 2026 almost a week passed between two. What is older than a week is no longer sure enough to close a road, and
# after two weeks, about as long as its publication of planned works had stood, it is dropped.
MECKLENBURG_SURE = 7 * 24 * 3600
MECKLENBURG_KEPT = 14 * 24 * 3600
# How far in seconds a time given may lie ahead of this clock: the publisher's may be fast, and a source may be fetched while another
# is read.
CLOCKS_APART = 300
# Bounds on what one delivery may take of the fetcher's memory; one that needs more counts as broken. Bytes as sent (Bavaria's is
# 5 MB, or 52 MB if it came unpacked), of XML held as a tree at a time (the largest situation of 30.12.2026 had 0.2 MB) and in
# the publication of jams (26 KB for 7 jams), and of what is kept of its reports (4.4 MB of VIZ.NRW's in the quiet
# days after Christmas; 1.7 MB of Bavaria's, and 7.5 MB if all its reports, most of them for the summer, held at once).
MAX_SENT = 64 << 20
MAX_TREE = 2 << 20
MAX_JAMS = 8 << 20
MAX_KEPT = 16 << 20
# Reading takes many times the memory of what is kept, so the threads take turns.
READING = threading.Lock()
# The table the jams name (country D, table 1); a jam from another table is left out rather than placed wrongly.
TABLE = ("D", "1")
# Between a jam's two locations the table steps from point to neighbouring point; a jam of 30 km spans about ten.
MAX_STEPS = 60


class Unpacked:
    """A delivery as a file, unpacked piece by piece while it is read: at most limit bytes, counted anew after restart()."""

    def __init__(self, body, limit):
        packed = io.BytesIO(body)
        self.file = gzip.GzipFile(fileobj=packed) if body.startswith(b"\x1f\x8b") else packed
        self.limit = self.left = limit
        self.whole = realtime.MAX_BYTES

    def read(self, size=-1):
        piece = self.file.read(size)
        self.left -= len(piece)
        self.whole -= len(piece)
        if min(self.left, self.whole) < 0:
            raise ValueError("too large")
        return piece

    def restart(self):
        self.left = self.limit


def child(element, *names):
    """The element along this path of local names, or None."""
    for name in names:
        element = siri.child(element, name) if element is not None else None
    return element


def text(element, *names):
    return siri.text(child(element, *names[:-1]), names[-1])


def number(value):
    try:
        result = float(value)
    except (TypeError, ValueError):
        return None
    return result if math.isfinite(result) else None


def location(alert, name):
    """(code, offset in metres) of the primary or secondary point of an ALERT-C method 4 location."""
    point = child(alert, name)
    code = text(point, "alertCLocation", "specificLocation")
    offset = number(text(point, "offsetDistance", "offsetDistance")) or 0
    return (int(code), max(0, offset)) if code and code.isdigit() else None


def jams(body):
    """The publication's jams: id, delay in seconds, queue length in metres (None when not given), kind, start, direction and
    the head and tail locations. A record of another kind or without a place this service can read is left out."""
    root = ET.parse(Unpacked(body, MAX_JAMS)).getroot()
    publication = next((element for element in root.iter() if siri.local(element.tag) == "payloadPublication"), None)
    found = []
    for record in publication.iter() if publication is not None else ():
        if siri.local(record.tag) != "situationRecord":
            continue
        alert = child(record, "groupOfLocations", "alertCLinear")
        delay = number(text(record, "impact", "delays", "delayTimeValue"))
        table = (text(alert, "alertCLocationCountryCode"), (text(alert, "alertCLocationTableNumber") or "").lstrip("0"))
        head, tail = location(alert, "alertCMethod4PrimaryPointLocation"), location(alert, "alertCMethod4SecondaryPointLocation")
        if alert is None or table != TABLE or head is None or tail is None or delay is None or delay < 0:
            continue
        length = number(text(record, "queueLength"))
        found.append(
            {
                "id": record.get("id"),
                "delay": round(delay),
                "length": round(length) if length and length > 0 else None,
                "kind": text(record, "abnormalTrafficType"),
                "since": text(record, "validity", "validityTimeSpecification", "overallStartTime"),
                "direction": text(alert, "alertCDirection", "alertCDirectionCoded"),
                "head": head,
                "tail": tail,
            }
        )
    return found


def chain(points, tail, head, direction):
    """The table's points from tail to head, stepping to the neighbour on the jam's side; the other side when that never
    reaches the head (a direction the publication names the other way round). None when neither does."""
    sides = (3, 2) if direction == "positive" else (2, 3)
    for side in sides:
        codes, code = [tail], tail
        while code != head and len(codes) <= MAX_STEPS:
            entry = points.get(str(code))
            code = entry[side] if entry else None
            if code is None or code in codes:
                break
            codes.append(code)
        # Every step was found in the table; only the head may still be missing from it.
        if codes[-1] == head and str(head) in points:
            return codes
    return None


def placed(jam, points):
    """The jam with its points ([lon, lat], tail first), the road and the names at both ends; None when the table cannot place it."""
    codes = chain(points, jam["tail"][0], jam["head"][0], jam["direction"])
    # A jam at one location has no direction a route could be checked against.
    if codes is None or len(codes) < 2:
        return None
    entries = [points[str(code)] for code in codes]
    return {
        "id": jam["id"],
        "delay": jam["delay"],
        "length": jam["length"],
        "kind": jam["kind"],
        "since": jam["since"],
        "road": entries[-1][4] or entries[0][4],
        "from": entries[0][5],
        "to": entries[-1][5],
        "points": [[entry[0], entry[1]] for entry in entries],
        # Metres the tail lies past its point towards the head, and the head before its point.
        "offsets": [jam["tail"][1], jam["head"][1]],
    }


def snapshot(body, points, now):
    found = jams(body)
    placed_jams = [value for value in (placed(jam, points) for jam in found) if value]
    return {"fetched": now, "jams": placed_jams, "unplaced": len(found) - len(placed_jams)}


def renewed(value, now):
    return as_json({**value, "fetched": now})


def as_json(value):
    return json.dumps(value, separators=(",", ":"))


def windows(record):
    """The times the record holds as (from, until) in epoch seconds: always when active, else its periods, or without any its
    whole time, within its overall time; without its exceptions. Suspended ones have none, nor has one with an exception that is
    not named by a start and an end."""
    return without_exceptions(record, times_named(record))


def without_exceptions(record, times, dated=False):
    """The times without the record's exceptions; dated leaves aside those not named by a start and an end."""
    spec = child(record, "validity", "validityTimeSpecification")
    for exception in [part for part in spec if siri.local(part.tag) == "exceptionPeriod"] if spec is not None else ():
        if any(siri.local(part.tag) not in ("startOfPeriod", "endOfPeriod") for part in exception):
            if dated:
                continue
            return []
        start, end = epoch(text(exception, "startOfPeriod"), -math.inf), epoch(text(exception, "endOfPeriod"), math.inf)
        cut = [part for since, until in times for part in ((since, min(until, start)), (max(since, end), until))]
        times = [(since, until) for since, until in cut if since < until]
    return times


def times_named(record):
    """windows() with the exceptions in them."""
    validity = child(record, "validity")
    status = text(validity, "validityStatus")
    if status == "active":
        return [ALWAYS]
    if status != "definedByValidityTimeSpec":
        return []
    spec = child(validity, "validityTimeSpecification")
    start, end = epoch(text(spec, "overallStartTime"), None), epoch(text(spec, "overallEndTime"), math.inf)
    if start is None:
        return []
    periods = [element for element in spec if siri.local(element.tag) == "validPeriod"]
    # Hours of the day within a period are not read: such a record is left out rather than taken to hold all day.
    if any(
        siri.local(part.tag) not in ("startOfPeriod", "endOfPeriod") and not unrestricted(part) for period in periods for part in period
    ):
        return []
    named = [(epoch(text(period, "startOfPeriod"), -math.inf), epoch(text(period, "endOfPeriod"), math.inf)) for period in periods]
    return [(max(start, since), min(end, until)) for since, until in named or [ALWAYS]]


ALWAYS = (-math.inf, math.inf)
WEEK = frozenset(("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday"))


def unrestricted(part):
    """Whether a period part names every day of the week, as some publishers do even for continuous work."""
    return (
        siri.local(part.tag) == "recurringDayWeekMonthPeriod"
        and all(siri.local(day.tag) == "applicableDay" for day in part)
        and {day.text for day in part} == WEEK
    )


def epoch(value, missing):
    """The time in epoch seconds, read as UTC when it names no offset; missing when there is none."""
    found = siri.moment(value)
    if found is None:
        return missing
    return (found if found.tzinfo else found.replace(tzinfo=UTC)).timestamp()


def description(record, sorts=(None, "description")):
    """The record's German text of one of these sorts, its lines joined."""
    for comment in record:
        if siri.local(comment.tag) == "generalPublicComment" and text(comment, "commentType") in sorts:
            value = words_of(comment)
            if value:
                return ", ".join(line.strip() for line in value.splitlines() if line.strip())
    return None


def words_of(comment):
    """All values of a comment, a line each, or None: a second one may limit what the first says."""
    values = child(comment, "comment", "values")
    lines = [(value.text or "").strip() for value in values if siri.local(value.tag) == "value"] if values is not None else []
    return "\n".join(filter(None, lines)) or None


def kind(record):
    """The notice kind, ignoring qualifiers such as mobilityType."""
    return next(
        (
            element.text.strip()
            for element in record
            if siri.local(element.tag) in (*NOTICE_KINDS, "abnormalTrafficType") and element.text and element.text.strip()
        ),
        None,
    )


def coordinates(point):
    """[lon, lat] of a pointCoordinates element."""
    return [number(text(point, "longitude")), number(text(point, "latitude"))]


def extended_line(places):
    """Read one continuous line, never joining disconnected parts across a junction."""
    within = {id(part): element for element in places.iter() if siri.local(element.tag) == "linearWithinLinearElement" for part in element}
    for element in places.iter():
        name = siri.local(element.tag)
        if name == "linearElement":
            line = [coordinates(p) for p in element.iter() if siri.local(p.tag) == "pointCoordinates"]
            line = section(line, within.get(id(element)))
        elif name == "gmlLineString" and text(element, "srsName") in ("WGS84", "WGS84 EPSG 4326"):
            values = (text(element, "posList") or "").split()
            line = [[number(lon), number(lat)] for lat, lon in zip(values[::2], values[1::2], strict=True)]
        else:
            continue
        if (
            len(line) >= 2
            and line[0] != line[-1]
            and all(lon is not None and lat is not None and abs(lon) <= 180 and abs(lat) <= 90 for lon, lat in line)
        ):
            return line, [0, 0], text(element, "roadName", "values", "value")
    return None


def section(line, within):
    """The part of a linear element's line between its fromPoint and toPoint: a street element often runs past the works on it.
    Only distances from the element's start are read; with any other kind, or distances that do not fit, the whole line."""
    if within is None or any(None in point for point in line):
        return line
    ends = [child(within, name) for name in ("fromPoint", "toPoint")]
    if any(end is None or not (end.get(XSI_TYPE) or "").endswith("DistanceFromLinearElementStart") for end in ends):
        return line
    start, end = (number(text(point, "distanceAlong")) for point in ends)
    if start is None or end is None or not 0 <= start < end:
        return line
    cut, along = [], 0.0
    for a, b in itertools.pairwise(line):
        length = metres(a, b)
        for at in (start, end):
            if along < at < along + length:
                share = (at - along) / length
                cut.append((at, [a[0] + (b[0] - a[0]) * share, a[1] + (b[1] - a[1]) * share]))
        if start <= along <= end:
            cut.append((along, a))
        along += length
    if start <= along <= end:
        cut.append((along, line[-1]))
    if start >= along:
        return line
    return [point for _, point in sorted(cut, key=lambda item: item[0])]


XSI_TYPE = "{http://www.w3.org/2001/XMLSchema-instance}type"


def metres(a, b):
    """Distance between two [lon, lat] points, flat over a few kilometres."""
    return math.hypot((b[0] - a[0]) * 111200 * math.cos(math.radians(a[1])), (b[1] - a[1]) * 111200)


# A line of only two points longer than this (metres) may just join the ends of a winding road.
SPARSE = 300
# The carriageways DATEX II names that are the road itself or a slip road; others, like a service road, count as not named.
SLIP_ROADS = ("entrySlipRoad", "exitSlipRoad", "slipRoads", "connectingCarriageway")


def drawn(places):
    """The line VIZ.NRW draws along the affected road in the direction of travel ("lon,lat lon,lat ..."), or None. It tells apart
    what codes and ends cannot: a slip road from the motorway, a side street from the road beside it."""
    values = (text(places, "linearExtension", "linearLineStringExtension", "gmlLineString", "coordinates") or "").split()
    line = [[number(part) for part in value.split(",")[:2]] for value in values]
    if len(line) < 2 or not all(len(point) == 2 and None not in point and abs(point[0]) <= 180 and abs(point[1]) <= 90 for point in line):
        return None
    return line if any(point != line[0] for point in line) and not sparse(line) else None


def sparse(line):
    return len(line) == 2 and metres(*line) > SPARSE


def tpeg_ends(places):
    """[start, end] in the direction of travel, or None."""
    tpeg = child(places, "tpegLinearLocation")
    ends = [coordinates(child(tpeg, end, "pointCoordinates")) for end in ("from", "to")] if tpeg is not None else [[None]]
    return None if any(value is None for end in ends for value in end) or ends[0] == ends[1] else ends


def traits(record, points):
    """What the record says about its stretch beyond points and offsets: "line", the road as drawn; "both" when both directions
    are affected; and "slip", whether it is a slip road, when a carriageway is named. A stretch that runs against the ends named
    beside it counts as both: which of the two is right cannot be told, and a closure must not be missed."""
    places = child(record, "groupOfLocations")
    line, ends = drawn(places), tpeg_ends(places)
    against = ends is not None and heading(line or points, ends) <= 0
    return {
        **({"line": line} if line else {}),
        **({"both": True} if against or text(places, "tpegLinearLocation", "tpegDirection") == "bothWays" else {}),
        **slip(places),
    }


def slip(places):
    carriageway = text(places, "supplementaryPositionalDescription", "affectedCarriagewayAndLanes", "carriageway")
    return {"slip": carriageway in SLIP_ROADS} if carriageway in ("mainCarriageway", *SLIP_ROADS) else {}


def heading(line, other):
    """Positive when both lead the same way from their first to their last point, negative when the opposite way."""
    east, north = ((line[-1][i] - line[0][i]) * (other[-1][i] - other[0][i]) for i in (0, 1))
    return east * math.cos(math.radians(line[0][1])) ** 2 + north


def stretch(record, points):
    """([lon, lat] points in the direction of travel, [start offset, end offset], road, how it is placed) of a linear location:
    the ALERT-C codes when the table places them ("codes"), else the TPEG start and end ("ends"), else a city's or a drawn line
    ("line"); None for a point or a place this service cannot read."""
    places = child(record, "groupOfLocations")
    if places is None:
        return None
    found = coded(places, points)
    if found:
        return found
    ends = tpeg_ends(places)
    if ends:
        return ends, [0, 0], None, "ends"
    line = drawn(places)
    if line:
        return line, [0, 0], None, "line"
    extended = extended_line(places) if child(places, "tpegLinearLocation") is None else None
    return (*extended, "ends" if sparse(extended[0]) else "line") if extended else None


def coded(places, points):
    """The stretch by its ALERT-C codes, or None when the table cannot place them."""
    alert = child(places, "alertCLinear")
    table = (text(alert, "alertCLocationCountryCode"), (text(alert, "alertCLocationTableNumber") or "").lstrip("0"))
    head, tail = location(alert, "alertCMethod4PrimaryPointLocation"), location(alert, "alertCMethod4SecondaryPointLocation")
    if alert is None or table != TABLE or not head or not tail:
        return None
    codes = chain(points, tail[0], head[0], text(alert, "alertCDirection", "alertCDirectionCoded"))
    if not codes or len(codes) < 2:
        return None
    entries = [points[str(code)] for code in codes]
    return [[entry[0], entry[1]] for entry in entries], [tail[1], head[1]], entries[-1][4] or entries[0][4], "codes"


class Report(NamedTuple):
    """What is kept of a situation record: a dict per report would take several times the memory of its JSON. The id and the text,
    which all records of a situation may have in common, stand beside it."""

    rank: int  # CLOSURE, NOTICE or QUEUE
    windows: tuple
    id: str | None
    text: str | None = None
    entry: str | None = None  # the published object as JSON, id and text null; None when it cannot be placed or read
    ends: list | None = None  # first and last point another publication's report is compared with
    same: bytes | None = None  # equal, with the text, for one report published under several situations


# In the order they speak for their situation: congestion only when nothing else in it holds.
CLOSURE, NOTICE, QUEUE = range(3)


def read_incidents(body, points, now, national=False):
    """The publication's closures and notices that hold now or begin within HORIZON, a list of reports per situation: a closed
    carriageway is a closure; roadworks, an accident, an obstruction or congestion on a B, L or K road is a notice. National
    reports are compared with others by their own ends rather than by the table's points."""
    return kept_reports(reports(situation, points, now, national) for situation in situations(body))


def read_roadworks(body, now):
    """The same of NRW's works, where a situation may hold several sites, each a report of its own."""
    return kept_reports([report] for situation in situations(body) for report in roadworks(situation, now))


def kept_reports(groups):
    """The reports of a delivery, in groups of which one report speaks at a time, within MAX_KEPT."""
    found, size = [], 0
    for group in groups:
        kept, counted = [], set()
        for report in group:
            # About what the objects of a report take; the records of a situation share its id and equal texts.
            size += 1000 + 120 * len(report.windows) + sys.getsizeof(report.entry)
            size += sum(map(sys.getsizeof, {report.id, report.text} - counted))
            if size > MAX_KEPT:
                raise ValueError("too much to keep")
            counted |= {report.id, report.text}
            kept.append(report)
        if kept:
            found.append(kept)
    return found


def situations(body):
    """The publication's situation elements, one at a time: what is read is dropped before the next."""
    # Not iterparse: it holds its source in a reference cycle, so a delivery would stay until the garbage collector runs.
    stream, parser, parents = Unpacked(body, MAX_TREE), ET.XMLPullParser(("start", "end")), []
    piece = True
    while piece:
        piece = stream.read(16 * 1024)
        if piece:
            parser.feed(piece)
        else:
            parser.close()
        for event, element in parser.read_events():
            if event == "start":
                parents.append(element)
                continue
            parents.pop()
            if siri.local(element.tag) == "situation":
                yield element
                (parents[-1] if parents else element).clear()
                stream.restart()


def records_of(situation):
    return [record for record in situation if siri.local(record.tag) == "situationRecord"]


def overall_of(situation):
    """The record in which the situation speaks of itself as a whole, or None."""
    return child(situation, "situationExtension", "situationExtended", "overallSituation")


def reports(situation, points, now, national):
    overall = overall_of(situation)
    common = description(overall) if overall is not None else None
    texts = {}
    for record in situation:
        rank = ranked(record) if siri.local(record.tag) == "situationRecord" else None
        if rank is None:
            continue
        soon = within(windows(record), now)
        if not soon:
            continue
        words, sort = description(record) or common, kind(record)
        if rank == CLOSURE and not (legible(record) and closed_to_cars(record, words)):
            rank, sort = NOTICE, next(filter(None, map(works_kind, records_of(situation))), "other")
        # One object for a text that several records repeat.
        report = Report(rank, soon, situation.get("id"), texts.setdefault(words, words))
        with contextlib.suppress(ValueError, TypeError, KeyError, IndexError):
            report = described(report, record, sort, points, national)
        yield report


def closed_to_cars(record, words):
    """Whether a record given as a closed road closes it to cars too: unless its text spares them and the vehicles it is for, where
    it names any, are no cars either."""
    limits = [limit_of(part) for part in record if siri.local(part.tag) == "forVehiclesWithCharacteristicsOf"]
    spared = all(limit.spares_cars() for limit in limits)
    return not (words and spared and partial_closures.leaves_open(words, limited=bool(limits)))


def limit_of(vehicles):
    return partial_closures.Limit(
        types=frozenset((part.text or "").strip() for part in vehicles if siri.local(part.tag) == "vehicleType"),
        load=text(vehicles, "loadType"),
        comparison=text(vehicles, "grossWeightCharacteristic", "comparisonOperator"),
        weight=number(text(vehicles, "grossWeightCharacteristic", "grossVehicleWeight")),
    )


RELATIVE = ("linearExtension", "linearExtended", "gmlLineString", "roadInformation", "directionRelativeOnLinearSection")
WORKS_ROAD = re.compile(r"\b[BLK] ?\d+\b")
# In Saxony a state road is an S road.
STATE_ROAD = re.compile(r"[BSK] ?\d+\b")


def roadworks(situation, now):
    """The sites of NRW's situation: each main record, with the records that name it as their cause. One that cannot be read is
    counted as unplaced and never takes the others along."""
    sites, caused = [], {}
    for record in records_of(situation):
        cause = child(record, "cause", "managedCause")
        (sites if cause is None else caused.setdefault(cause.get("id"), [])).append(record)
    overall = overall_of(situation)
    for record in sites:
        try:
            others = caused.get(record.get("id"), []) if record.get("id") else []
            report = site_report(record, len(sites) == 1, others, overall, now)
        except (ValueError, TypeError, KeyError, IndexError, AttributeError, OverflowError):
            report = Report(NOTICE, (ALWAYS,), record.get("id"))
        if report:
            yield report


def site_report(record, only, others, overall, now):
    """The report of one site; None when it does not hold within HORIZON or does not concern cars."""
    times = windows(record)
    soon = within(times, now)
    if not soon:
        return None
    given = [other for other in others if text(other, MANAGEMENT) == "roadClosed"]
    # Each speaks only for the time it holds itself.
    lines = {id(other): way_of(other) for other in others if throughout(other, soon)}
    shut = [lines[id(other)] for other in given if lines.get(id(other))]
    whole = remark(overall, "roadworksName") if overall is not None else None
    if whole and child(overall, "validity") is not None and not throughout(overall, soon):
        whole = None
    spec = child(record, "validity", "validityTimeSpecification")
    site = nrw_works.Site(
        own=remark(record, "roadworksName"),
        whole=whole,
        only=only,
        sort=remark(record, "roadworksType"),
        layout=text(record, "roadworksExtension", "roadworksExtended", "roadworksLayout") or "",
        lanes=text(record, "impact", "impactExtension", "impactExtended", "laneStatusCoded") or "",
        shut=bool(shut),
        disputed=bool(given) and not shut,
        start=epoch(text(spec, "overallStartTime"), -math.inf),
        end=epoch(text(spec, "overallEndTime"), math.inf),
        written=epoch(text(record, "situationRecordVersionTime"), -math.inf),
    )
    if not site.for_cars():
        return None
    closed = site.closes(now) and all(map(legible, (record, *others, *([] if overall is None else [overall]))))
    report = Report(CLOSURE if closed else NOTICE, soon, record.get("id"), site.text(closed))
    if report.text is None or way_of(record) is None:
        return report
    marked = text(child(record, "groupOfLocations"), *RELATIVE) == "both" and len(shut) == len(given)
    return placed_works(report, record, shut if closed else [line for line in lines.values() if line], marked, road_number(record))


def legible(record):
    """Whether the times that bound the record can be read. windows() takes one that cannot for none at all, so the record would
    hold longer than it is meant to; only without its start it leaves the record out."""
    validity = child(record, "validity")
    return validity is None or all(
        siri.moment(siri.text(part, name)) for part in validity.iter() for name in TIMES if child(part, name) is not None
    )


TIMES = ("overallEndTime", "startOfPeriod", "endOfPeriod")


def throughout(record, times):
    """Whether the record holds for all of these times."""
    own = windows(record)
    return all(any(since <= start and end <= until for since, until in own) for start, end in times)


def way_of(record):
    """The line the record is drawn along, or None."""
    places = child(record, "groupOfLocations")
    with contextlib.suppress(ValueError, TypeError):
        found = extended_line(places) if places is not None else None
        return found[0] if found else None
    return None


def road_number(record, form=WORKS_ROAD):
    """The road of the record, if its number has the form. A motorway given for works off the motorways is only the nearest."""
    places = child(record, "groupOfLocations")
    informed = (element for element in places.iter() if siri.local(element.tag) == "roadInformation") if places is not None else ()
    found = form.match(next((text(element, "roadNumber") for element in informed), None) or "")
    return found.group().replace(" ", "") if found else None


def placed_works(report, record, affected, marked, number):
    """The report with its line and directions. The record's own line runs in one direction; affected are the lines of the records it
    causes, one for each direction affected, and marked tells that the record itself names both."""
    line = way_of(record)
    ways = {heading(line, other) > 0 for other in affected}
    both = marked or (len(ways) == 2 if report.rank == CLOSURE else False in ways)
    if not both and ways == {False}:
        line = line[::-1]
    named = WORKS_ROAD.search(report.text)
    road = number or (named.group().replace(" ", "") if named else None)
    traits = {**({"both": True} if both else {}), **slip(child(record, "groupOfLocations"))}
    return complete_line(report, "roadworks", line, road, traits)


def read_bavaria(body, points, now):
    """The same of Bavaria's works, a list of reports per situation, which speaks for one direction of a road. One that cannot be
    read is counted as unplaced."""
    return kept_reports(if_readable(bavarian_reports, situation, points, now) for situation in situations(body))


def if_readable(told, situation, *given):
    """What told finds in the situation, if that is real; one that cannot be read is a report without a place."""
    if text(situation, "headerInformation", "informationStatus") != "real":
        return []
    try:
        return told(situation, *given)
    except (ValueError, TypeError, KeyError, IndexError, AttributeError, OverflowError):
        return [Report(NOTICE, (ALWAYS,), situation.get("id"))]


def bavarian_reports(situation, points, now):
    """A closure for each record that surely closes the road, and a notice for the times beyond that. All records of a situation
    describe one state of the road, so each of them may take a closure back."""
    records = records_of(situation)
    held = [(record, soon, works_kind(record)) for record in records if (soon := within(windows(record), now))]
    # While several notices hold, the first speaks: the one that names the kind of works.
    held.sort(key=lambda item: item[2] is None)
    told, found = set(), []
    for record, soon, _ in held:
        if text(record, MANAGEMENT) == "roadClosed":
            ends = tpeg_ends(child(record, "groupOfLocations"))
            if bavarian_site(record, records).closes(now) and ends and heading(numbered_line(record), ends) > 0:
                told.add(soon)
                found.append(bavarian_report(CLOSURE, soon, situation, record, None, points))
    for record, soon, sort in held:
        # Limits for lorries or for those who leave a jammed motorway, without works a car would meet, are left out.
        limit = text(record, MANAGEMENT) in (None, "other") or bavaria_works.for_lorries(description(record) or "")
        if soon not in told and (sort or not limit):
            told.add(soon)
            found.append(bavarian_report(NOTICE, soon, situation, record, sort or "other", points))
    return found


def works_kind(record):
    return next((value for name in NOTICE_KINDS if (value := text(record, name))), None)


def bavarian_site(record, beside):
    """What the closing record and all of its situation, itself among them, say of the closure."""
    spec = child(record, "validity", "validityTimeSpecification")
    comments = [part for other in beside for part in other if siri.local(part.tag) == "generalPublicComment"]
    positions = [part for other in beside if (part := child(other, "groupOfLocations", "supplementaryPositionalDescription")) is not None]
    parts = [part for other in beside for part in other] + [part for position in positions for part in position.iter()]
    carriageways = {text(part, "affectedCarriagewayAndLanes", "carriageway") for part in positions}
    return bavaria_works.Site(
        texts=frozenset((text(part, "commentType"), words_of(part)) for part in comments),
        fields=frozenset(siri.local(part.tag) for part in parts),
        managements=frozenset(text(other, MANAGEMENT) for other in beside) - {None},
        uniform=len({times_given(other) for other in beside}) == 1 and legible(record),
        certain=all(text(other, "probabilityOfOccurrence") == "certain" for other in beside)
        and text(record, "complianceOption") in (None, "mandatory"),
        carriageway=carriageways.pop() if len(carriageways) == 1 else "several" if carriageways else None,
        start=epoch(text(spec, "overallStartTime"), -math.inf),
        end=epoch(text(spec, "overallEndTime"), math.inf),
        written=epoch(text(record, "situationRecordVersionTime"), -math.inf),
    )


def times_given(record):
    """All that the record says of when it holds, also what is not read, for comparing."""
    return tuple((siri.local(part.tag), (part.text or "").strip()) for part in child(record, "validity").iter())


def bavarian_report(rank, soon, situation, record, sort, points):
    words = description(record)
    report = Report(rank, soon, situation.get("id"))
    if words is None:
        return report
    line, places = numbered_line(record), child(record, "groupOfLocations")
    descriptor = description(record, ("locationDescriptor",)) or ""
    found = coded(places, points)
    road = bavaria_works.road(words, descriptor, found[2] if found else None)
    report = report._replace(text=bavaria_works.named(words, descriptor))
    return complete_line(report, sort, line, road, traits(record, line))


def read_saxony(body, now):
    """The same of Saxony's works, where a situation may hold several stretches, each a report of its own. One that cannot be read
    is counted as unplaced."""
    return kept_reports([report] for situation in situations(body) for report in if_readable(saxon_reports, situation, now))


def saxon_reports(situation, now):
    """A report for each stretch, always for both directions: a closure is one only when both are drawn, and a notice may be drawn
    against the direction it is about."""
    overall = overall_of(situation)
    records = records_of(situation)
    causes = {cause.get("id") for record in records if (cause := child(record, "cause", "managedCause")) is not None}
    lines = [(record, way_of(record)) for record in records if record.get("id") not in causes]
    # A record of the works that no closing one names is among them too: it closes nothing itself.
    shut = [line if text(record, MANAGEMENT) == "roadClosed" else None for record, line in lines]
    both = all(line and any(other and turned(line, other) for other in shut) for line in shut)
    said = [*records, overall]
    site = saxon_site(said, both)
    if not site.for_cars():
        return []
    closed, found, told = site.closes(now), [], []
    for record, line in lines:
        if line and any(turned(line, other) for other in told):
            continue
        # Told once, the stretch is listed for as long as either direction is worked on.
        ways = [record, *(other for other, its in lines if line and its and turned(line, its))]
        soon = tuple(dict.fromkeys(window for way in ways for window in within(windows(way), now)))
        if not soon:
            continue
        report = Report(CLOSURE if closed else NOTICE, soon, record.get("id"))
        if line:
            told.append(line)
            number = road_number(record, STATE_ROAD)
            doubtful = not closed and "roadClosed" in site.managements
            report = report._replace(text=saxony_works.text(number, cause_of(overall), comments_of(overall), doubtful))
            traits = {"both": True, **slip(child(record, "groupOfLocations"))}
            report = complete_line(report, "roadworks", line, number, traits)
        found.append(report)
    return found


def saxon_site(said, both):
    """What the records of a situation and what it says of itself as a whole say together."""
    places = [part for record in said for part in record.iter() if siri.local(part.tag) == "supplementaryPositionalDescription"]
    impacts = [part for record in said if (part := child(record, "impact")) is not None]
    parts = [part for record in said for part in record] + [part for whole in (*places, *impacts) for part in whole.iter()]
    return saxony_works.Site(
        plans=frozenset(text(record, "actionPlanIdentifier") for record in said),
        causes=frozenset(cause_of(record) for record in said) - {None},
        comments=frozenset(comment for record in said for comment in comments_of(record)),
        managements=frozenset(text(record, MANAGEMENT) for record in said) - {None},
        fields=frozenset(siri.local(part.tag) for part in parts),
        widths=frozenset(text(impact, "residualRoadWidth") for impact in impacts),
        carriageways=frozenset(text(place, "affectedCarriagewayAndLanes", "carriageway") for place in places),
        uniform=len({times_given(record) for record in said}) == 1 and all(map(legible, said)),
        certain=all(text(record, "probabilityOfOccurrence") == "certain" for record in said)
        and all(text(record, "complianceOption") in (None, "mandatory") for record in said),
        both=both,
        written=min(epoch(text(record, "situationRecordVersionTime"), -math.inf) for record in said),
    )


def read_mecklenburg(body, now):
    """The same of Mecklenburg-Vorpommern's works, a list of reports per situation, whose age counts from their publication on."""
    since = published(body)
    if since is None or since > now + CLOCKS_APART:
        raise ValueError("no time of publication")
    if since + MECKLENBURG_KEPT <= now:
        return []
    return kept_reports(if_readable(mecklenburg_reports, situation, since, now) for situation in situations(body))


def published(body):
    """When the publication was made, in epoch seconds, or None."""
    stream, parser = Unpacked(body, MAX_TREE), ET.XMLPullParser(("end",))
    while piece := stream.read(16 * 1024):
        parser.feed(piece)
        for _, element in parser.read_events():
            if siri.local(element.tag) == "publicationTime":
                return epoch(element.text, None)
    return None


# Where a record of Mecklenburg-Vorpommern names its road, and there its place.
ELEMENT = ("groupOfLocations", "linearWithinLinearElement", "linearElement")
NAME = ("roadName", "values", "value")


def mecklenburg_reports(situation, since, now):
    """The reports of the site, the one that began last first: a site may go through several states, with one record that spans them
    all. Its road is closed only when every record says so, and only while the publication is young."""
    overall = overall_of(situation)
    records = records_of(situation)
    [line] = {as_json(line): line for line in map(grid_line, records)}.values()
    closed = mecklenburg_site(records, overall).closes(now)
    found = []
    for record in records:
        road = LOCAL_ROAD.fullmatch(text(record, *ELEMENT, "roadNumber") or "")
        number, name, comments = road and road.group(), text(record, *ELEMENT, *NAME), dict(comments_of(record))
        for rank, kept in ((CLOSURE, MECKLENBURG_SURE), (NOTICE, MECKLENBURG_KEPT)):
            soon = within([(start, min(end, since + kept)) for start, end in whole_windows(record)], now)
            if not soon or (rank == CLOSURE and not closed) or text(record, "operatorActionStatus") == mecklenburg_works.FINISHED:
                continue
            report = Report(rank, soon, record.get("id"), mecklenburg_works.text(number, name, comments, rank == CLOSURE))
            found.append(complete_line(report, "roadworks", line, number, {"both": True}))
    return sorted(found, key=lambda report: report.windows[0], reverse=True)


def mecklenburg_site(records, overall):
    """What the records of a situation and what it says of itself as a whole say together."""
    said = [*records, overall]
    return mecklenburg_works.Site(
        records=tuple(map(values_of, records)),
        overall=values_of(overall),
        comments=tuple(tuple(comments_of(record)) for record in said),
        uniform=len({times_given(record) for record in said}) == 1 and all(map(legible, said)),
        written=min(epoch(text(record, "situationRecordVersionTime"), -math.inf) for record in said),
    )


def values_of(record):
    """Every value anywhere in the record by its path. What the module does not know, a second element where only one belongs and a
    text beside elements get a path that no value is known for."""
    values, left = {}, [("", record)]
    while left:
        path, element = left.pop()
        value, met = (element.text or "").strip(), set()
        if value or not len(element):
            values[f"{path}/text" if len(element) else path] = value
        for part in element:
            its = f"{path}/{siri.local(part.tag)}"
            if its not in mecklenburg_works.PARTS:
                values[its] = ""
            elif its in met and its not in mecklenburg_works.REPEATED:
                values[f"{its}/again"] = ""
            else:
                left.append((its, part))
            met.add(its)
    return values


def hourly(record):
    """Whether the record holds or pauses only at some hours or days of a period."""
    periods = [part for part in child(record, "validity").iter() if siri.local(part.tag) in ("validPeriod", "exceptionPeriod")]
    return any(siri.local(part.tag) not in ("startOfPeriod", "endOfPeriod") for period in periods for part in period)


def whole_windows(record):
    """windows(), but for a record with hours or one called active, which close no road, its whole time without the dated exceptions."""
    spec, status = child(record, "validity", "validityTimeSpecification"), text(record, "validity", "validityStatus")
    start, end = epoch(text(spec, "overallStartTime"), None), epoch(text(spec, "overallEndTime"), math.inf)
    if start is not None and (status == "active" or (status == "definedByValidityTimeSpec" and hourly(record))):
        return without_exceptions(record, [(start, end)], dated=True)
    return windows(record)


def grid_line(record):
    """The line the record is drawn along, whose points are given east first."""
    drawing = child(record, "groupOfLocations", "linearExtension", "linearExtended", "gmlLineString")
    if text(drawing, "srsName") != "ETRS89 EPSG 5650":
        raise ValueError("other coordinates")
    values = [float(value) for value in text(drawing, "posList").split()]
    line = [mecklenburg_works.degrees(east, north) for east, north in zip(values[::2], values[1::2], strict=True)]
    if len(line) < 2 or line[0] == line[-1] or any(metres(a, b) > mecklenburg_works.LEAP for a, b in itertools.pairwise(line)):
        raise ValueError("no line")
    return line


def cause_of(record):
    return text(record, "cause", "causeDescription", "values", "value")


def turned(line, other):
    """Whether the other is the same line drawn the other way, give or take a rounding."""
    return len(line) == len(other) and all(metres(a, b) < 1 for a, b in zip(line, reversed(other), strict=True))


def numbered_line(record):
    """The line of start, numbered intermediate points and end a Bavarian record is drawn along in its direction."""
    [drawing] = child(record, "groupOfLocations", "linearExtension", "extendedLinear")
    start, *between, end = drawing
    names, numbers = [siri.local(part.tag) for part in (drawing, start, end)], [part.get("index") for part in between]
    line = [coordinates(start), *(coordinates(child(part, "pointCoordinates")) for part in between), coordinates(end)]
    if names != ["linearByCoordinates", "start", "end"] or numbers != [str(index + 1) for index in range(len(between))]:
        raise ValueError("points missing")
    if line[0] == line[-1] or any(None in point or abs(point[0]) > 180 or abs(point[1]) > 90 for point in line):
        raise ValueError("no line")
    return line


def within(times, now):
    """Those of the times that hold now or begin within HORIZON."""
    return tuple((since, until) for since, until in times if since < until and since <= now + HORIZON and until > now)


def remark(record, sort):
    """The record's text of this sort, its lines joined."""
    lines = next((value or "" for its, value in comments_of(record) if its == sort), "").splitlines()
    return ", ".join(line.strip(" ,") for line in lines if line.strip(" ,")) or None


def comments_of(record):
    """The record's comments with their type."""
    return [
        (text(part, "commentExtension", "commentExtended", "commentType2"), words_of(part))
        for part in record
        if siri.local(part.tag) == "generalPublicComment"
    ]


def ranked(record):
    if text(record, MANAGEMENT) == "roadClosed":
        return CLOSURE
    if any(child(record, name) is not None for name in NOTICE_KINDS):
        return NOTICE
    return QUEUE if text(record, "abnormalTrafficType") in QUEUES and LOCAL_ROAD.match(description(record) or "") else None


def described(report, record, sort, points, national):
    """The report with id, road, kind, text, points and offsets like a jam, how these are placed (stretch), and its traits; as
    it is when it has no place this service can read or no text."""
    place = stretch(record, points)
    if place is None or report.text is None:
        return report
    line, offsets, road, placed_by = place
    # ALERT-C table points may be kilometres away from the actual ends after offsets.
    own = stretch(record, {}) if national else place
    begins = ROAD.match(report.text)
    road = road or (begins.group().replace(" ", "") if begins else None)
    report = complete(report, sort, line, offsets, road, placed_by, traits(record, line))
    return report._replace(ends=[own[0][0], own[0][-1]] if own else None)


def complete(report, sort, line, offsets, road, placed_by, more):
    """The report with what is published of it."""
    entry = {
        "id": None,
        "road": road,
        "kind": "roadClosed" if report.rank == CLOSURE else sort,
        "text": None,
        "points": line,
        "offsets": offsets,
        "placed": placed_by,
        **({"line": line} if placed_by == "line" else {}),
        **more,
    }
    same = json.dumps([report.rank == CLOSURE, line, offsets, entry.get("line")])
    return report._replace(entry=as_json(entry), same=hashlib.blake2b(same.encode(), digest_size=16).digest())


def complete_line(report, sort, line, road, more):
    """complete() for works placed by the line they are drawn along."""
    return complete(report, sort, line, [0, 0], road, "ends" if sparse(line) else "line", more)


def holding(reading, now):
    """The report that speaks for each situation at now, if any does."""
    for situation in reading:
        held = [report for report in situation if any(since <= now < until for since, until in report.windows)]
        if held:
            yield min(held, key=lambda report: report.rank)


def nearby(line, other):
    """Both directed ends within roughly 100 m."""
    if sum((line[-1][i] - line[0][i]) * (other[-1][i] - other[0][i]) for i in (0, 1)) <= 0:
        return False
    across = 111200 * math.cos(math.radians(line[0][1]))
    return all(((line[i][0] - other[i][0]) * across) ** 2 + ((line[i][1] - other[i][1]) * 111200) ** 2 <= 100**2 for i in (0, -1))


def fresh(fetched, now, kept):
    """Whether what was fetched is not too old. A time further ahead than the feeds' threads can be apart means that the clock was
    set back since: nobody knows how old it is, and it is fetched anew at the next round."""
    return -CLOCKS_APART < now - fetched < kept


def incidents_snapshot(national, now, cities=(), works=(), directed=(), saxon=(), mecklenburg=()):
    """What holds at now of the national reading and of the cities' and works' (time, reading) that are still fresh, as JSON. Works
    in directed, Bavaria's, tell of the other direction in a report of its own; saxon are Saxony's, mecklenburg Mecklenburg-Vorpommern's.
    A report published under several situations is listed once; a situation that holds but cannot be placed or read is counted as
    unplaced."""
    # As JSON one by one: the objects of all reports together would take several times the memory.
    published, unplaced = {"closures": [], "notices": []}, 0
    ids, covered = set(), {"closures": [], "notices": []}
    works = [
        (reading, area, oneway)
        for readings, area, oneway, kept in (
            (works, NRW, False, ROADWORKS_KEPT),
            (directed, BAVARIA, True, ROADWORKS_KEPT),
            (saxon, SAXONY, False, SAXONY_KEPT),
            (mecklenburg, mecklenburg_works.AREA, False, SAXONY_KEPT),
        )
        for fetched, reading in readings
        if fresh(fetched, now, kept)
    ]
    areas = {area for _, area, _ in works}
    listed_lines = {"closures": [], "notices": []}
    for reading in (national, *(reading for fetched, reading in cities if fresh(fetched, now, CITY_KEPT))):
        # VIZ.NRW publishes one report under several situations (one per source and record), identical in text and place.
        seen = set()
        # Closures first: a report that a city repeats under one id is listed as the closure.
        for report in sorted(holding(reading, now), key=lambda report: report.rank != CLOSURE):
            if report.entry is None:
                unplaced += 1
                continue
            key = "closures" if report.rank == CLOSURE else "notices"
            listed = (report.text, report.same) not in seen
            seen.add((report.text, report.same))
            if reading is not national:
                listed = listed and report.id not in ids and not any(nearby(report.ends, ends) for ends in covered[key])
            if listed:
                item = {**json.loads(report.entry), "id": report.id, "text": report.text}
                published[key].append(as_json(item))
                # The points of location codes lie at the junctions around, not on the road.
                if any(inside(item, area) for area in areas) and ("line" in item or item["placed"] == "ends"):
                    listed_lines[key].append(Listed.of(item))
            # A national report covers a city's under each of its ids.
            if listed or reading is national:
                if report.ends:
                    covered[key].append(report.ends)
                if report.id:
                    ids.add(report.id)
    for reading, _, oneway in works:
        seen, told = set(), {"closures": [], "notices": []}
        for report in sorted(holding(reading, now), key=lambda report: report.rank):
            if report.entry is None:
                unplaced += 1
                continue
            # Within a source only what is the same altogether is a repeat: two sites may lie beside each other.
            whole = (report.text, report.entry, report.windows)
            if whole in seen:
                continue
            seen.add(whole)
            item = {**json.loads(report.entry), "id": report.id, "text": report.text}
            line = Listed.of(item)
            keys = ("closures",) if report.rank == CLOSURE else ("closures", "notices")
            if any(line.repeats(other, report.rank, oneway) for key in keys for other in listed_lines[key]):
                continue
            told[keys[-1]].append(line)
            published[keys[-1]].append(as_json(item))
        for key, lines in told.items():
            listed_lines[key] += lines
    closures, notices = (",".join(published[key]) for key in ("closures", "notices"))
    return f'{{"fetched":{as_json(now)},"closures":[{closures}],"notices":[{notices}],"unplaced":{unplaced}}}'


# West, south, east, north, with some room.
NRW = (5.8, 50.2, 9.6, 52.6)
BAVARIA = (8.9, 47.2, 13.9, 50.7)
SAXONY = (11.8, 50.1, 15.1, 51.8)
# A report of these works repeats a listed one that runs within this many metres of this share of its line: publishers draw the
# same works to different ends. No further than a route may run beside a closure (services.LINE_NEAR).
ALONG = 20
REPEATED = 0.8
# Beside so short a stretch in metres it runs only this close on average (services.LINE_SHORT and LINE_CLOSE).
SHORT = 30
CLOSE = 10


def inside(item, area):
    west, south, east, north = area
    lon, lat = item["points"][0]
    return west <= lon <= east and south <= lat <= north


class Listed(NamedTuple):
    """Where a published report lies."""

    line: list
    both: bool
    slip: bool
    road: tuple | None
    box: tuple

    @classmethod
    def of(cls, item):
        line = item.get("line") or item["points"]
        return cls(line, bool(item.get("both")), bool(item.get("slip")), numbered(item["road"]), around(line))

    def repeats(self, other, rank, oneway=False):
        """Whether the other already tells what this one would. A closure, and any report of a source whose reports are oneway, is
        only told by one for its directions."""
        directed = (rank == CLOSURE or oneway) and not other.both
        if not touch(self.box, other.box) or (directed and self.both):
            return False
        if self.slip != other.slip or other_road(self.road, other.road):
            return False
        aside, others = [], [(way, around(way)) for way in itertools.pairwise(other.line)]
        for a, b in itertools.pairwise(self.line):
            box, steps = around((a, b)), math.ceil(metres(a, b) / ALONG)
            ways = [way for way, its in others if touch(box, its) and alike((a, b), way, directed)]
            for step in range(steps):
                place = [a[0] + (b[0] - a[0]) * step / steps, a[1] + (b[1] - a[1]) * step / steps]
                aside.append(min((distance(place, *way) for way in ways), default=math.inf))
        near = [value for value in aside if value <= ALONG]
        if not near or len(near) < REPEATED * len(aside):
            return False
        together = sum(itertools.starmap(metres, itertools.pairwise(self.line))) * len(near) / len(aside)
        return together >= SHORT or sum(near) / len(near) <= CLOSE


def numbered(road):
    """The road's number in one form, or None: a state's road is an L, an S or in Bavaria an "St" road, which the location table
    writes as S. It writes a district's as "K AIC7". Of other numbers, such as VIZ.NRW's "I3500", nothing is known but
    that they are not another's."""
    found = re.fullmatch(r"(?:K (?=[A-ZÄÖÜ]))?(St|[A-ZÄÖÜ]{1,3}) ?(\d+[A-Za-z]?)", road or "")
    return ("L" if found[1] in ("S", "St") else found[1], found[2]) if found else None


def other_road(road, other):
    """Whether both have a number and these differ. A plain "K7" may be any district's road 7."""
    if not road or not other or road == other:
        return False
    return road[1] != other[1] or not ("K" in (road[0], other[0]) and not {road[0], other[0]} & {"A", "B", "L"})


def around(line):
    """West, south, east and north of the line with some room: lines whose boxes do not touch lie more than ALONG metres apart."""
    lons, lats = zip(*line, strict=True)
    return min(lons) - 0.0002, min(lats) - 0.0002, max(lons) + 0.0002, max(lats) + 0.0002


def touch(box, other):
    return box[0] <= other[2] and other[0] <= box[2] and box[1] <= other[3] and other[1] <= box[3]


def alike(way, other, directed):
    """Whether two stretches run at most 45 degrees apart, directed: the same way. A road that crosses is another road."""
    across = math.cos(math.radians(way[0][1]))
    (ax, ay), (bx, by) = (((b[0] - a[0]) * across, b[1] - a[1]) for a, b in (way, other))
    along = ax * bx + ay * by
    return (along if directed else abs(along)) >= math.hypot(ax, ay) * math.hypot(bx, by) * math.sqrt(0.5)


def distance(place, a, b):
    """Metres from the place to the stretch from a to b."""
    across = 111200 * math.cos(math.radians(place[1]))
    (ax, ay), (bx, by) = (((lon - place[0]) * across, (lat - place[1]) * 111200) for lon, lat in (a, b))
    square = (bx - ax) ** 2 + (by - ay) ** 2
    share = min(1, max(0, -(ax * (bx - ax) + ay * (by - ay)) / square)) if square else 0
    return math.hypot(ax + share * (bx - ax), ay + share * (by - ay))


def keep_fetching(path, points, stopped, clock=time.time, url=FEED_URL, read=snapshot, convert=renewed):
    def publish(reading, now):
        realtime.write_atomically(path, convert(reading, now).encode())

    poll(url, stopped, lambda body, now: read(body, points, now), publish, f"{path}.error", clock)


def poll(url, stopped, read, publish, error_path, clock=time.time, interval=INTERVAL, hidden=()):
    """Publishes the last reading again after a 304. Failed fetches never renew a snapshot. An error that
    contains one of hidden is written without its message."""
    etag, reading, read_at = None, None, 0
    while not stopped.is_set():
        started = clock()
        # Before read_at the clock was set back, and what had ended by then is no longer in the reading.
        asked = etag if read_at <= started < read_at + REREAD else None
        try:
            body, etag = realtime.fetch(
                asked,
                url,
                realtime.CLIENT_CERTIFICATE,
                realtime.MOBILITHEK_AUTHORITY,
                timeout=TIMEOUT,
                unpack=False,
                limit=MAX_SENT,
            )
            now = clock()
            if body is not None:
                with READING:
                    reading = read(body, now)
                read_at = now
            elif asked is None:
                raise ValueError("unchanged though asked for in full")
            elif now < read_at:
                raise ValueError("the clock was set back")
            body = None
            publish(reading, now)
            realtime.discard_snapshot(error_path)
        except Exception as error:
            # A broken delivery must not stay in memory until the next one arrives; a parser's error refers to itself by its traceback.
            etag = body = error.__traceback__ = None
            reason = f"{type(error).__name__}: {error}"
            if any(word in reason for word in hidden):
                reason = type(error).__name__
            with contextlib.suppress(OSError):
                realtime.write_atomically(error_path, reason[:300].encode())
        # The clock may have been set back since started.
        stopped.wait(min(interval, max(1, interval - (clock() - started))))


def rows(archive, name):
    """The rows of one table of the LCL's exchange format (UTF-8 with BOM, ";" separated, header first)."""
    member = next(value for value in archive.namelist() if value.upper().endswith("/" + name) or value.upper() == name)
    with archive.open(member) as file:
        yield from csv.DictReader(io.TextIOWrapper(file, encoding="utf-8-sig", newline=""), delimiter=";")


def table(path):
    """{code: [lon, lat, negative neighbour, positive neighbour, road number, name]} of the LCL's points, from the BASt's zip."""
    with zipfile.ZipFile(path) as archive:
        names = {row["NID"]: row["NAME"] for row in rows(archive, "NAMES.DAT")}
        roads = {row["LCD"]: row["ROADNUMBER"] for row in rows(archive, "ROADS.DAT")}
        segments = {row["LCD"]: row["ROADNUMBER"] or roads.get(row["ROA_LCD"]) for row in rows(archive, "SEGMENTS.DAT")}
        offsets = {row["LCD"]: (row["NEG_OFF_LCD"], row["POS_OFF_LCD"]) for row in rows(archive, "POFFSETS.DAT")}
        points = {}
        for row in rows(archive, "POINTS.DAT"):
            negative, positive = offsets.get(row["LCD"], ("", ""))
            road = segments.get(row["SEG_LCD"]) or roads.get(row["ROA_LCD"])
            points[row["LCD"]] = [
                int(row["XCOORD"]) / 1e5,
                int(row["YCOORD"]) / 1e5,
                int(negative) if negative else None,
                int(positive) if positive else None,
                road or None,
                names.get(row["N1ID"]) or None,
            ]
    return points


def load(path):
    with open(path, "rb") as file:
        return json.load(file)["points"]


def keep_fetching_city(subscription, points, latest, stopped, clock=time.time):
    """Keeps latest[subscription] at (time, reading) of the city's last readable delivery; failures go to its error file."""

    def remember(reading, now):
        latest[subscription] = (now, reading)

    url, error_path = realtime.SUBSCRIPTION + subscription, f"{INCIDENTS_FILE}.{subscription}.error"
    poll(url, stopped, lambda body, now: read_incidents(body, points, now), remember, error_path, clock)


def keep_fetching_roadworks(
    subscription, latest, stopped, clock=time.time, read=read_roadworks, name="roadworks", interval=ROADWORKS_INTERVAL
):
    """Keeps latest[0] at the same of a state's works. The error file does not name the operator's subscription."""

    def remember(reading, now):
        latest[0] = (now, reading)

    url, error_path = ROADWORKS_URL.format(subscription), f"{INCIDENTS_FILE}.{name}.error"
    poll(url, stopped, read, remember, error_path, clock, interval, hidden=(subscription, "mobilithek"))


def start_incidents(points, stopped):
    latest = dict.fromkeys(os.environ.get("CITY_SUBSCRIPTIONS", " ".join(CITY_SUBSCRIPTIONS)).split())

    works, directed, saxon, mecklenburg = [None], [None], [None], [None]

    def combine(national, now):
        cities = filter(None, latest.copy().values())
        return incidents_snapshot(national, now, cities, *(filter(None, kept) for kept in (works, directed, saxon, mecklenburg)))

    def bavaria(body, now):
        return read_bavaria(body, points, now)

    for variable, subscription, kept, read, name, interval in (
        ("NRW_ROADWORKS_SUBSCRIPTION", ROADWORKS_SUBSCRIPTION, works, read_roadworks, "roadworks", ROADWORKS_INTERVAL),
        ("BAVARIA_ROADWORKS_SUBSCRIPTION", BAVARIA_SUBSCRIPTION, directed, bavaria, "bavaria", ROADWORKS_INTERVAL),
        ("SAXONY_ROADWORKS_SUBSCRIPTION", SAXONY_SUBSCRIPTION, saxon, read_saxony, "saxony", SAXONY_INTERVAL),
        ("MECKLENBURG_ROADWORKS_SUBSCRIPTION", MECKLENBURG_SUBSCRIPTION, mecklenburg, read_mecklenburg, "mecklenburg", SAXONY_INTERVAL),
    ):
        if re.fullmatch("[0-9]+", subscription):
            source = {"read": read, "name": name, "interval": interval}
            threading.Thread(target=keep_fetching_roadworks, args=(subscription, kept, stopped), kwargs=source, daemon=True).start()
        elif subscription:
            with contextlib.suppress(OSError):
                error = f"{variable} is not a number, the source stays off"
                realtime.write_atomically(f"{INCIDENTS_FILE}.{name}.error", error.encode())
    for subscription in latest:
        threading.Thread(target=keep_fetching_city, args=(subscription, points, latest, stopped), daemon=True).start()
    national = {"url": INCIDENTS_URL, "read": functools.partial(read_incidents, national=True), "convert": combine}
    threading.Thread(target=keep_fetching, args=(INCIDENTS_FILE, points, stopped), kwargs=national, daemon=True).start()


if __name__ == "__main__":
    if sys.argv[1:2] == ["lcl"] and len(sys.argv) == 4:
        made = {"made": datetime.now().astimezone().isoformat(timespec="seconds"), "points": table(sys.argv[2])}
        realtime.write_atomically(sys.argv[3], json.dumps(made, ensure_ascii=False, separators=(",", ":")).encode())
    elif sys.argv[1:]:
        raise SystemExit("usage: traffic.py [lcl <lcl-download.zip> <lcl.json>]")
    else:
        while not os.path.exists(LCL_FILE):
            # Without the table no jam can be placed; restarting in a loop would not bring it.
            with contextlib.suppress(OSError):
                realtime.write_atomically(f"{TRAFFIC_FILE}.error", f"no location table at {LCL_FILE}".encode())
            time.sleep(INTERVAL)
        points, stopped = load(LCL_FILE), threading.Event()
        start_incidents(points, stopped)
        keep_fetching(TRAFFIC_FILE, points, stopped)
