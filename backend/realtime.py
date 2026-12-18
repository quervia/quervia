"""Fetches GTFS-Realtime streams on a fixed timer (`realtime.py fetch`) and serves only the trips of the active release inside
the internal network (`realtime.py`). The two run as separate services that share only snapshot files, one per source: the
fetcher is the only one with internet and takes no requests, and the server judges each snapshot's age itself, so a dead or
hung fetcher still makes the router fall back to the timetable.

Sources: gtfs.de's public stream for its feeds, and for releases built from DELFI, DELFI's own stream, which the
Mobilithek hands only to a subscriber's client certificate, filled up with DELFI's SIRI ET Bahndaten for the trains that stream
leaves out (siri.py)."""

import array
import base64
import collections
import contextlib
import csv
import dataclasses
import gzip
import io
import json
import os
import ssl
import sys
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import zipfile
from collections.abc import Callable, Iterable, Mapping
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from socket import socket
from types import MappingProxyType
from typing import Any

import protobuf
import siri

Planned = list[tuple[int, int] | None]
Delay = tuple[int, int, int]
SnapshotData = dict[str, Any]
Clock = Callable[[], float]
Platforms = dict[str, dict[str, dict[str, list[str | None]]]]
field: Callable[[int, bytes | int], bytes] = protobuf.field
fields: Callable[[bytes], Iterable[tuple[int, Any]]] = protobuf.fields
read_lines: Callable[[str], siri.Lines] = siri.read_lines
trip_updates: Callable[[bytes, siri.Lines, Callable[[str], Planned | None], bool], tuple[dict[str, bytes], dict[str, int], Platforms]] = (
    siri.trip_updates
)

FEED_URL = os.environ.get("REALTIME_FEED_URL", "https://realtime.gtfs.de/realtime-free.pb")
# DELFI-Realtime GTFS-RT Trip Updates (Mobilithek offer 858688352316981248, CC BY-SA 4.0), pulled once a minute through the
# project's subscription. The Mobilithek answers only with the subscriber's machine certificate, which the server keeps outside
# the repository and mounts read-only for this service alone (docs/hosting.md).
SUBSCRIPTION = "https://mobilithek.info:8443/mobilithek/api/v1.0/container/subscription?subscriptionID="
DELFI_FEED_URL = os.environ.get("DELFI_REALTIME_URL", SUBSCRIPTION + "1065963649532411904")
# DELFI-Realtime SIRI ET Bahndaten (Mobilithek offer 832259263033151488, CC BY-SA 4.0): regional and suburban trains, a full
# delivery every five minutes, on the same subscription certificate.
DELFI_SIRI_URL = os.environ.get("DELFI_SIRI_URL", SUBSCRIPTION + "1065993452260302848")
# DELFI's regional SIRI ET deliveries (CC BY-SA 4.0, same certificate), every mode: the GTFS-RT stream lacks Berlin's U-Bahn
# entirely and has only part of the others' trips. Name, URL; one subscription per regional offer.
DELFI_SIRI_REGIONS = (
    ("vbb", SUBSCRIPTION + "1066070694852173824"),
    ("vrr", SUBSCRIPTION + "1066070963316817920"),
    ("nord", SUBSCRIPTION + "1066070820051992576"),
    ("bayern", SUBSCRIPTION + "1066070923915698176"),
    ("vrs", SUBSCRIPTION + "1066154047118753792"),
    ("rmv", SUBSCRIPTION + "1066154340594188288"),
    ("vrn", SUBSCRIPTION + "1066154569242443776"),
    ("vvo", SUBSCRIPTION + "1066154615828578304"),
    ("nasa", SUBSCRIPTION + "1066154836507688960"),
    ("vmt", SUBSCRIPTION + "1066154719444697088"),
    ("saar", SUBSCRIPTION + "1066154538674356224"),
    ("sh", SUBSCRIPTION + "1066154473641672704"),
    ("mv", SUBSCRIPTION + "1066154248529182720"),
    ("bw", SUBSCRIPTION + "1066154867839344640"),
)
CLIENT_CERTIFICATE = os.environ.get("REALTIME_CLIENT_CERTIFICATE", "/secrets/mobilithek.pem")
# The Mobilithek's server certificate chains up to this root, which the image's CA bundle (Debian bookworm, 2025) lacks; the
# DELFI fetch trusts it alone. Valid until 27.3.2048.
MOBILITHEK_AUTHORITY = os.environ.get(
    "REALTIME_SERVER_AUTHORITY",
    os.path.join(os.path.dirname(os.path.abspath(__file__)), "certificates", "telekom-security-tls-rsa-root-2023.pem"),
)
RELEASE_DIR = os.environ.get("RELEASE_DIR", "/release")
SNAPSHOT_FILE = os.environ.get("REALTIME_SNAPSHOT", "/snapshot/current.json")
# Each source fills the release's feeds it names; a release without any of them leaves the source unfetched. gtfs.de's stream
# keeps its snapshot file from before DELFI, so a server and a fetcher of different versions still find each other.
SOURCES = {"gtfs.de": ("fv", "rv", "nv"), "delfi": ("delfi",)}
FEEDS = tuple(feed for feeds in SOURCES.values() for feed in feeds)
INTERVAL = 60
SIRI_INTERVAL = 300
# The Mobilithek took 23 s to start a delivery at times (5.12.2026), and one probe timed out at 30 s.
SIRI_TIMEOUT = 120
# How often the supplement looks whether a delivery is due.
SIRI_POLL = 15
# SIRI's delays are dropped when no delivery came for this long, like a stale snapshot.
SIRI_STALE_AFTER = 900
# Older delays mislead more than the timetable does; the router then gets an empty dataset and plans by timetable again.
STALE_AFTER = 300
MAX_BYTES = 256 << 20
USER_AGENT = "open-maps-realtime"
SKIPPED = 1
CANCELED = 3
# Leaving more than this ahead of the timetable, a trip carries another vehicle's times: gtfs.de gave the 17:52 tram 66 from Bad
# Honnef the stops of one running half an hour earlier, 27 minutes early from Bonn on. MOTIS would plan with a tram that
# does not exist, so such a trip goes out and runs by timetable. On 26.11.2026 about half a percent of the trips were that early, some by
# exactly a day; a minute or two early stays.
EARLIEST = -10 * 60
# With the timetable at hand a trip can also be checked against itself. gtfs.de gave tram 16 from Bad Godesberg at 15:05 a delay of
# 28 minutes at its first stop that shrank by a minute per stop, so it reached the next 17 stops within two minutes and MOTIS showed
# them all at the same time. A trip goes out when, at two stops in a row, it has covered FAST_SPAN or more of driving time
# (the timetable without its planned stops) in less than a FAST_SHARE of it, or in negative time: no tram, bus or train catches up
# that fast. Single stops stay: in the local feeds one stop is often several minutes off its neighbours or reported on time between
# late ones, and on 26.11.2026 a check that did not allow for that would have dropped 2.5 % of the local trips.
FAST_SPAN = 10 * 60
FAST_SHARE = 4
UNKNOWN = 0xFFFF
# A plan has at most a few connections with a few rides each.
MAX_PLATFORM_TRIPS = 64


class Timetable(dict[str, int]):
    """Stop count per trip id of one feed, read like a Counter, and the planned minutes after midnight of arrival and departure
    at each stop sequence, all trips in one array: a dict entry per stop would not fit for all of Germany. A trip's entry keeps its
    count in the low 16 bits, the number of its sequences above that and where its minutes start (plus one; 0: none) above 32."""

    def __init__(self) -> None:
        super().__init__()
        self.minutes = array.array("H")

    def __getitem__(self, trip: str) -> int:
        return super().__getitem__(trip) & 0xFFFF

    def add(self, trip: str, count: int, start: int | None = None, sequences: int = 0) -> None:
        if trip in self:
            # Its rows were not in one block; the count still holds, the minutes are dropped.
            count, start = count + self[trip], None
        super().__setitem__(trip, count | (0 if start is None else sequences << 16 | start + 1 << 32))

    def planned(self, trip: str) -> Planned | None:
        """Per stop sequence (arrival, departure) in seconds after midnight, None where unknown; None without a timetable."""
        value = dict.get(self, trip, 0)
        if not value >> 32:
            return None
        start, sequences = (value >> 32) - 1, value >> 16 & 0xFFFF
        times = self.minutes[2 * start : 2 * (start + sequences)]
        return [None if UNKNOWN in times[i : i + 2] else (times[i] * 60, times[i + 1] * 60) for i in range(0, len(times), 2)]


def minutes(value: str) -> int:
    hours, minutes, _ = value.split(":")
    return int(hours) * 60 + int(minutes)


def read_timetable(lines: Iterable[str]) -> Timetable:
    """stop_times.txt as a Timetable. Minutes are kept for trips whose rows come in one block with rising stop sequences."""
    rows = csv.reader(lines)
    header = next(rows, [])
    table = Timetable()
    try:
        trip_column = header.index("trip_id")
    except ValueError:
        return table
    names = ("stop_sequence", "arrival_time", "departure_time")
    columns = [header.index(name) for name in names if name in header]
    timed = len(columns) == len(names)
    start: int | None
    trip, count, start, last = None, 0, 0, -1
    for row in rows:
        if row[trip_column] != trip:
            if trip is not None:
                table.add(trip, count, start, last + 1)
            trip, count, start, last = row[trip_column], 0, (len(table.minutes) // 2 if timed else None), -1
        count += 1
        if start is None:
            continue
        try:
            sequence, arrival, departure = int(row[columns[0]]), minutes(row[columns[1]]), minutes(row[columns[2]])
        except (ValueError, IndexError):
            sequence = arrival = departure = -1
        if not last < sequence < last + 1 + 50 or not 0 <= arrival <= departure < UNKNOWN:
            del table.minutes[2 * start :]
            start = None
            continue
        table.minutes.extend([UNKNOWN] * (2 * (sequence - last - 1)) + [arrival, departure])
        last = sequence
    if trip is not None:
        table.add(trip, count, start, last + 1)
    return table


def release_trips(folder: str) -> dict[str, Timetable]:
    """The timetable of each feed of the active release; a feed the release does not have is empty, and a source without any
    of its feeds is not fetched."""
    trips = {}
    for feed in FEEDS:
        try:
            with zipfile.ZipFile(os.path.join(folder, f"{feed}.gtfs.zip")) as timetable:
                trips[feed] = read_timetable(io.TextIOWrapper(timetable.open("stop_times.txt"), "utf-8-sig"))
        except (OSError, KeyError, zipfile.BadZipFile):
            trips[feed] = Timetable()
    return trips


def trip_id(entity: bytes) -> str | None:
    for number, value in fields(entity):
        if number == 3:
            for update_field, update in fields(value):
                if update_field == 1:
                    for descriptor_field, descriptor in fields(update):
                        if descriptor_field == 1 and isinstance(descriptor, bytes):
                            return descriptor.decode(errors="replace")
    return None


def skipped_everywhere(entity: bytes, stops: int) -> bool:
    """gtfs.de reports a cancelled trip as every stop SKIPPED; a router then drops the stops but may still call the trip running."""
    update = next((value for number, value in fields(entity) if number == 3), b"")
    relations = [dict(fields(value)).get(5, 0) for number, value in fields(update) if number == 2]
    return len(relations) == stops and all(relation == SKIPPED for relation in relations)


def signed(value: int) -> int:
    """int32/int64 varints carry negative numbers as 64-bit two's complement."""
    return value - (1 << 64) if value >= 1 << 63 else value


def stop_delays(entity: bytes) -> tuple[int | None, list[Delay]]:
    """The trip's own delay, and per reported stop (sequence, arrival delay, departure delay), each standing in for the other
    when only one is given; skipped stops and stops given only as clock times are left out."""
    update = next((value for number, value in fields(entity) if number == 3), b"")
    trip_delay, stops = None, []
    for number, value in fields(update):
        if number == 5 and type(value) is int:
            trip_delay = signed(value)
        elif number == 2:
            stop: dict[int, int | None] = dict.fromkeys((1, 2, 3, 5))
            for stop_field, stop_value in fields(value):
                if stop_field in (2, 3):
                    stop[stop_field] = next(
                        (signed(delay) for delay_field, delay in fields(stop_value) if delay_field == 1 and type(delay) is int), None
                    )
                elif stop_field in (1, 5) and type(stop_value) is int:
                    stop[stop_field] = stop_value
            arrival, departure = stop[2], stop[3]
            sequence = stop[1]
            if sequence is None or stop[5] == SKIPPED:
                continue
            if arrival is not None:
                stops.append((sequence, arrival, departure if departure is not None else arrival))
            elif departure is not None:
                stops.append((sequence, departure, departure))
    return trip_delay, sorted(stops)


def caught_up(stops: list[Delay]) -> bool:
    """Whether a delay drops by enough below an earlier departure delay for the check against the timetable to find anything;
    the other trips need not be looked up."""
    most = None
    for _, arrival, departure in stops:
        if most is not None and min(arrival, departure) < most - FAST_SPAN * (FAST_SHARE - 1) // FAST_SHARE:
            return True
        most = departure if most is None else max(most, departure)
    return False


def driving_times(planned: Planned) -> list[int | None]:
    """Per stop sequence the planned time with all earlier planned stops taken out, so delay made up while standing counts."""
    driving, standing = [], 0
    for times in planned:
        driving.append(None if times is None else times[0] - standing)
        if times is not None:
            standing += times[1] - times[0]
    return driving


def implausible(entity: bytes, timetable: Callable[[], Planned | None] = lambda: None) -> bool:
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
    waiting: collections.deque[tuple[int, int]]
    fastest, waiting, in_a_row = None, collections.deque(), 0
    for sequence, arrival_delay, departure_delay in stops:
        times, driven = planned[sequence], driving[sequence]
        if times is None or driven is None:
            continue
        planned_arrival, planned_departure = times
        at = planned_arrival + arrival_delay if sequence == len(planned) - 1 else planned_departure + departure_delay
        while waiting and waiting[0][0] <= driven - FAST_SPAN:
            earlier = waiting.popleft()[1]
            fastest = earlier if fastest is None else max(fastest, earlier)
        in_a_row = in_a_row + 1 if fastest is not None and FAST_SHARE * at - driven < fastest else 0
        if in_a_row == 2:
            return True
        waiting.append((driven, FAST_SHARE * (planned_departure + departure_delay) - driven))
    return False


def cancelled(entity: bytes) -> bytes:
    """The same trip, cancelled as a whole. Only the descriptor's string and varint fields are carried over."""
    entity_id = next((value for number, value in fields(entity) if number == 1), b"")
    update = next(value for number, value in fields(entity) if number == 3)
    descriptor = next(value for number, value in fields(update) if number == 1)
    kept = b"".join(field(number, value) for number, value in fields(descriptor) if number in (1, 2, 3, 5, 6))
    return field(1, entity_id) + field(3, field(1, kept + field(4, CANCELED)))


def schedule_relationship(entity: bytes) -> int:
    update = next((value for number, value in fields(entity) if number == 3), b"")
    descriptor = next((value for number, value in fields(update) if number == 1), b"")
    return next((value for number, value in fields(descriptor) if number == 4 and type(value) is int), 0)


def feed_message(header: bytes, entities: Iterable[bytes]) -> bytes:
    return field(1, header) + b"".join(field(2, entity) for entity in entities)


def empty_message(now: float) -> bytes:
    """A full dataset without updates: the router drops what it applied before and plans by timetable."""
    return feed_message(field(1, b"2.0") + field(2, 0) + field(3, int(now)), [])


def split(data: bytes, trips: Mapping[str, Timetable]) -> SnapshotData:
    """Trip updates sorted into the release's feeds; alerts, vehicle positions, other areas' trips and implausible trips
    are dropped."""
    kept: dict[str, list[bytes]]
    header, kept, unmatched = None, {feed: [] for feed in trips}, 0
    cancellations, dropped = dict.fromkeys(trips, 0), dict.fromkeys(trips, 0)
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
            # implausible() calls the lambda at once, so it reads this round's feed and trip.
            elif implausible(value, lambda: trips[feed].planned(trip) if isinstance(trips[feed], Timetable) else None):  # noqa: B023
                dropped[feed] += 1
            elif skipped_everywhere(value, trips[feed][trip]):
                kept[feed].append(cancelled(value))
                cancellations[feed] += 1
            elif schedule_relationship(value) == CANCELED:
                kept[feed].append(value)
                cancellations[feed] += 1
            else:
                kept[feed].append(value)
    if header is None:
        raise ValueError("no header")
    timestamp = dict(fields(header)).get(3)
    if type(timestamp) is not int:
        raise ValueError("no timestamp")
    return {
        "timestamp": timestamp,
        "messages": {feed: feed_message(header, entities) for feed, entities in kept.items()},
        "tripUpdates": {feed: len(entities) for feed, entities in kept.items()},
        "unmatchedTripUpdates": unmatched,
        "cancelledTrips": cancellations,
        "implausibleTrips": dropped,
    }


def encode(value: SnapshotData) -> bytes:
    return json.dumps(
        {**value, "messages": {feed: base64.b64encode(message).decode() for feed, message in value["messages"].items()}}
    ).encode()


def decode(data: str | bytes) -> SnapshotData:
    # A Germany-wide snapshot repeats the same arrival/departure pairs at hundreds of thousands of stops.
    # Share them as each station map is parsed, before the next one is allocated. The server only reads them.
    pairs: dict[tuple[Any, ...], list[Any]] = {}

    def share_platforms(mapping: SnapshotData) -> SnapshotData:
        for key, value in mapping.items():
            if isinstance(value, list) and len(value) == 2:
                mapping[key] = pairs.setdefault(tuple(value), value)
        return mapping

    value = json.loads(data, object_hook=share_platforms)
    if type(value["timestamp"]) is not int:
        raise ValueError("no timestamp")
    return {**value, "messages": {feed: base64.b64decode(message, validate=True) for feed, message in value["messages"].items()}}


def write_snapshot(path: str, value: SnapshotData) -> None:
    """Replaced in one step, so the server never reads half a file."""
    write_atomically(path, encode(value))


def discard_snapshot(path: str) -> None:
    """A new release renumbers trip ids, so the previous release's delays could land on other trips."""
    with contextlib.suppress(FileNotFoundError):
        os.remove(path)


class Snapshot:
    def __init__(self, path: str, clock: Clock = time.time) -> None:
        self.loaded: tuple[tuple[int, int, int] | None, SnapshotData | None]
        self.path, self.clock, self.lock, self.loaded = path, clock, threading.Lock(), (None, None)

    def last(self) -> SnapshotData | None:
        try:
            stat = os.stat(self.path)
        except OSError:
            return None
        version = (stat.st_ino, stat.st_mtime_ns, stat.st_size)
        with self.lock:
            if self.loaded[0] != version:
                # The old snapshot cannot be served on failure. Drop it before allocating the replacement.
                self.loaded = (version, None)
                with (
                    contextlib.suppress(OSError, ValueError, KeyError, TypeError, AttributeError),
                    open(self.path, encoding="utf-8") as file,
                ):
                    self.loaded = (version, decode(file.read()))
            return self.loaded[1]

    def is_fresh(self, value: SnapshotData | None) -> bool:
        return value is not None and self.clock() - value["timestamp"] <= STALE_AFTER

    def fresh(self) -> SnapshotData | None:
        value = self.last()
        return value if self.is_fresh(value) else None

    def message(self, feed: str) -> bytes:
        value = self.fresh()
        return value["messages"].get(feed, empty_message(self.clock())) if value else empty_message(self.clock())

    def status(self) -> SnapshotData:
        last = self.last()
        try:
            with open(f"{self.path}.error", "rb") as file:
                error = file.read(300).decode(errors="replace")
        except OSError:
            error = None
        return {
            "fresh": self.is_fresh(last),
            "feedTimestamp": last and last["timestamp"],
            "tripUpdates": last and last["tripUpdates"],
            "unmatchedTripUpdates": last and last["unmatchedTripUpdates"],
            "cancelledTrips": last and last.get("cancelledTrips"),
            "implausibleTrips": last and last.get("implausibleTrips"),
            "lastError": error,
            **({"siri": last["siri"]} if last and "siri" in last else {}),
        }


def source_url(source: str) -> str:
    return {"gtfs.de": FEED_URL, "delfi": DELFI_FEED_URL}[source]


def snapshot_path(directory: str, source: str) -> str:
    return os.path.join(directory, "current.json" if source == "gtfs.de" else f"{source}.json")


def unpack_gzip(body: bytes) -> bytes:
    with gzip.GzipFile(fileobj=io.BytesIO(body)) as stream:
        expanded = stream.read(MAX_BYTES + 1)
    if len(expanded) > MAX_BYTES:
        raise ValueError("too large")
    return expanded


def fetch(
    etag: str | None, url: str | None = None, certificate: str | None = None, authority: str | None = None, timeout: int = 30
) -> tuple[bytes | None, str | None]:
    """The whole file, or None when it has not changed since the given ETag. With certificate, the request shows that client
    certificate (a PEM file with its key); nothing else about the server or its users is sent. With authority, the server must
    prove itself with a chain to that root alone."""
    headers = {"User-Agent": USER_AGENT, "Accept-Encoding": "gzip", **({"If-None-Match": etag} if etag else {})}
    context = None
    if certificate or authority:
        context = ssl.create_default_context(cafile=authority)
        if certificate:
            context.load_cert_chain(certificate)
    try:
        with urllib.request.urlopen(urllib.request.Request(url or FEED_URL, headers=headers), timeout=timeout, context=context) as response:
            body = response.read(MAX_BYTES + 1)
            if len(body) > MAX_BYTES:
                raise ValueError("too large")
            if response.headers.get("Content-Encoding") == "gzip":
                body = unpack_gzip(body)
            return body, response.headers.get("ETag")
    except urllib.error.HTTPError as error:
        error.close()
        if error.code == 304:
            return None, etag
        raise


@dataclasses.dataclass(frozen=True)
class SiriSnapshot:
    found: Mapping[str, bytes] = dataclasses.field(default_factory=lambda: MappingProxyType({}))
    counts: Mapping[str, int] = dataclasses.field(default_factory=lambda: MappingProxyType({}))
    platforms: Mapping[str, Mapping[str, Mapping[str, tuple[str | None, ...]]]] = dataclasses.field(
        default_factory=lambda: MappingProxyType({})
    )
    fetched: float | None = None
    error: str | None = None


@dataclasses.dataclass
class SiriFeed:
    name: str
    url: str
    rail: bool
    attempted: float | None = None
    etag: str | None = None
    snapshot: SiriSnapshot = dataclasses.field(default_factory=SiriSnapshot)

    @property
    def fetched(self) -> float | None:
        return self.snapshot.fetched

    @property
    def error(self) -> str | None:
        return self.snapshot.error


class Supplement:
    """DELFI's SIRI ET deliveries as trip updates for the trips the GTFS-RT stream leaves out; the stream wins wherever both have
    a trip, and an earlier delivery in feeds wins over a later one. feeds: (name, url, rail); the Bahndaten match rail trips only,
    the regional deliveries every mode. The trips' lines and stations are read from the release on the first round. Each
    delivery is fetched every SIRI_INTERVAL; an unchanged one is not matched again, and a failing one keeps its last updates
    until SIRI_STALE_AFTER after they arrived and says why in the status."""

    def __init__(
        self,
        timetable_path: str,
        timetable: Timetable,
        feeds: Iterable[tuple[str, str, bool]],
        certificate: str | None,
        authority: str | None,
        clock: Clock = time.time,
    ) -> None:
        self.timetable_path, self.timetable, self.certificate, self.authority = timetable_path, timetable, certificate, authority
        self.feeds = [SiriFeed(*feed) for feed in feeds]
        self.clock = clock
        self.lines: siri.Lines | None = None
        self.lock = threading.Lock()

    def trip_lines(self) -> siri.Lines:
        if self.lines is None:
            self.lines = read_lines(self.timetable_path)
        return self.lines

    def waiting(self) -> list[SiriFeed]:
        """The feeds whose next delivery is due, in order."""
        if not self.trip_lines():
            return []
        now = self.clock()
        return [feed for feed in self.feeds if feed.attempted is None or now - feed.attempted >= SIRI_INTERVAL]

    def refresh(self, feed: SiriFeed) -> bool:
        """Whether the feed's updates or its error changed, so that the snapshot needs writing."""
        feed.attempted = self.clock()
        previous = feed.snapshot
        try:
            body, feed.etag = fetch(feed.etag, feed.url, self.certificate, self.authority, timeout=SIRI_TIMEOUT)
            # Age starts at arrival, including when a 304 confirms the previous delivery.
            arrived = self.clock()
            if body is None:
                snapshot = dataclasses.replace(previous, fetched=arrived, error=None)
            else:
                # SIRI files can themselves be gzip archives, independent of HTTP content encoding.
                if body.startswith(b"\x1f\x8b"):
                    body = unpack_gzip(body)
                    if body.startswith(b"\x1f\x8b"):
                        raise ValueError("nested gzip")
                found, counts, platforms = trip_updates(body, self.trip_lines(), self.timetable.planned, feed.rail)
                frozen = {
                    trip: MappingProxyType(
                        {day: MappingProxyType({station: tuple(pair) for station, pair in stops.items()}) for day, stops in days.items()}
                    )
                    for trip, days in platforms.items()
                }
                snapshot = SiriSnapshot(MappingProxyType(found), MappingProxyType(counts), MappingProxyType(frozen), arrived)
        except Exception as error:
            feed.etag = None
            snapshot = dataclasses.replace(previous, error=f"{type(error).__name__}: {error}"[:300])
            body = None
        with self.lock:
            feed.snapshot = snapshot
        return body is not None or snapshot.error != previous.error

    def merged(self, body: bytes, trips: Mapping[str, Timetable]) -> SnapshotData:
        """The stream's file with SIRI's updates for the trips it lacks appended, split like a plain stream, and the platforms
        SIRI names per trip and service day (siri.platforms), for every trip: the stream names none."""
        taken = {trip_id(value) for number, value in fields(body) if number == 2}
        platforms: Platforms
        added, feeds, platforms = [], {}, {}
        for feed in self.feeds:
            snapshot = feed.snapshot
            current = snapshot.fetched is not None and self.clock() - snapshot.fetched <= SIRI_STALE_AFTER
            fresh = [(trip, entity) for trip, entity in snapshot.found.items() if trip not in taken] if current else []
            taken.update(trip for trip, _ in fresh)
            added += [entity for _, entity in fresh]
            feeds[feed.name] = {**snapshot.counts, "added": len(fresh), "fetched": snapshot.fetched, "lastError": snapshot.error}
            if current:
                for trip, days in snapshot.platforms.items():
                    for day, stops in days.items():
                        if day not in platforms.setdefault(trip, {}):
                            platforms[trip][day] = {station: list(pair) for station, pair in stops.items()}
        value = split(body + b"".join(field(2, entity) for entity in added), trips)
        return {**value, "siri": {"added": len(added), "platformTrips": len(platforms), "feeds": feeds}, "platforms": platforms}


def keep_fetching(
    path: str,
    trips: Mapping[str, Timetable],
    stopped: threading.Event,
    url: str | None = None,
    certificate: str | None = None,
    authority: str | None = None,
    supplement: Supplement | None = None,
) -> None:
    """The services keep no logs, so the last failure's kind is left next to the snapshot for /status; it never holds more than
    the exception's own text (no response body, no certificate). A supplement runs in a thread of its own: its deliveries take
    minutes to fetch and match and must not hold up the stream's minute."""
    latest: bytes | None
    etag, latest, lock, ready = None, None, threading.Lock(), threading.Event()

    def write(body: bytes | None = None) -> None:
        """Writes the stream's body merged with SIRI; without one the last body that could be written. A body that cannot be
        split is never kept, so the supplement's rounds only ever merge a good one."""
        nonlocal latest
        with lock:
            body = latest if body is None else body
            if body is None:
                raise ValueError("no stream snapshot")
            write_snapshot(path, supplement.merged(body, trips) if supplement else split(body, trips))
            latest = body

    helper = None
    if supplement and any(trips.values()):
        supplement.lock = lock
        helper = threading.Thread(target=keep_supplementing, args=(supplement, stopped, ready, write), daemon=True)
        helper.start()
    while any(trips.values()) and not stopped.is_set():
        try:
            fetched, etag = fetch(etag, url, certificate, authority)
            if fetched is not None:
                write(fetched)
                ready.set()
            discard_snapshot(f"{path}.error")
        except Exception as error:
            # Stays on the last snapshot; once that is stale, the router is told to plan by timetable.
            etag = None
            with contextlib.suppress(OSError):
                write_atomically(f"{path}.error", f"{type(error).__name__}: {error}"[:300].encode())
        stopped.wait(INTERVAL)
    if helper:
        helper.join(SIRI_TIMEOUT)


def keep_supplementing(supplement: Supplement, stopped: threading.Event, ready: threading.Event, write: Callable[[], None]) -> None:
    """Once the stream's first snapshot is written (reading the trips' stations takes minutes on the first round), the due SIRI
    deliveries are fetched and matched, and the snapshot is written again after each one that changed, so a long round does not
    hold back the deliveries it has already matched; the stream's minute carries an unchanged one's status."""
    while not ready.wait(1):
        if stopped.is_set():
            return
    while True:
        try:
            due = supplement.waiting()
            for feed in due:
                if stopped.is_set():
                    break
                if supplement.refresh(feed):
                    write()
        except Exception as error:
            # The thread must outlive any round; the stream's next snapshot carries the reason in each feed's status.
            with supplement.lock:
                for feed in supplement.feeds:
                    feed.snapshot = dataclasses.replace(feed.snapshot, error=f"{type(error).__name__}: {error}"[:300])
        if stopped.wait(SIRI_POLL):
            return


def fetch_all(folder: str, directory: str, stopped: threading.Event) -> list[threading.Thread]:
    """What the fetcher does for a release: the previous release's snapshots go, each source with feeds in this release is
    fetched in its own thread, and sources.json tells the server which sources the release uses."""
    for source in SOURCES:
        discard_snapshot(snapshot_path(directory, source))
        discard_snapshot(f"{snapshot_path(directory, source)}.error")
    discard_snapshot(os.path.join(directory, "sources.json"))
    trips = release_trips(folder)
    used = {source: {feed: trips[feed] for feed in feeds} for source, feeds in SOURCES.items() if any(trips[feed] for feed in feeds)}
    write_atomically(os.path.join(directory, "sources.json"), json.dumps(sorted(used)).encode())
    threads = [
        threading.Thread(
            target=keep_fetching,
            daemon=True,
            args=(snapshot_path(directory, source), feeds, stopped, source_url(source)),
            kwargs={}
            if source != "delfi"
            else {
                "certificate": CLIENT_CERTIFICATE,
                "authority": MOBILITHEK_AUTHORITY,
                "supplement": Supplement(
                    os.path.join(folder, "delfi.gtfs.zip"),
                    trips["delfi"],
                    [("bahn", DELFI_SIRI_URL, True), *((name, url, False) for name, url in DELFI_SIRI_REGIONS)],
                    CLIENT_CERTIFICATE,
                    MOBILITHEK_AUTHORITY,
                ),
            },
        )
        for source, feeds in used.items()
    ]
    for thread in threads:
        thread.start()
    return threads


class Snapshots:
    """The server's view of all sources: each feed's message comes from its source's snapshot, and realtime counts as fresh
    only when every source the release uses is. Without sources.json (a fetcher from before the DELFI sources, or one still loading the
    timetables) only gtfs.de's snapshot is looked at."""

    def __init__(self, directory: str, clock: Clock = time.time) -> None:
        self.directory = directory
        self.snapshots = {source: Snapshot(snapshot_path(directory, source), clock) for source in SOURCES}
        self.clock = clock

    def used(self) -> list[str]:
        try:
            with open(os.path.join(self.directory, "sources.json"), "rb") as file:
                value = json.loads(file.read())
            return [source for source in value if source in SOURCES] if isinstance(value, list) else ["gtfs.de"]
        except (OSError, ValueError):
            return ["gtfs.de"]

    def message(self, feed: str) -> bytes:
        source = next(name for name, feeds in SOURCES.items() if feed in feeds)
        return self.snapshots[source].message(feed)

    def platforms(self, trips: list[str]) -> Platforms:
        """{trip: {service day: {station: [arrival, departure platform]}}} for the asked DELFI trips SIRI names platforms for,
        from a fresh snapshot only."""
        value = self.snapshots["delfi"].fresh()
        known = (value or {}).get("platforms") or {}
        return {trip: known[trip] for trip in trips if trip in known}

    def status(self) -> SnapshotData:
        sources = {source: self.snapshots[source].status() for source in self.used()}

        def merged(key: str) -> dict[str, int] | None:
            return (
                {feed: count for value in sources.values() if isinstance(value[key], dict) for feed, count in value[key].items()}
                if any(isinstance(value[key], dict) for value in sources.values())
                else None
            )

        timestamps = [value["feedTimestamp"] for value in sources.values() if value["feedTimestamp"] is not None]
        unmatched = [value["unmatchedTripUpdates"] for value in sources.values() if value["unmatchedTripUpdates"] is not None]
        return {
            "fresh": bool(sources) and all(value["fresh"] for value in sources.values()),
            "feedTimestamp": min(timestamps) if len(timestamps) == len(sources) else None,
            "tripUpdates": merged("tripUpdates"),
            "unmatchedTripUpdates": sum(unmatched) if unmatched else None,
            "cancelledTrips": merged("cancelledTrips"),
            "implausibleTrips": merged("implausibleTrips"),
            "sources": sources,
        }


def write_atomically(path: str, data: bytes) -> None:
    partial = f"{path}.partial"
    with open(partial, "wb") as file:
        file.write(data)
    os.replace(partial, path)


def handler(snapshot: Snapshots) -> type[BaseHTTPRequestHandler]:
    class Handler(BaseHTTPRequestHandler):
        def log_message(self, format: str, *_: object) -> None:
            pass

        def respond(self, body: bytes, content_type: str) -> None:
            self.send_response(200)
            self.send_header("Content-Type", content_type)
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def do_GET(self) -> None:
            path, _, query = self.path.partition("?")
            feed = path.removeprefix("/trip-updates/")
            if path == "/status":
                self.respond(json.dumps(snapshot.status()).encode(), "application/json")
            elif path == "/platforms":
                trips = urllib.parse.parse_qs(query).get("trip", [])[:MAX_PLATFORM_TRIPS]
                self.respond(json.dumps(snapshot.platforms(trips)).encode(), "application/json")
            elif feed in FEEDS:
                self.respond(snapshot.message(feed), "application/x-protobuf")
            else:
                self.send_error(404)

    return Handler


class Server(ThreadingHTTPServer):
    def handle_error(self, request: socket | tuple[bytes, socket], client_address: tuple[str, int]) -> None:
        pass


if __name__ == "__main__":
    if sys.argv[1:] == ["fetch"]:
        fetch_all(RELEASE_DIR, os.path.dirname(SNAPSHOT_FILE), threading.Event())
        # Exiting would make Docker restart it in a loop for a release without realtime feeds.
        threading.Event().wait()
    else:
        Server(("0.0.0.0", 8080), handler(Snapshots(os.path.dirname(SNAPSHOT_FILE)))).serve_forever()
