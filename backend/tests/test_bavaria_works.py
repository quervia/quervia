import json
import sys
import threading
import unittest
from datetime import UTC, datetime, timedelta
from pathlib import Path
from unittest import mock
from xml.sax.saxutils import escape

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import services
import temporary
import test_traffic
import traffic

NOW = datetime.fromisoformat("2026-12-30T17:00:00+00:00").timestamp()
START, END = "2026-12-14T06:00:00Z", "2027-02-26T16:00:00Z"
PERIOD = "von 14.12.2026 07:00 Uhr bis 26.02.2027 17:00 Uhr"
# The B286 south of Bad Kissingen, thinned out.
ROUTE = [[10.1206, 50.1612], [10.1239, 50.1538], [10.1301, 50.1467]]
PLACE = "B286 Bad Kissingen Richtung Schweinfurt\nzwischen Arnshausen und Oerlenbach"
CLOSED = "<roadOrCarriagewayOrLaneManagementType>roadClosed</roadOrCarriagewayOrLaneManagementType>"
WORKS = "<roadMaintenanceType>resurfacingWork</roadMaintenanceType>"
DETOUR = "<reroutingManagementType>followLocalDiversion</reroutingManagementType>"
LORRIES = """<forVehiclesWithCharacteristicsOf><vehicleType>lorry</vehicleType></forVehiclesWithCharacteristicsOf>"""
NIGHTLY = "<recurringTimePeriodOfDay><startTimeOfPeriod>20:00:00</startTimeOfPeriod></recurringTimePeriodOfDay>"


def comment(sort, value):
    return f"""<generalPublicComment><comment><values><value lang="de-DE">{escape(value)}</value></values></comment>
        <commentType>{sort}</commentType></generalPublicComment>"""


def position(tag, place):
    return f"<{tag}><latitude>{place[1]}</latitude><longitude>{place[0]}</longitude></{tag}>"


def drawn(line):
    inner = "".join(
        f'<intermediate index="{index}">{position("pointCoordinates", place)}</intermediate>' for index, place in enumerate(line[1:-1], 1)
    )
    return f"<linearByCoordinates>{position('start', line[0])}{inner}{position('end', line[-1])}</linearByCoordinates>"


def record(
    inner,
    text,
    line=ROUTE,
    ends=None,
    direction="unknown",
    descriptor=None,
    remark=None,
    carriageway=None,
    lane=None,
    codes="",
    start=START,
    end=END,
    times="",
    status="definedByValidityTimeSpec",
    written="2026-12-01T09:00:00Z",
    certain="certain",
):
    """A record as Bavaria publishes it, cut down from its delivery of 30.12.2026."""
    ends = ends or (line[0], line[-1])
    lanes = f"<lane>{lane}</lane>" if lane else ""
    named = f"""<supplementaryPositionalDescription><affectedCarriagewayAndLanes><carriageway>{carriageway}</carriageway>{lanes}
        </affectedCarriagewayAndLanes></supplementaryPositionalDescription>"""
    return f"""<situationRecord id="1.0"><situationRecordCreationTime>{written}</situationRecordCreationTime>
        <situationRecordVersionTime>{written}</situationRecordVersionTime>
        <probabilityOfOccurrence>{certain}</probabilityOfOccurrence><validity><validityStatus>{status}</validityStatus>
        <validityTimeSpecification><overallStartTime>{start}</overallStartTime><overallEndTime>{end}</overallEndTime>
        <validPeriod><startOfPeriod>{start}</startOfPeriod><endOfPeriod>{end}</endOfPeriod>{times}</validPeriod>
        </validityTimeSpecification></validity>{comment("description", text)}
        {comment("other", remark) if remark else ""}{comment("locationDescriptor", descriptor) if descriptor else ""}
        <groupOfLocations>{named if carriageway else ""}<tpegLinearLocation><tpegDirection>{direction}</tpegDirection>
        <to>{position("pointCoordinates", ends[1])}</to><from>{position("pointCoordinates", ends[0])}</from></tpegLinearLocation>{codes}
        <linearExtension><extendedLinear>{drawn(line)}</extendedLinear></linearExtension></groupOfLocations>{inner}</situationRecord>"""


def situation(*records, ident="BY/1", real="real"):
    return f"""<situation id="{ident}"><headerInformation><informationStatus>{real}</informationStatus></headerInformation>
        {"".join(records)}</situation>"""


def closure(
    status="gesperrt, Fahrbahnerneuerung", place=PLACE, tail="", period=PERIOD, inner=CLOSED, works=WORKS, ident="BY/1", real="real", **more
):
    """The two records of a closed road with one text: the closure and its works."""
    text = f"{place}\n{status}, {period}{tail}"
    return situation(record(inner, text, **more), *([record(works, text, **more)] if works else []), ident=ident, real=real)


def published(*situations, national=b"<publication/>", nrw=None, points=None, now=NOW):
    body = f"<publication>{''.join(situations)}</publication>".encode()
    whole = traffic.read_incidents(national, points or {}, now, national=True)
    works = [(now, traffic.read_roadworks(nrw, now))] if nrw else []
    return json.loads(traffic.incidents_snapshot(whole, now, works=works, directed=[(now, traffic.read_bavaria(body, points or {}, now))]))


def outcome(*situations, **more):
    """Whether one report is published as "closure", "notice", counted as unplaced, or left out."""
    result = published(*situations, **more)
    return ["closure"] * len(result["closures"]) + ["notice"] * len(result["notices"]) + ["unplaced"] * result["unplaced"]


class ClosureTest(unittest.TestCase):
    def test_a_closed_road_is_published_with_its_line_in_the_direction_given(self):
        [found] = published(closure())["closures"]
        self.assertEqual(
            {
                "id": "BY/1",
                "road": "B286",
                "kind": "roadClosed",
                "text": "B286 Bad Kissingen Richtung Schweinfurt, zwischen Arnshausen und Oerlenbach, gesperrt, Fahrbahnerneuerung, "
                + PERIOD,
                "points": ROUTE,
                "offsets": [0, 0],
                "placed": "line",
                "line": ROUTE,
            },
            found,
        )

    def test_the_known_forms_of_a_closure_close_the_road(self):
        for status in (
            "gesperrt",
            "gesperrt, Baustelle",
            "gesperrt, Brückenarbeiten",
            "gesperrt, Radweg gesperrt, Baustelle",
            "Richtungsfahrbahn gesperrt, Brückenabriss, Baustelle",
            "Bahnübergang gesperrt, Baustelle",
            "gesperrt, Karnevalsumzug",
        ):
            with self.subTest(status):
                self.assertEqual(["closure"], outcome(closure(status)))
        for place in (
            "Kreis Kitzingen, St2420\nzwischen Wiesenbronn und B286",
            "St2245 Leutershausen Richtung Oberdachstetten\nzwischen Unterfelden und Abzweig nach Spielberg",
            "B26 Weiden i.d.OPf., Christian-Seltmann-Straße bis Etzenrichter Straße\nin Höhe Kreisverkehr",
            "Neustadt a.d.Donau, Bahnhofstraße (KEH 19)\nzwischen Freihalder Straße und Marktplatz",
            "B299 Neumarkt i.d.OPf. Richtung Neustadt a.d.Donau\nzwischen Sandersdorf und Abzweig nach Mendorf",
            "St2216 Oettingen i.Bay. Richtung Suffersheim\nzwischen Steinhart und Abzweig nach Zirndorf",
        ):
            with self.subTest(place):
                self.assertEqual(["closure"], outcome(closure(place=place)))
        for tail in (
            "\nEine Umleitung ist ausgeschildert.",
            "\nEine Umleitung ist eingerichtet.\n\nEs wird ggf. weitere Bauphasen geben. Bitte informieren Sie sich auf unserem Baustellenkalender.",
            ", empfohlene Umleitung: Großhabersdorf - St 2410 - FÜ 19 und umgekehrt.\nEine Umleitung ist ausgeschildert.",
            ", empfohlene Umleitung: über Hofer Str. - Abzw. Mainbach - A 9 AS Hof - GVS Grafengars",
            ", empfohlene Umleitung: Ab Eggenthal über die OAL 12 nach Irsee - B 16 Leinau und umgekehrt.",
            ", empfohlene Umleitung: Wird durch Gesamtumleitung der Maßnahmen StBA N und StBA AN abgedeckt.",
        ):
            with self.subTest(tail):
                self.assertEqual(["closure"], outcome(closure(tail=tail)))

    def test_a_closure_given_twice_is_published_once(self):
        text = f"{PLACE}\ngesperrt, Bahnübergang gesperrt, {PERIOD}"
        self.assertEqual(["closure"], outcome(situation(record(CLOSED, text), record(CLOSED, text))))

    def test_a_slip_road_is_told_from_the_road_beside_it(self):
        for status, carriageway in (
            ("Einfahrt gesperrt, Baustelle", "entrySlipRoad"),
            ("Ausfahrt gesperrt, Baustelle", "exitSlipRoad"),
            ("Verbindungsfahrbahn gesperrt, Baustelle", "connectingCarriageway"),
        ):
            with self.subTest(status):
                place = "A93 Rosenheim Richtung Kiefersfelden\nEinfahrt Brannenburg"
                [found] = published(closure(status, place=place, carriageway=carriageway))["closures"]
                self.assertTrue(found["slip"])
        [found] = published(closure("Richtungsfahrbahn gesperrt, Baustelle", carriageway="mainCarriageway"))["closures"]
        self.assertFalse(found["slip"])

    def test_wordings_that_must_not_close_a_road(self):
        """Every one of these comes with the field that calls the road closed."""
        statuses = (
            "gesperrt für LKW über 7,5 t, Brückenarbeiten",
            "gesperrt für Schwerverkehr, Baustelle",
            "gesperrt für Fahrzeuge mit einer Höhe über 2 m, Baustelle",
            "Durchfahrt gesperrt für LKW über 40 t, Baustelle",
            "geänderte Verkehrsregelung, gesperrt, Baustelle",
            "gesperrt, Einbahnstraßenregelung, Baustelle",
            "gesperrt, Wanderbaustelle",
            "gesperrt, Fahrbahnverengung, Baustelle",
            "gesperrt, für beide Richtungen nur ein Fahrstreifen abwechselnd frei, Baustelle",
            "halbseitig gesperrt, Baustelle",
            "teilweise gesperrt, Baustelle",
            "zeitweise gesperrt, Baustelle",
            "nachts gesperrt, Baustelle",
            "kurzzeitig gesperrt, Baustelle",
            "linker Fahrstreifen gesperrt, Baustelle",
            "Standstreifen gesperrt, Baustelle",
            "Radweg gesperrt, Baustelle",
            "Gehweg gesperrt, Baustelle",
            "Parkplatz gesperrt, Baustelle",
            "nicht gesperrt, Baustelle",
            "gesperrt, Baustelle, täglich von 20:00 Uhr bis 05:00 Uhr",
            "gesperrt, Baustelle, Anlieger frei",
            "Beschränkungen",
            "Baustelle",
            # The carriageway is not named so by its field.
            "Einfahrt gesperrt, Baustelle",
        )
        tails = (
            "\nAnlieger frei.",
            "\nLinienverkehr frei.",
            "\nBusse K 2, K 3, Citybus und Oberhausbus frei.",
            "\nDauerhaft gesperrt. Landwirtschaflicher Verkehr frei.",
            "\nEine Umleitung ist ausgeschildert.\nDie Baufelder in der Straße wechseln je nach Baufortschritt.",
            "\nEine Umleitung ist nur für Fußgänger einzurichten.",
            "\nEine Umleitung für den Radverkehr ist ausgeschildert.",
            "\nDie Fahrbahn ist abschnittsweise komplett gesperrt.",
            "\nNur nachts.",
            "\nGesperrt für Ausweichverkehr bei Stau auf der Autobahn.",
            ", Mo-Fr 08:00-16:00 Uhr",
            ", empfohlene Umleitung: für LKW über die B 19",
            ", empfohlene Umleitung: über St 2292, PKW können die Baustelle passieren",
            ", empfohlene Umleitung: über St 2292, Anlieger frei",
            ", empfohlene Umleitung: über St 2292, von 20 bis 5 Uhr",
            ", empfohlene Umleitung: über St 2292 (halbseitig befahrbar)",
            ", empfohlene Umleitung: über St 2292 (20-5)",
            ", empfohlene Umleitung: über St 2292*",
            ", empfohlene Umleitung: über die Behelfsumfahrung.",
            ", empfohlene Umleitung: über Hofmannstraße – Im Häspelein. Richtung Markt OFFEN",
            ", empfohlene Umleitung: über Hofmannstraße – Im Häspelein. Durch den Markt",
            ", empfohlene Umleitung: über Hofmannstraße - Markt OFFEN",
            ", empfohlene Umleitung: über Hofmannstraße - Markt ZUGÄNGLICH",
            ", empfohlene Umleitung: über Hofmannstraße. Markt",
            ", empfohlene Umleitung: über Hofmannstraße - Markt Offen",
            ", empfohlene Umleitung: über Hofmannstraße in Richtung Markt",
            ", empfohlene Umleitung: in Fahrtrichtung Markt über Hofmannstraße",
            ", empfohlene Umleitung: Stadteinwärts über Hofmannstraße",
            ", empfohlene Umleitung: Fahrräder über die B 19",
            ", empfohlene Umleitung: Anrainer über die B 19",
            ", empfohlene Umleitung: B 19 Fahrräder",
        )
        places = (
            "B286 Bad Kissingen, Radweg\nzwischen Arnshausen und Oerlenbach",
            "B286 Bad Kissingen, Parkplatz\nzwischen Arnshausen und Oerlenbach",
            "B286 Bad Kissingen, linker Fahrstreifen\nzwischen Arnshausen und Oerlenbach",
            "B286 Bad Kissingen Richtung Schweinfurt\nEinfahrt Oerlenbach",
            "A3 Passau Richtung Nürnberg\nKreuz Regensburg Überleitung zur A93 Richtung Holledau",
            "B286 Bad Kissingen OFFEN\nzwischen Arnshausen und Oerlenbach",
            "B286 Bad Kissingen. Durch Oerlenbach\nzwischen Arnshausen und Oerlenbach",
            "B286 Bad Kissingen, nur Gegenrichtung\nzwischen Arnshausen und Oerlenbach",
            "",
        )
        cases = [{"status": status} for status in statuses] + [{"tail": tail} for tail in tails] + [{"place": place} for place in places]
        self.assertGreaterEqual(len(cases), 40)
        for case in cases:
            with self.subTest(**case):
                self.assertEqual(["notice"], outcome(closure(**case)))

    def test_fields_that_must_not_close_a_road_whatever_the_text_says(self):
        lanes = "<impact><numberOfOperationalLanes>1</numberOfOperationalLanes></impact>"
        for name, case in {
            "for lorries only": {"inner": CLOSED + LORRIES},
            "for through traffic only": {"inner": CLOSED + "<applicableForTrafficType>throughTraffic</applicableForTrafficType>"},
            "a lane is left": {"inner": CLOSED + lanes},
            "only advised": {"inner": "<complianceOption>advisory</complianceOption>" + CLOSED},
            "only lanes are closed": {"inner": CLOSED.replace("roadClosed", "laneClosures")},
            "one lane for both": {"inner": CLOSED.replace("roadClosed", "singleAlternateLineTraffic")},
            "a field not known": {"inner": CLOSED + "<somethingNew>1</somethingNew>"},
            "a limit beside the works": {"works": WORKS + LORRIES},
            "a lane beside the works": {"works": WORKS + lanes},
            "only likely": {"certain": "probable"},
            "only one lane named": {"carriageway": "mainCarriageway", "lane": "leftLane"},
            "a slip road by its field alone": {"carriageway": "exitSlipRoad"},
            "a service road": {"carriageway": "serviceRoad"},
            "a line against its ends": {"ends": (ROUTE[-1], ROUTE[0])},
            "an end an hour after the text's": {"end": "2027-02-26T17:00:00Z"},
            "another period in the text": {"period": "von 14.12.2026 07:00 Uhr bis 15.12.2026 17:00 Uhr"},
            "hours of one day in the text": {"period": "am 30.12.2026 von 09:00 Uhr bis 15:00 Uhr"},
            "a remark in a field of its own": {"remark": "Anlieger frei."},
            "a place in a field of its own": {"descriptor": "Kreis Bad Kissingen, B286 Radweg"},
            "nobody has touched it for two years": {"written": "2024-12-29T09:00:00Z"},
        }.items():
            with self.subTest(name):
                self.assertEqual(["notice"], outcome(closure(**case)))
        # An exercise or a test says nothing about the road.
        self.assertEqual([], outcome(closure(real="test")))

    def test_another_management_of_the_road_at_the_same_time_takes_the_closure_back(self):
        text = f"{PLACE}\ngesperrt, Baustelle, {PERIOD}"
        for other in ("singleAlternateLineTraffic", "heightRestrictionInOperation", "narrowLanes", "other"):
            with self.subTest(other):
                found = situation(record(CLOSED, text), record(CLOSED.replace("roadClosed", other), text))
                self.assertEqual(["notice"], outcome(found))
                # Also when it holds only at some hours or days, or at another time: how the two go together is not told.
                days = "<recurringDayWeekMonthPeriod><applicableDay>wednesday</applicableDay></recurringDayWeekMonthPeriod>"
                for times in (
                    {"times": NIGHTLY},
                    {"times": days},
                    {"start": "2026-11-01T06:00:00Z", "end": "2026-12-01T06:00:00Z"},
                    {"start": "2027-02-01T06:00:00Z"},
                    {"status": "suspended"},
                    {"status": "active"},
                ):
                    with self.subTest(times):
                        found = situation(record(CLOSED, text), record(CLOSED.replace("roadClosed", other), text, **times))
                        self.assertEqual(["notice"], outcome(found))

    def test_a_closure_whose_records_hold_at_different_times_is_a_notice(self):
        text = f"{PLACE}\ngesperrt, Baustelle, {PERIOD}"
        self.assertEqual(["closure"], outcome(situation(record(CLOSED, text), record(WORKS, text))))
        for times in ({"times": NIGHTLY}, {"end": "2027-03-26T16:00:00Z"}, {"status": "active"}):
            with self.subTest(times):
                self.assertEqual(["notice"], outcome(situation(record(CLOSED, text), record(WORKS, text, **times))))

    def test_a_limit_for_lorries_without_works_is_no_news_for_a_car(self):
        limit = {"works": None, "inner": CLOSED + LORRIES}
        self.assertEqual([], outcome(closure("gesperrt für LKW über 7,5 t", **limit)))
        self.assertEqual([], outcome(closure("gesperrt für Schwerlasttransporte über 3,5 t", **limit)))
        self.assertEqual(["notice"], outcome(closure("gesperrt für Fahrzeuge mit einer Höhe über 2 m", **limit)))
        # Roads closed to those who would leave a jammed motorway stay open to a route that is planned along them.
        other = CLOSED.replace("roadClosed", "other")
        self.assertEqual([], outcome(closure("Beschränkungen", tail="\nGesperrt für Ausweichverkehr.", works=None, inner=other)))

    def test_works_that_close_nothing_are_a_notice_of_their_kind(self):
        text = f"{PLACE}\nFahrbahnverengung, Brückenarbeiten, {PERIOD}"
        works = "<roadMaintenanceType>maintenanceWork</roadMaintenanceType>"
        found = situation(record(CLOSED.replace("roadClosed", "narrowLanes"), text), record(works, text))
        [notice] = published(found)["notices"]
        self.assertEqual(("maintenanceWork", "B286", ROUTE), (notice["kind"], notice["road"], notice["line"]))
        self.assertEqual(text.replace("\n", ", "), notice["text"])
        # The queue that is published with some works does not name their kind.
        queue = record("<abnormalTrafficType>other</abnormalTrafficType>", text)
        [notice] = published(situation(queue, record(works, text)))["notices"]
        self.assertEqual("maintenanceWork", notice["kind"])
        # A closure that is only told as a notice does not call the road closed by its kind.
        [notice] = published(closure(tail="\nAnlieger frei.", works=None))["notices"]
        self.assertEqual("other", notice["kind"])


class TimeTest(unittest.TestCase):
    def test_a_report_counts_only_while_it_holds(self):
        found = closure(start="2027-01-04T06:00:00Z", period="von 04.01.2027 07:00 Uhr bis 26.02.2027 17:00 Uhr")
        body = f"<publication>{found}</publication>".encode()
        reading = traffic.read_bavaria(body, {}, NOW)

        def closures(at):
            now = datetime.fromisoformat(at).timestamp()
            return len(json.loads(traffic.incidents_snapshot([], now, directed=[(now, reading)]))["closures"])

        self.assertEqual(
            [0, 1, 1, 0],
            [closures(f"{day}:00+00:00") for day in ("2027-01-04T05:59", "2027-01-04T06:00", "2027-02-26T15:59", "2027-02-26T16:00")],
        )

    def test_the_text_names_the_same_time_in_summer(self):
        times = {
            "start": "2027-06-01T05:00:00Z",
            "end": "2027-06-30T15:00:00Z",
            "period": "von 01.06.2027 07:00 Uhr bis 30.06.2027 17:00 Uhr",
        }
        self.assertEqual(["closure"], outcome(closure(**times), now=datetime(2027, 6, 2, tzinfo=UTC).timestamp()))
        last = {**times, "end": "2027-06-30T21:59:59Z", "period": "von 01.06.2027 07:00 Uhr bis 30.06.2027 23:59 Uhr"}
        self.assertEqual(["closure"], outcome(closure(**last), now=datetime(2027, 6, 2, tzinfo=UTC).timestamp()))
        until = {**times, "period": "bis 30.06.2027 17:00 Uhr"}
        self.assertEqual(["closure"], outcome(closure(**until), now=datetime(2027, 6, 2, tzinfo=UTC).timestamp()))

    def test_the_time_in_the_text_is_the_local_time_of_that_day(self):
        def summer(end, told):
            period = f"bis {told} Uhr"
            return outcome(closure(start="2027-06-01T05:00:00Z", end=end, period=period), now=datetime(2027, 6, 2, tzinfo=UTC).timestamp())

        self.assertEqual(["closure"], summer("2027-06-30T14:00:00Z", "30.06.2027 16:00"))
        self.assertEqual(["notice"], summer("2027-06-30T15:00:00Z", "30.06.2027 16:00"))
        # The day the clocks go back, before and after that hour.
        self.assertEqual(["closure"], summer("2027-10-30T22:00:00Z", "31.10.2027 00:00"))
        self.assertEqual(["closure"], summer("2027-10-31T04:00:00Z", "31.10.2027 05:00"))
        self.assertEqual(["notice"], summer("2027-10-31T03:00:00Z", "31.10.2027 05:00"))
        # An end told only in the text.
        self.assertEqual(["notice"], outcome(closure().replace(f"<overallEndTime>{END}</overallEndTime>", "")))

    def test_a_time_that_cannot_be_read_closes_no_road(self):
        for tag in ("startOfPeriod", "endOfPeriod"):
            with self.subTest(tag):
                time = START if tag == "startOfPeriod" else END
                self.assertEqual(["notice"], outcome(closure().replace(f"<{tag}>{time}</{tag}>", f"<{tag}>soon</{tag}>")))
        self.assertEqual(["notice"], outcome(closure(end="31.01.2027")))

    def test_a_second_value_of_a_comment_takes_the_closure_back(self):
        self.assertEqual(["notice"], outcome(closure().replace("</value></values>", "</value><value>Northbound only</value></values>")))

    def test_exceptions_and_hours_of_the_day_do_not_close_the_road_all_day(self):
        self.assertEqual([], outcome(closure(times=NIGHTLY)))
        pause = "<startOfPeriod>2026-12-24T00:00:00Z</startOfPeriod><endOfPeriod>2027-01-06T00:00:00Z</endOfPeriod>"
        found = closure().replace("</validPeriod>", f"</validPeriod><exceptionPeriod>{pause}</exceptionPeriod>")
        self.assertEqual([], outcome(found))
        self.assertEqual(["closure"], outcome(found, now=NOW + timedelta(days=8).total_seconds()))

    def test_a_notice_stays_until_the_works_of_its_situation_begin(self):
        first = record(CLOSED, f"{PLACE}\ngesperrt, bis 02.01.2027 07:00 Uhr\nAnlieger frei.", end="2027-01-02T06:00:00Z")
        for start, kinds in (
            ("2027-01-04T06:00:00Z", ["other", None, "resurfacingWork"]),
            ("2027-01-01T06:00:00Z", ["other"] + 2 * ["resurfacingWork"]),
        ):
            works = record(WORKS, f"{PLACE}\nBaustelle, bis 26.02.2027 17:00 Uhr", start=start)
            body = f"<publication>{situation(first, works)}</publication>".encode()
            reading, found = traffic.read_bavaria(body, {}, NOW), []
            for day in ("2026-12-31", "2027-01-03", "2027-01-05"):
                now = datetime.fromisoformat(f"{day}T12:00:00+00:00").timestamp()
                notices = json.loads(traffic.incidents_snapshot([], now, directed=[(now, reading)]))["notices"]
                found.append(notices[0]["kind"] if notices else None)
            with self.subTest(start):
                self.assertEqual(kinds, found)
        # While both hold, the works name the kind.
        now = datetime.fromisoformat("2027-01-01T12:00:00+00:00").timestamp()
        [notice] = json.loads(traffic.incidents_snapshot([], now, directed=[(now, reading)]))["notices"]
        self.assertEqual("resurfacingWork", notice["kind"])

    def test_works_that_last_as_long_as_the_closure_are_not_kept(self):
        [kept] = traffic.read_bavaria(f"<publication>{closure()}</publication>".encode(), {}, NOW)
        self.assertEqual([traffic.CLOSURE], [report.rank for report in kept])

    def test_a_closure_shorter_than_its_works_leaves_a_notice(self):
        text = f"{PLACE}\ngesperrt, Baustelle, {PERIOD}"
        works = record(WORKS, text)
        for part in ({"end": "2026-12-20T06:00:00Z"}, {"status": "suspended"}):
            with self.subTest(part):
                self.assertEqual(["notice"], outcome(situation(record(CLOSED, text, **part), works)))


class DamageTest(unittest.TestCase):
    def test_no_damage_to_one_report_takes_another_along(self):
        sound = closure(ident="BY/2", line=[[lon + 0.1, lat] for lon, lat in ROUTE])
        whole = closure()
        broken = {
            "a coordinate is no number": whole.replace(str(ROUTE[1][0]), "east"),
            "a coordinate is not on earth": whole.replace(str(ROUTE[1][1]), "950.1"),
            "no line": whole.replace("linearByCoordinates", "lineByCoordinates"),
            "a point is missing": whole.replace('index="1"', 'index="2"'),
            "two lines": whole.replace("</extendedLinear>", f"{drawn(ROUTE[::-1])}</extendedLinear>"),
            "a line without an end": whole.replace("<end>", "<fin>").replace("</end>", "</fin>"),
        }
        for name, found in broken.items():
            with self.subTest(name):
                self.assertNotEqual(whole, found)
                self.assertEqual(["closure", "unplaced"], outcome(found, sound))
        # Without its ends the direction of the line cannot be checked.
        endless = whole.replace("<tpegLinearLocation>", "<tpegPointLocation>").replace("</tpegLinearLocation>", "</tpegPointLocation>")
        self.assertEqual(["closure", "notice"], outcome(endless, sound))
        for name, found in {
            "no text": closure().replace("<value lang", "<worth lang").replace("</value>", "</worth>"),
            "a date that does not exist": closure(period="von 31.02.2026 07:00 Uhr bis 26.02.2027 17:00 Uhr"),
            "a time of writing that is none": closure(written="yesterday"),
        }.items():
            with self.subTest(name):
                self.assertEqual(1, len(published(found, sound)["closures"]))

    def test_the_line_of_the_detour_is_not_the_closed_road(self):
        text = f"{PLACE}\ngesperrt, Baustelle, {PERIOD}, empfohlene Umleitung: über St 2292"
        way = f"<alternativeRoute>{drawn([[10.2, 50.2], [10.3, 50.3]])}</alternativeRoute>"
        [found] = published(situation(record(CLOSED, text), record(WORKS, text), record(DETOUR + way, text)))["closures"]
        self.assertEqual(ROUTE, found["line"])


class RoadTest(unittest.TestCase):
    # The A96 near Buchloe.
    LINE = [[10.76, 48.03], [10.80, 48.04], [10.84, 48.05]]
    POINTS = {"1": [10.76, 48.03, None, 2, "A96", "Buchloe"], "2": [10.84, 48.05, 1, None, "A96", "Landsberg"]}
    CODES = f"""<alertCLinear><alertCLocationCountryCode>D</alertCLocationCountryCode>
        <alertCLocationTableNumber>1</alertCLocationTableNumber><alertCDirection>
        <alertCDirectionCoded>positive</alertCDirectionCoded></alertCDirection>
        {test_traffic.point("alertCMethod4PrimaryPointLocation", 2, 0)}
        {test_traffic.point("alertCMethod4SecondaryPointLocation", 1, 0)}</alertCLinear>"""

    def test_a_district_road_is_never_taken_for_a_motorway(self):
        place, descriptor = "A1 zwischen Rommelsried und Biburg", "Kreis Augsburg, A1 zwischen Rommelsried und Biburg"
        [found] = published(closure(place=place, descriptor=descriptor))["closures"]
        self.assertIsNone(found["road"])
        self.assertTrue(found["text"].startswith("Kreis Augsburg, A1 zwischen Rommelsried und Biburg, gesperrt"), found["text"])
        for named in ("Kreis Augsburg, A3\nzwischen Abzweig nach Margertshausen und Oberschönenfeld", place):
            with self.subTest(named):
                # Also when the location codes lead along a motorway beside it.
                [found] = published(closure(place=named, codes=self.CODES, line=self.LINE), points=self.POINTS)["closures"]
                self.assertIsNone(found["road"])
                self.assertEqual(self.LINE, found["line"])

    def test_a_motorway_is_named_when_the_location_table_knows_it(self):
        place = "A96 Lindau Richtung München\nzwischen Buchloe und Landsberg"
        more = {"place": place, "codes": self.CODES, "line": self.LINE}
        self.assertEqual("A96", published(closure(**more), points=self.POINTS)["closures"][0]["road"])
        self.assertIsNone(published(closure(**more))["closures"][0]["road"])
        district = published(closure(**more, descriptor="Kreis Augsburg, A96"), points=self.POINTS)
        self.assertIsNone(district["closures"][0]["road"])

    def test_the_road_is_named_by_its_number(self):
        for place, road in (
            ("St2245 Leutershausen", "St2245"),
            ("St 2245 Leutershausen", "St2245"),
            ("Kreis Kitzingen, KT11\nzwischen Wiesenbronn und Castell", "KT11"),
            ("AIC7 Friedberg", "AIC7"),
            ("Kreis München, Egmatinger Straße", None),
            ("Nürnberg, Landgrabenstraße", None),
        ):
            with self.subTest(place):
                self.assertEqual(road, published(closure(place=place))["closures"][0]["road"])

    def test_the_gateway_takes_only_motorways_for_motorways(self):
        self.assertEqual([True, True], [services.motorway_road(road) for road in ("A96", "A 3")])
        self.assertEqual([False] * 6, [services.motorway_road(road) for road in ("AIC7", "AN50", "AB14", "AS18", "B286", None)])


class RepeatTest(unittest.TestCase):
    def test_both_directions_are_published_each_with_its_own_line(self):
        back = {"line": ROUTE[::-1], "ident": "BY/2"}
        found = published(closure(), closure(**back))["closures"]
        self.assertEqual([ROUTE, ROUTE[::-1]], [report["line"] for report in found])
        found = published(closure("Baustelle", inner=""), closure("Baustelle", inner="", **back))["notices"]
        self.assertEqual([ROUTE, ROUTE[::-1]], [report["line"] for report in found])
        [found] = published(closure("in beiden Richtungen gesperrt, Baustelle", direction="bothWays"))["closures"]
        self.assertTrue(found["both"])

    def national(self, line, closed, sort="constructionWorkType"):
        """A report of VIZ.NRW drawn along the line."""
        places = " ".join(f"{lon},{lat}" for lon, lat in line)
        what = CLOSED if closed else f"<{sort}>constructionWork</{sort}>"
        return f"""<publication><situation id="VIZ"><situationRecord id="VIZ"><validity><validityStatus>active</validityStatus></validity>
            {comment("description", "B286 Arnshausen")}<groupOfLocations><linearExtension><linearLineStringExtension><gmlLineString>
            <coordinates>{places}</coordinates></gmlLineString></linearLineStringExtension></linearExtension></groupOfLocations>{what}
            </situationRecord></situation></publication>""".encode()

    def test_what_another_source_lists_in_the_same_direction_is_not_listed_again(self):
        works = {"status": "Baustelle", "inner": ""}
        for line, closed, case, expected in (
            (ROUTE, True, {}, ["closure"]),
            (ROUTE, True, works, ["closure"]),
            (ROUTE, False, works, ["notice"]),
            # A notice does not stand for a closure, nor does the other direction for this one.
            (ROUTE, False, {}, ["closure", "notice"]),
            (ROUTE[::-1], True, {}, ["closure", "closure"]),
            (ROUTE[::-1], False, works, ["notice", "notice"]),
        ):
            with self.subTest(line=line, closed=closed, case=case):
                self.assertEqual(expected, outcome(closure(**case), national=self.national(line, closed)))

    def test_a_line_drawn_beside_the_other_is_the_same_road_only_when_it_is_near(self):
        # Straight to the north, and about 18 and 25 m east of it.
        line = [[10.12, 50.16], [10.12, 50.165], [10.12, 50.17]]
        for aside, expected in ((0.00025, ["closure"]), (0.00035, ["closure", "closure"])):
            with self.subTest(aside):
                beside = [[lon + aside, lat] for lon, lat in line]
                self.assertEqual(expected, outcome(closure(line=line), national=self.national(beside, True)))

    def test_reports_of_the_same_source_are_repeats_only_when_they_are_the_same(self):
        beside = [[lon + 0.0001, lat] for lon, lat in ROUTE]
        self.assertEqual(["closure"], outcome(closure(), closure(ident="BY/2")))
        for name, other in {
            "another street that runs into it": {"place": "Bad Windsheim, Külsheimer Straße", "line": [*beside, [10.14, 50.14]]},
            "another line": {"line": beside},
            "another text": {"place": "B286 Bad Kissingen Richtung Schweinfurt\nzwischen Arnshausen und Nüdlingen"},
            "another period": {"end": "2027-02-26T16:00:30Z"},
        }.items():
            with self.subTest(name):
                self.assertEqual(["closure", "closure"], outcome(closure(), closure(ident="BY/2", **other)))
        self.assertEqual(["closure", "notice"], outcome(closure(), closure("Baustelle", inner="", ident="BY/2")))

    def test_another_road_or_a_slip_road_is_not_a_repeat(self):
        national = self.national(ROUTE, True)
        for told, place, expected in (
            ("St2246", "St2245 Leutershausen", 2),
            ("L2246", "St2245 Leutershausen", 2),
            ("S2246", "St2245 Leutershausen", 2),
            ("S2245", "St2245 Leutershausen", 1),
            ("L2245", "St2245 Leutershausen", 1),
            ("St 2245", "St2245 Leutershausen", 1),
            ("B286", "St2245 Leutershausen", 2),
            ("K DAH7", "AIC7 Friedberg", 2),
            ("K AIC7", "AIC7 Friedberg", 1),
            ("K7", "AIC7 Friedberg", 1),
            ("K8", "AIC7 Friedberg", 2),
            (None, "St2245 Leutershausen", 1),
        ):
            with self.subTest(told=told, place=place):
                [[listed]] = traffic.read_incidents(national, {}, NOW, national=True)
                listed = listed._replace(entry=json.dumps({**json.loads(listed.entry), "road": told}))
                body = f"<publication>{closure(place=place)}</publication>".encode()
                found = traffic.incidents_snapshot([[listed]], NOW, directed=[(NOW, traffic.read_bavaria(body, {}, NOW))])
                self.assertEqual(expected, len(json.loads(found)["closures"]))
        ramp = closure("Einfahrt gesperrt, Baustelle", place="B286 Bad Kissingen\nEinfahrt Oerlenbach", carriageway="entrySlipRoad")
        self.assertEqual(["closure", "closure"], outcome(ramp, national=national))

    def test_what_nrws_works_list_is_not_listed_again(self):
        for site, case in (
            (test_traffic.site("Vollsperrung", line=ROUTE, road="B286"), {}),
            (test_traffic.site("Weg", "1n + 1n", "uo", (), line=ROUTE, road="B286"), {"status": "Baustelle", "inner": ""}),
        ):
            with self.subTest(case):
                nrw = f"<publication>{test_traffic.nrw_situation(site)}</publication>".encode()
                [found] = [
                    report for reports in published(closure(**case), nrw=nrw).values() if isinstance(reports, list) for report in reports
                ]
                self.assertEqual("NRW/1", found["id"])


class FetchTest(unittest.TestCase):
    def fetched(self, subscription, deliveries, minutes):
        """What is written minute by minute when Bavaria answers with these deliveries, and what was asked for."""
        path = temporary.folder(self) / "nrw.json"
        with (
            mock.patch.object(traffic, "BAVARIA_SUBSCRIPTION", subscription),
            mock.patch.object(traffic, "ROADWORKS_SUBSCRIPTION", ""),
            mock.patch.object(traffic, "INCIDENTS_FILE", str(path)),
            mock.patch.dict(traffic.os.environ, {"CITY_SUBSCRIPTIONS": ""}),
            mock.patch.object(traffic.threading, "Thread") as thread,
        ):
            traffic.start_incidents({}, threading.Event())
            started = {call.kwargs["target"]: call.kwargs for call in thread.call_args_list}
            works = started.pop(traffic.keep_fetching_roadworks, None)
            [national] = started.values()
            source, urls, waits = test_traffic.Mobilithek(deliveries, NOW, step=300), [], []
            if works:
                fetch, wait = source.fetch, source.wait
                source.fetch = lambda etag, url, *_, **__: urls.append(url) or fetch(etag, url)
                source.wait = lambda seconds: waits.append(seconds) or wait(seconds)
                source.run(lambda stopped, clock: works["target"](*works["args"][:2], stopped, clock, **works["kwargs"]))
        written = [len(json.loads(national["kwargs"]["convert"]([], NOW + 60 * minute))["closures"]) for minute in minutes]
        return written, urls, waits, source.asked, path.with_name("nrw.json.bavaria.error")

    def test_the_works_are_fetched_every_five_minutes_under_the_subscription_given(self):
        body = f"<publication>{closure()}</publication>".encode()
        written, urls, waits, asked, _ = self.fetched("4711", [body, None, OSError("down"), OSError("down")], [5, 20, 24, 25])
        self.assertEqual([1, 1, 1, 0], written)
        address = "https://mobilithek.info:8443/mobilithek/api/v1.0/subscription/4711/clientPullService?subscriptionID=4711"
        self.assertEqual([address] * 4, urls)
        self.assertEqual([300] * 4, waits)
        self.assertEqual('"0"', asked[1])

    def test_without_a_subscription_or_with_none_that_is_a_number_nothing_is_fetched(self):
        self.assertEqual(([0], []), self.fetched("", [], [0])[:2])
        for value in ("47 11", "4711/..", "https://example.org/4711", "４７１１"):
            with self.subTest(value):
                written, urls, _, _, error = self.fetched(value, [], [0])
                self.assertEqual(([0], []), (written, urls))
                self.assertEqual("BAVARIA_ROADWORKS_SUBSCRIPTION is not a number, the source stays off", error.read_text())

    def test_no_error_tells_the_address(self):
        for error in (ValueError("unknown url type: https://mobilithek.info"), OSError("no answer for 4711")):
            with self.subTest(str(error)):
                self.assertEqual(type(error).__name__, self.fetched("4711", [error], [])[-1].read_text())


if __name__ == "__main__":
    unittest.main()
