import gzip
import io
import json
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import rental

GBFS = "https://gbfs.nextbike.net/maps/gbfs/v2/nextbike_kg"
LISTING = {
    "countries": [
        {"domain": "kg", "country": "DE", "name": "KVB Rad"},
        {"domain": "wr", "country": "AT", "name": "WienMobil Rad"},
        {"domain": "bn", "country": "DE"},
        {"domain": "../x", "country": "DE"},
        {"domain": "kg", "country": "DE"},
        "kaputt",
        {"domain": "tb", "country": "DE", "name": "Demoland"},
    ]
}


def discovery(
    system="nextbike_kg",
    feeds=(
        "system_information",
        "vehicle_types",
        "station_information",
        "station_status",
        "free_bike_status",
        "system_pricing_plans",
        "geofencing_zones",
    ),
):
    base = f"https://gbfs.nextbike.net/maps/gbfs/v2/{system}"
    return {
        "last_updated": 1795819808,
        "ttl": 60,
        "version": "2.3",
        "data": {
            language: {"feeds": [{"name": name, "url": f"{base}/{language}/{name}.json"} for name in feeds]} for language in ("en", "de")
        },
    }


CALLABIKE = "https://api.mobidata-bw.de/sharing/gbfs/v2/callabike"


class Upstream:
    """nextbike as seen on 27.11.2026: the live list, one discovery file per system, then the feeds; and Call a Bike from
    MobiData BW as seen on 1.12.2026, in English only and without vehicle_status."""

    def __init__(self):
        self.files = {
            rental.SYSTEMS_URL: LISTING,
            f"{GBFS}/gbfs.json": discovery(),
            "https://gbfs.nextbike.net/maps/gbfs/v2/nextbike_bn/gbfs.json": discovery("nextbike_bn"),
            f"{CALLABIKE}/gbfs": {
                "last_updated": 1796108640,
                "ttl": 86400,
                "version": "2.3",
                "data": {
                    "en": {
                        "feeds": [
                            {"name": name, "url": f"{CALLABIKE}/{name}"}
                            for name in (
                                "gbfs",
                                "system_information",
                                "vehicle_types",
                                "station_information",
                                "station_status",
                                "free_bike_status",
                                "system_pricing_plans",
                                "geofencing_zones",
                            )
                        ]
                    }
                },
            },
        }
        for system in ("nextbike_kg", "nextbike_bn"):
            for name in rental.FEEDS:
                self.files[f"https://gbfs.nextbike.net/maps/gbfs/v2/{system}/de/{name}.json"] = {
                    "last_updated": 1795819808,
                    "ttl": 60,
                    "data": {"name": name},
                }
        for name in rental.FEEDS:
            self.files[f"{CALLABIKE}/{name}"] = {"last_updated": 1796108640, "ttl": 0, "data": {"name": name}}
        self.asked = []

    def get(self, url):
        self.asked.append(url)
        if url not in self.files:
            raise OSError("404")
        return json.loads(json.dumps(self.files[url]))


class RentalFetchTest(unittest.TestCase):
    def setUp(self):
        self.root = Path(tempfile.mkdtemp())
        self.upstream = Upstream()
        patcher = mock.patch.object(rental, "get", self.upstream.get)
        patcher.start()
        self.addCleanup(patcher.stop)

    def read(self, *path):
        return json.loads((self.root / "nextbike" / Path(*path)).read_text())

    def test_only_the_systems_in_germany_that_publish_gbfs_are_fetched(self):
        self.assertEqual(["kg", "bn", "tb"], rental.domains(LISTING))
        systems = rental.discover()
        # Demoland lists no GBFS (404 on 27.11.2026) and is left out; Vienna is in Austria.
        self.assertEqual(["nextbike_kg", "nextbike_bn", "callabike"], list(systems))
        self.assertFalse(any("nextbike_wr" in url for url in self.upstream.asked))

    def test_german_feeds_are_taken_and_only_those_motis_reads(self):
        language, urls = rental.feed_urls(discovery())
        self.assertEqual("de", language)
        self.assertEqual(
            {"system_information", "vehicle_types", "station_information", "station_status", "free_bike_status", "geofencing_zones"},
            set(urls),
        )
        self.assertEqual(f"{GBFS}/de/station_status.json", urls["station_status"])
        # A feed on another host is never asked.
        foreign = discovery()
        foreign["data"]["de"]["feeds"][3]["url"] = "https://example.org/station_status.json"
        self.assertNotIn("station_status", rental.feed_urls(foreign)[1])
        with self.assertRaises(ValueError):
            rental.feed_urls({"data": []})

    def test_files_are_written_as_motis_reads_a_gbfs_folder(self):
        systems = rental.discover()
        rental.round_trip(str(self.root), systems, 1000)
        self.assertEqual(
            {
                "last_updated": 1000,
                "ttl": 60,
                "version": "2.3",
                "systems": [{"id": "nextbike_kg", "url": "nextbike_kg"}, {"id": "nextbike_bn", "url": "nextbike_bn"}],
            },
            self.read("manifest.json"),
        )
        status = self.read("nextbike_kg", "station_status.json")
        self.assertEqual(({"name": "station_status"}, 60), (status["data"], status["ttl"]))
        self.assertEqual(3600, self.read("nextbike_kg", "station_information.json")["ttl"])
        feeds = self.read("nextbike_kg", "gbfs.json")["data"]["de"]["feeds"]
        self.assertEqual(set(systems["nextbike_kg"].urls), {feed["name"] for feed in feeds})
        self.assertFalse(list(self.root.rglob("*.partial")))

    def test_call_a_bike_comes_from_mobidata_bw_into_a_folder_of_its_own(self):
        systems = rental.discover()
        self.assertEqual(("callabike", "en"), (systems["callabike"].group, systems["callabike"].language))
        # Only what MOTIS reads: no pricing plans, no second discovery file.
        self.assertEqual(
            {"system_information", "vehicle_types", "station_information", "station_status", "free_bike_status", "geofencing_zones"},
            set(systems["callabike"].urls),
        )
        rental.round_trip(str(self.root), systems, 1000)
        self.assertEqual(
            [{"id": "callabike", "url": "callabike"}], json.loads((self.root / "callabike" / "manifest.json").read_text())["systems"]
        )
        self.assertNotIn("callabike", [s["id"] for s in self.read("manifest.json")["systems"]])
        self.assertEqual(60, json.loads((self.root / "callabike" / "callabike" / "station_status.json").read_text())["ttl"])
        # Without nextbike's list Call a Bike still comes; nothing else of MobiData BW is ever asked.
        del self.upstream.files[rental.SYSTEMS_URL]
        with self.assertRaises(OSError):
            rental.discover()
        self.assertTrue(all(not url.startswith("https://api.mobidata-bw.de") or url.startswith(CALLABIKE) for url in self.upstream.asked))

    def test_a_failed_list_keeps_the_known_nextbike_systems(self):
        stopped = mock.Mock()
        rounds = []
        stopped.is_set.side_effect = lambda: len(rounds) >= 2
        stopped.wait.side_effect = lambda seconds: None
        clock = iter([0, 0, 25 * 3600, 25 * 3600])
        with mock.patch.object(rental, "round_trip", lambda root, systems, now: rounds.append(sorted(systems))):

            def flaky(listing=None, real=rental.discover):
                if rounds:
                    self.upstream.files.pop(rental.SYSTEMS_URL, None)
                return real(listing)

            with mock.patch.object(rental, "discover", flaky):
                rental.keep_fetching(str(self.root), stopped, clock=lambda: next(clock))
        self.assertEqual([["callabike", "nextbike_bn", "nextbike_kg"]] * 2, rounds)

    def test_live_feeds_every_minute_the_rest_hourly(self):
        systems = rental.discover()
        rental.round_trip(str(self.root), systems, 1000)
        self.upstream.asked.clear()
        rental.round_trip(str(self.root), systems, 1060)
        asked = {url.rsplit("/", 1)[1].removesuffix(".json") for url in self.upstream.asked}
        self.assertEqual({"station_status", "free_bike_status"}, asked)
        self.upstream.asked.clear()
        rental.round_trip(str(self.root), systems, 4600)
        # Six feeds of each nextbike system, and six of Call a Bike (no vehicle_status in GBFS 2.3).
        self.assertEqual(18, len(self.upstream.asked))

    def test_a_system_without_fresh_station_status_leaves_the_manifest_and_comes_back(self):
        systems = rental.discover()
        rental.round_trip(str(self.root), systems, 1000)
        del self.upstream.files["https://gbfs.nextbike.net/maps/gbfs/v2/nextbike_kg/de/station_status.json"]
        rental.round_trip(str(self.root), systems, 1200)
        # Within STALE_AFTER the last file stays and the system is still planned with.
        self.assertEqual(["nextbike_kg", "nextbike_bn"], [s["id"] for s in self.read("manifest.json")["systems"]])
        self.assertEqual(1000, self.read("nextbike_kg", "station_status.json")["last_updated"] - 1795818808)
        rental.round_trip(str(self.root), systems, 1400)
        self.assertEqual(["nextbike_bn"], [s["id"] for s in self.read("manifest.json")["systems"]])
        self.upstream.files["https://gbfs.nextbike.net/maps/gbfs/v2/nextbike_kg/de/station_status.json"] = {"last_updated": 1, "data": {}}
        rental.round_trip(str(self.root), systems, 1460)
        self.assertEqual(["nextbike_kg", "nextbike_bn"], [s["id"] for s in self.read("manifest.json")["systems"]])

    def test_a_system_is_listed_only_once_its_required_feeds_are_there(self):
        del self.upstream.files["https://gbfs.nextbike.net/maps/gbfs/v2/nextbike_bn/de/station_information.json"]
        rental.round_trip(str(self.root), rental.discover(), 1000)
        self.assertEqual(["nextbike_kg"], [s["id"] for s in self.read("manifest.json")["systems"]])
        self.assertFalse((self.root / "nextbike" / "nextbike_bn" / "gbfs.json").exists())

    def test_a_group_without_systems_lists_a_stand_in_without_bicycles(self):
        # MOTIS 2.11.4 stops updating rentals for good at a manifest without systems, so none is ever written.
        rental.round_trip(str(self.root), {}, 1000)
        for group in rental.GROUPS:
            folder = self.root / group
            self.assertEqual([{"id": "keine", "url": "keine"}], json.loads((folder / "manifest.json").read_text())["systems"])
            feeds = json.loads((folder / "keine" / "gbfs.json").read_text())["data"]["de"]["feeds"]
            self.assertEqual({"system_information", "station_information", "station_status"}, {feed["name"] for feed in feeds})
            # MOTIS reads each named feed from the file next to the discovery file; the stand-in has no station and no bicycle.
            for feed in feeds:
                data = json.loads((folder / "keine" / f"{feed['name']}.json").read_text())["data"]
                self.assertEqual([], data.get("stations", []))
                self.assertNotIn("bikes", data)
            self.assertEqual("keine", json.loads((folder / "keine" / "system_information.json").read_text())["data"]["system_id"])

    def test_the_stand_in_leaves_as_soon_as_a_system_can_be_planned_with_and_comes_back_when_none_can(self):
        systems = rental.discover()
        rental.round_trip(str(self.root), systems, 1000)
        self.assertEqual(["nextbike_kg", "nextbike_bn"], [s["id"] for s in self.read("manifest.json")["systems"]])
        self.assertFalse((self.root / "nextbike" / "keine").exists())
        # Call a Bike is a group of one: when its station status is too old, the group would have no system at all.
        del self.upstream.files[f"{CALLABIKE}/station_status"]
        rental.round_trip(str(self.root), systems, 1400)
        self.assertEqual([{"id": "keine", "url": "keine"}], json.loads((self.root / "callabike" / "manifest.json").read_text())["systems"])
        self.assertEqual(["nextbike_kg", "nextbike_bn"], [s["id"] for s in self.read("manifest.json")["systems"]])
        self.upstream.files[f"{CALLABIKE}/station_status"] = {"last_updated": 1796108640, "ttl": 0, "data": {"name": "station_status"}}
        rental.round_trip(str(self.root), systems, 1460)
        self.assertEqual(
            [{"id": "callabike", "url": "callabike"}], json.loads((self.root / "callabike" / "manifest.json").read_text())["systems"]
        )


class GetTest(unittest.TestCase):
    def test_only_nextbike_and_mobidata_bw_over_https_are_asked(self):
        for url in [
            "http://gbfs.nextbike.net/x.json",
            "https://example.org/x.json",
            "https://gbfs.nextbike.net:8443/x.json",
            "http://api.mobidata-bw.de/x",
            "https://user@gbfs.nextbike.net.evil.org/x.json",
            "file:///etc/passwd",
        ]:
            with (
                self.subTest(url),
                mock.patch.object(rental.urllib.request, "urlopen", side_effect=AssertionError("asked")),
                self.assertRaises(ValueError),
            ):
                rental.get(url)

    def test_compressed_answers_are_unpacked_and_too_large_ones_refused(self):
        body = gzip.compress(json.dumps({"data": {"stations": []}}).encode())

        class Response(io.BytesIO):
            headers = {"Content-Encoding": "gzip"}

            def __enter__(self):
                return self

            def __exit__(self, *_):
                return False

        with mock.patch.object(rental.urllib.request, "urlopen", lambda request, timeout: Response(body)) as _:
            self.assertEqual({"data": {"stations": []}}, rental.get(f"{GBFS}/de/station_status.json"))
        with (
            mock.patch.object(rental, "MAX_BYTES", 10),
            mock.patch.object(rental.urllib.request, "urlopen", lambda request, timeout: Response(body)),
            self.assertRaises(ValueError),
        ):
            rental.get(f"{GBFS}/de/station_status.json")


if __name__ == "__main__":
    unittest.main()
