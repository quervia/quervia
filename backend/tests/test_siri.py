import gzip
import io
import json
import sys
import threading
import unittest
import urllib.request
import zipfile
from datetime import date
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import realtime
import siri
import temporary
from protobuf import fields
from test_realtime import Sources, entities, feed, fetch_once, trip_update

DAY = date(2026, 12, 5)


S3_STATIONS = ["de:08111:1", "de:08111:2", "de:08111:3", "de:08111:4", "de:08111:5"]
RE6_STATIONS = ["de:05315:1", "de:05315:2", "de:05315:3"]


S9_MINUTES = range(0, 50, 5)


def delfi_zip(folder):
    """A small DELFI timetable: S3 trains, a bus that is also called S3, an S3 branch that does not run on 5.12. and one that runs
    past midnight; an RE5 listed twice (other platform ids, same stations), and RE6 trains on two lines' tracks at the very same
    minutes; an S9 over all stations of the S3 and the RE6, long enough to teach where EVA numbers lie; an RB45 one of whose trains calls
    at DELFI's second entries for the same stations; trams called 1 in Cologne and in Bonn at the very same minutes, a Berlin U7 both ways at the same minutes, and a
    Hamburg bus 19 most of whose stops have no IFOPT id."""
    path = folder / "delfi.gtfs.zip"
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
        "s9": ("s9", "daily", [f"09:{minute:02}" for minute in S9_MINUTES], [*S3_STATIONS, *RE6_STATIONS, "de:08111:6", "de:08111:7"]),
        "rb45-a": ("rb45", "daily", ["10:00", "10:10", "10:20"], ["de:14627:1", "de:14627:2", "de:14627:3"]),
        "rb45-b": ("rb45", "daily", ["11:00", "11:10", "11:20"], ["de:14627:1", "de:14627:2_G", "de:14627:3_G_G"]),
        "tram1-k": ("tram1k", "daily", ["17:00", "17:05", "17:10"], ["de:05315:901:1:1", "de:05315:902:1:1", "de:05315:903:1:1"]),
        "tram1-b": ("tram1b", "daily", ["17:00", "17:05", "17:10"], ["de:05314:901:1:1", "de:05314:902:1:1", "de:05314:903:1:1"]),
        "u7-a": ("u7", "daily", ["17:00", "17:02", "17:04", "17:06"], [f"de:11000:90010{n}:1:1" for n in range(4)]),
        "u7-b": ("u7", "daily", ["17:00", "17:02", "17:04", "17:06"], [f"de:11000:90010{n}:2:2" for n in range(3, -1, -1)]),
        "bus19": (
            "bus19",
            "daily",
            ["18:00", "18:02", "18:04", "18:06"],
            ["de:02000:90042", "000019002808", "000019002710", "000019002621"],
        ),
    }
    with zipfile.ZipFile(path, "w") as timetable:
        timetable.writestr(
            "routes.txt",
            "route_id,agency_id,route_short_name,route_type\ns3,1,S 3,109\nbus,2,S3,700\nre5,1,RE5,106\nre6,1,RE6,106\n"
            "s9,1,S9,109\nrb45,1,RB45,106\n"
            "tram1k,3,1,0\ntram1b,4,1,900\nu7,5,U7,400\nbus19,6,19,700\n",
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


def call(aimed, expected=None, actual=None, cancelled=False, kind="Departure", stop="8000001", platform=None):
    times = (
        f"<Aimed{kind}Time>{aimed}</Aimed{kind}Time>"
        + (f"<Expected{kind}Time>{expected}</Expected{kind}Time>" if expected else "")
        + (f"<Actual{kind}Time>{actual}</Actual{kind}Time>" if actual else "")
        + (f"<{kind}PlatformName>{platform}</{kind}PlatformName>" if platform else "")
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


def tram(stops, day="2026-12-05", line="1", minutes=(0, 5, 10), hour=17, late=2):
    return journey(
        line,
        day=day,
        estimated=[
            call(f"{day}T{hour:02}:{m:02}:00+01:00", f"{day}T{hour:02}:{m + late:02}:00+01:00", stop=stop)
            for m, stop in zip(minutes, stops)
        ],
    )


def delivery(*journeys):
    return (
        '<?xml version="1.0" encoding="UTF-8"?><Siri xmlns="http://www.siri.org.uk/siri" version="2.0"><ServiceDelivery>'
        "<EstimatedTimetableDelivery><EstimatedJourneyVersionFrame>"
        + "".join(journeys)
        + "</EstimatedJourneyVersionFrame></EstimatedTimetableDelivery></ServiceDelivery></Siri>"
    ).encode()


# The EVA numbers of S3_STATIONS, which DELFI's timetable does not have.
S3_NUMBERS = [f"800000{n}" for n in range(1, 6)]
S3_LATE = journey(
    "S3",
    recorded=[call("2026-12-05T13:00:00+01:00", actual="2026-12-05T13:01:30+01:00", stop=S3_NUMBERS[0])],
    estimated=[
        call("2026-12-05T13:05:00+01:00", "2026-12-05T13:07:00+01:00", stop=S3_NUMBERS[1]),
        call("2026-12-05T13:10:00+01:00", cancelled=True, stop=S3_NUMBERS[2]),
        call("2026-12-05T12:15:00Z", "2026-12-05T12:17:00Z", stop=S3_NUMBERS[3]),
        call("2026-12-05T13:20:00+01:00", "2026-12-05T13:22:00+01:00", kind="Arrival", stop=S3_NUMBERS[4]),
    ],
)

RE6_NUMBERS = ["8000206", "8000207", "8000208"]


def lesson(numbers=(*S3_NUMBERS, *RE6_NUMBERS, "8000209", "8000210")):
    """The S9 with every planned minute: it shows which EVA number is which station."""
    return tram(numbers, line="S9", hour=9, minutes=S9_MINUTES)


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
        folder = temporary.folder(self)
        self.path = delfi_zip(folder)
        self.lines = siri.read_lines(self.path)
        with zipfile.ZipFile(self.path) as timetable:
            self.timetable = realtime.read_timetable(io.TextIOWrapper(timetable.open("stop_times.txt"), "utf-8-sig"))

    def updates(self, *journeys, gzipped=False):
        data = delivery(*journeys)
        return siri.trip_updates(gzip.compress(data) if gzipped else data, self.lines, self.timetable.planned)

    def test_a_late_train_gets_its_delays_at_its_own_stops_and_the_cancelled_stop_is_skipped(self):
        found, counts, _ = self.updates(S3_LATE, gzipped=True)
        # Not the S3 that does not run on 5.12., not the bus also called S3: those have the very same minutes.
        self.assertEqual(["s3-a"], list(found))
        self.assertEqual(
            {
                "journeys": 1,
                "matched": 1,
                "unknownLine": 0,
                "timesDoNotFit": 0,
                "stationsDoNotFit": 0,
                "ambiguous": 0,
                "domesticJourneys": 1,
                "matchedDomestic": 1,
                "planOnly": 0,
            },
            counts,
        )
        self.assertEqual(
            [(0, None, 90, None), (1, None, 120, None), (2, None, None, realtime.SKIPPED), (3, None, 120, None), (4, 120, None, None)],
            stops(found["s3-a"]),
        )
        self.assertEqual({1: b"s3-a", 3: b"20261205", 4: 0}, descriptor(found["s3-a"]))

    def test_a_journey_seen_only_from_its_middle_on_still_finds_its_trip_and_stops(self):
        found, _, _ = self.updates(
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
        found, _, _ = self.updates(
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
        found, _, _ = self.updates(
            journey("S3", cancelled=True, estimated=[call(f"2026-12-05T13:{minute}:00+01:00", cancelled=True) for minute in (30, 35, 40)])
        )
        self.assertEqual(({1: b"s3-b", 3: b"20261205", 4: realtime.CANCELED}, []), (descriptor(found["s3-b"]), stops(found["s3-b"])))

    def test_journeys_that_fit_no_trip_or_two_alike_are_counted_and_left_out(self):
        found, counts, _ = self.updates(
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
                "stationsDoNotFit": 0,
                "ambiguous": 1,
                "domesticJourneys": 3,
                "matchedDomestic": 0,
                "planOnly": 0,
            },
            counts,
        )

    def test_a_train_delfi_lists_twice_updates_both(self):
        found, counts, _ = self.updates(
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
        found, _, _ = self.updates(late(15, ["de:05315:1:4:4", "de:05315:2", "de:05315:3"]))
        self.assertEqual(["re6-y"], list(found))
        # EVA numbers are not in DELFI: alone they leave a tie, but a long train found by its times shows where they are, and then
        # the tied journey is tried again.
        eva = RE6_NUMBERS
        found, counts, _ = self.updates(late(15, eva))
        self.assertEqual(({}, 1), (found, counts["ambiguous"]))
        found, counts, _ = self.updates(late(15, eva), late(16, eva), lesson())
        self.assertEqual((["re6-y", "re6-z", "s9"], 3, 0), (sorted(found), counts["matched"], counts["ambiguous"]))
        # An EVA number inside a DELFI station's IFOPT id is known from the start.
        found, _, _ = self.updates(late(15, ["8000101", "8000102", "8000103"]))
        self.assertEqual(["re6-x"], list(found))
        # What was learned stays for the next deliveries.
        found, _, _ = self.updates(late(15, eva[:2]))
        self.assertEqual(["re6-y"], list(found))

    def test_journeys_abroad_are_counted_apart_so_the_match_rate_shows_what_delfi_could_have(self):
        _, counts, _ = self.updates(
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

    def test_a_journey_days_ahead_still_finds_its_trip(self):
        # The Nord delivery lists journeys for each of the next nine days.
        far = tram(S3_NUMBERS[:3], line="S3", day="2026-12-09", hour=13, minutes=(30, 35, 40))
        found, counts, _ = self.updates(S3_LATE, far)
        self.assertEqual((["s3-a", "s3-b"], 2), (sorted(found), counts["matched"]))
        self.assertIn(b"siri:s3-b:20261209", found["s3-b"])

    def test_a_journey_without_any_reported_time_brings_no_update(self):
        found, counts, _ = self.updates(journey("S3", estimated=[call(f"2026-12-05T13:{minute}:00+01:00") for minute in (30, 35, 40)]))
        self.assertEqual(({}, 1), (found, counts["matched"]))

    def test_regional_deliveries_find_trams_and_subways_by_their_stops(self):
        # Line 1 runs in Cologne and in Bonn at the very same minutes; the stops tell which one this is.
        def regional(*journeys):
            return siri.trip_updates(delivery(*journeys), self.lines, self.timetable.planned, rail=False)

        found, counts, _ = regional(
            tram(["de:05314:901:2:2", "de:05314:902", "de:05314:903:1:1"]),
            tram([f"de:11000:90010{n}" for n in range(1, 4)], line="U7", minutes=(2, 4, 6)),
        )
        self.assertEqual((["tram1-b", "u7-a"], 2), (sorted(found), counts["matched"]))
        self.assertEqual([(1, None, 120, None), (2, None, 120, None), (3, None, 120, None)], stops(found["u7-a"]))
        # Without any known stop the two still tie.
        _, counts, _ = regional(tram(["1234", "1235", "1236"]))
        self.assertEqual(1, counts["ambiguous"])
        # A journey with nothing but its plan is not even looked for.
        found, counts, _ = regional(
            journey("1", estimated=[call(f"2026-12-05T17:{m:02}:00+01:00", stop=f"de:05314:90{n}") for n, m in ((1, 0), (2, 5), (3, 10))])
        )
        self.assertEqual(({}, 1, 0), (found, counts["planOnly"], counts["matched"]))
        # The Bahndaten stay with rail: the bus that also runs as S3 at the same stations is not a candidate.
        found, _, _ = siri.trip_updates(delivery(S3_LATE), self.lines, self.timetable.planned)
        self.assertEqual(["s3-a"], list(found))

    def test_a_short_regional_journey_takes_the_direction_whose_stations_fit_its_minutes(self):
        # Near its end a VBB journey lists two or three calls: both directions of the U7 call at these stations at these
        # minutes, but only one at the named station at the named minute.
        def regional(stops, minutes):
            return siri.trip_updates(delivery(tram(stops, line="U7", minutes=minutes)), self.lines, self.timetable.planned, rail=False)

        found, _, _ = regional(["de:11000:900101", "de:11000:900102"], (2, 4))
        self.assertEqual(["u7-a"], list(found))
        found, _, _ = regional(["de:11000:900102", "de:11000:900101"], (2, 4))
        self.assertEqual(["u7-b"], list(found))

    def test_a_regional_journey_is_not_given_a_namesake_somewhere_else(self):
        # An RE6 at the same minutes, but at stations the RE6 of this timetable never calls at: another region's line 6.
        elsewhere = [f"de:09162:{n}" for n in range(1, 4)]
        found, counts, _ = siri.trip_updates(
            delivery(tram(elsewhere, line="RE6", minutes=(0, 10, 20), hour=16)), self.lines, self.timetable.planned, rail=False
        )
        self.assertEqual(({}, 1), (found, counts["timesDoNotFit"]))
        # Without any station it knows, a journey is still found by its line and minutes.
        found, _, _ = siri.trip_updates(
            delivery(tram(["1234", "1235", "1236"], line="RE6", minutes=(0, 10, 20), hour=16)),
            self.lines,
            self.timetable.planned,
            rail=False,
        )
        self.assertEqual(["re6-z"], list(found))

    def test_a_report_for_a_train_the_timetable_lacks_does_not_reach_the_one_before_it(self):
        # An S3 ten minutes behind s3-a: it shares three of its five planned minutes, each at another station.
        lacking = (
            tram(S3_STATIONS, line="S3", hour=13, minutes=(10, 15, 20, 25, 28)),
            tram(S3_NUMBERS, line="S3", hour=13, minutes=(10, 15, 20, 25, 28)),
        )
        found, counts, _ = self.updates(lacking[0])
        self.assertEqual(({}, 0, 1), (found, counts["matched"], counts["stationsDoNotFit"]))
        # The same with EVA numbers, once a long train has shown where they lie.
        found, counts, _ = self.updates(lesson(), S3_LATE, lacking[1])
        self.assertEqual((["s3-a", "s9"], 2, 1), (sorted(found), counts["matched"], counts["stationsDoNotFit"]))
        self.assertEqual([(0, None, 90, None), (1, None, 120, None)], stops(found["s3-a"])[:2])
        # On the train's own minutes and stations it is found, also with one of the five calls at another station.
        found, _, _ = self.updates(tram([*S3_STATIONS[:4], "de:08111:3"], line="S3", hour=13, minutes=(30, 35, 40, 45, 50)))
        self.assertEqual(["s3-b"], list(found))

    def test_a_stop_without_a_station_id_in_the_timetable_does_not_speak_against_a_trip(self):
        # DELFI gives most stops of this Hamburg bus ids of their own; only the first call can be told.
        found, _, _ = siri.trip_updates(
            delivery(tram([f"de:02000:900{n}" for n in (42, 28, 27, 26)], line="19", hour=18, minutes=(0, 2, 4, 6))),
            self.lines,
            self.timetable.planned,
            rail=False,
        )
        self.assertEqual([(n, None, 120, None) for n in range(4)], stops(found["bus19"]))

    def test_a_missing_train_reported_for_hours_never_teaches_and_never_matches_another(self):
        """An RE6 and an S3 the timetable lacks share minutes with trains elsewhere. The RE6's numbers are part of DELFI's own ids, the
        S3's were learned: round after round neither may move a number or reach the other train."""
        self.updates(lesson())
        numbers = [*S3_NUMBERS, *RE6_NUMBERS, "8000101", "8000102", "8000103"]
        known = {number: self.lines.station_of(number) for number in numbers}
        self.assertEqual([*S3_STATIONS, *RE6_STATIONS, *(f"de:05314:{number}" for number in numbers[-3:])], list(known.values()))
        missing = [
            tram(numbers[-3:], line="RE6", hour=16, minutes=(0, 10, 20)),
            tram(S3_NUMBERS, line="S3", hour=13, minutes=(10, 15, 20, 25, 28)),
        ]
        for round_number in range(24):
            found, counts, _ = self.updates(*missing[:: 1 if round_number % 2 else -1])
            self.assertEqual(({}, 2), (found, counts["stationsDoNotFit"]), round_number)
            self.assertEqual(known, {number: self.lines.station_of(number) for number in numbers}, round_number)

    def test_a_number_two_trains_put_at_different_stations_stays_unknown(self):
        self.updates(lesson())
        first, second, *others = S3_NUMBERS
        self.assertEqual(S3_STATIONS[:2], [self.lines.station_of(number) for number in (first, second)])
        self.updates(lesson((second, first, *others, *RE6_NUMBERS, "8000209", "8000210")))
        for _ in range(3):
            self.assertEqual([None, None], [self.lines.station_of(number) for number in (first, second)])
            self.assertEqual(S3_STATIONS[2:], [self.lines.station_of(number) for number in others])
            self.updates(lesson())

    def test_a_number_that_is_part_of_delfis_own_ids_is_never_learned_anew(self):
        for _ in range(3):
            self.updates(lesson(("8000101", *S3_NUMBERS[1:], *RE6_NUMBERS, "8000209", "8000210")))
        self.assertEqual("de:05314:8000101", self.lines.station_of("8000101"))

    def test_a_station_delfi_lists_twice_is_the_same_station(self):
        found, _, _ = self.updates(tram(["de:14627:1", "de:14627:2", "de:14627:3"], line="RB45", hour=11, minutes=(0, 10, 20)))
        self.assertEqual(["rb45-b"], list(found))

    def test_numbers_learned_from_a_wrong_train_do_not_turn_the_right_ones_away_for_good(self):
        # The first delivery has only a train the timetable lacks: nothing speaks against s3-a yet. What it would teach is wrong.
        found, _, _ = self.updates(tram(S3_NUMBERS, line="S3", hour=13, minutes=(10, 15, 20, 25, 28)))
        self.assertEqual(["s3-a"], list(found))
        right = [tram(S3_NUMBERS[:3], line="S3", day=f"2026-12-0{day}", hour=13, minutes=(30, 35, 40)) for day in (7, 8, 9)]
        self.updates(*right)
        found, counts, _ = self.updates(*right)
        self.assertEqual((["s3-b"], 3), (list(found), counts["matched"]))

    def test_the_platforms_a_journey_names_are_kept_by_trip_day_and_station(self):
        # The Bahndaten name the platform at nearly every call, with its sections; a call without one names none.
        _, _, platforms = self.updates(
            journey(
                "S3",
                estimated=[
                    call("2026-12-05T13:05:00+01:00", "2026-12-05T13:07:00+01:00", stop="8000002", platform="10 A-B"),
                    call("2026-12-05T13:10:00+01:00", "2026-12-05T13:12:00+01:00", stop="8000003"),
                    call("2026-12-05T13:20:00+01:00", kind="Arrival", stop="8000005", platform="3"),
                ],
            ),
            # Only its plan, as the Bahndaten list most journeys: still matched, so its platform is kept.
            journey("S3", estimated=[call(f"2026-12-05T13:{m}:00+01:00", platform="1") for m in (30, 35, 40)]),
        )
        self.assertEqual(
            {
                "s3-a": {"20261205": {"de:08111:2": [None, "10"], "de:08111:5": ["3", None]}},
                "s3-b": {"20261205": {"de:08111:1": [None, "1"], "de:08111:2": [None, "1"], "de:08111:3": [None, "1"]}},
            },
            platforms,
        )

    def test_a_station_a_trip_calls_at_twice_gets_no_platform(self):
        lines = siri.Lines()
        lines.trips["ring"] = ("S9", "daily", True, ("de:1:1", "de:1:2", "de:1:1"))
        calls = [siri.Call(600, 600, None, None, False, None, None, platform) for platform in ("1", "2 A-C", "3")]
        found = siri.platforms("ring", siri.Journey(DAY, "S9", False, calls), lines, [0, 1, 2])
        self.assertEqual({"de:1:2": [None, "2"]}, found)

    def test_a_track_loses_its_sections_but_keeps_its_own_letter(self):
        self.assertEqual(["10", "7", "6", "1a", "5 A", None], [siri.track(p) for p in ("10 A-B", "7A-D", "6 D - G", "1a", "5 A", None)])

    def test_an_incomplete_timetable_has_no_lines(self):
        folder = temporary.folder(self)
        with zipfile.ZipFile(folder / "delfi.gtfs.zip", "w") as timetable:
            timetable.writestr("stop_times.txt", "trip_id,stop_sequence\n")
        self.assertFalse(siri.read_lines(folder / "delfi.gtfs.zip"))
        self.assertFalse(siri.read_lines(folder / "absent.zip"))


class Clock:
    def __init__(self, now):
        self.now = now

    def __call__(self):
        return self.now


class StopAfterRound(threading.Event):
    """Ends keep_supplementing after its first round, whatever the round wrote."""

    def wait(self, timeout=None):
        return True


class SupplementTest(unittest.TestCase):
    """The GTFS-RT stream wins; SIRI fills in the trips it lacks, while its last delivery is recent enough."""

    def setUp(self):
        folder = temporary.folder(self)
        path = delfi_zip(folder)
        with zipfile.ZipFile(path) as timetable:
            self.trips = {"delfi": realtime.read_timetable(io.TextIOWrapper(timetable.open("stop_times.txt"), "utf-8-sig"))}
        self.clock = Clock(1_796_470_000)
        self.supplement = realtime.Supplement(
            str(path),
            self.trips["delfi"],
            [("bahn", "https://siri.test/bahn", True), ("vbb", "https://siri.test/vbb", False)],
            None,
            None,
            self.clock,
        )
        self.deliveries = {"https://siri.test/bahn": [], "https://siri.test/vbb": []}
        self.timeouts = []
        realtime_fetch = realtime.fetch

        def fetch(etag, url=None, certificate=None, authority=None, timeout=30):
            if url not in self.deliveries:
                return realtime_fetch(etag, url, certificate, authority, timeout)
            self.timeouts.append(timeout)
            delivered = self.deliveries[url].pop(0) if self.deliveries[url] else delivery()
            if isinstance(delivered, Exception):
                raise delivered
            # None stands for the server's "not modified".
            return delivered, "etag"

        self.addCleanup(setattr, realtime, "fetch", realtime_fetch)
        realtime.fetch = fetch

    def stream(self, *trips):
        return feed(self.clock.now, *(trip_update(trip) for trip in trips))

    def refresh_all(self):
        while due := self.supplement.waiting():
            for siri_feed in due:
                self.supplement.refresh(siri_feed)

    def kept(self, value):
        return [(realtime.trip_id(entity), stops(entity)[0]) for entity in entities(value["messages"]["delfi"])]

    def test_siri_adds_only_trips_the_stream_lacks_and_says_so_in_the_status(self):
        self.deliveries["https://siri.test/bahn"].append(
            delivery(
                S3_LATE,
                tram(S3_NUMBERS[:3], line="S3", hour=13, minutes=(30, 35, 40), late=1),
            )
        )
        self.assertTrue(self.supplement.waiting())
        self.refresh_all()
        self.assertFalse(self.supplement.waiting())
        value = self.supplement.merged(self.stream("s3-a"), self.trips)
        # The stream's s3-a (60 s at stop 3) stays; SIRI's s3-a is dropped, its s3-b added.
        self.assertEqual([("s3-a", (3, None, 60, None)), ("s3-b", (0, None, 60, None))], self.kept(value))
        self.assertEqual(
            {
                "journeys": 2,
                "matched": 2,
                "unknownLine": 0,
                "timesDoNotFit": 0,
                "stationsDoNotFit": 0,
                "ambiguous": 0,
                "domesticJourneys": 2,
                "matchedDomestic": 2,
                "planOnly": 0,
                "added": 1,
                "fetched": 1_796_470_000,
                "lastError": None,
            },
            value["siri"]["feeds"]["bahn"],
        )
        self.assertEqual(1, value["siri"]["added"])
        # The Mobilithek can take its time to start a delivery.
        self.assertEqual([realtime.SIRI_TIMEOUT] * 2, self.timeouts)

    def test_regional_deliveries_add_their_trips_and_the_earlier_feed_wins(self):
        self.deliveries["https://siri.test/bahn"].append(delivery(S3_LATE))
        self.deliveries["https://siri.test/vbb"].append(
            delivery(
                tram([f"de:11000:90010{n}" for n in range(1, 4)], line="U7", minutes=(2, 4, 6)),
                journey(
                    "S3",
                    estimated=[
                        call("2026-12-05T13:05:00+01:00", "2026-12-05T13:15:00+01:00", stop="de:08111:2"),
                        call("2026-12-05T13:10:00+01:00", "2026-12-05T13:20:00+01:00", stop="de:08111:3"),
                    ],
                ),
            )
        )
        self.refresh_all()
        value = self.supplement.merged(self.stream(), self.trips)
        # s3-a comes from the Bahndaten (90 s at its first stop), not from the VBB (10 min). For the VBB, which matches every mode,
        # the bus running as S3 at the same minutes and stations is the same journey listed twice, so it gets the update too.
        self.assertEqual(
            [("s3-a", (0, None, 90, None)), ("u7-a", (1, None, 120, None)), ("bus-s3", (1, None, 600, None))], self.kept(value)
        )
        self.assertEqual(
            (3, 1, 2), (value["siri"]["added"], value["siri"]["feeds"]["bahn"]["added"], value["siri"]["feeds"]["vbb"]["added"])
        )
        self.assertEqual(2, value["siri"]["feeds"]["vbb"]["matched"])

    def test_platforms_come_from_every_current_delivery_and_the_earlier_feed_wins(self):
        self.deliveries["https://siri.test/bahn"].append(
            delivery(journey("S3", estimated=[call("2026-12-05T13:05:00+01:00", stop="de:08111:2", platform="5")]))
        )
        self.deliveries["https://siri.test/vbb"].append(
            delivery(
                journey("S3", estimated=[call("2026-12-05T13:05:00+01:00", "2026-12-05T13:06:00+01:00", stop="de:08111:2", platform="6")]),
                tram([f"de:11000:90010{n}" for n in range(1, 4)], line="U7", minutes=(2, 4, 6)).replace(
                    "</EstimatedCall>", "<DeparturePlatformName>2</DeparturePlatformName></EstimatedCall>", 1
                ),
            )
        )
        self.refresh_all()
        # The stream has s3-a, but names no platforms: SIRI's still count. The VBB's S3 is the Bahndaten's (platform 5 wins) and
        # the bus running as S3 at its minutes and stations (see above).
        value = self.supplement.merged(self.stream("s3-a"), self.trips)
        self.assertEqual(
            {
                "s3-a": {"20261205": {"de:08111:2": [None, "5"]}},
                "bus-s3": {"20261205": {"de:08111:2": [None, "6"]}},
                "u7-a": {"20261205": {"de:11000:900101": [None, "2"]}},
            },
            value["platforms"],
        )
        self.assertEqual(3, value["siri"]["platformTrips"])
        self.clock.now += realtime.SIRI_STALE_AFTER + 1
        self.assertEqual({}, self.supplement.merged(self.stream(), self.trips)["platforms"])

    def test_a_failed_delivery_keeps_the_last_ones_updates_until_they_are_stale(self):
        self.deliveries["https://siri.test/bahn"] += [delivery(S3_LATE), OSError("connection reset")]
        self.refresh_all()
        self.clock.now += realtime.SIRI_INTERVAL
        self.assertTrue(self.supplement.waiting())
        self.refresh_all()
        value = self.supplement.merged(self.stream(), self.trips)
        self.assertEqual((1, "OSError: connection reset"), (value["siri"]["added"], value["siri"]["feeds"]["bahn"]["lastError"]))
        self.clock.now += realtime.SIRI_STALE_AFTER - realtime.SIRI_INTERVAL + 1
        self.assertEqual(
            (0, {"delfi": 0}),
            (
                self.supplement.merged(self.stream(), self.trips)["siri"]["added"],
                self.supplement.merged(self.stream(), self.trips)["tripUpdates"],
            ),
        )

    def test_an_unchanged_delivery_keeps_its_updates_current(self):
        self.deliveries["https://siri.test/bahn"] += [delivery(S3_LATE), None]
        self.refresh_all()
        self.clock.now += realtime.SIRI_INTERVAL
        self.refresh_all()
        # Past the first delivery's staleness, but the server has just said it still holds.
        self.clock.now += realtime.SIRI_STALE_AFTER - realtime.SIRI_INTERVAL + 1
        value = self.supplement.merged(self.stream(), self.trips)
        self.assertEqual((1, None), (value["siri"]["added"], value["siri"]["feeds"]["bahn"]["lastError"]))

    def test_a_slow_delivery_ages_from_its_arrival(self):
        self.deliveries["https://siri.test/bahn"].append(delivery(S3_LATE))
        fake_fetch = realtime.fetch

        def slow_fetch(etag, url=None, certificate=None, authority=None, timeout=30):
            self.clock.now += realtime.SIRI_TIMEOUT - 1
            return fake_fetch(etag, url, certificate, authority, timeout)

        realtime.fetch = slow_fetch
        self.supplement.refresh(self.supplement.feeds[0])
        self.clock.now += realtime.SIRI_STALE_AFTER
        self.assertEqual(1, self.supplement.merged(self.stream(), self.trips)["siri"]["added"])
        self.clock.now += 1
        self.assertEqual(0, self.supplement.merged(self.stream(), self.trips)["siri"]["added"])

    def test_each_delivery_is_written_as_soon_as_it_is_matched_and_an_unchanged_one_not_again(self):
        ready, written = threading.Event(), []
        ready.set()
        self.deliveries["https://siri.test/vbb"] += [delivery(), None]

        def write():
            written.append([feed.name for feed in self.supplement.feeds if feed.fetched is not None])

        realtime.keep_supplementing(self.supplement, StopAfterRound(), ready, write)
        self.assertEqual([["bahn"], ["bahn", "vbb"]], written)
        self.clock.now += realtime.SIRI_INTERVAL
        realtime.keep_supplementing(self.supplement, StopAfterRound(), ready, write)
        self.assertEqual([["bahn"], ["bahn", "vbb"], ["bahn", "vbb"]], written)

    def test_a_round_that_fails_does_not_end_the_rounds_and_says_why(self):
        rounds, written, stopped = [], [], threading.Event()

        def trip_lines():
            rounds.append(1)
            if len(rounds) == 1:
                raise MemoryError("stations")
            if len(rounds) == 3:
                stopped.set()
            return siri.Lines()

        self.supplement.trip_lines = trip_lines
        ready = threading.Event()
        ready.set()
        poll = realtime.SIRI_POLL
        realtime.SIRI_POLL = 0.01
        self.addCleanup(setattr, realtime, "SIRI_POLL", poll)
        realtime.keep_supplementing(self.supplement, stopped, ready, lambda: written.append(1))
        self.assertEqual(3, len(rounds))
        self.assertEqual(
            {"bahn": "MemoryError: stations", "vbb": "MemoryError: stations"},
            {name: status["lastError"] for name, status in self.supplement.merged(self.stream(), self.trips)["siri"]["feeds"].items()},
        )

    def test_a_cancelled_trip_counts_as_cancelled(self):
        self.deliveries["https://siri.test/bahn"].append(
            delivery(journey("S3", cancelled=True, estimated=[call(f"2026-12-05T13:{m}:00+01:00") for m in (30, 35, 40)]))
        )
        self.refresh_all()
        self.assertEqual({"delfi": 1}, self.supplement.merged(self.stream(), self.trips)["cancelledTrips"])

    def test_a_slow_supplement_does_not_hold_up_the_stream(self):
        path = temporary.folder(self) / "delfi.json"
        started, release = threading.Event(), threading.Event()

        class Slow:
            rounds = 0

            def waiting(self):
                return [("bahn", "https://siri.test/bahn", True)] if not self.rounds else []

            def refresh(self, feed):
                self.rounds += 1
                started.set()
                release.wait(10)

            def merged(self, body, trips):
                return realtime.split(body, trips)

        stream, fetched, again = self.stream("s3-a"), [], threading.Event()

        def fetch(*arguments, **keywords):
            fetched.append(1)
            if len(fetched) == 2:
                again.set()
            return stream, None

        realtime_fetch, interval = realtime.fetch, realtime.INTERVAL
        realtime.fetch, realtime.INTERVAL = fetch, 0.01
        self.addCleanup(setattr, realtime, "fetch", realtime_fetch)
        self.addCleanup(setattr, realtime, "INTERVAL", interval)
        stopped = threading.Event()
        fetching = threading.Thread(target=realtime.keep_fetching, args=(str(path), self.trips, stopped), kwargs={"supplement": Slow()})
        fetching.start()
        # The SIRI round starts after the stream's snapshot is written, and the stream is fetched again while the round still runs.
        self.assertTrue(started.wait(10))
        self.assertTrue(path.exists())
        self.assertTrue(again.wait(10))
        self.assertTrue(fetching.is_alive())
        stopped.set()
        release.set()
        fetching.join(10)
        self.assertFalse(fetching.is_alive())

    def test_a_stream_body_that_cannot_be_read_never_reaches_the_rounds(self):
        path = temporary.folder(self) / "delfi.json"
        bodies, rounds, stopped = [self.stream("s3-a")], [], threading.Event()
        supplement = self.supplement

        class Counting:
            feeds = supplement.feeds

            def waiting(self):
                rounds.append(1)
                if len(rounds) == 3:
                    stopped.set()
                return [supplement.feeds[0]]

            def refresh(self, feed):
                pass

            def merged(self, body, trips):
                return supplement.merged(body, trips)

        def fetch(*arguments, **keywords):
            return (bodies.pop(0) if bodies else b"broken"), None

        realtime_fetch, interval, poll = realtime.fetch, realtime.INTERVAL, realtime.SIRI_POLL
        realtime.fetch, realtime.INTERVAL, realtime.SIRI_POLL = fetch, 0.01, 0.01
        self.addCleanup(setattr, realtime, "fetch", realtime_fetch)
        self.addCleanup(setattr, realtime, "INTERVAL", interval)
        self.addCleanup(setattr, realtime, "SIRI_POLL", poll)
        fetching = threading.Thread(target=realtime.keep_fetching, args=(str(path), self.trips, stopped), kwargs={"supplement": Counting()})
        fetching.start()
        self.addCleanup(fetching.join, 10)
        self.addCleanup(stopped.set)
        # The broken body is told as the stream's error; the rounds go on merging the last good one.
        self.assertTrue(stopped.wait(10))
        fetching.join(10)
        self.assertEqual(3, len(rounds))
        self.assertTrue(Path(f"{path}.error").read_text().startswith("ValueError"))
        self.assertEqual({None}, {feed.error for feed in supplement.feeds})
        self.assertEqual(
            ["s3-a"],
            [realtime.trip_id(entity) for entity in entities(realtime.Snapshots(str(path.parent), clock=self.clock).message("delfi"))],
        )

    def test_a_release_without_lines_never_asks_for_siri(self):
        folder = temporary.folder(self)
        with zipfile.ZipFile(folder / "delfi.gtfs.zip", "w") as timetable:
            timetable.writestr("stop_times.txt", "trip_id,stop_sequence\n")
        supplement = realtime.Supplement(
            str(folder / "delfi.gtfs.zip"), self.trips["delfi"], [("bahn", "https://siri.test/bahn", True)], None, None, self.clock
        )
        self.assertFalse(supplement.waiting())


class SiriSourceTest(unittest.TestCase):
    """The whole way: the fetcher pulls both subscriptions with the client certificate and the server hands out one feed."""

    def test_the_delfi_feed_carries_the_streams_trips_and_siris_others(self):
        folder = temporary.folder(self)
        release, snapshots = folder / "release", folder / "snapshot"
        release.mkdir()
        snapshots.mkdir()
        delfi_zip(release)
        sources = Sources(
            folder,
            feed(1_796_470_000),
            feed(1_796_470_000, trip_update("s3-b")),
            delivery(
                S3_LATE.replace(
                    "<ExpectedDepartureTime>2026-12-05T13:07:00+01:00</ExpectedDepartureTime>",
                    "<ExpectedDepartureTime>2026-12-05T13:07:00+01:00</ExpectedDepartureTime><DeparturePlatformName>4</DeparturePlatformName>",
                )
            ),
            delivery(tram([f"de:11000:90010{n}" for n in range(1, 4)], line="U7", minutes=(2, 4, 6))),
        )
        self.addCleanup(sources.close)
        fetch_once(release, snapshots)
        # The stream, the Bahndaten and every region.
        self.assertEqual([True] * (2 + len(realtime.DELFI_SIRI_REGIONS)), [secure for secure, _, _ in sources.requests])
        self.assertEqual({"client.machine.test"}, {subject["commonName"] for _, _, subject in sources.requests})
        server = realtime.Snapshots(str(snapshots), clock=lambda: 1_796_470_060)
        self.assertEqual(["s3-b", "s3-a", "u7-a"], [realtime.trip_id(entity) for entity in entities(server.message("delfi"))])
        # The platforms the gateway asks for by trip, over HTTP as in production.
        http = realtime.Server(("127.0.0.1", 0), realtime.handler(server))
        self.addCleanup(http.server_close)
        threading.Thread(target=http.serve_forever, kwargs={"poll_interval": 0.05}, daemon=True).start()
        self.addCleanup(http.shutdown)
        with urllib.request.urlopen(f"http://127.0.0.1:{http.server_port}/platforms?trip=s3-a&trip=nowhere") as response:
            self.assertEqual({"s3-a": {"20261205": {"de:08111:2": [None, "4"]}}}, json.load(response))
        status = server.status()
        self.assertEqual((True, {"delfi": 3}), (status["fresh"], status["tripUpdates"]))
        siri_status = status["sources"]["delfi"]["siri"]
        self.assertEqual(
            {
                "journeys": 1,
                "matched": 1,
                "unknownLine": 0,
                "timesDoNotFit": 0,
                "stationsDoNotFit": 0,
                "ambiguous": 0,
                "domesticJourneys": 1,
                "matchedDomestic": 1,
                "planOnly": 0,
                "added": 1,
                "lastError": None,
            },
            {key: value for key, value in siri_status["feeds"]["bahn"].items() if key != "fetched"},
        )
        self.assertEqual((2, 1), (siri_status["added"], siri_status["feeds"]["vbb"]["added"]))
        # The other regions answered 404: said in their status, nothing else holds up.
        self.assertTrue(siri_status["feeds"]["nord"]["lastError"].startswith("HTTPError"))


if __name__ == "__main__":
    unittest.main()
