import contextlib
import gzip
import io
import json
import re
import socket
import sys
import threading
import time
import unittest
import urllib.error
import urllib.parse
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import motis
import server
import services
import temporary
from release import Release

POLL = 0.02  # seconds between shutdown checks of the test servers


class GatewayTestCase(unittest.TestCase):
    def setUp(self):
        # What traffic-fetch wrote; missing unless a test writes it.
        self.traffic_file = str(temporary.folder(self) / "traffic.json")
        self.incidents_file = str(temporary.folder(self) / "nrw.json")
        # Routes planned around closures: the car service's POST bodies, and what it answers (status, body).
        self.avoid_requests, self.avoid_answer = [], (500, {"message": "unexpected"})
        # Every request that reaches a router or the search; the realtime service's are left out.
        self.upstream_requests = []
        self.search_requests = []
        self.search_status = 200
        self.search_answer = {"features": []}
        self.realtime_status = {"fresh": False}
        # What the realtime service names as platforms (realtime.Snapshots.platforms), and the trips it was asked for.
        self.realtime_platforms, self.platform_requests = {}, []
        self.bicycle_requests, self.bicycle_status = [], 200
        self.bicycle_answer = {
            "paths": [{"distance": 2000, "time": 600000, "points": {"coordinates": [[6.958, 50.943], [6.974, 50.937]]}, "instructions": []}]
        }
        self.motis_requests, self.motis_answer = [], lambda path, params: (500, {"error": "unexpected"})
        # Requests a service got that belong to another one; the gateway must never mix them up (car and bicycle look alike).
        self.misrouted = []
        test = self

        class Upstream(BaseHTTPRequestHandler):
            """One of the own services; kind says which, and it answers only what that service answers."""

            kind = None

            def log_message(self, *_):
                pass

            def do_GET(self):
                path, _, platforms = self.path.partition("?")
                if path == "/platforms":
                    test.platform_requests.append(urllib.parse.parse_qs(platforms).get("trip", []))
                elif self.path != "/status":
                    test.upstream_requests.append(self.path)
                query = urllib.parse.parse_qs(urllib.parse.urlsplit(self.path).query)
                belongs = {
                    "transit": self.path.startswith(("/api/v6/", "/api/v1/one-to-many?")),
                    "realtime": path in ("/status", "/platforms"),
                    "bicycle": self.path.startswith("/route?") and query.get("profile") == ["bike"],
                    "car": self.path.startswith("/route?") and query.get("profile") == ["car"],
                    "search": self.path.startswith("/api?"),
                }[self.kind]
                if not belongs:
                    test.misrouted.append((self.kind, self.path))
                    self.send_response(500)
                    self.end_headers()
                    return
                if self.kind == "transit":
                    path, _, query = self.path.partition("?")
                    params = dict(urllib.parse.parse_qsl(query, keep_blank_values=True))
                    test.motis_requests.append((path, params))
                    status, answer = test.motis_answer(path, params)
                    body = json.dumps(answer).encode()
                    self.send_response(status)
                    self.end_headers()
                    self.wfile.write(body)
                    return
                if self.kind in ("bicycle", "car"):
                    test.bicycle_requests.append(query)
                    body = json.dumps(test.bicycle_answer).encode()
                    self.send_response(test.bicycle_status)
                    self.end_headers()
                    self.wfile.write(body)
                    return
                if self.kind == "realtime":
                    body = json.dumps(test.realtime_platforms if path == "/platforms" else test.realtime_status).encode()
                    self.send_response(200)
                    self.end_headers()
                    self.wfile.write(body)
                    return
                test.search_requests.append(self.path)
                answer = test.search_answer
                body = json.dumps(
                    answer(dict(urllib.parse.parse_qsl(self.path.split("?", 1)[1])), urllib.parse.parse_qs(self.path.split("?", 1)[1]))
                    if callable(answer)
                    else answer
                ).encode()
                self.send_response(test.search_status)
                self.end_headers()
                self.wfile.write(body)

            def do_POST(self):
                body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
                if self.kind != "car" or self.path != "/route":
                    test.misrouted.append((self.kind, self.path))
                    self.send_response(500)
                    self.end_headers()
                    return
                test.avoid_requests.append(body)
                status, answer = test.avoid_answer
                self.send_response(status)
                self.end_headers()
                self.wfile.write(json.dumps(answer).encode())

        self.upstreams = {
            kind: ThreadingHTTPServer(("127.0.0.1", 0), type(f"Upstream_{kind}", (Upstream,), {"kind": kind}))
            for kind in ("search", "bicycle", "car", "transit", "realtime")
        }

        def url(kind):
            return f"http://127.0.0.1:{self.upstreams[kind].server_port}"

        # The active release's manifest as data_release.py builds it: MOTIS for transit, GraphHopper for bicycles; tests that need
        # another set their own. The gateway reads it anew for every request, as it reads the file in production.
        self.manifest = {
            "transitRouter": "motis",
            "osm": {"bounds": [5.8, 47.2, 15.1, 55.1]},
            "bicycle": {"bounds": [5.8, 47.2, 15.1, 55.1]},
            "timetable": {"firstDay": "2026-11-01", "lastDay": "2026-12-31"},
            "planningAreas": {"search": "Deutschland", "bicycle": "Deutschland", "transit": "Deutschland"},
        }
        self.release_loads = 0

        def release():
            self.release_loads += 1
            return Release(json.loads(json.dumps(self.manifest)))

        # Realtime is asked anew for every request here; in production its answer is kept a few seconds.
        self.gateway = server.Server(
            ("127.0.0.1", 0),
            server.Handler,
            release=release,
            services=services.Services(
                services.Photon(url("search")),
                services.GraphHopper(url("bicycle"), "bicycle"),
                services.GraphHopper(url("car"), "car"),
                motis.MotisRouter(url("transit")),
                services.Realtime(url("realtime"), keep=0),
                services.Tiles("http://127.0.0.1:9/world"),
                services.Traffic(self.traffic_file),
                services.Incidents(self.incidents_file),
            ),
        )
        for http in [*self.upstreams.values(), self.gateway]:
            # shutdown() waits for the next poll; the default 0.5 s per server made this suite take a minute.
            threading.Thread(target=http.serve_forever, kwargs={"poll_interval": POLL}, daemon=True).start()
        self.base = f"http://127.0.0.1:{self.gateway.server_port}"

    def tearDown(self):
        server.STATE_DIR = "/state"
        server.LIMITER = server.RateLimiter()
        for http in [self.gateway, *self.upstreams.values()]:
            http.shutdown()
            http.server_close()
        self.assertEqual([], self.misrouted)

    def post(self, body, path="/route", sender=None):
        headers = {"Content-Type": "application/json"} | ({"X-Forwarded-For": sender} if sender is not None else {})
        request = urllib.request.Request(self.base + path, json.dumps(body).encode(), headers)
        try:
            with urllib.request.urlopen(request) as response:
                return response.status, json.load(response)
        except urllib.error.HTTPError as error:
            with error:
                self.retry_after = error.headers.get("Retry-After")
                return error.code, json.load(error)


class GermanyBicycleTest(GatewayTestCase):
    """Bicycles are routed with the own GraphHopper on the release's Germany-wide graph."""

    def setUp(self):
        super().setUp()
        self.manifest = {
            "planningArea": "Köln–Bonn",
            "bicycle": {"bounds": [5.8, 47.2, 15.1, 55.1]},
            "planningAreas": {"search": "Deutschland", "bicycle": "Deutschland", "transit": "Köln–Bonn"},
        }
        self.body = {"start": {"lat": 50.9364, "lon": 6.9469}, "destination": {"lat": 48.1402, "lon": 11.56}}

    def test_route_and_turns_come_from_graphhopper_in_the_shape_the_app_knows(self):
        self.bicycle_answer = {
            "paths": [
                {
                    "distance": 576300.5,
                    "time": 119160000,
                    "points": {"type": "LineString", "coordinates": [[6.9469, 50.9364], [6.95, 50.94], [6.96, 50.95], [11.56, 48.1402]]},
                    "instructions": [
                        {"sign": 0, "interval": [0, 1], "distance": 120.4, "street_name": "Neumarkt", "text": "Weiter auf Neumarkt"},
                        {"sign": -2, "interval": [1, 2], "distance": 300.0, "street_name": "", "text": "Links abbiegen"},
                        {
                            "sign": 6,
                            "interval": [2, 3],
                            "distance": 40.0,
                            "street_name": "Ring",
                            "exit_number": 2,
                            "text": "Im Kreisverkehr Ausfahrt 2 nehmen",
                        },
                        {"sign": 99, "interval": [3, 3], "distance": 1.0, "street_name": "x"},
                        {"sign": 4, "interval": [3, 3], "distance": 0.0, "street_name": "", "text": "Ziel erreicht"},
                    ],
                }
            ]
        }
        status, route = self.post(self.body)
        self.assertEqual(200, status)
        self.assertEqual((576300.5, 119160.0), (route["meters"], route["seconds"]))
        self.assertEqual([[6.9469, 50.9364], [6.95, 50.94], [6.96, 50.95], [11.56, 48.1402]], route["coordinates"])
        self.assertEqual(
            [
                {"turn": "DEPART", "street": "Neumarkt", "at": [6.9469, 50.9364], "meters": 120.4},
                {"turn": "LEFT", "street": None, "at": [6.95, 50.94], "meters": 300.0},
                {"turn": "ROUNDABOUT", "street": "Ring", "at": [6.96, 50.95], "meters": 40.0, "exit": "2"},
            ],
            route["steps"],
        )
        request = self.bicycle_requests[0]
        self.assertEqual((["50.9364,6.9469", "48.1402,11.56"], ["bike"], ["de"]), (request["point"], request["profile"], request["locale"]))

    def test_points_outside_are_named_with_the_bicycle_area_and_everything_else_stays_no_route(self):
        def refused(details, index):
            self.bicycle_status = 400
            self.bicycle_answer = {
                "message": "x",
                "hints": [{"message": "x", "details": f"com.graphhopper.util.exceptions.{details}", "point_index": index}],
            }

        refused("PointOutOfBoundsException", 1)
        self.assertEqual((422, {"error": "outside_area", "points": ["destination"], "area": "Deutschland"}), self.post(self.body))
        refused("PointNotFoundException", 0)
        self.assertEqual((422, {"error": "no_route"}), self.post(self.body))
        vienna = {**self.body, "destination": {"lat": 48.2, "lon": 16.37}}
        refused("PointNotFoundException", 1)
        self.assertEqual((422, {"error": "outside_area", "points": ["destination"], "area": "Deutschland"}), self.post(vienna))
        refused("ConnectionNotFoundException", None)
        self.assertEqual((422, {"error": "no_route"}), self.post(self.body))
        self.bicycle_status, self.bicycle_answer = 200, {"paths": []}
        self.assertEqual((422, {"error": "no_route"}), self.post(self.body))
        self.bicycle_status, self.bicycle_answer = 500, {"message": "PRIVATE_SENTINEL"}
        self.assertEqual((502, {"error": "routing_unavailable"}), self.post(self.body))
        self.bicycle_status, self.bicycle_answer = (
            200,
            {"paths": [{"distance": 5, "time": 1, "points": {"coordinates": [[6.9, 95.0], [6.9, 50.0]]}}]},
        )
        self.assertEqual((502, {"error": "routing_unavailable"}), self.post(self.body))


class GermanyCarTest(GatewayTestCase):
    """Releases with a car graph plan car routes with the own GraphHopper; the app reads motorway signs from the steps."""

    def setUp(self):
        super().setUp()
        self.manifest = {
            "planningArea": "Deutschland",
            "bicycle": {"bounds": [5.8, 47.2, 15.1, 55.1]},
            "car": {"bounds": [5.8, 47.2, 15.1, 55.1]},
            "planningAreas": {"search": "Deutschland", "bicycle": "Deutschland", "car": "Deutschland", "transit": "Deutschland"},
        }
        self.body = {"start": {"lat": 50.9413, "lon": 6.9583}, "destination": {"lat": 48.1374, "lon": 11.5755}, "mode": "car"}

    def test_car_route_carries_keep_turns_road_numbers_and_signposted_destinations(self):
        self.bicycle_answer = {
            "paths": [
                {
                    "distance": 553400.0,
                    "time": 18834000,
                    "points": {"type": "LineString", "coordinates": [[6.9583, 50.9413], [7.0, 50.9], [7.2, 50.8], [11.5755, 48.1374]]},
                    "instructions": [
                        {
                            "sign": 0,
                            "interval": [0, 1],
                            "distance": 148.0,
                            "street_name": "Trankgasse",
                            "text": "Dem Straßenverlauf von Trankgasse folgen",
                        },
                        {
                            "sign": 7,
                            "interval": [1, 2],
                            "distance": 9000.0,
                            "street_name": "",
                            "street_ref": "A 560",
                            "street_destination": "Frankfurt am Main, Siegburg",
                            "street_destination_ref": "A 560",
                            "motorway_junction": "Dreieck Sankt Augustin-West",
                            "exit_number": 3,
                            "text": "Rechts halten",
                        },
                        {
                            "sign": -7,
                            "interval": [2, 3],
                            "distance": 540000.0,
                            "street_name": " ",
                            "street_ref": "A 3",
                            "street_destination": "  ",
                            "text": "Links halten",
                        },
                        {"sign": 4, "interval": [3, 3], "distance": 0.0, "street_name": "", "text": "Ziel erreicht"},
                    ],
                }
            ]
        }
        status, route = self.post(self.body)
        self.assertEqual(200, status)
        self.assertEqual((553400.0, 18834.0), (route["meters"], route["seconds"]))
        self.assertEqual(
            [
                {"turn": "DEPART", "street": "Trankgasse", "at": [6.9583, 50.9413], "meters": 148.0},
                {
                    "turn": "KEEP_RIGHT",
                    "street": None,
                    "at": [7.0, 50.9],
                    "meters": 9000.0,
                    "ref": "A 560",
                    "towards": "Frankfurt am Main, Siegburg",
                    "towardsRef": "A 560",
                    "junction": "Dreieck Sankt Augustin-West",
                },
                {"turn": "KEEP_LEFT", "street": None, "at": [7.2, 50.8], "meters": 540000.0, "ref": "A 3"},
            ],
            route["steps"],
        )
        request = self.bicycle_requests[0]
        self.assertEqual(
            (["50.9413,6.9583", "48.1374,11.5755"], ["car"], ["de"]), (request["point"], request["profile"], request["locale"])
        )

    def test_car_route_carries_the_fresh_jams_it_drives_through_and_none_without_fresh_jams(self):
        """traffic-fetch's jams travel with the car route the gateway gives out; old or missing ones give no "traffic" at all, so
        the app does not say "no jams" when nothing is known."""
        # Northbound on the A5 from Freiburg-Nord to Teningen, about 6.3 km.
        self.bicycle_answer = {
            "paths": [
                {
                    "distance": 6300.0,
                    "time": 240000,
                    "points": {
                        "coordinates": [[7.8150, 48.0500], [7.81265, 48.0614], [7.8000, 48.0900], [7.7877, 48.1152], [7.7700, 48.1400]]
                    },
                    "instructions": [],
                    "details": {"road_class": [[0, 4, "motorway"]]},
                }
            ]
        }
        jam = {
            "id": "vi-avl.1",
            "delay": 221,
            "length": None,
            "kind": "stationaryTraffic",
            "road": "A5",
            "points": [[7.81265, 48.0614], [7.7877, 48.1152]],
            "offsets": [0, 1274],
        }
        self.assertNotIn("traffic", self.post(self.body)[1])
        Path(self.traffic_file).write_text(json.dumps({"fetched": time.time() - 400, "jams": [jam]}))
        self.assertNotIn("traffic", self.post(self.body)[1])
        Path(self.traffic_file).write_text(json.dumps({"fetched": time.time(), "jams": [jam]}))
        traffic = self.post(self.body)[1]["traffic"]
        self.assertEqual(221, traffic["delay"])
        [found] = traffic["jams"]
        self.assertEqual(("A5", "stationaryTraffic", 221), (found["road"], found["kind"], found["delay"]))
        # From Freiburg-Nord to 1274 m before Teningen along the route.
        self.assertAlmostEqual(1290, found["from"], delta=30)
        self.assertAlmostEqual(1290 + 6280 - 1274, found["to"], delta=60)
        self.assertEqual(["road_class", "road_class_link", "edge_id"], self.bicycle_requests[-1]["details"])
        # The same line as a road beside the motorway, as GraphHopper names it.
        self.bicycle_answer["paths"][0]["details"] = {"road_class": [[0, 4, "primary"]]}
        answer = self.post(self.body)[1]
        self.assertEqual({"delay": 0, "jams": []}, answer["traffic"])
        self.assertNotIn("motorway", answer)
        Path(self.traffic_file).write_text(json.dumps({"fetched": time.time(), "jams": []}))
        self.assertEqual({"delay": 0, "jams": []}, self.post(self.body)[1]["traffic"])

    def test_a_car_route_through_a_closure_is_planned_again_around_it_or_names_the_closure(self):
        """A route through a fresh closure is asked again with the closed carriageway blocked; the new route goes out when it
        avoids the closure, the old one with the closure named when planning again fails or does not avoid it."""
        northbound = [[7.8150, 48.0500], [7.81265, 48.0614], [7.8000, 48.0900], [7.7877, 48.1152], [7.7700, 48.1400]]
        self.bicycle_answer = {
            "paths": [
                {
                    "distance": 10000.0,
                    "time": 360000,
                    "points": {"coordinates": northbound},
                    "instructions": [],
                    "details": {
                        "road_class": [[0, 4, "motorway"]],
                        "road_class_link": [[0, 4, False]],
                        "edge_id": [[0, 1, 1], [1, 2, 2], [2, 3, 3], [3, 4, 4]],
                    },
                }
            ]
        }
        # The same trip on the road beside the motorway, 1.5 km to the east.
        beside = [[7.8150, 48.0500], [7.8350, 48.0614], [7.8200, 48.0900], [7.8080, 48.1152], [7.7700, 48.1400]]
        around = {"paths": [{"distance": 11000.0, "time": 600000, "points": {"coordinates": beside}, "instructions": []}]}
        closure = {
            "id": "LMS-NW/7",
            "road": "A5",
            "kind": "roadClosed",
            "text": "A5 Basel Richtung Karlsruhe zwischen Freiburg-Nord und Teningen, gesperrt",
            "points": [[7.81265, 48.0614], [7.7877, 48.1152]],
            "offsets": [0, 0],
        }
        works = {**closure, "id": "LMS-NW/8", "kind": "roadworks", "text": "A5 Baustelle"}
        Path(self.incidents_file).write_text(json.dumps({"fetched": time.time(), "closures": [closure], "notices": [works]}))

        # A car graph without landmarks cannot plan around it: the closure is named and nothing is asked again.
        route = self.post(self.body)[1]
        self.assertEqual(
            (northbound, [closure["text"]], []),
            (route["coordinates"], [c["text"] for c in route["incidents"]["closures"]], route["incidents"]["avoided"]),
        )
        self.assertEqual([], self.avoid_requests)

        self.manifest["car"]["landmarks"] = True
        self.avoid_answer = (200, around)
        route = self.post(self.body)[1]
        self.assertEqual(beside, route["coordinates"])
        self.assertEqual({"closures": [], "notices": [], "avoided": [{"road": "A5", "text": closure["text"]}]}, route["incidents"])
        [asked] = self.avoid_requests
        self.assertTrue(asked["ch.disable"])
        # The two roads of the route inside the closure are blocked, for the motorway only and not its slip roads.
        self.assertEqual(2, len(asked["custom_model"]["areas"]["features"]))
        self.assertEqual(
            ["(in_closed0 || in_closed1) && road_class == MOTORWAY && !road_class_link"],
            [rule["if"] for rule in asked["custom_model"]["priority"]],
        )
        self.assertEqual(set(), {"motorway", "classes", "links", "edges"} & route.keys())

        for failing in ((500, {"message": "x"}), (200, self.bicycle_answer)):
            with self.subTest(failing=failing):
                self.avoid_answer = failing
                route = self.post(self.body)[1]
                self.assertEqual(northbound, route["coordinates"])
                self.assertEqual(
                    ([closure["text"]], []), ([c["text"] for c in route["incidents"]["closures"]], route["incidents"]["avoided"])
                )
                self.assertEqual(["A5 Baustelle"], [notice["text"] for notice in route["incidents"]["notices"]])
                self.assertEqual({"id", "from", "to", "road", "kind", "text"}, route["incidents"]["closures"][0].keys())

        # Without a fresh file nothing is known about closures: no second request, no "incidents".
        Path(self.incidents_file).write_text(json.dumps({"fetched": time.time() - 400, "closures": [closure], "notices": []}))
        asked_before = len(self.avoid_requests)
        self.assertNotIn("incidents", self.post(self.body)[1])
        self.assertEqual(asked_before, len(self.avoid_requests))

    def test_bicycle_routes_stay_as_they_were_and_unknown_modes_are_refused(self):
        self.bicycle_answer = {
            "paths": [
                {
                    "distance": 10.0,
                    "time": 2000,
                    "points": {"coordinates": [[6.9, 50.9], [6.91, 50.91]]},
                    "instructions": [
                        {
                            "sign": 7,
                            "interval": [0, 1],
                            "distance": 10.0,
                            "street_name": "Ring",
                            "street_ref": "B 9",
                            "text": "Rechts halten",
                        }
                    ],
                }
            ]
        }
        status, route = self.post({**self.body, "mode": "bicycle"})
        self.assertEqual((200, [{"turn": "DEPART", "street": "Ring", "at": [6.9, 50.9], "meters": 10.0}]), (status, route["steps"]))
        self.assertEqual(["bike"], self.bicycle_requests[-1]["profile"])
        self.post({key: value for key, value in self.body.items() if key != "mode"})
        self.assertEqual(["bike"], self.bicycle_requests[-1]["profile"])
        for mode in ("CAR", "truck", None, ["car"], 1):
            self.assertEqual((400, {"error": "invalid_request"}), self.post({**self.body, "mode": mode}))
        self.assertEqual(2, len(self.bicycle_requests))

    def test_points_outside_are_named_with_the_car_area_and_a_release_without_car_graph_has_no_car_routes(self):
        self.bicycle_status = 400
        self.bicycle_answer = {
            "message": "x",
            "hints": [{"message": "x", "details": "com.graphhopper.util.exceptions.PointOutOfBoundsException", "point_index": 0}],
        }
        self.manifest["planningAreas"]["car"] = "Autoland"
        self.assertEqual((422, {"error": "outside_area", "points": ["start"], "area": "Autoland"}), self.post(self.body))
        del self.manifest["car"]
        requests = len(self.bicycle_requests)
        self.assertEqual((422, {"error": "no_car"}), self.post(self.body))
        self.assertEqual(requests, len(self.bicycle_requests))


class PlanningEndpointTest(GatewayTestCase):
    def test_invalid_coordinates_never_reach_upstream(self):
        for invalid in [True, "50.0", float("nan"), 91]:
            status, _ = self.post({"start": {"lat": invalid, "lon": 6}, "destination": {"lat": 50, "lon": 7}})
            self.assertEqual(400, status)
        self.assertEqual([], self.upstream_requests)

    def test_missing_route_is_distinct_from_upstream_failure_and_no_access_log(self):
        body = {"start": {"lat": 50, "lon": 6}, "destination": {"lat": 51, "lon": 7}}
        self.bicycle_answer = {"paths": []}
        output = io.StringIO()
        with contextlib.redirect_stderr(output):
            self.assertEqual((422, {"error": "no_route"}), self.post(body))
            self.bicycle_status, self.bicycle_answer = 500, {"message": "PRIVATE_SENTINEL"}
            self.assertEqual((502, {"error": "routing_unavailable"}), self.post(body))
        self.assertEqual("", output.getvalue())

    def test_a_release_from_before_motis_plans_nothing_and_asks_no_router(self):
        """OTP is gone: such a release can no longer be switched in, and if one were active the gateway would not guess."""
        self.manifest = {"planningArea": "Köln–Bonn", "osm": {"bounds": [5.8, 50.3, 7.9, 51.4]}}
        route = {"start": {"lat": 50.943, "lon": 6.958}, "destination": {"lat": 50.937, "lon": 6.974}}
        trip = {"trip": "nv:w6cu", "serviceDate": "2026-11-24", "from": "nv:a", "to": "nv:b"}
        self.assertEqual((502, {"error": "routing_unavailable"}), self.post(route))
        self.assertEqual((502, {"error": "routing_unavailable"}), self.post({**route, "date": "2026-11-18", "time": "08:00"}, "/transit"))
        self.assertEqual(502, self.post({"trips": [trip]}, "/trips")[0])
        self.assertEqual([], self.upstream_requests)

    def test_unexpected_handler_failure_prints_nothing(self):
        output = io.StringIO()
        original = server.Handler.post_search
        server.Handler.post_search = lambda handler, body: (_ for _ in ()).throw(RuntimeError(body["query"]))
        try:
            with contextlib.redirect_stderr(output), self.assertRaises(Exception):
                self.post({"query": "PRIVATE_SENTINEL"}, "/search")
        finally:
            server.Handler.post_search = original
        self.assertEqual("", output.getvalue())

    def test_status_reports_only_the_active_manifest_and_maintenance_pauses_planning(self):
        release, state = temporary.folder(self), temporary.folder(self)
        # From the release folder as in production: without a manifest there is nothing to tell.
        self.gateway.release, server.STATE_DIR = lambda: Release.load(release), str(state)

        def status():
            return json.load(urllib.request.urlopen(self.base + "/status"))

        self.assertEqual({"maintenance": False, "release": None, "realtime": False}, status())
        (release / "manifest.json").write_text(
            json.dumps(
                {
                    "id": "20261117T120000Z",
                    "searchVolume": "private-host-detail",
                    "timetable": {
                        "firstDay": "2026-09-02",
                        "lastDay": "2026-12-12",
                        "feedVersion": "V1",
                        "feedStart": "20260801",
                        "attribution": "Fahrplandaten: gtfs.de",
                    },
                    "osm": {"replicationTimestamp": "2026-11-16T21:21:00+00:00"},
                    "planningArea": "Köln–Bonn",
                    "bicycle": {"graph": "private-build-detail"},
                    "tiles": {"osmDate": "2026-11-09", "sha256": "private-build-detail"},
                }
            )
        )
        self.realtime_status = {"fresh": True, "tripUpdates": {"nv": 3}}
        self.assertEqual(
            {
                "maintenance": False,
                "realtime": True,
                "release": {
                    "id": "20261117T120000Z",
                    "osmTimestamp": "2026-11-16T21:21:00+00:00",
                    "mapDate": "2026-11-09",
                    "planningArea": "Köln–Bonn",
                    "transitAttribution": "Fahrplandaten: gtfs.de",
                    "planningAreas": {"search": "Köln–Bonn", "bicycle": "Köln–Bonn", "transit": "Köln–Bonn"},
                    "timetable": {"firstDay": "2026-09-02", "lastDay": "2026-12-12", "feedVersion": "V1"},
                    "regionalOnly": False,
                },
            },
            status(),
        )
        self.assertNotIn("heights", status()["release"])
        manifest = json.loads((release / "manifest.json").read_text())
        manifest["bicycle"]["elevation"] = {"tiles": 99}
        (release / "manifest.json").write_text(json.dumps(manifest))
        self.assertTrue(status()["release"]["heights"])
        (state / "maintenance").touch()
        self.assertTrue(status()["maintenance"])
        body = {"start": {"lat": 50.943, "lon": 6.958}, "destination": {"lat": 50.937, "lon": 6.974}}
        self.assertEqual((503, {"error": "maintenance"}), self.post(body))
        self.assertEqual((503, {"error": "maintenance"}), self.post({"query": "Dom"}, "/search"))
        self.assertEqual([], self.upstream_requests)
        (state / "maintenance").write_text("a1b2c3")
        self.assertEqual(503, self.post(body)[0])

        def probe(token):
            return urllib.request.urlopen(
                urllib.request.Request(
                    self.base + "/route", json.dumps(body).encode(), {"Content-Type": "application/json", "X-Maintenance-Probe": token}
                )
            )

        with self.assertRaises(urllib.error.HTTPError) as wrong:
            probe("a1b2c4")
        wrong.exception.close()
        self.assertEqual(200, probe("a1b2c3").status)
        (state / "maintenance").unlink()
        self.assertEqual(200, self.post(body)[0])

    def test_world_tiles_stay_gzip_compressed_for_clients_that_accept_it(self):
        tile = b"\x1a\x05water" * 400

        class Tiles(BaseHTTPRequestHandler):
            def log_message(self, *_):
                pass

            def do_GET(self):
                packed = "gzip" in (self.headers.get("Accept-Encoding") or "")
                body = gzip.compress(tile) if packed else tile
                self.send_response(200)
                self.send_header("Content-Length", str(len(body)))
                if packed:
                    self.send_header("Content-Encoding", "gzip")
                self.end_headers()
                self.wfile.write(body)

        tiles = ThreadingHTTPServer(("127.0.0.1", 0), Tiles)
        threading.Thread(target=tiles.serve_forever, kwargs={"poll_interval": POLL}, daemon=True).start()
        self.gateway.services.tiles = services.Tiles(f"http://127.0.0.1:{tiles.server_port}/world")
        try:
            with urllib.request.urlopen(
                urllib.request.Request(self.base + "/tiles/14/8508/5489", headers={"Accept-Encoding": "gzip"})
            ) as response:
                self.assertEqual("gzip", response.headers["Content-Encoding"])
                self.assertEqual(tile, gzip.decompress(response.read()))
            with urllib.request.urlopen(self.base + "/tiles/14/8508/5489") as response:
                self.assertIsNone(response.headers["Content-Encoding"])
                self.assertEqual(tile, response.read())
        finally:
            tiles.shutdown()
            tiles.server_close()

    def test_cannot_use_tile_endpoint_as_arbitrary_proxy(self):
        for path in ["/tiles/99/1/1", "/tiles/1/9/0", "/tiles/http://example.com", "/tiles/1/0/0?url=http://example.com"]:
            with self.assertRaises(urllib.error.HTTPError) as error:
                urllib.request.urlopen(self.base + path)
            self.assertIn(error.exception.code, (400, 404))
            error.exception.close()
        self.assertEqual([], self.upstream_requests)

    def feature(self, lon, lat, **properties):
        return {"type": "Feature", "geometry": {"type": "Point", "coordinates": [lon, lat]}, "properties": properties}

    def test_search_translates_own_photon_hits_into_distinguishable_places(self):
        self.search_answer = {
            "type": "FeatureCollection",
            "features": [
                self.feature(
                    7.0973,
                    50.7319,
                    name="Bonn Hauptbahnhof",
                    osm_key="railway",
                    osm_value="station",
                    locality="Bonn-Zentrum",
                    district="Stadtbezirk Bonn",
                    city="Bonn",
                ),
                self.feature(
                    7.0969, 50.7317, name="Bonn Hauptbahnhof", osm_key="highway", osm_value="bus_stop", locality="Bonn-Zentrum", city="Bonn"
                ),
                self.feature(
                    7.0999,
                    50.7349,
                    osm_key="place",
                    osm_value="house",
                    street="Berliner Platz",
                    housenumber="2",
                    locality="Nordstadt",
                    city="Bonn",
                ),
                self.feature(6.9583, 50.9413, name="Köln", osm_key="place", osm_value="city", city="Köln"),
                self.feature(7.0, 50.0, name="Kaputt"),
                {"type": "Feature", "properties": {"name": "Ohne Ort"}},
            ],
        }
        status, body = self.post({"query": "  Bonn Hbf ", "near": {"lat": 50.93456, "lon": 6.95321}}, "/search")
        self.assertEqual(200, status)
        self.assertEqual(
            [
                {
                    "name": "Bonn Hauptbahnhof",
                    "locality": "Bonn-Zentrum, Bonn",
                    "category": "railway",
                    "type": "station",
                    "lat": 50.7319,
                    "lon": 7.0973,
                },
                {
                    "name": "Berliner Platz 2",
                    "locality": "Nordstadt, Bonn",
                    "category": "place",
                    "type": "house",
                    "lat": 50.7349,
                    "lon": 7.0999,
                },
                {"name": "Köln", "locality": None, "category": "place", "type": "city", "lat": 50.9413, "lon": 6.9583},
                {"name": "Kaputt", "locality": None, "category": None, "type": None, "lat": 50.0, "lon": 7.0},
            ],
            body["places"],
        )
        path, query = self.search_requests[0].split("?", 1)
        self.assertEqual("/api", path)
        parameters = dict(urllib.parse.parse_qsl(query))
        self.assertEqual(
            {
                "q": "Bonn Hauptbahnhof",
                "lang": "de",
                "limit": "12",
                "lat": "50.93",
                "lon": "6.95",
                "zoom": "14",
                "location_bias_scale": "0.1",
            },
            parameters,
        )

    def test_search_hits_carry_only_checked_opening_hours_phone_website_and_wheelchair_access(self):
        bakery = {
            "opening_hours": "Mo-Fr 07:00-18:00; Sa 07:00-13:00",
            "contact:phone": "+49 221 123456; +49 221 654321",
            "website": "www.baeckerei-schmitz.de",
            "wheelchair": "designated",
            "check_date": "2026-01-01",
        }
        self.search_answer = {
            "features": [
                self.feature(6.95, 50.93, name="Bäckerei Schmitz", osm_key="shop", osm_value="bakery", city="Köln", extra=bakery),
                self.feature(
                    6.96,
                    50.94,
                    name="Kiosk",
                    osm_key="shop",
                    osm_value="kiosk",
                    city="Köln",
                    extra={"phone": "ruf an!", "website": "javascript:alert(1)", "wheelchair": "maybe", "opening_hours": "x" * 300},
                ),
                self.feature(
                    6.97,
                    50.95,
                    name="Café",
                    osm_key="amenity",
                    osm_value="cafe",
                    city="Köln",
                    extra={"website": "http://cafe.example/menu"},
                ),
            ]
        }
        status, body = self.post({"query": "Schmitz"}, "/search")
        self.assertEqual(200, status)
        self.assertEqual(
            {
                "openingHours": "Mo-Fr 07:00-18:00; Sa 07:00-13:00",
                "phone": "+49 221 123456",
                "website": "https://www.baeckerei-schmitz.de",
                "wheelchair": "yes",
            },
            body["places"][0]["details"],
        )
        # Nothing usable: no details at all, as for places without any.
        self.assertNotIn("details", body["places"][1])
        self.assertEqual({"website": "http://cafe.example/menu"}, body["places"][2]["details"])

    def test_a_shop_as_node_and_building_keeps_the_opening_hours_of_either(self):
        self.search_answer = {
            "features": [
                self.feature(6.9500, 50.9300, name="Bäckerei Schmitz", osm_key="building", osm_value="retail", city="Köln"),
                self.feature(
                    6.9501,
                    50.9301,
                    name="Bäckerei Schmitz",
                    osm_key="shop",
                    osm_value="bakery",
                    city="Köln",
                    extra={"opening_hours": "Mo-Sa 07:00-18:00"},
                ),
            ]
        }
        status, body = self.post({"query": "Bäckerei Schmitz"}, "/search")
        self.assertEqual(200, status)
        self.assertEqual(
            [("Bäckerei Schmitz", {"openingHours": "Mo-Sa 07:00-18:00"})],
            [(place["name"], place.get("details")) for place in body["places"]],
        )

    def test_a_place_tapped_on_the_map_is_looked_up_by_its_name_right_there(self):
        symbol = {"lat": 50.93812, "lon": 6.95934}
        self.search_answer = {
            "features": [
                self.feature(6.9594, 50.9382, name="Café Reichard", osm_key="building", osm_value="yes", city="Köln"),
                self.feature(
                    6.9593,
                    50.9381,
                    name="Café Reichard",
                    osm_key="amenity",
                    osm_value="cafe",
                    street="Unter Fettenhennen",
                    housenumber="11",
                    city="Köln",
                    extra={"opening_hours": "Mo-Su 08:30-20:00", "website": "https://cafe-reichard.de"},
                ),
                self.feature(6.9590, 50.9380, name="Café Reichardt am Dom", osm_key="amenity", osm_value="cafe", city="Köln"),
                self.feature(6.9800, 50.9500, name="Café Reichard", osm_key="amenity", osm_value="cafe", city="Köln"),
            ]
        }
        status, body = self.post({"name": "Café Reichard", "point": symbol}, "/place")
        self.assertEqual(200, status)
        self.assertEqual(
            {
                "name": "Café Reichard",
                "locality": "Köln",
                "category": "amenity",
                "type": "cafe",
                "lat": 50.9381,
                "lon": 6.9593,
                "details": {"openingHours": "Mo-Su 08:30-20:00", "website": "https://cafe-reichard.de"},
            },
            body["place"],
        )
        parameters = self.search_parameters()
        self.assertEqual((["Café Reichard"], ["0"]), (parameters["q"], parameters["location_bias_scale"]))
        west, south, east, north = map(float, parameters["bbox"][0].split(","))
        self.assertTrue(south < symbol["lat"] < north and west < symbol["lon"] < east and north - south < 0.003, parameters["bbox"])

    def test_a_tapped_place_without_a_search_entry_of_that_name_nearby_is_none_and_broken_requests_are_refused(self):
        self.search_answer = {"features": [self.feature(6.9800, 50.9500, name="Café Reichard", osm_key="amenity", osm_value="cafe")]}
        self.assertEqual((200, {"place": None}), self.post({"name": "Café Reichard", "point": {"lat": 50.9381, "lon": 6.9593}}, "/place"))
        self.search_requests.clear()
        for body in [
            {"name": "C", "point": {"lat": 50.9, "lon": 6.9}},
            {"name": "Café\u0007", "point": {"lat": 50.9, "lon": 6.9}},
            {"name": "Café"},
            {"name": "Café", "point": {"lat": 91, "lon": 6.9}},
            {"point": {"lat": 50.9, "lon": 6.9}},
        ]:
            self.assertEqual((400, {"error": "invalid_request"}), self.post(body, "/place"), body)
        self.assertEqual([], self.search_requests)
        self.search_status = 500
        self.assertEqual(
            (502, {"error": "search_unavailable"}), self.post({"name": "Café Reichard", "point": {"lat": 50.9381, "lon": 6.9593}}, "/place")
        )

    def test_search_without_a_position_asks_without_bias_and_a_broken_position_is_refused(self):
        self.search_answer = {"features": []}
        self.assertEqual((200, {"places": []}), self.post({"query": "Neumar"}, "/search"))
        self.assertNotIn("lat", dict(urllib.parse.parse_qsl(self.search_requests[0].split("?", 1)[1])))
        for near in [{"lat": 91, "lon": 7}, {"lat": "50", "lon": 7}, [50, 7]]:
            self.assertEqual((400, {"error": "invalid_request"}), self.post({"query": "Neumar", "near": near}, "/search"))
        self.assertEqual(1, len(self.search_requests))

    def test_a_single_word_also_finds_the_towns_own_place_of_that_name_first(self):
        # Measured on the live index: in Köln, "Dom" brings kiosk "Dom", Domradio and Domplatte but not the Kölner Dom, even with
        # 40 hits; "Dom Köln" has it first.
        user = {"lat": 50.94301, "lon": 6.95832}
        plain = [
            self.feature(6.9575, 50.9425, name="Dom", osm_key="shop", osm_value="kiosk", city="Köln"),
            self.feature(6.9560, 50.9405, name="Domradio", osm_key="amenity", osm_value="studio", city="Köln"),
            self.feature(6.9578, 50.9412, name="Domplatte", osm_key="place", osm_value="square", city="Köln"),
        ]
        with_town = [
            self.feature(
                6.958138,
                50.9413035,
                name="Kölner Dom",
                osm_key="amenity",
                osm_value="place_of_worship",
                street="Domkloster",
                housenumber="4",
                locality="Andreasviertel",
                city="Köln",
                extra={"opening_hours": "06:00-20:00"},
            ),
            self.feature(6.9580, 50.9405, name="Brauhaus Früh am Dom", osm_key="amenity", osm_value="restaurant", city="Köln"),
        ]
        self.search_answer = lambda single, multiple: {"features": with_town if single["q"] == "Dom Köln" else plain}
        status, body = self.post({"query": "Dom", "near": user}, "/search")
        self.assertEqual(200, status)
        self.assertEqual(
            [("Kölner Dom", "Andreasviertel, Köln"), ("Dom", "Köln"), ("Domradio", "Köln"), ("Domplatte", "Köln")],
            [(place["name"], place["locality"]) for place in body["places"]],
        )
        self.assertEqual({"openingHours": "06:00-20:00"}, body["places"][0]["details"])
        first, second = self.search_parameters(0), self.search_parameters(1)
        self.assertEqual(["Dom"], first["q"])
        # The same rounded position and weighting; only the town of the closest hit is added, never more of the position.
        self.assertEqual({**first, "q": ["Dom Köln"]}, second)
        self.assertEqual(2, len(self.search_requests))
        self.assertNotIn("94301", self.search_requests[1])

    def test_the_towns_own_place_counts_only_when_photon_ranks_it_first_and_it_is_not_a_stop(self):
        user = {"lat": 50.94, "lon": 6.96}

        def hit(name, key="amenity", value="theatre"):
            return self.feature(6.9500, 50.9370, name=name, osm_key=key, osm_value=value, city="Köln")

        cases = {
            # Measured answers for "<word> Köln": a stop of that name is skipped, the theatre after it is the opera.
            "Oper": (
                [hit("Oper Köln", "highway", "bus_stop"), hit("Oper der Stadt Köln"), hit("Die Oper", "amenity", "pub")],
                "Oper der Stadt Köln",
            ),
            "Hbf": (
                [hit("Köln Hauptbahnhof", "railway", "station"), hit("A&O Köln Hauptbahnhof", "tourism", "hotel")],
                "Köln Hauptbahnhof",
            ),
            # The square comes first; a shop further down that carries both words is not what was meant.
            "Neumarkt": ([hit("Neumarkt", "place", "square"), hit("Motel One Köln-Neumarkt", "tourism", "hotel")], None),
            "Rewe": ([hit("REWE", "shop", "supermarket"), hit("REWE Köln-Nippes", "shop", "supermarket")], None),
            # The first answer lacks the town in its name, as "Dom-Pedro-Platz" for "Dom München".
            "Kirche": (
                [hit("Kirche Johannes XXIII.", "amenity", "place_of_worship"), hit("Kölner Kirche", "amenity", "place_of_worship")],
                None,
            ),
        }
        for query, (answer, expected) in cases.items():
            self.search_requests.clear()
            plain = [self.feature(6.9600, 50.9400, name=f"{query} Eck", osm_key="shop", osm_value="kiosk", city="Köln")]
            self.search_answer = lambda single, multiple, answer=answer: {"features": answer if single["q"].endswith(" Köln") else plain}
            status, body = self.post({"query": query, "near": user}, "/search")
            self.assertEqual(200, status, query)
            names = [place["name"] for place in body["places"]]
            self.assertEqual(([expected] if expected else []) + [plain[0]["properties"]["name"]], names, query)
            self.assertEqual(2, len(self.search_requests), query)

    def test_the_town_lookup_stays_out_of_searches_it_cannot_help(self):
        user = {"lat": 50.94, "lon": 6.96}
        near_hit = self.feature(6.9600, 50.9400, name="Treffer", osm_key="shop", osm_value="kiosk", city="Köln")
        far_hit = self.feature(13.4000, 52.5200, name="Treffer", osm_key="shop", osm_value="kiosk", city="Berlin")
        for query, features in [
            ("Kölner Dom", [near_hit]),
            ("Köln", [near_hit]),
            ("Domstraße 5", [near_hit]),
            ("Alter Markt", [near_hit]),
            ("Dom", []),
            ("Dom", [far_hit]),
            ("Dom", [self.feature(6.96, 50.94, name="Ohne Stadt")]),
        ]:
            self.search_requests.clear()
            self.search_answer = {"features": features}
            self.assertEqual(200, self.post({"query": query, "near": user}, "/search")[0], query)
            self.assertEqual(1, len(self.search_requests), (query, features))
        # Without a position there is no town either.
        self.search_requests.clear()
        self.search_answer = {"features": [near_hit]}
        self.post({"query": "Dom"}, "/search")
        self.assertEqual(1, len(self.search_requests))

    def test_a_failing_town_lookup_keeps_the_plain_answer(self):
        plain = [self.feature(6.9575, 50.9425, name="Dom", osm_key="shop", osm_value="kiosk", city="Köln")]
        test = self

        def answer(single, multiple):
            if single["q"] == "Dom Köln":
                test.search_status = 500
                return {"error": "broken"}
            test.search_status = 200
            return {"features": plain}

        self.search_answer = answer
        self.assertEqual(
            (200, ["Dom"]),
            (lambda status, body: (status, [place["name"] for place in body["places"]]))(
                *self.post({"query": "Dom", "near": {"lat": 50.94, "lon": 6.96}}, "/search")
            ),
        )
        self.assertEqual(2, len(self.search_requests))

    def test_invalid_search_text_never_reaches_upstream(self):
        for invalid in [{"query": ""}, {"query": " a "}, {"query": "x" * 201}, {"query": 5}, {"query": "Bonn\nHbf"}, {}]:
            status, body = self.post(invalid, "/search")
            self.assertEqual((400, {"error": "invalid_request"}), (status, body))
        self.assertEqual([], self.search_requests)

    def search_parameters(self, index=0):
        return urllib.parse.parse_qs(self.search_requests[index].split("?", 1)[1])

    def test_a_kind_of_place_alone_finds_the_closest_ones_around_the_user_not_places_named_like_it(self):
        user = {"lat": 50.93456, "lon": 6.95321}
        self.search_answer = {
            "features": [
                self.feature(6.9700, 50.9400, name="Dom-Apotheke", osm_key="amenity", osm_value="pharmacy", city="Köln"),
                self.feature(
                    6.9535, 50.9345, name="Linden-Apotheke", osm_key="amenity", osm_value="pharmacy", district="Lindenthal", city="Köln"
                ),
                self.feature(
                    6.9536, 50.9346, name="Linden-Apotheke", osm_key="amenity", osm_value="pharmacy", district="Lindenthal", city="Köln"
                ),
                self.feature(6.9600, 50.9300, name="Apotheke am Rathaus", osm_key="amenity", osm_value="pharmacy", city="Köln"),
            ]
        }
        for query in ["Apotheke", " apotheken ", "Apotheke in der Nähe", "APOTHEKE   hier"]:
            self.search_requests.clear()
            status, body = self.post({"query": query, "near": user}, "/search")
            self.assertEqual(200, status, query)
            # Closest to the exact position first; the same pharmacy as node and building only once.
            self.assertEqual(["Linden-Apotheke", "Apotheke am Rathaus", "Dom-Apotheke"], [place["name"] for place in body["places"]], query)
            self.assertEqual(1, len(self.search_requests), query)
            parameters = self.search_parameters()
            self.assertNotIn("q", parameters)
            self.assertEqual(
                (["osm.amenity.pharmacy"], ["50.93"], ["6.95"], ["0"]),
                (parameters["include"], parameters["lat"], parameters["lon"], parameters["location_bias_scale"]),
            )
            # The search area is a box of a few kilometres around the rounded position, which is all Photon learns of it.
            west, south, east, north = map(float, parameters["bbox"][0].split(","))
            self.assertAlmostEqual(50.93, (south + north) / 2, places=4)
            self.assertAlmostEqual(6.95, (west + east) / 2, places=4)
            self.assertTrue(0.05 < north - south < 0.07 and 0.08 < east - west < 0.11, parameters["bbox"])
            self.assertNotIn("34", self.search_requests[0])

    def test_with_fewer_than_three_close_by_the_wider_area_answers_and_unnamed_places_are_called_by_their_kind(self):
        station = self.feature(6.9300, 50.9200, name="Köln Süd", osm_key="railway", osm_value="station", city="Köln")
        west = self.feature(6.9100, 50.9500, name="Köln West", osm_key="railway", osm_value="station", city="Köln")
        halt = self.feature(
            6.9000, 50.8800, osm_key="railway", osm_value="halt", street="Bahnweg", housenumber="1", district="Efferen", city="Hürth"
        )
        self.search_answer = lambda single, multiple: {
            "features": [station] if float(single["bbox"].split(",")[3]) < 51 else [halt, west, station]
        }
        status, body = self.post({"query": "Bahnhof", "near": {"lat": 50.9055, "lon": 6.943}}, "/search")
        self.assertEqual(200, status)
        self.assertEqual(
            [("Köln Süd", "Köln"), ("Bahnhof", "Bahnweg 1, Efferen, Hürth"), ("Köln West", "Köln")],
            [(place["name"], place["locality"]) for place in body["places"]],
        )
        self.assertEqual(2, len(self.search_requests))
        self.assertEqual({"osm.railway.station", "osm.railway.halt"}, set(self.search_parameters(1)["include"][0].split(",")))

    def test_a_term_for_several_kinds_asks_for_all_of_them(self):
        self.search_answer = {"features": [self.feature(6.95, 50.93, name="Büdchen am Eck", osm_key="shop", osm_value="kiosk")]}
        self.post({"query": "Späti", "near": {"lat": 50.93, "lon": 6.95}}, "/search")
        self.assertEqual({"osm.shop.kiosk", "osm.shop.convenience"}, set(self.search_parameters()["include"][0].split(",")))

    def test_a_kind_of_place_in_a_named_place_looks_around_that_place(self):
        ehrenfeld = self.feature(6.9170, 50.9500, name="Ehrenfeld", osm_key="place", osm_value="suburb", city="Köln")
        cafe = self.feature(6.9180, 50.9510, name="Café Sehnsucht", osm_key="amenity", osm_value="cafe", district="Ehrenfeld", city="Köln")
        self.search_answer = lambda single, multiple: {"features": [cafe if "include" in single else ehrenfeld]}
        status, body = self.post({"query": "Cafés in Ehrenfeld", "near": {"lat": 50.73, "lon": 7.1}}, "/search")
        self.assertEqual((200, ["Café Sehnsucht"]), (status, [place["name"] for place in body["places"]]))
        where, around = self.search_parameters(0), self.search_parameters(1)
        self.assertEqual((["ehrenfeld"], ["1"], ["city", "district", "locality"]), (where["q"], where["limit"], where["layer"]))
        self.assertEqual((["osm.amenity.cafe"], ["50.95"], ["6.92"]), (around["include"], around["lat"], around["lon"]))

    def test_a_kind_of_place_with_nothing_close_looks_further_and_then_falls_back_to_names(self):
        self.search_answer = {"features": []}
        self.assertEqual((200, {"places": []}), self.post({"query": "Biergarten", "near": {"lat": 50.93, "lon": 6.95}}, "/search"))
        first, wider, names = (self.search_parameters(index) for index in range(3))
        self.assertTrue(float(wider["bbox"][0].split(",")[3]) - float(first["bbox"][0].split(",")[3]) > 0.05)
        self.assertEqual((["Biergarten"], ["14"]), (names["q"], names["zoom"]))
        self.assertNotIn("include", names)

    def test_a_kind_of_place_without_a_position_or_known_place_is_searched_by_name(self):
        self.search_answer = {"features": []}
        self.post({"query": "Apotheke"}, "/search")
        self.assertEqual([["Apotheke"]], [self.search_parameters(index)["q"] for index in range(len(self.search_requests))])
        self.search_requests.clear()
        self.post({"query": "Café in Nirgendwo", "near": {"lat": 50.93, "lon": 6.95}}, "/search")
        self.assertEqual(
            [["nirgendwo"], ["Café in Nirgendwo"]], [self.search_parameters(index)["q"] for index in range(len(self.search_requests))]
        )

    def test_names_that_only_contain_a_kind_of_place_stay_name_searches(self):
        self.search_answer = {"features": []}
        for query in ["Café Reichard", "Restaurant Früh", "Bonn Hbf", "Essen", "Café im Hof", "Apothekenweg"]:
            self.search_requests.clear()
            self.post({"query": query, "near": {"lat": 50.93, "lon": 6.95}}, "/search")
            self.assertEqual(1, len(self.search_requests), query)
            self.assertNotIn("include", self.search_parameters(), query)

    def test_the_term_list_suits_photon_and_every_term_is_understood_by_the_gateway(self):
        entries = json.loads((Path(server.__file__).parent / "search_terms.json").read_text(encoding="utf-8"))["classification_terms"]
        label = re.compile(r"[a-zA-Z0-9_-]+")
        for entry in entries:
            # Photon refuses to start on multi-word terms and ignores place/building keys and invalid labels.
            self.assertTrue(label.fullmatch(entry["key"]) and label.fullmatch(entry["value"]), entry)
            self.assertNotIn(entry["key"], ("place", "building"), entry)
            for term in entry["terms"]:
                self.assertRegex(term, r"\A[^\W\d_]{2,}\Z", entry)
                self.assertIn(f"osm.{entry['key']}.{entry['value']}", server.category_request(term)[0], term)
        # Words that are also German towns or common name parts stay out: "Essen" must find the city.
        for town in ["Essen", "Halle", "Hof", "Kirchen", "Burg", "Burgen", "Markt", "Berg", "Brunnen"]:
            self.assertIsNone(server.category_request(town), town)

    def test_search_failure_is_reported_without_logging_the_search_text(self):
        self.search_status = 500
        output = io.StringIO()
        with contextlib.redirect_stderr(output):
            self.assertEqual((502, {"error": "search_unavailable"}), self.post({"query": "PRIVATE_SENTINEL"}, "/search"))
            self.search_status = 200
            self.search_answer = {"features": []}
            self.assertEqual((200, {"places": []}), self.post({"query": "PRIVATE_SENTINEL"}, "/search"))
        self.assertEqual("", output.getvalue())

    def test_trip_status_through_the_proxy_is_rate_limited_like_every_other_request(self):
        self.motis_answer = lambda path, params: (404, {"error": "unknown trip"})
        body = {"trips": [{"trip": "nv:w6cu", "serviceDate": "2026-11-24", "from": "nv:a", "to": "nv:b"}]}
        statuses = [self.post(body, "/trips", sender="203.0.113.7")[0] for _ in range(11)]
        self.assertEqual([200] * 10 + [429], statuses)

    def test_trip_status_takes_stop_ids_as_delfi_writes_them(self):
        """DELFI's stop ids hold spaces, "#" and umlauts; the rides from such a stop still get their live state."""
        self.realtime_status = {"fresh": True}
        trip = "20261207_07:16_delfi_3500953608"
        for stop in ("delfi_de:09162:113:3:BMN 1", "delfi_de:05112:16032:1:#4", "delfi_de:05558:Brücke (Süd)/A>B+1"):
            with self.subTest(stop=stop):
                ride = motis_ride(
                    "2026-12-02T07:12:00Z",
                    "2026-12-02T07:42:00Z",
                    {**BONN, "stopId": stop, "departure": "2026-12-02T07:14:00Z"},
                    {**KOELN, "stopId": "delfi_de:05315:11201", "arrival": "2026-12-02T07:45:00Z"},
                    "RE5",
                    trip=trip,
                    live={},
                )
                self.motis_answer = lambda path, params: (200, motis_itinerary("a", "b", [ride])) if path == "/api/v6/trip" else (404, {})
                self.motis_requests.clear()
                body = {"trips": [{"trip": trip, "serviceDate": "2026-12-07", "from": stop, "to": "delfi_de:05315:11201"}]}
                self.assertEqual(
                    (200, [{"cancelled": False, "departureDelay": 120, "arrivalDelay": 180}]),
                    (lambda answer: (answer[0], answer[1].get("trips")))(self.post(body, "/trips")),
                )
                self.assertEqual([("/api/v6/trip", {"tripId": trip})], self.motis_requests)
        for stop in ("a,b", "a\nb", "x" * 81, ""):
            with self.subTest(stop=stop):
                body = {"trips": [{"trip": trip, "serviceDate": "2026-12-07", "from": stop, "to": "delfi_de:05315:11201"}]}
                self.assertEqual((400, {"error": "invalid_request"}), self.post(body, "/trips"))

    def test_trip_status_refuses_anything_but_a_few_well_formed_trips(self):
        good = {"trip": "nv:w6cu", "serviceDate": "2026-11-24", "from": "nv:a", "to": "nv:b"}
        for invalid in [
            {},
            {"trips": []},
            {"trips": [good] * 7},
            {"trips": [dict(good, trip="x y")]},
            {"trips": [dict(good, serviceDate="24.11.2026")]},
            {"trips": [dict(good, to=5)]},
            {"trips": ["nv:a"]},
        ]:
            self.assertEqual((400, {"error": "invalid_request"}), self.post(invalid, "/trips"))
        self.assertEqual([], self.upstream_requests)

    def test_transit_with_an_invalid_time_never_reaches_the_router(self):
        body = {"start": {"lat": 50.72, "lon": 7.115}, "destination": {"lat": 50.958, "lon": 6.973}, "date": "2026-11-18", "time": "08:00"}
        for date, clock in [
            ("2026-02-30", "08:00"),
            ("18.11.2026", "08:00"),
            ("2026-11-18", "25:00"),
            ("2026-11-18", 800),
            (None, "08:00"),
        ]:
            self.assertEqual((400, {"error": "invalid_request"}), self.post({**body, "date": date, "time": clock}, "/transit"))
        for invalid in ["true", 1, 0, None, [], {}]:
            self.assertEqual((400, {"error": "invalid_request"}), self.post({**body, "arriveBy": invalid}, "/transit"))
        self.assertEqual([], self.upstream_requests)


class StalledRequestTest(GatewayTestCase):
    """A request that announces a body and never sends it must not hold a gateway thread for good."""

    def setUp(self):
        super().setUp()
        self.timeout, server.Handler.timeout = server.Handler.timeout, 0.3

    def tearDown(self):
        server.Handler.timeout = self.timeout
        super().tearDown()

    def test_a_stalled_body_is_dropped_and_planning_goes_on(self):
        stalled = socket.create_connection(("127.0.0.1", self.gateway.server_port))
        self.addCleanup(stalled.close)
        stalled.sendall(b"POST /search HTTP/1.1\r\nHost: gateway\r\nContent-Length: 100\r\nX-Forwarded-For: 203.0.113.7\r\n\r\n{")
        stalled.settimeout(5)
        started = time.monotonic()
        # The gateway closes the connection without an answer once the timeout passed: recv() then returns b"".
        self.assertEqual(b"", stalled.recv(1024))
        self.assertLess(time.monotonic() - started, 3)
        self.assertEqual([], self.search_requests)
        self.assertEqual(200, self.post({"query": "Dom"}, "/search", "203.0.113.7")[0])
        self.assertEqual(1, len(self.search_requests))

    def test_the_timeout_holds_in_the_running_gateway(self):
        self.assertEqual(15, self.timeout)


class RateLimitTest(GatewayTestCase):
    def setUp(self):
        super().setUp()
        self.now = 1000.0
        server.LIMITER = server.RateLimiter(clock=lambda: self.now)
        self.body = {"start": {"lat": 50.72, "lon": 7.115}, "destination": {"lat": 50.958, "lon": 6.973}}

    def plan(self, sender):
        return self.post(self.body, "/route", sender)[0]

    def test_one_sender_is_slowed_down_with_a_retry_time_while_others_keep_planning(self):
        capacity = server.LIMITS["route"][0]
        self.assertEqual([200] * capacity, [self.plan("203.0.113.7") for _ in range(capacity)])
        planned = len(self.upstream_requests)
        self.assertEqual((429, {"error": "rate_limited"}), self.post(self.body, "/route", "203.0.113.7"))
        self.assertGreaterEqual(int(self.retry_after), 1)
        self.assertEqual(planned, len(self.upstream_requests))
        self.assertEqual(200, self.plan("203.0.113.8"))
        self.assertEqual(200, self.post({"query": "Dom"}, "/search", "203.0.113.7")[0])
        self.now += int(self.retry_after)
        self.assertEqual(200, self.plan("203.0.113.7"))

    def test_addresses_of_one_ipv6_network_share_a_budget(self):
        capacity = server.LIMITS["route"][0]
        for host in range(capacity):
            self.assertEqual(200, self.plan(f"2001:db8:1:2::{host + 1:x}"))
        self.assertEqual(429, self.plan("2001:db8:1:2:ffff::1"))
        self.assertEqual(200, self.plan("2001:db8:1:3::1"))

    def test_the_servers_own_checks_without_a_forwarded_sender_are_not_slowed_down(self):
        capacity = server.LIMITS["route"][0]
        self.assertEqual([200] * (capacity + 5), [self.plan(None) for _ in range(capacity + 5)])

    def test_a_map_view_full_of_tiles_fits_comfortably(self):
        allowed = [server.LIMITER.allow("tiles", "203.0.113.9") for _ in range(300)]
        self.assertEqual([None] * 300, allowed)

    def test_senders_are_kept_only_as_keyed_digests_and_forgotten_once_idle(self):
        self.plan("203.0.113.10")
        stored = repr(server.LIMITER.buckets)
        self.assertNotIn("203.0.113.10", stored)
        self.now += server.FORGET_AFTER + 1
        self.plan("203.0.113.11")
        self.assertEqual(1, len(server.LIMITER.buckets))

    def test_rate_limiter_caps_buckets_by_evicting_oldest_entries(self):
        now = 100.0
        limiter = server.RateLimiter(clock=lambda: now, max_buckets=3)
        self.assertEqual(server.MAX_RATE_BUCKETS, server.LIMITER.max_buckets)
        for index, address in enumerate(("203.0.113.1", "203.0.113.2", "203.0.113.3")):
            now = 100.0 + index
            self.assertIsNone(limiter.allow("route", address))
        # Touch the first address again so the second becomes the oldest entry.
        now = 105.0
        self.assertIsNone(limiter.allow("route", "203.0.113.1"))
        now = 106.0
        self.assertIsNone(limiter.allow("route", "203.0.113.4"))
        self.assertEqual(3, len(limiter.buckets))
        self.assertNotIn((limiter.sender("203.0.113.2"), "route"), limiter.buckets)
        for kept in ("203.0.113.1", "203.0.113.3", "203.0.113.4"):
            self.assertIn((limiter.sender(kept), "route"), limiter.buckets)

    def test_malformed_x_forwarded_for_is_rate_limited_instead_of_failing_open(self):
        capacity = server.LIMITS["route"][0]
        statuses = [self.plan(f"not-an-ip-{index}") for index in range(capacity)]
        self.assertEqual([200] * capacity, statuses)
        self.assertEqual((429, {"error": "rate_limited"}), self.post(self.body, "/route", "1.2.3.4, bogus"))
        self.assertGreaterEqual(int(self.retry_after), 1)
        self.assertEqual((429, {"error": "rate_limited"}), self.post(self.body, "/route", ""))
        # All malformed forwarded headers share one fallback bucket instead of growing memory.
        self.assertEqual(1, len(server.LIMITER.buckets))


class GatewayBoundsAndCachingTest(GatewayTestCase):
    def test_gateway_cleanup_preserves_bind_error_on_occupied_port(self):
        with self.assertRaises(OSError), server.Server(self.gateway.server_address, server.Handler, services=self.gateway.services):
            self.fail("A second gateway bound the occupied port")

    def test_gateway_bounds_concurrent_worker_threads_and_sheds_excess_load(self):
        started = threading.Event()
        release_upstream = threading.Event()
        lock = threading.Lock()
        active = 0
        max_active = 0

        def slow_search(single, multiple):
            nonlocal active, max_active
            with lock:
                active += 1
                max_active = max(max_active, active)
                if active == 2:
                    started.set()
            release_upstream.wait(timeout=5)
            with lock:
                active -= 1
            return {"features": []}

        self.search_answer = slow_search
        bounded = server.Server(
            ("127.0.0.1", 0),
            server.Handler,
            release=self.gateway.release,
            services=self.gateway.services,
            max_workers=2,
            max_pending=1,
        )
        threading.Thread(target=bounded.serve_forever, kwargs={"poll_interval": POLL}, daemon=True).start()
        self.addCleanup(bounded.server_close)
        self.addCleanup(bounded.shutdown)
        self.addCleanup(release_upstream.set)

        base = f"http://127.0.0.1:{bounded.server_port}"
        results = []
        results_lock = threading.Lock()
        shed_done = threading.Event()

        def call():
            request = urllib.request.Request(base + "/search", json.dumps({"query": "Dom"}).encode(), {"Content-Type": "application/json"})
            try:
                with urllib.request.urlopen(request, timeout=5) as response:
                    outcome = (response.status, json.load(response))
            except urllib.error.HTTPError as error:
                with error:
                    outcome = (error.code, json.load(error))
            with results_lock:
                results.append(outcome)
                if sum(code == 503 for code, _ in results) >= 2:
                    shed_done.set()

        # Two workers fill the pool; wait until both are inside the upstream call before sending more.
        first_wave = [threading.Thread(target=call) for _ in range(2)]
        for thread in first_wave:
            thread.start()
        self.assertTrue(started.wait(timeout=5))

        # One more occupies the single pending slot; two beyond that must shed immediately with 503.
        second_wave = [threading.Thread(target=call) for _ in range(3)]
        for thread in second_wave:
            thread.start()

        self.assertTrue(shed_done.wait(timeout=5))
        self.assertEqual(2, max_active)
        self.assertEqual([(503, {"error": "overloaded"})] * 2, [item for item in results if item[0] == 503])

        release_upstream.set()
        for thread in first_wave + second_wave:
            thread.join(timeout=5)
            self.assertFalse(thread.is_alive())
        self.assertEqual(2, max_active)
        self.assertEqual(3, sum(code == 200 for code, _ in results))
        self.assertEqual(2, sum(code == 503 for code, _ in results))

    def test_release_cache_retries_unchanged_manifest_after_read_failure(self):
        folder = temporary.folder(self)
        (folder / "manifest.json").write_text(json.dumps({"id": "available"}))
        cache = server.ReleaseCache(folder)
        with patch("release.open", side_effect=OSError):
            self.assertFalse(cache().found)
        self.assertEqual("available", cache().status()["id"])

    def test_release_cache_reuses_unchanged_manifest_and_reloads_on_change_or_replacement(self):
        folder = temporary.folder(self)
        manifest = folder / "manifest.json"
        cache = server.ReleaseCache(folder)
        load = self.enterContext(patch.object(Release, "load", wraps=Release.load))

        # Missing manifest returns an empty Release without caching a stale one.
        self.assertFalse(cache().found)
        self.assertEqual(0, load.call_count)

        manifest.write_text(json.dumps({"id": "rel-1", "transitRouter": "motis"}))
        first = cache()
        second = cache()
        self.assertIs(first, second)
        self.assertEqual("rel-1", first.status()["id"])
        self.assertEqual(1, load.call_count)

        # Atomic replacement gives a new inode and must reload.
        replacement = folder / "manifest.new"
        replacement.write_text(json.dumps({"id": "rel-2", "transitRouter": "motis"}))
        replacement.replace(manifest)
        third = cache()
        self.assertIsNot(first, third)
        self.assertEqual("rel-2", third.status()["id"])
        self.assertEqual(2, load.call_count)

        # Removing manifest clears the cached release immediately.
        manifest.unlink()
        self.assertFalse(cache().found)

    def test_http_pool_reuses_keep_alive_connections_and_retries_stale_socket(self):
        connections = 0
        requests_seen = 0
        drop_next = False

        class KeepAliveHandler(BaseHTTPRequestHandler):
            protocol_version = "HTTP/1.1"

            def log_message(self, *_):
                pass

            def setup(self):
                nonlocal connections
                connections += 1
                super().setup()

            def do_GET(self):
                nonlocal requests_seen, drop_next
                if drop_next:
                    drop_next = False
                    self.close_connection = True
                    return
                requests_seen += 1
                body = json.dumps({"n": requests_seen}).encode()
                self.send_response(200)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

        upstream = ThreadingHTTPServer(("127.0.0.1", 0), KeepAliveHandler)
        threading.Thread(target=upstream.serve_forever, kwargs={"poll_interval": POLL}, daemon=True).start()
        self.addCleanup(upstream.server_close)
        self.addCleanup(upstream.shutdown)

        pool = motis.HttpPool(f"http://127.0.0.1:{upstream.server_port}")
        self.addCleanup(pool.close)

        for expected in (1, 2, 3):
            status, data, _ = pool.request("GET", "/ping", timeout=5)
            self.assertEqual((200, {"n": expected}), (status, json.loads(data)))
        self.assertEqual(1, connections)

        # Simulate a stale idle socket closed by the upstream right as the next GET is sent.
        drop_next = True
        status, data, _ = pool.request("GET", "/ping", timeout=5)
        self.assertEqual((200, {"n": 4}), (status, json.loads(data)))
        self.assertEqual(2, connections)

    def test_huge_integers_and_deeply_nested_json_return_400(self):
        huge = 10**400
        for path, payload in [
            ("/route", {"start": {"lat": huge, "lon": 7}, "destination": {"lat": 50, "lon": 7}}),
            (
                "/transit",
                {"start": {"lat": 50, "lon": huge}, "destination": {"lat": 50, "lon": 7}, "date": "2026-12-02", "time": "08:00"},
            ),
            ("/search", {"query": "Dom", "near": {"lat": huge, "lon": 7}}),
            ("/place", {"name": "Dom", "point": {"lat": 50, "lon": huge}}),
            ("/departures", {"point": {"lat": huge, "lon": 7}}),
        ]:
            with self.subTest(path=path):
                self.assertEqual((400, {"error": "invalid_request"}), self.post(payload, path))
        self.assertEqual([], self.upstream_requests)

        deep_json = ('{"a":' + "[" * 1500 + "]" * 1500 + "}").encode()
        self.assertLessEqual(len(deep_json), 4096)
        request = urllib.request.Request(self.base + "/route", deep_json, {"Content-Type": "application/json"})
        with self.assertRaises(urllib.error.HTTPError) as error:
            urllib.request.urlopen(request)
        with error.exception:
            self.assertEqual(400, error.exception.code)
            self.assertEqual({"error": "invalid_request"}, json.load(error.exception))

    def test_pole_coordinates_produce_finite_clamped_bounding_boxes(self):
        for pole in ({"lat": 90, "lon": 180}, {"lat": -90, "lon": -180}, {"lat": 90, "lon": 0}):
            with self.subTest(pole=pole):
                self.search_requests.clear()
                status, _ = self.post({"query": "Apotheke", "near": pole}, "/search")
                self.assertEqual(200, status)
                for req in self.search_requests:
                    params = urllib.parse.parse_qs(req.split("?", 1)[1])
                    if "bbox" in params:
                        west, south, east, north = map(float, params["bbox"][0].split(","))
                        self.assertTrue(all(server.math.isfinite(v) for v in (west, south, east, north)))
                        self.assertTrue(-180.0 <= west <= east <= 180.0)
                        self.assertTrue(-90.0 <= south <= north <= 90.0)

                self.search_requests.clear()
                status, _ = self.post({"name": "Nordpol", "point": pole}, "/place")
                self.assertEqual(200, status)
                params = urllib.parse.parse_qs(self.search_requests[0].split("?", 1)[1])
                west, south, east, north = map(float, params["bbox"][0].split(","))
                self.assertTrue(all(server.math.isfinite(v) for v in (west, south, east, north)))
                self.assertTrue(-180.0 <= west <= east <= 180.0)
                self.assertTrue(-90.0 <= south <= north <= 90.0)

                box = motis.around(pole, 250)
                south, west = map(float, box["min"].split(","))
                north, east = map(float, box["max"].split(","))
                self.assertTrue(all(server.math.isfinite(v) for v in (south, west, north, east)))
                self.assertTrue(-90.0 <= south <= north <= 90.0)
                self.assertTrue(-180.0 <= west <= east <= 180.0)


def encode_polyline(coordinates, precision):
    """[lon, lat] pairs in Google's polyline format, as MOTIS sends them."""
    out, last = [], (0, 0)
    for lon, lat in coordinates:
        now = (round(lat * 10**precision), round(lon * 10**precision))
        for value in (now[0] - last[0], now[1] - last[1]):
            value = ~(value << 1) if value < 0 else value << 1
            while value >= 0x20:
                out.append(chr((0x20 | (value & 0x1F)) + 63))
                value >>= 5
            out.append(chr(value + 63))
        last = now
    return "".join(out)


def motis_line(coordinates, precision=6):
    return {"points": encode_polyline(coordinates, precision), "precision": precision, "length": len(coordinates)}


def motis_itinerary(start, end, legs, transfers=0):
    return {"id": f"{start}-{end}", "startTime": start, "endTime": end, "duration": 0, "transfers": transfers, "legs": legs}


def motis_walk(start, end, frm, to, steps=()):
    return {
        "mode": "WALK",
        "startTime": start,
        "endTime": end,
        "scheduledStartTime": start,
        "scheduledEndTime": end,
        "realTime": False,
        "scheduled": True,
        "duration": 0,
        "distance": 250.0,
        "from": frm,
        "to": to,
        "legGeometry": motis_line([[frm["lon"], frm["lat"]], [to["lon"], to["lat"]]]),
        "steps": list(steps),
    }


def motis_ride(start, end, frm, to, line, mode="REGIONAL_RAIL", trip="20261202_07:12_rv_RB26", live=None, cancelled=False, stops=()):
    leg = {
        "mode": mode,
        "startTime": (live or {}).get("start", start),
        "endTime": (live or {}).get("end", end),
        "scheduledStartTime": start,
        "scheduledEndTime": end,
        "realTime": live is not None,
        "scheduled": True,
        "duration": 0,
        "from": frm,
        "to": to,
        "routeShortName": line,
        "routeLongName": f"Linie {line}",
        "headsign": "Köln Hbf",
        "tripId": trip,
        "cancelled": cancelled,
        "intermediateStops": list(stops),
        "legGeometry": motis_line([[frm["lon"], frm["lat"]], [6.98, 50.85], [to["lon"], to["lat"]]], 7),
    }
    if mode == "LONG_DISTANCE":
        leg["tripShortName"] = "ICE 512"
    return leg


START = {"name": "START", "lat": 50.72, "lon": 7.115, "vertexType": "NORMAL"}
BONN = {
    "name": "Bonn Hbf",
    "stopId": "rv_de:05314:61101:1:2",
    "lat": 50.7317,
    "lon": 7.0969,
    "track": "2",
    "scheduledTrack": "2",
    "departure": "2026-12-02T07:12:00Z",
    "scheduledDeparture": "2026-12-02T07:12:00Z",
    "vertexType": "TRANSIT",
}
KOELN = {
    "name": "Köln Hbf",
    "stopId": "rv_de:05315:11201:3:7",
    "lat": 50.943,
    "lon": 6.9589,
    "track": "7",
    "arrival": "2026-12-02T07:42:00Z",
    "scheduledArrival": "2026-12-02T07:42:00Z",
    "vertexType": "TRANSIT",
}
END = {"name": "END", "lat": 50.958, "lon": 6.973, "vertexType": "NORMAL"}
BRUEHL = {
    "name": "Brühl",
    "stopId": "rv_de:05362:12345:1:1",
    "lat": 50.83,
    "lon": 6.9,
    "arrival": "2026-12-02T07:25:00Z",
    "scheduledArrival": "2026-12-02T07:24:00Z",
    "departure": "2026-12-02T07:26:00Z",
    "scheduledDeparture": "2026-12-02T07:25:00Z",
}


class MotisTransitTest(GatewayTestCase):
    """Releases whose manifest names MOTIS plan transit there, in the answer shape the app knows."""

    def setUp(self):
        super().setUp()
        self.manifest = {
            "transitRouter": "motis",
            "osm": {"bounds": [5.8, 47.2, 15.1, 55.1]},
            "timetable": {"firstDay": "2026-11-21", "lastDay": "2026-12-21"},
            "planningAreas": {"search": "Deutschland", "bicycle": "Deutschland", "transit": "Deutschland"},
        }
        self.body = {
            "start": {"lat": 50.72, "lon": 7.115},
            "destination": {"lat": 50.958, "lon": 6.973},
            "date": "2026-12-02",
            "time": "08:00",
        }
        walk_step = {
            "relativeDirection": "LEFT",
            "distance": 120.0,
            "streetName": "Platz der Vereinten Nationen",
            "exit": "",
            "stayOn": False,
            "area": False,
            "fromLevel": 0,
            "toLevel": 0,
            "polyline": motis_line([[7.112, 50.721], [7.11, 50.725]]),
        }
        self.direct = motis_itinerary(
            "2026-12-02T07:00:00Z",
            "2026-12-02T08:27:00Z",
            [
                motis_walk("2026-12-02T07:00:00Z", "2026-12-02T07:05:00Z", START, BONN),
                motis_ride("2026-12-02T07:05:00Z", "2026-12-02T08:20:00Z", BONN, KOELN, "16", mode="TRAM", trip="20261202_07:05_nv_16"),
                motis_walk("2026-12-02T08:20:00Z", "2026-12-02T08:27:00Z", KOELN, END),
            ],
        )
        self.fast = motis_itinerary(
            "2026-12-02T07:05:00Z",
            "2026-12-02T07:50:00Z",
            [
                motis_walk("2026-12-02T07:05:00Z", "2026-12-02T07:12:00Z", START, BONN, [walk_step]),
                motis_ride("2026-12-02T07:12:00Z", "2026-12-02T07:42:00Z", BONN, KOELN, "RB26", stops=[BRUEHL]),
                motis_walk("2026-12-02T07:42:00Z", "2026-12-02T07:50:00Z", KOELN, END),
            ],
            transfers=0,
        )
        self.later = motis_itinerary(
            "2026-12-02T07:35:00Z",
            "2026-12-02T08:20:00Z",
            [
                motis_ride(
                    "2026-12-02T07:35:00Z", "2026-12-02T08:20:00Z", BONN, KOELN, "", mode="LONG_DISTANCE", trip="20261202_07:35_fv_512"
                )
            ],
        )
        self.plans = {"OFF": [self.direct, self.fast, self.later]}
        self.motis_answer = lambda path, params: (200, {"itineraries": self.plans[params["realtimeMode"]], "direct": []})

    def test_connections_come_from_motis_in_the_shape_the_app_knows(self):
        status, answer = self.post(self.body, "/transit")
        self.assertEqual(200, status)
        self.assertEqual("planned", answer["schedule"])
        # The slow direct tram leaves earlier but arrives later than the RB26, so it is not offered.
        self.assertEqual(
            [("RB26",), ("ICE 512",)],
            [tuple(leg["line"] or leg["tripName"] for leg in c["legs"] if leg["mode"] != "WALK") for c in answer["connections"]],
        )
        first = answer["connections"][0]
        self.assertEqual((1796195100000, 1796197800000, False), (first["departure"], first["arrival"], first["cancelled"]))
        walk, ride, _ = first["legs"]
        self.assertEqual(
            {
                "mode": "WALK",
                "from": None,
                "steps": [{"turn": "LEFT", "street": "Platz der Vereinten Nationen", "at": [7.112, 50.721], "meters": 120.0}],
                "departureDelay": None,
                "meters": 250.0,
            },
            {key: walk[key] for key in ("mode", "from", "steps", "departureDelay", "meters")},
        )
        self.assertNotIn("trip", walk)
        self.assertEqual(
            {
                "mode": "RAIL",
                "line": "RB26",
                "lineName": "Linie RB26",
                "headsign": "Köln Hbf",
                "from": {"name": "Bonn Hbf", "platform": "2", "id": "rv_de:05314:61101:1:2"},
                "to": {"name": "Köln Hbf", "platform": "7", "id": "rv_de:05315:11201:3:7"},
                "departureDelay": None,
                "arrivalDelay": None,
                "trip": "20261202_07:12_rv_RB26",
                "serviceDate": "2026-12-02",
                "stops": [{"name": "Brühl", "at": [6.9, 50.83], "arrival": 1796196240000, "live": False}],
            },
            {
                key: ride[key]
                for key in (
                    "mode",
                    "line",
                    "lineName",
                    "headsign",
                    "from",
                    "to",
                    "departureDelay",
                    "arrivalDelay",
                    "trip",
                    "serviceDate",
                    "stops",
                )
            },
        )
        self.assertEqual([[7.0969, 50.7317], [6.98, 50.85], [6.9589, 50.943]], ride["coordinates"])
        self.assertGreater(ride["meters"], 20000)
        path, params = self.motis_requests[0]
        self.assertEqual(
            ("/api/v6/plan", "50.72,7.115", "50.958,6.973", "2026-12-02T07:00:00Z", "false", "OFF"),
            (path, params["fromPlace"], params["toPlace"], params["time"], params["arriveBy"], params["realtimeMode"]),
        )

    def test_a_request_plans_with_the_release_it_started_with_while_activation_replaces_it(self):
        """The gateway reads the active release once per request. Activation switches the release under running requests;
        whatever the release folder says meanwhile, a request keeps the area, timetable span and rental bicycles it started with."""
        self.manifest["rental"] = {"attribution": "Leihräder: nextbike, CC0 1.0"}
        self.post({**self.body, "bicycle": "rental"}, "/transit")
        self.post({"start": self.body["start"], "destination": self.body["destination"]}, "/route")
        urllib.request.urlopen(self.base + "/status").close()
        plans, self.motis_answer = self.motis_answer, lambda path, params: (404, {})
        self.post({"trips": [{"trip": "a", "serviceDate": "2026-12-02", "from": "b", "to": "c"}] * 3}, "/trips")
        self.assertEqual(4, self.release_loads)
        # The second look would find no release at all; the request never takes it.
        self.motis_answer, looks = plans, iter([Release(self.manifest)])
        self.gateway.release = lambda: next(looks, Release(None))
        status, answer = self.post({**self.body, "bicycle": "rental"}, "/transit")
        self.assertEqual(200, status)
        self.assertTrue(answer["connections"])

    def test_line_colours_from_the_timetable_reach_the_app_and_anything_else_is_left_out(self):
        coloured = motis_ride("2026-12-02T07:05:00Z", "2026-12-02T07:50:00Z", BONN, KOELN, "RB48") | {
            "routeColor": "FF6418",
            "routeTextColor": "#000000",
        }
        odd = motis_ride("2026-12-02T07:10:00Z", "2026-12-02T07:55:00Z", BONN, KOELN, "RE5") | {
            "routeColor": "rot",
            "routeTextColor": "12345",
        }
        self.plans["OFF"] = [
            motis_itinerary("2026-12-02T07:05:00Z", "2026-12-02T07:50:00Z", [coloured]),
            motis_itinerary("2026-12-02T07:10:00Z", "2026-12-02T07:55:00Z", [odd]),
        ]
        status, answer = self.post(self.body, "/transit")
        self.assertEqual(200, status)
        self.assertEqual(
            [("RB48", "#ff6418", "#000000"), ("RE5", None, None)],
            [(leg["line"], leg["color"], leg["textColor"]) for c in answer["connections"] for leg in c["legs"]],
        )

    def test_a_walk_has_no_line_colour(self):
        status, answer = self.post(self.body, "/transit")
        self.assertEqual(200, status)
        self.assertNotIn("color", answer["connections"][0]["legs"][0])

    def test_a_transfer_walk_drawn_as_a_clear_detour_is_drawn_straight_between_the_stops(self):
        """Measured at Bonn Hbf on 3.12.2026: gtfs.de puts the underground Stadtbahn on the DB station's point, MOTIS times the
        transfer to the ZOB with the station's 2 minutes but draws 526 m along the tracks to the Kaiserplatz and back."""
        tram_stop = {
            "name": "Bonn Hbf",
            "stopId": "nv_1ku8",
            "parentId": "nv_babd",
            "lat": 50.73201,
            "lon": 7.097136,
            "level": 0.0,
            "vertexType": "TRANSIT",
        }
        zob = {
            "name": "Bonn Hbf",
            "stopId": "nv_awz1",
            "parentId": "nv_babd",
            "lat": 50.73217,
            "lon": 7.099098,
            "level": 0.0,
            "vertexType": "TRANSIT",
        }
        detour = [[7.09716, 50.73204], [7.100326, 50.731035], [7.100459, 50.731802], [7.099908, 50.73202], [7.099104, 50.732182]]
        walk = motis_walk(
            "2026-12-02T07:24:00Z",
            "2026-12-02T07:26:00Z",
            tram_stop,
            zob,
            [
                {
                    "relativeDirection": "CONTINUE",
                    "distance": 307.0,
                    "fromLevel": 0,
                    "toLevel": 0,
                    "streetName": "",
                    "area": False,
                    "polyline": motis_line(detour[:2]),
                }
            ],
        )
        walk |= {"distance": 526.0, "legGeometry": motis_line(detour)}
        tram = motis_ride("2026-12-02T07:22:00Z", "2026-12-02T07:24:00Z", BONN, tram_stop, "18", mode="TRAM", trip="20261202_07:22_nv_18")
        bus = motis_ride("2026-12-02T07:26:00Z", "2026-12-02T07:43:00Z", zob, KOELN, "603", mode="BUS", trip="20261202_07:26_nv_603")
        self.plans["OFF"] = [motis_itinerary("2026-12-02T07:22:00Z", "2026-12-02T07:43:00Z", [tram, walk, bus], transfers=1)]
        status, answer = self.post(self.body, "/transit")
        self.assertEqual(200, status)
        transfer = answer["connections"][0]["legs"][1]
        self.assertEqual(
            ("WALK", [[7.097136, 50.73201], [7.099098, 50.73217]], 139.0, []),
            (transfer["mode"], transfer["coordinates"], transfer["meters"], transfer["steps"]),
        )
        self.assertEqual((1796196240000, 1796196360000), (transfer["departure"], transfer["arrival"]))
        # A way through the station that is longer than the straight line but no detour stays as MOTIS found it, and so do the walks
        # to the first and from the last stop, however long.
        walk |= {"distance": 330.0}
        status, answer = self.post(self.body, "/transit")
        self.assertEqual(
            (detour, 330.0), (answer["connections"][0]["legs"][1]["coordinates"], answer["connections"][0]["legs"][1]["meters"])
        )
        self.plans["OFF"] = [self.fast]
        self.fast["legs"][0] |= {"distance": 5000.0}
        status, answer = self.post(self.body, "/transit")
        self.assertEqual(5000.0, answer["connections"][0]["legs"][0]["meters"])
        self.assertEqual(1, len(answer["connections"][0]["legs"][0]["steps"]))

    def test_a_train_says_whether_it_is_long_distance_regional_or_s_bahn_and_other_rides_do_not(self):
        named = [
            ("", "LONG_DISTANCE"),
            ("ICE 42", "REGIONAL_RAIL"),
            ("IC 55", "REGIONAL_RAIL"),
            ("RE5", "REGIONAL_RAIL"),
            ("S12", "REGIONAL_RAIL"),
            ("S 8", "REGIONAL_RAIL"),
            ("RE5", "SUBURBAN"),
            ("SB25", "BUS"),
            ("SEV", "REGIONAL_RAIL"),
        ]

        def at(minute):
            return f"2026-12-02T07:{minute:02d}:00Z"

        rides = [motis_ride(at(5 * i), at(5 * i + 4), BONN, KOELN, line, mode=mode) for i, (line, mode) in enumerate(named)]
        self.plans["OFF"] = [motis_itinerary(at(0), at(44), rides, transfers=len(rides) - 1)]
        status, answer = self.post(self.body, "/transit")
        self.assertEqual(200, status)
        legs = answer["connections"][0]["legs"]
        self.assertEqual(
            ["LONG_DISTANCE", "LONG_DISTANCE", "LONG_DISTANCE", "REGIONAL", "SUBURBAN", "SUBURBAN", "SUBURBAN", None, "REGIONAL"],
            [leg.get("service") for leg in legs],
        )
        self.assertNotIn("service", legs[7])

    def test_latest_arrival_keeps_the_last_three_and_local_time_follows_summer_time(self):
        self.body |= {"arriveBy": True, "date": "2026-12-03"}
        extra = [
            motis_itinerary(
                f"2026-12-03T0{h}:00:00Z",
                f"2026-12-03T0{h}:30:00Z",
                [motis_ride(f"2026-12-03T0{h}:00:00Z", f"2026-12-03T0{h}:30:00Z", BONN, KOELN, f"RE{h}")],
            )
            for h in range(4, 8)
        ]
        self.plans["OFF"] = extra
        _status, answer = self.post(self.body, "/transit")
        self.assertEqual(["RE5", "RE6", "RE7"], [c["legs"][0]["line"] for c in answer["connections"]])
        self.assertEqual("true", self.motis_requests[0][1]["arriveBy"])
        self.assertEqual("2026-12-03T07:00:00Z", self.motis_requests[0][1]["time"])
        self.assertEqual("2026-07-01T06:00:00Z", motis.motis_time("2026-07-01", "08:00"))

    def test_regional_only_leaves_long_distance_trains_out_of_motis_search_also_for_bike_and_ride(self):
        def status():
            return json.load(urllib.request.urlopen(self.base + "/status"))["release"]["regionalOnly"]

        # gtfs.de marks no train as long distance; a release whose build did not mark them cannot leave them out.
        self.assertFalse(status())
        self.assertEqual((422, {"error": "regional_unavailable"}), self.post({**self.body, "regionalOnly": True}, "/transit"))
        self.assertEqual([], self.motis_requests)
        self.manifest["timetable"]["feeds"] = {
            "fv": {"longDistanceRoutes": 103},
            "rv": {"longDistanceRoutes": 50},
            "nv": {"longDistanceRoutes": 0},
        }
        self.assertTrue(status())
        self.assertEqual(200, self.post({**self.body, "regionalOnly": True}, "/transit")[0])
        self.post({**self.body, "regionalOnly": True, "bicycle": "park"}, "/transit")
        self.post({**self.body, "regionalOnly": False}, "/transit")
        modes = [params.get("transitModes") for _, params in self.motis_requests]
        self.assertEqual([motis.REGIONAL_MODES, motis.REGIONAL_MODES, None], modes)
        self.assertEqual("BIKE", self.motis_requests[1][1]["preTransitModes"])
        # Every transit mode the gateway itself knows from MOTIS but the long-distance ones, so no local ride drops out.
        long_distance = {"HIGHSPEED_RAIL", "LONG_DISTANCE", "NIGHT_RAIL", "COACH", "RAIL", "TRANSIT", "AIRPLANE"}
        self.assertEqual(
            set(motis.MOTIS_MODES) - long_distance - {"WALK", "BIKE", "RENTAL"}, set(motis.REGIONAL_MODES.split(",")) - {"OTHER"}
        )
        for wrong in ("true", 1, None):
            self.assertEqual((400, {"error": "invalid_request"}), self.post({**self.body, "regionalOnly": wrong}, "/transit"))

    def test_area_and_timetable_span_come_from_the_manifest_and_failures_stay_generic(self):
        vienna = {**self.body, "destination": {"lat": 48.2, "lon": 16.37}}
        self.assertEqual((422, {"error": "outside_area", "points": ["destination"], "area": "Deutschland"}), self.post(vienna, "/transit"))
        self.assertEqual(
            (422, {"error": "outside_schedule", "serviceDays": ["2026-11-21", "2026-12-21"]}),
            self.post({**self.body, "date": "2027-03-03"}, "/transit"),
        )
        self.assertEqual([], self.motis_requests)
        self.plans["OFF"] = []
        self.assertEqual((422, {"error": "no_connection"}), self.post(self.body, "/transit"))
        self.motis_answer = lambda path, params: (500, {"error": "PRIVATE_SENTINEL"})
        self.assertEqual((502, {"error": "routing_unavailable"}), self.post(self.body, "/transit"))
        self.motis_answer = lambda path, params: (200, {"itineraries": [motis_itinerary("x", "y", [])]})
        self.assertEqual((502, {"error": "routing_unavailable"}), self.post(self.body, "/transit"))

    def test_live_delays_and_cancelled_trips_shown_next_to_the_running_ones(self):
        self.realtime_status = {"fresh": True}
        delayed = motis_ride(
            "2026-12-02T07:12:00Z",
            "2026-12-02T07:42:00Z",
            BONN,
            KOELN,
            "RB26",
            live={"start": "2026-12-02T07:15:00Z", "end": "2026-12-02T07:44:00Z"},
            stops=[BRUEHL],
        )
        cancelled = motis_ride(
            "2026-12-02T07:20:00Z", "2026-12-02T07:48:00Z", BONN, KOELN, "RE5", trip="20261202_07:20_rv_RE5", live={}, cancelled=True
        )
        running = motis_itinerary("2026-12-02T07:15:00Z", "2026-12-02T07:44:00Z", [delayed])
        self.plans = {
            "REALTIME_ANNOTATION_ONLY": [motis_itinerary("2026-12-02T07:20:00Z", "2026-12-02T07:48:00Z", [cancelled]), running, self.later],
            "REALTIME": [running, self.later],
        }
        _status, answer = self.post(self.body, "/transit")
        self.assertEqual("realtime", answer["schedule"])
        self.assertEqual(
            [("RB26", False), ("RE5", True), (None, False)], [(c["legs"][0]["line"], c["cancelled"]) for c in answer["connections"]]
        )
        ride = answer["connections"][0]["legs"][0]
        self.assertEqual((180, 120), (ride["departureDelay"], ride["arrivalDelay"]))
        self.assertEqual([{"name": "Brühl", "at": [6.9, 50.83], "arrival": 1796196300000, "live": True}], ride["stops"])
        self.assertEqual(["REALTIME", "REALTIME_ANNOTATION_ONLY"], sorted(params["realtimeMode"] for _, params in self.motis_requests))

    def test_a_late_train_moves_the_whole_connection_and_its_place_in_the_list(self):
        """Annotated, MOTIS keeps the planned times on the connection while the ride is late; what the app shows comes from the running
        timetable. Planned, the IC arrives first; running 26 minutes late, the RB26 is faster and the IC is listed after it."""
        self.realtime_status = {"fresh": True}

        def ic(live):
            return motis_ride(
                "2026-12-02T07:10:00Z",
                "2026-12-02T07:31:00Z",
                BONN,
                KOELN,
                "",
                mode="LONG_DISTANCE",
                trip="20261202_07:10_fv_IC55",
                live=live,
            )

        rb = motis_ride("2026-12-02T07:12:00Z", "2026-12-02T07:42:00Z", BONN, KOELN, "RB26", live={})
        late = {"start": "2026-12-02T07:36:00Z", "end": "2026-12-02T07:56:00Z"}
        self.plans = {
            "REALTIME_ANNOTATION_ONLY": [
                motis_itinerary("2026-12-02T07:10:00Z", "2026-12-02T07:31:00Z", [ic(late)]),
                motis_itinerary("2026-12-02T07:12:00Z", "2026-12-02T07:42:00Z", [rb]),
            ],
            "REALTIME": [
                motis_itinerary("2026-12-02T07:12:00Z", "2026-12-02T07:42:00Z", [rb]),
                motis_itinerary("2026-12-02T07:36:00Z", "2026-12-02T07:56:00Z", [ic(late)]),
            ],
        }
        status, answer = self.post(self.body, "/transit")
        self.assertEqual(200, status)
        shown = [
            (c["legs"][0]["line"] or c["legs"][0]["tripName"], c["departure"], c["arrival"], c["legs"][0]["departureDelay"])
            for c in answer["connections"]
        ]
        self.assertEqual([("RB26", 1796195520000, 1796197320000, 0), ("ICE 512", 1796196960000, 1796198160000, 1560)], shown)
        self.assertFalse(any(c["cancelled"] for c in answer["connections"]))

    def test_bike_and_ride_asks_motis_to_cycle_to_the_first_stop_and_keeps_the_limits(self):
        cycled = {**motis_walk("2026-12-02T07:00:00Z", "2026-12-02T07:12:00Z", START, BONN), "mode": "BIKE", "distance": 3200.0}
        self.plans["OFF"] = [
            motis_itinerary(
                "2026-12-02T07:00:00Z",
                "2026-12-02T07:50:00Z",
                [
                    cycled,
                    motis_ride("2026-12-02T07:12:00Z", "2026-12-02T07:42:00Z", BONN, KOELN, "RB26"),
                    motis_walk("2026-12-02T07:42:00Z", "2026-12-02T07:50:00Z", KOELN, END),
                ],
            )
        ]
        status, answer = self.post({**self.body, "bicycle": "park"}, "/transit")
        self.assertEqual(200, status)
        bicycle, ride, walk = answer["connections"][0]["legs"]
        self.assertEqual(
            ("BICYCLE", "Bonn Hbf", 3200.0, None), (bicycle["mode"], bicycle["to"]["name"], bicycle["meters"], bicycle["departureDelay"])
        )
        self.assertNotIn("trip", bicycle)
        self.assertEqual(("RAIL", "WALK"), (ride["mode"], walk["mode"]))
        params = self.motis_requests[-1][1]
        self.assertEqual(("BIKE", "1800", "1800"), (params["preTransitModes"], params["maxPreTransitTime"], params["maxPostTransitTime"]))
        # Without the bicycle the walk to the stop stays MOTIS' default.
        self.post(self.body, "/transit")
        self.assertNotIn("preTransitModes", self.motis_requests[-1][1])
        # The same limits as on foot, judged before MOTIS is asked.
        asked = len(self.motis_requests)
        vienna = {**self.body, "bicycle": "park", "destination": {"lat": 48.2, "lon": 16.37}}
        self.assertEqual((422, {"error": "outside_area", "points": ["destination"], "area": "Deutschland"}), self.post(vienna, "/transit"))
        self.assertEqual(
            (422, {"error": "outside_schedule", "serviceDays": ["2026-11-21", "2026-12-21"]}),
            self.post({**self.body, "bicycle": "park", "date": "2027-03-03"}, "/transit"),
        )
        self.assertEqual(asked, len(self.motis_requests))
        self.plans["OFF"] = []
        self.assertEqual((422, {"error": "no_connection"}), self.post({**self.body, "bicycle": "park"}, "/transit"))

    def test_bike_and_ride_leaves_out_connections_that_take_longer_than_cycling_the_whole_way(self):
        """Köln Neustadt-Süd → Hbf: 350 m by bicycle, the 12 north and the 16 back took longer than cycling there."""

        def cycled(start, end, meters):
            return {**motis_walk(start, end, START, END), "mode": "BIKE", "distance": meters}

        def bike_and_ride(start, end):
            return motis_itinerary(
                start,
                end,
                [
                    {**motis_walk(start, "2026-12-02T07:05:00Z", START, BONN), "mode": "BIKE"},
                    motis_ride("2026-12-02T07:05:00Z", end, BONN, KOELN, "RB26"),
                ],
            )

        quick, slow, slower = (
            bike_and_ride("2026-12-02T07:00:00Z", "2026-12-02T07:29:00Z"),
            bike_and_ride("2026-12-02T07:00:00Z", "2026-12-02T07:30:00Z"),
            bike_and_ride("2026-12-02T07:00:00Z", "2026-12-02T07:45:00Z"),
        )
        whole_way = [
            motis_itinerary(
                "2026-12-02T07:00:00Z", "2026-12-02T07:40:00Z", [cycled("2026-12-02T07:00:00Z", "2026-12-02T07:40:00Z", 9100.4)]
            ),
            motis_itinerary(
                "2026-12-02T07:00:00Z", "2026-12-02T07:30:00Z", [cycled("2026-12-02T07:00:00Z", "2026-12-02T07:30:00Z", 9800.0)]
            ),
            {"legs": "kaputt"},
            motis_itinerary(
                "2026-12-02T07:00:00Z", "2026-12-02T07:20:00Z", [motis_walk("2026-12-02T07:00:00Z", "2026-12-02T07:20:00Z", START, END)]
            ),
        ]
        self.motis_answer = lambda path, params: (200, {"itineraries": self.plans[params["realtimeMode"]], "direct": whole_way})
        self.plans["OFF"] = [quick, slow, slower]
        status, answer = self.post({**self.body, "bicycle": "park"}, "/transit")
        self.assertEqual(200, status)
        self.assertEqual([1796196540000], [c["arrival"] for c in answer["connections"]])
        # MOTIS 2.11.4 calls the mode BIKE; "BICYCLE" is refused with 400.
        self.assertEqual("BIKE", self.motis_requests[-1][1]["directModes"])
        # Nothing quicker than the bicycle: the app can say so instead of "no connection".
        self.plans["OFF"] = [slow, slower]
        self.assertEqual(
            (422, {"error": "cycling_faster", "cycling": {"seconds": 1800, "meters": 9800}}),
            self.post({**self.body, "bicycle": "park"}, "/transit"),
        )
        # Live, the cancelled ones that take longer are not listed either.
        self.realtime_status = {"fresh": True}
        self.plans |= {
            "REALTIME": [quick],
            "REALTIME_ANNOTATION_ONLY": [quick, {**slow, "legs": [slow["legs"][0], {**slow["legs"][1], "cancelled": True}]}],
        }
        status, answer = self.post({**self.body, "bicycle": "park"}, "/transit")
        self.assertEqual([(1796196540000, False)], [(c["arrival"], c["cancelled"]) for c in answer["connections"]])
        # Without the bicycle MOTIS plans no ride by bicycle and nothing is left out.
        self.realtime_status = {"fresh": False}
        self.plans["OFF"] = [slow]
        status, answer = self.post(self.body, "/transit")
        self.assertEqual((200, [1796196600000]), (status, [c["arrival"] for c in answer["connections"]]))
        self.assertNotIn("directModes", self.motis_requests[-1][1])

    def rental_release(self):
        self.manifest["rental"] = {"providers": ["nextbike"], "attribution": "Leihräder: nextbike, CC0 1.0"}

    def test_rental_bicycles_take_the_rider_to_the_first_stop_and_from_the_last_one(self):
        """MOTIS picks the rental bicycle up at a station and leaves it at another one; the app gets a bicycle leg with its rental."""
        self.rental_release()
        station = {"name": "KVB Hauptverwaltung", "lat": 50.9388, "lon": 6.9063, "vertexType": "BIKESHARE"}
        rented = {
            **motis_walk("2026-12-02T07:03:00Z", "2026-12-02T07:10:00Z", station, BONN),
            "mode": "RENTAL",
            "distance": 1900.0,
            "rental": {
                "providerId": "nextbike:nextbike_kg",
                "providerGroupId": "nextbike:nextbike_kg",
                "systemId": "nextbike_kg",
                "systemName": "KVB Rad",
                "url": "https://www.kvb-rad.de/",
                "fromStationName": "KVB Hauptverwaltung",
                "toStationName": "Bonn Hbf Süd",
                "rentalUriAndroid": "https://app.nextbike.net/station?id=430479",
                "rentalUriWeb": "https://nxtb.it/p/430479",
                "formFactor": "BICYCLE",
                "propulsionType": "HUMAN",
                "returnConstraint": "ANY_STATION",
            },
        }
        self.plans["OFF"] = [
            motis_itinerary(
                "2026-12-02T07:00:00Z",
                "2026-12-02T07:50:00Z",
                [
                    motis_walk("2026-12-02T07:00:00Z", "2026-12-02T07:03:00Z", START, station),
                    rented,
                    motis_ride("2026-12-02T07:12:00Z", "2026-12-02T07:42:00Z", BONN, KOELN, "RB26"),
                    motis_walk("2026-12-02T07:42:00Z", "2026-12-02T07:50:00Z", KOELN, END),
                ],
            )
        ]
        status, answer = self.post({**self.body, "bicycle": "rental"}, "/transit")
        self.assertEqual(200, status)
        walk, bicycle, ride, _ = answer["connections"][0]["legs"]
        self.assertEqual(
            ("WALK", None, "BICYCLE", 1900.0, "RAIL"), (walk["mode"], walk.get("rental"), bicycle["mode"], bicycle["meters"], ride["mode"])
        )
        self.assertEqual(
            {
                "system": "KVB Rad",
                "pickUp": "KVB Hauptverwaltung",
                "dropOff": "Bonn Hbf Süd",
                "electric": False,
                "returnTo": "station",
                "link": "https://nxtb.it/p/430479",
            },
            bicycle["rental"],
        )
        self.assertNotIn("trip", bicycle)
        self.assertNotIn("rental", ride)
        # Asked once with the rental bicycle at the start and once at the destination; both answered the same here, and the
        # connection is listed once.
        self.assertEqual(1, len(answer["connections"]))
        plans = [params for path, params in self.motis_requests if path == "/api/v6/plan"]
        self.assertEqual(
            [("WALK", "WALK,RENTAL"), ("WALK,RENTAL", "WALK")], sorted((p["preTransitModes"], p["postTransitModes"]) for p in plans)
        )
        for params in plans:
            self.assertEqual(
                ("BICYCLE", "BICYCLE", "1200", "1200"),
                (
                    params["preTransitRentalFormFactors"],
                    params["postTransitRentalFormFactors"],
                    params["maxPreTransitTime"],
                    params["maxPostTransitTime"],
                ),
            )
        # Bonn to Köln is too far for the whole way by rental bicycle within MOTIS' 30 minutes, so it is not asked.
        self.assertFalse(any("directModes" in p for p in plans))

    def test_a_rental_bicycle_and_a_ride_no_quicker_than_the_rental_bicycle_alone_are_no_offer(self):
        """A 19-minute rental ride to a stop past the destination, a minute by bus and a walk back took 26 minutes, while the
        rental bicycle alone took 19. Such connections are left out and the ride with the rental bicycle alone
        comes along; a connection with a rental bicycle that is quicker than it stays."""
        self.rental_release()
        bike = {"name": "welo", "lat": 50.7379, "lon": 7.0826, "vertexType": "BIKESHARE"}
        past = {"name": "Bonn Beuel Bahnhof", "lat": 50.7386, "lon": 7.1253, "stopId": "nv_1"}
        back = {"name": "Bonn Beuel Rathaus", "lat": 50.7368, "lon": 7.1187, "stopId": "nv_2"}

        def rented(start, end, frm, to):
            return {
                **motis_walk(start, end, frm, to),
                "mode": "RENTAL",
                "distance": 4400.0,
                "rental": {"systemName": "welo", "formFactor": "BICYCLE", "propulsionType": "HUMAN", "returnConstraint": "NONE"},
            }

        detour = motis_itinerary(
            "2026-12-02T07:00:00Z",
            "2026-12-02T07:26:00Z",
            [
                motis_walk("2026-12-02T07:00:00Z", "2026-12-02T07:01:00Z", START, bike),
                rented("2026-12-02T07:01:00Z", "2026-12-02T07:19:00Z", bike, past),
                motis_ride("2026-12-02T07:20:00Z", "2026-12-02T07:21:00Z", past, back, "529", mode="BUS", trip="20261202_529"),
                motis_walk("2026-12-02T07:21:00Z", "2026-12-02T07:26:00Z", back, END),
            ],
        )
        same = motis_itinerary(
            "2026-12-02T07:05:00Z",
            "2026-12-02T07:24:00Z",
            [
                motis_walk("2026-12-02T07:05:00Z", "2026-12-02T07:10:00Z", START, BONN),
                motis_ride("2026-12-02T07:10:00Z", "2026-12-02T07:12:00Z", BONN, past, "537", mode="BUS", trip="20261202_537"),
                rented("2026-12-02T07:12:00Z", "2026-12-02T07:24:00Z", past, END),
            ],
        )
        quick = motis_itinerary(
            "2026-12-02T07:10:00Z",
            "2026-12-02T07:24:00Z",
            [
                motis_walk("2026-12-02T07:10:00Z", "2026-12-02T07:11:00Z", START, bike),
                rented("2026-12-02T07:11:00Z", "2026-12-02T07:15:00Z", bike, BONN),
                motis_ride("2026-12-02T07:16:00Z", "2026-12-02T07:21:00Z", BONN, KOELN, "RB26"),
                motis_walk("2026-12-02T07:21:00Z", "2026-12-02T07:24:00Z", KOELN, END),
            ],
        )
        alone = motis_itinerary(
            "2026-12-02T07:00:00Z",
            "2026-12-02T07:19:00Z",
            [
                motis_walk("2026-12-02T07:00:00Z", "2026-12-02T07:01:00Z", START, bike),
                rented("2026-12-02T07:01:00Z", "2026-12-02T07:18:00Z", bike, END),
                motis_walk("2026-12-02T07:18:00Z", "2026-12-02T07:19:00Z", END, END),
            ],
        )
        on_foot = motis_itinerary(
            "2026-12-02T07:00:00Z", "2026-12-02T07:16:00Z", [motis_walk("2026-12-02T07:00:00Z", "2026-12-02T07:16:00Z", START, END)]
        )
        slower_alone = {**alone, "endTime": "2026-12-02T07:30:00Z"}

        def answer(path, params):
            if params.get("directModes") == "RENTAL":
                # MOTIS also plans on foot to the stops there; those connections are already in the list on foot.
                return 200, {
                    "itineraries": [
                        motis_itinerary(
                            "2026-12-02T07:00:00Z",
                            "2026-12-02T07:30:00Z",
                            [
                                motis_walk("2026-12-02T07:00:00Z", "2026-12-02T07:10:00Z", START, BONN),
                                motis_ride("2026-12-02T07:10:00Z", "2026-12-02T07:25:00Z", BONN, KOELN, "RE5"),
                                motis_walk("2026-12-02T07:25:00Z", "2026-12-02T07:30:00Z", KOELN, END),
                            ],
                        )
                    ],
                    "direct": [slower_alone, on_foot, alone],
                }
            return 200, {"itineraries": [detour, quick] if params["preTransitModes"] == "WALK,RENTAL" else [same], "direct": []}

        self.motis_answer = answer
        # 4 km apart, as in Bonn.
        near = {**self.body, "destination": {"lat": 50.70, "lon": 7.07}, "bicycle": "rental"}
        status, answer = self.post(near, "/transit")
        self.assertEqual(200, status)
        plans = [params for path, params in self.motis_requests if path == "/api/v6/plan"]
        self.assertEqual(
            [
                ("WALK", "WALK", "RENTAL", "BICYCLE", "1800"),
                ("WALK", "WALK,RENTAL", None, None, None),
                ("WALK,RENTAL", "WALK", None, None, None),
            ],
            sorted(
                (
                    p["preTransitModes"],
                    p["postTransitModes"],
                    p.get("directModes"),
                    p.get("directRentalFormFactors"),
                    p.get("maxDirectTime"),
                )
                for p in plans
            ),
        )
        shown = [[(leg["mode"], leg["line"]) for leg in c["legs"] if leg["mode"] != "WALK"] for c in answer["connections"]]
        # The 26- and the 19-minute connections with a bus are no quicker than 19 minutes by rental bicycle; the way on foot is not
        # a rental offer; the quickest ride with the rental bicycle alone comes along beside the quicker connection with the RB26.
        self.assertEqual([[("BICYCLE", None)], [("BICYCLE", None), ("RAIL", "RB26")]], shown)
        alone_shown = answer["connections"][0]
        self.assertEqual((1796194800000, 1796195940000), (alone_shown["departure"], alone_shown["arrival"]))
        self.assertEqual("welo", alone_shown["legs"][1]["rental"]["system"])
        # Without a ride by rental bicycle alone nothing is left out.
        self.motis_answer = lambda path, params: (
            200,
            {"itineraries": [detour] if params["preTransitModes"] == "WALK,RENTAL" else [], "direct": [on_foot]},
        )
        status, answer = self.post(near, "/transit")
        self.assertEqual(
            (200, [["BICYCLE", "BUS"]]),
            (status, [[leg["mode"] for leg in c["legs"] if leg["mode"] != "WALK"] for c in answer["connections"]]),
        )

    def test_with_live_data_rental_bicycles_are_asked_for_once_as_the_timetable_runs(self):
        """With rentals MOTIS takes seconds (median 3.7 s); the suggestion needs no cancelled trips, the list on foot shows them."""
        self.rental_release()
        self.realtime_status = {"fresh": True}
        self.plans["REALTIME"] = [
            motis_itinerary(
                "2026-12-02T07:00:00Z",
                "2026-12-02T07:40:00Z",
                [
                    motis_walk("2026-12-02T07:00:00Z", "2026-12-02T07:05:00Z", START, BONN),
                    motis_ride("2026-12-02T07:05:00Z", "2026-12-02T07:35:00Z", BONN, KOELN, "RB26"),
                    motis_walk("2026-12-02T07:35:00Z", "2026-12-02T07:40:00Z", KOELN, END),
                ],
            )
        ]
        status, answer = self.post({**self.body, "bicycle": "rental"}, "/transit")
        self.assertEqual((200, "realtime"), (status, answer["schedule"]))
        self.assertEqual(
            ["REALTIME", "REALTIME"], [params["realtimeMode"] for path, params in self.motis_requests if path == "/api/v6/plan"]
        )
        self.motis_requests.clear()
        self.plans["REALTIME_ANNOTATION_ONLY"] = []
        self.assertEqual(200, self.post(self.body, "/transit")[0])
        self.assertEqual(
            {"REALTIME", "REALTIME_ANNOTATION_ONLY"},
            {params["realtimeMode"] for path, params in self.motis_requests if path == "/api/v6/plan"},
        )

    def test_rental_bicycles_start_at_a_chosen_station_like_on_foot(self):
        """Unlike the own bicycle, nothing is brought along: from a chosen station the trains leave at once."""
        self.rental_release()
        self.motis_answer = lambda path, params: (
            (200, [{"stopId": "rv_x", "lat": 50.72, "lon": 7.115, "modes": ["REGIONAL_RAIL"]}])
            if path == "/api/v6/map/stops"
            else (200, {"itineraries": [self.fast], "direct": []})
        )
        status, _answer = self.post({**self.body, "bicycle": "rental", "start": {**self.body["start"], "station": True}}, "/transit")
        self.assertEqual(200, status)
        self.assertEqual("rv_x", self.motis_requests[-1][1]["fromPlace"])
        # MOTIS rents only from a point, so one plan with the rental bicycle at the destination does it.
        plans = [params for path, params in self.motis_requests if path == "/api/v6/plan"]
        self.assertEqual([("WALK,RENTAL", "WALK,RENTAL")], [(p["preTransitModes"], p["postTransitModes"]) for p in plans])

    def test_rental_bicycles_at_the_start_and_at_the_destination_are_asked_for_at_once(self):
        """MOTIS prepares both sides one after the other, seconds each in Berlin; asked apart and at once, the slower side counts."""
        self.rental_release()
        at_start = motis_itinerary(
            "2026-12-02T07:00:00Z",
            "2026-12-02T07:40:00Z",
            [
                motis_walk("2026-12-02T07:00:00Z", "2026-12-02T07:05:00Z", START, BONN),
                motis_ride("2026-12-02T07:05:00Z", "2026-12-02T07:35:00Z", BONN, KOELN, "RB26"),
                motis_walk("2026-12-02T07:35:00Z", "2026-12-02T07:40:00Z", KOELN, END),
            ],
        )
        at_destination = motis_itinerary(
            "2026-12-02T07:10:00Z",
            "2026-12-02T07:45:00Z",
            [
                motis_walk("2026-12-02T07:10:00Z", "2026-12-02T07:15:00Z", START, BONN),
                motis_ride("2026-12-02T07:15:00Z", "2026-12-02T07:40:00Z", BONN, KOELN, "RE5"),
                motis_walk("2026-12-02T07:40:00Z", "2026-12-02T07:45:00Z", KOELN, END),
            ],
        )
        both_asked = threading.Barrier(2, timeout=10)  # Bonn to Köln: too far for the whole way by rental bicycle

        def answer(path, params):
            # Only answered once the other side has been asked too: one after the other, this would time out.
            both_asked.wait()
            return 200, {"itineraries": [at_start if params["postTransitModes"] == "WALK" else at_destination], "direct": []}

        self.motis_answer = answer
        status, answer = self.post({**self.body, "bicycle": "rental"}, "/transit")
        self.assertEqual(200, status)
        self.assertEqual(["RB26", "RE5"], [c["legs"][1]["line"] for c in answer["connections"]])

    def test_rental_bicycles_only_where_the_release_reads_them(self):
        asked = len(self.motis_requests)
        self.assertEqual((422, {"error": "rental_unavailable"}), self.post({**self.body, "bicycle": "rental"}, "/transit"))
        self.assertEqual(asked, len(self.motis_requests))

        def status():
            return json.load(urllib.request.urlopen(self.base + "/status"))["release"]

        self.assertNotIn("rental", status())
        self.rental_release()
        self.assertEqual({"attribution": "Leihräder: nextbike, CC0 1.0"}, status()["rental"])
        self.assertEqual(200, self.post({**self.body, "bicycle": "rental"}, "/transit")[0])

    def test_only_plain_https_links_of_a_rental_reach_the_app(self):
        for link, kept in [
            ("https://nxtb.it/p/430479", "https://nxtb.it/p/430479"),
            ("nextbike://station?id=1", None),
            ("http://nxtb.it/p/1", None),
            ("javascript:alert(1)", None),
            ("https://user:pw@nxtb.it/p/1", None),
            ("https://" + "x" * 600, None),
            (None, None),
            (7, None),
        ]:
            with self.subTest(link=link):
                self.assertEqual(kept, motis.https_link(link))
        self.assertEqual(
            {"system": "KVB Rad", "pickUp": None, "dropOff": None, "electric": True, "returnTo": None, "link": "https://www.kvb-rad.de/"},
            motis.motis_rental(
                {
                    "systemName": "KVB Rad",
                    "url": "https://www.kvb-rad.de/",
                    "rentalUriWeb": "nextbike://x",
                    "propulsionType": "ELECTRIC_ASSIST",
                    "returnConstraint": "NONE",
                    "fromStationName": " ",
                }
            ),
        )
        self.assertEqual(
            {"system": None, "pickUp": None, "dropOff": None, "electric": False, "returnTo": None, "link": None}, motis.motis_rental(None)
        )

    def test_bike_and_ride_without_a_ride_by_bicycle_alone_keeps_every_connection(self):
        """MOTIS plans the whole way by bicycle only up to its direct limit; beyond it every connection stays."""
        self.plans["OFF"] = [self.fast, self.later]
        status, answer = self.post({**self.body, "bicycle": "park"}, "/transit")
        self.assertEqual((200, 2), (status, len(answer["connections"])))
        self.plans["OFF"] = []
        self.assertEqual((422, {"error": "no_connection"}), self.post({**self.body, "bicycle": "park"}, "/transit"))

    def test_a_stop_named_like_its_town_is_named_once(self):
        """gtfs.de joins town and stop, so the 16 to Wesseling read "Wesseling Wesseling"; counts from the nv feed of 26.11."""
        for raw, shown in [
            ("Wesseling Wesseling", "Wesseling"),
            ("Erkrath Erkrath S", "Erkrath S"),
            ("Eschwege Eschwege Stadtbahnhof", "Eschwege Stadtbahnhof"),
            ("Cadenberge Cadenberge, Bahnhof", "Cadenberge, Bahnhof"),
            ("Ochsenfurt Ochsenfurt/Bahnhof", "Ochsenfurt/Bahnhof"),
            ("Köln Volkhoven/Weiler Weiler", "Köln Volkhoven/Weiler"),
            ("Alheim Erdpenhausen Erdpenhausen", "Alheim Erdpenhausen"),
            ("StadtBus L ü b b e c k e", "StadtBus L ü b b e c k e"),
            ("Baden-Baden Bf", "Baden-Baden Bf"),
            ("Köln Hbf", "Köln Hbf"),
            ("Wesselinger Wesseling", "Wesselinger Wesseling"),
            ("Bonn Bonn-Beuel", "Bonn Bonn-Beuel"),
            ("  ", None),
            (None, None),
        ]:
            with self.subTest(raw=raw):
                self.assertEqual(shown, motis.stop_name(raw))
        wesseling = {**KOELN, "name": "Wesseling Wesseling"}
        ride = {
            **motis_ride(
                "2026-12-02T07:12:00Z",
                "2026-12-02T07:42:00Z",
                BONN,
                wesseling,
                "16",
                mode="TRAM",
                stops=[{**BRUEHL, "name": "Wesseling Wesseling"}],
            ),
            "headsign": "Wesseling Wesseling",
        }
        self.plans["OFF"] = [motis_itinerary("2026-12-02T07:12:00Z", "2026-12-02T07:42:00Z", [ride])]
        _status, answer = self.post(self.body, "/transit")
        (leg,) = answer["connections"][0]["legs"]
        self.assertEqual(("Wesseling", "Wesseling", "Wesseling"), (leg["headsign"], leg["to"]["name"], leg["stops"][0]["name"]))
        self.assertEqual(KOELN["stopId"], leg["to"]["id"])

    def test_only_known_ways_to_the_stop_reach_motis(self):
        for value in ["carry", "rent", "PARK", "", True, 1, [], {}, ["park"]]:
            with self.subTest(value=value):
                self.assertEqual((400, {"error": "invalid_request"}), self.post({**self.body, "bicycle": value}, "/transit"))
        self.assertEqual([], self.motis_requests)
        self.assertEqual(200, self.post({**self.body, "bicycle": None}, "/transit")[0])

    def test_bike_and_ride_cycles_from_a_chosen_station_itself(self):
        """From a train stop MOTIS would start without the bicycle; the destination may still be a station."""
        self.motis_answer = lambda path, params: (
            (200, [{"stopId": "rv_x", "lat": 50.72, "lon": 7.115, "modes": ["REGIONAL_RAIL"]}])
            if path == "/api/v6/map/stops"
            else (200, {"itineraries": [self.fast], "direct": []})
        )
        self.post(
            {
                **self.body,
                "bicycle": "park",
                "start": {**self.body["start"], "station": True},
                "destination": {**self.body["destination"], "station": True},
            },
            "/transit",
        )
        params = self.motis_requests[-1][1]
        self.assertEqual(("50.72,7.115", "BIKE"), (params["fromPlace"], params["preTransitModes"]))
        self.assertEqual(1, sum(path == "/api/v6/map/stops" for path, _ in self.motis_requests))

    def test_a_chosen_station_is_planned_from_its_nearest_train_stop(self):
        """Bonn Hbf: trams below and trains above share one stop, and from the station point MOTIS reaches only the trams."""
        stops = [
            {"name": "Bonn Hbf", "stopId": "nv_63e0", "lat": 50.73332, "lon": 7.095235, "level": -2.0, "modes": ["TRAM"]},
            {"name": "Bonn Hbf", "stopId": "nv_7u6x", "lat": 50.73217, "lon": 7.0991, "level": 0.0, "modes": ["BUS"]},
            {"name": "Bonn Hbf", "stopId": "fv_63e0", "lat": 50.73332, "lon": 7.095235, "level": -2.0, "modes": ["LONG_DISTANCE"]},
            {"name": "Bonn Hbf", "stopId": "rv_63e1", "lat": 50.7334, "lon": 7.0953, "level": 0.0, "modes": ["REGIONAL_RAIL"]},
            {"name": "Weit weg", "stopId": "rv_far", "lat": 50.7345, "lon": 7.0967, "level": 0.0, "modes": ["REGIONAL_RAIL"]},
            {"name": "ohne Verkehrsmittel", "stopId": "rv_none", "lat": 50.73205, "lon": 7.09677},
            {"name": "seltsam", "stopId": "rv_odd", "lat": 50.73205, "lon": 7.09677, "modes": [["RAIL"], {"RAIL": 1}, 2]},
            {"name": "kaputt", "stopId": "rv_bad", "lat": "x", "lon": 7.0, "modes": ["RAIL"]},
            "kaputt",
        ]
        plan = self.motis_answer
        self.motis_answer = lambda path, params: (200, stops) if path == "/api/v6/map/stops" else plan(path, params)
        station = {"lat": 50.7320436, "lon": 7.0967647, "station": True}
        status, _answer = self.post({**self.body, "start": station}, "/transit")
        self.assertEqual(200, status)
        (stops_path, box), (plan_path, params) = self.motis_requests
        self.assertEqual("/api/v6/map/stops", stops_path)
        south, west = map(float, box["min"].split(","))
        north, east = map(float, box["max"].split(","))
        self.assertTrue(south < 50.7320436 < north and west < 7.0967647 < east)
        self.assertAlmostEqual(500, (north - south) * 110_574, delta=1)
        # The nearest stop MOTIS says trains serve, not the nearer bus stop, not one without or with unreadable modes and not one beyond
        # 250 m; the destination stays a point on the map.
        self.assertEqual(("/api/v6/plan", "fv_63e0", "50.958,6.973"), (plan_path, params["fromPlace"], params["toPlace"]))

        self.motis_requests.clear()
        status, _ = self.post(
            {**self.body, "start": {"lat": 50.7320436, "lon": 7.0967647}, "destination": {**self.body["destination"], "station": False}},
            "/transit",
        )
        self.assertEqual(
            (200, ["/api/v6/plan"], "50.7320436,7.0967647"),
            (status, [path for path, _ in self.motis_requests], self.motis_requests[0][1]["fromPlace"]),
        )

        self.motis_requests.clear()
        stops[:] = [{"name": "Bus", "stopId": "nv_7u6x", "lat": 50.73217, "lon": 7.0991, "modes": ["BUS"]}]
        self.post({**self.body, "destination": {"lat": 50.958, "lon": 6.973, "station": True}}, "/transit")
        self.assertEqual("50.958,6.973", self.motis_requests[-1][1]["toPlace"])
        self.motis_answer = lambda path, params: (500, {}) if path == "/api/v6/map/stops" else plan(path, params)
        self.assertEqual(200, self.post({**self.body, "start": station}, "/transit")[0])
        self.assertEqual("50.7320436,7.0967647", self.motis_requests[-1][1]["fromPlace"])

        for flag in ("true", 1, None):
            self.assertEqual(
                (400, {"error": "invalid_request"}), self.post({**self.body, "start": {**station, "station": flag}}, "/transit")
            )

    def test_a_guided_connection_searches_again_from_the_stop_it_gets_off_at(self):
        """In the train a new search starts at the stop the rider gets off at, by its id, not at a point near it."""
        plan = self.motis_answer
        exit_stop = {"lat": 50.9430, "lon": 6.9590, "stop": "rv_de:05315:11201:3:7"}
        status, _ = self.post({**self.body, "start": exit_stop}, "/transit")
        self.assertEqual(200, status)
        self.assertEqual([("/api/v6/plan", "rv_de:05315:11201:3:7")], [(path, params["fromPlace"]) for path, params in self.motis_requests])
        # The stop wins over a station flag, no stop search is asked; with the own bicycle the ride starts at the point as before.
        self.motis_requests.clear()
        self.post({**self.body, "start": {**exit_stop, "station": True}}, "/transit")
        self.assertEqual([("/api/v6/plan", "rv_de:05315:11201:3:7")], [(path, params["fromPlace"]) for path, params in self.motis_requests])
        self.motis_requests.clear()
        self.post({**self.body, "start": exit_stop, "bicycle": "park"}, "/transit")
        self.assertEqual("50.943,6.959", self.motis_requests[-1][1]["fromPlace"])

        # A stop MOTIS does not know (a newer timetable since planning) is searched from its point instead of failing. The live MOTIS
        # answers an unknown id with 404, as measured against the server.
        unknown = {"error": 'Could not find timetable location "rv_de:05315:11201:3:7"'}
        for code in (404, 400):
            with self.subTest(code=code):
                self.motis_requests.clear()
                self.motis_answer = lambda path, params: (code, unknown) if params["fromPlace"].startswith("rv_") else plan(path, params)
                status, answer = self.post({**self.body, "start": exit_stop}, "/transit")
                self.assertEqual(200, status)
                self.assertTrue(answer["connections"])
                self.assertEqual(["rv_de:05315:11201:3:7", "50.943,6.959"], [params["fromPlace"] for _, params in self.motis_requests])
        # The app names only the start's stop; a destination stop sent by another client falls back to its point the same way.
        self.motis_requests.clear()
        self.motis_answer = lambda path, params: (404, unknown) if params["toPlace"].startswith("rv_") else plan(path, params)
        status, _ = self.post({**self.body, "destination": exit_stop}, "/transit")
        self.assertEqual(200, status)
        self.assertEqual(["rv_de:05315:11201:3:7", "50.943,6.959"], [params["toPlace"] for _, params in self.motis_requests])
        # Without a stop a 404 stays what it was: MOTIS could not answer.
        self.motis_requests.clear()
        self.motis_answer = lambda path, params: (404, unknown)
        status, _ = self.post({**self.body, "start": {"lat": 50.943, "lon": 6.959}}, "/transit")
        self.assertEqual(502, status)
        self.assertEqual(1, len(self.motis_requests))
        self.motis_answer = plan

        self.motis_requests.clear()
        for stop in ("", "a\nb", "a\x7fb", "x" * 81, "rv_1,2", 7, True, [], {"id": "rv_1"}):
            with self.subTest(stop=stop):
                self.assertEqual(
                    (400, {"error": "invalid_request"}), self.post({**self.body, "start": {**exit_stop, "stop": stop}}, "/transit")
                )
        self.assertEqual([], self.motis_requests)

    def test_trip_status_reads_the_trip_from_motis(self):
        self.realtime_status = {"fresh": True}
        trip = motis_ride(
            "2026-12-02T07:12:00Z",
            "2026-12-02T07:42:00Z",
            {**BONN, "departure": "2026-12-02T07:14:00Z"},
            {**KOELN, "arrival": "2026-12-02T07:45:00Z"},
            "RB26",
            live={},
            stops=[BRUEHL],
        )
        self.motis_answer = lambda path, params: (
            (200, motis_itinerary("a", "b", [trip])) if path == "/api/v6/trip" else (404, {"error": "x"})
        )
        status, answer = self.post(
            {
                "trips": [
                    {
                        "trip": "20261202_07:12_rv_RB26",
                        "serviceDate": "2026-12-02",
                        "from": "rv_de:05314:61101:1:2",
                        "to": "rv_de:05315:11201:3:7",
                    }
                ]
            },
            "/trips",
        )
        self.assertEqual(
            (200, {"live": True, "trips": [{"cancelled": False, "departureDelay": 120, "arrivalDelay": 180}]}), (status, answer)
        )
        self.assertEqual(("/api/v6/trip", {"tripId": "20261202_07:12_rv_RB26"}), self.motis_requests[0])
        self.motis_answer = lambda path, params: (404, {"error": "unknown trip"})
        status, answer = self.post(
            {"trips": [{"trip": "20261202_07:12_rv_RB26", "serviceDate": "2026-12-02", "from": "a", "to": "b"}]}, "/trips"
        )
        self.assertEqual([{"cancelled": False, "departureDelay": None, "arrivalDelay": None}], answer["trips"])

    def test_trip_status_suppresses_delays_and_cancellations_when_realtime_is_stale(self):
        self.realtime_status = {"fresh": False}
        trip = motis_ride(
            "2026-12-02T07:12:00Z",
            "2026-12-02T07:42:00Z",
            {**BONN, "departure": "2026-12-02T07:20:00Z"},
            {**KOELN, "arrival": "2026-12-02T07:55:00Z"},
            "RB26",
            live={},
            cancelled=True,
        )
        self.motis_answer = lambda path, params: (200, motis_itinerary("a", "b", [trip]))
        status, answer = self.post(
            {
                "trips": [
                    {
                        "trip": "20261202_07:12_rv_RB26",
                        "serviceDate": "2026-12-02",
                        "from": BONN["stopId"],
                        "to": KOELN["stopId"],
                    }
                ]
            },
            "/trips",
        )
        self.assertEqual(
            (200, {"live": False, "trips": [{"cancelled": False, "departureDelay": None, "arrivalDelay": None}]}),
            (status, answer),
        )
        self.assertEqual([], self.motis_requests)
        self.assertEqual(
            {"cancelled": False, "departureDelay": None, "arrivalDelay": None},
            motis.motis_trip_status(
                motis_itinerary("a", "b", [trip]), "20261202_07:12_rv_RB26", BONN["stopId"], KOELN["stopId"], live=False
            ),
        )

    def test_unrelated_cancelled_trip_cannot_supply_status_even_at_the_same_stop(self):
        leg = {"tripId": "other", "cancelled": True}
        for other in (leg, {**leg, "from": {"stopId": "a"}}):
            status = motis.motis_trip_status({"legs": [other]}, "requested", "a", "b")
            self.assertFalse(status["cancelled"])

    def test_trip_status_uses_deadline_snapshot_for_duplicate_late_results(self):
        self.realtime_status = {"fresh": True}
        release_late = threading.Event()
        self.addCleanup(release_late.set)

        def answer(path, params):
            trip = params["tripId"]
            if trip == "late":
                self.assertTrue(release_late.wait(timeout=5))
            return 200, {"legs": [{"tripId": trip, "cancelled": True}]}

        def pending_at_deadline(late):
            # Resume the lookup after wait returns, before the gateway attempts cancellation.
            release_late.set()
            late.result(timeout=5)
            yield late

        def snapshot(futures, timeout):
            fast, late = futures
            fast.result(timeout=5)
            self.assertFalse(late.done())
            return {fast}, pending_at_deadline(late)

        self.motis_answer = answer
        fast = {"trip": "fast", "serviceDate": "2026-12-02", "from": BONN["stopId"], "to": KOELN["stopId"]}
        late = {**fast, "trip": "late"}
        with patch.object(server, "wait", side_effect=snapshot) as waited:
            status, response = self.post({"trips": [fast, late, late]}, "/trips")
        waited.assert_called_once()
        self.assertEqual(200, status)
        completed, first, second = response["trips"]
        self.assertTrue(completed["cancelled"])
        self.assertTrue(first["timedOut"])
        self.assertEqual(first, second)

    def test_trip_status_reports_cancelled_when_cancelled_trip_omits_requested_stops(self):
        self.realtime_status = {"fresh": True}
        cancelled_leg = {
            **motis_ride(
                "2026-12-02T07:12:00Z",
                "2026-12-02T07:42:00Z",
                {**BONN, "stopId": "other_from"},
                {**KOELN, "stopId": "other_to"},
                "RB26",
                live={},
                cancelled=True,
            ),
            "intermediateStops": [],
        }
        self.motis_answer = lambda path, params: (200, motis_itinerary("a", "b", [cancelled_leg]))
        status, answer = self.post(
            {
                "trips": [
                    {
                        "trip": "20261202_07:12_rv_RB26",
                        "serviceDate": "2026-12-02",
                        "from": BONN["stopId"],
                        "to": KOELN["stopId"],
                    }
                ]
            },
            "/trips",
        )
        self.assertEqual(
            (200, {"live": True, "trips": [{"cancelled": True, "departureDelay": None, "arrivalDelay": None}]}),
            (status, answer),
        )

    def test_empty_motis_leg_geometry_falls_back_to_stop_coordinates_or_fails_when_endpoints_are_missing(self):
        empty_geometry_ride = {
            **motis_ride("2026-12-02T07:12:00Z", "2026-12-02T07:42:00Z", BONN, KOELN, "RB26"),
            "legGeometry": {"points": "", "precision": 6, "length": 0},
        }
        self.plans["OFF"] = [motis_itinerary("2026-12-02T07:12:00Z", "2026-12-02T07:42:00Z", [empty_geometry_ride])]
        status, answer = self.post(self.body, "/transit")
        self.assertEqual(200, status)
        leg = answer["connections"][0]["legs"][0]
        self.assertEqual([[BONN["lon"], BONN["lat"]], [KOELN["lon"], KOELN["lat"]]], leg["coordinates"])
        self.assertGreater(leg["meters"], 20_000)

        broken_ride = {
            **empty_geometry_ride,
            "from": {"name": "Bonn Hbf", "stopId": BONN["stopId"]},
            "to": {"name": "Köln Hbf", "stopId": KOELN["stopId"]},
        }
        self.plans["OFF"] = [motis_itinerary("2026-12-02T07:12:00Z", "2026-12-02T07:42:00Z", [broken_ride])]
        self.assertEqual((502, {"error": "routing_unavailable"}), self.post(self.body, "/transit"))

    def test_trip_status_deduplicates_runs_concurrently_and_enforces_shared_budget(self):
        self.assertLess(server.TRIPS_BUDGET_SECONDS, 15.0)
        self.realtime_status = {"fresh": True}
        trip_a = motis_ride(
            "2026-12-02T07:12:00Z",
            "2026-12-02T07:42:00Z",
            {**BONN, "departure": "2026-12-02T07:14:00Z"},
            {**KOELN, "arrival": "2026-12-02T07:45:00Z"},
            "RB26",
            trip="20261202_07:12_rv_RB26",
            live={},
        )
        trip_b = motis_ride(
            "2026-12-02T07:20:00Z",
            "2026-12-02T07:50:00Z",
            {**BONN, "departure": "2026-12-02T07:25:00Z", "scheduledDeparture": "2026-12-02T07:20:00Z"},
            {**KOELN, "arrival": "2026-12-02T07:56:00Z", "scheduledArrival": "2026-12-02T07:50:00Z"},
            "RE5",
            trip="20261202_07:20_rv_RE5",
            live={},
        )
        both_started = threading.Barrier(2, timeout=5)

        def concurrent_answer(path, params):
            both_started.wait()
            return 200, motis_itinerary("a", "b", [trip_a if params["tripId"] == trip_a["tripId"] else trip_b])

        self.motis_answer = concurrent_answer
        ref_a = {"trip": trip_a["tripId"], "serviceDate": "2026-12-02", "from": BONN["stopId"], "to": KOELN["stopId"]}
        ref_b = {"trip": trip_b["tripId"], "serviceDate": "2026-12-02", "from": BONN["stopId"], "to": KOELN["stopId"]}
        status, answer = self.post({"trips": [ref_a, ref_b, ref_a]}, "/trips")
        self.assertEqual(
            (
                200,
                {
                    "live": True,
                    "trips": [
                        {"cancelled": False, "departureDelay": 120, "arrivalDelay": 180},
                        {"cancelled": False, "departureDelay": 300, "arrivalDelay": 360},
                        {"cancelled": False, "departureDelay": 120, "arrivalDelay": 180},
                    ],
                },
            ),
            (status, answer),
        )
        self.assertEqual(2, len(self.motis_requests))

        # Shared budget: slow trips time out together well below 15 s while fast trips still return in order.
        original_budget = server.TRIPS_BUDGET_SECONDS
        server.TRIPS_BUDGET_SECONDS = 0.25
        self.addCleanup(setattr, server, "TRIPS_BUDGET_SECONDS", original_budget)
        release_slow = threading.Event()
        self.addCleanup(release_slow.set)

        def slow_answer(path, params):
            if params["tripId"] == trip_a["tripId"]:
                return 200, motis_itinerary("a", "b", [trip_a])
            release_slow.wait(timeout=2.0)
            return 200, motis_itinerary("a", "b", [trip_b])

        self.motis_requests.clear()
        self.motis_answer = slow_answer
        ref_slow_1 = {**ref_b, "trip": "20261202_07:20_rv_SLOW1"}
        ref_slow_2 = {**ref_b, "trip": "20261202_07:20_rv_SLOW2"}
        started = time.monotonic()
        status, answer = self.post({"trips": [ref_a, ref_slow_1, ref_a, ref_slow_2]}, "/trips")
        elapsed = time.monotonic() - started
        release_slow.set()
        self.assertLess(elapsed, 1.0)
        self.assertEqual(
            (
                200,
                {
                    "live": True,
                    "trips": [
                        {"cancelled": False, "departureDelay": 120, "arrivalDelay": 180},
                        {"cancelled": False, "departureDelay": None, "arrivalDelay": None, "timedOut": True},
                        {"cancelled": False, "departureDelay": 120, "arrivalDelay": 180},
                        {"cancelled": False, "departureDelay": None, "arrivalDelay": None, "timedOut": True},
                    ],
                },
            ),
            (status, answer),
        )
        self.assertEqual(3, len(self.motis_requests))

    def test_trip_status_trip_id_takes_precedence_over_conflicting_service_date(self):
        """An overnight ride boarded after midnight carries the next day as serviceDate while MOTIS tripId names the start day;
        MOTIS tripId takes precedence over serviceDate and is all MOTIS receives."""
        self.realtime_status = {"fresh": True}
        trip_id = "20261202_23:45_rv_RB26"
        ride = motis_ride(
            "2026-12-02T23:05:00Z",
            "2026-12-02T23:35:00Z",
            {**BONN, "departure": "2026-12-02T23:07:00Z", "scheduledDeparture": "2026-12-02T23:05:00Z"},
            {**KOELN, "arrival": "2026-12-02T23:39:00Z", "scheduledArrival": "2026-12-02T23:35:00Z"},
            "RB26",
            trip=trip_id,
            live={},
        )
        self.motis_answer = lambda path, params: (200, motis_itinerary("a", "b", [ride]))
        status, answer = self.post(
            {
                "trips": [
                    {"trip": trip_id, "serviceDate": "2026-12-03", "from": BONN["stopId"], "to": KOELN["stopId"]},
                    {"trip": trip_id, "serviceDate": "2026-12-10", "from": BONN["stopId"], "to": KOELN["stopId"]},
                ]
            },
            "/trips",
        )
        self.assertEqual(
            (
                200,
                {
                    "live": True,
                    "trips": [
                        {"cancelled": False, "departureDelay": 120, "arrivalDelay": 240},
                        {"cancelled": False, "departureDelay": 120, "arrivalDelay": 240},
                    ],
                },
            ),
            (status, answer),
        )
        self.assertEqual([("/api/v6/trip", {"tripId": trip_id})], self.motis_requests)


FIXTURES = Path(__file__).resolve().parent / "fixtures" / "motis"


def recorded(name):
    """An answer MOTIS 2.11.4 gave for Köln–Bonn, recorded by tools/motis_fixtures.py; error bodies were kept as text."""
    recording = json.loads((FIXTURES / f"{name}.json").read_text())
    if isinstance(recording["body"], str):
        recording["body"] = json.loads(recording["body"])
    return recording


class MotisRecordedAnswersTest(GatewayTestCase):
    """The gateway reads what MOTIS really answers, not only the shapes written in the tests above."""

    def setUp(self):
        super().setUp()
        self.manifest = {"transitRouter": "motis", "osm": {"bounds": [5.8, 47.2, 15.1, 55.1]}, "planningAreas": {"transit": "Deutschland"}}
        self.recording = None
        self.motis_answer = lambda path, params: (self.recording["status"], self.recording["body"])

    def plan(self, name, date="2026-12-02", time="08:00", **extra):
        self.recording = recorded(name)
        lat, lon = map(float, self.recording["request"]["params"]["fromPlace"].split(","))
        to_lat, to_lon = map(float, self.recording["request"]["params"]["toPlace"].split(","))
        return self.post(
            {"start": {"lat": lat, "lon": lon}, "destination": {"lat": to_lat, "lon": to_lon}, "date": date, "time": time, **extra},
            "/transit",
        )

    def test_three_connections_worth_taking_with_named_stops_trips_and_turns(self):
        status, answer = self.plan("plan_depart_bonn_zoo")
        self.assertEqual(200, status)
        # MOTIS lists four slow direct trams by departure first; offered are the direct tram and the two arriving first.
        self.assertEqual(
            [("08:00", "09:27", ["16"]), ("08:14", "09:21", ["RB26", "18"]), ("08:30", "09:21", ["16", "IC 55", "18"])],
            [
                (local(c["departure"]), local(c["arrival"]), [leg["line"] for leg in c["legs"] if leg["mode"] != "WALK"])
                for c in answer["connections"]
            ],
        )
        walk, tram, last = answer["connections"][0]["legs"]
        self.assertEqual(
            ("TRAM", {"name": "Bonn Museum Koenig", "platform": None, "id": "nv_boxi"}, "2026-12-02"),
            (tram["mode"], tram["from"], tram["serviceDate"]),
        )
        self.assertRegex(tram["trip"], r"^20261202_\d\d:\d\d_nv_\w+$")
        self.assertGreater(len(tram["stops"]), 30)
        self.assertTrue(all(5.8 < lon < 7.5 and 50.5 < lat < 51.2 for lon, lat in tram["coordinates"]))
        # MOTIS 2.11 calls every bend "CONTINUE"; the turns come from the geometry, and jogs of a few metres disappear.
        self.assertEqual(
            [("DEPART", None), ("RIGHT", "Simrockstraße"), ("LEFT", "Adenauerallee"), ("CONTINUE", "Museum Koenig")],
            [(step["turn"], step["street"]) for step in walk["steps"]],
        )
        self.assertEqual(387, round(sum(step["meters"] for step in walk["steps"])))
        self.assertEqual(walk["meters"], 387.0)
        self.assertIn(("LEFT", "Worringer Straße"), [(step["turn"], step["street"]) for step in last["steps"]])

    def test_recorded_transfer_walks_keep_the_way_motis_found(self):
        """Over 40 transfers MOTIS really answered, through stairs, underpasses and bus stations: none is taken for a detour."""
        kept = 0
        for path in sorted(FIXTURES.glob("*.json")):
            body = recorded(path.stem)["body"]
            for itinerary in body.get("itineraries") or [] if isinstance(body, dict) else []:
                legs = itinerary["legs"]
                for before, walk, after in zip(legs, legs[1:], legs[2:]):
                    if walk["mode"] == "WALK" and "WALK" not in (before["mode"], after["mode"]) and walk.get("distance"):
                        leg = motis.motis_leg(walk, lambda millis: "2026-12-02")
                        self.assertIs(leg, motis.motis_transfer_walk(walk, leg), f"{path.stem}: {walk['from']['name']}")
                        kept += 1
        self.assertGreater(kept, 40)

    def test_live_connections_carry_the_running_times_from_head_to_walk(self):
        """Recorded live on 26.11.2026 at 13:20: annotated, the connection keeps its planned times while the ride is late (IC 55 +26 min
        arrives 23 minutes after its connection 'ends'); the gateway shows the running timetable instead."""
        self.realtime_status = {"fresh": True}
        annotated, running = recorded("rt_bonn_koeln_annotation"), recorded("rt_bonn_koeln_realtime")
        self.assertEqual(
            ("14:40", "15:08", "15:31"),
            (
                local(motis.instant(annotated["body"]["itineraries"][5]["startTime"])),
                local(motis.instant(annotated["body"]["itineraries"][5]["endTime"])),
                local(motis.instant(annotated["body"]["itineraries"][5]["legs"][1]["endTime"])),
            ),
        )
        self.motis_answer = lambda path, params: {"REALTIME": (200, running["body"]), "REALTIME_ANNOTATION_ONLY": (200, annotated["body"])}[
            params["realtimeMode"]
        ]
        params = running["request"]["params"]
        status, answer = self.post(
            {
                "start": dict(zip(("lat", "lon"), map(float, params["fromPlace"].split(",")))),
                "destination": dict(zip(("lat", "lon"), map(float, params["toPlace"].split(",")))),
                "date": "2026-11-26",
                "time": "13:20",
            },
            "/transit",
        )
        self.assertEqual(200, status)
        self.assertEqual("realtime", answer["schedule"])
        shown = [
            (
                local(c["departure"]),
                local(c["arrival"]),
                [(leg["line"] or leg["tripName"], leg["departureDelay"]) for leg in c["legs"] if leg["mode"] != "WALK"],
            )
            for c in answer["connections"]
        ]
        self.assertEqual(
            [("13:31", "14:05", [("RB26", 120)]), ("13:42", "14:08", [("ICE 91", 120)]), ("13:50", "14:24", [("RB48", 0)])], shown
        )
        for connection in answer["connections"]:
            self.assertEqual(
                (connection["departure"], connection["arrival"]), (connection["legs"][0]["departure"], connection["legs"][-1]["arrival"])
            )
            for before, after in zip(connection["legs"], connection["legs"][1:]):
                self.assertLessEqual(before["arrival"], after["departure"])

    def test_a_cancelled_train_leaves_the_running_connections_to_the_running_timetable(self):
        """Recorded live on 26.11.2026 at 13:20, Leipzig → Dresden: annotated, MOTIS offers the cancelled IC 55 first; running, it is gone."""
        self.realtime_status = {"fresh": True}
        annotated, running = recorded("rt_leipzig_dresden_annotation"), recorded("rt_leipzig_dresden_realtime")
        self.assertTrue(any(leg.get("cancelled") for leg in annotated["body"]["itineraries"][0]["legs"]))
        self.motis_answer = lambda path, params: {"REALTIME": (200, running["body"]), "REALTIME_ANNOTATION_ONLY": (200, annotated["body"])}[
            params["realtimeMode"]
        ]
        params = running["request"]["params"]
        status, answer = self.post(
            {
                "start": dict(zip(("lat", "lon"), map(float, params["fromPlace"].split(",")))),
                "destination": dict(zip(("lat", "lon"), map(float, params["toPlace"].split(",")))),
                "date": "2026-11-26",
                "time": "13:20",
            },
            "/transit",
        )
        self.assertEqual(200, status)
        shown = [
            (
                local(c["departure"]),
                local(c["arrival"]),
                c["cancelled"],
                [(leg["line"] or leg["tripName"], leg["departureDelay"]) for leg in c["legs"] if leg["mode"] != "WALK"],
            )
            for c in answer["connections"]
        ]
        # The ICE 50 runs 36 minutes late and its connection moves with it; the S3 to it has no live data. The cancelled IC 55 (13:39)
        # leaves before the first running connection, so it is not listed.
        self.assertEqual(
            [
                ("13:43", "15:35", False, [("RE50", 0)]),
                ("13:50", "15:35", False, [("S1", 0), ("RE50", 0)]),
                ("15:05", "16:20", False, [("S3", None), ("ICE 50", 2160)]),
            ],
            shown,
        )

    def test_every_recorded_plan_reads_without_error(self):
        for name, arrive_by in [
            ("plan_arrive_by_bonn_koeln", True),
            ("plan_rhine_beuel", False),
            ("plan_rural_gummersbach", False),
            ("plan_night_waldbroel", False),
            ("leverkusen_7", False),
        ]:
            with self.subTest(name):
                status, answer = self.plan(name, arriveBy=arrive_by)
                self.assertEqual(200, status)
                self.assertEqual(3, len(answer["connections"]))
                departures = [c["departure"] for c in answer["connections"]]
                self.assertEqual(sorted(departures), departures)
                for leg in (leg for c in answer["connections"] for leg in c["legs"]):
                    self.assertIn(leg["mode"], {"WALK", "RAIL", "TRAM", "BUS"})
                    if leg["mode"] != "WALK":
                        self.assertTrue(leg["trip"] and leg["from"]["id"] and leg["to"]["id"] and leg["line"])
                        self.assertTrue(server.TRIP_ID.fullmatch(leg["trip"]))
                        self.assertTrue(all(server.STOP_ID.fullmatch(leg[end]["id"]) for end in ("from", "to")))

    def test_bike_and_ride_cycles_to_the_stop_and_leaves_the_bicycle_there(self):
        """Recorded with preTransitModes=BIKE: MOTIS ends the bicycle leg at the stop of the first ride; it knows no parkings."""
        status, answer = self.plan("bike_pre_transit_lindenthal_bonn", bicycle="park")
        self.assertEqual(200, status)
        params = self.motis_requests[-1][1]
        self.assertEqual("BIKE", params["preTransitModes"])
        self.assertNotIn("requireBikeTransport", params)
        self.assertNotIn("postTransitModes", params)
        shown = [(local(c["departure"]), local(c["arrival"]), [leg["mode"] for leg in c["legs"]]) for c in answer["connections"]]
        self.assertEqual(
            [
                ("08:27", "09:00", ["BICYCLE", "RAIL", "WALK"]),
                ("08:33", "09:11", ["BICYCLE", "RAIL", "WALK"]),
                ("08:34", "09:19", ["BICYCLE", "TRAM", "WALK", "RAIL", "WALK"]),
            ],
            shown,
        )
        cycled, ride, _ = answer["connections"][0]["legs"]
        self.assertEqual(
            (None, {"name": "Köln Süd Bf", "platform": None, "id": "rv_2hyd"}, 2580.0, None, [], None),
            (cycled["from"], cycled["to"], cycled["meters"], cycled["departureDelay"], cycled["stops"], cycled.get("trip")),
        )
        self.assertEqual(cycled["to"], ride["from"])
        self.assertEqual("DEPART", cycled["steps"][0]["turn"])
        self.assertTrue(1 < len(cycled["steps"]) < 53)
        self.assertEqual(2580, round(sum(step["meters"] for step in cycled["steps"])))
        self.assertEqual(("RE5", "2026-12-02"), (ride["line"], ride["serviceDate"]))
        self.assertTrue(all("parking" not in leg for c in answer["connections"] for leg in c["legs"]))

    def plan_rental(self, name):
        """Recorded with nextbike's feeds on 28.11.2026 just after midnight (tools/measure_rental.py)."""
        self.manifest["rental"] = {"attribution": "Leihräder: nextbike, CC0 1.0"}
        self.motis_requests.clear()
        status, answer = self.plan(f"rental_{name}_rental", date="2026-11-28", time="00:03", bicycle="rental")
        self.assertEqual(200, status)
        # The start's side and the destination's are asked apart; the recording answers both alike. Within 10 km the whole
        # way by rental bicycle is asked in a third plan; the recording has none, it was made without.
        plans = [params for path, params in self.motis_requests if path == "/api/v6/plan"]
        self.assertEqual(
            [("WALK", "WALK,RENTAL", "BICYCLE", "BICYCLE"), ("WALK,RENTAL", "WALK", "BICYCLE", "BICYCLE")],
            sorted(
                (p["preTransitModes"], p["postTransitModes"], p["preTransitRentalFormFactors"], p["postTransitRentalFormFactors"])
                for p in plans
                if "directModes" not in p
            ),
        )
        request = self.recording["request"]["params"]
        start, end = ({"lat": float(lat), "lon": float(lon)} for lat, lon in (request[key].split(",") for key in ("fromPlace", "toPlace")))
        self.assertEqual(1 if server.distance(start, end) <= 10_000 else 0, sum(p.get("directModes") == "RENTAL" for p in plans))
        return [(local(c["departure"]), local(c["arrival"]), [leg["mode"] for leg in c["legs"]]) for c in answer["connections"]], answer

    def test_a_free_floating_rental_bicycle_names_no_station_and_its_walk_ends_at_it(self):
        """KVB Rad stands free: MOTIS names the system as the place, no station, and an empty place where the bicycle is left."""
        shown, answer = self.plan_rental("koeln_lindenthal_bonn")
        self.assertEqual(("00:05", "01:14", ["WALK", "BICYCLE", "WALK", "TRAM", "WALK"]), shown[0])
        walk, rented, to_stop, tram, _ = answer["connections"][0]["legs"]
        self.assertEqual(
            {
                "system": "KVB Rad",
                "pickUp": None,
                "dropOff": None,
                "electric": False,
                "returnTo": None,
                "link": "https://nxtb.it/p/662216598",
            },
            rented["rental"],
        )
        self.assertEqual((None, None, None, None), (walk["to"], rented["from"], rented["to"], rented.get("trip")))
        self.assertEqual(3103.0, rented["meters"])
        self.assertEqual("DEPART", rented["steps"][0]["turn"])
        self.assertEqual({"name": "Köln Eifelstr.", "id": to_stop["to"]["id"], "platform": to_stop["to"]["platform"]}, to_stop["to"])
        self.assertEqual(to_stop["to"], tram["from"])
        self.assertTrue(all("rental" not in leg for c in answer["connections"] for leg in c["legs"] if leg["mode"] != "BICYCLE"))

    def test_a_rental_bicycle_from_a_station_goes_back_to_one(self):
        """nextbike Berlin names both stations; nextbike Düsseldorf names where to pick up and only that it must go back to a station."""
        shown, answer = self.plan_rental("berlin_mitte_potsdam")
        self.assertEqual(("00:12", "01:09", ["WALK", "BICYCLE", "WALK", "RAIL", "WALK"]), shown[0])
        self.assertEqual(
            {
                "system": "nextbike Berlin",
                "pickUp": "Linienstraße (Mobilitätsstation)",
                "dropOff": "Jelbi S Hackescher Markt (MIT/HM)",
                "electric": False,
                "returnTo": "station",
                "link": "https://nxtb.it/p/613762027",
            },
            answer["connections"][0]["legs"][1]["rental"],
        )
        shown, answer = self.plan_rental("duesseldorf_bilk_koeln")
        self.assertEqual(
            ("Suitbertusstraße - Merowingerstraße", None, "station"),
            tuple(answer["connections"][0]["legs"][1]["rental"][key] for key in ("pickUp", "dropOff", "returnTo")),
        )
        # MOTIS gives some of the same rides no return constraint; the gateway passes on what it says.
        self.assertIn(None, [c["legs"][1]["rental"]["returnTo"] for c in answer["connections"]])

    def test_rental_bicycles_to_the_first_stop_and_from_the_last_one(self):
        """Recorded while MOTIS was asked for both ends at once; now it is not, but such a connection still reads like this."""
        shown, answer = self.plan_rental("koeln_suelz_messe")
        self.assertEqual(("00:04", "00:34", ["WALK", "BICYCLE", "WALK", "TRAM", "WALK", "BICYCLE", "WALK"]), shown[0])
        before, after = (leg["rental"] for leg in answer["connections"][0]["legs"] if leg["mode"] == "BICYCLE")
        self.assertEqual(("KVB Rad", "KVB Rad"), (before["system"], after["system"]))
        self.assertNotEqual(before["link"], after["link"])

    def test_bike_and_ride_needs_no_bicycle_on_board(self):
        """gtfs.de names no bikes_allowed, so with requireBikeTransport MOTIS finds nothing at all; Bike & Ride must not ask for it."""
        self.assertEqual([], recorded("bike_carry_lindenthal_bonn")["body"]["itineraries"])

    def test_a_bus_stop_without_platform_shows_none(self):
        self.assertEqual([None, "4", None], [motis.motis_track(value) for value in ("-", "4", " ")])

    def test_recorded_failures(self):
        # Outside the loaded timetable MOTIS answers 400 with its window; without days in the manifest it names them.
        self.assertEqual(
            (422, {"error": "outside_schedule", "serviceDays": ["2026-11-25", "2027-01-04"]}), self.plan("error_outside_schedule")
        )
        # Start and destination at the same place: only a walk, no connection.
        self.assertEqual((422, {"error": "no_connection"}), self.plan("plan_same_place"))
        # A point MOTIS has no streets for gives an empty 200, so the area check comes from the release, before MOTIS is asked.
        self.assertEqual((422, {"error": "no_connection"}), self.plan("error_outside_streets"))
        asked = len(self.motis_requests)
        self.assertEqual(422, self.plan("error_outside_sea")[0])
        self.assertEqual(asked, len(self.motis_requests))

    def test_recorded_delfi_station_start_and_connections(self):
        """On a DELFI release (probe 20261205T105304Z, 5.12.2026) a chosen Bonn Hbf starts at the stop DELFI's trains serve at
        street level; gtfs.de's long-distance stop lies 85 m off on the Stadtbahn's level -2, and the trams' stops are DELFI's too."""
        stops, plan = recorded("delfi_stops_bonn_hbf"), recorded("delfi_plan_bonn_hbf_koeln")
        self.motis_answer = lambda path, params: (
            (stops["status"], stops["body"]) if path == "/api/v6/map/stops" else (plan["status"], plan["body"])
        )
        status, answer = self.post(
            {
                "start": {"lat": 50.7320436, "lon": 7.0967647, "station": True},
                "destination": {"lat": 50.958, "lon": 6.973},
                "date": "2026-12-07",
                "time": "08:00",
            },
            "/transit",
        )
        self.assertEqual(200, status)
        self.assertEqual("delfi_de:05314:61101", self.motis_requests[-1][1]["fromPlace"])
        self.assertEqual(
            [("08:01", "09:16", ["16"]), ("08:04", "08:51", ["RE5", "18"]), ("08:11", "09:26", ["16"])],
            [
                (local(c["departure"]), local(c["arrival"]), [leg["line"] for leg in c["legs"] if leg["mode"] != "WALK"])
                for c in answer["connections"]
            ],
        )
        train, tram = (leg for leg in answer["connections"][1]["legs"] if leg["mode"] != "WALK")
        self.assertEqual(
            ("RAIL", "REGIONAL", {"name": "Bonn Hbf", "platform": None, "id": "delfi_de:05314:61101"}, "2026-12-07"),
            (train["mode"], train["service"], train["from"], train["serviceDate"]),
        )
        self.assertEqual("20261207_07:16_delfi_3500953608", train["trip"])
        self.assertEqual({"name": "Köln Breslauer Platz/Hbf", "platform": "2", "id": "delfi_de:05315:11212:1:11"}, tram["from"])

        trip = recorded("delfi_trip")
        self.realtime_status = {"fresh": True}
        self.motis_answer = lambda path, params: (trip["status"], trip["body"])
        status, answer = self.post(
            {
                "trips": [
                    {
                        "trip": trip["request"]["params"]["tripId"],
                        "serviceDate": "2026-12-07",
                        "from": "delfi_de:05314:61101:2:94",
                        "to": "delfi_de:05315:11809:1:11",
                    }
                ]
            },
            "/trips",
        )
        self.assertEqual((200, [{"cancelled": False, "departureDelay": None, "arrivalDelay": None}]), (status, answer["trips"]))
        self.assertEqual(("/api/v6/trip", {"tripId": "20261207_07:45_delfi_3501345462"}), self.motis_requests[-1])

    def test_a_train_at_a_station_delfi_has_no_platforms_for_gets_the_one_siri_names(self):
        """DELFI puts every train at Köln and Bonn Hbf on one stop without a platform; the SIRI Bahndaten name it."""
        self.realtime_status = {"fresh": True}
        stops, plan = recorded("delfi_stops_bonn_hbf"), recorded("delfi_plan_bonn_hbf_koeln")
        self.motis_answer = lambda path, params: (
            (stops["status"], stops["body"]) if path == "/api/v6/map/stops" else (plan["status"], plan["body"])
        )
        body = {
            "start": {"lat": 50.7320436, "lon": 7.0967647, "station": True},
            "destination": {"lat": 50.958, "lon": 6.973},
            "date": "2026-12-07",
            "time": "08:00",
        }

        def re5():
            status, answer = self.post(body, "/transit")
            self.assertEqual(200, status)
            return next(leg for leg in answer["connections"][1]["legs"] if leg["line"] == "RE5")

        self.realtime_platforms = {
            "3500953608": {
                # Another day of the same trip, and a station the ride does not start or end at.
                "20261208": {"de:05314:61101": [None, "3"]},
                "20261207": {"de:05314:61101": ["1", "2"], "de:05315:11201": ["7", None], "de:05315:11222": ["4", "4"]},
            }
        }
        train = re5()
        # Only the ride without a platform is asked for; the other DELFI rides have theirs from the timetable.
        self.assertEqual([["3500953608"]], self.platform_requests)
        self.assertEqual(
            (
                {"name": "Bonn Hbf", "platform": "2", "id": "delfi_de:05314:61101"},
                {"name": "Köln Hbf", "platform": "7", "id": "delfi_de:05315:11201"},
            ),
            (train["from"], train["to"]),
        )
        # A trip SIRI does not know, realtime that is not fresh, or a realtime service that fails, leaves the platform out and
        # the plan as it is.
        self.realtime_platforms = {"3500953609": {"20261207": {"de:05314:61101": ["1", "2"]}}}
        self.assertEqual((None, None), (re5()["from"]["platform"], re5()["to"]["platform"]))
        self.realtime_platforms, self.realtime_status = {"3500953608": self.realtime_platforms["3500953609"]}, {"fresh": False}
        self.assertEqual((None, None), (re5()["from"]["platform"], re5()["to"]["platform"]))
        self.realtime_status = {"fresh": True}
        self.assertEqual("2", re5()["from"]["platform"])
        self.upstreams["realtime"].shutdown()
        self.upstreams["realtime"].server_close()
        self.assertEqual((None, None), (re5()["from"]["platform"], re5()["to"]["platform"]))

    def test_recorded_delfi_search_again_from_a_stop_whose_id_holds_a_space(self):
        """930 of DELFI's stop ids hold spaces and the like; MOTIS takes them as they are (DELFI probe, 5.12.2026)."""
        self.recording = recorded("delfi_plan_from_spaced_stop")
        status, answer = self.post(
            {
                "start": {"lat": 48.133115, "lon": 11.573858, "stop": "delfi_de:09162:113:3:BMN 1"},
                "destination": {"lat": 48.1402, "lon": 11.56},
                "date": "2026-12-07",
                "time": "08:00",
            },
            "/transit",
        )
        self.assertEqual(200, status)
        self.assertEqual(
            [("/api/v6/plan", "delfi_de:09162:113:3:BMN 1")], [(path, params["fromPlace"]) for path, params in self.motis_requests]
        )
        self.assertEqual(self.recording["request"]["params"]["fromPlace"], self.motis_requests[0][1]["fromPlace"])
        self.assertEqual(3, len(answer["connections"]))
        self.assertIn(
            {"name": "Blumenstraße", "platform": "2", "id": "delfi_de:09162:113:3:BMN 2"},
            [leg["from"] for c in answer["connections"] for leg in c["legs"] if leg["mode"] == "BUS"],
        )

    def test_recorded_trip(self):
        self.realtime_status = {"fresh": True}
        self.recording = recorded("trip")
        status, answer = self.post(
            {"trips": [{"trip": "20261202_07:55_nv_joib", "serviceDate": "2026-12-02", "from": "nv_6i5t", "to": "nv_6vlu"}]}, "/trips"
        )
        self.assertEqual((200, [{"cancelled": False, "departureDelay": None, "arrivalDelay": None}]), (status, answer["trips"]))
        self.assertEqual(("/api/v6/trip", {"tripId": "20261202_07:55_nv_joib"}), self.motis_requests[-1])
        self.recording = recorded("error_bad_trip")
        status, answer = self.post({"trips": [{"trip": "does-not-exist", "serviceDate": "2026-12-02", "from": "a", "to": "b"}]}, "/trips")
        self.assertEqual([{"cancelled": False, "departureDelay": None, "arrivalDelay": None}], answer["trips"])


class GatewayImageTest(unittest.TestCase):
    def test_the_image_carries_every_own_module_its_services_import(self):
        """The gateway and the fetchers run from one image that copies single files; a new module missing there (as once release.py)
        passes every test here and fails only when the container starts."""
        backend = Path(__file__).resolve().parents[1]
        copied = set(next(line for line in (backend / "Dockerfile").read_text().splitlines() if line.startswith("COPY ")).split()[1:-1])
        own = {path.stem for path in backend.glob("*.py")}
        needed, queue = set(), ["server", "realtime", "rental", "traffic"]
        while queue:
            module = queue.pop()
            if module in needed:
                continue
            needed.add(module)
            imports = re.findall(r"^(?:from|import) (\w+)", (backend / f"{module}.py").read_text(), re.M)
            queue += [name for name in imports if name in own]
        self.assertEqual(set(), {f"{module}.py" for module in needed} - copied)


def local(millis):
    return server.datetime.fromtimestamp(millis / 1000, motis.BERLIN).strftime("%H:%M")
