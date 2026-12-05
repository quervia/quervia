import gzip
import io
import sys
import tempfile
import unittest
import zipfile
from datetime import date
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import realtime
import siri
from protobuf import fields
from test_realtime import Once, Sources, feed, trip_update

DAY = date(2026, 12, 5)


S3_STATIONS = ["de:08111:1", "de:08111:2", "de:08111:3", "de:08111:4", "de:08111:5"]


def delfi_zip(folder):
    """A small DELFI timetable: S3 trains, a bus that is also called S3, an S3 branch that does not run on 5.12. and one that runs
    past midnight; an RE5 listed twice (other platform ids, same stations), and RE6 trains on two lines' tracks at the very same
    minutes."""
    path = Path(folder) / "delfi.gtfs.zip"
    trips = {
        "s3-a": ("s3", "daily", ["13:00", "13:05", "13:10", "13:15", "13:20"], S3_STATIONS),
        "s3-b": ("s3", "daily", ["13:30", "13:35", "13:40", "13:45", "13:50"], S3_STATIONS),
        "s3-c": ("s3", "not-on-5th", ["13:00", "13:05", "13:10", "13:15", "13:20"], [*S3_STATIONS[:3], "de:08116:7", "de:08116:8"]),
        "s3-n": ("s3", "daily", ["23:50", "24:05", "24:10"], S3_STATIONS[:3]),
        "bus-s3": ("bus", "daily", ["13:00", "13:05", "13:10", "13:15", "13:20"], [f"de:08111:{n}:9:9" for n in range(1, 6)]),
        "re5-x": ("re5", "daily", ["14:00", "14:10", "14:20"], ["de:05314:1:1:1", "de:05314:2:1:1", "de:05314:3:1:1"]),
        "re5-y": ("re5", "daily", ["14:00", "14:10", "14:20"], ["de:05314:1:2:2", "de:05314:2:2:2", "de:05314:3:2:2"]),
        "re6-x": ("re6", "daily", ["15:00", "15:10", "15:20"], ["de:05314:8000101", "de:05314:8000102:1:1", "de:05314:8000103"]),
        "re6-y": ("re6", "daily", ["15:00", "15:10", "15:20"], ["de:05315:1", "de:05315:2", "de:05315:3"]),
        "re6-z": ("re6", "daily", ["16:00", "16:10", "16:20"], ["de:05315:1", "de:05315:2", "de:05315:3"]),
    }
    with zipfile.ZipFile(path, "w") as timetable:
        timetable.writestr(
            "routes.txt", "route_id,agency_id,route_short_name,route_type\ns3,1,S 3,109\nbus,2,S3,700\nre5,1,RE5,106\nre6,1,RE6,106\n"
        )
        timetable.writestr(
            "trips.txt",
            "route_id,service_id,trip_id\n" + "".join(f"{route},{service},{trip}\n" for trip, (route, service, _, _) in trips.items()),
        )
        timetable.writestr(
            "calendar.txt",
            "service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date\n"
            "daily,1,1,1,1,1,1,1,20261201,20270331\nnot-on-5th,1,1,1,1,1,1,1,20261201,20270331\n",
        )
        timetable.writestr("calendar_dates.txt", "service_id,date,exception_type\nnot-on-5th,20261205,2\n")
        timetable.writestr(
            "stop_times.txt",
            "trip_id,arrival_time,departure_time,stop_id,stop_sequence\n"
            + "".join(
                f"{trip},{time}:12,{time}:12,{stops[n]},{n}\n"
                for trip, (_, _, times, stops) in trips.items()
                for n, time in enumerate(times)
            ),
        )
    return path


def call(aimed, expected=None, actual=None, cancelled=False, kind="Departure", stop="8000001"):
    times = (
        f"<Aimed{kind}Time>{aimed}</Aimed{kind}Time>"
        + (f"<Expected{kind}Time>{expected}</Expected{kind}Time>" if expected else "")
        + (f"<Actual{kind}Time>{actual}</Actual{kind}Time>" if actual else "")
    )
    return f"<StopPointRef>{stop}</StopPointRef>{times}" + ("<Cancellation>true</Cancellation>" if cancelled else "")


def journey(line, recorded=(), estimated=(), cancelled=False, day="2026-12-05"):
    def calls(holder, items):
        return f"<{holder}s>" + "".join(f"<{holder}>{item}</{holder}>" for item in items) + f"</{holder}s>"

    return (
        f"<EstimatedVehicleJourney><LineRef>x</LineRef><FramedVehicleJourneyRef><DataFrameRef>{day}</DataFrameRef>"
        f"<DatedVehicleJourneyRef>7328-800643-8005776-120000</DatedVehicleJourneyRef></FramedVehicleJourneyRef>"
        f"<PublishedLineName>{line}</PublishedLineName>"
        + ("<Cancellation>true</Cancellation>" if cancelled else "")
        + calls("RecordedCall", recorded)
        + calls("EstimatedCall", estimated)
        + "</EstimatedVehicleJourney>"
    )


def delivery(*journeys):
    return (
        '<?xml version="1.0" encoding="UTF-8"?><Siri xmlns="http://www.siri.org.uk/siri" version="2.0"><ServiceDelivery>'
        "<EstimatedTimetableDelivery><EstimatedJourneyVersionFrame>"
        + "".join(journeys)
        + "</EstimatedJourneyVersionFrame></EstimatedTimetableDelivery></ServiceDelivery></Siri>"
    ).encode()


S3_LATE = journey(
    "S3",
    recorded=[call("2026-12-05T13:00:00+01:00", actual="2026-12-05T13:01:30+01:00")],
    estimated=[
        call("2026-12-05T13:05:00+01:00", "2026-12-05T13:07:00+01:00"),
        call("2026-12-05T13:10:00+01:00", cancelled=True),
        call("2026-12-05T12:15:00Z", "2026-12-05T12:17:00Z"),
        call("2026-12-05T13:20:00+01:00", "2026-12-05T13:22:00+01:00", kind="Arrival"),
    ],
)


def stops(entity):
    update = dict(fields(entity))[3]
    found = []
    for number, value in fields(update):
        if number == 2:
            stop = dict(fields(value))

            def event(key):
                return stop.get(key) and realtime.signed(dict(fields(stop[key]))[1])

            found.append((stop[1], event(2), event(3), stop.get(5)))
    return found


def descriptor(entity):
    update = dict(fields(entity))[3]
    return dict(fields(dict(fields(update))[1]))


class SiriTest(unittest.TestCase):
    """SIRI ET Bahndaten name neither DELFI's trips nor its stops; a journey is found by line name and planned minutes."""

    def setUp(self):
        folder = tempfile.mkdtemp()
        self.lines = siri.read_lines(delfi_zip(folder))
        with zipfile.ZipFile(Path(folder) / "delfi.gtfs.zip") as timetable:
            self.timetable = realtime.read_timetable(io.TextIOWrapper(timetable.open("stop_times.txt"), "utf-8-sig"))

    def updates(self, *journeys, gzipped=False):
        data = delivery(*journeys)
        return siri.trip_updates(gzip.compress(data) if gzipped else data, self.lines, self.timetable.planned)

    def test_a_late_train_gets_its_delays_at_its_own_stops_and_the_cancelled_stop_is_skipped(self):
        found, counts = self.updates(S3_LATE, gzipped=True)
        # Not the S3 that does not run on 5.12., not the bus also called S3: those have the very same minutes.
        self.assertEqual(["s3-a"], list(found))
        self.assertEqual(
            {
                "journeys": 1,
                "matched": 1,
                "unknownLine": 0,
                "timesDoNotFit": 0,
                "ambiguous": 0,
                "domesticJourneys": 1,
                "matchedDomestic": 1,
            },
            counts,
        )
        self.assertEqual(
            [(0, None, 90, None), (1, None, 120, None), (2, None, None, realtime.SKIPPED), (3, None, 120, None), (4, 120, None, None)],
            stops(found["s3-a"]),
        )
        self.assertEqual({1: b"s3-a", 3: b"20261205", 4: 0}, descriptor(found["s3-a"]))

    def test_a_journey_seen_only_from_its_middle_on_still_finds_its_trip_and_stops(self):
        found, _ = self.updates(
            journey(
                "S3",
                estimated=[
                    call("2026-12-05T13:40:00+01:00", "2026-12-05T13:44:00+01:00"),
                    call("2026-12-05T13:45:00+01:00", "2026-12-05T13:49:00+01:00"),
                    call("2026-12-05T13:50:00+01:00", "2026-12-05T13:53:00+01:00", kind="Arrival"),
                ],
            )
        )
        self.assertEqual([(2, None, 240, None), (3, None, 240, None), (4, 180, None, None)], stops(found["s3-b"]))

    def test_after_midnight_the_service_day_still_counts(self):
        found, _ = self.updates(
            journey(
                "S3",
                estimated=[
                    call("2026-12-05T23:50:00+01:00", "2026-12-05T23:55:00+01:00"),
                    call("2026-12-06T00:05:00+01:00", "2026-12-06T00:10:00+01:00"),
                    call("2026-12-06T00:10:00+01:00", "2026-12-06T00:15:00+01:00", kind="Arrival"),
                ],
            )
        )
        self.assertEqual({1: b"s3-n", 3: b"20261205", 4: 0}, descriptor(found["s3-n"]))

    def test_a_cancelled_journey_cancels_its_trip(self):
        found, _ = self.updates(
            journey("S3", cancelled=True, estimated=[call(f"2026-12-05T13:{minute}:00+01:00", cancelled=True) for minute in (30, 35, 40)])
        )
        self.assertEqual(({1: b"s3-b", 3: b"20261205", 4: realtime.CANCELED}, []), (descriptor(found["s3-b"]), stops(found["s3-b"])))

    def test_journeys_that_fit_no_trip_or_two_alike_are_counted_and_left_out(self):
        found, counts = self.updates(
            journey("RB99", estimated=[call("2026-12-05T13:00:00+01:00", "2026-12-05T13:03:00+01:00")]),
            # Two of five minutes are too few to tell this S3 from another.
            journey(
                "S3",
                estimated=[
                    call(f"2026-12-05T13:{minute}:00+01:00", f"2026-12-05T13:{minute + 1}:00+01:00") for minute in (0, 5, 11, 16, 21)
                ],
            ),
            # On the 6th s3-a and its branch s3-c both run at 13:00 and share the first three stations, all this journey has.
            journey(
                "S3",
                day="2026-12-06",
                estimated=[
                    call(f"2026-12-06T13:{minute}:00+01:00", "2026-12-06T13:59:00+01:00", stop=station)
                    for minute, station in zip(("00", "05", "10"), S3_STATIONS)
                ],
            ),
        )
        self.assertEqual({}, found)
        self.assertEqual(
            {
                "journeys": 3,
                "matched": 0,
                "unknownLine": 1,
                "timesDoNotFit": 1,
                "ambiguous": 1,
                "domesticJourneys": 3,
                "matchedDomestic": 0,
            },
            counts,
        )

    def test_a_train_delfi_lists_twice_updates_both(self):
        found, counts = self.updates(
            journey("RE5", estimated=[call(f"2026-12-05T14:{m:02}:00+01:00", f"2026-12-05T14:{m + 3:02}:00+01:00") for m in (0, 10, 20)])
        )
        self.assertEqual((["re5-x", "re5-y"], 1), (sorted(found), counts["matched"]))
        self.assertEqual([(0, None, 180, None), (1, None, 180, None), (2, None, 180, None)], stops(found["re5-y"]))

    def test_stations_tell_trains_at_the_same_minutes_apart(self):
        def late(hour, stops):
            return journey(
                "RE6",
                estimated=[
                    call(f"2026-12-05T{hour}:{m:02}:00+01:00", f"2026-12-05T{hour}:{m + 2:02}:00+01:00", stop=stop)
                    for m, stop in zip((0, 10, 20), stops)
                ],
            )

        # IFOPT ids name DELFI's stations, down to the platform.
        found, _ = self.updates(late(15, ["de:05315:1:4:4", "de:05315:2", "de:05315:3"]))
        self.assertEqual(["re6-y"], list(found))
        # EVA numbers are not in DELFI: alone they leave a tie, but re6-z, found by its times, shows where they are, and then the
        # tied journey is tried again.
        eva = ["8000206", "8000207", "8000208"]
        found, counts = self.updates(late(15, eva))
        self.assertEqual(({}, 1), (found, counts["ambiguous"]))
        found, counts = self.updates(late(15, eva), late(16, eva))
        self.assertEqual((["re6-y", "re6-z"], 2, 0), (sorted(found), counts["matched"], counts["ambiguous"]))
        # An EVA number inside a DELFI station's IFOPT id is known from the start.
        found, _ = self.updates(late(15, ["8000101", "8000102", "8000103"]))
        self.assertEqual(["re6-x"], list(found))
        # What was learned stays for the next deliveries.
        found, _ = self.updates(late(15, eva[:2]))
        self.assertEqual(["re6-y"], list(found))

    def test_journeys_abroad_are_counted_apart_so_the_match_rate_shows_what_delfi_could_have(self):
        _, counts = self.updates(
            S3_LATE,
            journey(
                "8",
                estimated=[
                    call(f"2026-12-05T13:{m}:00+01:00", "2026-12-05T13:59:00+01:00", stop=stop)
                    for m, stop in (("10", "636229"), ("20", "636147"))
                ],
            ),
            journey(
                "RB3", estimated=[call("2026-12-05T13:00:00+01:00", stop="304445"), call("2026-12-05T13:20:00+01:00", stop="de:14612:28")]
            ),
        )
        self.assertEqual((3, 2, 1, 1), (counts["journeys"], counts["domesticJourneys"], counts["matched"], counts["matchedDomestic"]))

    def test_a_journey_without_any_reported_time_brings_no_update(self):
        found, counts = self.updates(journey("S3", estimated=[call(f"2026-12-05T13:{minute}:00+01:00") for minute in (30, 35, 40)]))
        self.assertEqual(({}, 1), (found, counts["matched"]))

    def test_an_incomplete_timetable_has_no_lines(self):
        folder = Path(tempfile.mkdtemp())
        with zipfile.ZipFile(folder / "delfi.gtfs.zip", "w") as timetable:
            timetable.writestr("stop_times.txt", "trip_id,stop_sequence\n")
        self.assertFalse(siri.read_lines(folder / "delfi.gtfs.zip"))
        self.assertFalse(siri.read_lines(folder / "absent.zip"))


class Clock:
    def __init__(self, now):
        self.now = now

    def __call__(self):
        return self.now


class SupplementTest(unittest.TestCase):
    """The GTFS-RT stream wins; SIRI fills in the trips it lacks, while its last delivery is recent enough."""

    def setUp(self):
        folder = tempfile.mkdtemp()
        path = delfi_zip(folder)
        with zipfile.ZipFile(path) as timetable:
            self.trips = {"delfi": realtime.read_timetable(io.TextIOWrapper(timetable.open("stop_times.txt"), "utf-8-sig"))}
        self.clock = Clock(1_796_470_000)
        self.supplement = realtime.Supplement(str(path), self.trips["delfi"], "https://siri.test/", None, None, self.clock)
        self.deliveries = []
        realtime_fetch = realtime.fetch

        def fetch(etag, url=None, certificate=None, authority=None):
            if url != "https://siri.test/":
                return realtime_fetch(etag, url, certificate, authority)
            delivered = self.deliveries.pop(0)
            if isinstance(delivered, Exception):
                raise delivered
            return delivered, None

        self.addCleanup(setattr, realtime, "fetch", realtime_fetch)
        realtime.fetch = fetch

    def stream(self, *trips):
        return feed(self.clock.now, *(trip_update(trip) for trip in trips))

    def test_siri_adds_only_trips_the_stream_lacks_and_says_so_in_the_status(self):
        self.deliveries.append(
            delivery(
                S3_LATE,
                journey("S3", estimated=[call(f"2026-12-05T13:{m}:00+01:00", f"2026-12-05T13:{m + 1}:00+01:00") for m in (30, 35, 40)]),
            )
        )
        self.assertTrue(self.supplement.due())
        self.supplement.refresh()
        self.assertFalse(self.supplement.due())
        value = self.supplement.merged(self.stream("s3-a"), self.trips)
        kept = [(realtime.trip_id(entity), stops(entity)[0]) for number, entity in fields(value["messages"]["delfi"]) if number == 2]
        # The stream's s3-a (60 s at stop 3) stays; SIRI's s3-a is dropped, its s3-b added.
        self.assertEqual([("s3-a", (3, None, 60, None)), ("s3-b", (0, None, 60, None))], kept)
        self.assertEqual(
            {
                "journeys": 2,
                "matched": 2,
                "unknownLine": 0,
                "timesDoNotFit": 0,
                "ambiguous": 0,
                "domesticJourneys": 2,
                "matchedDomestic": 2,
                "added": 1,
                "fetched": 1_796_470_000,
                "lastError": None,
            },
            value["siri"],
        )

    def test_a_failed_delivery_keeps_the_last_ones_updates_until_they_are_stale(self):
        self.deliveries += [delivery(S3_LATE), OSError("connection reset")]
        self.supplement.refresh()
        self.clock.now += realtime.SIRI_INTERVAL
        self.assertTrue(self.supplement.due())
        self.supplement.refresh()
        value = self.supplement.merged(self.stream(), self.trips)
        self.assertEqual((1, "OSError: connection reset"), (value["siri"]["added"], value["siri"]["lastError"]))
        self.clock.now += realtime.SIRI_STALE_AFTER - realtime.SIRI_INTERVAL + 1
        self.assertEqual(
            (0, {"delfi": 0}),
            (
                self.supplement.merged(self.stream(), self.trips)["siri"]["added"],
                self.supplement.merged(self.stream(), self.trips)["tripUpdates"],
            ),
        )

    def test_a_cancelled_trip_counts_as_cancelled(self):
        self.deliveries.append(
            delivery(journey("S3", cancelled=True, estimated=[call(f"2026-12-05T13:{m}:00+01:00") for m in (30, 35, 40)]))
        )
        self.supplement.refresh()
        self.assertEqual({"delfi": 1}, self.supplement.merged(self.stream(), self.trips)["cancelledTrips"])

    def test_a_release_without_rail_lines_never_asks_for_siri(self):
        folder = Path(tempfile.mkdtemp())
        with zipfile.ZipFile(folder / "delfi.gtfs.zip", "w") as timetable:
            timetable.writestr("stop_times.txt", "trip_id,stop_sequence\n")
        supplement = realtime.Supplement(str(folder / "delfi.gtfs.zip"), self.trips["delfi"], "https://siri.test/", None, None, self.clock)
        self.assertFalse(supplement.due())


class SiriSourceTest(unittest.TestCase):
    """The whole way: the fetcher pulls both subscriptions with the client certificate and the server hands out one feed."""

    def test_the_delfi_feed_carries_the_streams_trips_and_siris_others(self):
        folder = Path(tempfile.mkdtemp())
        release, snapshots = folder / "release", folder / "snapshot"
        release.mkdir()
        snapshots.mkdir()
        delfi_zip(release)
        sources = Sources(folder, feed(1_796_470_000), feed(1_796_470_000, trip_update("s3-b")), delivery(S3_LATE))
        self.addCleanup(sources.close)
        for thread in realtime.fetch_all(str(release), str(snapshots), Once()):
            thread.join(10)
        self.assertEqual([True, True], [secure for secure, _, _ in sources.requests])
        self.assertEqual({"client.machine.test"}, {subject["commonName"] for _, _, subject in sources.requests})
        server = realtime.Snapshots(str(snapshots), clock=lambda: 1_796_470_060)
        self.assertEqual(["s3-b", "s3-a"], [realtime.trip_id(entity) for number, entity in fields(server.message("delfi")) if number == 2])
        status = server.status()
        self.assertEqual((True, {"delfi": 2}), (status["fresh"], status["tripUpdates"]))
        self.assertEqual(
            {
                "journeys": 1,
                "matched": 1,
                "unknownLine": 0,
                "timesDoNotFit": 0,
                "ambiguous": 0,
                "domesticJourneys": 1,
                "matchedDomestic": 1,
                "added": 1,
                "lastError": None,
            },
            {key: value for key, value in status["sources"]["delfi"]["siri"].items() if key != "fetched"},
        )


if __name__ == "__main__":
    unittest.main()
