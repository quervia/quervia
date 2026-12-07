"""The probes a release must pass before it is validated or stays live."""

import json
import subprocess
import sys
import unittest
from datetime import datetime, timedelta
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import rental
import temporary
from pipeline import probes
from release_inputs import restore, saved


class ProbeTest(unittest.TestCase):
    """The probes ask the release's own gateway real public cases."""

    value = {"timetable": {"firstDay": "2026-11-01", "lastDay": "2026-12-31"}, "tiles": {}}

    def setUp(self):
        self.saved = saved(
            (probes, "request"),
            (probes, "SEARCH_PROBES"),
            (probes, "BICYCLE_PROBES"),
            (probes, "GERMANY_BICYCLE_PROBES"),
            (probes, "TILE_PROBES"),
            (probes, "GERMANY_TRANSIT_PROBES"),
        )
        (
            probes.SEARCH_PROBES,
            probes.BICYCLE_PROBES,
            probes.GERMANY_BICYCLE_PROBES,
            probes.TILE_PROBES,
            probes.GERMANY_TRANSIT_PROBES,
        ) = {}, [], [], [], []
        self.requests, self.cycled = [], [{"mode": "BICYCLE"}, {"mode": "RAIL"}, {"mode": "WALK"}]
        self.regional = [{"mode": "RAIL", "line": "RB26"}]
        self.rented = []
        self.request_legs = [{"mode": "WALK"}, {"mode": "RAIL"}]
        self.car_status, self.car_steps = 200, [{"turn": "KEEP_RIGHT", "towards": "Frankfurt am Main", "ref": "A 3"}]
        probes.request = self.request

    def tearDown(self):
        restore(self.saved)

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
        folder = temporary.folder(self)
        for group, listed in systems.items():
            (folder / group).mkdir()
            (folder / group / "manifest.json").write_text(json.dumps({"systems": [{"id": system, "url": system} for system in listed]}))
        inspected = []

        def inspect(command, **options):
            inspected.append(command)
            return subprocess.CompletedProcess(command, 0, f"{folder}\n", "")

        patcher = mock.patch.object(subprocess, "run", inspect)
        patcher.start()
        self.addCleanup(patcher.stop)
        return inspected

    def test_rental_bicycles_are_probed_now_and_one_trip_must_take_one(self):
        rented = {**self.value, "transitRouter": "motis", "rental": {"attribution": "nextbike"}}
        inspected = self.offer({"nextbike": ["nextbike_kg", "nextbike_bn"], "callabike": ["callabike"]})
        self.rented = [{"mode": "WALK"}, {"mode": "BICYCLE", "rental": {"system": "KVB Rad"}}, {"mode": "WALK"}]
        before = datetime.now(probes.BERLIN)
        self.assertEqual([], probes.probe(1, rented, project="open-maps-validate"))
        self.assertEqual(["docker", "volume", "inspect", "-f", "{{ .Mountpoint }}", "open-maps-validate_rental"], inspected[0])
        asked = [body for body in self.requests if body.get("bicycle") == "rental"]
        # Where the bicycles stand is only known now, not on the timetable's probe day.
        self.assertEqual((50.923, before.date().isoformat()), (asked[0]["start"]["lat"], asked[0]["date"]))
        self.assertLessEqual(
            abs(datetime.strptime(f"{asked[0]['date']} {asked[0]['time']}", "%Y-%m-%d %H:%M").replace(tzinfo=probes.BERLIN) - before),
            timedelta(minutes=2),
        )
        # MOTIS without the rental bicycles answers with walks and rides only; every trip is asked before failing.
        self.rented = [{"mode": "WALK"}, {"mode": "TRAM"}, {"mode": "WALK"}]
        self.requests.clear()
        self.assertEqual(["rental: 3 systems offered, no rental bicycle on 3 trips"], probes.probe(1, rented, project="open-maps-validate"))
        self.assertEqual(len(probes.RENTAL_PROBES), len([body for body in self.requests if body.get("bicycle") == "rental"]))
        # Releases without rental bicycles are not asked.
        self.requests.clear()
        self.assertEqual([], probes.probe(1, {**self.value, "transitRouter": "motis"}))
        self.assertFalse([body for body in self.requests if body.get("bicycle") == "rental"])

    def test_rental_bicycles_wait_for_rental_fetch_and_are_not_probed_when_no_system_is_reachable(self):
        rented = {**self.value, "transitRouter": "motis", "rental": {"attribution": "nextbike"}}
        self.rented = [{"mode": "WALK"}]
        # A fresh volume: rental-fetch has not listed anything yet, so the probe is tried again.
        self.offer({})
        self.assertEqual(["rental: rental-fetch has listed no systems yet"], probes.probe(1, rented))
        # nextbike and Call a Bike unreachable: both groups list only the stand-in, nothing MOTIS could plan with.
        self.offer({"nextbike": [rental.EMPTY], "callabike": [rental.EMPTY]})
        self.requests.clear()
        self.assertEqual([], probes.probe(1, rented))
        self.assertFalse([body for body in self.requests if body.get("bicycle") == "rental"])

    def test_regional_only_is_probed_and_must_avoid_long_distance_trains(self):
        self.regional = [{"mode": "RAIL", "line": "RE5"}, {"mode": "RAIL", "line": "RE2"}]
        motis = {**self.value, "transitRouter": "motis"}
        self.assertEqual([], probes.probe(1, motis))
        self.assertEqual(
            [(50.943, 50.1072)], [(body["start"]["lat"], body["destination"]["lat"]) for body in self.requests if body.get("regionalOnly")]
        )
        self.regional = [{"mode": "RAIL", "line": "IC 35"}, {"mode": "RAIL", "line": "RE5"}, {"mode": "RAIL", "line": "ICE-Ersatzverkehr"}]
        self.assertEqual([], probes.probe(1, motis))
        for legs in (
            [{"mode": "RAIL", "line": None, "tripName": "ICE 78"}],
            [{"mode": "RAIL", "line": "FLX20"}],
            [{"mode": "RAIL", "line": "91N"}],
            [{"mode": "RAIL", "line": "EC"}],
            [{"mode": "WALK"}],
        ):
            self.regional = legs
            failures = probes.probe(1, motis)
            self.assertEqual(1, len(failures))
            self.assertIn("regional only", failures[0])

    def test_bike_and_ride_is_probed_and_must_cycle_to_a_ride(self):
        motis = {**self.value, "transitRouter": "motis"}
        self.assertEqual([], probes.probe(1, motis))
        bike = [body for body in self.requests if body.get("bicycle") == "park"]
        self.assertEqual([("2026-12-02", "08:00", 50.93)], [(body["date"], body["time"], body["start"]["lat"]) for body in bike])
        # A gateway that ignores the bicycle answers with walks; MOTIS without bicycle streets with nothing.
        for legs in ([{"mode": "WALK"}, {"mode": "RAIL"}], [{"mode": "BICYCLE"}]):
            self.cycled = legs
            failures = probes.probe(1, motis)
            self.assertEqual(1, len(failures))
            self.assertIn("bike and ride", failures[0])

    def test_releases_with_route_courses_must_draw_every_train_along_its_tracks(self):
        sechtem = {"name": "Sechtem", "at": [7.0, 50.8]}
        # DELFI's shapes repeat each stop; the points are many, but all of them lie at the stops.
        straight = {
            "mode": "RAIL",
            "line": "RE5",
            "coordinates": [[7.11, 50.71], [7.11, 50.71], [7.0, 50.8], [7.0, 50.8], [6.97, 50.94], [6.97, 50.94]],
            "stops": [sechtem],
        }
        tracks = {**straight, "line": "RE1", "coordinates": [[7.11, 50.71], [7.05, 50.75], [7.0, 50.8], [6.97, 50.94]]}
        walk = {"mode": "WALK", "coordinates": [[7.1, 50.7], [7.11, 50.71]]}
        bus = {"mode": "BUS", "line": "SB60", "coordinates": [[7.11, 50.71], [7.0, 50.8]], "stops": []}
        self.request_legs = [walk, straight, bus]
        motis = {**self.value, "transitRouter": "motis"}
        # Releases built before route shapes (and a rollback to one) still draw straight lines.
        self.assertEqual([], probes.probe(1, motis))
        shaped = {**motis, "routeShapes": True}
        failure = ["transit: 1 of 1 train lines drawn straight from stop to stop: RE5"]
        self.assertEqual(failure, probes.probe(1, shaped))
        # A point between the stops, 50 m off the line, is still at the stop; one far from every stop is a course.
        straight["coordinates"][1:1] = [[7.1105, 50.7103]]
        self.assertEqual(failure, probes.probe(1, shaped))
        straight["coordinates"][1:2] = [[7.05, 50.75]]
        self.assertEqual([], probes.probe(1, shaped))
        stops_only = straight | {"coordinates": straight["coordinates"][2:]}
        # One line OSM cannot be matched for, among more lines along their tracks, does not stop the release; half of them does.
        self.request_legs = [walk, stops_only, tracks, tracks | {"line": "S19"}, bus]
        self.assertEqual([], probes.probe(1, shaped))
        self.request_legs = [
            walk,
            stops_only,
            stops_only | {"line": None, "tripName": None, "from": {"name": "Bonn Hbf"}, "to": {"name": "Köln Hbf"}},
            tracks,
            bus,
        ]
        self.assertEqual(
            ["transit: 2 of 3 train lines drawn straight from stop to stop: Bonn Hbf -> Köln Hbf, RE5"], probes.probe(1, shaped)
        )
        self.request_legs = [walk, bus]
        self.assertEqual(["transit: no train to check the courses with"], probes.probe(1, shaped))

    def test_car_routes_are_probed_only_with_a_car_graph_and_must_name_signposted_destinations(self):
        self.assertEqual([], probes.probe(1, self.value))
        self.assertFalse(any(body.get("mode") for body in self.requests))
        car = {**self.value, "car": {"graph": "c1"}}
        self.assertEqual([], probes.probe(1, car))
        self.assertEqual(len(probes.CAR_PROBES), sum(body.get("mode") == "car" for body in self.requests))
        self.car_steps = [{"turn": "LEFT", "street": "Ring"}]
        self.assertEqual(["car: no step names a signposted destination"], probes.probe(1, car))
        self.car_status = 502
        failures = probes.probe(1, car)
        self.assertEqual(len(probes.CAR_PROBES), len(failures))
        self.assertTrue(all(failure.startswith("car ") for failure in failures))


if __name__ == "__main__":
    unittest.main()
