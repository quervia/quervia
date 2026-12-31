import copy
import json
import sys
import threading
import unittest
import xml.etree.ElementTree as ET
from datetime import datetime
from pathlib import Path
from unittest import mock
from xml.sax.saxutils import escape

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import mecklenburg_works
import temporary
import test_bavaria_works
import test_traffic
import traffic

NOW = datetime.fromisoformat("2026-12-30T17:00:00+01:00").timestamp()
PUBLISHED = "2026-12-29T09:41:47+01:00"
START, END = "2026-08-17T00:00:00+02:00", "2027-12-22T00:00:00+01:00"
DAY = 24 * 3600
# The L07 at Picher as published and in degrees, thinned out.
GRID = "33260338.99 5914864.67 33260903.03 5915211.37 33261569.98 5915651.53"
ELSEWHERE = "33260338.99 5924864.67 33260903.03 5925211.37"
PERIOD = "<{0}><startOfPeriod>{1}</startOfPeriod><endOfPeriod>{2}</endOfPeriod>{3}</{0}>"
MIDNIGHT = "<recurringTimePeriodOfDay><startTimeOfPeriod>00:00:00</startTimeOfPeriod><endTimeOfPeriod>00:00:00</endTimeOfPeriod></recurringTimePeriodOfDay>"


def comment(sort, value):
    return f"""<generalPublicComment><comment><values><value lang="de">{escape(value)}</value></values></comment><commentExtension>
        <commentExtended><commentType2>{sort}</commentType2></commentExtended></commentExtension></generalPublicComment>"""


def record(
    tag="situationRecord",
    ident="1_1",
    said="Vollsperrung",
    works="Straßenausbau",
    detour=None,
    more=None,
    speed="0.0",
    kind="<roadMaintenanceType>resurfacingWork</roadMaintenanceType>",
    start=START,
    end=END,
    times="",
    status="beingImplemented",
    road="L07",
    place=None,
    grid=GRID,
    system="ETRS89 EPSG 5650",
    lanes="",
    written="2026-08-06T09:00:00+02:00",
    certain="certain",
    inner="",
):
    """A record as Mecklenburg-Vorpommern publishes it, cut down from its delivery of 29.12.2026."""
    comments = (("additionalRestriction", said), ("roadworksType", works), ("routeRecommendation", detour), ("trafficInformation", more))
    named = f'<roadName><values><value lang="de">{place}</value></values></roadName>' if place else ""
    limit = f"""<operatorActionExtension><operatorActionExtended><mainSpeedLimit>{speed}</mainSpeedLimit></operatorActionExtended>
        </operatorActionExtension>"""
    return f"""<{tag} id="{ident}"><situationRecordVersionTime>{written}</situationRecordVersionTime>
        <probabilityOfOccurrence>{certain}</probabilityOfOccurrence><validity><validityStatus>definedByValidityTimeSpec</validityStatus>
        <validityTimeSpecification><overallStartTime>{start}</overallStartTime><overallEndTime>{end}</overallEndTime>{times}
        </validityTimeSpecification></validity><impact><impactExtension><impactExtended><laneStatusCoded>{lanes}</laneStatusCoded>
        </impactExtended></impactExtension></impact>{"".join(comment(sort, value) for sort, value in comments if value is not None)}
        <groupOfLocations><linearWithinLinearElement><linearElement><roadNumber>{road}</roadNumber>{named}</linearElement>
        </linearWithinLinearElement><linearExtension><linearExtended><gmlLineString><srsName>{system}</srsName><posList>{grid}</posList>
        </gmlLineString></linearExtended></linearExtension></groupOfLocations><actionPlanIdentifier>A2</actionPlanIdentifier>
        <operatorActionStatus>{status}</operatorActionStatus>{limit if speed else ""}{kind}{inner}</{tag}>"""


def situation(*records, ident="1", real="real", **more):
    """The records, or one, and what the situation says of itself, which holds neither the restriction nor the speed."""
    whole = record("overallSituation", f"{ident}_0", **{**more, "said": None, "detour": None, "more": None, "speed": None, "inner": ""})
    return f"""<situation id="{ident}"><headerInformation><informationStatus>{real}</informationStatus></headerInformation>
        {"".join(records) or record(ident=f"{ident}_1", **more)}<situationExtension><situationExtended>{whole}</situationExtended>
        </situationExtension></situation>"""


def reading(*situations, now=NOW, time=PUBLISHED):
    body = f"<publication><publicationTime>{time}</publicationTime>{''.join(situations)}</publication>"
    return traffic.read_mecklenburg(body.encode(), now)


def listed(found, now=NOW, national=()):
    return json.loads(traffic.incidents_snapshot(national, now, mecklenburg=[(now, found)]))


def outcome(*situations, now=NOW, **more):
    result = listed(reading(*situations, now=now, **more), now)
    return ["closure"] * len(result["closures"]) + ["notice"] * len(result["notices"]) + ["unplaced"] * result["unplaced"]


class ClosureTest(unittest.TestCase):
    def test_a_closed_road_is_one_closure_for_both_directions(self):
        [found] = listed(reading(situation(detour="über die B 5 - L 072 und umgekehrt.")))["closures"]
        self.assertEqual(
            {
                "id": "1_1",
                "road": "L07",
                "kind": "roadClosed",
                "text": "L07, Vollsperrung, Straßenausbau, Umleitung: über die B 5 - L 072 und umgekehrt.",
                "offsets": [0, 0],
                "placed": "line",
                "both": True,
            },
            {key: value for key, value in found.items() if key not in ("line", "points")},
        )
        self.assertEqual(3, len(found["line"]))

    def test_a_second_value_of_a_comment_takes_the_closure_back(self):
        self.assertEqual(["notice"], outcome(situation().replace("</value></values>", "</value><value>Northbound only</value></values>")))

    def test_the_known_wordings_close_the_road(self):
        for case in (
            *({"works": works} for works in mecklenburg_works.WORKS),
            {"detour": "über die parallel verlaufende L 35 zwischen Altentreptow und Neubrandenburg"},
            {"detour": "L131 Parkow- L333 Selow- L133 Schwaan- L13 -L142- K114 Krassow- L14 Bützow - L11 und umgekehrt"},
            {"detour": "über Kreisstraße 17 nach Hanshagen, L 02 nach Grevesmühlen, B 105 und Kreisstraße 17 nach Börzow/ Bernstorf"},
            {"detour": "Krembz L 041 - K NWM 25 - K NWM 29 - Lützow - L 05 - L 04 - K 24 - L 041 Wittendörp/Tessin und umgekehrt"},
            {"more": "."},
            {"place": "vor dem Rostocker Tor"},
            {"place": "Bentwisch Bahnübergang"},
            {"place": "Mühlenstraße"},
            {"status": "requested"},
            {"status": "approved"},
        ):
            with self.subTest(**case):
                self.assertEqual(["closure"], outcome(situation(**case)))

    def test_what_must_not_close_a_road(self):
        for case in (
            # What holds is not a closure of the whole road.
            {"said": "halbseitige Sperrung"},
            {"said": "halbseitige Sperrung mit Lichtzeichenanlage"},
            {"said": "zeitweise halbseitige Sperrung"},
            {"said": "sonstige Sperrung"},
            {"said": "Verkehrsraumeinschränkungen"},
            {"said": "zeitweise Vollsperrung"},
            {"said": "Vollsperrung Radweg"},
            {"said": "Vollsperrung Richtung Schwerin"},
            {"said": "Vollsperrung der Auffahrt"},
            {"said": "keine Vollsperrung"},
            {"said": ""},
            {"said": None},
            # The works do not say that they are on the road.
            {"works": "Tiefbau-/Fundamentarbeiten neben der Fahrbahn"},
            {"works": "Arbeiten an Geh-/Radwegen"},
            {"works": "Radwegneubau"},
            {"works": "Sonstiges"},
            {"works": None},
            # A bypass on the spot, stages, hours, one direction, some vehicles.
            {"more": "ab 10.12.2026 Vollsperrung Teilbereich L 06 - Umleitung über eine örtliche Baustellenumfahrung."},
            {"more": "Für den Ausbau der Mecklenburgstraße zur Fahrradstraße wird der Bereich abschnittsweise gesperrt."},
            {"more": "Vollsperrung täglich wie folgt: sonntags-donnerstags 11.00 Uhr bis 22.00 Uhr"},
            {"more": "Sperrung einer Richtungsfahrbahn"},
            {"more": "Mühlenstraße"},
            {"detour": "über eine örtliche Baustellenumfahrung"},
            {"detour": "für Fahrzeuge über 12 t über die B 192"},
            {"detour": "über die L 11 Richtung Teterow und umgekehrt"},
            {"detour": "Mo bis Fr über die L 11"},
            {"detour": "Radbrücke Warin"},
            {"detour": "Fahrräder über die L 11"},
            {"detour": "Anrainer über die L 11"},
            {"detour": "L 11 Fahrräder"},
            {"detour": ""},
            {"place": "Radweg"},
            {"place": "Fahrtrichtung Schwerin"},
            {"place": "Nordseite"},
            {"place": "Ri Schwerin"},
            {"place": "Haus-Nr. 278"},
            {"place": "Abzweig B110"},
            # A field says otherwise.
            {"speed": "50.0"},
            {"speed": None},
            {"lanes": "xo"},
            {"kind": "<roadMaintenanceType>roadsideWork</roadMaintenanceType>"},
            {"kind": ""},
            {"status": "somethingNew"},
            {"certain": "probable"},
            {"written": "2024-12-01T09:00:00+01:00"},
            {"inner": "<somethingNew>1</somethingNew>"},
            {"inner": "<impact><residualRoadWidth>3.0</residualRoadWidth></impact>"},
        ):
            with self.subTest(**case):
                self.assertEqual(["notice"], outcome(situation(**case)))
        width = situation().replace("<impact>", "<impact><residualRoadWidth>3.0</residualRoadWidth>", 1)
        self.assertEqual(["notice"], outcome(width))
        deeper = situation().replace("<laneStatusCoded>", "<laneRestriction/><laneStatusCoded>", 1)
        self.assertEqual(["notice"], outcome(deeper))
        lane = situation().replace("<groupOfLocations>", "<groupOfLocations><supplementaryPositionalDescription/>", 1)
        self.assertEqual(["notice"], outcome(lane))
        self.assertEqual(["notice"], outcome(situation(record(), works="Sonstiges")))
        self.assertEqual([], outcome(situation(real="test")))
        self.assertEqual([], outcome(situation(status="implemented")))

    def test_an_element_not_known_or_given_twice_closes_no_road_wherever_it_stands(self):
        """Tried in every element of the record and of the situation as a whole."""
        whole = situation(place="Mühlenstraße", detour="über L04", times=PERIOD.format("validPeriod", START, END, ""))
        self.assertEqual(["closure"], outcome(whole))
        for tag in ("situationRecord", "overallSituation"):
            record_of = ET.fromstring(whole).find(f".//{tag}")
            for index, element in enumerate(record_of.iter()):
                copies = {"unknown": ET.Element("directionBoundOnLinearSection")}
                if len(element):
                    copies["twice"] = copy.deepcopy(element[0])
                for how, added in copies.items():
                    root = ET.fromstring(whole)
                    [*root.find(f".//{tag}").iter()][index].append(added)
                    with self.subTest(tag, element=element.tag, how=how):
                        self.assertEqual(["notice"], outcome(ET.tostring(root, encoding="unicode")))

    def test_another_value_closes_no_road_wherever_it_stands(self):
        """Every value but those that name a time, a place or a plan is one of a few."""
        free = ("Time", "posList", "roadNumber", "actionPlanIdentifier")
        whole = situation()
        for tag in ("situationRecord", "overallSituation"):
            for index, element in enumerate(ET.fromstring(whole).find(f".//{tag}").iter()):
                if len(element) or element.tag.endswith(free) or element.tag == "srsName":
                    continue
                root = ET.fromstring(whole)
                [*root.find(f".//{tag}").iter()][index].text = "50.0"
                with self.subTest(tag, element=element.tag):
                    self.assertNotIn("closure", outcome(ET.tostring(root, encoding="unicode")))

    def test_the_situation_as_a_whole_has_a_say(self):
        limit = "<operatorActionExtension><operatorActionExtended><mainSpeedLimit>{}</mainSpeedLimit></operatorActionExtended></operatorActionExtension>"
        for speed, expected in (("0.0", "closure"), ("50.0", "notice")):
            with self.subTest(speed):
                self.assertEqual(
                    [expected], outcome(situation().replace("</overallSituation>", f"{limit.format(speed)}</overallSituation>"))
                )
        self.assertEqual(["notice"], outcome(situation(record(), grid=ELSEWHERE)))
        self.assertEqual(["notice"], outcome(situation(record(), road="L06")))
        self.assertEqual(["notice"], outcome(situation(record(), detour=None, works=None)))

    def test_a_second_value_of_a_comment_counts(self):
        second = '<value lang="de">Vollsperrung</value><value lang="en">Northbound only</value>'
        self.assertEqual(["notice"], outcome(situation().replace('<value lang="de">Vollsperrung</value>', second)))

        again = comment("roadworksType", "Leitungsarbeiten")
        self.assertEqual(["notice"], outcome(situation().replace("<groupOfLocations>", f"{again}<groupOfLocations>", 1)))
        beside = situation().replace("<groupOfLocations>", "<groupOfLocations>nur Radweg", 1)
        self.assertEqual(["notice"], outcome(beside))

    def test_the_road_is_closed_only_when_every_record_says_so(self):
        """The B192 at Warin: one record spans all states of the site, some of them closures."""
        whole = record(ident="whole", said="halbseitige Sperrung mit Lichtzeichenanlage", speed="30.0")
        shut = record(ident="shut", start="2026-12-08T17:00:00+01:00", end="2026-12-31T12:00:00+01:00")
        later = record(ident="later", said="halbseitige Sperrung", speed="10.0", start="2026-12-31T12:00:00+01:00")
        found = reading(situation(whole, shut, later))
        for days, ident in ((0, "shut"), (1, "later")):
            result = listed(found, NOW + days * DAY)
            self.assertEqual(([], [ident]), (result["closures"], [notice["id"] for notice in result["notices"]]))

    def test_the_text_calls_a_closure_in_doubt_only_reported(self):
        for case, expected in (
            ({"works": "Sonstiges", "road": "G557"}, "als Vollsperrung gemeldet"),
            (
                {"said": "halbseitige Sperrung", "place": "Bobitz", "more": "Nur kurz.\n\nBis Mai."},
                "L07, Bobitz, halbseitige Sperrung, Straßenausbau, Nur kurz. Bis Mai.",
            ),
            ({"said": None, "works": None, "road": "G1"}, "Baustelle"),
        ):
            with self.subTest(expected):
                [found] = listed(reading(situation(**case)))["notices"]
                self.assertEqual(
                    (expected, "roadworks", "L07" if "road" not in case else None), (found["text"], found["kind"], found["road"])
                )


class TimeTest(unittest.TestCase):
    def test_a_road_is_open_during_an_exception(self):
        pause = PERIOD.format("exceptionPeriod", "2026-12-24T00:00:00+01:00", "2027-01-02T00:00:00+01:00", "")
        found = reading(situation(times=pause))
        self.assertEqual([0, 1], [len(listed(found, NOW + days * DAY)["closures"]) for days in (0, 3)])
        self.assertEqual([], listed(found)["notices"])

    def test_hours_and_exceptions_with_hours_close_no_road(self):
        nightly = MIDNIGHT.replace("00:00:00", "20:00:00", 1)
        for times in (
            PERIOD.format("exceptionPeriod", "2026-10-14T00:00:00+02:00", "2026-10-26T00:00:00+01:00", MIDNIGHT),
            PERIOD.format("validPeriod", START, END, nightly),
        ):
            with self.subTest(times):
                self.assertEqual(["notice"], outcome(situation(times=times)))

    def test_a_time_that_cannot_be_read_closes_no_road(self):
        self.assertEqual(["notice"], outcome(situation(end="22.12.2027")))
        self.assertEqual(["notice"], outcome(situation(times=PERIOD.format("validPeriod", START, "soon", ""))))
        # The end of the situation as a whole differs.
        self.assertEqual(["notice"], outcome(situation(record(), end="2027-01-22T00:00:00+01:00")))
        self.assertEqual([], outcome(situation(start="2027-01-19T00:00:00+01:00", end="2026-12-22T00:00:00+01:00")))

    def test_a_record_called_active_or_without_an_end_closes_no_road(self):
        """Every record of the deliveries has both times and leaves its state to them."""
        active = situation(start="2027-01-07T00:00:00+01:00").replace("definedByValidityTimeSpec", "active")
        self.assertEqual([], outcome(active))
        self.assertEqual(["notice"], outcome(active, now=NOW + 9 * DAY, time="2027-01-07T09:00:00+01:00"))
        self.assertEqual(["notice"], outcome(situation().replace(f"<overallEndTime>{END}</overallEndTime>", "")))

    def test_a_record_called_active_or_with_hours_pauses_during_its_dated_exceptions(self):
        for start, end, hours, expected in (
            ("2026-12-24", "2027-01-02", "", []),
            ("2026-10-14", "2026-10-26", "", ["notice"]),
            ("2026-12-24", "2027-01-02", MIDNIGHT, ["notice"]),
        ):
            pause = PERIOD.format("exceptionPeriod", f"{start}T00:00:00+01:00", f"{end}T00:00:00+01:00", hours)
            nightly = PERIOD.format("validPeriod", START, END, MIDNIGHT)
            for case, body in (
                ("active", situation(times=pause).replace("definedByValidityTimeSpec", "active")),
                ("hours", situation(times=nightly + pause)),
            ):
                with self.subTest(case, start=start, hours=hours):
                    self.assertEqual(expected, outcome(body))

    def test_an_old_publication_closes_no_road_and_an_older_one_is_dropped(self):
        since = datetime.fromisoformat(PUBLISHED).timestamp()
        found = reading(situation())
        for age, expected in ((7 * DAY - 1, (1, 0)), (7 * DAY, (0, 1)), (14 * DAY - 1, (0, 1)), (14 * DAY, (0, 0))):
            for how, value in (("kept", found), ("read again", reading(situation(), now=since + age))):
                with self.subTest(how, age=age):
                    result = listed(value, since + age)
                    self.assertEqual(expected, (len(result["closures"]), len(result["notices"])))

    def test_a_publication_without_a_time_is_broken(self):
        for time in ("", "yesterday", "2027-12-29T09:41:47+01:00"):
            with self.subTest(time), self.assertRaises(ValueError):
                reading(situation(), time=time)
        # The clocks may lie five minutes apart.
        self.assertEqual(["closure"], outcome(situation(), time="2026-12-30T17:05:00+01:00"))
        with self.assertRaises(ValueError):
            reading(situation(), time="2026-12-30T17:05:01+01:00")

    def test_what_cannot_be_read_does_not_outlast_a_dropped_publication(self):
        since, broken = datetime.fromisoformat(PUBLISHED).timestamp(), situation(grid="")
        self.assertEqual(["unplaced"], outcome(broken, now=since + 14 * DAY - 1))
        self.assertEqual([], outcome(broken, now=since + 14 * DAY))


class PlaceTest(unittest.TestCase):
    def test_the_grid_is_turned_into_degrees(self):
        """Points of the delivery of 29.12.2026 for which it also gives the degrees, and one at either edge of the state."""
        for grid, place in POINTS:
            with self.subTest(place):
                found = mecklenburg_works.degrees(*grid)
                self.assertLess(traffic.metres(place, found), 0.2)

    def test_a_place_that_cannot_be_read_is_unplaced_and_takes_nothing_else_along(self):
        for case in (
            {"system": "WGS84"},
            {"grid": "260338.99 5914864.67 260903.03 5915211.37"},
            {"grid": "32640338.99 5914864.67 32640903.03 5915211.37"},
            {"grid": "33260338.99 5914864.67"},
            {"grid": "33260338.99 5914864.67 33260903.03"},
            {"grid": ""},
            # Out to a point 100 km away and back.
            {"grid": "33260338.99 5914864.67 33360903.03 5915211.37 33261569.98 5915651.53"},
            {"grid": "33260338.99 5914864.67 33160903.03 5915211.37 33261569.98 5915651.53"},
        ):
            with self.subTest(**case):
                self.assertEqual(["closure", "unplaced"], outcome(situation(), situation(ident="2", **case)))
        self.assertEqual(["unplaced"], outcome(situation(record(), record(ident="1_2", grid=ELSEWHERE))))

    def test_a_site_listed_elsewhere_is_not_listed_again(self):
        found = reading(situation())
        [closure] = listed(found)["closures"]
        [[national]] = traffic.read_incidents(test_bavaria_works.RepeatTest().national(closure["line"], True), {}, NOW, national=True)
        for road, expected in (("L07", 1), (None, 1), ("L 06", 2)):
            with self.subTest(road):
                entry = json.dumps({**json.loads(national.entry), "both": True, "road": road})
                result = listed(found, national=[[national._replace(entry=entry)]])
                self.assertEqual(expected, len(result["closures"]))
        [closure] = listed(reading(situation(road="L07a")))["closures"]
        self.assertEqual("L07a", closure["road"])
        for road, expected in (("B 5", 2), ("I3500", 2), ("L 07", 2), ("L 07a", 1), (None, 1)):
            with self.subTest("L07a", other=road):
                entry = json.dumps({**json.loads(national.entry), "both": True, "road": road})
                result = listed(reading(situation(road="L07a")), national=[[national._replace(entry=entry)]])
                self.assertEqual(expected, len(result["closures"]))


POINTS = (
    ((33207533.760, 5925791.905), (10.6, 53.4)),  # the western edge, by Snyder's formulas
    ((33249234.000254672, 5987166.999987491), (11.176105034868, 53.971900339458)),  # L03
    ((33330308.000448726, 5991088.999807467), (12.408476556241, 54.04008731594)),  # B110
    ((33348634.9995464, 5909924.00054627), (12.727698399485, 53.316831818652)),  # B198
    ((33382778.00002579, 5945201.999808638), (13.226779599494, 53.642443868754)),  # L27
    ((33460576.294, 5972562.497), (14.4, 53.9)),  # the eastern edge, by the same
)


class SubscriptionTest(unittest.TestCase):
    def started(self, subscription):
        """The fetcher's threads started with this subscription alone, by their target, and the error file."""
        path = temporary.folder(self) / "nrw.json"
        with (
            mock.patch.object(traffic, "MECKLENBURG_SUBSCRIPTION", subscription),
            mock.patch.object(traffic, "SAXONY_SUBSCRIPTION", ""),
            mock.patch.object(traffic, "ROADWORKS_SUBSCRIPTION", ""),
            mock.patch.object(traffic, "BAVARIA_SUBSCRIPTION", ""),
            mock.patch.object(traffic, "INCIDENTS_FILE", str(path)),
            mock.patch.dict(traffic.os.environ, {"CITY_SUBSCRIPTIONS": ""}),
            mock.patch.object(traffic.threading, "Thread") as thread,
        ):
            traffic.start_incidents({}, threading.Event())
            calls = {call.kwargs["target"]: call.kwargs for call in thread.call_args_list}
            works = calls.get(traffic.keep_fetching_roadworks)
            asked = []
            if works:
                body = f"<publication><publicationTime>{PUBLISHED}</publicationTime>{situation()}</publication>".encode()
                source = test_traffic.Mobilithek([body, None, OSError("down"), OSError("no answer for 4711")], NOW, step=1800)
                source.run(lambda stopped, clock: works["target"](*works["args"][:2], stopped, clock, **works["kwargs"]))
                asked = source.asked
        return calls[traffic.keep_fetching]["kwargs"]["convert"], works, asked, path.with_name("nrw.json.mecklenburg.error")

    def test_the_works_are_asked_for_every_half_hour_and_outlast_two_failures(self):
        convert, works, asked, error = self.started("4711")
        self.assertEqual((1800, '"0"'), (works["kwargs"]["interval"], asked[1]))
        self.assertEqual("OSError", error.read_text())
        ages = (3 * 1800 + traffic.TIMEOUT, 4 * 1800)
        self.assertEqual([1, 0], [len(json.loads(convert([], NOW + 1800 + age))["closures"]) for age in ages])

    def test_without_a_number_nothing_is_fetched(self):
        self.assertIsNone(self.started("")[1])
        _, works, _, error = self.started("none")
        self.assertIsNone(works)
        self.assertEqual("MECKLENBURG_ROADWORKS_SUBSCRIPTION is not a number, the source stays off", error.read_text())


if __name__ == "__main__":
    unittest.main()
