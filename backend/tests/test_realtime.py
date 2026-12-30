import gzip
import hashlib
import io
import json
import re
import ssl
import subprocess
import sys
import threading
import tracemalloc
import unittest
import zipfile
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import realtime
import temporary
from protobuf import field, fields


def trip_update(trip, delay=60, skipped=()):
    stop = field(1, 3) + field(3, field(1, delay))
    stops = b"".join(field(2, field(1, sequence) + field(5, realtime.SKIPPED)) for sequence in skipped)
    descriptor = field(1, trip.encode()) + field(3, b"20261123") + field(4, 0)
    return field(3, field(1, descriptor) + (stops or field(2, stop)) + field(4, 1_795_200_000))


def feed(timestamp, *entities):
    header = field(1, b"2.0") + field(2, 0) + field(3, timestamp)
    return field(1, header) + b"".join(field(2, field(1, f"e{index}".encode()) + entity) for index, entity in enumerate(entities))


def entities(message):
    return [value for number, value in fields(message) if number == 2]


def timestamp(message):
    return dict(fields(dict(fields(message))[1]))[3]


class SplitTest(unittest.TestCase):
    def test_trip_updates_go_to_their_feed_and_everything_else_is_dropped(self):
        alert = field(5, field(10, b"Bauarbeiten"))
        data = feed(1_795_200_000, trip_update("ice-1"), trip_update("bus-7"), trip_update("berlin-9"), alert)
        value = realtime.split(data, {"fv": {"ice-1": 9}, "rv": {}, "nv": {"bus-7": 12}})
        self.assertEqual({"fv": 1, "rv": 0, "nv": 1}, value["tripUpdates"])
        self.assertEqual(1, value["unmatchedTripUpdates"])
        self.assertEqual(["bus-7"], [realtime.trip_id(entity) for entity in entities(value["messages"]["nv"])])
        self.assertEqual(1_795_200_000, timestamp(value["messages"]["fv"]))
        self.assertEqual([], entities(value["messages"]["rv"]))

    def test_a_file_without_header_or_timestamp_is_refused(self):
        for data in [field(2, trip_update("bus-7")), field(1, field(1, b"2.0"))]:
            with self.subTest(data), self.assertRaises(ValueError):
                realtime.split(data, {"nv": {"bus-7": 12}})


class CancellationTest(unittest.TestCase):
    def test_a_trip_skipped_at_every_stop_is_cancelled_as_a_whole_and_partly_skipped_trips_stay_as_they_are(self):
        data = feed(
            1_795_200_000,
            trip_update("bus-7", skipped=range(1, 4)),
            trip_update("bus-8", skipped=[2]),
            trip_update("bus-9", skipped=range(1, 3)),
        )
        value = realtime.split(data, {"nv": {"bus-7": 3, "bus-8": 3, "bus-9": 3}})
        self.assertEqual({"nv": 1}, value["cancelledTrips"])
        cancelled, partly, too_few = entities(value["messages"]["nv"])
        update = dict(fields(cancelled))[3]
        self.assertEqual([1], [number for number, _ in fields(update)])
        self.assertEqual({1: b"bus-7", 3: b"20261123", 4: realtime.CANCELED}, dict(fields(dict(fields(update))[1])))
        self.assertEqual(b"e0", dict(fields(cancelled))[1])
        self.assertEqual(trip_update("bus-8", skipped=[2]), partly.removeprefix(field(1, b"e1")))
        self.assertEqual(trip_update("bus-9", skipped=range(1, 3)), too_few.removeprefix(field(1, b"e2")))


def timed_update(trip, *stops):
    """A trip update as gtfs.de sends it: per stop the sequence and arrival/departure delays, or SKIPPED."""

    def event(delay):
        return field(1, delay)

    updates = b"".join(
        field(
            2,
            field(1, sequence)
            + (field(5, realtime.SKIPPED) if delays is None else field(2, event(delays[0])) + field(3, event(delays[1])) + field(5, 0)),
        )
        for sequence, delays in stops
    )
    descriptor = field(1, trip.encode()) + field(3, b"20261126") + field(4, 0)
    return field(3, field(1, descriptor) + updates)


def stop(sequence, arrival=None, departure=None):
    """One stop update with only the times given, as at either end of a trip."""
    return field(
        2,
        field(1, sequence)
        + b"".join(field(number, field(1, delay)) for number, delay in ((2, arrival), (3, departure)) if delay is not None),
    )


def trip(trip_id, *stops):
    return field(3, field(1, field(1, trip_id.encode()) + field(3, b"20261126")) + b"".join(stops))


class TooEarlyTest(unittest.TestCase):
    def test_a_trip_given_another_vehicles_times_runs_by_timetable_and_plausibly_early_ones_stay(self):
        # Tram 66 from Bad Honnef at 17:52 on 26.11.2026: its first twelve stops skipped, then 27 minutes early.
        other_vehicle = timed_update(
            "hnts",
            *[(sequence, None) for sequence in range(12)],
            (13, (-1622, -1602)),
            (15, (-1632, -1612)),
            (22, (-1612, -1592)),
            (36, (-1652, -1632)),
        )
        early = timed_update("bus-early", (0, (-90, -60)), (5, (-240, -180)))
        late = timed_update("ice-late", (0, (120, 120)), (4, (240, 240)))
        at_limit = timed_update("bus-limit", (3, (realtime.EARLIEST, realtime.EARLIEST)))
        # An ICE on 26.11.2026: an arrival 47 minutes early at its first stop, where it leaves on time; slack before a stop.
        first_stop_arrival = trip("t0jh", stop(0, arrival=-2820, departure=0), stop(4, arrival=-720, departure=0), stop(11, arrival=-300))
        last_stop_early = trip("bus-end", stop(8, departure=-60), stop(9, arrival=-1200))
        data = feed(1_795_200_000, other_vehicle, early, late, at_limit, first_stop_arrival, last_stop_early)
        value = realtime.split(data, {"nv": {"hnts": 37, "bus-early": 8, "bus-limit": 5, "bus-end": 10}, "fv": {"ice-late": 9, "t0jh": 12}})
        self.assertEqual(["bus-early", "bus-limit"], [realtime.trip_id(entity) for entity in entities(value["messages"]["nv"])])
        self.assertEqual(["ice-late", "t0jh"], [realtime.trip_id(entity) for entity in entities(value["messages"]["fv"])])
        self.assertEqual({"nv": 2, "fv": 0}, value["implausibleTrips"])
        self.assertEqual({"nv": 0, "fv": 0}, value["cancelledTrips"])

    def test_negative_delays_survive_the_round_trip_through_the_wire_format(self):
        self.assertEqual([(1, (1 << 64) - 1622)], list(fields(field(1, -1622))))
        self.assertEqual(-1622, realtime.signed((1 << 64) - 1622))


def stop_times(*trips):
    """stop_times.txt for trips given as (trip id, [(arrival, departure), ...]) from stop sequence 0."""
    rows = ["trip_id,arrival_time,departure_time,stop_id,stop_sequence"]
    for trip, times in trips:
        rows += [f"{trip},{arrival}:00,{departure}:00,s{sequence},{sequence}" for sequence, (arrival, departure) in enumerate(times)]
    return realtime.read_timetable(io.StringIO("\n".join(rows) + "\n"))


def clock(minutes):
    return f"{minutes // 60:02d}:{minutes % 60:02d}"


def every_minute(first, *gaps):
    """Planned times as HH:MM from a first departure and the minutes to each further stop, no dwell."""
    times, now = [first], first
    for gap in gaps:
        now += gap
        times.append(now)
    return [(clock(minute), clock(minute)) for minute in times]


class AgainstTimetableTest(unittest.TestCase):
    # Tram 16 from Bonn Bad Godesberg at 15:05 on 26.11.2026 (trip jnpo), stop sequences 0-49 and the feed's delays.
    TRAM_16 = (
        [
            (15 * 60 + 5 + m, 15 * 60 + 5 + m)
            for m in [0, 1, 2, 3, 4, 5, 7, 8, 10, 11, 12, 13, 15, 17, 19, 20, 22, 24, 25, 27, 29, 30, 32, 34]
        ]
        + [(15 * 60 + 41, 15 * 60 + 43)]
        + [
            (15 * 60 + 5 + m, 15 * 60 + 5 + m)
            for m in [40, 42, 46, 48, 49, 50, 52, 54, 55, 58, 60, 62, 64, 67, 69, 70, 72, 74, 75, 77, 78, 81, 83, 84, 86]
        ]
    )
    TRAM_16_DELAYS = [
        (0, (1689, 1689)),
        (2, (1290, 1291)),
        (3, (1232, 1233)),
        (4, (1174, 1175)),
        (5, (1116, 1117)),
        (6, (998, 999)),
        (7, (940, 941)),
        (8, (822, 823)),
        (9, (764, 765)),
        (10, (706, 707)),
        (11, (648, 649)),
        (12, (530, 531)),
        (13, (412, 413)),
        (14, (294, 295)),
        (15, (236, 237)),
        (16, (118, 119)),
        (17, (0, 295)),
        (21, (345, 363)),
        (24, (417, 417)),
        (28, (419, 486)),
        (29, (507, 546)),
        (42, (877, 877)),
        (49, (877, 877)),
    ]

    def keeps(self, times, *stops):
        table = stop_times(("t", [(clock(a), clock(d)) if isinstance(a, int) else (a, d) for a, d in times]))
        value = realtime.split(feed(1_795_200_000, timed_update("t", *stops)), {"nv": table})
        return value["implausibleTrips"]["nv"] == 0

    def test_a_tram_that_passes_seventeen_stops_in_two_minutes_runs_by_timetable(self):
        self.assertEqual(50, len(self.TRAM_16))
        self.assertFalse(self.keeps(self.TRAM_16, *self.TRAM_16_DELAYS))
        # The same tram without its impossible start: its delays from Buschdorf on are kept.
        self.assertTrue(self.keeps(self.TRAM_16, *self.TRAM_16_DELAYS[16:]))

    def test_real_catching_up_and_the_local_feeds_noise_stay(self):
        # A train 10 minutes late that makes up 8 over an hour of timetable.
        self.assertTrue(self.keeps(every_minute(600, 30, 30), (0, (600, 600)), (1, (360, 360)), (2, (120, 120))))
        # Single stops several minutes off their neighbours, as in the local feeds on 26.11.2026 (trips pkm9, a8su, 4a73).
        self.assertTrue(self.keeps(every_minute(600, 1, 1, 1, 1), (0, (0, 0)), (1, (780, 780)), (2, (480, 480)), (4, (0, 0))))
        self.assertTrue(
            self.keeps(every_minute(600, 1, 1, 1, 1, 1, 1, 1, 1, 2, 1, 1, 1, 2), (0, (0, 0)), (1, (540, 540)), (2, (0, 0)), (13, (0, 0)))
        )
        self.assertTrue(self.keeps(every_minute(600, 8, 1, 1, 1), (0, (480, 480)), (1, (120, 120)), (4, (120, 120))))

    def reported(self, text):
        """Whether a trip written as "sequence@arrival/departure ±delay/±delay, ..." stays; sequences not listed are planned
        one minute after the previous one (or before the first listed one) and not reported."""
        stops = [
            (int(sequence), arrival, departure, int(delays.split("/")[0]), int(delays.split("/")[1]))
            for sequence, arrival, departure, delays in (
                re.fullmatch(r"(\d+)@(\S+)/(\S+) (\S+)", part).groups() for part in text.split(", ")
            )
        ]
        times, listed = [], {sequence: (arrival, departure) for sequence, arrival, departure, _, _ in stops}
        for sequence in range(stops[-1][0] + 1):
            if sequence in listed:
                times.append(listed[sequence])
            else:
                minute = (
                    int(times[-1][1][:2]) * 60 + int(times[-1][1][3:]) + 1
                    if times
                    else int(stops[0][1][:2]) * 60 + int(stops[0][1][3:]) - stops[0][0] + sequence
                )
                times.append((clock(minute), clock(minute)))
        return self.keeps(times, *[(sequence, (arrival, departure)) for sequence, _, _, arrival, departure in stops])

    def test_trips_that_stand_still_or_run_backwards_for_several_stops_go(self):
        # From the feed on 26.11.2026: a train an hour late on paper that reaches 40 stops at about 17:19 (wit3), and a bus whose
        # times run backwards over a quarter of an hour (140n1).
        self.assertFalse(
            self.reported(
                "0@16:05/16:05 +0/+0, 1@16:05/16:06 +4464/+4404, 2@16:07/16:07 +4344/+4344, 4@16:11/16:11 +4104/+4104, "
                "8@16:16/16:17 +3804/+3744, 12@16:24/16:24 +3324/+3324, 20@16:37/16:37 +2544/+2544, 30@16:54/16:54 +1524/+1524, "
                "40@17:15/17:15 +264/+264"
            )
        )
        self.assertFalse(
            self.reported(
                "0@16:30/16:30 +1740/+1740, 1@16:33/16:33 +1380/+1380, 2@16:35/16:35 +1140/+1140, 3@16:36/16:36 +0/+0, "
                "4@16:37/16:37 +900/+900, 5@16:39/16:39 +660/+660, 6@16:41/16:41 +420/+420, 7@16:42/16:42 +300/+300, "
                "8@16:44/16:44 +0/+0, 9@16:45/16:45 +0/+0"
            )
        )

    def test_on_time_at_the_last_stop_on_time_arrivals_and_delay_made_up_while_standing_stay(self):
        # Also from 26.11.2026: a bus a quarter of an hour late reported on time at its last stop (lqz), a bus reported on time on
        # arrival and late on departure (12azu), and a tram that makes up nine minutes in a planned ten-minute stop (liuz).
        self.assertTrue(
            self.reported(
                "0@16:10/16:10 +0/+0, 1@16:11/16:11 +780/+780, 2@16:13/16:13 +900/+900, 3@16:16/16:16 +960/+960, "
                "9@16:33/16:33 +780/+780, 10@16:37/16:37 +900/+900, 13@16:40/16:40 +780/+780, 16@16:45/16:45 +960/+960, "
                "17@16:46/16:46 +0/+0"
            )
        )
        self.assertTrue(
            self.reported(
                "0@16:05/16:05 +0/+0, 3@16:08/16:08 +0/+275, 12@16:19/16:19 +0/+351, 13@16:20/16:20 +0/+0, 14@16:21/16:21 +0/+425, "
                "23@16:34/16:34 +0/+0, 24@16:35/16:35 +0/+506, 25@16:37/16:37 +0/+507, 30@16:45/16:45 +0/+507, 31@16:47/16:47 +0/+507, "
                "32@16:49/16:49 +0/+428, 34@16:52/16:52 +0/+428, 35@16:53/16:53 +0/+0"
            )
        )
        self.assertTrue(
            self.reported(
                "24@16:57/16:57 +701/+701, 31@17:05/17:05 +596/+604, 32@17:06/17:06 +578/+721, 33@17:07/17:07 +700/+700, "
                "34@17:10/17:10 +618/+618, 35@17:10/17:20 +624/+86, 37@17:22/17:22 +46/+69, 38@17:23/17:23 +76/+92, "
                "39@17:24/17:24 +71/+79, 44@17:30/17:30 +60/+60"
            )
        )

    def test_without_a_timetable_for_the_trip_only_the_early_check_applies(self):
        stops = [(0, (300, 300)), (1, (0, 0))]
        value = realtime.split(feed(1_795_200_000, timed_update("t", *stops)), {"nv": {"t": 2}})
        self.assertEqual({"nv": 0}, value["implausibleTrips"])


class ReadTimetableTest(unittest.TestCase):
    def test_counts_and_planned_minutes_per_trip(self):
        table = realtime.read_timetable(
            io.StringIO(
                "trip_id,arrival_time,departure_time,stop_sequence\n"
                "a,08:00:00,08:01:00,1\na,08:05:00,08:05:00,3\na,25:10:00,25:10:00,4\n"
                "b,09:00:00,09:00:00,0\nc,10:00:00,10:00:00,0\nb,09:05:00,09:05:00,1\n"
                "d,,,0\nd,11:00:00,11:00:00,1\n"
            )
        )
        self.assertEqual({"a": 3, "b": 2, "c": 1, "d": 2}, {trip: table[trip] for trip in table})
        self.assertEqual([None, (8 * 3600, 8 * 3600 + 60), None, (8 * 3600 + 300,) * 2, (25 * 3600 + 600,) * 2], table.planned("a"))
        self.assertIsNone(table.planned("b"))
        self.assertEqual([(36000, 36000)], table.planned("c"))
        self.assertIsNone(table.planned("d"))


class Once(threading.Event):
    """Each worker completes one round. A helper whose DELFI stream failed never gets a first round."""

    def __init__(self, snapshots=None):
        super().__init__()
        self.local = threading.local()
        self.sources = None
        self.snapshots = snapshots

    def wait(self, timeout=None):
        self.local.finished = True
        return True

    def is_set(self):
        return getattr(self.local, "finished", False) or (
            self.sources is not None and threading.current_thread() not in self.sources and (self.snapshots / "delfi.json.error").exists()
        )


def fetch_once(release, snapshots):
    stopped = Once(snapshots)
    threads = realtime.fetch_all(str(release), str(snapshots), stopped)
    stopped.sources = threads
    for thread in threads:
        thread.join(10)


class SnapshotTest(unittest.TestCase):
    def setUp(self):
        self.path = temporary.folder(self) / "current.json"
        self.now = [1_795_200_100]
        self.snapshot = realtime.Snapshot(str(self.path), clock=lambda: self.now[0])

    def store(self, *trips):
        realtime.write_snapshot(
            str(self.path), realtime.split(feed(1_795_200_000, *map(trip_update, trips)), {"nv": dict.fromkeys(trips, 12)})
        )

    def test_stale_or_missing_data_leaves_planning_to_the_timetable(self):
        self.assertEqual([], entities(self.snapshot.message("nv")))
        self.assertFalse(self.snapshot.status()["fresh"])
        self.store("bus-7")
        self.assertEqual(1, len(entities(self.snapshot.message("nv"))))
        self.assertEqual(
            {
                "fresh": True,
                "feedTimestamp": 1_795_200_000,
                "tripUpdates": {"nv": 1},
                "unmatchedTripUpdates": 0,
                "cancelledTrips": {"nv": 0},
                "implausibleTrips": {"nv": 0},
                "lastError": None,
            },
            self.snapshot.status(),
        )
        self.now[0] += realtime.STALE_AFTER
        empty = self.snapshot.message("nv")
        self.assertEqual([], entities(empty))
        self.assertEqual(self.now[0], timestamp(empty))
        self.assertEqual(0, dict(fields(dict(fields(empty))[1]))[2])
        self.assertFalse(self.snapshot.status()["fresh"])

    def test_the_server_picks_up_each_new_snapshot(self):
        self.store("bus-7")
        self.assertEqual(1, len(entities(self.snapshot.message("nv"))))
        self.store("bus-7", "bus-8")
        self.assertEqual(2, len(entities(self.snapshot.message("nv"))))

    def test_platform_snapshot_replacement_fits_the_server_budget(self):
        server = realtime.Snapshots(str(self.path.parent), clock=lambda: self.now[0])
        path = self.path.with_name("delfi.json")
        stations = {f"de:08111:{index:06}": ["12", "13"] for index in range(10)}
        stations["terminus"] = ["12", None]
        days = {"20261205": stations}
        value = realtime.split(feed(self.now[0]), {"delfi": {}})
        value["platforms"] = {str(trip): days for trip in range(3000)}
        realtime.write_snapshot(path, value)
        replacement = path.with_suffix(".next")
        value["platforms"]["new"] = days
        realtime.write_snapshot(replacement, value)

        already_tracing = tracemalloc.is_tracing()
        if not already_tracing:
            tracemalloc.start()
        try:
            tracemalloc.reset_peak()
            baseline = tracemalloc.get_traced_memory()[0]
            self.assertEqual({"1": days}, server.platforms(["1", "new"]))
            replacement.replace(path)
            self.assertEqual({"new": days}, server.platforms(["new"]))
            peak = tracemalloc.get_traced_memory()[1] - baseline
        finally:
            if not already_tracing:
                tracemalloc.stop()
        # At 49 MB, leave half the 512 MiB limit for the other source, interpreter and allocator overhead.
        self.assertLess(peak, 5 * path.stat().st_size)

    def test_an_unreadable_snapshot_counts_as_none(self):
        self.path.write_bytes(b'{"timestamp": 1795200000, "messages": {"nv": "kein base64!"}}')
        self.assertEqual([], entities(self.snapshot.message("nv")))
        self.assertFalse(self.snapshot.status()["fresh"])

    def test_a_restarted_fetcher_discards_the_previous_releases_snapshot(self):
        self.store("bus-7")
        realtime.discard_snapshot(str(self.path))
        realtime.discard_snapshot(str(self.path))
        self.assertFalse(self.snapshot.status()["fresh"])


class PublicationTest(unittest.TestCase):
    def setUp(self):
        self.supplement = realtime.Supplement(
            "unused",
            realtime.Timetable(),
            [("first", "https://first.test", True), ("second", "https://second.test", False)],
            None,
            None,
            clock=lambda: 100,
        )
        self.first = self.supplement.feeds[0]

    def test_delivery_is_parsed_before_waiting_for_the_writer_and_published_as_one_unit(self):
        waiting = threading.Event()
        lock = threading.Lock()

        class ObservedLock:
            def __enter__(self):
                waiting.set()
                lock.acquire()

            def __exit__(self, *_):
                lock.release()

        self.supplement.lock = ObservedLock()
        with mock.patch.object(realtime, "fetch", return_value=(b"<Siri/>", None)):
            with lock:
                worker = threading.Thread(target=self.supplement.refresh, args=(self.first,))
                worker.start()
                self.assertTrue(waiting.wait(5))
                before = self.supplement.merged(feed(100), {})["siri"]["feeds"]["first"]
                self.assertIsNone(before["fetched"])
                self.assertNotIn("journeys", before)
            worker.join(5)
            self.assertFalse(worker.is_alive())
        after = self.supplement.merged(feed(100), {})["siri"]["feeds"]["first"]
        self.assertEqual((100, 0, None), (after["fetched"], after["journeys"], after["lastError"]))
        with self.assertRaises(TypeError):
            self.first.snapshot.counts["journeys"] = 1

    def test_gzipped_siri_file_without_http_encoding_has_the_same_limit(self):
        body = gzip.compress(b"<Siri>" + b" " * 1024 + b"</Siri>")
        with mock.patch.object(realtime, "MAX_BYTES", len(body)), mock.patch.object(realtime, "fetch", return_value=(body, None)):
            self.supplement.refresh(self.first)
        status = self.supplement.merged(feed(100), {})["siri"]["feeds"]["first"]
        self.assertIn("too large", status["lastError"])
        self.assertIsNone(status["fetched"])

    def test_shutdown_does_not_start_the_next_due_delivery(self):
        ready, stopped = threading.Event(), threading.Event()
        ready.set()
        with (
            mock.patch.object(self.supplement, "waiting", return_value=self.supplement.feeds),
            mock.patch.object(realtime, "fetch", return_value=(b"<Siri/>", None)) as fetch,
        ):
            realtime.keep_supplementing(self.supplement, stopped, ready, stopped.set)
        self.assertEqual([self.first.url], [call.args[1] for call in fetch.call_args_list])


class FetchTest(unittest.TestCase):
    def setUp(self):
        self.requests, self.payload = [], feed(1_795_200_000, trip_update("bus-7"))
        test = self

        class Source(BaseHTTPRequestHandler):
            def log_message(self, *_):
                pass

            def do_GET(self):
                test.requests.append(dict(self.headers))
                if self.headers.get("If-None-Match") == '"v1"':
                    self.send_response(304)
                    self.end_headers()
                    return
                body = gzip.compress(test.payload)
                self.send_response(200)
                self.send_header("Content-Encoding", "gzip")
                self.send_header("ETag", '"v1"')
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

        self.source = ThreadingHTTPServer(("127.0.0.1", 0), Source)
        threading.Thread(target=self.source.serve_forever, daemon=True).start()
        self.saved = realtime.FEED_URL
        realtime.FEED_URL = f"http://127.0.0.1:{self.source.server_port}/realtime-free.pb"

    def tearDown(self):
        realtime.FEED_URL = self.saved
        self.source.shutdown()
        self.source.server_close()

    def test_gzip_limit_also_applies_to_the_expanded_response(self):
        self.payload = b"x" * 1024
        with mock.patch.object(realtime, "MAX_BYTES", len(self.payload)):
            self.assertEqual(self.payload, realtime.fetch(None)[0])
            self.payload += b"x"
            self.assertLess(len(gzip.compress(self.payload)), realtime.MAX_BYTES)
            with self.assertRaisesRegex(ValueError, "too large"):
                realtime.fetch(None)

    def test_the_limit_on_a_response_as_sent(self):
        sent = realtime.fetch(None, unpack=False)[0]
        self.assertEqual(sent, realtime.fetch(None, unpack=False, limit=len(sent))[0])
        with self.assertRaisesRegex(ValueError, "too large"):
            realtime.fetch(None, unpack=False, limit=len(sent) - 1)

    def test_fixed_request_without_user_data_and_unchanged_files_are_not_sent_again(self):
        body, etag = realtime.fetch(None)
        self.assertEqual(self.payload, body)
        self.assertEqual((None, '"v1"'), realtime.fetch(etag))
        self.assertEqual(self.payload, gzip.decompress(realtime.fetch(None, unpack=False)[0]))
        sent = {key.lower(): value for key, value in self.requests[0].items()}
        self.assertEqual({"accept-encoding", "user-agent", "host", "connection"}, set(sent))
        self.assertEqual(realtime.USER_AGENT, sent["user-agent"])

    def test_the_fetched_trips_reach_the_server_through_the_snapshot_file(self):
        path = str(temporary.folder(self) / "current.json")
        realtime.keep_fetching(path, {"fv": {}, "rv": {}, "nv": {"bus-7": 12}}, Once())
        snapshot = realtime.Snapshot(path, clock=lambda: 1_795_200_060)
        self.assertEqual(["bus-7"], [realtime.trip_id(entity) for entity in entities(snapshot.message("nv"))])
        self.assertEqual([], entities(snapshot.message("fv")))

    def test_nothing_is_fetched_for_a_release_without_gtfs_de_timetables(self):
        folder = temporary.folder(self)
        trips = realtime.release_trips(folder)
        self.assertEqual({"fv": {}, "rv": {}, "nv": {}, "delfi": {}}, trips)
        realtime.keep_fetching(str(folder / "current.json"), trips, threading.Event())
        self.assertEqual([], self.requests)
        with zipfile.ZipFile(folder / "nv.gtfs.zip", "w") as timetable:
            timetable.writestr("stop_times.txt", "trip_id,stop_sequence\nbus-7,1\nbus-7,2\nbus-8,1\n")
        self.assertEqual({"bus-7": 2, "bus-8": 1}, realtime.release_trips(folder)["nv"])


def certificates(folder):
    """A throwaway CA, a server certificate for 127.0.0.1 and a client certificate with its key in one PEM, like the
    Mobilithek's machine certificate; made with openssl for each test run, so no key is kept in the repository."""

    def openssl(*arguments):
        subprocess.run(["openssl", *arguments], cwd=folder, check=True, capture_output=True)

    # Python 3.13 checks certificates strictly: the CA needs its key usage, every certificate its key identifiers.
    openssl(
        "req",
        "-x509",
        "-newkey",
        "ec",
        "-pkeyopt",
        "ec_paramgen_curve:prime256v1",
        "-nodes",
        "-keyout",
        "ca.key",
        "-out",
        "ca.pem",
        "-days",
        "2",
        "-subj",
        "/CN=test-ca",
        "-addext",
        "basicConstraints=critical,CA:TRUE",
        "-addext",
        "keyUsage=critical,keyCertSign,cRLSign",
    )
    identifiers = "\nsubjectKeyIdentifier=hash\nauthorityKeyIdentifier=keyid"
    for name, extension in (
        ("server", "subjectAltName=IP:127.0.0.1" + identifiers),
        ("client", "extendedKeyUsage=clientAuth" + identifiers),
    ):
        openssl(
            "req",
            "-newkey",
            "ec",
            "-pkeyopt",
            "ec_paramgen_curve:prime256v1",
            "-nodes",
            "-keyout",
            f"{name}.key",
            "-out",
            f"{name}.csr",
            "-subj",
            f"/CN={name}.machine.test",
        )
        Path(folder, f"{name}.ext").write_text(extension + "\n")
        openssl(
            "x509",
            "-req",
            "-in",
            f"{name}.csr",
            "-CA",
            "ca.pem",
            "-CAkey",
            "ca.key",
            "-CAcreateserial",
            "-out",
            f"{name}.pem",
            "-days",
            "2",
            "-extfile",
            f"{name}.ext",
        )
    Path(folder, "client-with-key.pem").write_text(Path(folder, "client.pem").read_text() + Path(folder, "client.key").read_text())
    return {name: str(Path(folder, f"{name}.pem")) for name in ("ca", "server", "client-with-key")} | {
        "server-key": str(Path(folder, "server.key"))
    }


class Sources:
    """Local stand-ins for gtfs.de's public stream (plain HTTP) and the Mobilithek (HTTPS that demands a client certificate)."""

    def __init__(self, folder, gtfs_de, delfi, siri=None, regional=None):
        self.paths, self.requests = certificates(folder), []
        sources = self

        def serving(payload, secure):
            class Source(BaseHTTPRequestHandler):
                def log_message(self, *_):
                    pass

                def do_GET(self):
                    peer = self.connection.getpeercert() if secure else None
                    sources.requests.append((secure, dict(self.headers), peer and dict(item[0] for item in peer["subject"])))
                    body = (
                        siri
                        if self.path.endswith("subscriptionID=2")
                        else regional
                        if "subscriptionID=3" in self.path
                        else None
                        if "subscriptionID=4" in self.path
                        else payload
                    )
                    self.send_response(200 if body is not None else 404)
                    self.send_header("Content-Length", str(len(body or b"")))
                    self.end_headers()
                    self.wfile.write(body or b"")

            server = ThreadingHTTPServer(("127.0.0.1", 0), Source)
            if secure:
                context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
                context.load_cert_chain(self.paths["server"], self.paths["server-key"])
                context.load_verify_locations(self.paths["ca"])
                context.verify_mode = ssl.CERT_REQUIRED
                server.socket = context.wrap_socket(server.socket, server_side=True)
            threading.Thread(target=server.serve_forever, daemon=True).start()
            return server

        self.servers = [serving(gtfs_de, False), serving(delfi, True)]
        self.patches = [
            mock.patch.object(realtime, "FEED_URL", f"http://127.0.0.1:{self.servers[0].server_port}/realtime-free.pb"),
            mock.patch.object(realtime, "DELFI_FEED_URL", f"https://127.0.0.1:{self.servers[1].server_port}/subscription?subscriptionID=1"),
            mock.patch.object(realtime, "DELFI_SIRI_URL", f"https://127.0.0.1:{self.servers[1].server_port}/subscription?subscriptionID=2"),
            # Only the VBB answers; the others' subscriptions are unknown here.
            mock.patch.object(
                realtime,
                "DELFI_SIRI_REGIONS",
                tuple(
                    (name, f"https://127.0.0.1:{self.servers[1].server_port}/subscription?subscriptionID={3 if name == 'vbb' else 4}{name}")
                    for name, _ in realtime.DELFI_SIRI_REGIONS
                ),
            ),
            mock.patch.object(realtime, "CLIENT_CERTIFICATE", self.paths["client-with-key"]),
            # Stands in for the Telekom root the Mobilithek's chain ends in.
            mock.patch.object(realtime, "MOBILITHEK_AUTHORITY", self.paths["ca"]),
        ]
        for patch in self.patches:
            patch.start()

    def close(self):
        for patch in self.patches:
            patch.stop()
        for server in self.servers:
            server.shutdown()
            server.server_close()


class DelfiSourceTest(unittest.TestCase):
    """A release built from DELFI gets its regional and local trips' realtime from DELFI's stream on the Mobilithek, which
    answers only the subscriber's client certificate, and DB Fernverkehr's from gtfs.de as before."""

    def setUp(self):
        self.folder = temporary.folder(self)
        self.release, self.snapshots = self.folder / "release", self.folder / "snapshot"
        self.release.mkdir()
        self.snapshots.mkdir()
        for name, trips in (("fv", ("ice-1",)), ("delfi", ("3485119078", "3485091998"))):
            with zipfile.ZipFile(self.release / f"{name}.gtfs.zip", "w") as timetable:
                timetable.writestr("stop_times.txt", "trip_id,stop_sequence\n" + "".join(f"{trip},{n}\n" for trip in trips for n in (0, 1)))
        self.sources = Sources(
            self.folder,
            feed(1_795_200_000, trip_update("ice-1"), trip_update("3485119078")),
            feed(1_795_200_030, trip_update("3485119078"), trip_update("3485091998"), trip_update("unknown")),
        )

    def tearDown(self):
        self.sources.close()

    def fetch_once(self):
        fetch_once(self.release, self.snapshots)

    def test_only_the_client_certificate_opens_the_mobilithek_and_nothing_else_is_sent(self):
        with self.assertRaises(Exception):
            realtime.fetch(None, realtime.DELFI_FEED_URL, authority=realtime.MOBILITHEK_AUTHORITY)
        # The system's CAs do not vouch for the server; the pinned root does.
        with self.assertRaisesRegex(Exception, "CERTIFICATE_VERIFY_FAILED"):
            realtime.fetch(None, realtime.DELFI_FEED_URL, realtime.CLIENT_CERTIFICATE)
        body, _ = realtime.fetch(None, realtime.DELFI_FEED_URL, realtime.CLIENT_CERTIFICATE, realtime.MOBILITHEK_AUTHORITY)
        self.assertEqual(3, len(entities(body)))
        secure, headers, subject = self.sources.requests[-1]
        self.assertEqual((True, "client.machine.test"), (secure, subject["commonName"]))
        self.assertEqual({"accept-encoding", "user-agent", "host", "connection"}, {key.lower() for key in headers})

    def test_each_feed_gets_its_sources_trips_and_the_server_reads_them_from_the_sources_snapshot(self):
        # The previous release's snapshots are gone before anything new is written.
        (self.snapshots / "delfi.json").write_text("old")
        self.fetch_once()
        self.assertEqual(["delfi", "gtfs.de"], json.loads((self.snapshots / "sources.json").read_text()))
        self.assertEqual([False, True], sorted(secure for secure, _, _ in self.sources.requests))
        server = realtime.Snapshots(str(self.snapshots), clock=lambda: 1_795_200_060)
        self.assertEqual(["ice-1"], [realtime.trip_id(entity) for entity in entities(server.message("fv"))])
        self.assertEqual(["3485119078", "3485091998"], [realtime.trip_id(entity) for entity in entities(server.message("delfi"))])
        self.assertEqual([], entities(server.message("nv")))
        status = server.status()
        self.assertEqual(
            (True, 1_795_200_000, {"fv": 1, "rv": 0, "nv": 0, "delfi": 2}, 2),
            (status["fresh"], status["feedTimestamp"], status["tripUpdates"], status["unmatchedTripUpdates"]),
        )
        # gtfs.de's stream also carries DELFI's trip, but in a DELFI release only the DELFI stream fills that feed.
        self.assertEqual((1, 1), (status["sources"]["gtfs.de"]["unmatchedTripUpdates"], status["sources"]["delfi"]["unmatchedTripUpdates"]))

    def test_a_failing_source_says_why_in_the_status_and_forgets_it_once_it_answers_again(self):
        with mock.patch.object(realtime, "CLIENT_CERTIFICATE", str(self.folder / "absent.pem")):
            self.fetch_once()
        server = realtime.Snapshots(str(self.snapshots), clock=lambda: 1_795_200_060)
        delfi = server.status()["sources"]["delfi"]
        self.assertEqual((False, None), (delfi["fresh"], delfi["tripUpdates"]))
        self.assertRegex(delfi["lastError"], r"^FileNotFoundError: ")
        self.assertIsNone(server.status()["sources"]["gtfs.de"]["lastError"])
        self.fetch_once()
        self.assertEqual((True, None), (server.status()["sources"]["delfi"]["fresh"], server.status()["sources"]["delfi"]["lastError"]))

    def test_realtime_is_fresh_only_while_every_source_the_release_uses_is(self):
        self.fetch_once()
        now = [1_795_200_000 + realtime.STALE_AFTER]
        server = realtime.Snapshots(str(self.snapshots), clock=lambda: now[0])
        # gtfs.de's snapshot is 300 s old and still fresh, DELFI's 270 s; ten seconds later gtfs.de's is stale.
        self.assertTrue(server.status()["fresh"])
        now[0] += 10
        self.assertEqual(
            (False, False, True),
            (server.status()["fresh"], server.status()["sources"]["gtfs.de"]["fresh"], server.status()["sources"]["delfi"]["fresh"]),
        )
        self.assertEqual(2, len(entities(server.message("delfi"))))
        self.assertEqual([], entities(server.message("fv")))

    def test_a_release_without_delfi_never_contacts_the_mobilithek_and_needs_no_certificate(self):
        (self.release / "delfi.gtfs.zip").unlink()
        with mock.patch.object(realtime, "CLIENT_CERTIFICATE", str(self.folder / "absent.pem")):
            self.fetch_once()
        self.assertEqual([False], [secure for secure, _, _ in self.sources.requests])
        self.assertEqual(["gtfs.de"], json.loads((self.snapshots / "sources.json").read_text()))
        self.assertFalse((self.snapshots / "delfi.json").exists())
        status = realtime.Snapshots(str(self.snapshots), clock=lambda: 1_795_200_060).status()
        self.assertEqual((True, ["gtfs.de"]), (status["fresh"], list(status["sources"])))

    def test_a_server_without_sources_json_looks_only_at_gtfs_des_snapshot_as_before(self):
        server = realtime.Snapshots(str(self.snapshots), clock=lambda: 1_795_200_060)
        self.assertFalse(server.status()["fresh"])
        realtime.write_snapshot(
            str(self.snapshots / "current.json"), realtime.split(feed(1_795_200_000, trip_update("bus-7")), {"nv": {"bus-7": 12}})
        )
        self.assertEqual((True, ["gtfs.de"]), (server.status()["fresh"], list(server.status()["sources"])))


class PinnedRootTest(unittest.TestCase):
    def test_the_pinned_root_is_the_telekom_root_the_mobilithek_chains_to(self):
        """Measured 5.12.2026 with openssl s_client on mobilithek.info:8443: *.mobilithek.info, Telekom Security OV RSA CA 26A,
        Telekom Security TLS RSA Root 2023; the image's CA bundle lacks that root."""
        pem = Path(realtime.MOBILITHEK_AUTHORITY)
        self.assertEqual(
            Path(realtime.__file__).resolve().parent / "certificates" / "telekom-security-tls-rsa-root-2023.pem", pem.resolve()
        )
        self.assertEqual(1, pem.read_text().count("BEGIN CERTIFICATE"))
        fingerprint = hashlib.sha256(ssl.PEM_cert_to_DER_cert(pem.read_text())).hexdigest().upper()
        self.assertEqual("EFC65CADBB59ADB6EFE84DA22311B35624B71B3B1EA0DA8B6655174EC8978646", fingerprint)
        # It loads as a trust anchor on its own.
        self.assertEqual(1, ssl.create_default_context(cafile=str(pem)).cert_store_stats()["x509_ca"])


if __name__ == "__main__":
    unittest.main()
