import contextlib
import itertools
import json
import math
import random
import socket
import sys
import threading
import time
import unittest
import urllib.request
from pathlib import Path
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import motis
import server
from test_planning import FIXTURES, GatewayTestCase, motis_line, recorded

NOTHING_FOUND = {"itineraries": [], "direct": []}
ONE_TO_MANY = "/api/v1/one-to-many"
BONN_HBF = {"lat": 50.7320436, "lon": 7.0967647}
AWAY = {"duration": 200.0}
# Answers to whether a way leads away from a point (to eight places) that say nothing about it.
UNREADABLE_AWAY = {
    "an error": (500, {}),
    "an unknown path": (404, {}),
    "no list": (200, {"error": "x"}),
    "no entries": (200, []),
    "an entry too few": (200, [AWAY] * 7),
    "an entry too many": (200, [AWAY] * 9),
    "an entry that is none": (200, [AWAY] * 7 + [None]),
    "an entry without its duration": (200, [AWAY] * 7 + [{"distance": 200.0}]),
    **{f"the duration {bad!r}": (200, [AWAY] * 7 + [{"duration": bad}]) for bad in (None, "200", True, -1, math.nan, math.inf)},
    "no duration at all": (200, [{"duration": None}] * 8),
}


def exchange(name):
    """All that was asked of MOTIS for one walk, and what it answered, recorded on 30.12.2026."""
    return json.loads((FIXTURES / "walks" / f"{name}.json").read_text())


def point(text):
    lat, lon = map(float, text.split(","))
    return {"lat": lat, "lon": lon}


def shown(steps):
    """What a step tells: the turn, the street and whether it is stairs."""
    return [(step["turn"], step["street"], step.get("way")) for step in steps]


def recorded_walks():
    """Every walk MOTIS ever answered with steps in the recordings, also those of connections."""
    for path in sorted(FIXTURES.glob("*.json")):
        body = recorded(path.stem)["body"]
        for itinerary in (body.get("itineraries") or []) + (body.get("direct") or []) if isinstance(body, dict) else []:
            yield from (leg for leg in itinerary["legs"] if leg["mode"] == "WALK" and leg.get("steps"))


class WalkingTestCase(GatewayTestCase):
    """MOTIS answers as recorded on 24.12.2026 between public landmarks, and only the very request that was recorded."""

    def setUp(self):
        super().setUp()
        self.recordings, self.exchange = {}, []
        self.motis_answer = self.from_recording

    def from_recording(self, path, params):
        for recording in [*self.recordings.values(), *self.exchange]:
            if recording["request"] == {"path": path, "params": params}:
                return recording["status"], recording["body"]
        return 500, {"error": "not recorded"}

    def walk(self, name):
        self.recordings = {name: recorded(f"walk_{name}")}
        params = self.recordings[name]["request"]["params"]
        return self.post({"start": point(params["fromPlace"]), "destination": point(params["toPlace"]), "mode": "walk"})

    def replay(self, name):
        """The walk of a recorded exchange: the answer, and how far it starts and ends from the points asked for."""
        self.exchange = exchange(name)
        params = self.exchange[0]["request"]["params"]
        start, destination = point(params["fromPlace"]), point(params["toPlace"])
        status, body = self.post({"start": start, "destination": destination, "mode": "walk"})
        if status != 200:
            return status, body, None
        ends = zip((start, destination), (body["coordinates"][0], body["coordinates"][-1]), strict=True)
        return status, body, [round(motis.distance(chosen, {"lat": lat, "lon": lon})) for chosen, (lon, lat) in ends]

    def plans(self):
        return [params for path, params in self.motis_requests if path == "/api/v6/plan"]

    def raw(self, name):
        return self.recordings[name]["body"]["direct"][0]["legs"][0]


class WalkingRouteTest(WalkingTestCase):
    def test_a_walk_has_the_shape_of_a_street_route_and_the_time_a_connection_gives_the_same_walk(self):
        status, route = self.walk("heidelberg_schloss")
        self.assertEqual(200, status)
        self.assertEqual({"coordinates", "meters", "seconds", "steps"}, set(route))
        # 8:25 minutes. MOTIS' start and end lie 8 minutes apart, but a walk to a stop is rounded up to 9, like the app does.
        self.assertEqual((609.0, 505), (route["meters"], route["seconds"]))
        self.assertEqual(motis.motis_geometry(self.raw("heidelberg_schloss")["legGeometry"]), route["coordinates"])
        self.assertEqual([], self.bicycle_requests)

    def test_the_steps_cover_every_recorded_walk_from_its_start_to_its_end(self):
        for path in sorted(FIXTURES.glob("walk_*.json")):
            name = path.stem.removeprefix("walk_")
            if name == "same_place":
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
                ("RIGHT", None, None),
            ],
            shown(route["steps"]),
        )

    def test_flights_of_stairs_are_one_step_unless_the_way_turns_between_them(self):
        """Up to Heidelberg castle MOTIS names four flights: two and two around short landings, with 17 m of bending path between."""
        _, route = self.walk("heidelberg_schloss")
        self.assertEqual(4, sum(step["relativeDirection"] == "STAIRS" for step in self.raw("heidelberg_schloss")["steps"]))
        self.assertEqual(
            [
                ("DEPART", "Ingrimstraße", None),
                ("RIGHT", "Zwingerstraße", None),
                ("SLIGHT_LEFT", "Burgweg", None),
                ("CONTINUE", None, "stairs"),
                ("CONTINUE", None, None),
                ("RIGHT", None, "stairs"),
                ("CONTINUE", None, None),
                ("LEFT", "Altan", None),
            ],
            shown(route["steps"]),
        )
        self.assertEqual([16.0, 12.0], [step["meters"] for step in route["steps"] if step.get("way")])

    def test_stairs_keep_their_name_and_the_same_street_goes_on_after_them(self):
        _, route = self.walk("wuppertal_toelleturm")
        steps = shown(route["steps"])
        stairs = [street for _, street, way in steps if way == "stairs"]
        self.assertEqual([None, None, "Kieseltreppe", "Hans-Joachim-Thias-Weg", "Wickülertreppe", "Wickülertreppe"], stairs)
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
            [("RIGHT", None, None), ("RIGHT", None, "stairs"), ("LEFT", None, None), ("LEFT", None, None), ("RIGHT", None, None)],
            shown(route["steps"])[-5:],
        )

    def test_the_walks_of_a_connection_stay_as_they_were(self):
        """Apps read those steps today: stairs are a way like any other there, and the turns are the ones from before walking routes."""
        walks = [leg for leg in recorded_walks() if any(step["relativeDirection"] == "STAIRS" for step in leg["steps"])]
        self.assertGreater(len(walks), 10)
        for leg in walks:
            level = [step | {"relativeDirection": step["relativeDirection"].replace("STAIRS", "CONTINUE")} for step in leg["steps"]]
            steps = motis.motis_leg(leg, lambda millis: "2026-12-02")["steps"]
            self.assertEqual(motis.motis_steps(level), steps)
            self.assertTrue(all(set(step) <= {"turn", "street", "at", "meters", "exit"} for step in steps))

    def test_start_and_destination_at_the_same_place_are_a_walk_of_no_length(self):
        status, route = self.walk("same_place")
        self.assertEqual((200, 0.0, 60), (status, route["meters"], route["seconds"]))
        self.assertEqual([("DEPART", None, None)], shown(route["steps"]))


class DeadPointTest(WalkingTestCase):
    """The search's point of Bonn Hbf lies beside an escalator that MOTIS cannot start or end on, and it takes no other way there."""

    def test_a_walk_leads_to_and_from_a_station_whose_point_is_dead_for_motis(self):
        for name in ("to_bonn_hbf", "from_bonn_hbf"):
            with self.subTest(name):
                status, route, gaps = self.replay(name)
                self.assertEqual(200, status)
                # 1.5 km as the crow flies.
                self.assertTrue(1500 < route["meters"] < 2000, route["meters"])
                self.assertLess(max(gaps), 25)
                self.assertEqual("DEPART", route["steps"][0]["turn"])

    def test_a_walk_from_nearby_is_the_whole_one_and_not_a_piece_of_a_path_between_far_ends(self):
        # MOTIS' first answer is 16 m on a car park, 206 m from the start and 89 m from the station, 305 m apart.
        status, route, gaps = self.replay("near_bonn_hbf")
        self.assertEqual(200, status)
        self.assertGreater(route["meters"], 305)
        self.assertLess(max(gaps), 25)

    def test_a_walk_off_its_points_that_cannot_be_looked_into_is_a_failure(self):
        """The 16 m on the car park again: only the second look tells such a piece from the nearest way to a point in a field."""
        for name, away in UNREADABLE_AWAY.items():
            with self.subTest(name):
                self.motis_answer = lambda path, params, away=away: away if path == ONE_TO_MANY else self.from_recording(path, params)
                self.assertEqual((502, {"error": "routing_unavailable"}, None), self.replay("near_bonn_hbf"))

        def slow(path, params):
            if path == ONE_TO_MANY:
                time.sleep(0.6)
            return self.from_recording(path, params)

        self.motis_answer = slow
        with patch.object(motis, "WALK_BUDGET_SECONDS", 0.5):
            self.assertEqual((502, {"error": "routing_unavailable"}, None), self.replay("near_bonn_hbf"))

    def test_a_dead_station_further_than_six_hours_is_too_far(self):
        self.assertEqual((422, {"error": "too_far"}, None), self.replay("koeln_bonn_hbf"))

    def test_start_and_destination_may_both_be_dead(self):
        dead = [BONN_HBF, {"lat": 50.7420436, "lon": 7.0967647}]

        def answer(path, params):
            ends = [params["one"].replace(";", ",")] if path == ONE_TO_MANY else [params["fromPlace"], params["toPlace"]]
            stuck = any(motis.distance(point(end), each) < 7 for end in ends for each in dead)
            if path == ONE_TO_MANY:
                return 200, [{} if stuck else {"duration": 200.0}] * 8
            if stuck:
                return 200, NOTHING_FOUND
            line = motis_line([[point(end)["lon"], point(end)["lat"]] for end in ends])
            step = {"relativeDirection": "CONTINUE", "distance": 1100.0, "streetName": "", "polyline": line}
            leg = {"mode": "WALK", "distance": 1100.0, "legGeometry": line, "steps": [step]}
            return 200, {"direct": [{"duration": 900, "legs": [leg]}]}

        self.motis_answer = answer
        status, route = self.post({"start": dead[0], "destination": dead[1], "mode": "walk"})
        self.assertEqual((200, 1100.0), (status, route["meters"]))

    def test_an_ordinary_walk_asks_motis_once(self):
        self.assertEqual(200, self.walk("heidelberg_schloss")[0])
        self.assertEqual(1, len(self.motis_requests))


class FarEndsTest(WalkingTestCase):
    def test_a_walk_that_starts_or_ends_beyond_reach_of_the_point_is_no_route(self):
        # MOTIS' only answer at Berlin's airport: 0 m long, 837 m from the destination.
        self.assertEqual((422, {"error": "no_route"}, None), self.replay("berlin_airport"))

    def test_the_middle_of_a_mall_or_a_field_keeps_its_walk_from_the_nearest_way(self):
        for name, nearest in {"limbecker_platz": 69, "open_fields": 140}.items():
            with self.subTest(name):
                self.motis_requests.clear()
                status, _, gaps = self.replay(name)
                self.assertEqual((200, nearest), (status, max(gaps)))
                self.assertEqual(1, len(self.plans()))


class NoWalkTest(WalkingTestCase):
    def test_a_walk_over_six_hours_is_too_far(self):
        # MOTIS finds nothing within its limit, and a walk only when asked at a quicker pace.
        self.assertEqual((422, {"error": "too_far"}, None), self.replay("bonn_koeln"))
        self.assertEqual(2, len(self.plans()))

    def test_points_further_apart_than_six_hours_straight_ahead_are_too_far_without_asking(self):
        body = {"start": point("52.5163,13.3777"), "destination": point("48.1374,11.5755"), "mode": "walk"}
        self.assertEqual((422, {"error": "too_far"}), self.post(body))
        self.assertEqual([], self.motis_requests)

    def test_an_island_without_a_way_to_it_has_no_route(self):
        self.assertEqual((422, {"error": "no_route"}, None), self.replay("helgoland_duene"))

    def test_points_outside_the_area_are_named_without_asking(self):
        paris, koeln = point("48.8584,2.2945"), point("50.9413,6.9583")
        outside = {"error": "outside_area", "area": "Deutschland"}
        self.assertEqual((422, {**outside, "points": ["destination"]}), self.post({"start": koeln, "destination": paris, "mode": "walk"}))
        self.assertEqual((422, {**outside, "points": ["start"]}), self.post({"start": paris, "destination": koeln, "mode": "walk"}))
        self.assertEqual([], self.motis_requests)

    def test_a_failing_motis_is_a_failure_and_never_too_far_or_no_route(self):
        body = {"start": point("50.7317,7.0969"), "destination": point("50.9413,6.9583"), "mode": "walk"}
        start, corner, door = [7.0969, 50.7317], [6.96, 50.94], [6.9583, 50.9413]
        step = {"relativeDirection": "CONTINUE", "distance": 100.0, "streetName": "", "polyline": motis_line([start, corner])}
        last = step | {"distance": 10.0, "polyline": motis_line([corner, door])}
        leg = {"mode": "WALK", "distance": 110.0, "legGeometry": motis_line([start, corner, door]), "steps": [step, last]}

        def one(**changes):
            return 200, {"direct": [{"duration": 90, "legs": [leg | changes]}]}

        self.motis_answer = lambda path, params: one()
        self.assertEqual(200, self.post(body)[0])
        for name, answer in {
            "an error": (500, {"error": "x"}),
            "no list of walks": (200, {"itineraries": []}),
            "no answer object": (200, []),
            "a walk without a length": one(distance=None),
            "a walk without legs": (200, {"direct": [{"duration": 60, "legs": []}]}),
            "something else than a walk": one(mode="BIKE"),
            "a walk without steps": one(steps=[]),
            "a step without its line": one(steps=[step, last | {"polyline": None}]),
            "a step that is none": one(steps=[step, None]),
            "steps that are shorter than the walk": one(distance=112.0),
            "steps that end before the walk does": one(steps=[step], distance=100.0),
            "steps that start after the walk does": one(steps=[last], distance=10.0),
            "steps with a gap between them": one(steps=[step, last | {"polyline": motis_line([[6.959, 50.9405], door])}]),
        }.items():
            with self.subTest(name):
                self.motis_answer = lambda path, params, answer=answer: answer
                self.assertEqual((502, {"error": "routing_unavailable"}), self.post(body))
        # Nothing found and no readable answer to whether a way leads away from the points: the reason is unknown.
        for name, away in UNREADABLE_AWAY.items():
            with self.subTest(away=name):
                self.motis_requests.clear()
                self.motis_answer = lambda path, params, away=away: away if path == ONE_TO_MANY else (200, NOTHING_FOUND)
                self.assertEqual((502, {"error": "routing_unavailable"}), self.post(body))
                self.assertEqual(2, len(self.motis_requests))
        # Nothing found and then no readable answer to the second question: the reason is unknown.
        for second in ((500, {}), (200, {"direct": [{}]}), (200, {"direct": [{"duration": 60, "legs": []}]})):
            with self.subTest(second=second):
                first = {ONE_TO_MANY: [{"duration": 200.0}] * 8, "/api/v6/plan": NOTHING_FOUND}
                self.motis_answer = lambda path, params, second=second, first=first: (
                    second if "pedestrianSpeed" in params else (200, first[path])
                )
                self.assertEqual((502, {"error": "routing_unavailable"}), self.post(body))

    def test_a_walk_that_lost_any_of_its_steps_is_a_failure(self):
        recording = recorded("walk_berlin_tiergarten")
        (whole,) = recording["body"]["direct"]
        self.assertTrue(motis.motis_walk([whole]))
        (leg,) = whole["legs"]
        for lost in range(len(leg["steps"])):
            with self.subTest(lost=lost), self.assertRaises(RuntimeError):
                motis.motis_walk([whole | {"legs": [leg | {"steps": leg["steps"][:lost] + leg["steps"][lost + 1 :]}]}])

    def test_an_answer_that_trickles_in_ends_at_the_time_limit_too(self):
        """Each piece comes well within the limit, all of them together do not. MOTIS sends no length and closes after the answer."""
        with socket.create_server(("127.0.0.1", 0)) as listener:

            def trickle():
                connection, _ = listener.accept()
                with connection:
                    connection.recv(65536)
                    connection.sendall(b"HTTP/1.1 200 OK\r\nConnection: close\r\n\r\n")
                    # Until the gateway hangs up, which is what frees its thread.
                    with contextlib.suppress(OSError):
                        for pause in (0.25, 0.25, 5):
                            connection.sendall(b" " * 50)
                            connection.settimeout(pause)
                            with contextlib.suppress(TimeoutError):
                                connection.recv(1)

            upstream = threading.Thread(target=trickle)
            upstream.start()
            router = motis.MotisRouter(f"http://127.0.0.1:{listener.getsockname()[1]}")
            began = time.monotonic()
            with patch.object(motis, "WALK_BUDGET_SECONDS", 0.6), self.assertRaises(motis.TimedOut):
                router.walk(point("50.9413,6.9583"), point("50.9364,6.9469"))
            upstream.join()
            took = time.monotonic() - began
        self.assertLess(took, 0.95)

    def test_time_spent_waiting_for_the_headers_counts_for_the_body_too(self):
        with socket.create_server(("127.0.0.1", 0)) as listener:

            def late():
                connection, _ = listener.accept()
                with connection:
                    connection.recv(65536)
                    time.sleep(0.4)
                    connection.sendall(b"HTTP/1.1 200 OK\r\nConnection: close\r\n\r\n")
                    connection.settimeout(5)
                    # No body: this ends when the gateway hangs up.
                    with contextlib.suppress(OSError):
                        connection.recv(1)

            upstream = threading.Thread(target=late)
            upstream.start()
            router = motis.MotisRouter(f"http://127.0.0.1:{listener.getsockname()[1]}")
            began = time.monotonic()
            with patch.object(motis, "WALK_BUDGET_SECONDS", 0.6), self.assertRaises(motis.TimedOut):
                router.walk(point("50.9413,6.9583"), point("50.9364,6.9469"))
            upstream.join()
            took = time.monotonic() - began
        self.assertLess(took, 0.9)

    def test_both_questions_together_stay_within_one_time_limit(self):
        def slow(path, params):
            time.sleep(0.25)
            return 200, NOTHING_FOUND

        self.motis_answer = slow
        body = {"start": point("50.7317,7.0969"), "destination": point("50.9413,6.9583"), "mode": "walk"}
        with patch.object(motis, "WALK_BUDGET_SECONDS", 0.4):
            self.assertEqual((502, {"error": "routing_unavailable"}), self.post(body))
        # Each question alone fits the limit, so only what the first one took can have ended the second.
        self.assertEqual(2, len(self.motis_requests))
        # The app waits 25 s.
        self.assertLessEqual(motis.WALK_BUDGET_SECONDS, 15)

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
        self.assertEqual((502, {"error": "routing_unavailable"}), self.walk("heidelberg_schloss"))
        self.assertEqual([], self.motis_requests)

    def test_one_sender_can_plan_ten_times_at_once_with_all_three_routes_and_no_more(self):
        server.LIMITER = server.RateLimiter(clock=lambda: 1000.0)
        self.manifest["car"] = {"bounds": [5.8, 47.2, 15.1, 55.1]}
        self.recordings = {"heidelberg": recorded("walk_heidelberg_schloss")}
        params = self.recordings["heidelberg"]["request"]["params"]
        body = {"start": point(params["fromPlace"]), "destination": point(params["toPlace"])}
        answers = [self.post({**body, "mode": mode}, sender="203.0.113.7")[0] for _ in range(10) for mode in ("bicycle", "car", "walk")]
        self.assertEqual([200] * 30, answers)
        walks = len(self.motis_requests)
        self.assertEqual((429, {"error": "rate_limited"}), self.post({**body, "mode": "walk"}, sender="203.0.113.7"))
        self.assertEqual((10, 10), (walks, len(self.motis_requests)))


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
            [
                ("DEPART", None, None),
                ("CONTINUE", None, "stairs"),
                ("CONTINUE", "A", None),
                ("RIGHT", None, "stairs"),
                ("CONTINUE", None, None),
            ],
            shown(steps),
        )

    def walked(self, *points, stairs=(), names=None):
        """The steps of a way through these points; stairs are the numbers of its pieces that are some, names their streets."""
        pieces = [
            self.step(a, b, street=(names or {}).get(index, ""), direction="STAIRS" if index in stairs else "CONTINUE")
            for index, (a, b) in enumerate(itertools.pairwise(points))
        ]
        return [(step["turn"], step["street"], step.get("way"), round(step["meters"])) for step in motis.walk_steps(pieces)]

    def test_a_step_to_the_left_before_a_turn_to_the_right_is_never_a_turn_to_the_right_alone(self):
        self.assertEqual(
            [("DEPART", None, None, 100), ("LEFT", None, None, 14), ("SHARP_RIGHT", None, None, 121)],
            self.walked((0, 0), (0, 100), (-14, 100), (100, 140)),
        )
        # The same corner inside one piece of MOTIS.
        inside = [self.step((0, 0), (0, 100)), self.step((0, 100), (-14, 100), (100, 140))]
        self.assertEqual(["DEPART", "LEFT", "SHARP_RIGHT"], [step["turn"] for step in motis.walk_steps(inside)])
        # 14.99 m by the line, 15 m as MOTIS rounds it: alike in one piece and in three.
        corners = (0, 0), (0, 100), (14.99, 100), (14.99, 200)
        pieces = [
            self.step(*ends) | {"distance": meters} for ends, meters in zip(itertools.pairwise(corners), (100.0, 15.0, 100.0), strict=True)
        ]
        whole = self.step(*corners) | {"distance": 215.0}
        self.assertEqual(shown(motis.walk_steps([whole])), shown(motis.walk_steps(pieces)))
        # Straight back over the same way there is no side to name.
        self.assertEqual(
            [("DEPART", None, None, 100), ("LEFT", None, None, 14), ("UTURN", None, None, 114), ("LEFT", None, None, 40)],
            self.walked((0, 0), (0, 100), (-14, 100), (100, 100), (100, 140)),
        )

    def test_a_street_between_two_flights_of_stairs_is_no_landing(self):
        way = (0, 0), (0, 50), (0, 55), (25, 55), (25, 60), (25, 100)
        self.assertEqual(
            [
                ("DEPART", "A", None, 50),
                ("CONTINUE", None, "stairs", 5),
                ("RIGHT", "B", None, 25),
                ("LEFT", None, "stairs", 5),
                ("CONTINUE", "C", None, 40),
            ],
            self.walked(*way, stairs=(1, 3), names={0: "A", 2: "B", 4: "C"}),
        )
        # Without a name it still is a way of its own when it turns.
        self.assertEqual([5, 5], [meters for *_, way, meters in self.walked(*way, stairs=(1, 3)) if way])
        self.assertEqual([35], [meters for *_, way, meters in self.walked((0, 0), (0, 5), (0, 30), (0, 35), stairs=(0, 2)) if way])

    def test_the_last_turn_counts_however_short_the_way_after_it(self):
        self.assertEqual([("DEPART", None, None, 100), ("RIGHT", None, None, 10)], self.walked((0, 0), (0, 100), (10, 100)))
        self.assertEqual([("DEPART", None, None, 10), ("RIGHT", None, None, 100)], self.walked((0, 0), (0, 10), (100, 10)))
        # The last metres to the door are where the destination lies, not a turn.
        self.assertEqual([("DEPART", None, None, 104)], self.walked((0, 0), (0, 100), (4, 100)))

    def test_level_way_is_no_part_of_the_stairs_beside_it(self):
        self.assertEqual([("DEPART", None, "stairs", 5), ("CONTINUE", None, None, 10)], self.walked((0, 0), (0, 5), (0, 15), stairs=(0,)))
        self.assertEqual([("DEPART", None, None, 10), ("CONTINUE", None, "stairs", 5)], self.walked((0, 0), (0, 10), (0, 15), stairs=(1,)))

    def test_small_steps_aside_do_not_add_up_to_a_hidden_change_of_direction(self):
        """Up a slope in zigzag: each piece alone would pass for a jog, together they lead as far west as north."""
        zigzag = [(0, 0), (0, 100)]
        for number in range(1, 5):
            zigzag += [(-12 * number, 88 + 12 * number), (-12 * number, 100 + 12 * number)]
        turns = [turn for turn, *_ in self.walked(*zigzag)]
        self.assertIn("LEFT", turns)

    def test_an_unreadable_step_is_an_error(self):
        step = self.step((0, 0), (0, 100))
        for steps in (None, [], [step, None], [step, {}], [step, {"distance": 5.0, "polyline": None}], [step, step | {"distance": -1.0}]):
            with self.subTest(steps), self.assertRaises(RuntimeError):
                motis.walk_steps(steps)


def angle(coming, going):
    return (going - coming + 540) % 360 - 180


def side(turn):
    return "RIGHT" if turn.endswith("RIGHT") else "LEFT" if turn.endswith("LEFT") else None


class WalkStepPropertiesTest(unittest.TestCase):
    """What must hold for every walk, whatever its shape: the steps cover it, stairs are stairs, and no turn is hidden or told to
    the wrong side."""

    def assert_covers(self, raw, steps):
        """The steps start where pieces of the way start, in order, and each is as long as the pieces up to the next. Returns the
        number of the piece each step starts with."""
        starts = [motis.motis_geometry(piece["polyline"])[0] for piece in raw]
        found, index = [], 0
        for step in steps:
            index = starts.index(step["at"], index)
            found.append(index)
            index += 1
        self.assertEqual(0, found[0])
        for step, (first, last) in zip(steps, itertools.pairwise([*found, len(raw)]), strict=True):
            self.assertAlmostEqual(sum(piece["distance"] for piece in raw[first:last]), step["meters"])
        return found

    def assert_stairs(self, raw, steps, found):
        """A step of stairs starts and ends with some, with no more than a landing between them, and no other step has any."""
        for step, (first, last) in zip(steps, itertools.pairwise([*found, len(raw)]), strict=True):
            stairs = [piece["relativeDirection"] == "STAIRS" for piece in raw[first:last]]
            if step.get("way") != "stairs":
                self.assertFalse(any(stairs))
                continue
            self.assertTrue(stairs[0] and stairs[-1])
            names = {piece["streetName"] for piece, some in zip(raw[first:last], stairs, strict=True) if some}
            for some, group in itertools.groupby(zip(raw[first:last], stairs, strict=True), key=lambda item: item[1]):
                level = [piece for piece, _ in group]
                if not some:
                    self.assertLessEqual(sum(piece["distance"] for piece in level), 30)
                    self.assertLessEqual({piece["streetName"] for piece in level}, names | {""})

    def way(self, legs):
        """MOTIS' steps for (heading, metres, stairs, street) after each other."""
        x = y = 0.0
        raw = []
        for heading, meters, stairs, street in legs:
            a = (x, y)
            x, y = x + meters * math.sin(math.radians(heading)), y + meters * math.cos(math.radians(heading))
            line = motis_line([[6.95 + px / 70_059, 50.94 + py / 111_195] for px, py in (a, (x, y))], 7)
            raw.append(
                {"relativeDirection": "STAIRS" if stairs else "CONTINUE", "distance": meters, "streetName": street, "polyline": line}
            )
        return raw

    def test_every_recorded_walk(self):
        walks = list(recorded_walks())
        self.assertGreater(len(walks), 300)
        lifts = 0
        for leg in walks:
            steps = motis.walk_steps(leg["steps"])
            lifts += any(piece["relativeDirection"] == "ELEVATOR" and not piece["distance"] for piece in leg["steps"])
            raw = self.at_corners(leg["steps"])
            self.assertAlmostEqual(leg["distance"], sum(step["meters"] for step in steps))
            self.assert_stairs(raw, steps, self.assert_covers(raw, steps))
        self.assertGreater(lifts, 0)

    def at_corners(self, raw):
        """MOTIS' pieces cut at each of their corners; a lift without a length covers nothing."""
        cut = []
        for piece in raw:
            if piece["distance"] or piece["relativeDirection"] != "ELEVATOR":
                line = motis.motis_geometry(piece["polyline"])
                total = motis.meters_along(line)
                for a, b in itertools.pairwise(line) if total else [line]:
                    share = motis.meters_along([a, b]) / total if total else 1
                    cut.append(piece | {"polyline": motis_line([a, b], 7), "distance": piece["distance"] * share})
        return cut

    def recut(self, raw, chance):
        """The same way from other pieces: neighbours with the same name merged, then cut at random points."""
        cut = []
        for (street, direction), group in itertools.groupby(raw, key=lambda piece: (piece["streetName"], piece["relativeDirection"])):
            line = []
            for piece in group:
                points = motis.motis_geometry(piece["polyline"])
                line += points[1:] if line else points
            pieces = [line[:1]]
            for a, b in itertools.pairwise(line):
                if chance.random() < 0.3:
                    part = chance.random()
                    middle = [round(p + (q - p) * part, 7) for p, q in zip(a, b, strict=True)]
                    pieces[-1].append(middle)
                    pieces.append([middle])
                pieces[-1].append(b)
                if chance.random() < 0.3:
                    pieces.append([b])
            cut += [
                {
                    "relativeDirection": direction,
                    "streetName": street,
                    "distance": float(round(motis.meters_along(points))),
                    "polyline": motis_line(points, 7),
                }
                for points in pieces
                if len(points) > 1
            ]
        return cut

    def test_the_steps_are_the_same_however_motis_cuts_the_way(self):
        chance = random.Random(402)
        ways = [[step for step in leg["steps"] if step["polyline"]["points"]] for leg in recorded_walks()]
        for _ in range(1500):
            legs, heading = [], 0.0
            for _ in range(chance.randint(2, 12)):
                heading += chance.uniform(-170, 170)
                legs.append((heading, chance.randint(3, 60), chance.random() < 0.15, chance.choice(["", "", "", "A"])))
            ways.append(self.way(legs))
        for raw in ways:
            steps = motis.walk_steps(raw)
            other = motis.walk_steps(self.recut(raw, chance))
            with self.subTest(way=[(motis.motis_geometry(piece["polyline"]), piece["streetName"]) for piece in raw]):
                self.assertEqual(shown(steps), shown(other))
                self.assertEqual([step["at"] for step in steps], [step["at"] for step in other])

    def test_random_walks_of_any_shape(self):
        chance = random.Random(400)
        for _ in range(3000):
            legs, heading = [], 0.0
            for _ in range(chance.randint(1, 14)):
                heading += chance.choice([0, 0, chance.uniform(-180, 180), 90, -90])
                legs.append(
                    (heading, chance.choice([1, 3, 6, 10, 14, 20, 40, 90]), chance.random() < 0.2, chance.choice(["", "", "A", "B"]))
                )
            with self.subTest(legs=legs):
                raw = self.way(legs)
                steps = motis.walk_steps(raw)
                self.assert_stairs(raw, steps, self.assert_covers(raw, steps))

    def test_no_turn_is_hidden_or_told_to_the_wrong_side(self):
        """Long straight stretches, each two joined directly or by a jog. What the directions really do there is known, so every
        bend is either told, to its own side, or the way goes on, or the told turn beside it leads the same way. Only a flight
        of stairs may turn within itself, at its landings."""
        chance = random.Random(401)
        for _ in range(4000):
            legs, junctions, heading = [(0.0, 60, False, "")], [], 0.0
            for _ in range(chance.randint(1, 5)):
                first = len(legs)
                if chance.random() < 0.7:
                    legs.append((heading + chance.uniform(-170, 170), chance.randint(6, 14), False, chance.choice(["", "", "J"])))
                heading += chance.uniform(-170, 170)
                legs.append((heading, chance.randint(20, 90), chance.random() < 0.15, chance.choice(["", "", "A", "B"])))
                junctions.append((first, len(legs)))
            if chance.random() < 0.5:
                legs.append((heading + chance.uniform(-170, 170), chance.randint(6, 14), False, ""))
                junctions.append((len(legs) - 1, len(legs)))
            with self.subTest(legs=legs):
                raw = self.way(legs)
                steps = motis.walk_steps(raw)
                found = self.assert_covers(raw, steps)
                told = {index: step["turn"] for index, step in zip(found, steps, strict=True)}
                ends = zip(steps, itertools.pairwise([*found, len(raw)]), strict=True)
                on_stairs = {index for step, (start, end) in ends if step.get("way") == "stairs" for index in range(start + 1, end)}
                for first, end in junctions:
                    bends = {index: angle(legs[index - 1][0], legs[index][0]) for index in range(first, end)}
                    net = angle(legs[first - 1][0], legs[end - 1][0])
                    here = {index: side(told[index]) for index in bends if index in told}
                    for index, bend in bends.items():
                        own = "RIGHT" if bend > 0 else "LEFT"
                        if here.get(index):
                            # A junction without a bend of its own tells the one the way took just before it.
                            self.assertEqual(own if abs(bend) >= 25 else "RIGHT" if net > 0 else "LEFT", here[index])
                        elif abs(bend) >= 61 and told.get(index) != "UTURN" and index not in on_stairs:
                            winds = abs(net) < 26 or (net * bend > 0 and abs(net) < 61)
                            self.assertTrue(
                                winds or own in here.values(), f"bend {bend:.0f} at {index}, net {net:.0f}, is not told: {told}"
                            )


if __name__ == "__main__":
    unittest.main()
