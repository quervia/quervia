"""Building a release and the street graphs it uses."""

import gzip
import hashlib
import io
import json
import os
import shutil
import subprocess
import sys
import unittest
import urllib.error
import zipfile
from datetime import UTC, date, datetime, timedelta
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import pipeline
import temporary
import test_special_days as special
from pipeline import build, docker, feeds, graphs, motis_import, search, sources, stack, store
from release import Release
from release_inputs import AREA_FEED, DELFI_FEED, gtfs, pbf, pmtiles, restore, saved


class MotisBuildTest(unittest.TestCase):
    """Releases plan transit with MOTIS (OTP is gone): Germany's streets, whole timetables, an import without network."""

    def setUp(self):
        root = temporary.folder(self)
        self.saved = saved((store, "RELEASES"), (store, "REGISTRY"), (docker, "run"), (search, "import_search"), (search, "volume_bytes"))
        store.RELEASES, store.REGISTRY = root / "releases", root / "releases.json"
        self.inputs, self.commands, self.imports = root / "inputs", [], []
        self.inputs.mkdir()
        for feed in feeds.TRANSIT_FEEDS:
            (self.inputs / f"gtfs-de-{feed}.zip").write_bytes(gtfs(AREA_FEED))
        (self.inputs / "germany.osm.pbf").write_bytes(pbf(1_794_787_200, bounds=(5.86, 47.27, 15.04, 55.06)))
        (self.inputs / "search.jsonl.zst").write_bytes(b"dump")
        self.world = root / "world.pmtiles"
        self.world.write_bytes(pmtiles())
        self.bicycle = {"graph": "g1", "area": "Deutschland", "image": graphs.GRAPHHOPPER_IMAGE, "bounds": [5.8, 47.2, 15.1, 55.1]}
        store.RELEASES.mkdir()
        docker.run = self.importer
        search.import_search = lambda folder, volume, name: self.imports.append(volume) or 1_466_960
        search.volume_bytes = lambda volume: 1

    def tearDown(self):
        restore(self.saved)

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
        with mock.patch.object(os, "chown") as chown:
            release = build.release(
                build.Recipe(inputs=self.inputs, today=date(2026, 11, 21), world=(self.world, {"file": "world.pmtiles"}), **options)
            )
        self.assertIn(mock.call(store.RELEASES / f"{release}.partial" / "motis", 65534, 65534), chown.call_args_list)
        return release, store.manifest(release)

    def test_whole_timetables_and_germanys_streets_are_imported_without_network(self):
        release, value = self.build(bicycle=self.bicycle)
        folder = store.RELEASES / release
        self.assertEqual(
            ("motis", {"search": "Deutschland", "bicycle": "Deutschland", "transit": "Deutschland"}, "Deutschland"),
            (value["transitRouter"], value["planningAreas"], value["planningArea"]),
        )
        self.assertEqual(
            {"motis": motis_import.MOTIS_IMAGE, "photon": search.PHOTON_IMAGE, "graphhopper": graphs.GRAPHHOPPER_IMAGE}, value["images"]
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
        self.assertEqual(("gtfs.de", feeds.TRANSIT_ATTRIBUTION), (value["timetable"]["source"], value["timetable"]["attribution"]))
        self.assertEqual(feeds.REALTIME, value["realtime"])
        # Not cut: the feeds are the downloads, renamed; in the train feeds the long-distance routes are marked.
        self.assertEqual(gtfs(AREA_FEED), (folder / "nv.gtfs.zip").read_bytes())
        self.assertEqual(
            {"fv": 1, "rv": 0, "nv": 0}, {feed: info["longDistanceRoutes"] for feed, info in value["timetable"]["feeds"].items()}
        )
        self.assertFalse(any((folder / f"gtfs-de-{feed}.zip").exists() for feed in feeds.TRANSIT_FEEDS))
        self.assertEqual(("2026-11-21", "2026-12-20"), (value["timetable"]["firstDay"], value["timetable"]["lastDay"]))
        self.assertFalse(
            any((folder / name).exists() for name in ("graph.obj", "build-config.json", "router-config.json", "region.osm.pbf"))
        )
        self.assertTrue((folder / "motis" / "data" / "tt.bin").exists())
        importer = self.commands[-1]
        self.assertEqual(["--network", "none"], importer[importer.index("--network") : importer.index("--network") + 2])
        self.assertIn(f"{folder}.partial:/release:ro", importer)
        self.assertEqual(["-w", "/release/motis", motis_import.MOTIS_IMAGE, "import"], importer[-4:])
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
        self.assertEqual(motis_import.RENTAL, value["rental"])
        self.assertTrue(value["routeShapes"])
        self.assertEqual(["docker", "build", "-q", "-t", motis_import.MOTIS_IMAGE], self.commands[0][:5])

    def test_a_delfi_release_plans_with_delfi_and_gtfs_des_long_distance_feed(self):
        """DELFI for regional and local transit, gtfs.de only for DB Fernverkehr, whose realtime DELFI lacks."""
        (self.inputs / "delfi.zip").write_bytes(gtfs(DELFI_FEED))
        release, value = self.build(bicycle=self.bicycle, timetable="delfi")
        folder = store.RELEASES / release
        self.assertEqual({"germany.osm.pbf", "search.jsonl.zst", "gtfs-de-fv.zip", "delfi.zip"}, set(value["sources"]))
        self.assertEqual("CC BY 4.0, DELFI e.V.", value["sources"]["delfi.zip"]["license"])
        timetable = value["timetable"]
        self.assertEqual(
            ("delfi", feeds.DELFI_ATTRIBUTION, ["fv", "delfi"]),
            (timetable["source"], timetable["attribution"], list(timetable["feeds"])),
        )
        self.assertEqual(
            {"agencies": ["DB Fernverkehr (Codesharing)", "DB Fernverkehr AG"], "routes": 3, "trips": 3},
            timetable["feeds"]["delfi"]["leftOut"],
        )
        self.assertEqual({"fv": 1, "delfi": 4}, {feed: info["longDistanceRoutes"] for feed, info in timetable["feeds"].items()})
        self.assertEqual(["delfi.gtfs.zip", "fv.gtfs.zip"], sorted(path.name for path in folder.glob("*.gtfs.zip")))
        self.assertFalse(any((folder / name).exists() for name in ("delfi.zip", "gtfs-de-fv.zip")))
        # Realtime for gtfs.de's long-distance feed as before, DELFI's from its own stream; both through the own service.
        self.assertIn(
            "  datasets:\n    fv:\n      path: /release/fv.gtfs.zip\n      rt:\n        - url: http://realtime:8080/trip-updates/fv\n"
            "    delfi:\n      path: /release/delfi.gtfs.zip\n      rt:\n        - url: http://realtime:8080/trip-updates/delfi\n"
            "street_routing: true\n",
            self.config,
        )
        self.assertEqual({**feeds.REALTIME, "delfi": feeds.DELFI_REALTIME}, value["realtime"])
        importer = self.commands[-1]
        self.assertEqual(["--memory", "20g"], importer[importer.index("--memory") : importer.index("--memory") + 2])
        planned = Release.load(folder)
        self.assertEqual((True, feeds.DELFI_ATTRIBUTION), (planned.regional_only, planned.status()["transitAttribution"]))
        self.assertEqual("delfi", feeds.timetable_of(value))
        # App and website show DELFI as the source of timetable and realtime under its licences, gtfs.de for long distance.
        self.assertEqual(
            "Fahrplan- und Echtzeitdaten: DELFI e.V., CC BY 4.0 und CC BY-SA; Fernverkehr: gtfs.de, CC BY 4.0 und CC BY-SA 4.0; "
            "ohne Gewähr",
            planned.status()["transitAttribution"],
        )

    def test_a_delfi_release_records_what_it_took_from_the_vrs_and_keeps_no_copy_of_its_feed(self):
        (self.inputs / "delfi.zip").write_bytes(gtfs(special.feed(**special.DELFI)))
        (self.inputs / "vrs.zip").write_bytes(gtfs(special.feed(**special.VRS)))
        with mock.patch.object(sys, "stdout", io.StringIO()) as log:
            release, value = self.build(bicycle=self.bicycle, timetable="delfi")
        self.assertEqual("Datenlizenz Deutschland Zero 2.0, Verkehrsverbund Rhein-Sieg GmbH", value["sources"]["vrs.zip"]["license"])
        self.assertEqual(["20261231"], list(value["timetable"]["specialDays"]["replaced"]["Stadtwerke Bonn"]))
        self.assertIn("From VRS: Stadtwerke Bonn, special timetable: 20261231 (4 -> 4 trips)", log.getvalue())
        self.assertFalse((store.RELEASES / release / "vrs.zip").exists())
        with zipfile.ZipFile(store.RELEASES / release / "delfi.gtfs.zip") as kept:
            self.assertIn(b"vrs-", kept.read("trips.txt"))

    def test_the_gateway_plans_with_what_the_build_wrote(self):
        """The manifest's format lives in release.py both ways; what build writes, the gateway reads as these capabilities."""
        car = {"graph": "c1", "area": "Deutschland", "image": graphs.GRAPHHOPPER_IMAGE, "bounds": [5.8, 47.2, 15.1, 55.1]}
        release, _ = self.build(bicycle=self.bicycle, car=car)
        planned = Release.load(store.RELEASES / release)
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
            (release, "Deutschland", feeds.TRANSIT_ATTRIBUTION, True, {"attribution": motis_import.RENTAL["attribution"]}),
            (status["id"], status["planningArea"], status["transitAttribution"], status["regionalOnly"], status["rental"]),
        )
        self.assertEqual({"firstDay": "2026-11-21", "lastDay": "2026-12-20", "feedVersion": None}, status["timetable"])
        self.assertTrue({"search", "bicycle", "car", "transit", "rental-fetch"} <= set(stack.stack_services(store.manifest(release))))

    def test_without_the_bicycle_graph_nothing_is_built(self):
        with self.assertRaisesRegex(pipeline.Rejected, "bicycle graph"):
            build.release(build.Recipe(inputs=self.inputs))
        self.assertEqual([], list(store.RELEASES.iterdir()))

    def test_a_failed_import_leaves_nothing_behind(self):
        def broken(command, **options):
            if command[:2] == ["docker", "run"]:
                raise subprocess.CalledProcessError(1, command)

        docker.run = broken
        with mock.patch.object(subprocess, "run"), self.assertRaisesRegex(pipeline.Rejected, "transit import failed"):
            self.build(bicycle=self.bicycle)
        self.assertEqual([], list(store.RELEASES.iterdir()))

    def old_release(self, osm=True):
        """An active release whose Germany extract, search volume and world tiles a timetable-only build takes over."""
        (store.RELEASES / "old").mkdir()
        if osm:
            (store.RELEASES / "old" / "germany.osm.pbf").write_bytes(pbf(1_794_787_200, bounds=(5.86, 47.27, 15.04, 55.06)))
        self.osm_source = {"url": sources.GERMANY_OSM["url"], "sha256": "abc", "retrievedAt": "2026-11-18T02:00:00+00:00"}
        store.save_manifest(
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
        self.assertTrue((store.RELEASES / release / "germany.osm.pbf").samefile(store.RELEASES / "old" / "germany.osm.pbf"))
        self.assertTrue((store.RELEASES / release / "motis" / "data" / "tt.bin").exists())
        self.assertEqual("2026-12-20", value["timetable"]["lastDay"])
        # A taken-over search index covers what it covered when it was built, not what a new full build would cover.
        self.assertEqual({"search": "Köln–Bonn", "bicycle": "Deutschland", "transit": "Deutschland"}, value["planningAreas"])

    def test_a_failed_timetable_only_build_never_removes_the_search_volume_it_shares(self):
        self.old_release()

        def broken(command, **options):
            if command[:2] == ["docker", "run"]:
                raise subprocess.CalledProcessError(1, command)

        docker.run = broken
        with mock.patch.object(subprocess, "run") as host, self.assertRaisesRegex(pipeline.Rejected, "transit import failed"):
            self.build(bicycle=self.bicycle, base="old")
        self.assertFalse(any("volume" in call.args[0] for call in host.call_args_list))
        self.assertEqual(["old"], [folder.name for folder in store.RELEASES.iterdir()])

    def test_a_base_without_germanys_extract_gives_only_its_search_and_the_streets_are_downloaded(self):
        (store.RELEASES / "old").mkdir()
        dump = {"url": sources.SOURCES["search.jsonl.zst"]["url"], "sha256": "abc"}
        store.save_manifest(
            "old",
            {
                "id": "old",
                "searchVolume": "open-maps-search-old",
                "planningAreas": {"search": "Deutschland"},
                "sources": {"search.jsonl.zst": dump},
                "build": {"searchVolumeBytes": 7},
            },
        )
        release, value = self.build(bicycle=self.bicycle, base="old")
        self.assertEqual(("open-maps-search-old", dump), (value["searchVolume"], value["sources"]["search.jsonl.zst"]))
        self.assertEqual(
            hashlib.sha256((self.inputs / "germany.osm.pbf").read_bytes()).hexdigest(), value["sources"]["germany.osm.pbf"]["sha256"]
        )
        # The next one links Germany's extract (renamed: both are built in one second).
        (store.RELEASES / release).rename(store.RELEASES / "first")
        (self.inputs / "germany.osm.pbf").unlink()
        newer, _ = self.build(bicycle=self.bicycle, base="first")
        self.assertTrue((store.RELEASES / newer / "germany.osm.pbf").samefile(store.RELEASES / "first" / "germany.osm.pbf"))

    def test_a_release_on_the_same_osm_extract_starts_from_the_route_courses_already_computed(self):
        first, _ = self.build(bicycle=self.bicycle)
        (store.RELEASES / first).rename(store.RELEASES / "first")
        data = store.RELEASES / "first" / "motis" / "data"
        (data / "routed_shapes_cache.mdb").write_bytes(b"cache")
        (data / "meta").mkdir()
        # As MOTIS 2.11.4 writes it; the timetable's hash stays behind, so MOTIS computes the new timetable's routes.
        (data / "meta" / "route_shapes.json").write_text(
            json.dumps(
                {"tt": 11, "osm": 12345678901234567890, "routed_shapes_ver": 3, "route_shapes_mode": 0, "cache_reuse_old_osm_data": False}
            )
        )
        (data / "meta" / "tt.json").write_text("{}")
        with mock.patch.object(os, "chown") as chown:
            weekly = build.release(
                build.Recipe(
                    inputs=self.inputs,
                    today=date(2026, 11, 21),
                    world=(self.world, {"file": "world.pmtiles"}),
                    bicycle=self.bicycle,
                    base="first",
                )
            )
        self.assertEqual({"routed_shapes_data.bin", "routed_shapes_cache.mdb", "meta/route_shapes.json"}, set(self.found))
        self.assertEqual((b"+route", b"cache"), (self.found["routed_shapes_data.bin"], self.found["routed_shapes_cache.mdb"]))
        self.assertEqual(
            {"osm": 12345678901234567890, "routed_shapes_ver": 3, "cache_reuse_old_osm_data": False},
            json.loads(self.found["meta/route_shapes.json"]),
        )
        work = store.RELEASES / f"{weekly}.partial" / "motis" / "data"
        for path in (work, work / "meta", work / "meta" / "route_shapes.json", work / "routed_shapes_cache.mdb"):
            self.assertIn(mock.call(path, 65534, 65534), chown.call_args_list)
        # Copied, not linked: MOTIS appends to them and the base must stay as it is for a rollback.
        self.assertEqual(b"+route", (data / "routed_shapes_data.bin").read_bytes())
        self.assertEqual(b"+route+route", (store.RELEASES / weekly / "motis" / "data" / "routed_shapes_data.bin").read_bytes())

    def test_without_motis_meta_nothing_is_taken_over_since_motis_would_delete_the_cache_anyway(self):
        first, _ = self.build(bicycle=self.bicycle)
        (store.RELEASES / first).rename(store.RELEASES / "first")
        self.build(bicycle=self.bicycle, base="first")
        self.assertEqual({}, self.found)

    def test_a_new_osm_extract_computes_all_route_courses_afresh(self):
        first, _ = self.build(bicycle=self.bicycle)
        (store.RELEASES / first).rename(store.RELEASES / "first")
        (store.RELEASES / "first" / "motis" / "data" / "meta").mkdir()
        (store.RELEASES / "first" / "motis" / "data" / "meta" / "route_shapes.json").write_text('{"osm": 1, "routed_shapes_ver": 3}')
        # The base links no extract of its own here (as after a full refresh), so the new release downloads one.
        (store.RELEASES / "first" / "germany.osm.pbf").unlink()
        self.build(bicycle=self.bicycle, base="first")
        self.assertEqual({}, self.found)


class BicycleGraphTest(unittest.TestCase):
    def setUp(self):
        self.saved = saved(
            (store, "BICYCLE"), (store, "CAR"), (store, "ELEVATION"), (docker, "run"), (graphs, "street_graph"), (graphs, "TILE_BYTES")
        )
        store.BICYCLE, store.CAR = temporary.folder(self) / "bicycle", temporary.folder(self) / "car"
        store.ELEVATION = temporary.folder(self) / "elevation"
        self.inputs = temporary.folder(self)
        (self.inputs / "bicycle.osm.pbf").write_bytes(pbf(1_794_787_200))
        (self.inputs / "car.osm.pbf").write_bytes(pbf(1_794_787_200))
        self.commands = []
        # The height tiles as a stand-in server; the extract's bounds cover N50E005 to N51E007.
        graphs.TILE_BYTES = 32 * 32 * 2
        self.downloaded = []
        self.download = mock.patch.object(sources, "download", self.fetch_tile)
        self.download.start()
        self.addCleanup(self.download.stop)

    def fetch_tile(self, url, target):
        self.downloaded.append(url.removeprefix(graphs.HEIGHTS["url"]))
        target.write_bytes(gzip.compress(b"\x01" * graphs.TILE_BYTES))

    def importer(self, command, **options):
        self.commands.append(command)
        if command[:2] == ["docker", "run"]:
            graph = next(Path(value.split(":")[0]) for value in command if value.endswith(":/graph"))
            (graph / "properties").write_text("graph")

    def test_the_graph_is_built_without_network_from_the_extract_and_the_extract_is_not_kept(self):
        docker.run = self.importer
        with mock.patch.object(os, "chown"):
            info = graphs.street_graph("bicycle", self.inputs)
        folder = store.BICYCLE / info["graph"]
        self.assertTrue((folder / "graph" / "properties").exists())
        self.assertFalse((folder / "bicycle.osm.pbf").exists())
        self.assertEqual(info, store.graph_info("bicycle", info["graph"]))
        self.assertEqual(("Deutschland", graphs.GRAPHHOPPER_IMAGE), (info["area"], info["image"]))
        self.assertEqual(info["osm"]["bounds"], info["bounds"])
        importer = self.commands[-1]
        self.assertEqual(["--network", "none"], importer[importer.index("--network") : importer.index("--network") + 2])
        self.assertIn(f"{folder}.partial/bicycle.osm.pbf:/source/bicycle.osm.pbf:ro", importer)
        self.assertEqual(["import", "/opt/bicycle-elevation.yml"], importer[-2:])

    def test_the_bicycle_graph_reads_heights_downloaded_beforehand_and_kept_for_the_next_build(self):
        docker.run = self.importer
        with mock.patch.object(os, "chown"):
            info = graphs.street_graph("bicycle", self.inputs)
        extract = {f"N{lat}/N{lat}E00{lon}.hgt.gz" for lat in (50, 51) for lon in (5, 6, 7)}
        # Ferry lines end as far as Oslo (N59E010) and Helsinki (N60E025): 7 x 16 tiles more.
        ferries = {"N59/N59E010.hgt.gz", "N60/N60E025.hgt.gz", "N54/N54E010.hgt.gz"}
        self.assertTrue(extract | ferries <= set(self.downloaded))
        self.assertEqual(6 + 7 * 16, len(self.downloaded))
        # Where GraphHopper's skadi provider looks for them, by the name of their download.
        self.assertEqual({tile.split("/")[1] for tile in self.downloaded}, {path.name for path in store.ELEVATION.iterdir()})
        self.assertEqual((118, graphs.HEIGHTS["license"]), (info["elevation"]["tiles"], info["elevation"]["license"]))
        importer = self.commands[-1]
        self.assertIn(f"{store.ELEVATION}:/elevation", importer)
        self.assertEqual(["import", "/opt/bicycle-elevation.yml"], importer[-2:])
        self.downloaded.clear()
        shutil.rmtree(store.BICYCLE)
        with mock.patch.object(os, "chown"):
            graphs.street_graph("bicycle", self.inputs)
        self.assertEqual([], self.downloaded)

    def test_the_tiles_germany_and_the_ferry_area_share_are_fetched_once(self):
        with mock.patch.object(os, "chown"):
            info = graphs.heights([5.86, 47.27, 15.04, 55.06])
        self.assertEqual(99 + 112 - 12, info["tiles"])
        self.assertEqual(len(set(self.downloaded)), len(self.downloaded))
        self.assertEqual(199, len(self.downloaded))

    def test_the_kept_tiles_lose_buildings_but_keep_hills(self):
        side = 40
        graphs.TILE_BYTES = side * side * 2
        surface = [[30] * side for _ in range(side)]
        # A block one cell narrower than the window goes, one as wide as the window stays.
        for row in range(6, 16):
            surface[row][6:16] = [60] * 10
        for row in range(20, 31):
            surface[row][20:31] = [200] * 11
        tile = b"".join(height.to_bytes(2, "big", signed=True) for row in surface for height in row)

        def download(url, target):
            target.write_bytes(gzip.compress(tile))

        with mock.patch.object(sources, "download", download), mock.patch.object(os, "chown"):
            info = graphs.heights([5.5, 50.5, 5.6, 50.6])
        kept = gzip.decompress((store.ELEVATION / "N50E005.hgt.gz").read_bytes())
        ground = [
            [int.from_bytes(kept[at : at + 2], "big", signed=True) for at in range(start, start + 2 * side, 2)]
            for start in range(0, len(kept), 2 * side)
        ]
        hill = [[200 if 20 <= row < 31 and 20 <= column < 31 else 30 for column in range(side)] for row in range(side)]
        self.assertEqual(hill, ground)
        self.assertEqual([], [path.name for path in store.ELEVATION.iterdir() if not path.name.endswith(".hgt.gz")])
        self.assertEqual(graphs.GROUND_WINDOW, info["ground_window"])

    def test_heights_that_do_not_arrive_whole_stop_the_build_and_leave_no_tile_behind(self):
        docker.run = self.importer

        def refused(url, target):
            raise urllib.error.HTTPError(url, 403, "Forbidden", {}, None)

        def short(url, target):
            target.write_bytes(gzip.compress(b"\x01" * 10))

        def broken(url, target):
            target.write_bytes(gzip.compress(b"\x01" * graphs.TILE_BYTES)[:-6])

        for download, reason in ((refused, "403"), (short, "is not 2048 bytes"), (broken, "N50E005")):
            with (
                mock.patch.object(sources, "download", download),
                mock.patch.object(os, "chown"),
                self.assertRaisesRegex(pipeline.Rejected, reason),
            ):
                graphs.street_graph("bicycle", self.inputs)
            self.assertEqual([], [path.name for path in store.ELEVATION.iterdir()])
            self.assertEqual([], list(store.BICYCLE.iterdir()))
            self.assertEqual([], [command for command in self.commands if command[:2] == ["docker", "run"]])

    def test_the_car_graph_is_built_with_landmarks_into_mapped_files_with_a_smaller_heap(self):
        docker.run = self.importer
        with mock.patch.object(os, "chown"):
            info = graphs.street_graph("car", self.inputs)
        folder = store.CAR / info["graph"]
        self.assertTrue((folder / "graph" / "properties").exists())
        self.assertFalse((folder / "car.osm.pbf").exists())
        self.assertEqual(info, store.graph_info("car", info["graph"]))
        self.assertEqual([], list(store.BICYCLE.iterdir()) if store.BICYCLE.exists() else [])
        self.assertFalse(store.ELEVATION.exists())
        importer = self.commands[-1]
        self.assertFalse(any(value.endswith(":/elevation") for value in importer))
        self.assertEqual(["--network", "none"], importer[importer.index("--network") : importer.index("--network") + 2])
        self.assertIn(f"{folder}.partial/car.osm.pbf:/source/car.osm.pbf:ro", importer)
        # With landmarks, so the gateway can plan around closures, and the release then serves it with the same config.
        self.assertEqual(["import", "/opt/car-landmarks.yml"], importer[-2:])
        self.assertTrue(info["landmarks"])
        self.assertEqual("10g", importer[importer.index("--memory") + 1])
        java = next(value for value in importer if value.startswith("JAVA_TOOL_OPTIONS="))
        self.assertIn("-Xmx6g", java)
        self.assertIn("-Ddw.graphhopper.graph.dataaccess.default_type=MMAP", java)

    def test_a_failed_import_leaves_nothing_behind_and_says_why(self):
        def broken(command, **options):
            if command[:2] == ["docker", "run"]:
                raise subprocess.CalledProcessError(1, command)

        docker.run = broken
        with mock.patch.object(os, "chown"), self.assertRaisesRegex(pipeline.Rejected, "bicycle graph build failed: exit code 1"):
            graphs.street_graph("bicycle", self.inputs)
        self.assertEqual([], list(store.BICYCLE.iterdir()))

        output = (
            b"INFO start\njava.lang.RuntimeException: There was an issue with /elevation/dem147191 looking up the coordinates "
            b"57.08,11.66\n\tat com.graphhopper.X\nCaused by: java.net.UnknownHostException: elevation-tiles-prod.s3.amazonaws.com\n"
            b"\tat io.dropwizard.ExceptionMapper.run(ExceptionMapper.java:9)\n"
        )

        def missing_tile(command, **options):
            if command[:2] == ["docker", "run"]:
                (store.ELEVATION / "dem147191").write_bytes(b"converted")
                raise subprocess.CalledProcessError(1, command, output=output, stderr=b"")

        docker.run = missing_tile
        with mock.patch.object(os, "chown"), self.assertRaises(pipeline.Rejected) as failed:
            graphs.street_graph("bicycle", self.inputs)
        self.assertIn("looking up the coordinates 57.08,11.66", str(failed.exception))
        self.assertIn("UnknownHostException", str(failed.exception))
        # Its converted tiles go, the downloaded ones stay for the next build.
        self.assertEqual([], list(store.ELEVATION.glob("dem*")))
        self.assertTrue(list(store.ELEVATION.glob("*.hgt.gz")))

    def test_the_graph_is_renewed_only_in_a_full_refresh_once_a_month_old_and_kept_when_that_fails(self):
        now = datetime(2026, 12, 20, 2, 0, tzinfo=UTC)
        current = {"bicycle": {"graph": "g1", "source": {"retrievedAt": "2026-11-25T16:00:00+00:00"}}}
        built = []
        graphs.street_graph = lambda kind: built.append(kind) or {"graph": "g2"}
        self.assertEqual(current["bicycle"], graphs.renewed("bicycle", current, full=True, now=now))
        later = now + timedelta(days=5)
        self.assertEqual(current["bicycle"], graphs.renewed("bicycle", current, full=False, now=later))
        self.assertEqual({"graph": "g2"}, graphs.renewed("bicycle", current, full=True, now=later))
        self.assertIsNone(graphs.renewed("bicycle", {}, full=True, now=later))
        self.assertEqual(["bicycle"], built)
        car = {"car": {"graph": "c1", "source": {"retrievedAt": "2026-11-25T16:00:00+00:00"}}}
        self.assertEqual({"graph": "g2"}, graphs.renewed("car", car, full=True, now=later))
        self.assertEqual(["bicycle", "car"], built)
        graphs.street_graph = lambda kind: (_ for _ in ()).throw(pipeline.Rejected("download failed"))
        self.assertEqual(current["bicycle"], graphs.renewed("bicycle", current, full=True, now=later))
        # A broken image build is no reason to hold back the night's release either.
        graphs.street_graph = lambda kind: (_ for _ in ()).throw(subprocess.CalledProcessError(1, ["docker", "build"]))
        self.assertEqual(car["car"], graphs.renewed("car", car, full=True, now=later))


if __name__ == "__main__":
    unittest.main()
