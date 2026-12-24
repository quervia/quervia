"""Days whose service comes from the VRS instead of DELFI, on small made-up feeds: what runs on which day afterwards."""

import csv
import io
import sys
import unittest
import zipfile
from datetime import date, datetime, timedelta
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import realtime
import siri
import temporary
from pipeline import Rejected, feeds, sources, special_days
from release_inputs import gtfs
from test_siri import delivery, tram

TODAY = date(2026, 12, 28)
HBF, MARKT, DOM, NEW = "de:05314:61101:1:1", "de:05314:61102:1:1", "de:05315:11201:1:1", "de:05314:61101:9:9"
STOPS = {HBF: "Bonn Hbf", MARKT: "Bonn Markt", DOM: "Köln Dom"}
AGENCIES = {"db": "DB Fernverkehr AG", "swb": "Stadtwerke Bonn", "kvb": "Kölner VB", "else": "Nahverkehr Anderswo"}
VRS_AGENCIES = {name: special_days.OPERATORS[AGENCIES[name]].vrs for name in ("swb", "kvb")}
TRAM_61, TRAM_66, TAXI, ONE, FIVE = "de:vrs:1:61", "de:vrs:1:66", "de:vrs:1:650", "de:vrs:2:1", "de:vrs:2:5"
FOREVER = ("20261201", "20270331")
DAILY = {"daily": FOREVER}


def clock(minutes):
    return f"{minutes // 60:02}:{minutes % 60:02}:00"


def every(first, count, step=10):
    return [first + step * number for number in range(count)]


def feed(agencies, routes, trips, services, dates=(), stops=STOPS, first_sequence=1):
    """trips: (route, service, stop ids, departures in minutes); a ride takes 5 minutes from stop to stop."""
    numbered = [(f"{service}-{route}-{at}", route, service, places, at) for route, service, places, times in trips for at in times]
    return {
        "agency.txt": "agency_id,agency_name\n" + "".join(f"{key},{name}\n" for key, name in agencies.items()),
        "stops.txt": "stop_id,stop_name,stop_lat,stop_lon\n" + "".join(f"{stop},{name},50.7,7.1\n" for stop, name in stops.items()),
        "routes.txt": "route_id,agency_id,route_short_name,route_long_name,route_type\n"
        + "".join(f"{route},{agency},{line},,{kind}\n" for route, agency, line, kind in routes),
        "trips.txt": "route_id,service_id,trip_id,trip_headsign\n"
        + "".join(f"{route},{service},{trip},Ziel\n" for trip, route, service, *_ in numbered),
        "stop_times.txt": "trip_id,arrival_time,departure_time,stop_id,stop_sequence\n"
        + "".join(
            f"{trip},{clock(at + 5 * index)},{clock(at + 5 * index)},{stop},{index + first_sequence}\n"
            for trip, _, _, places, at in numbered
            for index, stop in enumerate(places)
        ),
        "calendar.txt": f"service_id,{','.join(feeds.WEEKDAYS)},start_date,end_date\n"
        + "".join(f"{service},1,1,1,1,1,1,1,{first},{last}\n" for service, (first, last) in services.items()),
        "calendar_dates.txt": "service_id,date,exception_type\n" + "".join(f"{service},{day},{kind}\n" for service, day, kind in dates),
    }


# Bonn as DELFI has it: every day the same, the last tram after midnight, one service shared with an operator elsewhere.
DELFI = {
    "agencies": AGENCIES,
    "routes": [
        ("ice", "db", "ICE 1", "101"),
        (f"{TRAM_61}_0", "swb", "61", "0"),
        (f"{TRAM_66}_0", "swb", "66", "0"),
        (f"{TAXI}_715", "swb", "650", "715"),
        (f"{ONE}_0", "kvb", "1", "0"),
        (f"{FIVE}_0", "kvb", "5", "0"),
        ("x", "else", "61", "0"),
    ],
    "trips": [
        ("ice", "daily", (HBF, DOM), [600]),
        (f"{TRAM_61}_0", "daily", (HBF, MARKT), [480, 490, 500, 1470]),
        (f"{TRAM_66}_0", "daily", (HBF, MARKT), [485, 495]),
        (f"{TAXI}_715", "daily", (HBF, MARKT), [700]),
        (f"{ONE}_0", "daily", (DOM, HBF), every(300, 60)),
        (f"{FIVE}_0", "daily", (DOM, HBF), every(305, 60)),
        ("x", "daily", (DOM, MARKT), [480]),
    ],
    "services": DAILY,
}
# The VRS: the same, but on New Year's Eve the 61 pauses from the evening on and the night line N3 runs, from a platform of its own.
VRS = {
    "agencies": VRS_AGENCIES,
    "routes": [
        (TRAM_61, "swb", "61", "0"),
        (TRAM_66, "swb", "66", "0"),
        ("de:vrs:1:N3", "swb", "N3", "3"),
        (ONE, "kvb", "1", "0"),
        (FIVE, "kvb", "5", "0"),
    ],
    "trips": [
        (TRAM_61, "normal", (HBF, MARKT), [480, 490, 500, 1470]),
        (TRAM_61, "eve", (HBF, MARKT), [483, 493, 503]),
        ("de:vrs:1:N3", "eve", (NEW, MARKT), [1510]),
        (TRAM_66, "daily", (HBF, MARKT), [485, 495]),
        (ONE, "daily", (DOM, HBF), every(300, 60)),
        (FIVE, "daily", (DOM, HBF), every(305, 60)),
    ],
    "services": {**DAILY, "normal": FOREVER},
    "dates": [("normal", "20261231", 2), ("eve", "20261231", 1)],
    "stops": {**STOPS, NEW: "Bonn, Hauptbahnhof"},
}


class SpecialDaysTest(unittest.TestCase):
    def setUp(self):
        self.folder = temporary.folder(self)

    def built(self, delfi=None, vrs=None, modified="Mon, 28 Dec 2026 01:29:00 GMT", raw=None):
        """Builds DELFI's feed for the release as the pipeline does; vrs False: no file. Returns the report."""
        (self.folder / "delfi.zip").write_bytes(gtfs(feed(**{**DELFI, **(delfi or {})})))
        (self.folder / "vrs.zip").unlink(missing_ok=True)
        if vrs is not False:
            (self.folder / "vrs.zip").write_bytes(raw or gtfs(feed(**{**VRS, **(vrs or {})})))
        patch = special_days.prepare(self.folder, TODAY, {"vrs.zip": {"lastModified": modified}})
        feeds.delfi_feed(self.folder / "delfi.zip", self.folder / "delfi.gtfs.zip", patch)
        return patch.report

    def table(self, name):
        with zipfile.ZipFile(self.folder / "delfi.gtfs.zip") as kept:
            return list(csv.DictReader(io.TextIOWrapper(kept.open(name), "utf-8", newline="")))

    def running(self, day, *lines):
        """(line, first departure, trip id) of what runs on a service day, by the calendar the planner reads."""
        at = datetime.strptime(day, "%Y%m%d").date()
        services = {
            row["service_id"]
            for row in self.table("calendar.txt")
            if row["start_date"] <= day <= row["end_date"] and row[feeds.WEEKDAYS[at.weekday()]] == "1"
        }
        for row in self.table("calendar_dates.txt"):
            if row["date"] == day:
                (services.add if row["exception_type"] == "1" else services.discard)(row["service_id"])
        routes = {row["route_id"]: (row["agency_id"], row["route_short_name"]) for row in self.table("routes.txt")}
        starts = {}
        for row in self.table("stop_times.txt"):
            starts.setdefault(row["trip_id"], row["departure_time"][:5])
        found = [
            (*routes[row["route_id"]], starts[row["trip_id"]], row["trip_id"])
            for row in self.table("trips.txt")
            if row["service_id"] in services
        ]
        return sorted((line, start, trip) for agency, line, start, trip in found if agency in ("swb", "kvb") and line in lines)

    def times(self, day, *lines):
        return [(line, start) for line, start, _ in self.running(day, *lines)]

    def test_new_years_eve_runs_as_the_vrs_says_and_the_days_around_it_as_before(self):
        report = self.built()
        normal = [("61", "08:00"), ("61", "08:10"), ("61", "08:20"), ("61", "24:30")]
        self.assertEqual([("61", "08:03"), ("61", "08:13"), ("61", "08:23"), ("N3", "25:10")], self.times("20261231", "61", "N3"))
        for day in ("20261224", "20261230", "20270101", "20270107"):
            self.assertEqual(normal, self.times(day, "61", "N3"), day)
        self.assertEqual({"Stadtwerke Bonn": ["20261231"]}, {operator: list(days) for operator, days in report["replaced"].items()})
        self.assertEqual((4, 4), tuple(report["replaced"]["Stadtwerke Bonn"]["20261231"][key] for key in ("delfiTrips", "vrsTrips")))

    def test_the_last_trip_after_midnight_belongs_to_the_day_it_started_on_and_runs_once(self):
        """24:30 of 30 December runs in the first hour of the 31st and stays; that of the 31st goes with its day."""
        self.built()
        self.assertEqual([1, 0, 1], [self.times(day, "61").count(("61", "24:30")) for day in ("20261230", "20261231", "20270101")])
        self.assertEqual([0, 1, 0], [self.times(day, "N3").count(("N3", "25:10")) for day in ("20261230", "20261231", "20270101")])

    def test_lines_both_feeds_agree_on_and_on_demand_buses_keep_delfis_trips(self):
        self.built()
        kept = self.running("20261231", "66", "650", "1", "5")
        self.assertEqual(2 + 1 + 60 + 60, len(kept))
        self.assertFalse([trip for *_, trip in kept if trip.startswith("vrs-")])

    def test_another_operator_on_the_same_service_is_not_touched(self):
        self.built()
        self.assertEqual("daily", next(row["service_id"] for row in self.table("trips.txt") if row["route_id"] == "x"))
        self.assertNotIn(("daily", "20261231"), {(row["service_id"], row["date"]) for row in self.table("calendar_dates.txt")})

    def test_exceptions_delfi_already_has_still_hold_for_the_changed_service(self):
        self.built(delfi={"dates": [("daily", "20270106", 2)]})
        self.assertEqual([], self.times("20270106", "61"))
        self.assertEqual(4, len(self.times("20270107", "61")))

    def test_trips_from_the_vrs_run_on_delfis_line_and_stops_and_bring_a_platform_delfi_lacks(self):
        self.built()
        routes = {row["trip_id"]: row["route_id"] for row in self.table("trips.txt")}
        self.assertEqual({f"{TRAM_61}_0"}, {routes[trip] for *_, trip in self.running("20261231", "61")})
        self.assertEqual({"swb"}, {row["agency_id"] for row in self.table("routes.txt") if row["route_short_name"] == "N3"})
        # Named like the station's other platforms, not as the VRS writes it.
        self.assertEqual(["Bonn Hbf"], [row["stop_name"] for row in self.table("stops.txt") if row["stop_id"] == NEW])
        self.assertEqual(len(STOPS) + 1, len(self.table("stops.txt")))

    def test_a_line_delfi_lost_comes_back_but_on_a_normal_day_its_other_lines_keep_their_trips_and_realtime(self):
        """From 1 January DELFI lacks line 1; the VRS has it, and on line 5 ten trips more."""
        delfi = [trip if trip[0] != f"{ONE}_0" else (trip[0], "december", *trip[2:]) for trip in DELFI["trips"]]
        vrs = [trip if trip[0] != FIVE else (*trip[:3], every(305, 70)) for trip in VRS["trips"]]
        report = self.built({"trips": delfi, "services": {**DAILY, "december": ("20261201", "20261231")}}, {"trips": vrs})
        self.assertEqual([60, 60], [len(self.times(day, "1")) for day in ("20261230", "20270104")])
        on_five = self.running("20270104", "5")
        self.assertEqual((60, []), (len(on_five), [trip for *_, trip in on_five if trip.startswith("vrs-")]))
        self.assertEqual(70, len(self.times("20270101", "5")))
        self.assertEqual(
            ("DELFI lacks line 1", ["1"]), tuple(report["replaced"]["Kölner VB"]["20270104"][key] for key in ("reason", "lines"))
        )

    def test_a_line_delfi_has_under_another_operator_is_not_lost_and_does_not_run_twice(self):
        routes = [route if route[2] != "1" else (route[0], "else", *route[2:]) for route in DELFI["routes"]]
        report = self.built({"routes": routes})
        self.assertNotIn("Kölner VB", report["replaced"])
        for day in ("20261231", "20270104"):
            self.assertEqual([], [trip for *_, trip in self.running(day, "1") if trip.startswith("vrs-")], day)
            self.assertEqual(60, len(self.times(day, "5")), day)

    def test_without_a_usable_vrs_feed_delfis_timetable_stays_as_it_is_and_the_report_says_why(self):
        whole = gtfs(feed(**VRS))
        no_times = {**feed(**VRS), "stop_times.txt": "trip_id,arrival_time,departure_time,stop_id,stop_sequence\n"}
        cases = {
            "not downloaded": {"vrs": False},
            "unreadable": {"raw": whole[: len(whole) // 2]},
            "no times": {"raw": gtfs(no_times)},
            "no item named": {"raw": gtfs({name: text for name, text in feed(**VRS).items() if name != "trips.txt"})},
            "too old": {"modified": "Sun, 13 Dec 2026 01:29:00 GMT"},
        }
        feeds_built = set()
        for reason, options in cases.items():
            with self.subTest(reason):
                report = self.built(**options)
                self.assertRegex(report["problem"], reason)
                self.assertIn(f"Timetable check: {report['problem']}", special_days.report_lines(report))
                self.assertEqual(4, len(self.times("20261231", "61")))
                feeds_built.add((self.folder / "delfi.gtfs.zip").stat().st_size)
        feeds.delfi_feed(self.folder / "delfi.zip", self.folder / "plain.zip")
        self.assertEqual({(self.folder / "plain.zip").stat().st_size}, feeds_built)

    def test_a_day_with_far_fewer_trips_in_the_vrs_is_a_gap_of_its_feed_and_stays_delfis(self):
        report = self.built(vrs={"trips": [trip for trip in VRS["trips"] if trip[0] not in (ONE, FIVE)]})
        self.assertEqual(
            [f"Kölner VB {day}: VRS has 0 trips, DELFI 120; kept DELFI's" for day in ("20261231", "20270101")], report["refused"]
        )
        self.assertEqual(120, len(self.times("20261231", "1", "5")))

    def test_operators_without_a_trip_on_a_day_they_usually_run_are_reported(self):
        trips = [*DELFI["trips"], ("x", "gone", (DOM, MARKT), every(300, 100, 5))]
        trips = [trip for trip in trips if trip[:2] != ("x", "daily")]
        report = self.built({"trips": trips, "services": {**DAILY, "gone": FOREVER}, "dates": [("gone", "20261231", 2)]})
        self.assertEqual({"Nahverkehr Anderswo": ["20261231"]}, report["vanished"])
        self.assertIn("Timetable check: Nahverkehr Anderswo has no trips on 20261231", special_days.report_lines(report))
        # One that never runs on Thursdays is not missing on one.
        thursdays = [("gone", (date(2026, 12, 3) + timedelta(days=7 * week)).strftime("%Y%m%d"), 2) for week in range(17)]
        self.assertEqual({}, self.built({"trips": trips, "services": {**DAILY, "gone": FOREVER}, "dates": thursdays})["vanished"])

    def test_operators_that_differ_from_the_vrs_more_than_usual_are_reported_and_left_alone(self):
        """An operator nobody compared yet: half its trips are missing in the VRS every day, and on New Year's Eve nearly all."""
        route = "de:vrs:3:900"
        delfi = {
            "agencies": {**AGENCIES, "town": "Stadtverkehr"},
            "routes": [*DELFI["routes"], (f"{route}_3", "town", "900", "3")],
            "trips": [*DELFI["trips"], (f"{route}_3", "daily", (HBF, MARKT), every(300, 120, 5))],
        }
        vrs = {
            "agencies": {**VRS_AGENCIES, "town": "Stadtverkehr GmbH"},
            "routes": [*VRS["routes"], (route, "town", "900", "3")],
            "trips": [*VRS["trips"], (route, "normal", (HBF, MARKT), every(300, 60)), (route, "eve", (HBF, MARKT), every(300, 10))],
        }
        report = self.built(delfi, vrs)
        self.assertEqual({"Stadtverkehr": {"20261231": [120, 10]}}, report["deviating"])
        self.assertIn("Timetable check: Stadtverkehr differs between DELFI and VRS on 20261231 (120/10)", special_days.report_lines(report))
        self.assertNotIn("Stadtverkehr", report["replaced"])

    def test_realtime_reaches_a_trip_from_the_vrs_on_its_day(self):
        self.built()
        lines = siri.read_lines(self.folder / "delfi.gtfs.zip")
        with zipfile.ZipFile(self.folder / "delfi.gtfs.zip") as kept:
            timetable = realtime.read_timetable(io.TextIOWrapper(kept.open("stop_times.txt"), "utf-8"))
        late = delivery(tram((HBF, MARKT), day="2026-12-31", line="61", minutes=(3, 8), hour="08"))
        found, counts, _ = siri.trip_updates(late, lines, timetable.planned, rail=False)
        self.assertEqual((1, 1), (counts["journeys"], counts["matched"]))
        self.assertEqual([next(trip for _, start, trip in self.running("20261231", "61") if start == "08:03")], list(found))


class OptionalDownloadTest(unittest.TestCase):
    def test_a_release_is_built_without_the_vrs_when_its_download_fails_but_not_without_delfi(self):
        folder = temporary.folder(self)
        failing = "vrs.zip"

        def download(url, target, attempts=5):
            if target.name == failing:
                target.with_suffix(".zip.download").write_bytes(b"half")
                raise Rejected(f"{url}: received 4 of 9 bytes")
            target.write_bytes(b"whole")

        with mock.patch.object(sources, "download", download), mock.patch.object(sources, "CHECKSUMMED", ()):
            recorded = sources.download_all(folder, "delfi")
            self.assertEqual({"search.jsonl.zst", "gtfs-de-fv.zip", "delfi.zip", "germany.osm.pbf"}, set(recorded))
            self.assertEqual(set(recorded), {path.name for path in folder.iterdir()})
            failing = "delfi.zip"
            with self.assertRaises(Rejected):
                sources.download_all(folder, "delfi")


if __name__ == "__main__":
    unittest.main()
