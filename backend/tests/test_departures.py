"""POST /departures: the next departures of a stop and the lines that serve it, read from what MOTIS 2.11.4 really answered on
the production release on 8.12.2026 (recorded through the gateway container; Köln Hbf at 09:43, the night at Waldbröl for
02:00)."""

import sys
import threading
import time
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import motis
import server
from test_planning import GatewayTestCase, local, recorded

KOELN_HBF = {"lat": 50.9430, "lon": 6.9589}
# Between the bus station and Denkmalstraße, a little nearer to the bus station.
WALDBROEL = {"lat": 50.877, "lon": 7.614}
# A bus platform of Bonn Hbf: the nearest stops are Bonn Hbf's, the one named is 160 m away.
BONN_HBF_BUS = {"lat": 50.731853, "lon": 7.099997}


class StopTestCase(GatewayTestCase):
    """MOTIS answers as recorded, by path."""

    def setUp(self):
        super().setUp()
        self.manifest = {"transitRouter": "motis", "osm": {"bounds": [5.8, 47.2, 15.1, 55.1]}, "planningAreas": {"transit": "Deutschland"}}
        self.realtime_status = {"fresh": True}
        self.answers = {}
        self.motis_answer = lambda path, params: self.answers.get(path, (500, {"error": "unexpected"}))

    def record(self, stops=None, times=None):
        for path, name in (("/api/v6/map/stops", stops), ("/api/v6/stoptimes", times)):
            if name:
                recording = recorded(name)
                self.answers[path] = (recording["status"], recording["body"])

    def departures(self, body):
        return self.post(body, "/departures")

    def times_asked(self):
        return [params for path, params in self.motis_requests if path == "/api/v6/stoptimes"]


class DeparturesTest(StopTestCase):
    def test_a_station_with_several_platforms_is_one_stop_with_its_trains_from_both_timetables(self):
        self.record("departures_stops_koeln_hbf", "departures_koeln_hbf")
        status, answer = self.departures({"point": KOELN_HBF, "name": "Köln Hauptbahnhof", "limit": 3})
        self.assertEqual(200, status)
        # The map's station is matched by name to one of MOTIS' four stops called Köln Hbf; MOTIS adds the others itself.
        (asked,) = self.times_asked()
        self.assertIn(asked["stopId"], {"fv_5rgf", "delfi_de:05315:11201", "delfi_de:05315:11201_G", "delfi_de:05315:11201:7:74"})
        self.assertEqual(("8", "7200", "REALTIME"), (asked["n"], asked["window"], asked["realtimeMode"]))
        self.assertEqual("Köln Hbf", answer["stop"]["name"])
        self.assertEqual(
            [("RB25", "Köln Hansaring", "09:37"), ("S19", "Hennef Blankenberg Bf", "09:41"), ("ICE 79", "Bruxelles Midi", "09:43")],
            [(d["line"], d["headsign"], local(d["scheduled"])) for d in answer["departures"]],
        )
        # Departures come from DELFI's station and from gtfs.de's long-distance stop alike.
        stops = {d["stop"] for d in answer["departures"]}
        self.assertEqual({"delfi_de:05315:11201", "fv_5rgf"}, stops)
        lines = [(line["line"], line["mode"], line.get("service")) for line in answer["lines"]]
        self.assertEqual(("IC 35", "RAIL", "LONG_DISTANCE"), lines[0])
        kinds = [service for _, _, service in lines]
        self.assertEqual(sorted(kinds, key=["LONG_DISTANCE", "REGIONAL", "SUBURBAN"].index), kinds)
        self.assertEqual(
            ["RB24", "RB25", "RB26", "RB27", "RB38", "RB48", "RE1", "RE5", "RE7", "RE8", "RE9", "RE22", "S6", "S11", "S12", "S19"],
            [label for label, _, service in lines if service != "LONG_DISTANCE"],
        )
        self.assertEqual(len(lines), len(set(lines)))
        self.assertIn({"line": "RE1", "mode": "RAIL", "service": "REGIONAL", "color": "#c00000", "textColor": "#ffffff"}, answer["lines"])

    def test_realtime_and_timetable_stay_apart(self):
        self.record("departures_stops_koeln_hbf", "departures_koeln_hbf")
        _, answer = self.departures({"point": KOELN_HBF, "name": "Köln Hbf", "limit": 3})
        late, _, timetable_only = answer["departures"]
        self.assertTrue(answer["live"])
        # RB25 runs six minutes late by realtime; ICE 79 has no realtime, so it has no expected time and is not live.
        self.assertEqual((True, "09:37", "09:43"), (late["live"], local(late["scheduled"]), local(late["expected"])))
        self.assertEqual((False, "09:43", None), (timetable_only["live"], local(timetable_only["scheduled"]), timetable_only["expected"]))

    def test_without_fresh_realtime_the_board_is_the_timetable_as_planned(self):
        self.realtime_status = {"fresh": False}
        self.record("departures_stops_koeln_hbf", "departures_koeln_hbf_planned")
        _, answer = self.departures({"point": KOELN_HBF, "name": "Köln Hbf", "limit": 20})
        self.assertEqual("OFF", self.times_asked()[0]["realtimeMode"])
        self.assertFalse(answer["live"])
        self.assertEqual(20, len(answer["departures"]))
        self.assertTrue(all(not d["live"] and d["expected"] is None for d in answer["departures"]))
        # Asked as planned, the realtime platform lookup is not asked either.
        self.assertEqual([], self.platform_requests)

    def test_a_cancelled_departure_stays_on_the_board_without_an_expected_time(self):
        self.record(times="departures_koeln_breslauer_platz")
        status, answer = self.departures({"stop": "delfi_de:05315:11212:2:33", "limit": 6})
        self.assertEqual(200, status)
        self.assertEqual("delfi_de:05315:11212:2:33", self.times_asked()[0]["stopId"])
        self.assertEqual([], [path for path, _ in self.motis_requests if path == "/api/v6/map/stops"])
        rows = [(d["line"], d["mode"], d["headsign"], local(d["scheduled"]), d["cancelled"]) for d in answer["departures"]]
        self.assertEqual(("16", "TRAM", "Köln Sürth Bf", "09:48", True), rows[4])
        self.assertEqual(1, sum(cancelled for *_, cancelled in rows))
        self.assertIsNone(answer["departures"][4]["expected"])
        # Several platforms of Breslauer Platz on one board, each with its own.
        self.assertEqual(["2", "1", "3", "7", "3", "2"], [d["platform"] for d in answer["departures"]])

    def test_a_stop_without_departures_in_the_next_hours_names_the_next_ones(self):
        self.record("departures_stops_waldbroel", "departures_waldbroel_night")
        status, answer = self.departures({"point": WALDBROEL, "name": "Denkmalstraße", "date": "2026-12-09", "time": "01:00"})
        self.assertEqual(200, status)
        self.assertEqual(
            ("2026-12-09T00:00:00Z", "delfi_de:05374:46141:2:21"), (self.times_asked()[0]["time"], self.times_asked()[0]["stopId"])
        )
        self.assertEqual(["05:22", "05:59", "06:22"], [local(d["scheduled"]) for d in answer["departures"]])
        self.assertEqual([{"line": "302", "mode": "BUS", "color": None, "textColor": None}], answer["lines"])

    def test_the_stop_named_wins_over_a_nearer_one(self):
        self.record("departures_stops_waldbroel", "departures_waldbroel_night")
        self.departures({"point": WALDBROEL, "name": "Busbahnhof"})
        self.assertTrue(self.times_asked()[0]["stopId"].startswith("delfi_de:05374:46131:"))
        self.departures({"point": WALDBROEL})
        self.assertTrue(self.times_asked()[1]["stopId"].startswith("delfi_de:05374:46131:"))
        self.record("departures_stops_bonn_poppelsdorfer_allee", "departures_waldbroel_night")
        self.departures({"point": BONN_HBF_BUS, "name": "Poppelsdorfer Allee"})
        self.assertTrue(self.times_asked()[2]["stopId"].startswith("delfi_de:05314:61120:"))
        # Without a name that fits, the nearest stop.
        self.departures({"point": BONN_HBF_BUS, "name": "Kaiserplatz"})
        self.assertTrue(self.times_asked()[3]["stopId"].startswith("delfi_de:05314:61101:"))

    def test_platforms_missing_in_the_timetable_come_from_the_siri_deliveries(self):
        self.record("departures_stops_koeln_hbf", "departures_koeln_hbf")
        self.realtime_platforms = {"3509310377": {"20261208": {"de:05315:11201": ["4", "5"]}}}
        _, answer = self.departures({"point": KOELN_HBF, "name": "Köln Hbf", "limit": 3})
        self.assertEqual(["5", None, None], [d["platform"] for d in answer["departures"]])
        self.assertIn("3509310377", self.platform_requests[0])

    def test_no_stop_near_the_point_and_an_unknown_stop_are_the_clients_to_hear(self):
        self.answers["/api/v6/map/stops"] = (200, [])
        self.assertEqual((422, {"error": "no_stop"}), self.departures({"point": KOELN_HBF, "name": "Köln Hbf"}))
        self.answers["/api/v6/stoptimes"] = (404, {"error": "Could not find timetable location"})
        self.assertEqual((422, {"error": "no_stop"}), self.departures({"stop": "delfi_gone"}))

    def test_motis_down_or_unreadable_is_an_error_not_an_empty_board(self):
        self.answers["/api/v6/stoptimes"] = (500, {})
        self.assertEqual((502, {"error": "routing_unavailable"}), self.departures({"stop": "delfi_de:05315:11201"}))
        self.answers["/api/v6/stoptimes"] = (200, {"stopTimes": [{"mode": "BUS"}], "place": {}})
        self.assertEqual((502, {"error": "routing_unavailable"}), self.departures({"stop": "delfi_de:05315:11201"}))
        self.upstreams["transit"].shutdown()
        self.upstreams["transit"].server_close()
        self.assertEqual((502, {"error": "routing_unavailable"}), self.departures({"stop": "delfi_de:05315:11201"}))

    def test_invalid_requests(self):
        for body in (
            {},
            {"stop": "a,b"},
            {"stop": 5},
            {"point": {"lat": 91, "lon": 0}},
            {"stop": "x", "limit": 0},
            {"stop": "x", "limit": 21},
            {"stop": "x", "limit": True},
            {"stop": "x", "date": "2026-12-08"},
            {"stop": "x", "date": "2026-12-08", "time": "25:00"},
            {"point": KOELN_HBF, "name": "x"},
        ):
            self.assertEqual((400, {"error": "invalid_request"}), self.departures(body), body)
        self.assertEqual([], self.motis_requests)

    def test_a_time_outside_the_timetable(self):
        self.answers["/api/v6/stoptimes"] = recorded("error_outside_schedule")["status"], recorded("error_outside_schedule")["body"]
        status, answer = self.departures({"stop": "delfi_de:05315:11201", "date": "2027-03-01", "time": "08:00"})
        self.assertEqual((422, "outside_schedule"), (status, answer["error"]))


class LineOrderTest(unittest.TestCase):
    def test_lines_by_kind_then_by_number(self):
        lines = [
            {"line": label, "mode": mode, **({"service": service} if service else {}), "color": None, "textColor": None}
            for label, mode, service in [
                ("133", "BUS", None),
                ("16", "TRAM", None),
                ("S12", "RAIL", "SUBURBAN"),
                ("5", "TRAM", None),
                ("RE1", "RAIL", "REGIONAL"),
                ("N6", "BUS", None),
                ("ICE", "RAIL", "LONG_DISTANCE"),
                ("16", "TRAM", None),
                ("U2", "SUBWAY", None),
            ]
        ]
        self.assertEqual(
            ["ICE", "RE1", "S12", "U2", "5", "16", "133", "N6"],
            [line["line"] for line in motis.stop_lines(lines)],
        )


def feature(lon, lat, **properties):
    return {"type": "Feature", "geometry": {"type": "Point", "coordinates": [lon, lat]}, "properties": properties}


class StopsInSearchTest(StopTestCase):
    """A stop among the search hits carries its lines, and a place names the nearest stop with its lines (/search, /place)."""

    def test_a_stop_hit_carries_its_lines_and_other_hits_stay_as_they_were(self):
        self.record("departures_stops_koeln_hbf", "departures_koeln_hbf")
        self.search_answer = {
            "features": [
                feature(KOELN_HBF["lon"], KOELN_HBF["lat"], name="Köln Hauptbahnhof", osm_key="railway", osm_value="station", city="Köln"),
                feature(6.9583, 50.9413, name="Domplatte", osm_key="place", osm_value="square", city="Köln"),
            ]
        }
        status, body = self.post({"query": "Köln Hbf"}, "/search")
        self.assertEqual(200, status)
        station, square = body["places"]
        self.assertIn({"line": "RE1", "mode": "RAIL", "service": "REGIONAL", "color": "#c00000", "textColor": "#ffffff"}, station["lines"])
        self.assertNotIn("lines", square)
        # Only the stop was looked up, as planned (no realtime), and only the public place's own point went to the timetable.
        (asked,) = self.times_asked()
        self.assertEqual("OFF", asked["realtimeMode"])
        self.assertEqual(1, len([path for path, _ in self.motis_requests if path == "/api/v6/map/stops"]))

    def test_without_an_answer_of_the_timetable_the_search_still_answers(self):
        self.search_answer = {
            "features": [feature(KOELN_HBF["lon"], KOELN_HBF["lat"], name="Köln Hauptbahnhof", osm_key="railway", osm_value="station")]
        }
        status, body = self.post({"query": "Köln Hbf"}, "/search")
        self.assertEqual(200, status)
        self.assertEqual("Köln Hauptbahnhof", body["places"][0]["name"])
        self.assertNotIn("lines", body["places"][0])

    def test_a_place_names_its_nearest_stop_with_lines(self):
        self.record("departures_stops_koeln_hbf", "departures_koeln_hbf")
        # The Dom's square, about 150 m from the station's stops.
        square = {"lat": 50.9418, "lon": 6.9578}
        self.search_answer = {"features": [feature(square["lon"], square["lat"], name="Domplatte", osm_key="place", osm_value="square")]}
        status, body = self.post({"name": "Domplatte", "point": square}, "/place")
        self.assertEqual(200, status)
        stop = body["place"]["nearestStop"]
        self.assertEqual("Köln Dom/Hbf", stop["name"])
        self.assertLess(stop["meters"], 400)
        self.assertIn("RE1", [line["line"] for line in stop["lines"]])

    def test_a_place_far_from_any_stop_names_none(self):
        self.answers["/api/v6/map/stops"] = (200, [])
        square = {"lat": 50.9418, "lon": 6.9578}
        self.search_answer = {"features": [feature(square["lon"], square["lat"], name="Domplatte", osm_key="place", osm_value="square")]}
        status, body = self.post({"name": "Domplatte", "point": square}, "/place")
        self.assertEqual(200, status)
        self.assertNotIn("nearestStop", body["place"])

    def test_a_nearest_stop_without_lines_gives_way_to_the_next_one(self):
        times = recorded("departures_koeln_hbf")
        square = {"lat": 50.9418, "lon": 6.9578}
        stops = [
            {"stopId": "school", "name": "Schulhof", "lat": 50.9419, "lon": 6.9579},
            {"stopId": "dom", "name": "Köln Dom/Hbf", "lat": 50.9425, "lon": 6.9583},
        ]

        def answer(path, params):
            if path == "/api/v6/map/stops":
                return 200, stops
            if params["stopId"] == "school":
                return 200, {"place": {"name": "Schulhof"}, "stopTimes": []}
            return times["status"], times["body"]

        self.motis_answer = answer
        self.search_answer = {"features": [feature(square["lon"], square["lat"], name="Domplatte", osm_key="place", osm_value="square")]}
        status, body = self.post({"name": "Domplatte", "point": square}, "/place")
        self.assertEqual(200, status)
        self.assertEqual("Köln Dom/Hbf", body["place"]["nearestStop"]["name"])
        self.assertEqual(["school", "dom"], [params["stopId"] for params in self.times_asked()])

    def test_a_place_that_is_a_stop_names_no_other_stop(self):
        self.record("departures_stops_koeln_hbf", "departures_koeln_hbf")
        self.search_answer = {
            "features": [feature(KOELN_HBF["lon"], KOELN_HBF["lat"], name="Köln Hauptbahnhof", osm_key="railway", osm_value="stop")]
        }
        status, body = self.post({"name": "Köln Hauptbahnhof", "point": KOELN_HBF}, "/place")
        self.assertEqual(200, status)
        self.assertNotIn("nearestStop", body["place"])
        self.assertEqual([], self.motis_requests)

    def test_a_hanging_timetable_holds_a_search_and_a_place_only_briefly(self):
        released = threading.Event()
        self.addCleanup(released.set)

        def hang(path, params):
            released.wait(10)
            return 500, {"error": "late"}

        self.motis_answer = hang
        original = server.STOP_EXTRAS_SECONDS
        server.STOP_EXTRAS_SECONDS = 0.3
        self.addCleanup(setattr, server, "STOP_EXTRAS_SECONDS", original)
        stations = [
            feature(KOELN_HBF["lon"] + index / 1000, KOELN_HBF["lat"], name=f"Halt {index}", osm_key="highway", osm_value="bus_stop")
            for index in range(4)
        ]
        self.search_answer = {"features": stations}
        started = time.monotonic()
        status, body = self.post({"query": "Halt"}, "/search")
        self.assertEqual(200, status)
        self.assertTrue(body["places"])
        self.assertTrue(all("lines" not in hit for hit in body["places"]))
        square = {"lat": 50.9418, "lon": 6.9578}
        self.search_answer = {"features": [feature(square["lon"], square["lat"], name="Domplatte", osm_key="place", osm_value="square")]}
        status, body = self.post({"name": "Domplatte", "point": square}, "/place")
        self.assertEqual(200, status)
        self.assertNotIn("nearestStop", body["place"])
        # Four stops asked at once and the place each wait once for the deadline, not one after another for MOTIS' 20 s.
        self.assertLess(time.monotonic() - started, 2.0)
        self.assertEqual(5, len([path for path, _ in self.motis_requests if path == "/api/v6/map/stops"]))

    def test_after_a_hanging_timetable_the_next_search_gets_its_lines_again(self):
        released = threading.Event()
        self.addCleanup(released.set)
        hanging = True

        def answer(path, params):
            if hanging:
                released.wait(10)
                return 500, {"error": "late"}
            return self.answers.get(path, (500, {"error": "unexpected"}))

        self.motis_answer = answer
        original = server.STOP_EXTRAS_SECONDS
        server.STOP_EXTRAS_SECONDS = 0.2
        self.addCleanup(setattr, server, "STOP_EXTRAS_SECONDS", original)
        stops = [
            feature(KOELN_HBF["lon"] + index / 1000, KOELN_HBF["lat"], name=f"Halt {index}", osm_key="highway", osm_value="bus_stop")
            for index in range(4)
        ]
        self.search_answer = {"features": stops}
        # Three searches while typing: more requests than workers, of which only the started ones run on.
        for _ in range(3):
            self.assertEqual(200, self.post({"query": "Halt"}, "/search")[0])
        hanging = False
        released.set()
        self.record("departures_stops_koeln_hbf", "departures_koeln_hbf")
        self.search_answer = {
            "features": [feature(KOELN_HBF["lon"], KOELN_HBF["lat"], name="Köln Hauptbahnhof", osm_key="railway", osm_value="station")]
        }
        server.STOP_EXTRAS_SECONDS = 2.0
        status, body = self.post({"query": "Köln Hbf"}, "/search")
        self.assertEqual(200, status)
        self.assertIn("RE1", [line["line"] for line in body["places"][0]["lines"]])
        # The requests nobody waited for any more were dropped before they reached MOTIS.
        self.assertLess(len([path for path, _ in self.motis_requests if path == "/api/v6/map/stops"]), 3 * 4 + 1)


if __name__ == "__main__":
    unittest.main()
