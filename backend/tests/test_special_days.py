"""Days whose service comes from the VRS instead of DELFI, on small made-up feeds: what runs on which day afterwards."""

import contextlib
import csv
import io
import re
import shutil
import sys
import threading
import time
import unittest
import zipfile
from datetime import date, datetime, timedelta
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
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


def encrypted(feed):
    """The feed with every member marked as encrypted, in its own header and in the archive's directory."""
    marked = bytearray(feed)
    for signature, flags in ((b"PK\x03\x04", 6), (b"PK\x01\x02", 8)):
        for found in re.finditer(re.escape(signature), feed):
            marked[found.start() + flags] |= 1
    return bytes(marked)


def table(header, rows):
    text = io.StringIO()
    csv.writer(text, lineterminator="\n").writerows([header.split(","), *rows])
    return text.getvalue()


def feed(agencies, routes, trips, services, dates=(), stops=STOPS, platforms=None):
    """trips: (route, service, stop ids, departures in minutes); a ride takes 5 minutes from stop to stop."""
    numbered = [
        (f"{service}-{route}-{places[0]}-{at}", route, service, places, at) for route, service, places, times in trips for at in times
    ]
    platforms = platforms or {}
    return {
        "agency.txt": table("agency_id,agency_name", agencies.items()),
        "stops.txt": table(
            "stop_id,stop_name,stop_lat,stop_lon,platform_code",
            [(stop, name, 50.7, 7.1, platforms.get(stop, "")) for stop, name in stops.items()],
        ),
        "routes.txt": table(
            "route_id,agency_id,route_short_name,route_long_name,route_type", [(*route[:3], "", route[3]) for route in routes]
        ),
        "trips.txt": table(
            "route_id,service_id,trip_id,trip_headsign", [(route, service, trip, "Ziel") for trip, route, service, *_ in numbered]
        ),
        "stop_times.txt": table(
            "trip_id,arrival_time,departure_time,stop_id,stop_sequence",
            [
                (trip, clock(at + 5 * index), clock(at + 5 * index), stop, index + 1)
                for trip, _, _, places, at in numbered
                for index, stop in enumerate(places)
            ],
        ),
        "calendar.txt": table(
            f"service_id,{','.join(feeds.WEEKDAYS)},start_date,end_date",
            [(service, *"1111111", first, last) for service, (first, last) in services.items()],
        ),
        "calendar_dates.txt": table("service_id,date,exception_type", dates),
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
        return self.release({"vrs.zip": {"lastModified": modified}})

    def release(self, sources):
        patch = special_days.prepare(self.folder, TODAY, sources)
        with zipfile.ZipFile(self.folder / "delfi.zip") as delfi:
            shutil.copyfile(self.folder / "delfi.zip", self.folder / "source.zip")
            (self.folder / "gtfs-de-fv.zip").write_bytes(gtfs({name: delfi.read(name) for name in delfi.namelist()}))
        feeds.whole_feeds(self.folder, sources, TODAY, "delfi", patch)
        return patch.report

    def assert_plain_delfi(self):
        feeds.delfi_feed(self.folder / "source.zip", self.folder / "plain.zip")
        with zipfile.ZipFile(self.folder / "delfi.gtfs.zip") as built, zipfile.ZipFile(self.folder / "plain.zip") as plain:
            self.assertEqual({name: plain.read(name) for name in plain.namelist()}, {name: built.read(name) for name in built.namelist()})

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

    def first_stop(self, trip):
        return next(row["stop_id"] for row in self.table("stop_times.txt") if row["trip_id"] == trip)

    def reported(self, stops, line, minutes):
        """The trips that a report of a late tram at 08:mm on New Year's Eve reaches."""
        lines = siri.read_lines(self.folder / "delfi.gtfs.zip")
        with zipfile.ZipFile(self.folder / "delfi.gtfs.zip") as kept:
            timetable = realtime.read_timetable(io.TextIOWrapper(kept.open("stop_times.txt"), "utf-8"))
        late = delivery(tram(stops, day="2026-12-31", line=line, minutes=minutes, hour="08"))
        return list(siri.trip_updates(late, lines, timetable.planned, rail=False)[0])

    def test_new_years_eve_runs_as_the_vrs_says_and_the_days_around_it_as_before(self):
        report = self.built()
        normal = [("61", "08:00"), ("61", "08:10"), ("61", "08:20"), ("61", "24:30")]
        self.assertEqual([("61", "08:03"), ("61", "08:13"), ("61", "08:23"), ("N3", "25:10")], self.times("20261231", "61", "N3"))
        for day in ("20261224", "20261230", "20270101", "20270107"):
            self.assertEqual(normal, self.times(day, "61", "N3"), day)
        self.assertEqual({"Stadtwerke Bonn": ["20261231"]}, {operator: list(days) for operator, days in report["replaced"].items()})
        self.assertEqual((4, 4), tuple(report["replaced"]["Stadtwerke Bonn"]["20261231"][key] for key in ("removed", "added")))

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
        self.built(vrs={"platforms": {NEW: "9"}})
        routes = {row["trip_id"]: row["route_id"] for row in self.table("trips.txt")}
        self.assertEqual({f"{TRAM_61}_0"}, {routes[trip] for *_, trip in self.running("20261231", "61")})
        self.assertEqual({"swb"}, {row["agency_id"] for row in self.table("routes.txt") if row["route_short_name"] == "N3"})
        # Named like the station's other platforms, not as the VRS writes it.
        added = [row for row in self.table("stops.txt") if row["stop_id"] == NEW]
        self.assertEqual(
            [("Bonn Hbf", "50.7", "7.1", "9")],
            [(row["stop_name"], row["stop_lat"], row["stop_lon"], row["platform_code"]) for row in added],
        )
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
        unnumbered = re.sub(r",\d+\n", ",\n", feed(**VRS)["stop_times.txt"])
        dates = feed(**VRS)["calendar_dates.txt"]
        taken = ("x", "vrs-on-1", (DOM, MARKT), [900])
        no_times = {**feed(**VRS), "stop_times.txt": "trip_id,arrival_time,departure_time,stop_id,stop_sequence\n"}
        cases = {
            "not downloaded": {"vrs": False},
            "not a zip file": {"raw": whole[: len(whole) // 2]},
            "encrypted": {"raw": encrypted(whole)},
            "no two stops": {"raw": gtfs(no_times)},
            "invalid literal": {"raw": gtfs({**feed(**VRS), "stop_times.txt": unnumbered})},
            "out of order": {"raw": gtfs({**feed(**VRS), "stop_times.txt": unnumbered.replace(",\n", ",1\n")})},
            "could not convert string": {"raw": gtfs({**feed(**VRS), "stops.txt": feed(**VRS)["stops.txt"].replace("50.7", "Markt")})},
            "start with vrs-": {"delfi": {"services": {**DAILY, "vrs-on-1": FOREVER}, "trips": [*DELFI["trips"], taken]}},
            "no item named": {"raw": gtfs({name: text for name, text in feed(**VRS).items() if name != "trips.txt"})},
            "calendar_dates.txt has no date": {"raw": gtfs({**feed(**VRS), "calendar_dates.txt": dates.replace(",date,", ",day,")})},
            "unknown date or type '2026-12-31'": {
                "raw": gtfs({**feed(**VRS), "calendar_dates.txt": dates.replace("20261231", "2026-12-31")})
            },
            "too old": {"modified": "Sun, 13 Dec 2026 01:29:00 GMT"},
        }
        for reason, options in cases.items():
            with self.subTest(reason):
                report = self.built(**options)
                self.assertRegex(report["problem"], reason)
                self.assertIn(f"Timetable check: {report['problem']}", special_days.report_lines(report))
                self.assert_plain_delfi()

    def test_a_delfi_feed_that_cannot_take_the_changes_is_built_without_them(self):
        """DELFI names its lines in route_long_name alone, which the planner accepts."""
        routes = table("route_id,agency_id,route_long_name,route_type", DELFI["routes"])
        (self.folder / "delfi.zip").write_bytes(gtfs({**feed(**DELFI), "routes.txt": routes}))
        (self.folder / "vrs.zip").write_bytes(gtfs(feed(**VRS)))
        report = self.release({})
        self.assertRegex(report["problem"], "route_short_name.*every operator keeps DELFI's timetable")
        self.assertNotIn("replaced", report)
        self.assert_plain_delfi()

    def test_a_vrs_feed_that_lost_trips_or_routes_is_not_used(self):
        whole = feed(**VRS)
        lost_trip = re.sub(r"[^\n]*,eve-de:vrs:1:N3-[^\n]*\n", "", whole["trips.txt"])
        lost_route = re.sub(r"de:vrs:1:N3,[^\n]*\n", "", whole["routes.txt"])
        for name, text, reason in (
            ("trips.txt", lost_trip, "1 trips with stop times are missing in trips.txt"),
            ("routes.txt", lost_route, "1 trips run on routes missing in routes.txt"),
        ):
            with self.subTest(name):
                self.assertNotEqual(whole[name], text)
                self.assertRegex(self.built(raw=gtfs({**whole, name: text}))["problem"], reason)
                self.assert_plain_delfi()

    def test_a_vrs_feed_with_trips_of_a_service_its_calendar_lost_is_not_used(self):
        """What is left of the service: nothing, or only the days it does not run on."""
        whole = feed(**VRS)
        for service in ("daily", "normal"):
            with self.subTest(service):
                calendar = re.sub(rf"\n{service},[^\n]*", "", whole["calendar.txt"])
                self.assertNotEqual(whole["calendar.txt"], calendar)
                report = self.built(raw=gtfs({**whole, "calendar.txt": calendar}))
                self.assertRegex(report["problem"], "1 services with trips are missing in the calendar")
                self.assert_plain_delfi()

    def test_a_vrs_feed_with_an_impossible_span_in_its_calendar_is_not_used(self):
        for first, last in (("20261301", "20270331"), ("20261201", "2027-03-31"), ("20270331", "20261201")):
            with self.subTest(first=first, last=last):
                report = self.built(vrs={"services": {**VRS["services"], "daily": (first, last)}})
                self.assertRegex(report["problem"], f"calendar.txt has service daily run from '{first}' to '{last}'")
                self.assert_plain_delfi()

    def test_a_day_with_a_service_that_has_no_trip_in_the_vrs_feed_stays_delfis(self):
        """The night line is gone from every table but the calendar. The other days are not in doubt."""
        report = self.built(vrs={"dates": [*VRS["dates"], ("night", "20261231", 1)]})
        reason = "the VRS feed has no trips for service night of that day; kept DELFI's"
        self.assertEqual([f"{operator} 20261231: {reason}" for operator in ("Stadtwerke Bonn", "Kölner VB")], report["refused"])
        self.assertIn(f"Timetable check: Stadtwerke Bonn 20261231: {reason}", special_days.report_lines(report))
        self.assertEqual([("61", "08:00"), ("61", "08:10"), ("61", "08:20"), ("61", "24:30")], self.times("20261231", "61", "N3"))

    def test_a_result_that_lacks_trips_of_the_vrs_or_keeps_others_stays_delfis(self):
        exchange = special_days.exchange

        def forgetful(kept):
            """The exchange, but the first trip of Bonn's day is forgotten among those that go (0) or come (1)."""

            def changed(*sides):
                trips = exchange(*sides)
                trips[kept].get(("Stadtwerke Bonn", "20261231"), [None]).pop(0)
                return trips

            return changed

        for kept, reason in ((0, "0 trips of the VRS are missing and 1 it does not have are left"), (1, "1 trips of the VRS are missing")):
            with self.subTest(reason), mock.patch.object(special_days, "exchange", forgetful(kept)):
                self.assertRegex("\n".join(self.built()["refused"]), f"Stadtwerke Bonn 20261231: {reason}")
                self.assertEqual([("61", "08:00"), ("61", "08:10"), ("61", "08:20"), ("61", "24:30")], self.times("20261231", "61", "N3"))

    def test_a_feed_that_unpacks_to_more_than_expected_is_not_read(self):
        with mock.patch.object(special_days, "VRS_MAX_BYTES", 1000):
            self.assertRegex(self.built()["problem"], "unpacks to more than 1000 bytes")
        self.assertEqual(4, len(self.times("20261231", "61")))

    def test_a_line_with_a_new_route_id_in_one_feed_does_not_run_twice(self):
        routes = [route if route[2] != "1" else (f"{ONE}00", *route[1:]) for route in VRS["routes"]]
        trips = [trip if trip[0] != ONE else (f"{ONE}00", *trip[1:3], [trip[3][0] + 1, *trip[3][1:]]) for trip in VRS["trips"]]
        self.built(vrs={"routes": routes, "trips": trips})
        for day in ("20261230", "20261231", "20270104"):
            self.assertEqual(60, len(self.times(day, "1")), day)
        new = next(trip for _, start, trip in self.running("20261231", "1") if start == "05:01")
        self.assertEqual([f"{ONE}_0"], [row["route_id"] for row in self.table("trips.txt") if row["trip_id"] == new])

    def test_trips_from_the_vrs_keep_their_line_name_where_delfi_gives_the_same_route_another(self):
        routes = [*DELFI["routes"], ("de:vrs:1:N3_3", "swb", "E", "3")]
        self.built(
            {"routes": routes, "trips": [*DELFI["trips"], ("de:vrs:1:N3_3", "daily", (HBF, MARKT), [900])]},
            {
                "routes": [*VRS["routes"], ("de:vrs:1:E", "swb", "E", "3")],
                "trips": [*VRS["trips"], ("de:vrs:1:E", "daily", (HBF, MARKT), [900])],
            },
        )
        self.assertEqual([("E", "15:00"), ("N3", "25:10")], self.times("20261231", "E", "N3"))

    def with_line_63(self, usual, eve):
        """DELFI's line 63 runs ten times a day; the VRS has it at the usual times, on New Year's Eve at those of eve."""
        delfi = {
            "routes": [*DELFI["routes"], ("de:vrs:1:63_0", "swb", "63", "0")],
            "trips": [*DELFI["trips"], ("de:vrs:1:63_0", "daily", (HBF, MARKT), every(600, 10))],
        }
        line = ("de:vrs:1:63", "swb", "63", "0")
        trips = [(line[0], "normal", (HBF, MARKT), usual), (line[0], "eve", (HBF, MARKT), eve)]
        return self.built(delfi, {"routes": [*VRS["routes"], line], "trips": [*VRS["trips"], *trips]})

    def test_a_line_the_vrs_always_has_few_trips_of_keeps_all_of_delfis_and_the_others_change(self):
        """As Bonn's line 63 on Christmas Eve; one of the few trips leaves two minutes earlier in the VRS and must not run too."""
        report = self.with_line_63(usual=every(600, 5, 20), eve=[598, *every(620, 3, 20)])
        self.assertEqual([("63", clock(at)[:5]) for at in every(600, 10)], self.times("20261231", "63"))
        self.assertFalse([trip for *_, trip in self.running("20261231", "63") if trip.startswith("vrs-")])
        self.assertEqual([("61", "08:03"), ("61", "08:13"), ("61", "08:23"), ("N3", "25:10")], self.times("20261231", "61", "N3"))
        self.assertEqual(
            [
                f"Stadtwerke Bonn {day}: line 63: VRS has {count} trips, DELFI 10, and as few on most days; kept DELFI's"
                for day, count in (("20261231", 4), ("20270101", 5))
            ],
            report["refused"],
        )

    def test_a_line_the_vrs_has_whole_on_the_special_day_runs_as_the_vrs_says(self):
        self.with_line_63(usual=every(600, 5, 20), eve=every(605, 8))
        self.assertEqual([("63", clock(at)[:5]) for at in every(605, 8)], self.times("20261231", "63"))

    def test_a_line_with_few_trips_on_the_special_day_alone_has_a_special_timetable(self):
        report = self.with_line_63(usual=every(600, 10), eve=every(600, 5, 20))
        self.assertEqual([("63", clock(at)[:5]) for at in every(600, 5, 20)], self.times("20261231", "63"))
        self.assertEqual([], report["refused"])

    def test_a_line_delfi_gives_another_name_is_not_taken_for_a_gap_and_does_not_run_twice(self):
        """DELFI calls the N3 "E": by name the VRS has no trip of it on any day."""
        self.built(
            {
                "routes": [*DELFI["routes"], ("de:vrs:1:N3_3", "swb", "E", "3")],
                "trips": [*DELFI["trips"], ("de:vrs:1:N3_3", "daily", (NEW, MARKT), [1450, 1480])],
                "stops": {**STOPS, NEW: "Bonn Hbf"},
            },
            {
                "routes": [*VRS["routes"], ("de:vrs:1:E", "swb", "E", "3")],
                "trips": [*VRS["trips"], ("de:vrs:1:N3", "normal", (NEW, MARKT), [1450, 1480]), ("de:vrs:1:E", "eve", (HBF, MARKT), [900])],
            },
        )
        self.assertEqual([("E", "15:00"), ("N3", "25:10")], self.times("20261231", "E", "N3"))
        self.assertEqual([("E", "24:10"), ("E", "24:40")], self.times("20261230", "E", "N3"))

    def test_a_line_the_vrs_has_no_trip_of_that_day_keeps_the_operators_day_with_delfi(self):
        report = self.built(
            vrs={
                "dates": [*VRS["dates"], ("66", "20261231", 2)],
                "services": {**VRS["services"], "66": FOREVER},
                "trips": [trip if trip[0] != TRAM_66 else (TRAM_66, "66", *trip[2:]) for trip in VRS["trips"]],
            }
        )
        self.assertEqual(["Stadtwerke Bonn 20261231: line 66 would have no trip; kept DELFI's"], report["refused"])
        self.assertEqual(
            [("61", "08:00"), ("61", "08:10"), ("61", "08:20"), ("61", "24:30"), ("66", "08:05"), ("66", "08:15")],
            self.times("20261231", "61", "66", "N3"),
        )

    def test_a_trip_at_half_past_midnight_runs_once_whichever_service_day_a_feed_counts_it_to(self):
        """DELFI has 24:30 on every day, the VRS 00:30 on the next one instead, from New Year's Eve on."""
        vrs = [trip for trip in VRS["trips"] if trip[0] != TRAM_61]
        vrs += [
            (TRAM_61, "normal", (HBF, MARKT), [480, 490, 500]),
            (TRAM_61, "eve", (HBF, MARKT), [30, 480, 490, 500]),
            (TRAM_61, "after", (HBF, MARKT), [30]),
        ]
        services = {**VRS["services"], "after": ("20270101", "20270331")}
        self.built(vrs={"trips": vrs, "services": services})
        nights = [
            (datetime.strptime(day, "%Y%m%d") + timedelta(hours=int(start[:2]), minutes=int(start[3:]))).strftime("%m%d %H:%M")
            for day in ("20261230", "20261231", "20270101", "20270102")
            for _, start in self.times(day, "61")
            if start in ("24:30", "00:30")
        ]
        self.assertEqual(["1231 00:30", "0101 00:30", "0102 00:30", "0103 00:30"], nights)

    def test_two_nearly_equal_trips_at_one_time_keep_the_operators_day_with_delfi(self):
        """The same departure in the same direction, but the VRS lets it end one stop later: neither feed has both."""
        longer = [(TRAM_66, "daily", (HBF, MARKT, DOM), [495]) if trip[0] == TRAM_66 else trip for trip in VRS["trips"]]
        longer.append((TRAM_66, "daily", (HBF, MARKT), [515]))
        delfi = [*DELFI["trips"], (f"{TRAM_66}_0", "daily", (HBF, MARKT), [505])]
        with mock.patch.object(
            special_days.Side,
            "lacking",
            lambda self, other, agency, day, lines: self.of(agency, day, lines) if agency.startswith("SWB") else [],
        ):
            report = self.built({"trips": delfi}, {"trips": longer})
        self.assertIn("Stadtwerke Bonn 20261231: line 66 would leave de:05314:61101 2 times at 08:15; kept DELFI's", report["refused"])
        self.assertEqual(3, len(self.times("20261231", "66")))

    def test_the_opposite_direction_is_another_trip_and_realtime_reaches_it(self):
        """The VRS lets the 66 run the other way round at the same minutes."""
        self.built(vrs={"trips": [(TRAM_66, "daily", (MARKT, HBF), [485, 495]) if trip[0] == TRAM_66 else trip for trip in VRS["trips"]]})
        self.assertEqual([MARKT, MARKT], [self.first_stop(trip) for *_, trip in self.running("20261231", "66")])
        found = self.reported((MARKT, HBF), "66", (5, 10))
        self.assertEqual(
            [(MARKT, "08:05")], [(self.first_stop(trip), start) for _, start, trip in self.running("20261231", "66") if trip in found]
        )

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
        expected = [trip for _, start, trip in self.running("20261231", "61") if start == "08:03"]
        self.assertEqual(expected, self.reported((HBF, MARKT), "61", (3, 8)))


class OptionalDownloadTest(unittest.TestCase):
    def test_a_release_is_built_without_the_vrs_when_its_download_fails_but_not_without_delfi(self):
        folder = temporary.folder(self)
        failing = "vrs.zip"

        def download(url, target, **limits):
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

    def served(self, send):
        """The address of a server that answers with what send(write) writes."""

        class Handler(BaseHTTPRequestHandler):
            def do_GET(self):
                self.send_response(200)
                self.end_headers()
                with contextlib.suppress(OSError):
                    send(self.wfile.write)

            def log_message(self, *_):
                pass

        server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        self.addCleanup(server.server_close)
        self.addCleanup(server.shutdown)
        return {"url": f"http://127.0.0.1:{server.server_port}/vrs.zip"}

    def test_a_server_that_sends_slowly_or_without_end_does_not_hold_up_the_build(self):
        def endless(write):
            while True:
                write(b"x" * 100)
                time.sleep(0.01)

        source, folder = self.served(endless), temporary.folder(self)
        for limits, reason in (({"seconds": 0.3, "most": 10**9}, "too slow"), ({"seconds": 60, "most": 1000}, "more than 1000 bytes")):
            with mock.patch.dict(sources.OPTIONAL, {"vrs.zip": limits}), self.assertRaisesRegex(Rejected, reason):
                sources.obtain("vrs.zip", source, folder)

    def test_a_server_that_falls_silent_does_not_hold_up_the_build(self):
        over = threading.Event()
        self.addCleanup(over.set)

        def silent(write):
            write(b"x" * 100)
            over.wait(60)

        source = self.served(silent)
        started = time.monotonic()
        with (
            mock.patch.dict(sources.OPTIONAL, {"vrs.zip": {"attempts": 2, "seconds": 60, "most": 1000}}),
            mock.patch.object(sources, "SILENCE", 0.2),
            mock.patch.object(sources, "RETRY_AFTER", 0.1),
            self.assertRaises(TimeoutError),
        ):
            sources.obtain("vrs.zip", source, temporary.folder(self))
        self.assertLess(time.monotonic() - started, 30)

    def test_a_download_that_ends_after_its_time_is_too_slow(self):
        clock = iter((1, 11))
        response = mock.Mock(read1=mock.Mock(side_effect=[b"whole", b""]))
        with mock.patch.object(sources.time, "monotonic", lambda: next(clock)), self.assertRaisesRegex(Rejected, "too slow, 5 bytes"):
            sources.receive(response, io.BytesIO(), "vrs.zip", 10, 100)


if __name__ == "__main__":
    unittest.main()
