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
later; only what holds now is written.

Municipal subscriptions (CITY_SUBSCRIPTIONS) add the reports of some cities, placed by the coordinates of a street section
(a linear element or a GML line) without a direction; a section counts in the order it is drawn. A city report the national
one already covers (same situation id, or both ends within about 100 m in the same direction) is left out."""

import contextlib
import csv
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

import realtime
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
INCIDENTS_FILE = os.environ.get("INCIDENTS_FILE", "/traffic/nrw.json")
# The records a driver is told about on the way, by their kind element; a jam comes from the motorway feed with its delay, a
# lane closure from the roadworks it belongs to.
NOTICE_KINDS = ("accidentType", "roadMaintenanceType", "constructionWorkType", "vehicleObstructionType", "obstructionType")
ROAD = re.compile(r"[ABLK] ?\d+")
# Congestion becomes a notice only on a named road off the motorways; the motorway feed knows the delay there.
QUEUES = ("stationaryTraffic", "queuingTraffic", "slowTraffic")
LOCAL_ROAD = re.compile(r"[BLK] ?\d+[a-z]?\b")
LCL_FILE = os.environ.get("TRAFFIC_LCL", "/lcl/lcl.json")
INTERVAL = 60
# The Mobilithek took up to 30 s to answer this subscription (7.12.2026).
TIMEOUT = 60
# The table the jams name (country D, table 1); a jam from another table is left out rather than placed wrongly.
TABLE = ("D", "1")
# Between a jam's two locations the table steps from point to neighbouring point; a jam of 30 km spans about ten.
MAX_STEPS = 60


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
    root = ET.fromstring(body)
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


def holds(record, now):
    """Whether the record holds at now: active, or within its overall time and one of its periods when it names any. Suspended
    ones and those planned for later do not."""
    validity = child(record, "validity")
    status = text(validity, "validityStatus")
    if status == "active":
        return True
    if status != "definedByValidityTimeSpec":
        return False
    spec = child(validity, "validityTimeSpecification")
    start, end = moment(text(spec, "overallStartTime")), moment(text(spec, "overallEndTime"))
    if start is None or start > now or (end is not None and end <= now):
        return False
    periods = [element for element in spec if siri.local(element.tag) == "validPeriod"]
    # Hours of the day or exceptions within a period are not read: such a record is left out rather than taken to hold all day.
    if any(
        siri.local(part.tag) not in ("startOfPeriod", "endOfPeriod") and not unrestricted(part) for period in periods for part in period
    ):
        return False
    return not periods or any(
        (moment(text(period, "startOfPeriod")) or now) <= now < (moment(text(period, "endOfPeriod")) or LATEST) for period in periods
    )


LATEST = datetime.max.replace(tzinfo=UTC)
WEEK = frozenset(("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday"))


def unrestricted(part):
    """Whether a period part names every day of the week, as some publishers do even for continuous work."""
    return (
        siri.local(part.tag) == "recurringDayWeekMonthPeriod"
        and all(siri.local(day.tag) == "applicableDay" for day in part)
        and {day.text for day in part} == WEEK
    )


def moment(value):
    """The time, read as UTC when it names no offset."""
    found = siri.moment(value)
    return found.replace(tzinfo=UTC) if found is not None and found.tzinfo is None else found


def description(record):
    """The record's German text, its lines joined."""
    for comment in record:
        if siri.local(comment.tag) == "generalPublicComment" and text(comment, "commentType") in (None, "description"):
            value = text(comment, "comment", "values", "value")
            if value:
                return ", ".join(line.strip() for line in value.splitlines() if line.strip())
    return None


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
    carriageway = text(places, "supplementaryPositionalDescription", "affectedCarriagewayAndLanes", "carriageway")
    return {
        **({"line": line} if line else {}),
        **({"both": True} if against or text(places, "tpegLinearLocation", "tpegDirection") == "bothWays" else {}),
        **({"slip": carriageway in SLIP_ROADS} if carriageway in ("mainCarriageway", *SLIP_ROADS) else {}),
    }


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


def incidents(body, points, now, coverage=None):
    """The publication's closures and notices that hold at now, one per report: a situation with a closed carriageway is a
    closure, else one with roadworks, an accident, an obstruction or congestion on a B, L or K road is a notice; each with
    id, road, kind, text, points and offsets like a jam, how these are placed (stretch), and its traits. A report published under
    several situations is listed once. A situation that holds now but cannot be placed or read is counted as unplaced."""
    found = {"closures": [], "notices": [], "unplaced": 0}
    # VIZ.NRW publishes one report under several situations (one per source and record), identical in text and place.
    seen = set()
    # The national XML tree alone would use most of the fetcher's memory budget.
    for _, situation in ET.iterparse(io.BytesIO(body)):
        if siri.local(situation.tag) != "situation":
            continue
        try:
            entry = incident(situation, points, now, coverage)
        except (ValueError, TypeError, KeyError, IndexError):
            entry = False
        situation.clear()
        if entry is False:
            found["unplaced"] += 1
        elif entry is not None:
            key, value = entry
            same = (key, value["text"], json.dumps([value["points"], value["offsets"], value.get("line")]))
            if same not in seen:
                seen.add(same)
                found[key].append(value)
    return found


def incident(situation, points, now, coverage=None):
    """("closures" or "notices", entry) for a situation that holds now; None when none of it does, False when it cannot be placed."""
    records = [record for record in situation if siri.local(record.tag) == "situationRecord" and holds(record, now)]
    closed = [record for record in records if text(record, "roadOrCarriagewayOrLaneManagementType") == "roadClosed"]
    told = [record for record in records if any(child(record, name) is not None for name in NOTICE_KINDS)] or [
        record for record in records if text(record, "abnormalTrafficType") in QUEUES and LOCAL_ROAD.match(description(record) or "")
    ]
    if not closed and not told:
        return None
    record, key = (closed[0], "closures") if closed else (told[0], "notices")
    place = stretch(record, points)
    overall = child(situation, "situationExtension", "situationExtended", "overallSituation")
    words = description(record) or (description(overall) if overall is not None else None)
    if place is None or words is None:
        return False
    line, offsets, road, placed_by = place
    if coverage is not None:
        # ALERT-C table points may be kilometres away from the actual ends after offsets.
        original = stretch(record, {})
        if original:
            coverage[key].append(original[0])
        if situation.get("id"):
            coverage["ids"].add(situation.get("id"))
    named = ROAD.match(words)
    return key, {
        "id": situation.get("id"),
        "road": road or (named.group().replace(" ", "") if named else None),
        "kind": "roadClosed" if closed else kind(record),
        "text": words,
        "points": line,
        "offsets": offsets,
        "placed": placed_by,
        **({"line": line} if placed_by == "line" else {}),
        **traits(record, line),
    }


def nearby(line, other):
    """Both directed ends within roughly 100 m."""
    if sum((line[-1][i] - line[0][i]) * (other[-1][i] - other[0][i]) for i in (0, 1)) <= 0:
        return False
    across = 111200 * math.cos(math.radians(line[0][1]))
    return all(((line[i][0] - other[i][0]) * across) ** 2 + ((line[i][1] - other[i][1]) * 111200) ** 2 <= 100**2 for i in (0, -1))


def incidents_snapshot(body, points, now, cities=()):
    at = datetime.fromtimestamp(now, UTC)
    coverage = {"closures": [], "notices": [], "ids": set()}
    result = incidents(body, points, at, coverage)
    for fetched, publication in cities:
        if now - fetched >= 300:
            continue
        try:
            extra = incidents(publication, points, at)
        except (ET.ParseError, ValueError, LookupError):
            continue
        result["unplaced"] += extra["unplaced"]
        for key in ("closures", "notices"):
            for item in extra[key]:
                if item["id"] in coverage["ids"] or any(nearby(item["points"], line) for line in coverage[key]):
                    continue
                result[key].append(item)
                coverage[key].append(item["points"])
                if item["id"]:
                    coverage["ids"].add(item["id"])
    return {"fetched": now, **result}


def keep_fetching(path, points, stopped, clock=time.time, url=FEED_URL, convert=snapshot):
    def publish(body, now):
        value = convert(body, points, now)
        realtime.write_atomically(path, json.dumps(value, separators=(",", ":")).encode())

    poll(url, stopped, publish, f"{path}.error", clock)


def poll(url, stopped, publish, error_path, clock=time.time):
    """Re-evaluate validity even after a 304. Failed fetches never renew a snapshot."""
    etag, last = None, None
    while not stopped.is_set():
        started = clock()
        try:
            body, etag = realtime.fetch(etag, url, realtime.CLIENT_CERTIFICATE, realtime.MOBILITHEK_AUTHORITY, timeout=TIMEOUT)
            last = body if body is not None else last
            if last is None:
                raise ValueError("unchanged before the first publication")
            publish(last, clock())
            realtime.discard_snapshot(error_path)
        except Exception as error:
            etag = None
            with contextlib.suppress(OSError):
                realtime.write_atomically(error_path, f"{type(error).__name__}: {error}"[:300].encode())
        stopped.wait(max(1, INTERVAL - (clock() - started)))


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


def readable(body):
    """Raises ParseError for a body that is no XML, so a broken city delivery shows in its error file and then goes stale."""
    for _, element in ET.iterparse(io.BytesIO(body)):
        element.clear()


def keep_fetching_city(subscription, latest, stopped, clock=time.time):
    """Keeps latest[subscription] at (time, body) of the city's last readable delivery; failures go to its error file."""

    def remember(body, now):
        if latest[subscription] is None or latest[subscription][1] is not body:
            readable(body)
        latest[subscription] = (now, body)

    poll(realtime.SUBSCRIPTION + subscription, stopped, remember, f"{INCIDENTS_FILE}.{subscription}.error", clock)


def start_incidents(points, stopped):
    latest = dict.fromkeys(os.environ.get("CITY_SUBSCRIPTIONS", " ".join(CITY_SUBSCRIPTIONS)).split())

    def combine(body, table, now):
        return incidents_snapshot(body, table, now, filter(None, latest.copy().values()))

    for subscription in latest:
        threading.Thread(target=keep_fetching_city, args=(subscription, latest, stopped), daemon=True).start()
    threading.Thread(
        target=keep_fetching, args=(INCIDENTS_FILE, points, stopped), kwargs={"url": INCIDENTS_URL, "convert": combine}, daemon=True
    ).start()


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
