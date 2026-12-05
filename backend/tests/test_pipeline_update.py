"""When the update timer asks for new timetables and renews OSM and search."""

import sys
import unittest
from datetime import UTC, datetime, timedelta
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from pipeline import update


class UpdateScheduleTest(unittest.TestCase):
    SATURDAY = datetime(2026, 11, 28, tzinfo=UTC)

    def at(self, hour, minute=0, day=SATURDAY):
        return day.replace(hour=hour, minute=minute)

    def test_the_saturday_window_polls_often_only_until_this_weeks_publication_is_in(self):
        last_week = self.at(9, 42) - timedelta(days=7)
        self.assertTrue(update.publication_check_due(self.at(9, 35), last_week))
        self.assertTrue(update.publication_check_due(self.at(9, 35), None))
        today = self.at(9, 42)
        self.assertFalse(update.publication_check_due(self.at(9, 50), today))
        self.assertTrue(update.publication_check_due(self.at(11, 0), today))
        self.assertTrue(update.publication_check_due(self.at(14, 0), today))
        self.assertTrue(update.publication_check_due(self.at(9, 50) - timedelta(days=1), last_week))

    def test_the_saturday_night_polls_every_quarter_hour_until_this_weeks_publication_is_in(self):
        last_week = self.at(9, 42) - timedelta(days=7)
        self.assertTrue(update.publication_check_due(self.at(2, 45), last_week))
        tonight = self.at(2, 38)
        self.assertFalse(update.publication_check_due(self.at(3, 15), tonight))
        self.assertFalse(update.publication_check_due(self.at(9, 35), tonight))
        self.assertTrue(update.publication_check_due(self.at(4, 0), tonight))
        # Friday night before midnight UTC stays hourly.
        self.assertTrue(update.publication_check_due(self.at(23, 15) - timedelta(days=1), last_week))

    def test_osm_and_search_are_refreshed_at_night_once_six_days_old_and_tried_once_per_night(self):
        sunday = self.SATURDAY + timedelta(days=1)

        def current(age):
            return {"sources": {"germany.osm.pbf": {"retrievedAt": (self.at(2, day=sunday) - age).isoformat()}}}

        self.assertTrue(update.base_refresh_due(self.at(2, day=sunday), current(timedelta(days=6)), None))
        self.assertFalse(update.base_refresh_due(self.at(2, day=sunday), current(timedelta(days=5, hours=23)), None))
        self.assertFalse(update.base_refresh_due(self.at(10, day=sunday), current(timedelta(days=9)), None))
        self.assertFalse(update.base_refresh_due(self.at(2, day=sunday), current(timedelta(days=9)), "2026-11-29"))
        self.assertTrue(update.base_refresh_due(self.at(2, day=sunday), current(timedelta(days=9)), "2026-11-28"))
        self.assertTrue(update.base_refresh_due(self.at(2, day=sunday), {}, None))

    def test_saturday_night_is_left_to_the_new_timetables(self):
        # A new extract computes all courses afresh; the timetables published that night would wait 1.5 hours for it.
        self.assertFalse(update.base_refresh_due(self.at(2), {}, None))
        self.assertTrue(update.base_refresh_due(self.at(2) - timedelta(days=1), {}, None))


if __name__ == "__main__":
    unittest.main()
