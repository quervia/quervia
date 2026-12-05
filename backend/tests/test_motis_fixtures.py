import sys
import unittest
from datetime import date
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "tools"))
import motis_container
import motis_fixtures

TIMETABLE = {"firstDay": "2026-12-05", "lastDay": "2027-01-15"}


class FixtureDaysTest(unittest.TestCase):
    """The recordings ask on days the served timetable holds, whenever the script runs."""

    def test_the_next_wednesday_and_sunday_inside_the_timetable(self):
        self.assertEqual(
            (date(2026, 12, 9), date(2026, 12, 13), date(2026, 11, 5), date(2027, 2, 14)),
            motis_fixtures.days(TIMETABLE, date(2026, 12, 5)),
        )
        self.assertEqual(date(2026, 12, 16), motis_fixtures.days(TIMETABLE, date(2026, 12, 16))[0])

    def test_a_timetable_starting_later_than_today_counts_from_its_first_day(self):
        self.assertEqual(date(2026, 12, 9), motis_fixtures.days(TIMETABLE, date(2026, 11, 20))[0])

    def test_a_timetable_ending_before_the_sunday_stops_the_run(self):
        with self.assertRaises(SystemExit):
            motis_fixtures.days(TIMETABLE, date(2027, 1, 13))

    def test_times_are_berlin_time_in_winter_and_summer(self):
        self.assertEqual("2026-12-09T07:00:00Z", motis_fixtures.at(date(2026, 12, 9), "08:00"))
        self.assertEqual("2027-06-09T20:30:00Z", motis_fixtures.at(date(2027, 6, 9), "22:30"))


class ServedConfigTest(unittest.TestCase):
    def test_realtime_feeds_and_rental_bicycles_are_left_out(self):
        config = (
            "timetable:\n  canned_rt: false\n  datasets:\n    nv:\n      path: /release/nv.gtfs.zip\n      rt:\n"
            "        - url: http://realtime:8080/trip-updates/nv\n\n          protocol: gtfsrt\n    fv:\n      path: /release/fv.gtfs.zip\n"
            "street_routing: true\ngbfs:\n  feeds:\n    nextbike:\n      url: /rental/nextbike\nosr_footpath: true\n"
        )
        self.assertEqual(
            "timetable:\n  canned_rt: false\n  datasets:\n    nv:\n      path: /release/nv.gtfs.zip\n    fv:\n      path: /release/fv.gtfs.zip\n"
            "street_routing: true\nosr_footpath: true\n",
            motis_container.without(config, "rt", "gbfs"),
        )


if __name__ == "__main__":
    unittest.main()
