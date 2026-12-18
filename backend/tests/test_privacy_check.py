import sys
import unittest
from datetime import date
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import privacy_check


class PrivacyCheckTest(unittest.TestCase):
    def test_transit_must_succeed_for_the_current_day(self):
        for today in (date(2027, 1, 1), date(2027, 6, 30)):
            with (
                self.subTest(today=today),
                mock.patch.object(privacy_check, "date") as calendar,
                mock.patch.object(privacy_check, "send") as send,
                mock.patch.object(privacy_check, "locate", return_value=200),
                mock.patch.object(privacy_check, "CONTAINERS", {}),
                mock.patch.object(privacy_check, "running", return_value=False),
            ):
                calendar.today.return_value = today
                send.side_effect = lambda path, body, *args: 200 if path != "/transit" or body["date"] == today.isoformat() else 422
                privacy_check.main()
                send.side_effect = lambda path, *args: 422 if path == "/transit" else 200
                with self.assertRaisesRegex(SystemExit, "/transit"):
                    privacy_check.main()
