"""Validating, activating and rolling back releases, the nightly update around them, and the command line."""

import re
import subprocess
import sys
import unittest
from datetime import UTC, datetime, timedelta
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import data_release
import pipeline
import temporary
from pipeline import build, docker, graphs, motis_import, probes, search, sources, stack, store, update
from release_inputs import pmtiles, restore, saved


class ActivationTest(unittest.TestCase):
    def setUp(self):
        root = temporary.folder(self)
        self.saved = saved(
            (store, "RELEASES"),
            (store, "REGISTRY"),
            (store, "MAINTENANCE"),
            (store, "ENV"),
            (stack, "compose"),
            (probes, "wait_until_answering"),
        )
        store.RELEASES, store.REGISTRY = root / "releases", root / "releases.json"
        store.MAINTENANCE, store.ENV = root / "state" / "maintenance", root / ".env"
        self.switches, self.failing, self.maintenance_seen, self.compose_calls = [], set(), [], []
        stack.compose = self.compose
        probes.wait_until_answering = self.answer
        for release, validated in (("old", True), ("new", True), ("unchecked", False)):
            (store.RELEASES / release).mkdir(parents=True)
            store.save_manifest(
                release,
                {
                    "id": release,
                    "searchVolume": f"search-{release}",
                    "timetable": {"firstDay": "2026-09-02", "lastDay": "2026-12-12"},
                    "transitRouter": "motis",
                    "validation": {"passed": validated},
                    # A young graph, so an update never renews it here (graphs.renewed uses wall time).
                    "bicycle": {"graph": f"g-{release}", "source": {"retrievedAt": datetime.now(UTC).isoformat()}},
                },
            )
        store.save_registry({"active": "old", "previous": None})

    def tearDown(self):
        restore(self.saved)

    def compose(self, project, environment, *arguments):
        self.compose_calls.append((project, environment["OPEN_MAPS_SEARCH_VOLUME"], arguments))
        if project == docker.LIVE_PROJECT and arguments[0] == "up":
            self.switches.append((project, environment["OPEN_MAPS_DATA_DIR"]))

    def answer(self, port, value, timeout, token=None, search=True, project=None):
        # Each stack's rental bicycles are in its own volume, which the rental probe reads.
        self.assertEqual(docker.VALIDATION_PROJECT if port == docker.VALIDATION_PORT else docker.LIVE_PROJECT, project)
        if port == docker.VALIDATION_PORT:
            self.validation_search = search
            return []
        self.assertTrue(search)
        self.maintenance_seen.append(store.MAINTENANCE.exists())
        self.assertEqual(store.MAINTENANCE.read_text(), token)
        self.assertIn("switchingTo", store.registry())
        active = Path(self.switches[-1][1]).name
        return [f"{active} broken"] if active in self.failing else []

    def test_validated_release_is_switched_in_under_maintenance(self):
        stack.activate("new")
        self.assertEqual({"active": "new", "previous": "old"}, store.registry())
        self.assertEqual([True], self.maintenance_seen)
        self.assertFalse(store.MAINTENANCE.exists())
        self.assertIn("OPEN_MAPS_SEARCH_VOLUME=search-new", store.ENV.read_text())
        self.assertIn("OPEN_MAPS_BICYCLE_DIR=" + str(store.BICYCLE / "g-new" / "graph"), store.ENV.read_text())
        self.assertEqual(1, len(store.manifest("new")["activations"]))

    def test_a_release_from_before_motis_is_never_switched_in_again_also_not_by_a_rollback(self):
        """OTP is gone: the gateway could neither route bicycles nor plan transit with such a release."""
        store.save_manifest("old", {"id": "old", "searchVolume": "search-old", "planningArea": "Köln–Bonn", "validation": {"passed": True}})
        stack.activate("new")
        with self.assertRaisesRegex(pipeline.Rejected, "not built for MOTIS"):
            stack.rollback()
        with self.assertRaisesRegex(pipeline.Rejected, "not built for MOTIS"):
            stack.activate("old")
        self.assertEqual({"active": "new", "previous": "old"}, store.registry())
        self.assertEqual(["new"], [Path(path).name for _, path in self.switches])
        self.assertFalse(store.MAINTENANCE.exists())

    def test_failing_release_brings_the_last_good_one_back(self):
        self.failing.add("new")
        with self.assertRaisesRegex(pipeline.Rejected, "new broken"):
            stack.activate("new")
        self.assertEqual(["new", "old"], [Path(path).name for _, path in self.switches])
        self.assertEqual({"active": "old", "previous": None}, store.registry())
        self.assertIn("OPEN_MAPS_DATA_DIR=" + str(store.RELEASES / "old"), store.ENV.read_text())
        self.assertNotIn("switchingTo", store.registry())
        self.assertFalse(store.MAINTENANCE.exists())

    def test_compose_exception_restores_the_running_release_before_leaving_maintenance(self):
        running = {}

        def compose(project, environment, *arguments):
            self.compose(project, environment, *arguments)
            release = Path(environment["OPEN_MAPS_DATA_DIR"]).name
            if arguments[0] == "up":
                running.update(dict.fromkeys(arguments[4:], release))
                if release == "new":
                    raise RuntimeError("compose interrupted")
            else:
                for service in arguments[3:]:
                    running.pop(service, None)

        stack.compose = compose
        with self.assertRaisesRegex(RuntimeError, "compose interrupted"):
            stack.activate("new")
        self.assertEqual(dict.fromkeys(stack.stack_services(store.manifest("old")), "old"), running)
        self.assertIn("OPEN_MAPS_SEARCH_VOLUME=search-old", store.ENV.read_text())
        self.assertEqual([True], self.maintenance_seen)
        self.assertEqual({"active": "old", "previous": None}, store.registry())
        self.assertFalse(store.MAINTENANCE.exists())

    def test_failed_rollback_keeps_maintenance_and_interrupted_switch_visible(self):
        self.failing.update(("new", "old"))
        with self.assertRaisesRegex(pipeline.Rejected, "old broken"):
            stack.activate("new")
        self.assertTrue(store.MAINTENANCE.exists())
        self.assertEqual("new", store.registry()["switchingTo"])

    def test_no_previous_release_keeps_maintenance_on_failure(self):
        store.save_registry({"active": None, "previous": None})
        self.failing.add("new")
        with self.assertRaisesRegex(pipeline.Rejected, "new broken"):
            stack.activate("new")
        self.assertTrue(store.MAINTENANCE.exists())

    def test_manual_command_cannot_interrupt_the_timer(self):
        def during_update():
            with (
                mock.patch.object(sys, "argv", ["data_release.py", "activate", "new"]),
                self.assertRaisesRegex(SystemExit, "another data release"),
            ):
                data_release.main()
            self.assertEqual("old", store.registry()["active"])

        with (
            mock.patch.object(data_release.geoip, "refresh"),
            mock.patch.object(update, "update", during_update),
            mock.patch.object(sys, "argv", ["data_release.py", "update"]),
        ):
            data_release.main()
        with mock.patch.object(sys, "argv", ["data_release.py", "activate", "new"]):
            data_release.main()
        self.assertEqual("new", store.registry()["active"])

    def active_tiles(self):
        path = store.RELEASES / "old" / "world.pmtiles"
        path.write_bytes(pmtiles())
        return {"file": path.name, "run": "r1", "sha256": sources.sha256(path)}

    def run_update(self, now, announced):
        calls, before = [], saved((sources, "published"), (build, "release"), (stack, "validate"), (stack, "activate"), (store, "prune"))
        sources.published = lambda url, since=None: (
            calls.append(("head", since)) or (announced[url] if isinstance(announced, dict) else announced)
        )
        self.graphs, self.timetables = [], []

        def built(recipe):
            # The update builds from downloads of today, with the whole planet's tiles.
            self.assertEqual((None, None, None), (recipe.inputs, recipe.extract, recipe.today))
            calls.append(("build", recipe.world, recipe.base))
            self.graphs.append((recipe.bicycle, recipe.car))
            self.timetables.append(recipe.timetable)
            return "fresh"

        build.release = built
        stack.validate = lambda release, timeout=900: calls.append(("validate", release))
        stack.activate = lambda release, timeout=900: calls.append(("activate", release))
        store.prune = lambda: calls.append(("prune",))
        try:
            update.update(now=now)
        finally:
            restore(before)
        return calls

    def test_update_builds_only_timetables_once_per_publication_and_keeps_world_tiles_osm_and_search(self):
        published = "Sat, 14 Nov 2026 09:28:21 GMT"
        old = store.manifest("old")
        active_tiles = self.active_tiles()
        osm = {"retrievedAt": "2026-11-26T02:00:00+00:00"}
        store.save_manifest(
            "old",
            {
                **old,
                "sources": {"gtfs-de-nv.zip": {"lastModified": published}, "germany.osm.pbf": osm},
                "tiles": active_tiles,
                "images": {"photon": search.PHOTON_IMAGE},
            },
        )
        (store.RELEASES / "old" / "germany.osm.pbf").write_bytes(b"osm")
        saturday = datetime(2026, 11, 28, 9, 45, tzinfo=UTC)
        self.assertEqual([("head", published)], self.run_update(saturday, published))
        newer = "Sat, 28 Nov 2026 09:42:00 GMT"
        world = (store.RELEASES / "old" / "world.pmtiles", active_tiles)
        self.assertEqual(
            [("head", published), ("prune",), ("build", world, "old"), ("validate", "fresh"), ("activate", "fresh"), ("prune",)],
            self.run_update(saturday, newer),
        )
        self.assertEqual(newer, store.registry()["lastAttempt"])
        self.assertEqual([], self.run_update(saturday + timedelta(minutes=5), newer))
        self.assertEqual([("head", published)], self.run_update(saturday + timedelta(minutes=75), newer))

    def test_a_delfi_release_follows_delfis_and_gtfs_des_long_distance_publications_and_stays_delfi(self):
        """Both realtime streams only match their newest timetables, so a new publication of either renews the release."""
        fv, delfi = "Sat, 28 Nov 2026 09:40:00 GMT", "Sat, 28 Nov 2026 16:35:18 GMT"
        old = store.manifest("old")
        store.save_manifest(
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
            return {sources.SOURCES["gtfs-de-fv.zip"]["url"]: fv_now, sources.DELFI_URL: delfi_now}

        tuesday = datetime(2026, 12, 1, 10, 0, tzinfo=UTC)
        self.assertEqual([("head", fv), ("head", delfi)], self.run_update(tuesday, urls(fv, delfi)))
        newer = "Sat, 05 Dec 2026 16:30:00 GMT"
        calls = self.run_update(tuesday.replace(day=5, hour=17), urls(fv, newer))
        self.assertEqual([("head", fv), ("head", delfi), ("prune",), ("build", None, None)], calls[:4])
        self.assertEqual(["delfi"], self.timetables)
        self.assertEqual([fv, newer], store.registry()["lastAttempt"])
        # Attempted once: the same publications build nothing again, a new long-distance feed does.
        self.assertEqual([("head", fv), ("head", delfi)], self.run_update(tuesday.replace(day=5, hour=18), urls(fv, newer)))
        calls = self.run_update(tuesday.replace(day=5, hour=19), urls("Sat, 05 Dec 2026 18:40:00 GMT", newer))
        self.assertIn(("build", None, None), calls)
        self.assertEqual(["delfi"], self.timetables)

    def test_a_failed_build_is_tried_again_and_without_a_reusable_base_everything_is_rebuilt(self):
        old = store.manifest("old")
        store.save_manifest("old", {**old, "sources": {"gtfs-de-nv.zip": {"lastModified": "Sat, 14 Nov 2026 09:28:21 GMT"}}})
        saved = build.release
        build.release = lambda recipe: (_ for _ in ()).throw(pipeline.Rejected("download failed"))
        try:
            with self.assertRaises(pipeline.Rejected):
                update.update(now=datetime(2026, 11, 28, 9, 45, tzinfo=UTC))
        finally:
            build.release = saved
        self.assertNotIn("lastAttempt", store.registry())
        calls = self.run_update(datetime(2026, 11, 28, 9, 50, tzinfo=UTC), "Sat, 28 Nov 2026 09:42:00 GMT")
        self.assertIn(("build", None, None), calls)

    def test_new_timetables_on_a_release_with_a_nominatim_search_rebuild_the_search_too(self):
        published = "Sat, 14 Nov 2026 09:28:21 GMT"
        old = store.manifest("old")
        store.save_manifest(
            "old",
            {
                **old,
                "sources": {"gtfs-de-nv.zip": {"lastModified": published}, "germany.osm.pbf": {"retrievedAt": "2026-11-26T02:00:00+00:00"}},
                "images": {"nominatim": "mediagis/nominatim:5.3"},
            },
        )
        (store.RELEASES / "old" / "germany.osm.pbf").write_bytes(b"osm")
        calls = self.run_update(datetime(2026, 11, 28, 9, 50, tzinfo=UTC), "Sat, 28 Nov 2026 09:42:00 GMT")
        self.assertIn(("build", None, None), calls)

    def test_osm_and_search_are_renewed_at_night_with_a_full_build(self):
        published = "Sat, 21 Nov 2026 09:42:00 GMT"
        old = store.manifest("old")
        store.save_manifest(
            "old",
            {
                **old,
                "sources": {"gtfs-de-nv.zip": {"lastModified": published}, "germany.osm.pbf": {"retrievedAt": "2026-11-21T10:03:47+00:00"}},
            },
        )
        (store.RELEASES / "old" / "germany.osm.pbf").write_bytes(b"osm")
        self.assertEqual([("head", published)], self.run_update(datetime(2026, 11, 27, 2, 0, tzinfo=UTC), published))
        self.assertEqual([("head", published)], self.run_update(datetime(2026, 11, 28, 2, 0, tzinfo=UTC), published))
        night = datetime(2026, 11, 29, 2, 0, tzinfo=UTC)
        self.assertEqual(
            [("head", published), ("prune",), ("build", None, None), ("validate", "fresh"), ("activate", "fresh"), ("prune",)],
            self.run_update(night, published),
        )
        self.assertEqual("2026-11-29", store.registry()["lastBaseAttempt"])
        self.assertEqual([("head", published)], self.run_update(night.replace(hour=3), published))

    def test_validation_leaves_out_the_search_the_live_stack_runs_on_and_activation_probes_it(self):
        store.save_manifest("new", {**store.manifest("new"), "searchVolume": "search-old", "validation": {}})
        stack.validate("new")
        self.assertEqual(
            (
                docker.VALIDATION_PROJECT,
                "search-old",
                ("up", "-d", "--build", "--quiet-pull", "edge", "gateway", "realtime-fetch", "realtime", "bicycle", "transit", "tiles"),
            ),
            self.compose_calls[0],
        )
        services = re.findall(r"^  ([a-z-]+):$", (store.ROOT / "compose.yaml").read_text().split("\nnetworks:")[0], re.M)
        self.assertEqual(sorted(services), sorted(stack.SERVICES))
        self.assertFalse(self.validation_search)
        self.assertFalse(store.manifest("new")["validation"]["searchProbed"])
        stack.activate("new")
        self.assertEqual({"active": "new", "previous": "old"}, store.registry())
        self.assertIn("OPEN_MAPS_SEARCH_VOLUME=search-old", store.ENV.read_text())

    def test_a_release_with_its_own_search_volume_is_validated_with_search(self):
        stack.validate("new")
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

    def test_a_car_graph_with_landmarks_is_served_with_the_landmarks_config(self):
        car = {"graph": "c1", "area": "Deutschland", "bounds": [5.8, 47.2, 15.1, 55.1], "landmarks": True}
        store.save_manifest("new", {**store.manifest("new"), "car": car})
        self.assertEqual("car-landmarks.yml", stack.compose_environment("new", 1)["OPEN_MAPS_CAR_CONFIG"])
        stack.activate("new")
        self.assertIn("OPEN_MAPS_CAR_CONFIG=car-landmarks.yml", store.ENV.read_text())

    def test_a_bicycle_graph_with_heights_is_served_with_their_config_and_an_older_one_without(self):
        self.assertEqual("bicycle.yml", stack.compose_environment("new", 1)["OPEN_MAPS_BICYCLE_CONFIG"])
        bicycle = {**store.manifest("new")["bicycle"], "elevation": {"tiles": 99}}
        store.save_manifest("new", {**store.manifest("new"), "bicycle": bicycle})
        self.assertEqual("bicycle-elevation.yml", stack.compose_environment("new", 1)["OPEN_MAPS_BICYCLE_CONFIG"])
        stack.activate("new")
        self.assertIn("OPEN_MAPS_BICYCLE_CONFIG=bicycle-elevation.yml", store.ENV.read_text())

    def test_a_release_with_a_car_graph_runs_the_car_service_and_a_rollback_stops_it(self):
        car = {"graph": "c1", "area": "Deutschland", "bounds": [5.8, 47.2, 15.1, 55.1]}
        store.save_manifest("new", {**store.manifest("new"), "car": car})
        stack.validate("new")
        self.assertEqual(
            (
                "up",
                "-d",
                "--build",
                "--quiet-pull",
                "edge",
                "gateway",
                "realtime-fetch",
                "traffic-fetch",
                "realtime",
                "search",
                "bicycle",
                "car",
                "transit",
                "tiles",
            ),
            self.compose_calls[0][2],
        )
        stack.activate("new")
        self.assertIn("OPEN_MAPS_CAR_DIR=" + str(store.CAR / "c1" / "graph"), store.ENV.read_text())
        # A car graph from before landmarks keeps the plain config, which GraphHopper serves it with.
        self.assertNotIn("OPEN_MAPS_CAR_CONFIG", store.ENV.read_text())
        self.assertEqual(("rm", "--stop", "--force", "rental-fetch"), self.compose_calls[-1][2])
        stack.rollback()
        self.assertEqual(("rm", "--stop", "--force", "car", "traffic-fetch", "rental-fetch"), self.compose_calls[-1][2])
        self.assertNotIn("OPEN_MAPS_CAR_DIR", store.ENV.read_text())

    def test_switching_to_a_release_that_runs_every_optional_service_removes_none(self):
        """5.12.2026: compose rm without service names removed the whole live stack, also on the rollback."""
        car = {"graph": "c1", "area": "Deutschland", "bounds": [5.8, 47.2, 15.1, 55.1]}
        for release in ("old", "new"):
            store.save_manifest(release, {**store.manifest(release), "car": car, "rental": motis_import.RENTAL})
        self.failing.add("new")
        with self.assertRaises(pipeline.Rejected):
            stack.activate("new")
        self.assertEqual(["new", "old"], [Path(path).name for _, path in self.switches])
        removals = [
            arguments
            for project, _, arguments in self.compose_calls
            if project == docker.LIVE_PROJECT and arguments[0] in ("rm", "down", "stop")
        ]
        self.assertEqual([], removals)

    def test_a_full_refresh_renews_the_car_graph_only_in_a_night_the_bicycle_graph_stays(self):
        old = store.manifest("old")
        stale = {"retrievedAt": "2026-10-01T02:00:00+00:00"}
        store.save_manifest(
            "old",
            {
                **old,
                "transitRouter": "motis",
                "images": {"photon": search.PHOTON_IMAGE},
                "sources": {"gtfs-de-nv.zip": {"lastModified": "Sat, 21 Nov 2026 09:28:21 GMT"}, "germany.osm.pbf": stale},
                "bicycle": {"graph": "b1", "source": stale},
                "car": {"graph": "c1", "source": stale},
            },
        )
        built = []
        with mock.patch.object(graphs, "street_graph", lambda kind: built.append(kind) or {"graph": f"{kind}-new"}):
            self.run_update(datetime(2026, 11, 27, 2, 0, tzinfo=UTC), "Sat, 21 Nov 2026 09:28:21 GMT")
            self.assertEqual(["bicycle"], built)
            self.assertEqual([({"graph": "bicycle-new"}, {"graph": "c1", "source": stale})], self.graphs)
            store.save_manifest(
                "old", {**store.manifest("old"), "bicycle": {"graph": "b2", "source": {"retrievedAt": datetime.now(UTC).isoformat()}}}
            )
            store.save_registry({"active": "old", "previous": None})
            # Saturday night belongs to the new timetables; the next full refresh comes on Sunday.
            self.run_update(datetime(2026, 11, 29, 2, 0, tzinfo=UTC), "Sat, 21 Nov 2026 09:28:21 GMT")
        self.assertEqual(["bicycle", "car"], built)
        self.assertEqual({"graph": "car-new"}, self.graphs[-1][1])

    def test_rental_bicycles_are_fetched_only_for_releases_that_read_them(self):
        """Rental-fetch talks to nextbike; it runs only where MOTIS plans with its files, and a rollback stops it."""
        store.save_manifest("new", {**store.manifest("new"), "rental": motis_import.RENTAL})
        stack.validate("new")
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
        stack.activate("new")
        self.assertEqual(("rm", "--stop", "--force", "car", "traffic-fetch"), self.compose_calls[-1][2])
        stack.rollback()
        self.assertEqual(("rm", "--stop", "--force", "car", "traffic-fetch", "rental-fetch"), self.compose_calls[-1][2])

    def test_nightly_releases_take_over_the_active_releases_germany_wide_streets_when_it_has_them(self):
        published = "Sat, 14 Nov 2026 09:28:21 GMT"
        old = store.manifest("old")
        store.save_manifest(
            "old",
            {
                **old,
                "transitRouter": "motis",
                "images": {"photon": search.PHOTON_IMAGE},
                "sources": {"gtfs-de-nv.zip": {"lastModified": published}, "germany.osm.pbf": {"retrievedAt": "2026-11-26T02:00:00+00:00"}},
            },
        )
        calls = self.run_update(datetime(2026, 11, 28, 9, 50, tzinfo=UTC), "Sat, 28 Nov 2026 09:42:00 GMT")
        # Germany's extract is not in the release folder, so nothing can be taken over.
        self.assertIn(("build", None, None), calls)
        (store.RELEASES / "old" / "germany.osm.pbf").write_bytes(b"osm")
        store.save_registry({"active": "old", "previous": None})
        calls = self.run_update(datetime(2026, 11, 28, 10, 50, tzinfo=UTC), "Sat, 28 Nov 2026 10:42:00 GMT")
        self.assertIn(("build", None, "old"), calls)
        self.assertFalse(update.base_refresh_due(datetime(2026, 11, 30, 2, 0, tzinfo=UTC), store.manifest("old"), None))
        self.assertTrue(update.base_refresh_due(datetime(2026, 12, 2, 2, 0, tzinfo=UTC), store.manifest("old"), None))

    def test_a_release_can_be_built_on_the_active_search_streets_and_world_tiles(self):
        old = store.manifest("old")
        active_tiles = self.active_tiles()
        store.save_manifest("old", {**old, "images": {"photon": search.PHOTON_IMAGE}, "tiles": active_tiles, "bicycle": {"graph": "g1"}})
        builds = []
        with (
            mock.patch.object(build, "release", builds.append),
            mock.patch.object(sys, "argv", ["data_release.py", "build", "--keep-active-base"]),
        ):
            data_release.main()
        self.assertEqual(
            [
                build.Recipe(
                    bicycle={"graph": "g1"},
                    car=None,
                    timetable="gtfs.de",
                    base="old",
                    world=(store.RELEASES / "old" / "world.pmtiles", active_tiles),
                    extract=None,
                    inputs=None,
                )
            ],
            builds,
        )
        # A release is built from the active release's timetable unless told otherwise.
        store.save_manifest("old", {**store.manifest("old"), "timetable": {"source": "delfi"}})
        for argv, timetable in (
            (["data_release.py", "build"], "delfi"),
            (["data_release.py", "build", "--timetable", "gtfs.de"], "gtfs.de"),
        ):
            with (
                mock.patch.object(build, "release", builds.append),
                mock.patch.object(sys, "argv", argv),
            ):
                data_release.main()
            self.assertEqual(timetable, builds[-1].timetable)

    def test_a_new_car_graph_is_built_on_request_and_otherwise_taken_over_from_the_active_release(self):
        store.save_manifest("old", {**store.manifest("old"), "images": {"photon": search.PHOTON_IMAGE}, "bicycle": {"graph": "g1"}})
        cars = []
        with (
            mock.patch.object(build, "release", lambda recipe: cars.append(recipe.car)),
            mock.patch.object(graphs, "street_graph", lambda kind, inputs=None: {"graph": "c-new"}),
            mock.patch.object(sys, "argv", ["data_release.py", "build", "--new-car-graph", "--keep-active-base"]),
        ):
            data_release.main()
        store.save_manifest("old", {**store.manifest("old"), "car": {"graph": "c-new"}})
        with (
            mock.patch.object(build, "release", lambda recipe: cars.append(recipe.car)),
            mock.patch.object(sys, "argv", ["data_release.py", "build"]),
        ):
            data_release.main()
        self.assertEqual([{"graph": "c-new"}, {"graph": "c-new"}], cars)
        store.save_manifest("old", {"id": "old", "searchVolume": None})
        with (
            mock.patch.object(
                graphs, "street_graph", lambda kind, inputs=None: self.fail("built a graph for a release that cannot be built")
            ),
            mock.patch.object(sys, "argv", ["data_release.py", "build", "--new-car-graph", "--keep-active-base"]),
            self.assertRaisesRegex(SystemExit, "no search index"),
        ):
            data_release.main()

    def test_prune_removes_bicycle_and_car_graphs_no_release_uses_any_more(self):
        store.BICYCLE, store.CAR = temporary.folder(self) / "bicycle", temporary.folder(self) / "car"
        try:
            for folder in (store.BICYCLE, store.CAR):
                for graph in ("g-kept", "g-gone", "g-new.partial"):
                    (folder / graph / "graph").mkdir(parents=True)
            store.save_manifest("old", {**store.manifest("old"), "bicycle": {"graph": "g-kept"}, "car": {"graph": "g-kept"}})
            with mock.patch.object(subprocess, "run"):
                store.prune()
            for folder in (store.BICYCLE, store.CAR):
                self.assertEqual(["g-kept", "g-new.partial"], sorted(graph.name for graph in folder.iterdir()))
        finally:
            store.BICYCLE, store.CAR = store.DATA / "bicycle", store.DATA / "car"

    def test_prune_keeps_a_search_volume_a_kept_release_still_uses(self):
        for release, volume in (("older", "search-old"), ("oldest", "search-oldest")):
            (store.RELEASES / release).mkdir()
            store.save_manifest(release, {"id": release, "searchVolume": volume})
        store.save_registry({"active": "old", "previous": "new"})
        with mock.patch.object(subprocess, "run") as host:
            store.prune()
        removed = [call.args[0][-1] for call in host.call_args_list if call.args[0][:3] == ["docker", "volume", "rm"]]
        self.assertEqual(["search-oldest", "search-unchecked"], sorted(removed))
        self.assertEqual(["new", "old"], sorted(folder.name for folder in store.RELEASES.iterdir()))

    def test_unvalidated_release_is_never_activated_and_rollback_goes_to_previous(self):
        with self.assertRaisesRegex(pipeline.Rejected, "not validated"):
            stack.activate("unchecked")
        self.assertEqual([], self.switches)
        stack.activate("new")
        stack.rollback()
        self.assertEqual({"active": "old", "previous": "new"}, store.registry())


if __name__ == "__main__":
    unittest.main()
