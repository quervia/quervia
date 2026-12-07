"""Fetches the motorway traffic jams of Die Autobahn GmbH once a minute (`traffic.py`) and writes them, each as a line of
points, to the volume the gateway reads (services.Traffic). Like realtime-fetch it reaches the internet, takes no requests and
sends nothing that depends on a user.

The jams come from the Mobilithek subscription "Verkehrsmeldungen BAB" as DATEX II 2.0. A jam names its place only by ALERT-C
location codes (method 4): the head at the primary location, the tail at the secondary one, each moved by an offset in metres.
The codes are those of the German TMC location code list (LCL) of the BASt (CC BY 4.0), which `traffic.py lcl <zip> <out>`
turns once into the compact table this service reads.

A jam ends by leaving the publication; there are no end records. Nor are there coordinates, road numbers or names in it."""

import contextlib
import csv
import io
import json
import math
import os
import sys
import threading
import time
import xml.etree.ElementTree as ET
import zipfile
from datetime import datetime

import realtime
import siri

# Verkehrsmeldungen BAB (Die Autobahn GmbH des Bundes), DATEX II 2.0, a new publication every minute.
FEED_URL = os.environ.get("TRAFFIC_FEED_URL", realtime.SUBSCRIPTION + "1065994902495264768")
TRAFFIC_FILE = os.environ.get("TRAFFIC_FILE", "/traffic/current.json")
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


def keep_fetching(path, points, stopped, clock=time.time):
    """The last failure's kind is left next to the file; the gateway ignores a file older than a few minutes, so a failing
    fetch shows no jams rather than old ones."""
    etag, value = None, None
    while not stopped.is_set():
        started = clock()
        try:
            body, etag = realtime.fetch(etag, FEED_URL, realtime.CLIENT_CERTIFICATE, realtime.MOBILITHEK_AUTHORITY, timeout=TIMEOUT)
            if body is None and value is not None:
                # Unchanged: the jams still hold, only their age is new.
                value["fetched"] = clock()
            elif body is not None:
                value = snapshot(body, points, clock())
            else:
                raise ValueError("unchanged before the first publication")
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
        keep_fetching(TRAFFIC_FILE, load(LCL_FILE), threading.Event())
