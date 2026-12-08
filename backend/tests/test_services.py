"""Each own service's adapter against a small HTTP stand-in: an answer, or Unavailable, never anything in between."""

import json
import socket
import sys
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import services
import temporary
from motis import MotisRouter
from release import Release
from transit import NotPlannable, Place, Query, Unavailable


def closed_port():
    """A port nothing listens on: the service is down."""
    with socket.socket() as probe:
        probe.bind(("127.0.0.1", 0))
        return f"http://127.0.0.1:{probe.getsockname()[1]}"


class ServiceTestCase(unittest.TestCase):
    def setUp(self):
        self.answer, self.asked = (200, {}), []
        test = self

        class Service(BaseHTTPRequestHandler):
            def log_message(self, *_):
                pass

            def do_GET(self):
                test.asked.append(self.path)
                self.reply()

            def do_POST(self):
                test.asked.append(("POST", self.path, json.loads(self.rfile.read(int(self.headers["Content-Length"])))))
                self.reply()

            def reply(self):
                status, body = test.answer
                body = body if isinstance(body, bytes) else json.dumps(body).encode()
                self.send_response(status)
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

        self.service = ThreadingHTTPServer(("127.0.0.1", 0), Service)
        threading.Thread(target=self.service.serve_forever, kwargs={"poll_interval": 0.02}, daemon=True).start()
        self.url = f"http://127.0.0.1:{self.service.server_port}"

    def tearDown(self):
        self.service.shutdown()
        self.service.server_close()


class PhotonTest(ServiceTestCase):
    def test_features_or_unavailable(self):
        self.answer = (200, {"features": [{"properties": {"name": "Dom"}}]})
        self.assertEqual([{"properties": {"name": "Dom"}}], services.Photon(self.url).features({"q": "Dom", "layer": ["city", "district"]}))
        self.assertEqual(["/api?q=Dom&layer=city&layer=district"], self.asked)
        for answer in ((500, {"message": "x"}), (200, b"not json"), (200, [1])):
            with self.subTest(answer=answer), self.assertRaises(Unavailable):
                self.answer = answer
                services.Photon(self.url).features({"q": "Dom"})
        with self.assertRaises(Unavailable):
            services.Photon(closed_port()).features({"q": "Dom"})


class GraphHopperTest(ServiceTestCase):
    release = Release({"bicycle": {"bounds": [5.8, 47.2, 15.1, 55.1]}, "planningAreas": {"bicycle": "Deutschland"}})
    start, destination = {"lat": 50.94, "lon": 6.96}, {"lat": 50.73, "lon": 7.1}

    def test_a_route_in_the_apps_shape_with_the_profile_of_its_kind(self):
        self.answer = (
            200,
            {
                "paths": [
                    {
                        "distance": 30000,
                        "time": 6000000,
                        "points": {"coordinates": [[6.96, 50.94], [7.1, 50.73]]},
                        "instructions": [{"sign": 0, "interval": [0, 1], "distance": 30000, "street_name": "Rheinufer"}],
                    }
                ]
            },
        )
        route = services.GraphHopper(self.url, "bicycle").route(self.release, self.start, self.destination)
        self.assertEqual(
            {
                "coordinates": [[6.96, 50.94], [7.1, 50.73]],
                "meters": 30000,
                "seconds": 6000.0,
                "steps": [{"turn": "DEPART", "street": "Rheinufer", "at": [6.96, 50.94], "meters": 30000}],
            },
            route,
        )
        services.GraphHopper(self.url, "car").route(self.release, self.start, self.destination)
        self.assertEqual(
            ["profile=bike", "profile=car"], [part for path in self.asked for part in path.split("&") if part.startswith("profile=")]
        )

    def test_a_route_graphhopper_cannot_find_is_not_plannable_anything_else_unavailable(self):
        self.answer = (
            400,
            {"message": "x", "hints": [{"details": "com.graphhopper.util.exceptions.PointOutOfBoundsException", "point_index": 1}]},
        )
        with self.assertRaises(NotPlannable) as reason:
            services.GraphHopper(self.url, "bicycle").route(self.release, self.start, self.destination)
        self.assertEqual({"error": "outside_area", "points": ["destination"], "area": "Deutschland"}, reason.exception.body)
        for answer in (
            (500, {"message": "x"}),
            (400, b"<html>"),
            (200, {"paths": [{"distance": 1}]}),
            (200, {"paths": [{"distance": 5, "time": 1, "points": {"coordinates": [[6.9, 95.0], [6.9, 50.0]]}}]}),
        ):
            with self.subTest(answer=answer), self.assertRaises(Unavailable):
                self.answer = answer
                services.GraphHopper(self.url, "bicycle").route(self.release, self.start, self.destination)
        with self.assertRaises(Unavailable):
            services.GraphHopper(closed_port(), "car").route(self.release, self.start, self.destination)

    def test_a_route_around_areas_is_planned_without_contraction_hierarchies_with_those_areas_blocked(self):
        self.answer = (200, {"paths": [{"distance": 5, "time": 1000, "points": {"coordinates": [[6.96, 50.94], [7.1, 50.73]]}}]})
        square = [[7.0, 50.8], [7.001, 50.8], [7.001, 50.801], [7.0, 50.801], [7.0, 50.8]]
        route = services.GraphHopper(self.url, "car").route(
            self.release, self.start, self.destination, avoid=[(square, "motorway"), (square, None)]
        )
        self.assertEqual([[6.96, 50.94], [7.1, 50.73]], route["coordinates"])
        [(method, path, body)] = self.asked
        self.assertEqual(("POST", "/route"), (method, path))
        self.assertEqual([[6.96, 50.94], [7.1, 50.73]], body["points"])
        self.assertEqual(
            ("car", True, ["road_class"], False), (body["profile"], body["ch.disable"], body["details"], body["points_encoded"])
        )
        model = body["custom_model"]
        self.assertEqual([square, square], [feature["geometry"]["coordinates"][0] for feature in model["areas"]["features"]])
        # The motorway area blocks only the motorway, not a bridge crossing it; one of unknown class every road.
        self.assertEqual(
            [{"if": "(in_closed0) && road_class == MOTORWAY", "multiply_by": "0"}, {"if": "(in_closed1)", "multiply_by": "0"}],
            model["priority"],
        )


class RealtimeTest(ServiceTestCase):
    def test_freshness_is_kept_a_few_seconds_and_a_silent_service_is_not_fresh(self):
        now = [100.0]
        realtime = services.Realtime(self.url, keep=10, clock=lambda: now[0])
        self.answer = (200, {"fresh": True})
        self.assertTrue(realtime.fresh())
        self.answer = (200, {"fresh": False})
        now[0] += 9
        self.assertTrue(realtime.fresh())
        self.assertEqual(1, len(self.asked))
        now[0] += 1
        self.assertFalse(realtime.fresh())
        self.assertFalse(services.Realtime(closed_port()).fresh())
        self.answer = (200, b"nonsense")
        self.assertFalse(services.Realtime(self.url).fresh())


class TilesTest(ServiceTestCase):
    def test_a_missing_tile_is_empty_a_failing_one_502_and_a_silent_service_unavailable(self):
        self.answer = (200, b"\x1a\x05water")
        self.assertEqual((200, b"\x1a\x05water", None), services.Tiles(self.url + "/world").tile(14, 8508, 5489, gzip=False))
        self.assertEqual(["/world/14/8508/5489"], self.asked)
        self.answer = (404, b"")
        self.assertEqual((204, b"", None), services.Tiles(self.url).tile(1, 0, 0, gzip=False))
        self.answer = (500, b"")
        self.assertEqual((502, b"", None), services.Tiles(self.url).tile(1, 0, 0, gzip=False))
        with self.assertRaises(Unavailable):
            services.Tiles(closed_port()).tile(1, 0, 0, gzip=False)


class MotisRouterTest(ServiceTestCase):
    def test_an_answer_motis_does_not_give_is_unavailable(self):
        query = Query(Place({"lat": 50.73, "lon": 7.1}), Place({"lat": 50.94, "lon": 6.96}), "2026-12-02", "08:00")
        for answer in ((500, {"error": "x"}), (200, b"<html>"), (200, {"itineraries": [{"legs": [{"mode": "TELEPORT"}]}]})):
            with self.subTest(answer=answer), self.assertRaises(Unavailable):
                self.answer = answer
                MotisRouter(self.url).plan(query, "planned")
        with self.assertRaises(Unavailable):
            MotisRouter(closed_port()).plan(query, "planned")
        with self.assertRaises(Unavailable):
            MotisRouter(closed_port()).trip("nv:1", "a", "b")


class ServicesTest(unittest.TestCase):
    def test_each_service_at_its_own_address(self):
        bundle = services.Services.of(
            {
                "SEARCH_URL": "http://s",
                "BICYCLE_URL": "http://b",
                "CAR_URL": "http://c",
                "MOTIS_URL": "http://m",
                "REALTIME_URL": "http://r",
                "TILES_URL": "http://t/world",
            }
        )
        self.assertEqual(
            ("http://s", "http://b", "bicycle", "http://c", "car", "http://m", "http://r", "http://t/world"),
            (
                bundle.search.url,
                bundle.bicycle.url,
                bundle.bicycle.kind,
                bundle.car.url,
                bundle.car.kind,
                bundle.transit.url,
                bundle.realtime.url,
                bundle.tiles.url,
            ),
        )
        self.assertEqual("http://transit:8080", services.Services.of({}).transit.url)


class JamsOnRouteTest(unittest.TestCase):
    """A jam counts for a car route only when the route drives through it in its direction."""

    # The A5 northbound from south of Freiburg-Nord past Teningen, and a jam on it between the two junctions.
    NORTHBOUND = [[7.8150, 48.0500], [7.81265, 48.0614], [7.8000, 48.0900], [7.7877, 48.1152], [7.7700, 48.1400]]
    JAM = {
        "delay": 600,
        "length": 2000,
        "kind": "queuingTraffic",
        "road": "A5",
        "points": [[7.81265, 48.0614], [7.7877, 48.1152]],
        "offsets": [0, 300],
    }

    def test_the_jam_lies_where_the_route_meets_it_and_ends_its_queue_length_before_the_head(self):
        [jam] = services.jams_on_route(self.NORTHBOUND, [self.JAM])
        head = 1280 + 6263 - 300
        self.assertAlmostEqual(head, jam["to"], delta=40)
        self.assertAlmostEqual(head - 2000, jam["from"], delta=40)
        self.assertEqual({"delay": 600, "road": "A5", "kind": "queuingTraffic"}, {key: jam[key] for key in ("delay", "road", "kind")})

    def test_the_opposite_carriageway_a_crossing_road_and_a_route_starting_inside_the_jam_do_not_meet_it(self):
        southbound = list(reversed(self.NORTHBOUND))
        # Crosses the motorway once near Freiburg-Nord, heading east.
        crossing = [[7.7900, 48.0620], [7.8126, 48.0614], [7.8400, 48.0600]]
        starting_inside = self.NORTHBOUND[2:]
        for route in (southbound, crossing, starting_inside):
            self.assertEqual([], services.jams_on_route(route, [self.JAM]))

    def test_only_motorway_stretches_of_the_route_meet_a_jam(self):
        """A road alongside the motorway passes the same junctions; GraphHopper says it is no motorway."""
        self.assertEqual([], services.jams_on_route(self.NORTHBOUND, [self.JAM], motorway=[False, False, False, False]))
        self.assertEqual(1, len(services.jams_on_route(self.NORTHBOUND, [self.JAM], motorway=[False, True, True, False])))
        self.assertEqual(
            [None, [False, True, True, False]],
            [
                services.motorway_stretches(services.road_classes({}, 4)),
                services.motorway_stretches(
                    services.road_classes({"road_class": [[0, 1, "primary"], [1, 3, "motorway"], [3, 9, "motorway_link"], "x"]}, 4)
                ),
            ],
        )

    def test_a_route_that_meets_both_ends_without_following_the_road_between_does_not_meet_it(self):
        # Touches Freiburg-Nord, swings 15 km west and comes back to Teningen.
        detour = [[7.81265, 48.0614], [7.6000, 48.0700], [7.6000, 48.1100], [7.7877, 48.1152], [7.7700, 48.1400]]
        self.assertEqual([], services.jams_on_route(detour, [self.JAM]))

    def test_a_jam_without_queue_length_spans_from_its_tail_to_its_head_and_broken_jams_are_left_out(self):
        whole = {**self.JAM, "length": None, "offsets": [500, 0]}
        broken = [{"points": "x"}, {**self.JAM, "offsets": [7000, 0]}, {**self.JAM, "points": [[float("inf"), 48.0]]}, {}]
        [jam] = services.jams_on_route(self.NORTHBOUND, [*broken, whole])
        self.assertAlmostEqual(1280 + 500, jam["from"], delta=40)
        self.assertAlmostEqual(1280 + 6263, jam["to"], delta=40)


class IncidentsOnRouteTest(unittest.TestCase):
    """A closure counts for a car route only when the route drives through it in its direction, like a jam; its area then
    covers only the closed carriageway."""

    CLOSURE = {
        "id": "LMS-NW/1",
        "road": "A5",
        "kind": "roadClosed",
        "text": "A5 Basel Richtung Karlsruhe, gesperrt",
        "points": [[7.81265, 48.0614], [7.7877, 48.1152]],
        "offsets": [100, 200],
    }

    def test_a_closure_lies_between_its_points_less_its_offsets_and_only_in_its_direction(self):
        cells = services.jam_cells([self.CLOSURE])
        [closure] = services.incidents_on_route(JamsOnRouteTest.NORTHBOUND, [self.CLOSURE], cells, None)
        self.assertAlmostEqual(1280 + 100, closure["from"], delta=40)
        self.assertAlmostEqual(1280 + 6263 - 200, closure["to"], delta=40)
        self.assertEqual(("LMS-NW/1", "A5", "roadClosed"), (closure["id"], closure["road"], closure["kind"]))
        self.assertEqual("A5 Basel Richtung Karlsruhe, gesperrt", closure["text"])
        southbound = list(reversed(JamsOnRouteTest.NORTHBOUND))
        self.assertEqual([], services.incidents_on_route(southbound, [self.CLOSURE], cells, None))

    def test_a_closure_off_the_motorway_counts_on_any_road_and_one_on_it_only_on_the_motorway(self):
        country_road = {**self.CLOSURE, "road": "L70"}
        cells = services.jam_cells([country_road])
        no_motorway = [False, False, False, False]
        self.assertEqual(
            ["L70"],
            [found["road"] for found in services.incidents_on_route(JamsOnRouteTest.NORTHBOUND, [country_road], cells, no_motorway)],
        )
        cells = services.jam_cells([self.CLOSURE])
        self.assertEqual([], services.incidents_on_route(JamsOnRouteTest.NORTHBOUND, [self.CLOSURE], cells, no_motorway))

    def test_the_areas_cover_the_closed_stretch_of_the_route_without_its_ends_and_stay_narrow(self):
        route = [[7.0, 50.0], [7.001, 50.0], [7.002, 50.0], [7.003, 50.0], [7.004, 50.0], [7.005, 50.0]]
        # About 71 m per stretch; the closure runs from the middle of the first to the middle of the last stretch.
        classes = ["primary", "motorway", "motorway", "motorway_link", "motorway"]
        found = services.closure_areas(route, [{"from": 35, "to": 322}], classes)
        # Each area blocks only the class of its stretch.
        self.assertEqual(["motorway", "motorway", "motorway_link"], [road_class for _, road_class in found])
        areas = [area for area, _ in found]
        # The margins leave the first and the last stretch out.
        starts = [[(area[0][0] + area[3][0]) / 2, (area[0][1] + area[3][1]) / 2] for area in areas]
        for start, expected in zip(starts, route[1:4], strict=True):
            self.assertAlmostEqual(0, services.metres(start, expected), delta=0.01)
        for area in areas:
            self.assertEqual(area[0], area[-1])
            self.assertAlmostEqual(2 * services.CLOSED_HALF_WIDTH, services.metres(area[0], area[3]), delta=0.01)
        # A closure shorter than both margins keeps its middle.
        self.assertEqual(1, len(services.closure_areas(route, [{"from": 80, "to": 120}])))


class TrafficTest(unittest.TestCase):
    def test_jams_are_known_only_from_a_fresh_readable_file(self):
        path = temporary.folder(self) / "traffic.json"
        now = [1000.0]
        traffic = services.Traffic(str(path), clock=lambda: now[0])
        route = {"coordinates": JamsOnRouteTest.NORTHBOUND}
        self.assertIsNone(traffic.on(route))
        path.write_text(json.dumps({"fetched": 990, "jams": [JamsOnRouteTest.JAM]}))
        self.assertEqual(600, traffic.on(route)["delay"])
        now[0] = 990 + 301
        self.assertIsNone(traffic.on(route))
        path.write_text("{")
        self.assertIsNone(traffic.on(route))

    def test_incidents_are_known_only_from_a_fresh_file_with_both_lists(self):
        path = temporary.folder(self) / "nrw.json"
        incidents = services.Incidents(str(path), clock=lambda: 1000.0)
        route = {"coordinates": JamsOnRouteTest.NORTHBOUND}
        self.assertIsNone(incidents.on(route))
        path.write_text(json.dumps({"fetched": 990, "closures": [IncidentsOnRouteTest.CLOSURE]}))
        self.assertIsNone(incidents.on(route))
        path.write_text(json.dumps({"fetched": 990, "closures": [IncidentsOnRouteTest.CLOSURE], "notices": []}))
        found = incidents.on(route)
        self.assertEqual((["LMS-NW/1"], []), ([closure["id"] for closure in found["closures"]], found["notices"]))
        path.write_text(json.dumps({"fetched": 600, "closures": [], "notices": []}))
        self.assertIsNone(incidents.on(route))


if __name__ == "__main__":
    unittest.main()
