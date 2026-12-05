import csv
import gzip
import hashlib
import io
import json
import os
import re
import shutil
import struct
import subprocess
import sys
import tempfile
import threading
import unittest
import zipfile
import zlib
from datetime import UTC, date, datetime, timedelta
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import data_release as releases
import rental
from release import Release


def gtfs(files):
    """The same files give the same bytes: tests compare a feed built now with one built earlier, and a stamp of the current time
    (zip stores it in 2-second steps) made them differ by one byte when a 2-second boundary lay between the two."""
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, "w") as feed:
        for name, text in files.items():
            feed.writestr(zipfile.ZipInfo(name, date_time=(1980, 1, 1, 0, 0, 0)), text)
    return buffer.getvalue()


COMPLETE = {
    "agency.txt": "agency_id,agency_name\n1,KVB\n",
    "stops.txt": "stop_id,stop_name\n1,Dom\n",
    "routes.txt": "route_id\n1\n",
    "trips.txt": "trip_id,route_id,service_id\n1,1,a\n",
    "stop_times.txt": "trip_id,stop_id\n1,1\n",
    "calendar.txt": "service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date\n"
    "a,1,1,1,1,1,0,0,20260902,20261130\nb,0,0,0,0,0,0,0,20260801,20270101\n",
    "calendar_dates.txt": "service_id,date,exception_type\na,20261212,1\na,20260903,2\n",
    "feed_info.txt": "feed_start_date,feed_end_date,feed_version\n20260801,20270101,V1\n",
}


def varint(value):
    out = bytearray()
    while value >= 0x80:
        out.append(value & 0x7F | 0x80)
        value >>= 7
    return bytes(out + bytes([value]))


def field(number, value):
    if isinstance(value, int):
        return varint(number << 3) + varint(value)
    return varint(number << 3 | 2) + varint(len(value)) + value


def sint(value):
    return (value << 1) ^ (value >> 63)


def pbf(timestamp, padding=1_100_000, bounds=(5.52, 50.23, 7.79, 51.25)):
    west, south, east, north = (sint(round(value * 1e9)) for value in bounds)
    block = field(1, field(1, west) + field(2, east) + field(3, north) + field(4, south)) + field(16, b"osmium/1.16") + field(32, timestamp)
    blob = field(2, len(block)) + field(3, zlib.compress(block))
    header = field(1, b"OSMHeader") + field(3, len(blob))
    return len(header).to_bytes(4, "big") + header + blob + bytes(padding)


def pmtiles(bounds=(-180, -85.0511, 180, 85.0511), layers=releases.WORLD_LAYERS, addressed=276_000_000, magic=b"PMTiles", maxzoom=14):
    metadata = gzip.compress(json.dumps({"osm_date": "2026-11-09", "vector_layers": [{"id": layer} for layer in sorted(layers)]}).encode())
    header = struct.pack(
        "<7sBQQQQQQQQQQQBBBBBBiiiiBii",
        magic,
        3,
        127,
        0,
        127,
        len(metadata),
        0,
        0,
        0,
        0,
        addressed,
        0,
        0,
        1,
        2,
        2,
        1,
        0,
        maxzoom,
        *(round(value * 1e7) for value in bounds),
        0,
        0,
        0,
    )
    return header + metadata + bytes(1_100_000)


class InputChecksTest(unittest.TestCase):
    def setUp(self):
        self.folder = Path(tempfile.mkdtemp())

    def write(self, name, data):
        (self.folder / name).write_bytes(data)
        return self.folder / name

    def test_timetable_uses_real_service_days_not_the_feed_info_claim(self):
        result = releases.inspect_gtfs(self.write("feed.zip", gtfs(COMPLETE)), date(2026, 11, 17))
        self.assertEqual(("2026-09-02", "2026-12-12", "V1"), (result["firstDay"], result["lastDay"], result["feedVersion"]))
        self.assertEqual(("20260801", "20270101"), (result["feedStart"], result["feedEnd"]))

    def test_damaged_incomplete_or_expired_timetables_are_rejected(self):
        broken = gtfs(COMPLETE)
        cases = {
            "truncated": broken[: len(broken) // 2],
            "no stop times": gtfs({**COMPLETE, "stop_times.txt": "trip_id,stop_id\n"}),
            "missing trips": gtfs({name: text for name, text in COMPLETE.items() if name != "trips.txt"}),
            "not a zip": b"<html>maintenance</html>",
        }
        for name, data in cases.items():
            with self.subTest(name), self.assertRaises(releases.Rejected):
                releases.inspect_gtfs(self.write("feed.zip", data), date(2026, 11, 17))
        with self.assertRaisesRegex(releases.Rejected, "expired on 2026-12-12"):
            releases.inspect_gtfs(self.write("feed.zip", gtfs(COMPLETE)), date(2026, 12, 13))

    def test_osm_header_gives_the_data_timestamp_and_garbage_is_rejected(self):
        result = releases.inspect_pbf(self.write("region.osm.pbf", pbf(1_794_787_200)))
        self.assertEqual("2026-11-16T00:00:00+00:00", result["replicationTimestamp"])
        self.assertEqual([5.52, 50.23, 7.79, 51.25], result["bounds"])
        for data in [b"\x00\x00\x00\x05hello" + bytes(1_100_000), pbf(1)[:40], pbf(1_794_787_200, padding=0)]:
            with self.subTest(len(data)), self.assertRaises(releases.Rejected):
                releases.inspect_pbf(self.write("region.osm.pbf", data))

    def test_long_distance_routes_are_marked_so_a_regional_search_can_leave_them_out(self):
        """Routes as gtfs.de's regional feed carries them on 26.11.2026: every train is route_type 2, whoever runs it."""
        agencies = {
            "1": "DB Fernverkehr AG",
            "2": "Flixtrain",
            "3": "ÖBB",
            "4": "SNCF",
            "5": "DB Fernverkehr (Codesharing)",
            "6": "EUROSTAR",
            "7": "DB Regio NRW",
            "8": "Ceske Drahy",
            "9": "SBB",
        }
        routes = [
            ("27", "1"),
            ("84", "1"),
            ("89", "1"),
            ("Sylt", "1"),
            ("FLX20", "2"),
            ("NJ", "3"),
            ("91N", "3"),
            ("RJX", "3"),
            ("89", "3"),
            ("84", "4"),
            ("TGD", "4"),
            ("43N", "5"),
            ("THA", "6"),
            ("27", "8"),
            ("ECM", "9"),
            # Regional tickets: ICs the states order, Austrian regional lines with their numbers, foreign regional trains.
            ("IC87", "5"),
            ("IC56", "5"),
            ("1", "3"),
            ("50", "3"),
            ("REX1", "3"),
            ("RE5", "7"),
            ("S11", "7"),
            ("RB26", "7"),
            ("Os", "8"),
            ("75", "9"),
        ]
        feed = {
            **COMPLETE,
            "agency.txt": "agency_id,agency_name\n" + "".join(f"{key},{name}\n" for key, name in agencies.items()),
            "routes.txt": "route_long_name,route_short_name,agency_id,route_type,route_id\n"
            + "".join(f",{name},{agency},2,r{index}\n" for index, (name, agency) in enumerate(routes)),
        }
        target = self.folder / "rv.gtfs.zip"
        self.assertEqual(15, releases.mark_long_distance(self.write("raw.zip", gtfs(feed)), target, "rv"))
        with zipfile.ZipFile(target) as marked:
            rows = list(csv.DictReader(io.TextIOWrapper(marked.open("routes.txt"), "utf-8")))
            self.assertEqual(marked.read("stop_times.txt").decode(), COMPLETE["stop_times.txt"])
            self.assertEqual(set(COMPLETE), set(marked.namelist()))
        self.assertEqual(["102"] * 15 + ["2"] * 10, [row["route_type"] for row in rows])
        self.assertEqual([name for name, _ in routes], [row["route_short_name"] for row in rows])
        self.assertEqual("2026-12-12", releases.inspect_gtfs(target, date(2026, 11, 20))["lastDay"])
        # The long-distance feed is long distance throughout, also where its routes name no route_type at all.
        self.assertEqual(1, releases.mark_long_distance(self.write("fv.zip", gtfs(COMPLETE)), self.folder / "fv.gtfs.zip", "fv"))
        with zipfile.ZipFile(self.folder / "fv.gtfs.zip") as marked:
            self.assertEqual("route_id,route_type\n1,102\n", marked.read("routes.txt").decode())

    def test_a_misplaced_stop_is_moved_where_its_rides_stop_and_only_while_the_feed_still_has_it_there(self):
        """gtfs.de's local feed on 3.12.2026: the Stadtbahn at Bonn Hbf on the DB station's point at street level."""
        stops = (
            "stop_name,parent_station,stop_id,stop_lat,stop_lon,location_type,platform_code\n"
            "Bonn Hbf,,babd,50.732006,7.097131,1,\n"
            "Bonn Hbf,babd,1ku8,50.73201,7.097136,,\n"
            "Bonn Hbf,babd,awz1,50.73217,7.099098,,\n"
        )
        feed = {**COMPLETE, "stops.txt": stops}
        nv = releases.STOP_CORRECTIONS["nv"]
        self.assertEqual({"1ku8": "moved"}, releases.correct_stops(self.write("nv.gtfs.zip", gtfs(feed)), nv))
        with zipfile.ZipFile(self.folder / "nv.gtfs.zip") as moved:
            self.assertEqual(stops.replace("1ku8,50.73201,7.097136", "1ku8,50.733112,7.095805"), moved.read("stops.txt").decode())
            self.assertEqual(
                {name: text for name, text in COMPLETE.items() if name != "stops.txt"},
                {name: moved.read(name).decode() for name in moved.namelist() if name != "stops.txt"},
            )
        self.assertFalse((self.folder / "nv.gtfs.zip.partial").exists())
        self.assertEqual("2026-12-12", releases.inspect_gtfs(self.folder / "nv.gtfs.zip", date(2026, 11, 20))["lastDay"])
        # The correction is measured against U1 in OSM: about 160 m from where gtfs.de put the stop.
        self.assertAlmostEqual(160, releases.apart(nv["1ku8"]["found"], nv["1ku8"]["position"]), delta=10)
        # A feed that has the stop elsewhere, under another name or not at all is left as it is, byte for byte.
        for outcome, changed in [
            ("changed", stops.replace("50.73201,7.097136", "50.7325,7.097136")),
            ("changed", stops.replace("Bonn Hbf,babd,1ku8", "Bonn Hauptbahnhof,babd,1ku8")),
            ("missing", stops.replace("1ku8", "9xyz")),
        ]:
            with self.subTest(changed.splitlines()[2]):
                original = gtfs({**COMPLETE, "stops.txt": changed})
                self.assertEqual({"1ku8": outcome}, releases.correct_stops(self.write("nv.gtfs.zip", original), nv))
                self.assertEqual(original, (self.folder / "nv.gtfs.zip").read_bytes())
        # Feeds without corrections are not even opened.
        self.assertEqual({}, releases.correct_stops(self.folder / "absent.zip", releases.STOP_CORRECTIONS.get("fv", {})))

    def test_world_tiles_must_be_a_whole_world_vector_archive_with_the_styled_layers(self):
        info = releases.check_pmtiles(self.write("world.pmtiles", pmtiles()))
        self.assertEqual((0, 14, "2026-11-09"), (info["minzoom"], info["maxzoom"], info["osmDate"]))
        for name, data in [
            ("magic", pmtiles(magic=b"PMTilez")),
            ("layers", pmtiles(layers=releases.WORLD_LAYERS - {"place"})),
            ("region only", pmtiles(bounds=(5.8, 50.3, 7.9, 51.4))),
            ("shallow", pmtiles(maxzoom=12)),
            ("cut off", pmtiles()[:60]),
        ]:
            with self.subTest(name), self.assertRaises(releases.Rejected):
                releases.check_pmtiles(self.write("world.pmtiles", data))
        self.assertEqual(
            14,
            releases.check_pmtiles(self.write("cut.pmtiles", pmtiles(bounds=(5.8, 50.3, 7.9, 51.4), addressed=10_601)), whole_world=False)[
                "maxzoom"
            ],
        )


AREA_FEED = {
    "agency.txt": "agency_id,agency_name\n1,KVB\n",
    "stops.txt": "stop_id,stop_name,stop_lat,stop_lon\n1,Dom,50.94,6.95\n2,Bonn,50.73,7.10\n",
    "routes.txt": "route_id,agency_id\nr1,1\n",
    "trips.txt": "route_id,service_id,trip_id\nr1,s1,t1\n",
    "stop_times.txt": "trip_id,stop_id\nt1,1\nt1,2\n",
    "calendar.txt": "service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date\ns1,1,1,1,1,1,0,0,20261121,20261220\n",
}


class SearchImportTest(unittest.TestCase):
    def test_the_search_keeps_the_tags_the_place_view_shows_and_no_others(self):
        command = releases.search_import_command("open-maps-search-x", "om-search-x")
        tags = command[command.index("-extra-tags") + 1].split(",")
        self.assertEqual(["opening_hours", "phone", "contact:phone", "website", "contact:website", "wheelchair"], tags)
        # Still without network and into the given volume only.
        self.assertEqual(
            ("none", "open-maps-search-x:/photon"), (command[command.index("--network") + 1], command[command.index("-v") + 1])
        )


class WorldTilesTest(unittest.TestCase):
    def setUp(self):
        root = Path(tempfile.mkdtemp())
        self.saved = {name: getattr(releases, name) for name in ("WORLD", "RELEASES", "REGISTRY", "fetch", "download")}
        releases.WORLD, releases.RELEASES, releases.REGISTRY = root / "world", root / "releases", root / "releases.json"
        self.archive, self.downloads = pmtiles(), []
        self.files = {
            releases.WORLD_INDEX: b"areas/planet/20261101_080013_pt\nareas/planet/20261115_080022_pt\nareas/planet/20261122_080000_pt\n",
            f"{releases.WORLD_RUNS}/20261101_080013_pt/done": b"",
            f"{releases.WORLD_RUNS}/20261115_080022_pt/done": b"",
            f"{releases.WORLD_RUNS}/20261115_080022_pt/SHA256SUMS": f"{hashlib.sha256(self.archive).hexdigest()}  tiles.pmtiles\n".encode(),
        }
        releases.fetch = self.fetch
        releases.download = lambda url, target: (self.downloads.append(url), target.write_bytes(self.archive))

    def tearDown(self):
        for name, value in self.saved.items():
            setattr(releases, name, value)

    def fetch(self, url):
        if url not in self.files:
            raise releases.Rejected(f"{url}: 404")
        return self.files[url]

    def test_newest_finished_run_is_downloaded_once_verified_and_shared(self):
        path, info = releases.world_tiles()
        self.assertEqual(("20261115_080022_pt", "OpenFreeMap"), (info["run"], info["source"]))
        self.assertEqual(hashlib.sha256(self.archive).hexdigest(), info["sha256"])
        self.assertEqual(releases.WORLD / "20261115_080022_pt.pmtiles", path)
        releases.world_tiles()
        self.assertEqual(1, len(self.downloads))

    def test_a_download_that_does_not_match_its_checksum_never_becomes_world_tiles(self):
        self.archive = pmtiles(addressed=276_000_001)
        with self.assertRaisesRegex(releases.Rejected, "checksum"):
            releases.world_tiles()
        self.assertEqual([], list(releases.WORLD.iterdir()))

    def test_prune_removes_world_tiles_no_release_links_any_more(self):
        path, _ = releases.world_tiles()
        (releases.RELEASES / "kept").mkdir(parents=True)
        os.link(path, releases.RELEASES / "kept" / "world.pmtiles")
        stale = releases.WORLD / "20261101_080013_pt.pmtiles"
        stale.write_bytes(b"old")
        releases.save_registry({"active": "kept", "previous": None})
        releases.prune()
        self.assertEqual([path], sorted(releases.WORLD.glob("*.pmtiles")))


DELFI_AGENCIES = {
    "12681": "DB Fernverkehr AG",
    "13557": "DB Fernverkehr AG",
    "10918": "DB Fernverkehr (Codesharing)",
    "13796": "FlixTrain-de",
    "7": "Österreichische Bundesbahnen",
    "8": "SÜWEX",
    "9": "DB Regio AG NRW",
    "10": "KVB",
    "11": "EUROSTAR",
}
# As DELFI's routes carried them on 28.11.2026 (counted 5.12.): extended route types, DB Fernverkehr under two agency ids and as
# codesharing, a regional train typed as long distance.
DELFI_ROUTES = [
    ("f1", "12681", "21", "101"),
    ("f2", "13557", "96", "102"),
    ("f3", "10918", "IC", "102"),
    ("x1", "13796", "FLX20", "102"),
    ("o1", "7", "RJ", "101"),
    ("o2", "7", "NJ", "100"),
    ("s1", "8", "RE1", "102"),
    ("r1", "9", "RE5", "106"),
    ("b1", "10", "16", "0"),
    ("e1", "11", "THA", "101"),
]
DELFI_FEED = {
    "agency.txt": "agency_id,agency_name\r\n" + "".join(f"{key},{name}\r\n" for key, name in DELFI_AGENCIES.items()),
    "stops.txt": "stop_id,stop_name,stop_lat,stop_lon\r\nde:05315:11201,Köln Hbf,50.94,6.95\r\nde:05314:61101,Bonn Hbf,50.73,7.10\r\n",
    "routes.txt": "route_id,agency_id,route_short_name,route_long_name,route_type\r\n"
    + "".join(f"{route},{agency},{name},,{kind}\r\n" for route, agency, name, kind in DELFI_ROUTES),
    "trips.txt": "route_id,service_id,trip_id\r\n" + "".join(f"{route},s1,t{route}\r\n" for route, *_ in DELFI_ROUTES),
    "stop_times.txt": "trip_id,stop_id,stop_sequence,pickup_type,drop_off_type,stop_headsign,arrival_time,departure_time\r\n"
    + "".join(f'tb1,de:05315:11201,{n},0,0,"Bonn, Hbf",08:0{n}:00,08:0{n}:00\r\n' for n in (1, 2))
    + "".join(f"t{route},de:05315:11201,1,0,0,,09:00:00,09:00:00\r\n" for route, *_ in DELFI_ROUTES if route != "b1"),
    "transfers.txt": '"from_stop_id","to_stop_id","transfer_type","min_transfer_time","from_route_id","to_route_id","from_trip_id","to_trip_id"\r\n'
    '"de:05315:11201","de:05315:11201","2","300","","","tf1","tb1"\r\n'
    '"de:05315:11201","de:05315:11201","2","300","r1","f2","",""\r\n'
    '"de:05315:11201","de:05314:61101","2","480","","","",""\r\n'
    '"de:05315:11201","de:05315:11201","1","","","","ts1","tb1"\r\n',
    "frequencies.txt": "trip_id,start_time,end_time,headway_secs\r\ntf3,06:00:00,20:00:00,3600\r\ntb1,06:00:00,20:00:00,600\r\n",
    "shapes.txt": "shape_id,shape_pt_lat,shape_pt_lon,shape_pt_sequence\r\nsh1,50.94,6.95,1\r\n",
    "calendar.txt": "service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date\r\ns1,1,1,1,1,1,0,0,20261121,20261220\r\n",
    "Beschreibung_DELFI-Datensatz_GTFS.pdf": "%PDF-1.4",
}


class DelfiFeedTest(unittest.TestCase):
    def setUp(self):
        self.folder = Path(tempfile.mkdtemp())

    def filtered(self, feed):
        (self.folder / "delfi.zip").write_bytes(gtfs(feed))
        return releases.delfi_feed(self.folder / "delfi.zip", self.folder / "delfi.gtfs.zip")

    def rows(self, name):
        with zipfile.ZipFile(self.folder / "delfi.gtfs.zip") as kept:
            return list(csv.DictReader(io.TextIOWrapper(kept.open(name), "utf-8", newline="")))

    def test_db_fernverkehr_is_left_out_with_everything_that_refers_to_it_since_gtfs_de_brings_it_with_realtime(self):
        self.assertEqual(
            {
                "leftOut": {"agencies": ["DB Fernverkehr (Codesharing)", "DB Fernverkehr AG"], "routes": 3, "trips": 3},
                "longDistanceRoutes": 4,
                "regionalTrainRoutes": 1,
            },
            self.filtered(DELFI_FEED),
        )
        self.assertEqual(["tx1", "to1", "to2", "ts1", "tr1", "tb1", "te1"], [row["trip_id"] for row in self.rows("trips.txt")])
        self.assertEqual(["tb1", "tb1", "tx1", "to1", "to2", "ts1", "tr1", "te1"], [row["trip_id"] for row in self.rows("stop_times.txt")])
        # A quoted field with a comma stays one field.
        self.assertEqual("Bonn, Hbf", self.rows("stop_times.txt")[0]["stop_headsign"])
        # Transfers from or to a left-out trip or route go; those between stops or kept trips stay.
        self.assertEqual(
            [("", "", "", "", "480"), ("", "", "ts1", "tb1", "")],
            [
                (row["from_route_id"], row["to_route_id"], row["from_trip_id"], row["to_trip_id"], row["min_transfer_time"])
                for row in self.rows("transfers.txt")
            ],
        )
        self.assertEqual(["tb1"], [row["trip_id"] for row in self.rows("frequencies.txt")])
        with zipfile.ZipFile(self.folder / "delfi.gtfs.zip") as kept:
            self.assertEqual(list(DELFI_FEED), kept.namelist())
            for name in ("shapes.txt", "calendar.txt", "agency.txt", "stops.txt", "Beschreibung_DELFI-Datensatz_GTFS.pdf"):
                self.assertEqual(DELFI_FEED[name].encode(), kept.read(name), name)
        self.assertEqual("2026-12-20", releases.inspect_gtfs(self.folder / "delfi.gtfs.zip", date(2026, 11, 21))["lastDay"])

    def test_long_distance_is_what_delfi_types_so_and_what_its_name_says_but_never_a_regional_train(self):
        self.filtered(DELFI_FEED)
        self.assertEqual(
            {"x1": "102", "o1": "101", "o2": "102", "s1": "106", "r1": "106", "b1": "0", "e1": "101"},
            {row["route_id"]: row["route_type"] for row in self.rows("routes.txt")},
        )
        self.assertEqual(["FLX20", "RJ", "NJ", "RE1", "RE5", "16", "THA"], [row["route_short_name"] for row in self.rows("routes.txt")])

    def test_a_timetable_without_db_fernverkehr_is_rejected_since_its_trains_would_run_twice(self):
        renamed = {
            **DELFI_FEED,
            "agency.txt": DELFI_FEED["agency.txt"]
            .replace("DB Fernverkehr AG", "DB Fernverkehr GmbH")
            .replace("DB Fernverkehr (Codesharing)", "DB FV (Codesharing)"),
        }
        with self.assertRaisesRegex(releases.Rejected, "names no trips of DB Fernverkehr"):
            self.filtered(renamed)
        with self.assertRaisesRegex(releases.Rejected, "DELFI timetable unreadable"):
            self.filtered({name: text for name, text in DELFI_FEED.items() if name != "trips.txt"})


class MotisBuildTest(unittest.TestCase):
    """Releases plan transit with MOTIS (OTP is gone): Germany's streets, whole timetables, an import without network."""

    def setUp(self):
        root = Path(tempfile.mkdtemp())
        self.saved = {name: getattr(releases, name) for name in ("RELEASES", "REGISTRY", "run", "import_search", "volume_bytes")}
        releases.RELEASES, releases.REGISTRY = root / "releases", root / "releases.json"
        self.inputs, self.commands, self.imports = root / "inputs", [], []
        self.inputs.mkdir()
        for feed in releases.TRANSIT_FEEDS:
            (self.inputs / f"gtfs-de-{feed}.zip").write_bytes(gtfs(AREA_FEED))
        (self.inputs / "germany.osm.pbf").write_bytes(pbf(1_794_787_200, bounds=(5.86, 47.27, 15.04, 55.06)))
        (self.inputs / "search.jsonl.zst").write_bytes(b"dump")
        self.world = root / "world.pmtiles"
        self.world.write_bytes(pmtiles())
        self.bicycle = {"graph": "g1", "area": "Deutschland", "image": releases.GRAPHHOPPER_IMAGE, "bounds": [5.8, 47.2, 15.1, 55.1]}
        releases.RELEASES.mkdir()
        releases.run = self.importer
        releases.import_search = lambda folder, volume, name: self.imports.append(volume) or 1_466_960
        releases.volume_bytes = lambda volume: 1

    def tearDown(self):
        for name, value in self.saved.items():
            setattr(releases, name, value)

    def importer(self, command, **options):
        self.commands.append(command)
        if command[:2] == ["docker", "run"]:
            work = next(Path(value.split(":")[0]) for value in command if value.endswith(":/release/motis"))
            self.config = (work / "config.yml").read_text()
            (work / "data").mkdir(exist_ok=True)
            self.found = {str(path.relative_to(work / "data")): path.read_bytes() for path in (work / "data").rglob("*") if path.is_file()}
            (work / "data" / "tt.bin").write_bytes(b"timetable")
            # MOTIS appends the courses of routes it computed.
            with open(work / "data" / "routed_shapes_data.bin", "ab") as shapes:
                shapes.write(b"+route")

    def build(self, **options):
        with mock.patch.object(releases.os, "chown") as chown:
            release = releases.build(self.inputs, today=date(2026, 11, 21), world=(self.world, {"file": "world.pmtiles"}), **options)
        self.assertIn(mock.call(releases.RELEASES / f"{release}.partial" / "motis", 65534, 65534), chown.call_args_list)
        return release, releases.manifest(release)

    def test_whole_timetables_and_germanys_streets_are_imported_without_network(self):
        release, value = self.build(bicycle=self.bicycle)
        folder = releases.RELEASES / release
        self.assertEqual(
            ("motis", {"search": "Deutschland", "bicycle": "Deutschland", "transit": "Deutschland"}, "Deutschland"),
            (value["transitRouter"], value["planningAreas"], value["planningArea"]),
        )
        self.assertEqual(
            {"motis": releases.MOTIS_IMAGE, "photon": releases.PHOTON_IMAGE, "graphhopper": releases.GRAPHHOPPER_IMAGE}, value["images"]
        )
        self.assertEqual(self.bicycle, value["bicycle"])
        # A full build imports its own search volume and drops the Germany-wide dump.
        self.assertEqual([f"open-maps-search-{release.lower()}"], self.imports)
        self.assertNotIn("reusedFrom", value)
        self.assertEqual(1_466_960, value["build"]["searchPlaces"])
        self.assertFalse((folder / "search.jsonl.zst").exists())
        self.assertEqual([5.86, 47.27, 15.04, 55.06], value["osm"]["bounds"])
        self.assertEqual(
            {"germany.osm.pbf", "search.jsonl.zst", "gtfs-de-fv.zip", "gtfs-de-rv.zip", "gtfs-de-nv.zip"}, set(value["sources"])
        )
        self.assertEqual(("gtfs.de", releases.TRANSIT_ATTRIBUTION), (value["timetable"]["source"], value["timetable"]["attribution"]))
        self.assertEqual(releases.REALTIME, value["realtime"])
        # Not cut: the feeds are the downloads, renamed; in the train feeds the long-distance routes are marked.
        self.assertEqual(gtfs(AREA_FEED), (folder / "nv.gtfs.zip").read_bytes())
        self.assertEqual(
            {"fv": 1, "rv": 0, "nv": 0}, {feed: info["longDistanceRoutes"] for feed, info in value["timetable"]["feeds"].items()}
        )
        # The test feed has no Bonn Hbf: the manifest says the correction found nothing to move.
        self.assertEqual(
            {"nv": {"1ku8": "missing"}},
            {feed: info["stopCorrections"] for feed, info in value["timetable"]["feeds"].items() if "stopCorrections" in info},
        )
        self.assertFalse(any((folder / f"gtfs-de-{feed}.zip").exists() for feed in releases.TRANSIT_FEEDS))
        self.assertEqual(("2026-11-21", "2026-12-20"), (value["timetable"]["firstDay"], value["timetable"]["lastDay"]))
        self.assertFalse(
            any((folder / name).exists() for name in ("graph.obj", "build-config.json", "router-config.json", "region.osm.pbf"))
        )
        self.assertTrue((folder / "motis" / "data" / "tt.bin").exists())
        importer = self.commands[-1]
        self.assertEqual(["--network", "none"], importer[importer.index("--network") : importer.index("--network") + 2])
        self.assertIn(f"{folder}.partial:/release:ro", importer)
        self.assertEqual(["-w", "/release/motis", releases.MOTIS_IMAGE, "import"], importer[-4:])
        self.assertIn("  first_day: 2026-11-21\n  num_days: 30\n", self.config)
        self.assertIn("osm: /release/germany.osm.pbf\n", self.config)
        self.assertIn(
            "    rv:\n      path: /release/rv.gtfs.zip\n      rt:\n        - url: http://realtime:8080/trip-updates/rv\n", self.config
        )
        self.assertIn("geocoding: false\n", self.config)
        # Rental bicycles come from the folder rental-fetch writes, while serving; the import has no network and needs none.
        self.assertIn(
            "gbfs:\n  feeds:\n    nextbike:\n      url: /rental/nextbike\n    callabike:\n      url: /rental/callabike\n"
            "  update_interval: 60\n  cache_size: 200\n",
            self.config,
        )
        # gtfs.de has no shapes.txt: MOTIS computes the courses along OSM's tracks and roads, else rides are straight lines.
        self.assertIn("  with_shapes: true\n", self.config)
        self.assertIn("  route_shapes:\n    mode: missing\n    n_threads: 8\n", self.config)
        self.assertEqual(["--cpus", "8"], importer[importer.index("--cpus") : importer.index("--cpus") + 2])
        self.assertEqual({}, self.found)
        self.assertEqual(releases.RENTAL, value["rental"])
        self.assertTrue(value["routeShapes"])
        self.assertEqual(["docker", "build", "-q", "-t", releases.MOTIS_IMAGE], self.commands[0][:5])

    def test_a_delfi_release_plans_with_delfi_and_gtfs_des_long_distance_feed(self):
        """DELFI for regional and local transit, gtfs.de only for DB Fernverkehr, whose realtime DELFI lacks."""
        (self.inputs / "delfi.zip").write_bytes(gtfs(DELFI_FEED))
        release, value = self.build(bicycle=self.bicycle, timetable="delfi")
        folder = releases.RELEASES / release
        self.assertEqual({"germany.osm.pbf", "search.jsonl.zst", "gtfs-de-fv.zip", "delfi.zip"}, set(value["sources"]))
        self.assertEqual("CC BY 4.0, DELFI e.V.", value["sources"]["delfi.zip"]["license"])
        timetable = value["timetable"]
        self.assertEqual(
            ("delfi", releases.DELFI_ATTRIBUTION, ["fv", "delfi"]),
            (timetable["source"], timetable["attribution"], list(timetable["feeds"])),
        )
        self.assertEqual(
            {"agencies": ["DB Fernverkehr (Codesharing)", "DB Fernverkehr AG"], "routes": 3, "trips": 3},
            timetable["feeds"]["delfi"]["leftOut"],
        )
        self.assertEqual({"fv": 1, "delfi": 4}, {feed: info["longDistanceRoutes"] for feed, info in timetable["feeds"].items()})
        # The Bonn correction belongs to gtfs.de's local feed; DELFI has the platforms itself.
        self.assertFalse(any("stopCorrections" in info for info in timetable["feeds"].values()))
        self.assertEqual(["delfi.gtfs.zip", "fv.gtfs.zip"], sorted(path.name for path in folder.glob("*.gtfs.zip")))
        self.assertFalse(any((folder / name).exists() for name in ("delfi.zip", "gtfs-de-fv.zip")))
        # Realtime for gtfs.de's long-distance feed as before, DELFI's from its own stream; both through the own service.
        self.assertIn(
            "  datasets:\n    fv:\n      path: /release/fv.gtfs.zip\n      rt:\n        - url: http://realtime:8080/trip-updates/fv\n"
            "    delfi:\n      path: /release/delfi.gtfs.zip\n      rt:\n        - url: http://realtime:8080/trip-updates/delfi\n"
            "street_routing: true\n",
            self.config,
        )
        self.assertEqual({**releases.REALTIME, "delfi": releases.DELFI_REALTIME}, value["realtime"])
        importer = self.commands[-1]
        self.assertEqual(["--memory", "20g"], importer[importer.index("--memory") : importer.index("--memory") + 2])
        planned = Release.load(folder)
        self.assertEqual((True, releases.DELFI_ATTRIBUTION), (planned.regional_only, planned.status()["transitAttribution"]))
        self.assertEqual("delfi", releases.timetable_of(value))
        # App and website show DELFI as the source of timetable and realtime under its licences, gtfs.de for long distance.
        self.assertEqual(
            "Fahrplan- und Echtzeitdaten: DELFI e.V., CC BY 4.0 und CC BY-SA; Fernverkehr: gtfs.de, CC BY 4.0 und CC BY-SA 4.0; "
            "ohne Gewähr",
            planned.status()["transitAttribution"],
        )

    def test_the_gateway_plans_with_what_the_build_wrote(self):
        """The manifest's format lives in release.py both ways; what build writes, the gateway reads as these capabilities."""
        car = {"graph": "c1", "area": "Deutschland", "image": releases.GRAPHHOPPER_IMAGE, "bounds": [5.8, 47.2, 15.1, 55.1]}
        release, _ = self.build(bicycle=self.bicycle, car=car)
        planned = Release.load(releases.RELEASES / release)
        self.assertEqual((True, True, True, True), (planned.plannable, planned.transit, planned.rental, planned.regional_only))
        self.assertEqual((self.bicycle, car), (planned.graph("bicycle"), planned.graph("car")))
        self.assertEqual(["2026-11-21", "2026-12-20"], planned.service_days)
        self.assertEqual({"search": "Deutschland", "bicycle": "Deutschland", "car": "Deutschland", "transit": "Deutschland"}, planned.areas)
        # Transit within the OSM extract's box (5.86-15.04 E, 47.27-55.06 N): Köln inside, Paris and Basel outside.
        self.assertEqual(
            [False, True, True],
            [planned.beyond("transit", {"lat": lat, "lon": lon}) for lat, lon in ((50.94, 6.96), (48.85, 2.35), (47.26, 7.59))],
        )
        self.assertEqual(
            {"error": "outside_area", "points": ["destination", "start"], "area": "Deutschland"},
            planned.outside("transit", ["start", "destination"]),
        )
        status = planned.status()
        self.assertEqual(
            (release, "Deutschland", releases.TRANSIT_ATTRIBUTION, True, {"attribution": releases.RENTAL["attribution"]}),
            (status["id"], status["planningArea"], status["transitAttribution"], status["regionalOnly"], status["rental"]),
        )
        self.assertEqual({"firstDay": "2026-11-21", "lastDay": "2026-12-20", "feedVersion": None}, status["timetable"])
        self.assertTrue({"search", "bicycle", "car", "transit", "rental-fetch"} <= set(releases.stack_services(releases.manifest(release))))

    def test_without_the_bicycle_graph_nothing_is_built(self):
        with self.assertRaisesRegex(releases.Rejected, "bicycle graph"):
            releases.build(self.inputs)
        self.assertEqual([], list(releases.RELEASES.iterdir()))

    def test_a_failed_import_leaves_nothing_behind(self):
        def broken(command, **options):
            if command[:2] == ["docker", "run"]:
                raise releases.subprocess.CalledProcessError(1, command)

        releases.run = broken
        with mock.patch.object(releases.subprocess, "run"), self.assertRaisesRegex(releases.Rejected, "transit import failed"):
            self.build(bicycle=self.bicycle)
        self.assertEqual([], list(releases.RELEASES.iterdir()))

    def old_release(self, osm=True):
        """An active release whose Germany extract, search volume and world tiles a timetable-only build takes over."""
        (releases.RELEASES / "old").mkdir()
        if osm:
            (releases.RELEASES / "old" / "germany.osm.pbf").write_bytes(pbf(1_794_787_200, bounds=(5.86, 47.27, 15.04, 55.06)))
        self.osm_source = {"url": releases.BICYCLE_SOURCE["url"], "sha256": "abc", "retrievedAt": "2026-11-18T02:00:00+00:00"}
        releases.save_manifest(
            "old",
            {
                "id": "old",
                "searchVolume": "open-maps-search-old",
                "planningAreas": {"search": "Köln–Bonn"},
                "sources": {"germany.osm.pbf": self.osm_source},
                "build": {"searchVolumeBytes": 7_000_000_000},
            },
        )

    def test_new_timetables_take_over_osm_search_and_world_tiles_and_import_only_the_timetables(self):
        self.old_release()
        (self.inputs / "germany.osm.pbf").unlink()
        (self.inputs / "search.jsonl.zst").unlink()
        release, value = self.build(bicycle=self.bicycle, base="old")
        self.assertEqual([], self.imports)
        self.assertEqual(
            ("open-maps-search-old", "old", 7_000_000_000),
            (value["searchVolume"], value["reusedFrom"], value["build"]["searchVolumeBytes"]),
        )
        self.assertEqual(self.osm_source, value["sources"]["germany.osm.pbf"])
        self.assertTrue((releases.RELEASES / release / "germany.osm.pbf").samefile(releases.RELEASES / "old" / "germany.osm.pbf"))
        self.assertTrue((releases.RELEASES / release / "motis" / "data" / "tt.bin").exists())
        self.assertEqual("2026-12-20", value["timetable"]["lastDay"])
        # A taken-over search index covers what it covered when it was built, not what a new full build would cover.
        self.assertEqual({"search": "Köln–Bonn", "bicycle": "Deutschland", "transit": "Deutschland"}, value["planningAreas"])

    def test_a_failed_timetable_only_build_never_removes_the_search_volume_it_shares(self):
        self.old_release()

        def broken(command, **options):
            if command[:2] == ["docker", "run"]:
                raise releases.subprocess.CalledProcessError(1, command)

        releases.run = broken
        with mock.patch.object(releases.subprocess, "run") as docker, self.assertRaisesRegex(releases.Rejected, "transit import failed"):
            self.build(bicycle=self.bicycle, base="old")
        self.assertFalse(any("volume" in call.args[0] for call in docker.call_args_list))
        self.assertEqual(["old"], [folder.name for folder in releases.RELEASES.iterdir()])

    def test_a_base_without_germanys_extract_gives_only_its_search_and_the_streets_are_downloaded(self):
        (releases.RELEASES / "old").mkdir()
        search = {"url": releases.SOURCES["search.jsonl.zst"]["url"], "sha256": "abc"}
        releases.save_manifest(
            "old",
            {
                "id": "old",
                "searchVolume": "open-maps-search-old",
                "planningAreas": {"search": "Deutschland"},
                "sources": {"search.jsonl.zst": search},
                "build": {"searchVolumeBytes": 7},
            },
        )
        release, value = self.build(bicycle=self.bicycle, base="old")
        self.assertEqual(("open-maps-search-old", search), (value["searchVolume"], value["sources"]["search.jsonl.zst"]))
        self.assertEqual(
            hashlib.sha256((self.inputs / "germany.osm.pbf").read_bytes()).hexdigest(), value["sources"]["germany.osm.pbf"]["sha256"]
        )
        # The next one links Germany's extract (renamed: both are built in one second).
        (releases.RELEASES / release).rename(releases.RELEASES / "first")
        (self.inputs / "germany.osm.pbf").unlink()
        newer, _ = self.build(bicycle=self.bicycle, base="first")
        self.assertTrue((releases.RELEASES / newer / "germany.osm.pbf").samefile(releases.RELEASES / "first" / "germany.osm.pbf"))

    def test_a_release_on_the_same_osm_extract_starts_from_the_route_courses_already_computed(self):
        first, _ = self.build(bicycle=self.bicycle)
        (releases.RELEASES / first).rename(releases.RELEASES / "first")
        data = releases.RELEASES / "first" / "motis" / "data"
        (data / "routed_shapes_cache.mdb").write_bytes(b"cache")
        (data / "meta").mkdir()
        # As MOTIS 2.11.4 writes it; the timetable's hash stays behind, so MOTIS computes the new timetable's routes.
        (data / "meta" / "route_shapes.json").write_text(
            json.dumps(
                {"tt": 11, "osm": 12345678901234567890, "routed_shapes_ver": 3, "route_shapes_mode": 0, "cache_reuse_old_osm_data": False}
            )
        )
        (data / "meta" / "tt.json").write_text("{}")
        with mock.patch.object(releases.os, "chown") as chown:
            weekly = releases.build(
                self.inputs, today=date(2026, 11, 21), world=(self.world, {"file": "world.pmtiles"}), bicycle=self.bicycle, base="first"
            )
        self.assertEqual({"routed_shapes_data.bin", "routed_shapes_cache.mdb", "meta/route_shapes.json"}, set(self.found))
        self.assertEqual((b"+route", b"cache"), (self.found["routed_shapes_data.bin"], self.found["routed_shapes_cache.mdb"]))
        self.assertEqual(
            {"osm": 12345678901234567890, "routed_shapes_ver": 3, "cache_reuse_old_osm_data": False},
            json.loads(self.found["meta/route_shapes.json"]),
        )
        work = releases.RELEASES / f"{weekly}.partial" / "motis" / "data"
        for path in (work, work / "meta", work / "meta" / "route_shapes.json", work / "routed_shapes_cache.mdb"):
            self.assertIn(mock.call(path, 65534, 65534), chown.call_args_list)
        # Copied, not linked: MOTIS appends to them and the base must stay as it is for a rollback.
        self.assertEqual(b"+route", (data / "routed_shapes_data.bin").read_bytes())
        self.assertEqual(b"+route+route", (releases.RELEASES / weekly / "motis" / "data" / "routed_shapes_data.bin").read_bytes())

    def test_without_motis_meta_nothing_is_taken_over_since_motis_would_delete_the_cache_anyway(self):
        first, _ = self.build(bicycle=self.bicycle)
        (releases.RELEASES / first).rename(releases.RELEASES / "first")
        self.build(bicycle=self.bicycle, base="first")
        self.assertEqual({}, self.found)

    def test_a_new_osm_extract_computes_all_route_courses_afresh(self):
        first, _ = self.build(bicycle=self.bicycle)
        (releases.RELEASES / first).rename(releases.RELEASES / "first")
        (releases.RELEASES / "first" / "motis" / "data" / "meta").mkdir()
        (releases.RELEASES / "first" / "motis" / "data" / "meta" / "route_shapes.json").write_text('{"osm": 1, "routed_shapes_ver": 3}')
        # The base links no extract of its own here (as after a full refresh), so the new release downloads one.
        (releases.RELEASES / "first" / "germany.osm.pbf").unlink()
        self.build(bicycle=self.bicycle, base="first")
        self.assertEqual({}, self.found)


class SearchDumpTest(unittest.TestCase):
    def test_the_whole_dump_reaches_the_import_and_its_places_are_counted(self):
        def place(name, lon, lat):
            return (
                json.dumps({"type": "Place", "content": [{"name": {"name": name}, "centroid": [lon, lat]}]}, separators=(",", ":")).encode()
                + b"\n"
            )

        header = b'{"type":"NominatimDumpFile","content":{"version":"0.1.0"}}\n'
        lines = [
            header,
            b' {"type":"CountryInfo","content":[]}\n',
            place("Bonn", 7.1, 50.73),
            place("Berlin", 13.4, 52.52),
            place("München", 11.58, 48.14),
        ]
        kept = []
        places = releases.counted_places(iter(lines))
        try:
            while True:
                kept.append(next(places))
        except StopIteration as done:
            count = done.value
        self.assertEqual(lines, kept)
        self.assertEqual(3, count)


class BicycleGraphTest(unittest.TestCase):
    def setUp(self):
        self.saved = {name: getattr(releases, name) for name in ("BICYCLE", "CAR", "run", "street_graph")}
        releases.BICYCLE, releases.CAR = Path(tempfile.mkdtemp()) / "bicycle", Path(tempfile.mkdtemp()) / "car"
        self.inputs = Path(tempfile.mkdtemp())
        (self.inputs / "bicycle.osm.pbf").write_bytes(pbf(1_794_787_200))
        (self.inputs / "car.osm.pbf").write_bytes(pbf(1_794_787_200))
        self.commands = []

    def tearDown(self):
        for name, value in self.saved.items():
            setattr(releases, name, value)

    def importer(self, command, **options):
        self.commands.append(command)
        if command[:2] == ["docker", "run"]:
            graph = next(Path(value.split(":")[0]) for value in command if value.endswith(":/graph"))
            (graph / "properties").write_text("graph")

    def test_the_graph_is_built_without_network_from_the_extract_and_the_extract_is_not_kept(self):
        releases.run = self.importer
        with mock.patch.object(releases.os, "chown"):
            info = releases.bicycle_graph(self.inputs)
        folder = releases.BICYCLE / info["graph"]
        self.assertTrue((folder / "graph" / "properties").exists())
        self.assertFalse((folder / "bicycle.osm.pbf").exists())
        self.assertEqual(info, releases.graph_info("bicycle", info["graph"]))
        self.assertEqual(("Deutschland", releases.GRAPHHOPPER_IMAGE), (info["area"], info["image"]))
        self.assertEqual(info["osm"]["bounds"], info["bounds"])
        importer = self.commands[-1]
        self.assertEqual(["--network", "none"], importer[importer.index("--network") : importer.index("--network") + 2])
        self.assertIn(f"{folder}.partial/bicycle.osm.pbf:/source/bicycle.osm.pbf:ro", importer)
        self.assertEqual(["import", "/opt/bicycle.yml"], importer[-2:])

    def test_the_car_graph_is_built_into_mapped_files_with_a_smaller_heap(self):
        releases.run = self.importer
        with mock.patch.object(releases.os, "chown"):
            info = releases.car_graph(self.inputs)
        folder = releases.CAR / info["graph"]
        self.assertTrue((folder / "graph" / "properties").exists())
        self.assertFalse((folder / "car.osm.pbf").exists())
        self.assertEqual(info, releases.graph_info("car", info["graph"]))
        self.assertEqual([], list(releases.BICYCLE.iterdir()) if releases.BICYCLE.exists() else [])
        importer = self.commands[-1]
        self.assertEqual(["--network", "none"], importer[importer.index("--network") : importer.index("--network") + 2])
        self.assertIn(f"{folder}.partial/car.osm.pbf:/source/car.osm.pbf:ro", importer)
        self.assertEqual(["import", "/opt/car.yml"], importer[-2:])
        self.assertEqual("10g", importer[importer.index("--memory") + 1])
        java = next(value for value in importer if value.startswith("JAVA_TOOL_OPTIONS="))
        self.assertIn("-Xmx6g", java)
        self.assertIn("-Ddw.graphhopper.graph.dataaccess.default_type=MMAP", java)

    def test_a_failed_import_leaves_nothing_behind(self):
        def broken(command, **options):
            if command[:2] == ["docker", "run"]:
                raise releases.subprocess.CalledProcessError(1, command)

        releases.run = broken
        with mock.patch.object(releases.os, "chown"), self.assertRaisesRegex(releases.Rejected, "bicycle graph build failed"):
            releases.bicycle_graph(self.inputs)
        self.assertEqual([], list(releases.BICYCLE.iterdir()))

    def test_the_graph_is_renewed_only_in_a_full_refresh_once_a_month_old_and_kept_when_that_fails(self):
        now = datetime(2026, 12, 20, 2, 0, tzinfo=UTC)
        current = {"bicycle": {"graph": "g1", "source": {"retrievedAt": "2026-11-25T16:00:00+00:00"}}}
        built = []
        releases.street_graph = lambda kind: built.append(kind) or {"graph": "g2"}
        self.assertEqual(current["bicycle"], releases.renewed_graph("bicycle", current, full=True, now=now))
        later = now + timedelta(days=5)
        self.assertEqual(current["bicycle"], releases.renewed_graph("bicycle", current, full=False, now=later))
        self.assertEqual({"graph": "g2"}, releases.renewed_graph("bicycle", current, full=True, now=later))
        self.assertIsNone(releases.renewed_graph("bicycle", {}, full=True, now=later))
        self.assertEqual(["bicycle"], built)
        car = {"car": {"graph": "c1", "source": {"retrievedAt": "2026-11-25T16:00:00+00:00"}}}
        self.assertEqual({"graph": "g2"}, releases.renewed_graph("car", car, full=True, now=later))
        self.assertEqual(["bicycle", "car"], built)
        releases.street_graph = lambda kind: (_ for _ in ()).throw(releases.Rejected("download failed"))
        self.assertEqual(current["bicycle"], releases.renewed_graph("bicycle", current, full=True, now=later))
        # A broken image build is no reason to hold back the night's release either.
        releases.street_graph = lambda kind: (_ for _ in ()).throw(releases.subprocess.CalledProcessError(1, ["docker", "build"]))
        self.assertEqual(car["car"], releases.renewed_graph("car", car, full=True, now=later))


class UpdateScheduleTest(unittest.TestCase):
    SATURDAY = datetime(2026, 11, 28, tzinfo=UTC)

    def at(self, hour, minute=0, day=SATURDAY):
        return day.replace(hour=hour, minute=minute)

    def test_the_saturday_window_polls_often_only_until_this_weeks_publication_is_in(self):
        last_week = self.at(9, 42) - timedelta(days=7)
        self.assertTrue(releases.publication_check_due(self.at(9, 35), last_week))
        self.assertTrue(releases.publication_check_due(self.at(9, 35), None))
        today = self.at(9, 42)
        self.assertFalse(releases.publication_check_due(self.at(9, 50), today))
        self.assertTrue(releases.publication_check_due(self.at(11, 0), today))
        self.assertTrue(releases.publication_check_due(self.at(14, 0), today))
        self.assertTrue(releases.publication_check_due(self.at(9, 50) - timedelta(days=1), last_week))

    def test_the_saturday_night_polls_every_quarter_hour_until_this_weeks_publication_is_in(self):
        last_week = self.at(9, 42) - timedelta(days=7)
        self.assertTrue(releases.publication_check_due(self.at(2, 45), last_week))
        tonight = self.at(2, 38)
        self.assertFalse(releases.publication_check_due(self.at(3, 15), tonight))
        self.assertFalse(releases.publication_check_due(self.at(9, 35), tonight))
        self.assertTrue(releases.publication_check_due(self.at(4, 0), tonight))
        # Friday night before midnight UTC stays hourly.
        self.assertTrue(releases.publication_check_due(self.at(23, 15) - timedelta(days=1), last_week))

    def test_osm_and_search_are_refreshed_at_night_once_six_days_old_and_tried_once_per_night(self):
        sunday = self.SATURDAY + timedelta(days=1)

        def current(age):
            return {"sources": {"germany.osm.pbf": {"retrievedAt": (self.at(2, day=sunday) - age).isoformat()}}}

        self.assertTrue(releases.base_refresh_due(self.at(2, day=sunday), current(timedelta(days=6)), None))
        self.assertFalse(releases.base_refresh_due(self.at(2, day=sunday), current(timedelta(days=5, hours=23)), None))
        self.assertFalse(releases.base_refresh_due(self.at(10, day=sunday), current(timedelta(days=9)), None))
        self.assertFalse(releases.base_refresh_due(self.at(2, day=sunday), current(timedelta(days=9)), "2026-11-29"))
        self.assertTrue(releases.base_refresh_due(self.at(2, day=sunday), current(timedelta(days=9)), "2026-11-28"))
        self.assertTrue(releases.base_refresh_due(self.at(2, day=sunday), {}, None))

    def test_saturday_night_is_left_to_the_new_timetables(self):
        # A new extract computes all courses afresh; the timetables published that night would wait 1.5 hours for it.
        self.assertFalse(releases.base_refresh_due(self.at(2), {}, None))
        self.assertTrue(releases.base_refresh_due(self.at(2) - timedelta(days=1), {}, None))


class PublishedTest(unittest.TestCase):
    def test_a_conditional_head_keeps_the_known_publication_until_a_new_one_appears(self):
        newest, seen = ["Sat, 21 Nov 2026 09:42:00 GMT"], []

        class Feed(BaseHTTPRequestHandler):
            def log_message(self, *_):
                pass

            def do_HEAD(self):
                seen.append((self.command, self.headers.get("If-Modified-Since")))
                self.send_response(304 if self.headers.get("If-Modified-Since") == newest[0] else 200)
                self.send_header("Last-Modified", newest[0])
                self.end_headers()

        server = ThreadingHTTPServer(("127.0.0.1", 0), Feed)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        url = f"http://127.0.0.1:{server.server_port}/nv_free/latest.zip"
        try:
            known = releases.published(url)
            self.assertEqual(known, releases.published(url, since=known))
            newest[0] = "Sat, 28 Nov 2026 09:40:00 GMT"
            self.assertEqual(newest[0], releases.published(url, since=known))
        finally:
            server.shutdown()
            server.server_close()
        self.assertEqual([("HEAD", None), ("HEAD", known), ("HEAD", known)], seen)


class DownloadTest(unittest.TestCase):
    def test_a_stream_that_ends_early_is_resumed_until_the_announced_size(self):
        payload = bytes(range(256)) * 4096
        served = []

        class Flaky(BaseHTTPRequestHandler):
            def log_message(self, *_):
                pass

            def do_GET(self):
                start = int(self.headers.get("Range", "bytes=0-")[6:].rstrip("-") or 0)
                served.append(start)
                body = payload[start:]
                self.send_response(206 if start else 200)
                if start:
                    self.send_header("Content-Range", f"bytes {start}-{len(payload) - 1}/{len(payload)}")
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                # The first answer stops halfway without an error, like a CDN dropping a long transfer.
                self.wfile.write(body[: len(body) // 2] if len(served) == 1 else body)
                self.close_connection = True

        server = ThreadingHTTPServer(("127.0.0.1", 0), Flaky)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        try:
            target = Path(tempfile.mkdtemp()) / "tiles.pmtiles"
            releases.download(f"http://127.0.0.1:{server.server_port}/tiles.pmtiles", target)
        finally:
            server.shutdown()
            server.server_close()
        self.assertEqual(payload, target.read_bytes())
        self.assertEqual([0, len(payload) // 2], served)


class ActivationTest(unittest.TestCase):
    def setUp(self):
        root = Path(tempfile.mkdtemp())
        self.saved = {
            name: getattr(releases, name) for name in ("RELEASES", "REGISTRY", "MAINTENANCE", "ENV", "compose", "wait_until_answering")
        }
        releases.RELEASES, releases.REGISTRY = root / "releases", root / "releases.json"
        releases.MAINTENANCE, releases.ENV = root / "state" / "maintenance", root / ".env"
        self.switches, self.failing, self.maintenance_seen, self.compose_calls = [], set(), [], []
        releases.compose = self.compose
        releases.wait_until_answering = self.answer
        for release, validated in (("old", True), ("new", True), ("unchecked", False)):
            (releases.RELEASES / release).mkdir(parents=True)
            releases.save_manifest(
                release,
                {
                    "id": release,
                    "searchVolume": f"search-{release}",
                    "timetable": {"firstDay": "2026-09-02", "lastDay": "2026-12-12"},
                    "transitRouter": "motis",
                    "validation": {"passed": validated},
                    # A young graph, so an update never renews it here (see renewed_graph).
                    "bicycle": {"graph": f"g-{release}", "source": {"retrievedAt": "2026-11-20T02:00:00+00:00"}},
                },
            )
        releases.save_registry({"active": "old", "previous": None})

    def tearDown(self):
        for name, value in self.saved.items():
            setattr(releases, name, value)

    def compose(self, project, environment, *arguments):
        self.compose_calls.append((project, environment["OPEN_MAPS_SEARCH_VOLUME"], arguments))
        if project == releases.LIVE_PROJECT and arguments[0] == "up":
            self.switches.append((project, environment["OPEN_MAPS_DATA_DIR"]))

    def answer(self, port, value, timeout, token=None, search=True, project=None):
        # Each stack's rental bicycles are in its own volume, which the rental probe reads.
        self.assertEqual(releases.VALIDATION_PROJECT if port == releases.VALIDATION_PORT else releases.LIVE_PROJECT, project)
        if port == releases.VALIDATION_PORT:
            self.validation_search = search
            return []
        self.assertTrue(search)
        self.maintenance_seen.append(releases.MAINTENANCE.exists())
        self.assertEqual(releases.MAINTENANCE.read_text(), token)
        self.assertIn("switchingTo", releases.registry())
        active = Path(self.switches[-1][1]).name
        return [f"{active} broken"] if active in self.failing else []

    def test_validated_release_is_switched_in_under_maintenance(self):
        releases.activate("new")
        self.assertEqual({"active": "new", "previous": "old"}, releases.registry())
        self.assertEqual([True], self.maintenance_seen)
        self.assertFalse(releases.MAINTENANCE.exists())
        self.assertIn("OPEN_MAPS_SEARCH_VOLUME=search-new", releases.ENV.read_text())
        self.assertIn("OPEN_MAPS_BICYCLE_DIR=" + str(releases.BICYCLE / "g-new" / "graph"), releases.ENV.read_text())
        self.assertEqual(1, len(releases.manifest("new")["activations"]))

    def test_a_release_from_before_motis_is_never_switched_in_again_also_not_by_a_rollback(self):
        """OTP is gone: the gateway could neither route bicycles nor plan transit with such a release."""
        releases.save_manifest(
            "old", {"id": "old", "searchVolume": "search-old", "planningArea": "Köln–Bonn", "validation": {"passed": True}}
        )
        releases.activate("new")
        with self.assertRaisesRegex(releases.Rejected, "not built for MOTIS"):
            releases.rollback()
        with self.assertRaisesRegex(releases.Rejected, "not built for MOTIS"):
            releases.activate("old")
        self.assertEqual({"active": "new", "previous": "old"}, releases.registry())
        self.assertEqual(["new"], [Path(path).name for _, path in self.switches])
        self.assertFalse(releases.MAINTENANCE.exists())

    def test_failing_release_brings_the_last_good_one_back(self):
        self.failing.add("new")
        with self.assertRaisesRegex(releases.Rejected, "new broken"):
            releases.activate("new")
        self.assertEqual(["new", "old"], [Path(path).name for _, path in self.switches])
        self.assertEqual({"active": "old", "previous": None}, releases.registry())
        self.assertIn("OPEN_MAPS_DATA_DIR=" + str(releases.RELEASES / "old"), releases.ENV.read_text())
        self.assertNotIn("switchingTo", releases.registry())
        self.assertFalse(releases.MAINTENANCE.exists())

    def run_update(self, now, announced):
        calls, saved = [], {name: getattr(releases, name) for name in ("published", "build", "validate", "activate", "prune")}
        releases.published = lambda url, since=None: (
            calls.append(("head", since)) or (announced[url] if isinstance(announced, dict) else announced)
        )
        self.graphs, self.timetables = [], []
        releases.build = lambda world=None, base=None, bicycle=None, car=None, timetable=None: (
            calls.append(("build", world, base)) or self.graphs.append((bicycle, car)) or self.timetables.append(timetable) or "fresh"
        )
        releases.validate = lambda release, timeout=900: calls.append(("validate", release))
        releases.activate = lambda release, timeout=900: calls.append(("activate", release))
        releases.prune = lambda: calls.append(("prune",))
        try:
            releases.update(now=now)
        finally:
            for name, value in saved.items():
                setattr(releases, name, value)
        return calls

    def test_update_builds_only_timetables_once_per_publication_and_keeps_world_tiles_osm_and_search(self):
        published = "Sat, 14 Nov 2026 09:28:21 GMT"
        old = releases.manifest("old")
        osm = {"retrievedAt": "2026-11-26T02:00:00+00:00"}
        releases.save_manifest(
            "old",
            {
                **old,
                "sources": {"gtfs-de-nv.zip": {"lastModified": published}, "germany.osm.pbf": osm},
                "tiles": {"file": "world.pmtiles", "run": "r1"},
                "images": {"photon": releases.PHOTON_IMAGE},
            },
        )
        (releases.RELEASES / "old" / "germany.osm.pbf").write_bytes(b"osm")
        saturday = datetime(2026, 11, 28, 9, 45, tzinfo=UTC)
        self.assertEqual([("head", published)], self.run_update(saturday, published))
        newer = "Sat, 28 Nov 2026 09:42:00 GMT"
        world = (releases.RELEASES / "old" / "world.pmtiles", {"file": "world.pmtiles", "run": "r1"})
        self.assertEqual(
            [("head", published), ("prune",), ("build", world, "old"), ("validate", "fresh"), ("activate", "fresh"), ("prune",)],
            self.run_update(saturday, newer),
        )
        self.assertEqual(newer, releases.registry()["lastAttempt"])
        self.assertEqual([], self.run_update(saturday + timedelta(minutes=5), newer))
        self.assertEqual([("head", published)], self.run_update(saturday + timedelta(minutes=75), newer))

    def test_a_delfi_release_follows_delfis_and_gtfs_des_long_distance_publications_and_stays_delfi(self):
        """Both realtime streams only match their newest timetables, so a new publication of either renews the release."""
        fv, delfi = "Sat, 28 Nov 2026 09:40:00 GMT", "Sat, 28 Nov 2026 16:35:18 GMT"
        old = releases.manifest("old")
        releases.save_manifest(
            "old",
            {
                **old,
                "timetable": {**old["timetable"], "source": "delfi"},
                "sources": {
                    "gtfs-de-fv.zip": {"lastModified": fv},
                    "delfi.zip": {"lastModified": delfi},
                    "germany.osm.pbf": {"retrievedAt": "2026-12-04T02:00:00+00:00"},
                },
            },
        )

        def urls(fv_now, delfi_now):
            return {releases.SOURCES["gtfs-de-fv.zip"]["url"]: fv_now, releases.DELFI_URL: delfi_now}

        tuesday = datetime(2026, 12, 1, 10, 0, tzinfo=UTC)
        self.assertEqual([("head", fv), ("head", delfi)], self.run_update(tuesday, urls(fv, delfi)))
        newer = "Sat, 05 Dec 2026 16:30:00 GMT"
        calls = self.run_update(tuesday.replace(day=5, hour=17), urls(fv, newer))
        self.assertEqual([("head", fv), ("head", delfi), ("prune",), ("build", None, None)], calls[:4])
        self.assertEqual(["delfi"], self.timetables)
        self.assertEqual([fv, newer], releases.registry()["lastAttempt"])
        # Attempted once: the same publications build nothing again, a new long-distance feed does.
        self.assertEqual([("head", fv), ("head", delfi)], self.run_update(tuesday.replace(day=5, hour=18), urls(fv, newer)))
        calls = self.run_update(tuesday.replace(day=5, hour=19), urls("Sat, 05 Dec 2026 18:40:00 GMT", newer))
        self.assertIn(("build", None, None), calls)
        self.assertEqual(["delfi"], self.timetables)

    def test_a_failed_build_is_tried_again_and_without_a_reusable_base_everything_is_rebuilt(self):
        old = releases.manifest("old")
        releases.save_manifest("old", {**old, "sources": {"gtfs-de-nv.zip": {"lastModified": "Sat, 14 Nov 2026 09:28:21 GMT"}}})
        saved = releases.build
        releases.build = lambda world=None, base=None, bicycle=None, car=None, timetable=None: (_ for _ in ()).throw(
            releases.Rejected("download failed")
        )
        try:
            with self.assertRaises(releases.Rejected):
                releases.update(now=datetime(2026, 11, 28, 9, 45, tzinfo=UTC))
        finally:
            releases.build = saved
        self.assertNotIn("lastAttempt", releases.registry())
        calls = self.run_update(datetime(2026, 11, 28, 9, 50, tzinfo=UTC), "Sat, 28 Nov 2026 09:42:00 GMT")
        self.assertIn(("build", None, None), calls)

    def test_new_timetables_on_a_release_with_a_nominatim_search_rebuild_the_search_too(self):
        published = "Sat, 14 Nov 2026 09:28:21 GMT"
        old = releases.manifest("old")
        releases.save_manifest(
            "old",
            {
                **old,
                "sources": {"gtfs-de-nv.zip": {"lastModified": published}, "germany.osm.pbf": {"retrievedAt": "2026-11-26T02:00:00+00:00"}},
                "images": {"nominatim": "mediagis/nominatim:5.3"},
            },
        )
        (releases.RELEASES / "old" / "germany.osm.pbf").write_bytes(b"osm")
        calls = self.run_update(datetime(2026, 11, 28, 9, 50, tzinfo=UTC), "Sat, 28 Nov 2026 09:42:00 GMT")
        self.assertIn(("build", None, None), calls)

    def test_osm_and_search_are_renewed_at_night_with_a_full_build(self):
        published = "Sat, 21 Nov 2026 09:42:00 GMT"
        old = releases.manifest("old")
        releases.save_manifest(
            "old",
            {
                **old,
                "sources": {"gtfs-de-nv.zip": {"lastModified": published}, "germany.osm.pbf": {"retrievedAt": "2026-11-21T10:03:47+00:00"}},
            },
        )
        (releases.RELEASES / "old" / "germany.osm.pbf").write_bytes(b"osm")
        self.assertEqual([("head", published)], self.run_update(datetime(2026, 11, 27, 2, 0, tzinfo=UTC), published))
        self.assertEqual([("head", published)], self.run_update(datetime(2026, 11, 28, 2, 0, tzinfo=UTC), published))
        night = datetime(2026, 11, 29, 2, 0, tzinfo=UTC)
        self.assertEqual(
            [("head", published), ("prune",), ("build", None, None), ("validate", "fresh"), ("activate", "fresh"), ("prune",)],
            self.run_update(night, published),
        )
        self.assertEqual("2026-11-29", releases.registry()["lastBaseAttempt"])
        self.assertEqual([("head", published)], self.run_update(night.replace(hour=3), published))

    def test_validation_leaves_out_the_search_the_live_stack_runs_on_and_activation_probes_it(self):
        releases.save_manifest("new", {**releases.manifest("new"), "searchVolume": "search-old", "validation": {}})
        releases.validate("new")
        self.assertEqual(
            (
                releases.VALIDATION_PROJECT,
                "search-old",
                ("up", "-d", "--build", "--quiet-pull", "edge", "gateway", "realtime-fetch", "realtime", "bicycle", "transit", "tiles"),
            ),
            self.compose_calls[0],
        )
        services = re.findall(r"^  ([a-z-]+):$", (releases.ROOT / "compose.yaml").read_text().split("\nnetworks:")[0], re.M)
        self.assertEqual(sorted(services), sorted(releases.SERVICES))
        self.assertFalse(self.validation_search)
        self.assertFalse(releases.manifest("new")["validation"]["searchProbed"])
        releases.activate("new")
        self.assertEqual({"active": "new", "previous": "old"}, releases.registry())
        self.assertIn("OPEN_MAPS_SEARCH_VOLUME=search-old", releases.ENV.read_text())

    def test_a_release_with_its_own_search_volume_is_validated_with_search(self):
        releases.validate("new")
        self.assertEqual(
            (
                "up",
                "-d",
                "--build",
                "--quiet-pull",
                "edge",
                "gateway",
                "realtime-fetch",
                "realtime",
                "search",
                "bicycle",
                "transit",
                "tiles",
            ),
            self.compose_calls[0][2],
        )
        self.assertTrue(self.validation_search)

    def test_a_release_with_a_car_graph_runs_the_car_service_and_a_rollback_stops_it(self):
        car = {"graph": "c1", "area": "Deutschland", "bounds": [5.8, 47.2, 15.1, 55.1]}
        releases.save_manifest("new", {**releases.manifest("new"), "car": car})
        releases.validate("new")
        self.assertEqual(
            (
                "up",
                "-d",
                "--build",
                "--quiet-pull",
                "edge",
                "gateway",
                "realtime-fetch",
                "realtime",
                "search",
                "bicycle",
                "car",
                "transit",
                "tiles",
            ),
            self.compose_calls[0][2],
        )
        releases.activate("new")
        self.assertIn("OPEN_MAPS_CAR_DIR=" + str(releases.CAR / "c1" / "graph"), releases.ENV.read_text())
        self.assertEqual(("rm", "--stop", "--force", "rental-fetch"), self.compose_calls[-1][2])
        releases.rollback()
        self.assertEqual(("rm", "--stop", "--force", "car", "rental-fetch"), self.compose_calls[-1][2])
        self.assertNotIn("OPEN_MAPS_CAR_DIR", releases.ENV.read_text())

    def test_switching_to_a_release_that_runs_every_optional_service_removes_none(self):
        """5.12.2026: compose rm without service names removed the whole live stack, also on the rollback."""
        car = {"graph": "c1", "area": "Deutschland", "bounds": [5.8, 47.2, 15.1, 55.1]}
        for release in ("old", "new"):
            releases.save_manifest(release, {**releases.manifest(release), "car": car, "rental": releases.RENTAL})
        self.failing.add("new")
        with self.assertRaises(releases.Rejected):
            releases.activate("new")
        self.assertEqual(["new", "old"], [Path(path).name for _, path in self.switches])
        removals = [
            arguments
            for project, _, arguments in self.compose_calls
            if project == releases.LIVE_PROJECT and arguments[0] in ("rm", "down", "stop")
        ]
        self.assertEqual([], removals)

    def test_a_full_refresh_renews_the_car_graph_only_in_a_night_the_bicycle_graph_stays(self):
        old = releases.manifest("old")
        stale = {"retrievedAt": "2026-10-01T02:00:00+00:00"}
        releases.save_manifest(
            "old",
            {
                **old,
                "transitRouter": "motis",
                "images": {"photon": releases.PHOTON_IMAGE},
                "sources": {"gtfs-de-nv.zip": {"lastModified": "Sat, 21 Nov 2026 09:28:21 GMT"}, "germany.osm.pbf": stale},
                "bicycle": {"graph": "b1", "source": stale},
                "car": {"graph": "c1", "source": stale},
            },
        )
        built = []
        with mock.patch.object(releases, "street_graph", lambda kind: built.append(kind) or {"graph": f"{kind}-new"}):
            self.run_update(datetime(2026, 11, 27, 2, 0, tzinfo=UTC), "Sat, 21 Nov 2026 09:28:21 GMT")
            self.assertEqual(["bicycle"], built)
            self.assertEqual([({"graph": "bicycle-new"}, {"graph": "c1", "source": stale})], self.graphs)
            releases.save_manifest(
                "old", {**releases.manifest("old"), "bicycle": {"graph": "b2", "source": {"retrievedAt": "2026-11-27T02:00:00+00:00"}}}
            )
            releases.save_registry({"active": "old", "previous": None})
            # Saturday night belongs to the new timetables; the next full refresh comes on Sunday.
            self.run_update(datetime(2026, 11, 29, 2, 0, tzinfo=UTC), "Sat, 21 Nov 2026 09:28:21 GMT")
        self.assertEqual(["bicycle", "car"], built)
        self.assertEqual({"graph": "car-new"}, self.graphs[-1][1])

    def test_rental_bicycles_are_fetched_only_for_releases_that_read_them(self):
        """Rental-fetch talks to nextbike; it runs only where MOTIS plans with its files, and a rollback stops it."""
        releases.save_manifest("new", {**releases.manifest("new"), "rental": releases.RENTAL})
        releases.validate("new")
        self.assertEqual(
            (
                "up",
                "-d",
                "--build",
                "--quiet-pull",
                "edge",
                "gateway",
                "realtime-fetch",
                "rental-fetch",
                "realtime",
                "search",
                "bicycle",
                "transit",
                "tiles",
            ),
            self.compose_calls[0][2],
        )
        releases.activate("new")
        self.assertEqual(("rm", "--stop", "--force", "car"), self.compose_calls[-1][2])
        releases.rollback()
        self.assertEqual(("rm", "--stop", "--force", "car", "rental-fetch"), self.compose_calls[-1][2])

    def test_nightly_releases_take_over_the_active_releases_germany_wide_streets_when_it_has_them(self):
        published = "Sat, 14 Nov 2026 09:28:21 GMT"
        old = releases.manifest("old")
        releases.save_manifest(
            "old",
            {
                **old,
                "transitRouter": "motis",
                "images": {"photon": releases.PHOTON_IMAGE},
                "sources": {"gtfs-de-nv.zip": {"lastModified": published}, "germany.osm.pbf": {"retrievedAt": "2026-11-26T02:00:00+00:00"}},
            },
        )
        calls = self.run_update(datetime(2026, 11, 28, 9, 50, tzinfo=UTC), "Sat, 28 Nov 2026 09:42:00 GMT")
        # Germany's extract is not in the release folder, so nothing can be taken over.
        self.assertIn(("build", None, None), calls)
        (releases.RELEASES / "old" / "germany.osm.pbf").write_bytes(b"osm")
        releases.save_registry({"active": "old", "previous": None})
        calls = self.run_update(datetime(2026, 11, 28, 10, 50, tzinfo=UTC), "Sat, 28 Nov 2026 10:42:00 GMT")
        self.assertIn(("build", None, "old"), calls)
        self.assertFalse(releases.base_refresh_due(datetime(2026, 11, 30, 2, 0, tzinfo=UTC), releases.manifest("old"), None))
        self.assertTrue(releases.base_refresh_due(datetime(2026, 12, 2, 2, 0, tzinfo=UTC), releases.manifest("old"), None))

    def test_a_release_can_be_built_on_the_active_search_streets_and_world_tiles(self):
        old = releases.manifest("old")
        tiles = {"file": "world.pmtiles", "run": "r1"}
        releases.save_manifest("old", {**old, "images": {"photon": releases.PHOTON_IMAGE}, "tiles": tiles, "bicycle": {"graph": "g1"}})
        builds = []
        with (
            mock.patch.object(releases, "build", lambda *args, **options: builds.append((args, options))),
            mock.patch.object(sys, "argv", ["data_release.py", "build", "--keep-active-base"]),
        ):
            releases.main()
        self.assertEqual(
            [
                (
                    (None,),
                    {
                        "extract": None,
                        "bicycle": {"graph": "g1"},
                        "car": None,
                        "world": (releases.RELEASES / "old" / "world.pmtiles", tiles),
                        "base": "old",
                        "timetable": "gtfs.de",
                    },
                )
            ],
            builds,
        )
        # A release is built from the active release's timetable unless told otherwise.
        releases.save_manifest("old", {**releases.manifest("old"), "timetable": {"source": "delfi"}})
        for argv, timetable in (
            (["data_release.py", "build"], "delfi"),
            (["data_release.py", "build", "--timetable", "gtfs.de"], "gtfs.de"),
        ):
            with (
                mock.patch.object(releases, "build", lambda *args, **options: builds.append((args, options))),
                mock.patch.object(sys, "argv", argv),
            ):
                releases.main()
            self.assertEqual(timetable, builds[-1][1]["timetable"])

    def test_a_new_car_graph_is_built_on_request_and_otherwise_taken_over_from_the_active_release(self):
        releases.save_manifest("old", {**releases.manifest("old"), "images": {"photon": releases.PHOTON_IMAGE}, "bicycle": {"graph": "g1"}})
        cars = []
        with (
            mock.patch.object(releases, "build", lambda *args, **options: cars.append(options["car"])),
            mock.patch.object(releases, "car_graph", lambda inputs=None: {"graph": "c-new"}),
            mock.patch.object(sys, "argv", ["data_release.py", "build", "--new-car-graph", "--keep-active-base"]),
        ):
            releases.main()
        releases.save_manifest("old", {**releases.manifest("old"), "car": {"graph": "c-new"}})
        with (
            mock.patch.object(releases, "build", lambda *args, **options: cars.append(options["car"])),
            mock.patch.object(sys, "argv", ["data_release.py", "build"]),
        ):
            releases.main()
        self.assertEqual([{"graph": "c-new"}, {"graph": "c-new"}], cars)
        releases.save_manifest("old", {"id": "old", "searchVolume": None})
        with (
            mock.patch.object(releases, "car_graph", lambda inputs=None: self.fail("built a graph for a release that cannot be built")),
            mock.patch.object(sys, "argv", ["data_release.py", "build", "--new-car-graph", "--keep-active-base"]),
            self.assertRaisesRegex(SystemExit, "no search index"),
        ):
            releases.main()

    def test_prune_removes_bicycle_and_car_graphs_no_release_uses_any_more(self):
        releases.BICYCLE, releases.CAR = Path(tempfile.mkdtemp()) / "bicycle", Path(tempfile.mkdtemp()) / "car"
        try:
            for folder in (releases.BICYCLE, releases.CAR):
                for graph in ("g-kept", "g-gone", "g-new.partial"):
                    (folder / graph / "graph").mkdir(parents=True)
            releases.save_manifest("old", {**releases.manifest("old"), "bicycle": {"graph": "g-kept"}, "car": {"graph": "g-kept"}})
            with mock.patch.object(releases.subprocess, "run"):
                releases.prune()
            for folder in (releases.BICYCLE, releases.CAR):
                self.assertEqual(["g-kept", "g-new.partial"], sorted(graph.name for graph in folder.iterdir()))
        finally:
            releases.BICYCLE, releases.CAR = releases.DATA / "bicycle", releases.DATA / "car"

    def test_prune_keeps_a_search_volume_a_kept_release_still_uses(self):
        for release, volume in (("older", "search-old"), ("oldest", "search-oldest")):
            (releases.RELEASES / release).mkdir()
            releases.save_manifest(release, {"id": release, "searchVolume": volume})
        releases.save_registry({"active": "old", "previous": "new"})
        with mock.patch.object(releases.subprocess, "run") as docker:
            releases.prune()
        removed = [call.args[0][-1] for call in docker.call_args_list if call.args[0][:3] == ["docker", "volume", "rm"]]
        self.assertEqual(["search-oldest", "search-unchecked"], sorted(removed))
        self.assertEqual(["new", "old"], sorted(folder.name for folder in releases.RELEASES.iterdir()))

    def test_unvalidated_release_is_never_activated_and_rollback_goes_to_previous(self):
        with self.assertRaisesRegex(releases.Rejected, "not validated"):
            releases.activate("unchecked")
        self.assertEqual([], self.switches)
        releases.activate("new")
        releases.rollback()
        self.assertEqual({"active": "old", "previous": "new"}, releases.registry())


class ProbeTest(unittest.TestCase):
    """The probes ask the release's own gateway real public cases."""

    value = {"timetable": {"firstDay": "2026-11-01", "lastDay": "2026-12-31"}, "tiles": {}}

    def setUp(self):
        self.saved = {
            name: getattr(releases, name)
            for name in ("request", "SEARCH_PROBES", "BICYCLE_PROBES", "GERMANY_BICYCLE_PROBES", "TILE_PROBES", "GERMANY_TRANSIT_PROBES")
        }
        (
            releases.SEARCH_PROBES,
            releases.BICYCLE_PROBES,
            releases.GERMANY_BICYCLE_PROBES,
            releases.TILE_PROBES,
            releases.GERMANY_TRANSIT_PROBES,
        ) = {}, [], [], [], []
        self.requests, self.cycled = [], [{"mode": "BICYCLE"}, {"mode": "RAIL"}, {"mode": "WALK"}]
        self.regional = [{"mode": "RAIL", "line": "RB26"}]
        self.rented = []
        self.request_legs = [{"mode": "WALK"}, {"mode": "RAIL"}]
        self.car_status, self.car_steps = 200, [{"turn": "KEEP_RIGHT", "towards": "Frankfurt am Main", "ref": "A 3"}]
        releases.request = self.request

    def tearDown(self):
        for name, value in self.saved.items():
            setattr(releases, name, value)

    def request(self, port, path, body=None, timeout=60, token=None):
        self.requests.append(body)
        if path == "/route":
            return self.car_status, json.dumps({"steps": self.car_steps}).encode()
        legs = (
            self.cycled
            if body.get("bicycle") == "park"
            else self.rented
            if body.get("bicycle") == "rental"
            else self.regional
            if body.get("regionalOnly")
            else self.request_legs
        )
        return 200, json.dumps({"connections": [{"legs": legs}]}).encode()

    def offer(self, systems):
        """rental-fetch's volume of the probed stack, as data_release finds it through docker volume inspect."""
        folder = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, folder)
        for group, listed in systems.items():
            (folder / group).mkdir()
            (folder / group / "manifest.json").write_text(json.dumps({"systems": [{"id": system, "url": system} for system in listed]}))
        inspected = []

        def inspect(command, **options):
            inspected.append(command)
            return subprocess.CompletedProcess(command, 0, f"{folder}\n", "")

        patcher = mock.patch.object(releases.subprocess, "run", inspect)
        patcher.start()
        self.addCleanup(patcher.stop)
        return inspected

    def test_rental_bicycles_are_probed_now_and_one_trip_must_take_one(self):
        rented = {**self.value, "transitRouter": "motis", "rental": {"attribution": "nextbike"}}
        inspected = self.offer({"nextbike": ["nextbike_kg", "nextbike_bn"], "callabike": ["callabike"]})
        self.rented = [{"mode": "WALK"}, {"mode": "BICYCLE", "rental": {"system": "KVB Rad"}}, {"mode": "WALK"}]
        before = datetime.now(releases.BERLIN)
        self.assertEqual([], releases.probe(1, rented, project="open-maps-validate"))
        self.assertEqual(["docker", "volume", "inspect", "-f", "{{ .Mountpoint }}", "open-maps-validate_rental"], inspected[0])
        asked = [body for body in self.requests if body.get("bicycle") == "rental"]
        # Where the bicycles stand is only known now, not on the timetable's probe day.
        self.assertEqual((50.923, before.date().isoformat()), (asked[0]["start"]["lat"], asked[0]["date"]))
        self.assertLessEqual(
            abs(datetime.strptime(f"{asked[0]['date']} {asked[0]['time']}", "%Y-%m-%d %H:%M").replace(tzinfo=releases.BERLIN) - before),
            timedelta(minutes=2),
        )
        # MOTIS without the rental bicycles answers with walks and rides only; every trip is asked before failing.
        self.rented = [{"mode": "WALK"}, {"mode": "TRAM"}, {"mode": "WALK"}]
        self.requests.clear()
        self.assertEqual(
            ["rental: 3 systems offered, no rental bicycle on 3 trips"], releases.probe(1, rented, project="open-maps-validate")
        )
        self.assertEqual(len(releases.RENTAL_PROBES), len([body for body in self.requests if body.get("bicycle") == "rental"]))
        # Releases without rental bicycles are not asked.
        self.requests.clear()
        self.assertEqual([], releases.probe(1, {**self.value, "transitRouter": "motis"}))
        self.assertFalse([body for body in self.requests if body.get("bicycle") == "rental"])

    def test_rental_bicycles_wait_for_rental_fetch_and_are_not_probed_when_no_system_is_reachable(self):
        rented = {**self.value, "transitRouter": "motis", "rental": {"attribution": "nextbike"}}
        self.rented = [{"mode": "WALK"}]
        # A fresh volume: rental-fetch has not listed anything yet, so the probe is tried again.
        self.offer({})
        self.assertEqual(["rental: rental-fetch has listed no systems yet"], releases.probe(1, rented))
        # nextbike and Call a Bike unreachable: both groups list only the stand-in, nothing MOTIS could plan with.
        self.offer({"nextbike": [rental.EMPTY], "callabike": [rental.EMPTY]})
        self.requests.clear()
        self.assertEqual([], releases.probe(1, rented))
        self.assertFalse([body for body in self.requests if body.get("bicycle") == "rental"])

    def test_regional_only_is_probed_and_must_avoid_long_distance_trains(self):
        self.regional = [{"mode": "RAIL", "line": "RE5"}, {"mode": "RAIL", "line": "RE2"}]
        motis = {**self.value, "transitRouter": "motis"}
        self.assertEqual([], releases.probe(1, motis))
        self.assertEqual(
            [(50.943, 50.1072)], [(body["start"]["lat"], body["destination"]["lat"]) for body in self.requests if body.get("regionalOnly")]
        )
        self.regional = [{"mode": "RAIL", "line": "IC 35"}, {"mode": "RAIL", "line": "RE5"}, {"mode": "RAIL", "line": "ICE-Ersatzverkehr"}]
        self.assertEqual([], releases.probe(1, motis))
        for legs in (
            [{"mode": "RAIL", "line": None, "tripName": "ICE 78"}],
            [{"mode": "RAIL", "line": "FLX20"}],
            [{"mode": "RAIL", "line": "91N"}],
            [{"mode": "RAIL", "line": "EC"}],
            [{"mode": "WALK"}],
        ):
            self.regional = legs
            failures = releases.probe(1, motis)
            self.assertEqual(1, len(failures))
            self.assertIn("regional only", failures[0])

    def test_bike_and_ride_is_probed_and_must_cycle_to_a_ride(self):
        motis = {**self.value, "transitRouter": "motis"}
        self.assertEqual([], releases.probe(1, motis))
        bike = [body for body in self.requests if body.get("bicycle") == "park"]
        self.assertEqual([("2026-12-02", "08:00", 50.93)], [(body["date"], body["time"], body["start"]["lat"]) for body in bike])
        # A gateway that ignores the bicycle answers with walks; MOTIS without bicycle streets with nothing.
        for legs in ([{"mode": "WALK"}, {"mode": "RAIL"}], [{"mode": "BICYCLE"}]):
            self.cycled = legs
            failures = releases.probe(1, motis)
            self.assertEqual(1, len(failures))
            self.assertIn("bike and ride", failures[0])

    def test_releases_with_route_courses_must_draw_at_least_one_ride_along_its_tracks(self):
        straight = [
            {"mode": "WALK", "coordinates": [[7.1, 50.7], [7.11, 50.71]]},
            {"mode": "RAIL", "coordinates": [[7.11, 50.71], [7.0, 50.8], [6.97, 50.94]], "stops": [{"name": "Sechtem"}]},
        ]
        self.request_legs = straight
        motis = {**self.value, "transitRouter": "motis"}
        # Releases built before route shapes (and a rollback to one) still draw straight lines.
        self.assertEqual([], releases.probe(1, motis))
        shaped = {**motis, "routeShapes": True}
        self.assertEqual(["transit: no ride follows its tracks or roads"], releases.probe(1, shaped))
        straight[1]["coordinates"][1:1] = [[7.05, 50.75], [7.02, 50.78]]
        self.assertEqual([], releases.probe(1, shaped))

    def test_car_routes_are_probed_only_with_a_car_graph_and_must_name_signposted_destinations(self):
        self.assertEqual([], releases.probe(1, self.value))
        self.assertFalse(any(body.get("mode") for body in self.requests))
        car = {**self.value, "car": {"graph": "c1"}}
        self.assertEqual([], releases.probe(1, car))
        self.assertEqual(len(releases.CAR_PROBES), sum(body.get("mode") == "car" for body in self.requests))
        self.car_steps = [{"turn": "LEFT", "street": "Ring"}]
        self.assertEqual(["car: no step names a signposted destination"], releases.probe(1, car))
        self.car_status = 502
        failures = releases.probe(1, car)
        self.assertEqual(len(releases.CAR_PROBES), len(failures))
        self.assertTrue(all(failure.startswith("car ") for failure in failures))


if __name__ == "__main__":
    unittest.main()
