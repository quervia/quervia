"""Bicycle routes say how much of them runs on ways for bicycles and what kind of way an unnamed step leads onto, read from
GraphHopper answers recorded on the production release on 8.12.2026 (bicycle graph with road_class and car_access details)."""

import copy
import itertools
import json
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import services
from test_planning import GatewayTestCase

FIXTURES = Path(__file__).resolve().parent / "fixtures" / "graphhopper"
ROUTES = ["koeln_city", "bonn_city", "eifel_country", "koeln_bonn_mixed", "berlin_city", "muensterland_country", "hamburg_city"]


def recorded(name):
    return json.loads((FIXTURES / f"bicycle_{name}.json").read_text())


def point(text):
    lat, lon = map(float, text.split(","))
    return {"lat": lat, "lon": lon}


class BicycleWaysTest(GatewayTestCase):
    def setUp(self):
        super().setUp()
        self.manifest = {"bicycle": {"bounds": [5.8, 47.2, 15.1, 55.1]}, "planningAreas": {"bicycle": "Deutschland"}}

    def route(self, name, answer=None):
        recording = recorded(name)
        self.bicycle_answer = answer or recording["body"]
        (_, start), (_, destination) = recording["request"]["params"][:2]
        status, route = self.post({"start": point(start), "destination": point(destination)})
        self.assertEqual(200, status)
        return route

    def test_a_route_with_details_splits_into_ways_for_bicycles_and_roads(self):
        route = self.route("bonn_city")
        # Along the Rhine on the cycleway, otherwise streets of Bonn's centre.
        self.assertEqual((1359.0, 1581.247), (route["bikeMeters"], route["roadMeters"]))
        self.assertAlmostEqual(route["meters"], route["bikeMeters"] + route["roadMeters"], places=6)
        self.assertEqual(["road_class", "car_access"], self.bicycle_requests[0]["details"])

    def test_a_step_onto_an_unnamed_cycleway_names_the_kind_of_way(self):
        steps = self.route("bonn_city")["steps"]
        self.assertEqual(
            [("SLIGHT_RIGHT", None, "cycleway", 20), ("RIGHT", None, "cycleway", 11), ("RIGHT", None, "cycleway", 1328)],
            [(s["turn"], s["street"], s["way"], round(s["meters"])) for s in steps if "way" in s],
        )
        self.assertTrue(all("way" not in s for s in steps if s["street"]))

    def test_tracks_open_to_cars_and_one_way_streets_count_as_roads(self):
        eifel = self.route("eifel_country")
        # 2.2 km on tracks cars may use and 140 m of path: only the path is a way for bicycles.
        self.assertEqual(140.0, eifel["bikeMeters"])
        self.assertIn(("RIGHT", "track"), [(s["turn"], s.get("way")) for s in eifel["steps"]])
        # Hamburg: 843 m of residential streets closed to cars in the direction ridden still carry cars.
        self.assertEqual(652.0, self.route("hamburg_city")["bikeMeters"])

    def test_every_recorded_route_adds_up_to_its_length(self):
        shares = {}
        for name in ROUTES:
            route = self.route(name)
            self.assertAlmostEqual(route["meters"], route["bikeMeters"] + route["roadMeters"], places=6, msg=name)
            shares[name] = round(route["bikeMeters"] / route["meters"], 2)
        # Along the Rhine and in the Münsterland mostly on ways for bicycles, in the Eifel and in cities mostly on roads.
        self.assertEqual(
            {
                "koeln_city": 0.12,
                "bonn_city": 0.46,
                "eifel_country": 0.01,
                "koeln_bonn_mixed": 0.75,
                "berlin_city": 0.13,
                "muensterland_country": 0.89,
                "hamburg_city": 0.19,
            },
            shares,
        )

    def test_a_route_without_details_has_no_split_and_no_kinds_of_way(self):
        answer = copy.deepcopy(recorded("bonn_city")["body"])
        del answer["paths"][0]["details"]
        route = self.route("bonn_city", answer)
        self.assertNotIn("bikeMeters", route)
        self.assertNotIn("roadMeters", route)
        self.assertTrue(all("way" not in step for step in route["steps"]))
        self.assertEqual(13, len(route["steps"]))

    def test_with_more_than_a_fifth_unknown_the_split_is_left_out(self):
        answer = copy.deepcopy(recorded("koeln_bonn_mixed")["body"])
        path = answer["paths"][0]
        last = len(path["points"]["coordinates"]) - 1
        cut = int(last * 0.6)
        path["details"]["car_access"] = [entry for entry in path["details"]["car_access"] if entry[1] <= cut]
        route = self.route("koeln_bonn_mixed", answer)
        self.assertNotIn("bikeMeters", route)
        # The kinds of way still come from the road classes.
        self.assertTrue(any(step.get("way") == "cycleway" for step in route["steps"]))

    def test_unknown_stretches_count_as_road(self):
        answer = copy.deepcopy(recorded("bonn_city")["body"])
        path = answer["paths"][0]
        # Without car_access for points 15 to 20 (cycleway, then a residential street), less than a fifth of the route.
        path["details"]["car_access"].remove([15, 20, False])
        points = [p[:2] for p in path["points"]["coordinates"]]
        cycleway = sum(services.metres(a, b) for a, b in itertools.pairwise(points[15:20]))
        route = self.route("bonn_city", answer)
        self.assertGreater(cycleway, 10)
        self.assertAlmostEqual(1359.0 - cycleway, route["bikeMeters"], delta=1)
        self.assertAlmostEqual(route["meters"], route["bikeMeters"] + route["roadMeters"], places=6)

    def test_a_route_on_a_graph_with_heights_says_how_far_it_climbs_and_descends(self):
        self.manifest["bicycle"]["elevation"] = {"tiles": 99}
        answer = copy.deepcopy(recorded("bonn_city")["body"])
        answer["paths"][0] |= {"ascend": 47.6, "descend": 12.2}
        route = self.route("bonn_city", answer)
        self.assertEqual((48, 12), (route["upMeters"], route["downMeters"]))

    def test_a_graph_without_heights_says_nothing_of_climbs_though_graphhopper_says_0_m(self):
        route = self.route("bonn_city")
        self.assertEqual(0.0, recorded("bonn_city")["body"]["paths"][0]["ascend"])
        self.assertNotIn("upMeters", route)
        self.assertNotIn("downMeters", route)

    def test_a_climb_graphhopper_does_not_give_is_left_out(self):
        self.manifest["bicycle"]["elevation"] = {"tiles": 99}
        answer = copy.deepcopy(recorded("bonn_city")["body"])
        del answer["paths"][0]["descend"]
        self.assertNotIn("upMeters", self.route("bonn_city", answer))

    def test_car_routes_ask_only_for_what_places_jams_and_closures(self):
        self.manifest = {
            **self.manifest,
            "car": {"bounds": [5.8, 47.2, 15.1, 55.1]},
            "planningAreas": {"bicycle": "Deutschland", "car": "Deutschland"},
        }
        self.bicycle_answer = recorded("bonn_city")["body"]
        self.post({"start": {"lat": 50.7317, "lon": 7.0969}, "destination": {"lat": 50.7198, "lon": 7.122}, "mode": "car"})
        self.assertEqual(["road_class", "road_class_link", "edge_id"], self.bicycle_requests[-1]["details"])


class WayKindTest(unittest.TestCase):
    def test_road_classes_become_the_kinds_the_app_names(self):
        self.assertEqual(
            ["cycleway", "path", "path", "path", "track", "service", "road", "road", None],
            [services.way_kind(c) for c in ["cycleway", "path", "footway", "steps", "track", "service", "residential", "primary", None]],
        )


if __name__ == "__main__":
    unittest.main()
