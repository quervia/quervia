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
codes of the same table and as TPEG coordinates from start to end in the direction of travel; a closure always closes one
direction. Much of it is planned for later; only what holds now is written."""

import contextlib
import csv
import io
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
INCIDENTS_FILE = os.environ.get("INCIDENTS_FILE", "/traffic/nrw.json")
# The records a driver is told about on the way, by their kind element; a jam comes from the motorway feed with its delay, a
# lane closure from the roadworks it belongs to.
NOTICE_KINDS = ("accidentType", "roadMaintenanceType", "constructionWorkType", "vehicleObstructionType", "obstructionType")
ROAD = re.compile(r"[ABLK] ?\d+")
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
    if any(siri.local(part.tag) not in ("startOfPeriod", "endOfPeriod") for period in periods for part in period):
        return False
    return not periods or any(
        (moment(text(period, "startOfPeriod")) or now) <= now < (moment(text(period, "endOfPeriod")) or LATEST) for period in periods
    )


LATEST = datetime.max.replace(tzinfo=UTC)


def moment(value):
    """The time, read as UTC when it names no offset."""
    found = siri.moment(value)
    return found.replace(tzinfo=UTC) if found is not None and found.tzinfo is None else found


def description(record):
    """The record's German text, its lines joined."""
    for comment in record:
        if siri.local(comment.tag) == "generalPublicComment" and text(comment, "commentType") == "description":
            value = text(comment, "comment", "values", "value")
            if value:
                return ", ".join(line.strip() for line in value.splitlines() if line.strip())
    return None


def kind(record):
    """The record's kind, such as roadClosed or roadworks, from the first element whose name ends in Type."""
    return next(
        (element.text.strip() for element in record if siri.local(element.tag).endswith("Type") and element.text and element.text.strip()),
        None,
    )


def stretch(record, points):
    """([lon, lat] points in the direction of travel, [start offset, end offset], road) of a linear location: the ALERT-C
    codes when the table places them, else the TPEG start and end; None for a point or a place this service cannot read."""
    places = child(record, "groupOfLocations")
    alert = child(places, "alertCLinear")
    table = (text(alert, "alertCLocationCountryCode"), (text(alert, "alertCLocationTableNumber") or "").lstrip("0"))
    head, tail = location(alert, "alertCMethod4PrimaryPointLocation"), location(alert, "alertCMethod4SecondaryPointLocation")
    if alert is not None and table == TABLE and head and tail:
        codes = chain(points, tail[0], head[0], text(alert, "alertCDirection", "alertCDirectionCoded"))
        if codes and len(codes) >= 2:
            entries = [points[str(code)] for code in codes]
            return [[entry[0], entry[1]] for entry in entries], [tail[1], head[1]], entries[-1][4] or entries[0][4]
    tpeg = child(places, "tpegLinearLocation")
    if tpeg is None:
        return None
    ends = [
        (number(text(child(tpeg, end, "pointCoordinates"), "longitude")), number(text(child(tpeg, end, "pointCoordinates"), "latitude")))
        for end in ("from", "to")
    ]
    if any(value is None for end in ends for value in end) or ends[0] == ends[1]:
        return None
    return [list(end) for end in ends], [0, 0], None


def incidents(body, points, now):
    """The publication's closures and notices that hold at now, one per report: a situation with a closed carriageway is a
    closure, else one with roadworks, an accident or an obstruction is a notice; each with id, road, kind, text, points and
    offsets like a jam. A report published under several situations is listed once. A situation that holds now but cannot be
    placed or read is counted as unplaced."""
    found = {"closures": [], "notices": [], "unplaced": 0}
    # VIZ.NRW publishes one report under several situations (one per source and record), identical in text and place.
    seen = set()
    # The national XML tree alone would use most of the fetcher's memory budget.
    for _, situation in ET.iterparse(io.BytesIO(body)):
        if siri.local(situation.tag) != "situation":
            continue
        try:
            entry = incident(situation, points, now)
        except (ValueError, TypeError, KeyError, IndexError):
            entry = False
        situation.clear()
        if entry is False:
            found["unplaced"] += 1
        elif entry is not None:
            key, value = entry
            same = (key, value["text"], json.dumps(value["points"]), json.dumps(value["offsets"]))
            if same not in seen:
                seen.add(same)
                found[key].append(value)
    return found


def incident(situation, points, now):
    """("closures" or "notices", entry) for a situation that holds now; None when none of it does, False when it cannot be placed."""
    records = [record for record in situation if siri.local(record.tag) == "situationRecord" and holds(record, now)]
    closed = [record for record in records if text(record, "roadOrCarriagewayOrLaneManagementType") == "roadClosed"]
    told = [record for record in records if any(child(record, name) is not None for name in NOTICE_KINDS)]
    # Only use congestion as a notice on explicitly named non-motorway roads. BAB already supplies motorway delays.
    if not closed and not told:
        told = [
            record
            for record in records
            if text(record, "abnormalTrafficType") in ("stationaryTraffic", "queuingTraffic", "slowTraffic")
            and re.match(r"[BLK] ?\d+\b", description(record) or "")
        ]
    if not closed and not told:
        return None
    record, key = (closed[0], "closures") if closed else (told[0], "notices")
    place, words = stretch(record, points), description(record)
    if place is None or words is None:
        return False
    line, offsets, road = place
    named = ROAD.match(words)
    return key, {
        "id": situation.get("id"),
        "road": road or (named.group().replace(" ", "") if named else None),
        "kind": kind(record),
        "text": words,
        "points": line,
        "offsets": offsets,
    }


def incidents_snapshot(body, points, now):
    return {"fetched": now, **incidents(body, points, datetime.fromtimestamp(now, UTC))}


def keep_fetching(path, points, stopped, clock=time.time, url=FEED_URL, convert=snapshot):
    """The last failure's kind is left next to the file; the gateway ignores a file older than a few minutes, so a failing
    fetch shows no jams rather than old ones. convert(body, points, now) makes the file's content. An unchanged publication is
    converted again: a closure planned for later begins, and one that is over ends, without a new publication."""
    etag, last = None, None
    while not stopped.is_set():
        started = clock()
        try:
            body, etag = realtime.fetch(etag, url, realtime.CLIENT_CERTIFICATE, realtime.MOBILITHEK_AUTHORITY, timeout=TIMEOUT)
            last = body if body is not None else last
            if last is None:
                raise ValueError("unchanged before the first publication")
            value = convert(last, points, clock())
            realtime.write_atomically(path, json.dumps(value, separators=(",", ":")).encode())
            realtime.discard_snapshot(f"{path}.error")
        except Exception as error:
            etag = None
            with contextlib.suppress(OSError):
                realtime.write_atomically(f"{path}.error", f"{type(error).__name__}: {error}"[:300].encode())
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
        threading.Thread(
            target=keep_fetching,
            args=(INCIDENTS_FILE, points, stopped),
            kwargs={"url": INCIDENTS_URL, "convert": incidents_snapshot},
            daemon=True,
        ).start()
        keep_fetching(TRAFFIC_FILE, points, stopped)
