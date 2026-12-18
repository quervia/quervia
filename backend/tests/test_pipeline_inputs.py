"""Checking and preparing what a release is built from: OSM, GTFS, DELFI, world tiles, the search dump, downloads."""

import csv
import hashlib
import io
import json
import os
import sys
import threading
import unittest
import zipfile
from datetime import date
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import pipeline
import temporary
from pipeline import feeds, search, sources, store, tiles
from release_inputs import COMPLETE, DELFI_FEED, gtfs, pbf, pmtiles, restore, saved


class InputChecksTest(unittest.TestCase):
    def setUp(self):
        self.folder = temporary.folder(self)

    def write(self, name, data):
        (self.folder / name).write_bytes(data)
        return self.folder / name

    def test_timetable_uses_real_service_days_not_the_feed_info_claim(self):
        result = feeds.inspect_gtfs(self.write("feed.zip", gtfs(COMPLETE)), date(2026, 11, 17))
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
            with self.subTest(name), self.assertRaises(pipeline.Rejected):
                feeds.inspect_gtfs(self.write("feed.zip", data), date(2026, 11, 17))
        with self.assertRaisesRegex(pipeline.Rejected, "expired on 2026-12-12"):
            feeds.inspect_gtfs(self.write("feed.zip", gtfs(COMPLETE)), date(2026, 12, 13))

    def test_osm_header_gives_the_data_timestamp_and_garbage_is_rejected(self):
        result = sources.inspect_pbf(self.write("region.osm.pbf", pbf(1_794_787_200)))
        self.assertEqual("2026-11-16T00:00:00+00:00", result["replicationTimestamp"])
        self.assertEqual([5.52, 50.23, 7.79, 51.25], result["bounds"])
        for data in [b"\x00\x00\x00\x05hello" + bytes(1_100_000), pbf(1)[:40], pbf(1_794_787_200, padding=0)]:
            with self.subTest(len(data)), self.assertRaises(pipeline.Rejected):
                sources.inspect_pbf(self.write("region.osm.pbf", data))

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
        self.assertEqual(15, feeds.mark_long_distance(self.write("raw.zip", gtfs(feed)), target, "rv"))
        with zipfile.ZipFile(target) as marked:
            rows = list(csv.DictReader(io.TextIOWrapper(marked.open("routes.txt"), "utf-8")))
            self.assertEqual(marked.read("stop_times.txt").decode(), COMPLETE["stop_times.txt"])
            self.assertEqual(set(COMPLETE), set(marked.namelist()))
        self.assertEqual(["102"] * 15 + ["2"] * 10, [row["route_type"] for row in rows])
        self.assertEqual([name for name, _ in routes], [row["route_short_name"] for row in rows])
        self.assertEqual("2026-12-12", feeds.inspect_gtfs(target, date(2026, 11, 20))["lastDay"])
        # The long-distance feed is long distance throughout, also where its routes name no route_type at all.
        self.assertEqual(1, feeds.mark_long_distance(self.write("fv.zip", gtfs(COMPLETE)), self.folder / "fv.gtfs.zip", "fv"))
        with zipfile.ZipFile(self.folder / "fv.gtfs.zip") as marked:
            self.assertEqual("route_id,route_type\n1,102\n", marked.read("routes.txt").decode())

    def test_world_tiles_must_be_a_whole_world_vector_archive_with_the_styled_layers(self):
        info = tiles.check_pmtiles(self.write("world.pmtiles", pmtiles()))
        self.assertEqual((0, 14, "2026-11-09"), (info["minzoom"], info["maxzoom"], info["osmDate"]))
        for name, data in [
            ("magic", pmtiles(magic=b"PMTilez")),
            ("layers", pmtiles(layers=tiles.WORLD_LAYERS - {"place"})),
            ("region only", pmtiles(bounds=(5.8, 50.3, 7.9, 51.4))),
            ("shallow", pmtiles(maxzoom=12)),
            ("cut off", pmtiles()[:60]),
        ]:
            with self.subTest(name), self.assertRaises(pipeline.Rejected):
                tiles.check_pmtiles(self.write("world.pmtiles", data))
        self.assertEqual(
            14,
            tiles.check_pmtiles(self.write("cut.pmtiles", pmtiles(bounds=(5.8, 50.3, 7.9, 51.4), addressed=10_601)), whole_world=False)[
                "maxzoom"
            ],
        )


class SearchImportTest(unittest.TestCase):
    def test_the_search_keeps_the_tags_the_place_view_shows_and_no_others(self):
        command = search.search_import_command("open-maps-search-x", "om-search-x")
        tags = command[command.index("-extra-tags") + 1].split(",")
        self.assertEqual(["opening_hours", "phone", "contact:phone", "website", "contact:website", "wheelchair"], tags)
        # Still without network and into the given volume only.
        self.assertEqual(
            ("none", "open-maps-search-x:/photon"), (command[command.index("--network") + 1], command[command.index("-v") + 1])
        )


class WorldTilesTest(unittest.TestCase):
    def setUp(self):
        root = temporary.folder(self)
        self.saved = saved((store, "WORLD"), (store, "RELEASES"), (store, "REGISTRY"), (sources, "fetch"), (sources, "download"))
        store.WORLD, store.RELEASES, store.REGISTRY = root / "world", root / "releases", root / "releases.json"
        self.archive, self.downloads = pmtiles() + b"tile", []
        self.files = {
            tiles.WORLD_INDEX: b"areas/planet/20261101_080013_pt\nareas/planet/20261115_080022_pt\nareas/planet/20261122_080000_pt\n",
            f"{tiles.WORLD_RUNS}/20261101_080013_pt/done": b"",
            f"{tiles.WORLD_RUNS}/20261115_080022_pt/done": b"",
            f"{tiles.WORLD_RUNS}/20261115_080022_pt/SHA256SUMS": f"{hashlib.sha256(self.archive).hexdigest()}  tiles.pmtiles\n".encode(),
        }
        sources.fetch = self.fetch
        sources.download = lambda url, target: (self.downloads.append(url), target.write_bytes(self.archive))

    def tearDown(self):
        restore(self.saved)

    def fetch(self, url):
        if url not in self.files:
            raise pipeline.Rejected(f"{url}: 404")
        return self.files[url]

    def test_newest_finished_run_is_downloaded_once_verified_and_shared(self):
        path, info = tiles.world_tiles()
        self.assertEqual(("20261115_080022_pt", "OpenFreeMap"), (info["run"], info["source"]))
        self.assertEqual(hashlib.sha256(self.archive).hexdigest(), info["sha256"])
        self.assertEqual(store.WORLD / "20261115_080022_pt.pmtiles", path)
        tiles.world_tiles()
        self.assertEqual(1, len(self.downloads))

    def test_corrupted_payload_is_rejected_by_both_cache_and_active_release(self):
        path, info = tiles.world_tiles()
        active = store.RELEASES / "active"
        active.mkdir(parents=True)
        os.link(path, active / info["file"])
        path.write_bytes(self.archive[:-1] + b"X")
        tiles.check_pmtiles(path)
        self.assertTrue(path.samefile(active / info["file"]))
        with self.assertRaisesRegex(pipeline.Rejected, "checksum"):
            tiles.world_tiles()
        with self.assertRaisesRegex(pipeline.Rejected, "checksum"):
            tiles.active_world(active.name, {"tiles": info})
        self.assertFalse(path.exists())
        restored, _ = tiles.world_tiles()
        self.assertEqual(self.archive, restored.read_bytes())
        self.assertEqual(2, len(self.downloads))
        self.assertEqual(self.archive[:-1] + b"X", (active / info["file"]).read_bytes())

    def test_a_download_that_does_not_match_its_checksum_never_becomes_world_tiles(self):
        self.archive = pmtiles(addressed=276_000_001)
        with self.assertRaisesRegex(pipeline.Rejected, "checksum"):
            tiles.world_tiles()
        self.assertEqual([], list(store.WORLD.iterdir()))

    def test_prune_removes_world_tiles_no_release_links_any_more(self):
        path, _ = tiles.world_tiles()
        (store.RELEASES / "kept").mkdir(parents=True)
        os.link(path, store.RELEASES / "kept" / "world.pmtiles")
        stale = store.WORLD / "20261101_080013_pt.pmtiles"
        stale.write_bytes(b"old")
        store.save_registry({"active": "kept", "previous": None})
        store.prune()
        self.assertEqual([path], sorted(store.WORLD.glob("*.pmtiles")))


class DelfiFeedTest(unittest.TestCase):
    def setUp(self):
        self.folder = temporary.folder(self)

    def filtered(self, feed):
        (self.folder / "delfi.zip").write_bytes(gtfs(feed))
        return feeds.delfi_feed(self.folder / "delfi.zip", self.folder / "delfi.gtfs.zip")

    def rows(self, name):
        with zipfile.ZipFile(self.folder / "delfi.gtfs.zip") as kept:
            return list(csv.DictReader(io.TextIOWrapper(kept.open(name), "utf-8", newline="")))

    def test_db_fernverkehr_is_left_out_with_everything_that_refers_to_it_since_gtfs_de_brings_it_with_realtime(self):
        self.assertEqual(
            {
                "leftOut": {"agencies": ["DB Fernverkehr (Codesharing)", "DB Fernverkehr AG"], "routes": 3, "trips": 3},
                "longDistanceRoutes": 4,
                "regionalTrainRoutes": 1,
                "straightShapes": 2,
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
            for name in ("calendar.txt", "agency.txt", "stops.txt", "Beschreibung_DELFI-Datensatz_GTFS.pdf"):
                self.assertEqual(DELFI_FEED[name].encode(), kept.read(name), name)
        self.assertEqual("2026-12-20", feeds.inspect_gtfs(self.folder / "delfi.gtfs.zip", date(2026, 11, 21))["lastDay"])

    def test_shapes_straight_from_stop_to_stop_go_so_that_motis_routes_those_rides_along_their_tracks(self):
        self.filtered(DELFI_FEED)
        # RE 5's shape has its points at stops, THA's only stretches of two points between stations away from the stops; RE 1's
        # follows its tracks, and FLX 20's points are not in sequence.
        self.assertEqual(
            {"tr1": "", "te1": "", "ts1": "sh2", "tx1": "sh4"},
            {row["trip_id"]: row["shape_id"] for row in self.rows("trips.txt") if row["trip_id"] in ("tr1", "te1", "ts1", "tx1")},
        )
        self.assertEqual(["sh2", "sh2", "sh2", "sh4", "sh4"], [row["shape_id"] for row in self.rows("shapes.txt")])
        # One point between the stops is a course of its own, also in the middle of a stretch.
        bent = (
            DELFI_FEED["shapes.txt"]
            .replace("sh1,50.94005,6.95005", "sh1,50.94,6.955")
            .replace("sh3,50.85,6.95,3", "sh3,50.83,6.97,3\r\nsh3,50.85,6.95,3.5")
        )
        self.assertEqual(0, self.filtered({**DELFI_FEED, "shapes.txt": bent})["straightShapes"])
        self.assertEqual("sh1", next(row["shape_id"] for row in self.rows("trips.txt") if row["trip_id"] == "tr1"))
        # A blank or broken row of shapes.txt is passed over.
        broken = DELFI_FEED["shapes.txt"] + "sh5,north,7.00,1\r\n\r\n"
        self.assertEqual(2, self.filtered({**DELFI_FEED, "shapes.txt": broken})["straightShapes"])
        # A feed without shapes is copied as it is.
        self.assertEqual(0, self.filtered({name: text for name, text in DELFI_FEED.items() if name != "shapes.txt"})["straightShapes"])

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
        with self.assertRaisesRegex(pipeline.Rejected, "names no trips of DB Fernverkehr"):
            self.filtered(renamed)
        with self.assertRaisesRegex(pipeline.Rejected, "DELFI timetable unreadable"):
            self.filtered({name: text for name, text in DELFI_FEED.items() if name != "trips.txt"})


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
        places = search.counted_places(iter(lines))
        try:
            while True:
                kept.append(next(places))
        except StopIteration as done:
            count = done.value
        self.assertEqual(lines, kept)
        self.assertEqual(3, count)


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
            known = sources.published(url)
            self.assertEqual(known, sources.published(url, since=known))
            newest[0] = "Sat, 28 Nov 2026 09:40:00 GMT"
            self.assertEqual(newest[0], sources.published(url, since=known))
        finally:
            server.shutdown()
            server.server_close()
        self.assertEqual([("HEAD", None), ("HEAD", known), ("HEAD", known)], seen)


class DownloadTest(unittest.TestCase):
    def test_non_numeric_content_length_reads_until_eof(self):
        payload = b"complete response"

        class UnknownLength(BaseHTTPRequestHandler):
            def log_message(self, *_):
                pass

            def do_GET(self):
                self.send_response(200)
                self.send_header("Content-Length", "abc")
                self.end_headers()
                self.wfile.write(payload)

        target = temporary.folder(self) / "dump"
        with ThreadingHTTPServer(("127.0.0.1", 0), UnknownLength) as server:
            threading.Thread(target=server.serve_forever, daemon=True).start()
            try:
                sources.download(f"http://127.0.0.1:{server.server_port}/dump", target, attempts=1)
            finally:
                server.shutdown()
        self.assertEqual(payload, target.read_bytes())

    def test_changed_or_oversized_partial_download_is_replaced_across_runs(self):
        requests = []
        modified = "Wed, 18 Nov 2026 10:00:00 GMT"
        replacement = b"new"

        class Changed(BaseHTTPRequestHandler):
            def log_message(self, *_):
                pass

            def do_GET(self):
                requests.append((self.headers.get("Range"), self.headers.get("If-Range")))
                self.send_response(200)
                if len(requests) == 1:
                    self.send_header("Content-Length", "6")
                    self.send_header("ETag", 'W/"weak"')
                    self.send_header("Last-Modified", modified)
                    self.end_headers()
                    self.wfile.write(b"old")
                else:
                    self.send_header("Content-Length", str(len(replacement)))
                    self.end_headers()
                    self.wfile.write(replacement)

        with ThreadingHTTPServer(("127.0.0.1", 0), Changed) as server:
            threading.Thread(target=server.serve_forever, daemon=True).start()
            url = f"http://127.0.0.1:{server.server_port}/dump"
            try:
                for oversized in (False, True):
                    with self.subTest(oversized=oversized):
                        requests.clear()
                        target = temporary.folder(self) / "dump"
                        with self.assertRaises(pipeline.Rejected):
                            sources.download(url, target, attempts=1)
                        self.assertFalse(target.exists())
                        if oversized:
                            target.with_suffix(".download").write_bytes(b"too long")
                        self.assertIsNone(sources.download(url, target, attempts=1))
                        self.assertEqual([(None, None), (None, None) if oversized else ("bytes=3-", modified)], requests)
                        self.assertEqual(replacement, target.read_bytes())
                        self.assertEqual([target], list(target.parent.iterdir()))
            finally:
                server.shutdown()

    def test_a_stream_that_ends_early_is_resumed_until_the_announced_size(self):
        payload = bytes(range(256)) * 4096
        served = []
        validators = []

        class Flaky(BaseHTTPRequestHandler):
            def log_message(self, *_):
                pass

            def do_GET(self):
                start = int(self.headers.get("Range", "bytes=0-")[6:].rstrip("-") or 0)
                served.append(start)
                validators.append(self.headers.get("If-Range"))
                body = payload[start:]
                self.send_response(206 if start else 200)
                self.send_header("ETag", '"original"')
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
            target = temporary.folder(self) / "tiles.pmtiles"
            sources.download(f"http://127.0.0.1:{server.server_port}/tiles.pmtiles", target)
        finally:
            server.shutdown()
            server.server_close()
        self.assertEqual(payload, target.read_bytes())
        self.assertEqual([0, len(payload) // 2], served)
        self.assertEqual([None, '"original"'], validators)


if __name__ == "__main__":
    unittest.main()
