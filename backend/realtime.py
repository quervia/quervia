"""Fetches the public GTFS-Realtime stream on a fixed timer (`realtime.py fetch`) and serves only the trips of the active
release inside the internal network (`realtime.py`). The two run as separate services that share only a snapshot file: the
fetcher is the only one with internet and takes no requests, and the server judges the snapshot's age itself, so a dead or
hung fetcher still makes the router fall back to the timetable."""
import array
import base64
import collections
import csv
import gzip
import io
import json
import os
import sys
import threading
import time
import urllib.error
import urllib.request
import zipfile
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from protobuf import field, fields

FEED_URL = os.environ.get("REALTIME_FEED_URL", "https://realtime.gtfs.de/realtime-free.pb")
RELEASE_DIR = os.environ.get("RELEASE_DIR", "/release")
SNAPSHOT_FILE = os.environ.get("REALTIME_SNAPSHOT", "/snapshot/current.json")
FEEDS = ("fv", "rv", "nv")
INTERVAL = 60
# Older delays mislead more than the timetable does; the router then gets an empty dataset and plans by timetable again.
STALE_AFTER = 300
MAX_BYTES = 256 << 20
USER_AGENT = "open-maps-realtime"
SKIPPED = 1
CANCELED = 3
# Leaving more than this ahead of the timetable, a trip carries another vehicle's times: gtfs.de gave the 17:52 tram 66 from Bad
# Honnef the stops of one running half an hour earlier, 27 minutes early from Bonn on (#116). MOTIS would plan with a tram that
# does not exist, so such a trip goes out and runs by timetable. On 26.11.2026 about half a percent of the trips were that early, some by
# exactly a day; a minute or two early stays.
EARLIEST = -10 * 60
# With the timetable at hand a trip can also be checked against itself. gtfs.de gave tram 16 from Bad Godesberg at 15:05 a delay of
# 28 minutes at its first stop that shrank by a minute per stop, so it reached the next 17 stops within two minutes and MOTIS showed
# them all at the same time (#116). A trip goes out when, at two stops in a row, it has covered FAST_SPAN or more of driving time
# (the timetable without its planned stops) in less than a FAST_SHARE of it, or in negative time: no tram, bus or train catches up
# that fast. Single stops stay: in the local feeds one stop is often several minutes off its neighbours or reported on time between
# late ones, and on 26.11.2026 a check that did not allow for that would have dropped 2.5 % of the local trips.
FAST_SPAN = 10 * 60
FAST_SHARE = 4
UNKNOWN = 0xFFFF


class Timetable(dict):
    """Stop count per trip id of one feed, read like a Counter, and the planned minutes after midnight of arrival and departure
    at each stop sequence, all trips in one array: a dict entry per stop would not fit for all of Germany. A trip's entry keeps its
    count in the low 16 bits, the number of its sequences above that and where its minutes start (plus one; 0: none) above 32."""

    def __init__(self):
        super().__init__()
        self.minutes = array.array("H")

    def __getitem__(self, trip):
        return super().__getitem__(trip) & 0xFFFF

    def add(self, trip, count, start=None, sequences=0):
        if trip in self:
            # Its rows were not in one block; the count still holds, the minutes are dropped.
            count, start = count + self[trip], None
        super().__setitem__(trip, count | (0 if start is None else sequences << 16 | start + 1 << 32))

    def planned(self, trip):
        """Per stop sequence (arrival, departure) in seconds after midnight, None where unknown; None without a timetable."""
        value = dict.get(self, trip, 0)
        if not value >> 32:
            return None
        start, sequences = (value >> 32) - 1, value >> 16 & 0xFFFF
        times = self.minutes[2 * start:2 * (start + sequences)]
        return [None if UNKNOWN in times[i:i + 2] else (times[i] * 60, times[i + 1] * 60) for i in range(0, len(times), 2)]


def minutes(value):
    hours, minutes, _ = value.split(":")
    return int(hours) * 60 + int(minutes)


def read_timetable(lines):
    """stop_times.txt as a Timetable. Minutes are kept for trips whose rows come in one block with rising stop sequences."""
    rows = csv.reader(lines)
    header = next(rows, [])
    table = Timetable()
    try:
        trip_column = header.index("trip_id")
    except ValueError:
        return table
    columns = [header.index(name) if name in header else None for name in ("stop_sequence", "arrival_time", "departure_time")]
    timed = None not in columns
    trip, count, start, last = None, 0, 0, -1
    for row in rows:
        if row[trip_column] != trip:
            if trip is not None:
                table.add(trip, count, start if start is not None else None, last + 1)
            trip, count, start, last = row[trip_column], 0, (len(table.minutes) // 2 if timed else None), -1
        count += 1
        if start is None:
            continue
        try:
            sequence, arrival, departure = int(row[columns[0]]), minutes(row[columns[1]]), minutes(row[columns[2]])
        except (ValueError, IndexError):
            sequence = arrival = departure = None
        if sequence is None or not last < sequence < last + 1 + 50 or not 0 <= arrival <= departure < UNKNOWN:
            del table.minutes[2 * start:]
            start = None
            continue
        table.minutes.extend([UNKNOWN] * (2 * (sequence - last - 1)) + [arrival, departure])
        last = sequence
    if trip is not None:
        table.add(trip, count, start, last + 1)
    return table


def release_trips(folder):
    """The timetable of each feed of the active release; a release without gtfs.de timetables has none, and nothing is
    fetched."""
    trips = {}
    for feed in FEEDS:
        try:
            with zipfile.ZipFile(os.path.join(folder, f"{feed}.gtfs.zip")) as timetable:
                trips[feed] = read_timetable(io.TextIOWrapper(timetable.open("stop_times.txt"), "utf-8-sig"))
        except (OSError, KeyError, zipfile.BadZipFile):
            trips[feed] = Timetable()
    return trips


def trip_id(entity):
    for number, value in fields(entity):
        if number == 3:
            for update_field, update in fields(value):
                if update_field == 1:
                    for descriptor_field, descriptor in fields(update):
                        if descriptor_field == 1:
                            return descriptor.decode(errors="replace")
    return None


def skipped_everywhere(entity, stops):
    """gtfs.de reports a cancelled trip as every stop SKIPPED; a router then drops the stops but may still call the trip running."""
    update = next((value for number, value in fields(entity) if number == 3), b"")
    relations = [dict(fields(value)).get(5, 0) for number, value in fields(update) if number == 2]
    return len(relations) == stops and all(relation == SKIPPED for relation in relations)


def signed(value):
    """int32/int64 varints carry negative numbers as 64-bit two's complement."""
    return value - (1 << 64) if value >= 1 << 63 else value


def stop_delays(entity):
    """The trip's own delay, and per reported stop (sequence, arrival delay, departure delay), each standing in for the other
    when only one is given; skipped stops and stops given only as clock times are left out."""
    update = next((value for number, value in fields(entity) if number == 3), b"")
    trip_delay, stops = None, []
    for number, value in fields(update):
        if number == 5 and type(value) is int:
            trip_delay = signed(value)
        elif number == 2:
            stop = dict.fromkeys((1, 2, 3, 5))
            for stop_field, stop_value in fields(value):
                if stop_field in (2, 3):
                    stop[stop_field] = next((signed(delay) for delay_field, delay in fields(stop_value)
                                             if delay_field == 1 and type(delay) is int), None)
                elif stop_field in (1, 5) and type(stop_value) is int:
                    stop[stop_field] = stop_value
            arrival, departure = stop[2], stop[3]
            if stop[5] != SKIPPED and stop[1] is not None and (arrival, departure) != (None, None):
                stops.append((stop[1], arrival if arrival is not None else departure, departure if departure is not None else arrival))
    return trip_delay, sorted(stops)


def caught_up(stops):
    """Whether a delay drops by enough below an earlier departure delay for the check against the timetable to find anything;
    the other trips need not be looked up."""
    most = None
    for _, arrival, departure in stops:
        if most is not None and min(arrival, departure) < most - FAST_SPAN * (FAST_SHARE - 1) // FAST_SHARE:
            return True
        most = departure if most is None else max(most, departure)
    return False


def driving_times(planned):
    """Per stop sequence the planned time with all earlier planned stops taken out, so delay made up while standing counts."""
    driving, standing = [], 0
    for times in planned:
        driving.append(None if times is None else times[0] - standing)
        if times is not None:
            standing += times[1] - times[0]
    return driving


def implausible(entity, timetable=lambda: None):
    """Whether the feed's times for this trip cannot be right; see EARLIEST and FAST_SPAN. A stop counts by its departure, the
    last one by its arrival: gtfs.de also sends an arrival at the first stop, up to 47 minutes before the departure there, trains
    with slack arrive early but wait, and local trips are often reported on time on arrival and late on departure."""
    trip_delay, stops = stop_delays(entity)
    if (trip_delay is not None and trip_delay < EARLIEST) or any(departure < EARLIEST for _, _, departure in stops):
        return True
    if not caught_up(stops):
        return False
    planned = timetable()
    if not planned or any(sequence >= len(planned) for sequence, _, _ in stops):
        return False
    driving = driving_times(planned)
    # From a to b in less than the share of the driving time: FAST_SHARE * at(b) - driving(b) < FAST_SHARE * at(a) - driving(a).
    fastest, waiting, in_a_row = None, collections.deque(), 0
    for sequence, arrival_delay, departure_delay in stops:
        if planned[sequence] is None:
            continue
        planned_arrival, planned_departure = planned[sequence]
        at = planned_arrival + arrival_delay if sequence == len(planned) - 1 else planned_departure + departure_delay
        while waiting and waiting[0][0] <= driving[sequence] - FAST_SPAN:
            earlier = waiting.popleft()[1]
            fastest = earlier if fastest is None else max(fastest, earlier)
        in_a_row = in_a_row + 1 if fastest is not None and FAST_SHARE * at - driving[sequence] < fastest else 0
        if in_a_row == 2:
            return True
        waiting.append((driving[sequence], FAST_SHARE * (planned_departure + departure_delay) - driving[sequence]))
    return False


def cancelled(entity):
    """The same trip, cancelled as a whole. Only the descriptor's string and varint fields are carried over."""
    entity_id = next((value for number, value in fields(entity) if number == 1), b"")
    update = next(value for number, value in fields(entity) if number == 3)
    descriptor = next(value for number, value in fields(update) if number == 1)
    kept = b"".join(field(number, value) for number, value in fields(descriptor) if number in (1, 2, 3, 5, 6))
    return field(1, entity_id) + field(3, field(1, kept + field(4, CANCELED)))


def feed_message(header, entities):
    return field(1, header) + b"".join(field(2, entity) for entity in entities)


def empty_message(now):
    """A full dataset without updates: the router drops what it applied before and plans by timetable."""
    return feed_message(field(1, b"2.0") + field(2, 0) + field(3, int(now)), [])


def split(data, trips):
    """Trip updates sorted into the release's feeds; alerts, vehicle positions, other areas' trips and implausible trips
    are dropped."""
    header, kept, unmatched = None, {feed: [] for feed in trips}, 0
    cancellations, dropped = {feed: 0 for feed in trips}, {feed: 0 for feed in trips}
    for number, value in fields(data):
        if number == 1:
            header = value
        elif number == 2:
            trip = trip_id(value)
            if trip is None:
                continue
            feed = next((name for name, ids in trips.items() if trip in ids), None)
            if not feed:
                unmatched += 1
            elif implausible(value, lambda: trips[feed].planned(trip) if isinstance(trips[feed], Timetable) else None):
                dropped[feed] += 1
            elif skipped_everywhere(value, trips[feed][trip]):
                kept[feed].append(cancelled(value))
                cancellations[feed] += 1
            else:
                kept[feed].append(value)
    if header is None:
        raise ValueError("no header")
    timestamp = dict(fields(header)).get(3)
    if type(timestamp) is not int:
        raise ValueError("no timestamp")
    return {"timestamp": timestamp, "messages": {feed: feed_message(header, entities) for feed, entities in kept.items()},
            "tripUpdates": {feed: len(entities) for feed, entities in kept.items()}, "unmatchedTripUpdates": unmatched,
            "cancelledTrips": cancellations, "implausibleTrips": dropped}


def encode(value):
    return json.dumps({**value, "messages": {feed: base64.b64encode(message).decode() for feed, message in value["messages"].items()}}).encode()


def decode(data):
    value = json.loads(data)
    if type(value["timestamp"]) is not int:
        raise ValueError("no timestamp")
    return {**value, "messages": {feed: base64.b64decode(message, validate=True) for feed, message in value["messages"].items()}}


def write_snapshot(path, value):
    """Replaced in one step, so the server never reads half a file."""
    partial = f"{path}.partial"
    with open(partial, "wb") as file:
        file.write(encode(value))
    os.replace(partial, path)


def discard_snapshot(path):
    """A new release renumbers trip ids, so the previous release's delays could land on other trips."""
    try:
        os.remove(path)
    except FileNotFoundError:
        pass


class Snapshot:
    def __init__(self, path, clock=time.time):
        self.path, self.clock, self.lock, self.loaded = path, clock, threading.Lock(), (None, None)

    def last(self):
        try:
            stat = os.stat(self.path)
        except OSError:
            return None
        version = (stat.st_ino, stat.st_mtime_ns, stat.st_size)
        with self.lock:
            if self.loaded[0] != version:
                try:
                    with open(self.path, "rb") as file:
                        self.loaded = (version, decode(file.read()))
                except (OSError, ValueError, KeyError, TypeError, AttributeError):
                    self.loaded = (version, None)
            return self.loaded[1]

    def fresh(self):
        value = self.last()
        return value if value and self.clock() - value["timestamp"] <= STALE_AFTER else None

    def message(self, feed):
        value = self.fresh()
        return value["messages"].get(feed, empty_message(self.clock())) if value else empty_message(self.clock())

    def status(self):
        last = self.last()
        return {"fresh": self.fresh() is not None, "feedTimestamp": last and last["timestamp"],
                "tripUpdates": last and last["tripUpdates"], "unmatchedTripUpdates": last and last["unmatchedTripUpdates"],
                "cancelledTrips": last and last.get("cancelledTrips"), "implausibleTrips": last and last.get("implausibleTrips")}


def fetch(etag):
    """The whole public file, or None when it has not changed since the given ETag."""
    headers = {"User-Agent": USER_AGENT, "Accept-Encoding": "gzip", **({"If-None-Match": etag} if etag else {})}
    try:
        with urllib.request.urlopen(urllib.request.Request(FEED_URL, headers=headers), timeout=30) as response:
            body = response.read(MAX_BYTES + 1)
            if len(body) > MAX_BYTES:
                raise ValueError("too large")
            if response.headers.get("Content-Encoding") == "gzip":
                body = gzip.decompress(body)
            return body, response.headers.get("ETag")
    except urllib.error.HTTPError as error:
        error.close()
        if error.code == 304:
            return None, etag
        raise


def keep_fetching(path, trips, stopped):
    etag = None
    while any(trips.values()) and not stopped.is_set():
        try:
            body, etag = fetch(etag)
            if body is not None:
                write_snapshot(path, split(body, trips))
        except Exception:
            # Stays on the last snapshot; once that is stale, the router is told to plan by timetable.
            etag = None
        stopped.wait(INTERVAL)


def handler(snapshot):
    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *_):
            pass

        def respond(self, body, content_type):
            self.send_response(200)
            self.send_header("Content-Type", content_type)
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def do_GET(self):
            feed = self.path.removeprefix("/trip-updates/")
            if self.path == "/status":
                self.respond(json.dumps(snapshot.status()).encode(), "application/json")
            elif feed in FEEDS:
                self.respond(snapshot.message(feed), "application/x-protobuf")
            else:
                self.send_error(404)

    return Handler


class Server(ThreadingHTTPServer):
    def handle_error(self, request, client_address):
        pass


if __name__ == "__main__":
    if sys.argv[1:] == ["fetch"]:
        discard_snapshot(SNAPSHOT_FILE)
        keep_fetching(SNAPSHOT_FILE, release_trips(RELEASE_DIR), threading.Event())
        # Exiting would make Docker restart it in a loop for a release without gtfs.de timetables.
        threading.Event().wait()
    else:
        Server(("0.0.0.0", 8080), handler(Snapshot(SNAPSHOT_FILE))).serve_forever()
