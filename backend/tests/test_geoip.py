import gzip
import json
import os
import sys
import tempfile
import time
import unittest
import urllib.error
import urllib.request
from datetime import UTC, date, datetime
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import geoip
import server
from test_planning import GatewayTestCase

# DB-IP's CSV layout: first, last, continent, country, region, city, latitude, longitude. Addresses are made up.
ROWS = [
    "80.128.0.0,80.128.0.255,EU,DE,Nordrhein-Westfalen,Köln,50.9375,6.9603",
    "80.128.1.0,80.128.1.255,EU,DE,Nordrhein-Westfalen,Köln,50.9375,6.9603",
    "80.128.2.0,80.128.2.255,EU,DE,Bayern,München,48.1374,11.5755",
    "81.0.0.0,81.0.0.255,EU,AT,Wien,Wien,48.2085,16.3721",
    "82.0.0.0,82.0.0.255,EU,DE,Berlin,Berlin,999,13.4",
    "2a02:8100::,2a02:8100:ffff:ffff:ffff:ffff:ffff:ffff,EU,DE,Hamburg,Hamburg,53.5511,9.9937",
    "2a02:8200::,2a02:8200::ffff,EU,DE,Bremen,Bremen,53.0793,8.8017",
    "2a02:8200::1:0,2a02:8200::1:ffff,EU,DE,Hessen,Kassel,51.3127,9.4797",
    "not,a,row",
]


def table(folder, rows=ROWS):
    target = Path(folder) / "de.bin"
    v4, v6 = geoip.build_table(rows)
    target.write_bytes(geoip.encode(v4, v6))
    return target


class TableTest(unittest.TestCase):
    def setUp(self):
        self.folder = Path(tempfile.mkdtemp())
        self.table = geoip.Table(table(self.folder))

    def test_an_address_finds_the_city_of_its_german_range_rounded_to_about_a_kilometre(self):
        self.assertEqual((50.94, 6.96), self.table.lookup("80.128.1.17"))
        self.assertEqual((48.14, 11.58), self.table.lookup("80.128.2.0"))
        self.assertEqual((48.14, 11.58), self.table.lookup(" 80.128.2.255 "))

    def test_ipv6_is_looked_up_by_its_network_and_ipv4_mapped_addresses_as_ipv4(self):
        self.assertEqual((53.55, 9.99), self.table.lookup("2a02:8100:1234:5678::abcd"))
        self.assertEqual((50.94, 6.96), self.table.lookup("::ffff:80.128.0.9"))
        # Two cities inside one /64 cannot be told apart by the network part; the first one answers.
        self.assertEqual((53.08, 8.8), self.table.lookup("2a02:8200::1:5"))

    def test_other_countries_broken_rows_private_and_unknown_addresses_find_nothing(self):
        for address in (
            "81.0.0.5",
            "82.0.0.5",
            "10.0.0.1",
            "192.168.1.1",
            "127.0.0.1",
            "203.0.113.7",
            "2001:db8::1",
            "1.1.1.1",
            "not an address",
            "",
        ):
            self.assertIsNone(self.table.lookup(address), address)

    def test_neighbouring_ranges_of_one_city_become_one(self):
        v4, v6 = geoip.build_table(ROWS)
        self.assertEqual([(1350565888, 1350566399, 50.94, 6.96), (1350566400, 1350566655, 48.14, 11.58)], v4)
        self.assertEqual(2, len(v6))

    def test_without_a_table_or_with_a_broken_one_nothing_is_found_and_a_new_file_is_read_again(self):
        missing = geoip.Table(self.folder / "missing.bin")
        self.assertIsNone(missing.lookup("80.128.1.17"))
        broken = self.folder / "broken.bin"
        broken.write_bytes(geoip.MAGIC + b"\x05\x00\x00\x00\x00\x00\x00\x00short")
        self.assertIsNone(geoip.Table(broken).lookup("80.128.1.17"))
        self.assertEqual((50.94, 6.96), self.table.lookup("80.128.1.17"))
        v4, v6 = geoip.build_table(["80.128.1.0,80.128.1.255,EU,DE,Sachsen,Leipzig,51.34,12.37"])
        replaced = self.folder / "de.bin"
        replaced.write_bytes(geoip.encode(v4, v6))
        os.utime(replaced, ns=(time.time_ns(), time.time_ns() + 1_000_000_000))
        self.assertEqual((51.34, 12.37), self.table.lookup("80.128.1.17"))


class BuildTest(unittest.TestCase):
    def setUp(self):
        self.folder = Path(tempfile.mkdtemp())
        self.target = self.folder / "geoip" / "de.bin"
        self.asked = []

    def fetch(self, published, rows=None):
        rows = (
            rows
            if rows is not None
            else ROWS + [f"80.129.{n // 256}.{n % 256},80.129.{n // 256}.{n % 256},EU,DE,X,Y,50.{n % 90},7.0" for n in range(1200)]
        )

        def fetch(month, target):
            self.asked.append(month)
            if month not in published:
                raise urllib.error.HTTPError(f"https://download.db-ip.com/{month}", 404, "Not Found", {}, None)
            with gzip.open(target, "wt", encoding="utf-8") as stream:
                stream.write("\n".join(rows) + "\n")

        return fetch

    def test_this_months_database_is_taken_and_last_months_while_it_is_not_out(self):
        source = geoip.build(self.target, date(2026, 12, 1), self.fetch({"2026-11"}))
        self.assertEqual(["2026-12", "2026-11"], self.asked)
        self.assertEqual("2026-11", source["month"])
        self.assertEqual("2026-11", json.loads((self.folder / "geoip" / "source.json").read_text())["month"])
        self.assertIn("DB-IP", source["license"])
        self.assertEqual((50.94, 6.96), geoip.Table(self.target).lookup("80.128.1.17"))
        self.assertEqual(["de.bin", "source.json"], sorted(path.name for path in self.target.parent.iterdir()))

    def test_january_falls_back_to_december_of_the_year_before(self):
        self.assertEqual(["2027-01", "2026-12"], geoip.months(date(2027, 1, 3)))

    def test_a_failed_or_implausibly_small_download_keeps_the_old_table(self):
        geoip.build(self.target, date(2026, 11, 30), self.fetch({"2026-11"}))
        before = self.target.read_bytes()
        with self.assertRaises(urllib.error.URLError):
            geoip.build(self.target, date(2026, 12, 1), self.fetch(set()))
        with self.assertRaises(ValueError):
            geoip.build(self.target, date(2026, 12, 1), self.fetch({"2026-12"}, ROWS))
        self.assertEqual(before, self.target.read_bytes())
        self.assertFalse(any(path.name.endswith((".download", ".partial")) for path in self.target.parent.iterdir()))

    def test_refresh_waits_for_a_new_month_tries_once_a_day_and_never_raises(self):
        saved = geoip.build
        calls = []
        geoip.build = lambda target, today: calls.append(today) or saved(target, today, self.fetch({"2026-11"}))
        try:
            november = datetime(2026, 11, 30, 12, tzinfo=UTC)
            self.assertEqual("2026-11", geoip.refresh(self.target, november)["month"])
            self.assertIsNone(geoip.refresh(self.target, november))
            december = datetime(2026, 12, 1, 12, tzinfo=UTC)
            os.utime(self.target, (december.timestamp() - 3600, december.timestamp() - 3600))
            self.assertIsNone(geoip.refresh(self.target, december))
            os.utime(self.target, (december.timestamp() - 90000, december.timestamp() - 90000))
            self.assertEqual("2026-11", geoip.refresh(self.target, december)["month"])
            self.assertEqual(2, len(calls))
            geoip.build = lambda target, today: (_ for _ in ()).throw(OSError("no network"))
            os.utime(self.target, (december.timestamp() - 90000, december.timestamp() - 90000))
            self.assertIsNone(geoip.refresh(self.target, december))
        finally:
            geoip.build = saved


class LocateEndpointTest(GatewayTestCase):
    def setUp(self):
        super().setUp()
        self.saved = server.GEOIP
        server.GEOIP = geoip.Table(table(tempfile.mkdtemp()))

    def tearDown(self):
        server.GEOIP = self.saved
        super().tearDown()

    def locate(self, forwarded=None):
        request = urllib.request.Request(self.base + "/locate", headers={"X-Forwarded-For": forwarded} if forwarded else {})
        try:
            with urllib.request.urlopen(request) as response:
                return response.status, json.load(response), response.headers.get("Cache-Control")
        except urllib.error.HTTPError as error:
            with error:
                return error.code, json.load(error), error.headers.get("Cache-Control")

    def test_the_city_of_the_address_the_proxy_saw_comes_back_without_being_cached(self):
        self.assertEqual((200, {"place": {"lat": 50.94, "lon": 6.96}}, "no-store"), self.locate("80.128.0.40"))
        self.assertEqual((200, {"place": {"lat": 53.55, "lon": 9.99}}, "no-store"), self.locate("2a02:8100::7"))

    def test_only_the_address_the_proxy_appended_counts_not_one_the_client_names(self):
        self.assertEqual({"place": None}, self.locate("80.128.0.40, 203.0.113.7")[1])
        self.assertEqual({"place": {"lat": 50.94, "lon": 6.96}}, self.locate("203.0.113.7, 80.128.0.40")[1])

    def test_unknown_foreign_or_missing_addresses_and_a_missing_table_answer_no_place(self):
        self.assertEqual({"place": None}, self.locate("81.0.0.5")[1])
        self.assertEqual({"place": None}, self.locate()[1])
        server.GEOIP = geoip.Table(Path(tempfile.mkdtemp()) / "missing.bin")
        self.assertEqual((200, {"place": None}, "no-store"), self.locate("80.128.0.40"))

    def test_one_sender_asking_again_and_again_is_slowed_down(self):
        capacity = server.LIMITS["locate"][0]
        self.assertEqual([200] * capacity, [self.locate("80.128.0.40")[0] for _ in range(capacity)])
        self.assertEqual((429, {"error": "rate_limited"}), self.locate("80.128.0.40")[:2])
        self.assertEqual(200, self.locate("80.128.2.3")[0])


if __name__ == "__main__":
    unittest.main()
