import json
import sys
import threading
import unittest
from datetime import datetime
from pathlib import Path
from unittest import mock
from xml.sax.saxutils import escape

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import temporary
import test_bavaria_works
import test_traffic
import traffic

NOW = datetime.fromisoformat("2026-12-30T17:00:00+00:00").timestamp()
START, END = "2026-11-02T00:00:00+01:00", "2027-01-31T23:59:00+01:00"
# The S45 between Klinga and Ammelshain, thinned out.
ROUTE = [[12.6402, 51.2898], [12.6391, 51.2934], [12.6377, 51.3012]]
FURTHER = [[12.6377, 51.3012], [12.6370, 51.3031], [12.6361, 51.3049]]
CAUSE = "Parthenstein OT: Klinga; Erneuerung Trinkwasserleitung DN 150"
DETOUR = (
    "eine Umleitung ist über Klinga - K8363 - Beiersdorf - S 47 - Seelingstädt - K 8365 - Altenhain - K 8364 - Ammelshain "
    "sowie in die Gegenrichtung ausgewiesen"
)
CLOSED = "<complianceOption>mandatory</complianceOption><roadOrCarriagewayOrLaneManagementType>roadClosed</roadOrCarriagewayOrLaneManagementType>"
NARROWED = "<roadMaintenanceType>maintenanceWork</roadMaintenanceType><roadworksDuration>longTerm</roadworksDuration>"
MOVED = "<complianceOption>mandatory</complianceOption><roadOrCarriagewayOrLaneManagementType>{}</roadOrCarriagewayOrLaneManagementType>"
HEAVY = """<impact><impactExtension><impactExtended><laneRestriction><lane>allLanesCompleteCarriageway</lane>
    <maxVehicleWeight>7.5</maxVehicleWeight></laneRestriction></impactExtended></impactExtension></impact>"""


def times(start=START, end=END, extra=""):
    return f"""<validity><validityStatus>definedByValidityTimeSpec</validityStatus><overrunning>false</overrunning>
        <validityTimeSpecification><overallStartTime>{start}</overallStartTime><overallEndTime>{end}</overallEndTime>{extra}
        </validityTimeSpecification></validity>"""


def reason(value):
    return f"""<cause><causeDescription><values><value lang="de">{escape(value)}</value></values></causeDescription></cause>"""


def comment(value, sort=None):
    kind = f"<commentExtension><commentExtended><commentType2>{sort}</commentType2></commentExtended></commentExtension>"
    return f"""<generalPublicComment><comment><values><value lang="de">{escape(value)}</value></values></comment>
        {kind if sort else ""}</generalPublicComment>"""


def record(tag, ident, inner, line=None, number="S45", carriageway="mainCarriageway", held=None, plan="SP1", written="2026-12-17"):
    """A record as Saxony publishes it, cut down from its delivery of 30.12.2026."""
    drawn = f"""<linearExtension><linearExtended><gmlLineString><srsName>WGS84 EPSG 4326</srsName>
        <posList>{" ".join(f"{lat} {lon}" for lon, lat in line or [])}</posList><roadInformation><roadNumber>{number}</roadNumber>
        </roadInformation></gmlLineString></linearExtended></linearExtension>"""
    return f"""<{tag} id="{ident}"><situationRecordCreationTime>2026-10-20T00:00:00+02:00</situationRecordCreationTime>
        <situationRecordVersionTime>{written}T00:00:00+01:00</situationRecordVersionTime>
        <probabilityOfOccurrence>certain</probabilityOfOccurrence>{held or times()}<groupOfLocations>
        <supplementaryPositionalDescription><affectedCarriagewayAndLanes><carriageway>{carriageway}</carriageway>
        </affectedCarriagewayAndLanes></supplementaryPositionalDescription>{drawn if line else ""}</groupOfLocations>
        <actionPlanIdentifier>{plan}</actionPlanIdentifier><operatorActionStatus>beingImplemented</operatorActionStatus>{inner}</{tag}>"""


def situation(
    cause=CAUSE,
    comments=(),
    lines=(ROUTE, ROUTE[::-1]),
    inner=CLOSED,
    beside="",
    ident="1",
    held=None,
    real="real",
    neighbour=None,
    beside_held=None,
    **more,
):
    """The works along these lines. What they are stands in a record beside each and in what the situation says of itself."""
    records = ""
    for index, line in enumerate(lines):
        name = f"GEOM_SPERR_{ident}_{index}"
        caused = f'<cause><managedCause id="{name}_CW"/></cause>'
        works = reason(neighbour or cause) + "<constructionWorkType>roadImprovementOrUpgrading</constructionWorkType>"
        records += record("situationRecord", name, inner + caused, line, held=held, **more)
        records += record("situationRecord", f"{name}_CW", works, line, held=beside_held, **more)
    whole = reason(cause) + inner + "".join(comment(*each) for each in comments)
    return f"""<situation id="DE-SA#{ident}"><headerInformation><informationStatus>{real}</informationStatus></headerInformation>
        {records}{beside}<situationExtension><situationExtended>{record("overallSituation", f"{ident}_OS", whole, **more)}</situationExtended>
        </situationExtension></situation>"""


def published(*situations, now=NOW, national=b"<publication/>"):
    body = f"<publication>{''.join(situations)}</publication>".encode()
    whole = traffic.read_incidents(national, {}, now, national=True)
    return json.loads(traffic.incidents_snapshot(whole, now, saxon=[(now, traffic.read_saxony(body, now))]))


def outcome(*situations, **more):
    result = published(*situations, **more)
    return ["closure"] * len(result["closures"]) + ["notice"] * len(result["notices"]) + ["unplaced"] * result["unplaced"]


class SaxonyTest(unittest.TestCase):
    def test_a_road_closed_in_both_directions_is_one_closure(self):
        [found] = published(situation(comments=[(DETOUR,)]))["closures"]
        self.assertEqual(
            {
                "id": "GEOM_SPERR_1_0",
                "road": "S45",
                "kind": "roadClosed",
                "text": f"S45, {CAUSE}, {DETOUR}",
                "points": ROUTE,
                "offsets": [0, 0],
                "placed": "line",
                "line": ROUTE,
                "both": True,
                "slip": False,
            },
            found,
        )

    def test_each_closed_stretch_is_a_closure_of_its_own(self):
        found = published(situation(lines=(ROUTE, ROUTE[::-1], FURTHER, FURTHER[::-1])))["closures"]
        self.assertEqual([ROUTE, FURTHER], [closure["line"] for closure in found])

    def test_known_texts_close_the_road(self):
        for cause in (
            "Demitz-Thumitz OT: Wölkau; Straßenbau",
            "Freital - OT Somsdorf ; Hangsicherung",
            "Struppen; Grundhafter Ausbau Ortsdurchfahrt, 1. BA",
            "Neumark; Grundhafter Ausbau der K 7803 - zweiter Bauabschnitt",
            "Pirna; Erneuerung Mischwasserkanal und TW-Leitung, Straßenbau",
            "Radebeul; Sanierung Mischwasser - und Trinkwasserleitung, Kanalbau, Straßenbau",
            "Zwickau; Teilersatzneubau Brücke ü.d. Marienthaler Bach",
            "Zwickau; Havarie Trinkwasserversorgungsleitung (RB2026-1137)",
            "Annaberg-Buchholz, Bärensteiner Straße; Fahrbahneinbruch Altbergbau",
            "Mittelherwigsdorf; Aus Gründen der Verkehrssicherheit ist das Brückenbauwerk für den Fahrzeugverkehr gesperrt.",
            "Leipzig;\nGleisbau",
            "OT Mühltroff, Dammbrücke Wisentastraße; Sanierungsarbeiten Brücke",
            "Radeberg - Stadtteil Radeburg; Straßenbau",
            "Neuhausen/Erzgeb., Friedrich-Ebert-Straße; Straßenbau",
            "Wilkau-Haßlau; Straßenbau",
            "Schkeuditz, außerorts; Straßenbau",
            "S 85; Ausbau S 85, 2. BA",
        ):
            with self.subTest(cause):
                self.assertEqual(["closure"], outcome(situation(cause)))
        for said in (
            ("Vollsperrung",),
            ("Tief- und Straßenbauarbeiten",),
            ("entfällt", "routeRecommendation"),
            ("S 95 - S 56 - K 9204", "routeRecommendation"),
            ("B 98 - S 100 - K 8535 / Gegenrichtung analog", "routeRecommendation"),
            ("Umleitung in beiden Richtungen über Riebeckstraße, Prager Straße", "routeRecommendation"),
        ):
            with self.subTest(said):
                self.assertEqual(["closure"], outcome(situation(comments=[said])))

    def test_texts_that_must_not_close_a_road(self):
        causes = (
            # Site equipment, a crane, deliveries, something beside the road.
            "Dresden - Stadtbezirk Neustadt; Baustelleneinrichtung (Kranstellung, Lagerung Baumaterial ...)",
            "Kraneinsatz",
            "Leipzig; Sondernutzung\nBaustellenreinrichtung",
            "Dresden - Stadtbezirk Plauen; Stellung Betonpumpe/ Anlieferungen",
            "Freital; Neubau Feuerwache Freital",
            "Leipzig; Neubau",
            "Leipzig; Abriss",
            "Markkleeberg; Außerbetriebnahme Parkplatz, kein Winterdienst",
            "Leipzig, Kranstellung; Straßenbau",
            "Leipzig, Halteverbot; Straßenbau",
            "Leipzig, Radweg; Straßenbau",
            # One direction, some days or hours, some vehicles, one lane, said where the place stands.
            "Leipzig, Fahrtrichtung Zentrum; Straßenbau",
            "Leipzig, Fahrtrichtung; Straßenbau",
            "Leipzig stadteinwärts; Straßenbau",
            "Leipzig, Nordseite; Straßenbau",
            "Leipzig, Seite Hauptstraße; Straßenbau",
            "Westrampe; Straßenbau",
            "Leipzig, Mo bis Fr; Straßenbau",
            "Mo; Straßenbau",
            "Ri; Straßenbau",
            "Leipzig, Montag; Straßenbau",
            "Wochentags; Straßenbau",
            "Leipzig, Januar; Straßenbau",
            "Leipzig, Vormittags; Straßenbau",
            "Leipzig, Radbrücke; Straßenbau",
            "Radbrücke; Straßenbau",
            "Leipzig, Radbrücke Hauptstraße; Straßenbau",
            "Leipzig, Lastwagen; Straßenbau",
            "Lastwagen; Straßenbau",
            "Leipzig, Busbrücke; Straßenbau",
            "Leipzig, Überholspur; Straßenbau",
            "Südfahrbahn; Straßenbau",
            "Leipzig, Außenbahn Hauptstraße; Straßenbau",
            "Leipzig, Tunnel; Straßenbau",
            "; Straßenbau",
            "Leipzig, Lager; Straßenbau",
            "Leipzig, Gerüst; Straßenbau",
            "Leipzig, Container; Straßenbau",
            "Leipzig, Anlieferung; Straßenbau",
            "Leipzig, Gebäude; Straßenbau",
            "Mannichswalde; Überschüttung Radweg für Abtransport Windkraftanlage",
            # Another road, some hours, some stages, one side.
            "Wellaune/Bad Düben; Neubau B2 OU Wellaune",
            "Leipzig; Neubau B2",
            "Oschatz; Grundhafter Straßenbau in 3 Bauabschnitten",
            "Dresden; Straßenbau mit temporären Vollsperrungen",
            "Leipzig; Straßenbau, halbseitig",
            "Leipzig; Straßenbau, Anlieger frei",
            "Leipzig; Straßenbau. Straße offen",
            "Leipzig; Straßenbau 20-5",
            "Leipzig; Halteverbot; Straßenbau",
            "Leipzig; Straßenbau;",
            "außerorts + innerorts; Arbeiten an der Trinkwasserleitung",
            "Grund unbekannt",
            "Straßenbau Leipzig",
            ";",
            "",
        )
        comments = (
            # K7934: closed by its field, open with traffic lights by its text.
            (
                "Vollsperrung im Zeitraum 12.10.26 bis 23.10.26. Im Anschluss erfolgen weitere Bauabschnitte mit Lichtsignalanlage. "
                "Es besteht erhebliche Staugefahr.",
            ),
            ("Zufahrt vom Kreisverkehr Richtung Königstein frei. Verkehr aus Richtung Königstein muss die Umleitungsstrecke nutzen.",),
            ("Halbseitige Sperrung der Linkelstraße, Einrichtung einer Einbahnstraße in Richtung Lindenthal.",),
            ("Sperrung in Fahrtrichtung A 72, B 173 Reichenbach, Am Bahnhof",),
            ("Vollsperrung bauabschnittweise",),
            ("abschnittsweise Vollsperrungen",),
            ("Die Arbeiten beginnen nach der Winterpause am 11.01.2027.",),
            ("vstl. bis: 30.06.2027",),
            ("Leipziger Straße",),
            ("Umleitung über Klinga. Straße OFFEN",),
            ("Umleitung über Klinga in Richtung Ammelshain",),
            ("Frei für ÖPNV", "routeRecommendation"),
            ("Siehe Plan", "routeRecommendation"),
            ("Fahrräder über die S 11", "routeRecommendation"),
            ("Anrainer über die S 11", "routeRecommendation"),
            ("S 11 Fahrräder", "routeRecommendation"),
            ("Klinga, Kran", "routeRecommendation"),
            ("lediglich Anliegerverkehr von Anlieger bis Baustelle frei", "routeRecommendation"),
            ("FR Coswig: S 80 - S 84", "routeRecommendation"),
            ("Klinga - Am...", "routeRecommendation"),
            ("Klinga - K 7402 - B 183; i.R. Lutherstadt Wit...", "routeRecommendation"),
            ("", "routeRecommendation"),
            ("Mo bis Fr S 80 - S 84", "routeRecommendation"),
            ("S 80 - Radbrücke Klinga", "routeRecommendation"),
            ("Vollsperrung", "warning"),
        )
        for case in [{"cause": cause} for cause in causes] + [{"comments": [said]} for said in comments]:
            with self.subTest(**case):
                self.assertEqual(["notice"], outcome(situation(**case)))
        # What only a neighbouring record says counts as well.
        self.assertEqual(["notice"], outcome(situation(neighbour="Leipzig; Kraneinsatz")))

    def test_a_text_as_long_as_the_publisher_allows_may_have_been_cut(self):
        """It ends wherever the limit falls, with dots or without, and blanks and line breaks at its end are lost."""
        for length, expected in ((150, "closure"), (197, "notice"), (199, "notice"), (200, "notice"), (201, "notice")):
            with self.subTest(length):
                said = ("Klinga - " * 30)[:length]
                self.assertEqual([expected], outcome(situation(comments=[(said, "routeRecommendation")])))
        for parts, expected in ((5, "closure"), (16, "notice")):
            with self.subTest(parts):
                self.assertEqual([expected], outcome(situation("Leipzig; " + ", ".join(["Straßenbau"] * parts))))

    def test_each_closed_direction_needs_a_closed_record_of_its_own(self):
        """Without it the record of the works is left, which is drawn along the same line and closes nothing."""
        whole = situation(lines=(ROUTE, ROUTE[::-1]))
        start = whole.index('<situationRecord id="GEOM_SPERR_1_1">')
        without = whole[:start] + whole[whole.index("</situationRecord>", start) + len("</situationRecord>") :]
        self.assertIn('id="GEOM_SPERR_1_1_CW"', without)
        self.assertEqual(["closure"], outcome(whole))
        self.assertEqual(["notice"], outcome(without))

    def test_a_road_stays_listed_while_one_of_its_directions_is_worked_on(self):
        first, last = "2026-12-30T18:10:00+01:00", "2026-12-30T20:00:00+01:00"
        for name, ends in {"the first ends": (first, last), "the second ends": (last, first)}.items():
            whole = situation(held=times(end=ends[0]))
            start = whole.index('<situationRecord id="GEOM_SPERR_1_1">')
            whole = whole[:start] + whole[start:].replace(times(end=ends[0]), times(end=ends[1]), 1)
            reading = traffic.read_saxony(f"<publication>{whole}</publication>".encode(), NOW)
            for moment, expected in (("18:05", 1), ("18:15", 1), ("20:01", 0)):
                with self.subTest(name, moment=moment):
                    now = datetime.fromisoformat(f"2026-12-30T{moment}:00+01:00").timestamp()
                    found = json.loads(traffic.incidents_snapshot([], now, saxon=[(now, reading)]))
                    self.assertEqual((0, expected), (len(found["closures"]), len(found["notices"])))

    def test_a_second_value_of_a_comment_takes_the_closure_back(self):
        limited = situation(comments=[(DETOUR,)]).replace("</value></values>", "</value><value>Northbound only</value></values>")
        self.assertEqual(["notice"], outcome(limited))

    def test_a_time_that_cannot_be_read_closes_no_road(self):
        period = "<validPeriod><startOfPeriod>{}</startOfPeriod><endOfPeriod>{}</endOfPeriod></validPeriod>"
        for held, expected in (
            (times(), "closure"),
            (times(extra=period.format(START, END)), "closure"),
            (times(end="31.01.2027"), "notice"),
            (times(end=""), "notice"),
            (times(extra=period.format(START, "soon")), "notice"),
            (times(extra=period.format("soon", END)), "notice"),
        ):
            with self.subTest(held):
                whole = situation(held=held, beside_held=held).replace(times(), held)
                self.assertEqual([expected], outcome(whole))

    def test_fields_that_must_not_close_a_road(self):
        other = [[12.70, 51.29], [12.71, 51.30]]
        cases = {
            "one direction": {"lines": (ROUTE,)},
            "one direction of a second stretch": {"lines": (ROUTE, ROUTE[::-1], other)},
            "another line the other way": {"lines": (ROUTE, [[lon + 0.001, lat] for lon, lat in ROUTE[::-1]])},
            "another plan": {"plan": "F6"},
            "a slip road": {"carriageway": "slipRoads"},
            "a carriageway not known": {"carriageway": "cycleTrack"},
            "some road left": {"inner": CLOSED + "<impact><residualRoadWidth>3.5</residualRoadWidth></impact>"},
            "a limit of weight": {"inner": CLOSED + HEAVY},
            "a field not known": {"inner": CLOSED + "<somethingNew>1</somethingNew>"},
            "only recommended": {"inner": CLOSED.replace("mandatory", "advisory")},
            "not touched for two years": {"written": "2024-12-20"},
            "another end of one record": {"held": times(end="2027-01-30T23:59:00+01:00")},
            "hours of one record": {
                "beside_held": times(
                    extra="<validPeriod><recurringTimePeriodOfDay><startTimeOfPeriod>20:00:00</startTimeOfPeriod></recurringTimePeriodOfDay></validPeriod>"
                )
            },
            "traffic lights beside": {
                "beside": record("situationRecord", "x", MOVED.format("singleAlternateLineTraffic"), ROUTE),
            },
        }
        for name, case in cases.items():
            with self.subTest(name):
                self.assertEqual({"notice"}, set(outcome(situation(**case))))
        uncertain = situation().replace("<probabilityOfOccurrence>certain", "<probabilityOfOccurrence>probable", 1)
        self.assertEqual(["notice"], outcome(uncertain))
        forgotten = situation().replace("Time>2026-12-17", "Time>2024-12-20", 1)
        self.assertEqual(["notice"], outcome(forgotten))
        self.assertEqual(["closure"], outcome(situation(inner=CLOSED + "<impact><residualRoadWidth>0</residualRoadWidth></impact>")))
        self.assertEqual([], outcome(situation(real="test")))

    def test_a_road_given_as_closed_in_doubt_says_so_in_both_directions(self):
        [found] = published(situation("Leipzig; Kraneinsatz", lines=(ROUTE,)))["notices"]
        self.assertEqual(
            ("S45, Leipzig; Kraneinsatz, als gesperrt gemeldet", "roadworks", True), (found["text"], found["kind"], found["both"])
        )

    def test_the_text_has_what_is_known(self):
        for cause, comments, number, expected in (
            ("Coswig; Baumfällung", (), "S82", "S82, Coswig; Baumfällung"),
            ("K 8014; Kanalbau", (), "K8014", "K 8014; Kanalbau"),
            ("Leipzig; Straßenbau", (("Straßenbau",),), "Hauptstraße", "Leipzig; Straßenbau"),
            ("Grund unbekannt", (("Betrieb einer Baustellenzufahrt",),), "S1", "S1, Betrieb einer Baustellenzufahrt"),
            ("Grund unbekannt", (), "S1", "S1, Grund unbekannt"),
            ("Pirna; Umbau", (("S 1", "routeRecommendation"),), "", "Pirna; Umbau, Umleitung: S 1"),
        ):
            with self.subTest(cause):
                [found] = published(situation(cause, comments, inner=NARROWED, lines=(ROUTE,), number=number, plan="F6"))["notices"]
                self.assertEqual(expected, found["text"])
                self.assertEqual(number if number[1:].isdigit() else None, found["road"])

    def test_limits_for_lorries_and_works_beside_the_road_are_left_out(self):
        self.assertEqual([], outcome(situation(inner=MOVED.format("lanesDeviated") + HEAVY, plan="VF2")))
        self.assertEqual([], outcome(situation(inner="<roadMaintenanceType>roadsideWork</roadMaintenanceType>", plan="AA1")))
        self.assertEqual(["notice"], outcome(situation(inner=MOVED.format("newRoadworksLayout"), plan="VF1")))

    def test_an_end_on_new_years_eve_counts_while_the_delivery_stays_the_same(self):
        """Such an end is set across the board; whether the road stays closed is only known from the next delivery."""
        whole = situation().replace(END, "2026-12-31T23:59:00+01:00")
        reading = traffic.read_saxony(f"<publication>{whole}</publication>".encode(), NOW)

        def closures(moment):
            now = datetime.fromisoformat(moment).timestamp()
            return len(json.loads(traffic.incidents_snapshot([], now, saxon=[(now, reading)]))["closures"])

        self.assertEqual([1, 0], [closures(moment) for moment in ("2026-12-31T23:58:00+01:00", "2027-01-01T00:00:00+01:00")])

    def test_works_that_begin_later_are_kept_until_then(self):
        later = situation().replace(START, "2027-01-07T00:00:00+01:00")
        reading = traffic.read_saxony(f"<publication>{later}</publication>".encode(), NOW)
        start = datetime.fromisoformat("2027-01-07T00:00:00+01:00").timestamp()
        self.assertEqual(
            [0, 1], [len(json.loads(traffic.incidents_snapshot([], now, saxon=[(now, reading)]))["closures"]) for now in (start - 1, start)]
        )
        self.assertEqual(
            [],
            traffic.read_saxony(
                situation().replace(START, "2027-02-07T00:00:00+01:00").replace(END, "2027-03-07T00:00:00+01:00").encode(), NOW
            ),
        )

    def test_what_cannot_be_read_takes_nothing_else_along(self):
        broken = situation(ident="2").replace("<situationExtended>", "").replace("</situationExtended>", "")
        self.assertEqual(["closure", "unplaced"], outcome(situation(), broken))
        # Without a line for one stretch the others are told, but not as closed.
        self.assertEqual(["notice", "unplaced"], outcome(situation(lines=(ROUTE, ROUTE[::-1], None))))

    def test_a_site_listed_elsewhere_is_not_listed_again(self):
        [[listed]] = traffic.read_incidents(test_bavaria_works.RepeatTest().national(ROUTE, True), {}, NOW, national=True)
        reading = traffic.read_saxony(f"<publication>{situation()}</publication>".encode(), NOW)
        for road, expected in (("S 45", 1), (None, 1), ("S46", 2)):
            with self.subTest(road):
                entry = json.dumps({**json.loads(listed.entry), "both": True, "road": road})
                found = traffic.incidents_snapshot([[listed._replace(entry=entry)]], NOW, saxon=[(NOW, reading)])
                self.assertEqual(expected, len(json.loads(found)["closures"]))
        # Of the two directions the other source tells one.
        self.assertEqual(["closure", "closure"], outcome(situation(), national=test_bavaria_works.RepeatTest().national(ROUTE, True)))
        self.assertEqual(["closure"], outcome(situation(), situation(ident="2")))
        aside = [[lon + 0.0001, lat] for lon, lat in ROUTE]
        self.assertEqual(["closure", "closure"], outcome(situation(), situation(ident="2", lines=(aside, aside[::-1]))))


class SubscriptionTest(unittest.TestCase):
    def started(self, subscription):
        """The fetcher started for Saxony with what it is given, and the error file."""
        path = temporary.folder(self) / "nrw.json"
        with (
            mock.patch.object(traffic, "SAXONY_SUBSCRIPTION", subscription),
            mock.patch.object(traffic, "ROADWORKS_SUBSCRIPTION", ""),
            mock.patch.object(traffic, "BAVARIA_SUBSCRIPTION", ""),
            mock.patch.object(traffic, "INCIDENTS_FILE", str(path)),
            mock.patch.dict(traffic.os.environ, {"CITY_SUBSCRIPTIONS": ""}),
            mock.patch.object(traffic.threading, "Thread") as thread,
        ):
            traffic.start_incidents({}, threading.Event())
            calls = {call.kwargs["target"]: call.kwargs for call in thread.call_args_list}
            works, national = calls.get(traffic.keep_fetching_roadworks), calls[traffic.keep_fetching]
            if works:
                deliveries = [f"<publication>{situation()}</publication>".encode(), None, OSError("down"), OSError("no answer for 4711")]
                source, urls, waits = test_traffic.Mobilithek(deliveries, NOW, step=1800), [], []
                fetch, wait = source.fetch, source.wait
                source.fetch = lambda etag, url, *_, **__: urls.append(url) or fetch(etag, url)
                source.wait = lambda seconds: waits.append(seconds) or wait(seconds)
                source.run(lambda stopped, clock: works["target"](*works["args"][:2], stopped, clock, **works["kwargs"]))
                return national["kwargs"]["convert"], urls, waits, source.asked, path.with_name("nrw.json.saxony.error")
        return None, [], [], [], path.with_name("nrw.json.saxony.error")

    def test_the_works_are_asked_for_every_half_hour_and_outlast_two_failures(self):
        convert, urls, waits, asked, error = self.started("4711")
        address = "https://mobilithek.info:8443/mobilithek/api/v1.0/subscription/4711/clientPullService?subscriptionID=4711"
        self.assertEqual(([address] * 4, [1800] * 4, '"0"'), (urls, waits, asked[1]))
        self.assertEqual("OSError", error.read_text())
        # Last confirmed after half an hour; two fetches failed since, and a third may take its whole timeout.
        listed = [len(json.loads(convert([], NOW + 1800 + age))["closures"]) for age in (3 * 1800 + traffic.TIMEOUT, 4 * 1800)]
        self.assertEqual([1, 0], listed)

    def test_without_a_number_nothing_is_fetched(self):
        self.assertEqual((None, []), self.started("")[:2])
        convert, _, _, _, error = self.started("none")
        self.assertIsNone(convert)
        self.assertEqual("SAXONY_ROADWORKS_SUBSCRIPTION is not a number, the source stays off", error.read_text())


if __name__ == "__main__":
    unittest.main()
