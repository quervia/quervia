"""Each own service's adapter against a small HTTP stand-in: an answer, or Unavailable, never anything in between."""

import itertools
import json
import math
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
            self.release,
            self.start,
            self.destination,
            avoid=[
                services.Closed(square, "motorway", link=False),
                services.Closed(square),
                services.Closed(square, "motorway", link=True),
            ],
        )
        self.assertEqual([[6.96, 50.94], [7.1, 50.73]], route["coordinates"])
        [(method, path, body)] = self.asked
        self.assertEqual(("POST", "/route"), (method, path))
        self.assertEqual([[6.96, 50.94], [7.1, 50.73]], body["points"])
        self.assertEqual(
            ("car", True, ["road_class", "road_class_link", "edge_id"], False),
            (body["profile"], body["ch.disable"], body["details"], body["points_encoded"]),
        )
        model = body["custom_model"]
        self.assertEqual([square] * 3, [feature["geometry"]["coordinates"][0] for feature in model["areas"]["features"]])
        # The motorway's spot blocks neither a bridge crossing it nor its slip road, the slip road's not the motorway; one of
        # unknown kind blocks every road.
        self.assertEqual(
            [
                {"if": "(in_closed0) && road_class == MOTORWAY && !road_class_link", "multiply_by": "0"},
                {"if": "(in_closed1)", "multiply_by": "0"},
                {"if": "(in_closed2) && road_class == MOTORWAY && road_class_link", "multiply_by": "0"},
            ],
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
    """A closure placed by location codes counts for a car route like a jam."""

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
        [closure] = services.incidents_on_route(JamsOnRouteTest.NORTHBOUND, [self.CLOSURE], cells, services.Roads())
        self.assertAlmostEqual(1280 + 100, closure["from"], delta=40)
        self.assertAlmostEqual(1280 + 6263 - 200, closure["to"], delta=40)
        self.assertEqual(("LMS-NW/1", "A5", "roadClosed"), (closure["id"], closure["road"], closure["kind"]))
        self.assertEqual("A5 Basel Richtung Karlsruhe, gesperrt", closure["text"])
        southbound = list(reversed(JamsOnRouteTest.NORTHBOUND))
        self.assertEqual([], services.incidents_on_route(southbound, [self.CLOSURE], cells, services.Roads()))

    def test_a_closure_off_the_motorway_counts_on_any_road_and_one_on_it_only_on_the_motorway(self):
        country_road = {**self.CLOSURE, "road": "L70"}
        cells = services.jam_cells([country_road])
        no_motorway = services.Roads(["primary"] * 4)
        self.assertEqual(
            ["L70"],
            [found["road"] for found in services.incidents_on_route(JamsOnRouteTest.NORTHBOUND, [country_road], cells, no_motorway)],
        )
        cells = services.jam_cells([self.CLOSURE])
        self.assertEqual([], services.incidents_on_route(JamsOnRouteTest.NORTHBOUND, [self.CLOSURE], cells, no_motorway))

    def test_the_blocked_spots_of_a_closure_without_a_line_keep_off_its_ends(self):
        # Edges of about 71 m; the closure runs from the middle of the first to the middle of the last.
        route = [[7.0 + index / 1000, 50.0] for index in range(6)]
        closure = {**self.CLOSURE, "road": "L70", "points": [[7.0005, 50.0], [7.0045, 50.0]], "offsets": [0, 0]}
        roads = services.Roads(edges=[1, 2, 3, 4, 5])
        found = services.incidents_on_route(route, [closure], services.jam_cells([closure]), roads)
        first, *_, last = [lon for lon, _ in centres(services.closure_areas(route, found, roads))]
        self.assertGreater(services.metres([7.0005, 50.0], [first, 50.0]), services.CLOSED_MARGIN)
        self.assertGreater(services.metres([last, 50.0], [7.0045, 50.0]), services.CLOSED_MARGIN)

    def test_a_closure_placed_by_codes_counts_against_its_order_only_when_both_directions_are_closed(self):
        southbound = list(reversed(JamsOnRouteTest.NORTHBOUND))
        length = sum(services.metres(a, b) for a, b in itertools.pairwise(southbound))
        for both in (False, True):
            closure = {**self.CLOSURE, "placed": "codes", "both": both}
            cells = services.jam_cells([closure])
            north = services.incidents_on_route(JamsOnRouteTest.NORTHBOUND, [closure], cells, services.Roads())
            self.assertEqual(1, len(north))
            south = services.incidents_on_route(southbound, [closure], cells, services.Roads())
            self.assertEqual(both, bool(south))
        # The same stretch of road, its offsets on their own ends.
        self.assertAlmostEqual(length - north[0]["to"], south[0]["from"], delta=2)
        self.assertAlmostEqual(length - north[0]["from"], south[0]["to"], delta=2)

    def test_a_closure_known_by_its_ends_counts_only_when_the_route_passes_both_closely_on_a_direct_way(self):
        """The ends alone do not show the way between them, so a winding road counts and a way round the block does not."""
        closure = {**self.CLOSURE, "placed": "ends", "road": None, "points": [at(0, 0), at(0, 400)], "offsets": [0, 0]}
        winding = [at(0, -300), at(0, 0), at(90, 200), at(0, 400), at(0, 700)]
        round_the_block = [at(0, -300), at(0, 0), at(400, 0), at(400, 400), at(0, 400), at(0, 700)]
        beside = [at(100, -300), at(100, 700)]
        for name, route, both, counts in (
            ("along", winding, False, True),
            ("against", winding[::-1], False, False),
            ("against, both closed", winding[::-1], True, True),
            ("round the block", round_the_block, True, False),
            ("beside", beside, True, False),
        ):
            with self.subTest(name):
                closures = [{**closure, "both": both}]
                found = services.incidents_on_route(route, closures, services.jam_cells(closures), services.Roads())
                self.assertEqual(counts, bool(found))


def at(x, y):
    """[lon, lat] of a place this many metres east and north of a point in Germany."""
    return [8.0 + x / (111195 * math.cos(math.radians(51.0))), 51.0 + y / 111195]


def centres(spots):
    return [[sum(corner[i] for corner in spot.area[:4]) / 4 for i in (0, 1)] for spot in spots]


class DrawnClosureTest(unittest.TestCase):
    """A closure whose line is drawn counts only when the route drives on the closed road in a closed direction, and then only
    that road is blocked. Roads are lists of edges, from junction to junction, in metres."""

    # A motorway northwards with an exit that runs beside it for its first 150 m; the bridge at 1500 m leads over it.
    MOTORWAY = (("motorway", False, [(0, 0), (0, 1000)]), ("motorway", False, [(0, 1000), (0, 3000)]))
    EXIT = ((0, 1000), (6, 1080), (14, 1150), (40, 1250), (90, 1330), (150, 1360))
    EXITING = (MOTORWAY[0], ("motorway", True, EXIT), ("secondary", False, [(150, 1360), (900, 1360)]))
    # A street northwards with side streets every 100 m.
    STREET = tuple(("residential", False, [(0, y), (0, y + 100)]) for y in range(0, 1000, 100))

    def drive(self, edges, line, **traits):
        """The closures found on the route over these edges, and the spots blocked for them."""
        coordinates, classes, links, numbers = [at(*edges[0][2][0])], [], [], []
        for number, (road_class, link, places) in enumerate(edges):
            coordinates += [at(*place) for place in places[1:]]
            count = len(places) - 1
            classes, links, numbers = classes + [road_class] * count, links + [link] * count, numbers + [number] * count
        roads = services.Roads(classes, links, numbers)
        closure = {"id": "1", "road": None, "kind": "roadClosed", "text": "gesperrt", "offsets": [0, 0], "placed": "ends"}
        drawn = [at(*place) for place in line]
        closures = [{**closure, "points": [drawn[0], drawn[-1]], "line": drawn, **traits}]
        found = services.incidents_on_route(coordinates, closures, services.jam_cells(closures), roads)
        return found, services.closure_areas(coordinates, found, roads)

    def assert_counts(self, counts, edges, line, **traits):
        self.assertEqual(counts, bool(self.drive(edges, line, **traits)[0]))

    def test_a_closed_exit_counts_only_for_a_route_that_takes_it(self):
        for traits in ({"slip": True}, {}):
            with self.subTest(traits=traits):
                self.assert_counts(False, self.MOTORWAY, self.EXIT, **traits)
                found, spots = self.drive(self.EXITING, self.EXIT, **traits)
                self.assertEqual(1, len(found))
                self.assertEqual([("motorway", True)], [(spot.road_class, spot.link) for spot in spots])
        # Named the main carriageway by mistake, as one was on 25.12.2026.
        self.assert_counts(True, self.EXITING, self.EXIT, slip=False)

    def test_a_closed_motorway_counts_beyond_an_exit_only_for_a_route_that_stays_on_it(self):
        closed = [(0, 1000), (0, 2500)]
        for traits in ({"slip": False}, {}):
            with self.subTest(traits=traits):
                self.assert_counts(True, self.MOTORWAY, closed, **traits)
                self.assert_counts(False, self.EXITING, closed, **traits)

    def test_streets_beside_across_and_at_the_end_of_the_route_do_not_count(self):
        for name, line in (
            ("beside, 40 m", [(40, 200), (40, 500)]),
            ("beside, 240 m", [(240, 200), (240, 500)]),
            ("crossing", [(-150, 300), (150, 300)]),
            ("crossing askew, as over or under a bridge", [(-150, 200), (150, 460)]),
            ("a few metres of a crossing one", [(-3, 300), (3, 300)]),
            ("leaving to the side", [(0, 300), (200, 300)]),
            ("forking off", [(0, 300), (30, 400), (70, 500), (120, 600)]),
        ):
            with self.subTest(name):
                self.assert_counts(False, self.STREET, line, both=True)

    def test_only_a_closed_direction_counts(self):
        line = [(0, 200), (0, 500)]
        against = tuple((road_class, link, places[::-1]) for road_class, link, places in self.STREET[::-1])
        self.assert_counts(True, self.STREET, line)
        self.assert_counts(False, against, line)
        self.assert_counts(True, against, line, both=True)
        # The opposite carriageway lies beside the closed one.
        opposite = tuple((road_class, link, [(x - 15, y) for x, y in places]) for road_class, link, places in against)
        self.assert_counts(False, opposite, line)

    def test_a_route_on_part_of_a_closed_street_counts(self):
        line = [(0, 200), (0, 900)]
        joining = (("residential", False, [(-300, 600), (0, 600)]), *self.STREET[6:])
        leaving = (*self.STREET[:4], ("residential", False, [(0, 400), (300, 400)]))
        starting_inside = self.STREET[5:]
        for route in (joining, leaving, starting_inside):
            with self.subTest(route=route):
                self.assert_counts(True, route, line)

    def test_a_short_closure_within_one_long_road_counts(self):
        """The route has no point of its own inside it."""
        road = [("secondary", False, [(0, 0), (0, 4000)])]
        for length in (4, 30, 120):
            with self.subTest(length=length):
                [closure] = self.drive(road, [(0, 2000), (0, 2000 + length)])[0]
                self.assertAlmostEqual(2000, closure["from"], delta=8)
                self.assertAlmostEqual(2000 + length, closure["to"], delta=8)

    def test_a_closure_drawn_beside_its_road_counts(self):
        for aside in (5, 12, 18):
            with self.subTest(aside=aside):
                self.assert_counts(True, self.STREET, [(aside, 200), (aside + 1, 350), (aside, 500)])

    def test_a_closed_roundabout_counts_on_its_closed_part(self):
        ring = [(20 * math.sin(math.radians(a)), 20 - 20 * math.cos(math.radians(a))) for a in range(0, 361, 15)]
        into = ("secondary", False, [(0, -300), (0, 0)])
        # Traffic turns to the right and round anticlockwise: past the east exit (a quarter) to the north one (half).
        first, second, rest = (("secondary", False, ring[a:b]) for a, b in ((0, 7), (6, 13), (12, 25)))
        north = (into, first, second, ("secondary", False, [(0, 40), (0, 400)]))
        east = (into, first, ("secondary", False, [(20, 20), (400, 20)]))
        self.assert_counts(True, north, ring)
        self.assert_counts(True, east, ring)
        self.assert_counts(True, north, second[2])
        self.assert_counts(False, east, second[2])
        self.assert_counts(False, north, rest[2])

    def test_a_closed_bridge_or_tunnel_counts_for_the_route_over_or_through_it_alone(self):
        bridge = [(-60, 1500), (60, 1500)]
        over = (("secondary", False, [(-500, 1500), (500, 1500)]),)
        self.assert_counts(True, over, bridge)
        self.assert_counts(False, self.MOTORWAY, bridge)
        tunnel = [(0, 1400), (0, 1600)]
        self.assert_counts(True, self.MOTORWAY, tunnel)
        self.assert_counts(False, over, tunnel)

    def test_one_small_spot_in_the_middle_of_each_closed_road_is_blocked(self):
        """At its ends a spot would close the side streets too."""
        found, spots = self.drive(self.STREET, [(0, 200), (0, 500)])
        self.assertEqual((200, 500), (round(found[0]["from"], -1), round(found[0]["to"], -1)))
        for centre, y in zip(centres(spots), (250, 350, 450), strict=True):
            self.assertLess(services.metres(centre, at(0, y)), 10)
        for spot in spots:
            self.assertEqual(("residential", False, spot.area[0]), (spot.road_class, spot.link, spot.area[-1]))
            for a, b in itertools.pairwise(spot.area):
                self.assertAlmostEqual(2 * services.CLOSED_HALF_WIDTH, services.metres(a, b), delta=0.05)

    def test_the_spot_on_a_loop_lies_where_graphhopper_looks_for_it(self):
        """GraphHopper asks whether an area touches an edge only when it reaches the box around the edge's two ends."""
        loop = [(60 * math.sin(math.radians(a)) - 60, 60 - 60 * math.cos(math.radians(a))) for a in range(90, 361, 15)]
        ramp = ("motorway", True, loop)
        _, [spot] = self.drive((("motorway", False, [(0, -900), (0, 60)]), ramp, ("primary", False, [(-60, 0), (-900, 0)])), loop)
        west, south, east, north = (*at(-60, 0), *at(0, 60))
        lons, lats = zip(*spot.area, strict=True)
        self.assertTrue(min(lons) <= east and max(lons) >= west and min(lats) <= north and max(lats) >= south)
        distance = min(services.metres(centres([spot])[0], at(*place)) for place in services.stepped(loop, 1.0))
        self.assertLess(distance, 1)

    def test_a_few_metres_inside_a_closure_count_wherever_the_route_has_them(self):
        """Its start and its destination may lie just inside, and a route may use the closed street only from one side street to
        the next: each time the driver meets the barrier."""
        closed = [(0, 200), (0, 400)]
        starting = (("residential", False, [(0, 380), (0, 900)]),)
        ending = (("residential", False, [(0, 0), (0, 220)]),)
        between = (
            ("residential", False, [(-300, 300), (0, 300)]),
            ("residential", False, [(0, 300), (0, 320)]),
            ("residential", False, [(0, 320), (300, 320)]),
        )
        for name, route in (("starting", starting), ("ending", ending), ("between two turns", between)):
            with self.subTest(name):
                [closure] = self.drive(route, closed)[0]
                self.assertAlmostEqual(20, closure["to"] - closure["from"], delta=6)
        # They count together when a junction parts them, whether the graph makes one edge of them or two.
        way = [(-100, 0), (0, 0), (0, 13), (0, 500)]
        for name, nodes in (("one edge", [way[:2], way[1:]]), ("two edges", [way[:2], way[1:3], way[2:]])):
            with self.subTest(name):
                self.assert_counts(True, tuple(("residential", False, places) for places in nodes), [(0, -200), (0, 20)])
        # The road behind the closure stays open where the drawing ends just past the junction.
        self.assertEqual(1, len(self.drive(self.STREET, [(0, 100), (0, 207)])[1]))
        # A way around the closure is none, though the drawing reaches a few metres past the junctions where it leaves and returns.
        around = [(0, 0), (0, 200), (300, 200), (300, 600), (0, 600), (0, 900)]
        self.assert_counts(False, tuple(("residential", False, [a, b]) for a, b in itertools.pairwise(around)), [(0, 190), (0, 610)])
        # A drawing is only this exact: a few metres past the junction where the route turns off are not a drive through.
        turning = (*self.STREET[:2], ("residential", False, [(0, 200), (300, 200)]))
        self.assert_counts(False, turning, [(0, 192), (0, 400)])
        # Nor is a short street beside the mouth of a closed tunnel.
        beside = tuple((road_class, link, [(x + 13, y) for x, y in places]) for road_class, link, places in between)
        self.assert_counts(False, beside, closed)

    def test_a_winding_road_closed_one_way_stays_open_the_other_way(self):
        """The two legs of a bend lie close together and run opposite ways."""
        bend = [(0, 0), (0, 200), (4, 208), (12, 208), (16, 200), (16, 0), (20, -8), (28, -8), (32, 0), (32, 200)]
        for name, nodes in (("one edge", [bend]), ("an edge for each stretch", [[a, b] for a, b in itertools.pairwise(bend)])):
            with self.subTest(name):
                self.assert_counts(True, tuple(("primary", False, places) for places in nodes), bend)
                back = tuple(("primary", False, places[::-1]) for places in nodes[::-1])
                self.assert_counts(False, back, bend)
                self.assert_counts(True, back, bend, both=True)

    def test_a_road_that_leaves_the_closed_one_and_returns_to_it_does_not_count(self):
        """The road graph leaves out a road its map already calls closed, and with it the junctions there: the way around can be
        one edge with the last metres before the closure and the first behind it."""
        around = [(0, 0), (0, 100), (200, 150), (200, 850), (0, 900), (0, 1000)]
        self.assert_counts(False, (("secondary", False, around),), [(0, 0), (0, 1000)])
        # A drawing that strays for a while, as one of a tunnel does, is still the same road.
        self.assert_counts(
            True, (("primary", False, [(0, 0), (0, 2000)]),), [(0, 0), (0, 900), (32, 950), (32, 1100), (0, 1150), (0, 2000)]
        )
        self.assert_counts(True, self.STREET, [(0, 200), (0, 330), (24, 350), (0, 370), (0, 500)])

    def test_the_spot_on_a_loop_leaves_the_ramp_before_it_open(self):
        """The box around this loop's ends holds only its first and last metres."""
        start = [(0, 0), (3.6, 5.8), (10.9, 12.8), (18.5, 18.5), (31.5, 25.6), (45.7, 30.7), (63, 33.6), (77.5, 33.9), (90.6, 31.7)]
        end = [(103.9, 25.6), (116, 13.1), (120, 1.2), (120.7, -6), (119.9, -16.2), (117, -29.8), (112.5, -43.6), (102.6, -67.1)]
        loop = start + end
        before = ("motorway", True, [(-20, -30), (0, 0)])
        _, [spot] = self.drive((before, ("motorway", True, loop), ("motorway", False, [(102.6, -67.1), (90, -100), (60, -600)])), loop)
        [centre] = centres([spot])
        for junction in (loop[0], loop[-1]):
            reach = max(services.metres(centre, corner) for corner in spot.area) / math.sqrt(2)
            self.assertGreater(services.metres(centre, at(*junction)), reach)

    def test_the_spots_of_a_closure_at_a_junction_keep_off_the_crossing_street(self):
        crossing = [at(-200, 300), at(200, 300)]
        for name, line in (("at the junction", [(0, 296), (0, 304)]), ("up to it", [(0, 200), (0, 300)])):
            with self.subTest(name):
                found, spots = self.drive(self.STREET, line)
                self.assertTrue(found and spots)
                for spot in spots:
                    self.assertGreater(min(abs(corner[1] - crossing[0][1]) * 111195 for corner in spot.area), 5)
        # On an edge of a few metres, as between two carriageways, the spot shrinks.
        short = (("residential", False, [(0, 0), (0, 300)]), ("residential", False, [(0, 300), (0, 308)]), self.STREET[4])
        _, spots = self.drive((*short[:2], ("residential", False, [(0, 308), (0, 700)])), [(0, 300), (0, 308)])
        for spot in spots:
            for y in (300, 308):
                self.assertGreater(min(abs(corner[1] - at(0, y)[1]) * 111195 for corner in spot.area), 1)

    def test_a_broken_closure_costs_only_itself(self):
        good = {"id": "1", "road": None, "kind": "roadClosed", "text": "x", "offsets": [0, 0], "placed": "ends"}
        good["points"] = good["line"] = [at(0, 200), at(0, 500)]
        broken = [{**good, "line": [at(0, 300)]}, {**good, "line": [at(0, 300)] * 2}, {"line": good["line"]}]
        closures = [*broken, good]
        found = services.incidents_on_route([at(0, 0), at(0, 900)], closures, services.jam_cells(closures), services.Roads())
        self.assertEqual(["1"], [closure["id"] for closure in found])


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
        self.assertIsNone(incidents.on(route, services.Roads()))
        path.write_text(json.dumps({"fetched": 990, "closures": [IncidentsOnRouteTest.CLOSURE]}))
        self.assertIsNone(incidents.on(route, services.Roads()))
        path.write_text(json.dumps({"fetched": 990, "closures": [IncidentsOnRouteTest.CLOSURE], "notices": []}))
        found = incidents.on(route, services.Roads())
        self.assertEqual((["LMS-NW/1"], []), ([closure["id"] for closure in found["closures"]], found["notices"]))
        path.write_text(json.dumps({"fetched": 600, "closures": [], "notices": []}))
        self.assertIsNone(incidents.on(route, services.Roads()))


if __name__ == "__main__":
    unittest.main()
