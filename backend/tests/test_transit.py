"""The planner's rules (transit.py) against a stand-in router with ready-made connections. What MOTIS answers and how the
gateway reads it is tested in test_planning.py."""

import sys
import threading
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import transit
from release import Release
from transit import Connection, NotPlannable, OutsideSchedule, Place, Plan, Unavailable

MINUTE = 60_000
BONN = {"lat": 50.7317, "lon": 7.0969}
KOELN = {"lat": 50.943, "lon": 6.9589}
BEUEL = {"lat": 50.7377, "lon": 7.126}
BERLIN = {"lat": 52.5251, "lon": 13.3694}
MANIFEST = {
    "transitRouter": "motis",
    "osm": {"bounds": [5.8, 47.2, 15.1, 55.1]},
    "timetable": {"firstDay": "2026-11-21", "lastDay": "2026-12-21", "feeds": {"rv": {"longDistanceRoutes": 50}}},
    "planningAreas": {"transit": "Deutschland"},
    "rental": {"attribution": "nextbike"},
}


def ride(leaves, arrives, transfers=0, cancelled=False, line="RB26"):
    """A connection leaving and arriving that many minutes after 8:00, with one ride."""
    start = 1796198400000
    return Connection(start + leaves * MINUTE, start + arrives * MINUTE, transfers, cancelled, [{"mode": "RAIL", "line": line}])


class Router:
    """Answers each timetable ("planned", "running", "annotated") and way to the stops (Query.access) with what the test set."""

    def __init__(self, plans):
        self.plans, self.queries, self.lock = plans, [], threading.Lock()

    def place(self, location):
        return Place(
            {"lat": location["lat"], "lon": location["lon"]},
            "rv_bonn_hbf" if location.get("station") else location.get("stop"),
            named=bool(location.get("stop")),
        )

    def plan(self, query, timetable):
        with self.lock:
            self.queries.append((query.access, timetable))
        answer = self.plans.get((query.access, timetable), Plan([]))
        if isinstance(answer, Exception):
            raise answer
        return answer


def plan(router, live=False, manifest=None, start=BONN, destination=KOELN, date="2026-12-02", **options):
    return transit.plan(Release(manifest or MANIFEST), router, live, start, destination, date, "08:00", **options)


def lines(answer):
    return [(c["departure"], c["arrival"], c["cancelled"]) for c in answer["connections"]]


class WorthTakingTest(unittest.TestCase):
    def test_three_connections_that_arrive_first_in_the_order_they_leave_and_none_another_one_beats(self):
        found = [ride(0, 90), ride(5, 50, 1), ride(10, 50, 1), ride(10, 50, 2), ride(20, 60), ride(30, 70), ride(40, 75)]
        answer = plan(Router({(None, "planned"): Plan(found)}))
        # 0-90 arrives last; 5-50 leaves earlier than 10-50 with the same changes; 10-50 with two changes is beaten too.
        self.assertEqual([found[2].json(), found[4].json(), found[5].json()], answer["connections"])
        self.assertEqual("planned", answer["schedule"])
        self.assertNotIn("transfers", answer["connections"][0])

    def test_arriving_by_keeps_the_three_that_leave_last(self):
        found = [ride(0, 40), ride(10, 50), ride(20, 60), ride(30, 70)]
        answer = plan(Router({(None, "planned"): Plan(found)}), arrive_by=True)
        self.assertEqual([c.json() for c in found[1:]], answer["connections"])

    def test_nothing_found_is_no_connection(self):
        with self.assertRaises(NotPlannable) as reason:
            plan(Router({}))
        self.assertEqual({"error": "no_connection"}, reason.exception.body)


class LiveTest(unittest.TestCase):
    def test_running_connections_with_the_cancelled_ones_of_the_same_span_between_them(self):
        running = [ride(10, 50), ride(30, 70), ride(35, 80, cancelled=True)]
        annotated = [ride(0, 40, cancelled=True), ride(20, 60, cancelled=True), ride(25, 65), ride(40, 80, cancelled=True)]
        router = Router({(None, "running"): Plan(running), (None, "annotated"): Plan(annotated)})
        answer = plan(router, live=True)
        self.assertEqual("realtime", answer["schedule"])
        # A cancelled trip from the running timetable is never offered; of the annotated ones only those within the running span.
        self.assertEqual(
            [
                (running[0].departure, running[0].arrival, False),
                (annotated[1].departure, annotated[1].arrival, True),
                (running[1].departure, running[1].arrival, False),
            ],
            lines(answer),
        )
        self.assertEqual({(None, "running"), (None, "annotated")}, set(router.queries))

    def test_no_running_connection_lists_no_cancelled_one_either(self):
        router = Router(
            {(None, "running"): Plan([ride(10, 50, cancelled=True)]), (None, "annotated"): Plan([ride(10, 50, cancelled=True)])}
        )
        with self.assertRaises(NotPlannable) as reason:
            plan(router, live=True)
        self.assertEqual({"error": "no_connection"}, reason.exception.body)


class BicycleTest(unittest.TestCase):
    def test_bike_and_ride_leaves_out_what_takes_as_long_as_cycling_and_says_when_cycling_is_quicker_than_all(self):
        cycling = {"seconds": 45 * 60, "meters": 11000}
        router = Router({("park", "planned"): Plan([ride(0, 30), ride(10, 55)], cycling)})
        self.assertEqual([(ride(0, 30).departure, ride(0, 30).arrival, False)], lines(plan(router, bicycle="park")))
        router.plans[("park", "planned")] = Plan([ride(10, 55), ride(20, 65)], cycling)
        with self.assertRaises(NotPlannable) as reason:
            plan(router, bicycle="park")
        self.assertEqual({"error": "cycling_faster", "cycling": cycling}, reason.exception.body)

    def test_bike_and_ride_starts_at_the_point_itself_also_from_a_chosen_station(self):
        router = Router({("park", "planned"): Plan([ride(0, 30)])})
        captured = []
        original = router.plan
        router.plan = lambda query, timetable: captured.append(query) or original(query, timetable)
        plan(router, start={**BONN, "station": True}, bicycle="park")
        self.assertTrue(captured[0].start.point)

    def test_rental_bicycles_between_two_points_are_asked_for_on_each_side_and_alone_at_once(self):
        alone = ride(20, 52)
        router = Router(
            {
                ("rental_start", "planned"): Plan([ride(0, 30), ride(5, 37)]),
                ("rental_destination", "planned"): Plan([ride(10, 38)]),
                ("rental_alone", "planned"): Plan([ride(0, 20)], alone=alone),
            }
        )
        answer = plan(router, destination=BEUEL, bicycle="rental")
        self.assertEqual({("rental_start", "planned"), ("rental_destination", "planned"), ("rental_alone", "planned")}, set(router.queries))
        # The third plan's connections are not offered, only its ride with the rental bicycle alone; a connection that takes as
        # long as that ride (5-37, 32 minutes) is left out.
        self.assertEqual([c.json() for c in (ride(0, 30), ride(10, 38), alone)], answer["connections"])

    def test_rental_bicycles_far_apart_are_not_asked_for_alone_and_from_a_station_in_one_plan(self):
        router = Router({("rental_start", "running"): Plan([ride(0, 300)])})
        plan(router, live=True, destination=BERLIN, bicycle="rental")
        # Asked only as the timetable runs, never annotated: the connections on foot list the cancelled trips.
        self.assertEqual({("rental_start", "running"), ("rental_destination", "running")}, set(router.queries))
        router = Router({("rental", "planned"): Plan([ride(0, 30)])})
        plan(router, start={**BONN, "station": True}, bicycle="rental")
        self.assertEqual([("rental", "planned")], router.queries)


class ReleaseAndScheduleTest(unittest.TestCase):
    def test_what_the_release_cannot_plan_is_judged_before_asking(self):
        router = Router({})
        # A release from before MOTIS, then MOTIS releases that cannot leave out long-distance trains or lack rental bicycles.
        cases = [
            (None, {}, Unavailable, None),
            (
                {"timetable": {"firstDay": "2026-11-21", "lastDay": "2026-12-21"}},
                {"regional": True},
                NotPlannable,
                {"error": "regional_unavailable"},
            ),
            ({"rental": None}, {"bicycle": "rental"}, NotPlannable, {"error": "rental_unavailable"}),
            (
                {},
                {"destination": {"lat": 48.2, "lon": 16.37}},
                NotPlannable,
                {"error": "outside_area", "points": ["destination"], "area": "Deutschland"},
            ),
            ({}, {"date": "2027-03-03"}, NotPlannable, {"error": "outside_schedule", "serviceDays": ["2026-11-21", "2026-12-21"]}),
        ]
        for changes, options, error, body in cases:
            manifest = {"id": "20261117T120000Z"} if changes is None else {**MANIFEST, **changes}
            with self.subTest(changes=changes, options=options), self.assertRaises(error) as reason:
                plan(router, manifest=manifest, **options)
            if body:
                self.assertEqual(body, reason.exception.body)
        self.assertEqual([], router.queries)

    def test_a_time_outside_the_routers_timetable_names_the_release_days_or_else_the_routers(self):
        router = Router({(None, "planned"): OutsideSchedule(["2026-11-25", "2027-01-04"])})
        with self.assertRaises(NotPlannable) as reason:
            plan(router)
        self.assertEqual({"error": "outside_schedule", "serviceDays": ["2026-11-21", "2026-12-21"]}, reason.exception.body)
        manifest = {**MANIFEST, "timetable": {"feeds": MANIFEST["timetable"]["feeds"]}}
        with self.assertRaises(NotPlannable) as reason:
            plan(router, manifest=manifest)
        self.assertEqual({"error": "outside_schedule", "serviceDays": ["2026-11-25", "2027-01-04"]}, reason.exception.body)

    def test_a_failing_router_stays_a_failure(self):
        with self.assertRaises(Unavailable):
            plan(Router({(None, "running"): Unavailable("transit"), (None, "annotated"): Plan([])}), live=True)


if __name__ == "__main__":
    unittest.main()
