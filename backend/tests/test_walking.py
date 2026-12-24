import itertools
import json
import sys
import unittest
import urllib.request
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import motis
from test_planning import FIXTURES, GatewayTestCase, motis_line, recorded

NOTHING_FOUND = {"itineraries": [], "direct": []}


def point(text):
    lat, lon = map(float, text.split(","))
    return {"lat": lat, "lon": lon}


def shown(steps):
    """What a step tells: the turn, the street and whether it is stairs."""
    return [(step["turn"], step["street"], step.get("way")) for step in steps]


class WalkingTestCase(GatewayTestCase):
    """MOTIS answers as recorded on 24.12.2026 between public landmarks, and only the very request that was recorded."""

    def setUp(self):
        super().setUp()
        self.recordings = {}
        self.motis_answer = self.from_recording

    def from_recording(self, path, params):
        for recording in self.recordings.values():
            if recording["request"] == {"path": path, "params": params}:
                return recording["status"], recording["body"]
        return 500, {"error": "not recorded"}

    def walk(self, name, *more):
        self.recordings = {each: recorded(f"walk_{each}") for each in (name, *more)}
        params = self.recordings[name]["request"]["params"]
        return self.post({"start": point(params["fromPlace"]), "destination": point(params["toPlace"]), "mode": "walk"})

    def raw(self, name):
        return self.recordings[name]["body"]["direct"][0]["legs"][0]


class WalkingRouteTest(WalkingTestCase):
    def test_a_walk_has_the_shape_of_a_street_route_and_the_time_a_connection_gives_the_same_walk(self):
        status, route = self.walk("koeln_dom_neumarkt")
        self.assertEqual(200, status)
        self.assertEqual({"coordinates", "meters", "seconds", "steps"}, set(route))
        # 18:34 minutes. MOTIS' start and end lie 18 minutes apart, but a walk to a stop is rounded up to 19, like the app does.
        self.assertEqual((1303.0, 1114), (route["meters"], route["seconds"]))
        self.assertEqual(motis.motis_geometry(self.raw("koeln_dom_neumarkt")["legGeometry"]), route["coordinates"])
        self.assertEqual([], self.bicycle_requests)

    def test_the_steps_cover_every_recorded_walk_from_its_start_to_its_end(self):
        for path in sorted(FIXTURES.glob("walk_*.json")):
            name = path.stem.removeprefix("walk_")
            if not recorded(path.stem)["body"]["direct"] or name.endswith("_quicker"):
                continue
            with self.subTest(name):
                _, route = self.walk(name)
                steps = route["steps"]
                self.assertEqual("DEPART", steps[0]["turn"])
                self.assertEqual(route["coordinates"][0], steps[0]["at"])
                self.assertAlmostEqual(route["meters"], sum(step["meters"] for step in steps))
                places = [route["coordinates"].index(step["at"]) for step in steps]
                self.assertEqual(sorted(set(places)), places)
                self.assertLess(len(steps), len(self.raw(name)["steps"]) / 3)

    def test_through_a_park_without_street_names_only_real_turns_and_stairs_remain(self):
        """Brandenburger Tor to the Siegessäule: 63 raw steps, 34 of them without a name, and a tunnel under the roundabout."""
        _, route = self.walk("berlin_tiergarten")
        self.assertEqual(
            [
                ("DEPART", "Platz des 18. März", None),
                ("LEFT", None, None),
                ("RIGHT", None, None),
                ("CONTINUE", "Bremer Weg", None),
                ("CONTINUE", None, "stairs"),
                ("RIGHT", None, None),
                ("LEFT", None, None),
                ("CONTINUE", None, "stairs"),
                ("LEFT", None, None),
            ],
            shown(route["steps"]),
        )

    def test_flights_of_stairs_with_landings_between_them_are_one_step_of_their_own(self):
        """Up to Heidelberg castle MOTIS names four flights within 45 m."""
        _, route = self.walk("heidelberg_schloss")
        self.assertEqual(4, sum(step["relativeDirection"] == "STAIRS" for step in self.raw("heidelberg_schloss")["steps"]))
        self.assertEqual(
            [
                ("DEPART", "Ingrimstraße", None),
                ("RIGHT", "Zwingerstraße", None),
                ("CONTINUE", "Burgweg", None),
                ("CONTINUE", None, "stairs"),
                ("SLIGHT_RIGHT", None, None),
                ("SLIGHT_LEFT", "Altan", None),
            ],
            shown(route["steps"]),
        )
        self.assertEqual([45.0], [round(step["meters"]) for step in route["steps"] if step.get("way")])

    def test_stairs_keep_their_name_and_the_same_street_goes_on_after_them(self):
        _, route = self.walk("wuppertal_toelleturm")
        steps = shown(route["steps"])
        stairs = [street for _, street, way in steps if way == "stairs"]
        self.assertEqual(["Kieseltreppe", "Hans-Joachim-Thias-Weg", "Wickülertreppe", "Wickülertreppe"], stairs)
        after = steps[steps.index(("CONTINUE", "Hans-Joachim-Thias-Weg", "stairs")) + 1]
        self.assertEqual(("CONTINUE", "Hans-Joachim-Thias-Weg", None), after)

    def test_a_street_only_crossed_gives_the_way_no_name_and_a_loop_keeps_both_its_turns(self):
        """München Marienplatz to the Englischer Garten: 33 m of Carl-Theodor-Straße lie on 1.3 km of path, and stairs lead round
        into an underpass, where two turns to the left must not become one to the right."""
        _, route = self.walk("muenchen_hofgarten")
        raw = {step["streetName"] for step in self.raw("muenchen_hofgarten")["steps"]}
        self.assertLessEqual({"Carl-Theodor-Straße", "Altenhofstraße"}, raw)
        self.assertFalse({"Carl-Theodor-Straße", "Altenhofstraße"} & {step["street"] for step in route["steps"]})
        self.assertEqual(
            [("RIGHT", None, None), ("RIGHT", None, "stairs"), ("LEFT", None, None), ("LEFT", None, None)], shown(route["steps"])[-4:]
        )

    def test_the_walks_of_a_connection_stay_as_they_were(self):
        """Apps read those steps today: no stairs in them, and the turns as before."""
        walks = [
            leg
            for path in sorted(FIXTURES.glob("*.json"))
            if isinstance(recorded(path.stem)["body"], dict)
            for itinerary in recorded(path.stem)["body"].get("itineraries") or []
            for leg in itinerary["legs"]
            if leg["mode"] == "WALK" and any(step["relativeDirection"] == "STAIRS" for step in leg.get("steps") or [])
        ]
        self.assertGreater(len(walks), 10)
        for leg in walks:
            steps = motis.motis_leg(leg, lambda millis: "2026-12-02")["steps"]
            self.assertTrue(all(set(step) <= {"turn", "street", "at", "meters", "exit"} for step in steps))


class NoWalkTest(WalkingTestCase):
    def test_a_walk_over_six_hours_is_too_far(self):
        # MOTIS finds nothing within its limit, and a walk only when asked at a quicker pace.
        self.assertEqual((422, {"error": "too_far"}), self.walk("bonn_koeln", "bonn_koeln_quicker"))
        self.assertEqual(2, len(self.motis_requests))

    def test_points_further_apart_than_six_hours_straight_ahead_are_too_far_without_asking(self):
        body = {"start": point("52.5163,13.3777"), "destination": point("48.1374,11.5755"), "mode": "walk"}
        self.assertEqual((422, {"error": "too_far"}), self.post(body))
        self.assertEqual([], self.motis_requests)

    def test_an_island_without_a_way_to_it_has_no_route(self):
        self.assertEqual((422, {"error": "no_route"}), self.walk("helgoland_duene", "helgoland_duene_quicker"))

    def test_points_outside_the_area_are_named_without_asking(self):
        paris, koeln = point("48.8584,2.2945"), point("50.9413,6.9583")
        outside = {"error": "outside_area", "area": "Deutschland"}
        self.assertEqual((422, {**outside, "points": ["destination"]}), self.post({"start": koeln, "destination": paris, "mode": "walk"}))
        self.assertEqual((422, {**outside, "points": ["start"]}), self.post({"start": paris, "destination": koeln, "mode": "walk"}))
        self.assertEqual([], self.motis_requests)

    def test_a_failing_motis_is_a_failure_and_never_too_far_or_no_route(self):
        body = {"start": point("50.7317,7.0969"), "destination": point("50.9413,6.9583"), "mode": "walk"}
        leg = {"mode": "WALK", "legGeometry": motis_line([[7.0969, 50.7317], [6.9583, 50.9413]])}
        for name, answer in {
            "an error": (500, {"error": "x"}),
            "no list of walks": (200, {"itineraries": []}),
            "no answer object": (200, []),
            "a walk without a length": (200, {"direct": [{"duration": 60, "legs": [leg]}]}),
        }.items():
            with self.subTest(name):
                self.motis_answer = lambda path, params, answer=answer: answer
                self.assertEqual((502, {"error": "routing_unavailable"}), self.post(body))
        # Nothing found and then no answer to the second question: the reason is unknown.
        self.motis_answer = lambda path, params: (500, {}) if "pedestrianSpeed" in params else (200, NOTHING_FOUND)
        self.assertEqual((502, {"error": "routing_unavailable"}), self.post(body))

    def test_without_motis_the_bicycle_and_the_car_still_have_their_routes(self):
        self.manifest["car"] = {"bounds": [5.8, 47.2, 15.1, 55.1]}
        self.upstreams["transit"].shutdown()
        self.upstreams["transit"].server_close()
        body = {"start": point("50.9413,6.9583"), "destination": point("50.9364,6.9469")}
        self.assertEqual((502, {"error": "routing_unavailable"}), self.post({**body, "mode": "walk"}))
        route = {"coordinates": [[6.958, 50.943], [6.974, 50.937]], "meters": 2000, "seconds": 600.0, "steps": []}
        self.assertEqual((200, route), self.post(body))
        self.assertEqual((200, route), self.post({**body, "mode": "bicycle"}))
        self.assertEqual((200, route), self.post({**body, "mode": "car"}))


class WalkingOfferTest(WalkingTestCase):
    def status(self):
        with urllib.request.urlopen(self.base + "/status") as response:
            return json.load(response)["release"]

    def test_status_offers_walking_only_where_the_release_can_plan_it(self):
        self.assertIs(True, self.status()["walk"])
        del self.manifest["transitRouter"]
        self.assertNotIn("walk", self.status())
        self.assertEqual((502, {"error": "routing_unavailable"}), self.walk("koeln_dom_neumarkt"))
        self.assertEqual([], self.motis_requests)

    def test_one_sender_can_plan_ten_times_at_once_with_all_three_routes(self):
        self.manifest["car"] = {"bounds": [5.8, 47.2, 15.1, 55.1]}
        self.recordings = {"heidelberg": recorded("walk_heidelberg_schloss")}
        params = self.recordings["heidelberg"]["request"]["params"]
        body = {"start": point(params["fromPlace"]), "destination": point(params["toPlace"])}
        answers = [self.post({**body, "mode": mode}, sender="203.0.113.7")[0] for _ in range(10) for mode in ("bicycle", "car", "walk")]
        self.assertEqual([200] * 30, answers)


class WalkStepsTest(unittest.TestCase):
    """Small ways drawn on a grid: x metres east and y metres north of Köln."""

    def step(self, *points, street="", direction="CONTINUE"):
        line = [[6.95 + x / 70_100, 50.94 + y / 111_195] for x, y in points]
        meters = sum(((bx - ax) ** 2 + (by - ay) ** 2) ** 0.5 for (ax, ay), (bx, by) in itertools.pairwise(points))
        return {"relativeDirection": direction, "distance": meters, "streetName": street, "polyline": motis_line(line)}

    def test_changing_to_the_other_pavement_is_no_step(self):
        steps = motis.walk_steps(
            [self.step((0, 0), (0, 100)), self.step((0, 100), (12, 100)), self.step((12, 100), (12, 200)), self.step((12, 200), (12, 260))]
        )
        self.assertEqual([("DEPART", None, None)], shown(steps))
        self.assertAlmostEqual(272, steps[0]["meters"])

    def test_a_turn_through_a_jog_is_announced_where_the_way_bends_more(self):
        jog = [self.step((0, 0), (0, 100), street="A"), self.step((0, 100), (10, 104)), self.step((10, 104), (100, 104), street="B")]
        steps = motis.walk_steps(jog)
        self.assertEqual([("DEPART", "A", None), ("RIGHT", "B", None)], shown(steps))
        self.assertAlmostEqual(100, steps[0]["meters"])

    def test_stairs_at_the_very_start_and_end_stay(self):
        steps = motis.walk_steps(
            [
                self.step((0, 0), (0, 2)),
                self.step((0, 2), (0, 5), direction="STAIRS"),
                self.step((0, 5), (0, 80), street="A"),
                self.step((0, 80), (4, 80), direction="STAIRS"),
                self.step((4, 80), (5, 80)),
            ]
        )
        self.assertEqual(
            [("DEPART", None, None), ("CONTINUE", None, "stairs"), ("CONTINUE", "A", None), ("RIGHT", None, "stairs")], shown(steps)
        )

    def test_nothing_readable_gives_no_steps(self):
        self.assertEqual([[], [], []], [motis.walk_steps(value) for value in (None, [None, {}], [{"distance": 5.0, "polyline": None}])])


if __name__ == "__main__":
    unittest.main()
