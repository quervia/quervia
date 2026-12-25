import io
import json
import re
import sys
import threading
import unittest
import zipfile
from datetime import datetime
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import temporary
import traffic

NS = 'xmlns="http://datex2.eu/schema/2/2_0" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"'


def point(name, code, offset):
    return (
        f"<{name}><alertCLocation><alertCLocationName><values><value/></values></alertCLocationName>"
        f"<specificLocation>{code}</specificLocation></alertCLocation>"
        f"<offsetDistance><offsetDistance>{offset}</offsetDistance></offsetDistance></{name}>"
    )


def record(ident, head, tail, direction="positive", delay="221.0", length="1300", table="01", kind="queuingTraffic"):
    """One situation as Die Autobahn GmbH sends it (7.12.2026): every record has exactly this shape."""
    return f"""<situation id="{ident}" version="4"><situationRecord id="{ident}" version="4" xsi:type="AbnormalTraffic">
<probabilityOfOccurrence>certain</probabilityOfOccurrence>
<validity><validityStatus>definedByValidityTimeSpec</validityStatus>
<validityTimeSpecification><overallStartTime>2026-12-07T17:04:00+01:00</overallStartTime></validityTimeSpecification></validity>
<impact><delays><delayTimeValue>{delay}</delayTimeValue></delays></impact>
<groupOfLocations xsi:type="Linear"><alertCLinear xsi:type="AlertCMethod4Linear">
<alertCLocationCountryCode>D</alertCLocationCountryCode><alertCLocationTableNumber>{table}</alertCLocationTableNumber>
<alertCLocationTableVersion>22.0</alertCLocationTableVersion>
<alertCDirection><alertCDirectionCoded>{direction}</alertCDirectionCoded></alertCDirection>
{point("alertCMethod4PrimaryPointLocation", head[0], head[1])}{point("alertCMethod4SecondaryPointLocation", tail[0], tail[1])}
</alertCLinear></groupOfLocations>
<abnormalTrafficType>{kind}</abnormalTrafficType>{f"<queueLength>{length}</queueLength>" if length else ""}
</situationRecord></situation>"""


def publication(*records):
    return (
        f'<?xml version="1.0" encoding="UTF-8"?><d2LogicalModel {NS} modelBaseVersion="2"><exchange/>'
        f'<payloadPublication xsi:type="SituationPublication" lang="DE"><publicationTime>2026-12-07T17:13:00+01:00</publicationTime>'
        f"{''.join(records)}</payloadPublication></d2LogicalModel>"
    ).encode()


# A5 near Freiburg (positive: northwards) and A7 near Garlstorf with parking places in between, as in LCL 22.0.
POINTS = {
    "11573": [7.8109, 48.0497, 11572, 11574, "A5", "Schauinsland"],
    "11574": [7.81265, 48.0614, 11573, 11575, "A5", "Freiburg-Nord"],
    "11575": [7.7877, 48.1152, 11574, 11576, "A5", "Teningen"],
    "12362": [10.0797, 53.238, 54383, 54384, "A7", "Garlstorf"],
    "54384": [10.08755, 53.2533, 12362, 54385, "A7", "Utspann"],
    "54385": [10.0772, 53.29135, 54384, 12363, "A7", "Eichberg"],
}


class JamsTest(unittest.TestCase):
    def test_a_jam_is_read_with_its_delay_length_kind_start_and_both_locations(self):
        [jam] = traffic.jams(publication(record("vi-avl.1", (11575, 1274), (11574, 0))))
        self.assertEqual(
            {
                "id": "vi-avl.1",
                "delay": 221,
                "length": 1300,
                "kind": "queuingTraffic",
                "since": "2026-12-07T17:04:00+01:00",
                "direction": "positive",
                "head": (11575, 1274),
                "tail": (11574, 0),
            },
            jam,
        )

    def test_records_of_another_table_or_without_location_or_delay_are_left_out(self):
        body = publication(
            record("other-table", (11575, 0), (11574, 0), table="02"),
            record("no-delay", (11575, 0), (11574, 0), delay=""),
            record("no-code", ("x", 0), (11574, 0)),
            record("kept", (11575, 0), (11574, 0), length=None),
        )
        self.assertEqual([("kept", None)], [(jam["id"], jam["length"]) for jam in traffic.jams(body)])

    def test_jams_are_placed_from_tail_to_head_in_either_direction_of_the_table(self):
        body = publication(
            record("north", (11575, 1274), (11574, 0)),
            # Southbound on the A7: from Eichberg past Utspann to Garlstorf, against the table's positive direction.
            record("south", (12362, 0), (54385, 1203), direction="negative", kind="stationaryTraffic"),
            # Named the wrong way round: still found by stepping the other way.
            record("swapped", (11575, 0), (11573, 0), direction="negative"),
            record("unknown", (11575, 0), (99999, 0)),
            # One location only: no direction to check a route against.
            record("single", (11575, 0), (11575, 300)),
        )
        value = traffic.snapshot(body, POINTS, 1234.0)
        self.assertEqual((1234.0, 2), (value["fetched"], value["unplaced"]))
        north, south, swapped = value["jams"]
        self.assertEqual([[7.81265, 48.0614], [7.7877, 48.1152]], north["points"])
        self.assertEqual(([0, 1274], "A5", "Freiburg-Nord", "Teningen"), (north["offsets"], north["road"], north["from"], north["to"]))
        self.assertEqual([[10.0772, 53.29135], [10.08755, 53.2533], [10.0797, 53.238]], south["points"])
        self.assertEqual(([1203, 0], "Eichberg", "Garlstorf"), (south["offsets"], south["from"], south["to"]))
        self.assertEqual(3, len(swapped["points"]))

    def test_a_publication_without_change_keeps_the_jams_and_renews_their_age_and_a_failure_is_noted(self):
        folder = temporary.folder(self)
        path = str(folder / "current.json")
        stopped = threading.Event()
        answers = iter([(publication(record("a", (11575, 0), (11574, 0))), "e1"), (None, "e1"), OSError("down")])

        def fetch(etag, *_, **__):
            answer = next(answers)
            if isinstance(answer, Exception):
                stopped.set()
                raise answer
            return answer

        # Each round reads the clock at its start, for the file and for the wait.
        clock = iter(range(10, 100))
        with mock.patch.object(traffic.realtime, "fetch", fetch), mock.patch.object(stopped, "wait", lambda _: stopped.is_set()):
            traffic.keep_fetching(path, POINTS, stopped, clock=lambda: next(clock))
        value = json.loads(Path(path).read_text())
        self.assertEqual((14, ["a"]), (value["fetched"], [jam["id"] for jam in value["jams"]]))
        self.assertEqual("OSError: down", Path(path + ".error").read_text())


class IncidentsTest(unittest.TestCase):
    """The closures and notices of VIZ.NRW: an excerpt of its publication of 7.12.2026 with one situation of each kind."""

    def test_city_reports_fill_gaps_only_while_fresh_and_active(self):
        now = datetime.fromisoformat("2026-12-07T20:30:00+00:00").timestamp()

        def report(identifier, coordinates):
            return f"""<situation id="{identifier}"><situationRecord>
                <validity><validityStatus>active</validityStatus></validity>
                <groupOfLocations><linearExtension><linearExtended><gmlLineString>
                <srsName>WGS84</srsName><posList>{coordinates}</posList>
                </gmlLineString></linearExtended></linearExtension></groupOfLocations>
                <roadMaintenanceType>installationWork</roadMaintenanceType></situationRecord>
                <situationExtension><situationExtended><overallSituation><generalPublicComment>
                <comment><values><value>{identifier}</value></values></comment>
                </generalPublicComment></overallSituation></situationExtended></situationExtension>
                </situation>""".encode()

        national = report("national", "51 8 51 8.01")
        city = report("city", "52 8 52 8.01")
        feeds = [report("national", "53 8 53 8.01"), report("local", "51.0001 8 51 8.01"), b"<broken", city, report("copy", "52 8 52 8.01")]
        result = traffic.incidents_snapshot(national, {}, now, [(now, body) for body in feeds])
        self.assertEqual(["national", "city"], [item["text"] for item in result["notices"]])
        self.assertEqual([[8, 52], [8.01, 52]], result["notices"][1]["points"])
        reverse = report("reverse", "51 8.0005 51 8")
        both = traffic.incidents_snapshot(report("forward", "51 8 51 8.0005"), {}, now, [(now, reverse)])
        self.assertEqual(["forward", "reverse"], [item["id"] for item in both["notices"]])
        expired = traffic.incidents_snapshot(national, {}, now, [(now - 300, city)])
        self.assertEqual(["national"], [item["text"] for item in expired["notices"]])

    def test_extended_linear_preserves_intermediate_points(self):
        body = b"""<situation id="works"><situationRecord><validity><validityStatus>active</validityStatus></validity>
            <constructionWorkType>constructionWork</constructionWorkType>
            <generalPublicComment><comment><values><value>Baustelle</value></values></comment></generalPublicComment>
            <groupOfLocations><linearExtension><extendedLinear><linearWithinLinearElement><linearElement>
            <startPointOfLinearElement><pointCoordinates><latitude>51</latitude><longitude>8</longitude></pointCoordinates></startPointOfLinearElement>
            <intermediatePointOnLinearElement><pointCoordinates><latitude>51.1</latitude><longitude>8.1</longitude></pointCoordinates></intermediatePointOnLinearElement>
            <endPointOfLinearElement><pointCoordinates><latitude>51</latitude><longitude>8.2</longitude></pointCoordinates></endPointOfLinearElement>
            </linearElement></linearWithinLinearElement></extendedLinear></linearExtension></groupOfLocations>
            </situationRecord></situation>"""
        [notice] = traffic.incidents_snapshot(body, {}, 0)["notices"]
        self.assertEqual([[8, 51], [8.1, 51.1], [8.2, 51]], notice["points"])

    def test_a_linear_element_is_cut_to_the_section_its_report_names(self):
        def works(start, end, kinds=("DistanceFromLinearElementStart", "DistanceFromLinearElementStart")):
            return f"""<situation id="works" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"><situationRecord>
                <validity><validityStatus>active</validityStatus></validity>
                <roadMaintenanceType>roadworks</roadMaintenanceType>
                <generalPublicComment><comment><values><value>Baustelle</value></values></comment></generalPublicComment>
                <groupOfLocations><linearExtension><extendedLinear><linearWithinLinearElement><linearElement>
                <startPointOfLinearElement><pointCoordinates><latitude>51</latitude><longitude>9</longitude></pointCoordinates></startPointOfLinearElement>
                <intermediatePointOnLinearElement><pointCoordinates><latitude>51.001</latitude><longitude>9</longitude></pointCoordinates></intermediatePointOnLinearElement>
                <endPointOfLinearElement><pointCoordinates><latitude>51.002</latitude><longitude>9</longitude></pointCoordinates></endPointOfLinearElement>
                </linearElement>
                <fromPoint xsi:type="{kinds[0]}"><distanceAlong>{start}</distanceAlong></fromPoint>
                <toPoint xsi:type="{kinds[1]}"><distanceAlong>{end}</distanceAlong></toPoint>
                </linearWithinLinearElement></extendedLinear></linearExtension></groupOfLocations>
                </situationRecord></situation>""".encode()

        def points(body):
            [notice] = traffic.incidents_snapshot(body, {}, 0)["notices"]
            return [[round(lon, 6), round(lat, 6)] for lon, lat in notice["points"]]

        # 111.2 m between the element's points, northwards.
        self.assertEqual([[9, 51.0005], [9, 51.001], [9, 51.0015]], points(works(55.6, 166.8)))
        self.assertEqual([[9, 51.0005], [9, 51.002]], points(works(55.6, 222.4))[::2])
        self.assertEqual([[9, 51], [9, 51.001], [9, 51.002]], points(works(0, 230)))
        whole = [[9, 51], [9, 51.001], [9, 51.002]]
        self.assertEqual(whole, points(works(0, 0, ("DistanceFromLinearElementStart", "DistanceFromLinearElementReferent"))))
        self.assertEqual(whole, points(works(300, 400)))

    def test_a_broken_city_delivery_is_noted_and_the_last_readable_one_kept(self):
        folder = temporary.folder(self)
        stopped = threading.Event()
        good = b"<d2LogicalModel/>"
        answers = iter([(good, "e1"), (b"<html><body>Wartung", "e2"), (None, "e2")])
        asked = []

        def fetch(etag, url, *_, **__):
            asked.append((etag, url))
            answer = next(answers)
            if answer[0] is None:
                stopped.set()
            return answer

        latest = {"city": None}
        clock = iter(range(10, 100))
        with (
            mock.patch.object(traffic, "INCIDENTS_FILE", str(folder / "nrw.json")),
            mock.patch.object(traffic.realtime, "fetch", fetch),
            mock.patch.object(stopped, "wait", lambda _: stopped.is_set()),
        ):
            traffic.keep_fetching_city("city", latest, stopped, clock=lambda: next(clock))
        self.assertEqual(good, latest["city"][1])
        self.assertTrue((folder / "nrw.json.city.error").read_text().startswith("ParseError"))
        # After a broken delivery the next request asks for the whole publication again.
        self.assertEqual([None, "e1", None], [etag for etag, _ in asked])
        self.assertTrue(all(url.endswith("city") for _, url in asked))

    SAMPLE = (Path(__file__).parent / "data" / "nrw_sample.xml").read_bytes()
    # The A4 between Reichshof/Bergneustadt and Gummersbach, westbound the negative direction.
    A4 = {
        "11132": [7.6459, 50.9732, 11131, None, "A4", "Reichshof/Bergneustadt"],
        "11131": [7.5236, 50.9729, None, 11132, "A4", "Gummersbach"],
    }

    def at(self, moment):
        return traffic.incidents(self.SAMPLE, self.A4, datetime.fromisoformat(moment))

    def test_the_drawn_line_places_a_closure_with_its_directions_and_carriageway(self):
        """VIZ.NRW draws the closed road itself; codes and ends only name the junctions around it."""
        ends = """<tpegLinearLocation><tpegDirection>{}</tpegDirection>
            <to><pointCoordinates><latitude>51.02</latitude><longitude>8.03</longitude></pointCoordinates></to>
            <from><pointCoordinates><latitude>51.0</latitude><longitude>8.0</longitude></pointCoordinates></from></tpegLinearLocation>"""
        codes = """<alertCLinear><alertCLocationCountryCode>D</alertCLocationCountryCode><alertCLocationTableNumber>1</alertCLocationTableNumber>
            <alertCDirection><alertCDirectionCoded>positive</alertCDirectionCoded></alertCDirection>
            <alertCMethod4PrimaryPointLocation><alertCLocation><specificLocation>2</specificLocation></alertCLocation></alertCMethod4PrimaryPointLocation>
            <alertCMethod4SecondaryPointLocation><alertCLocation><specificLocation>1</specificLocation></alertCLocation></alertCMethod4SecondaryPointLocation>
            </alertCLinear>"""
        table = {"1": [8.0, 51.0, None, 2, "A7", "Nord"], "2": [8.05, 51.05, 1, None, "A7", "Süd"]}

        def closure(line, direction="unknown", carriageway=None, places=codes):
            position = f"<affectedCarriagewayAndLanes><carriageway>{carriageway}</carriageway></affectedCarriagewayAndLanes>"
            body = f"""<situation id="c"><situationRecord><validity><validityStatus>active</validityStatus></validity>
                <generalPublicComment><comment><values><value>Ausfahrt gesperrt</value></values></comment></generalPublicComment>
                <groupOfLocations>{f"<supplementaryPositionalDescription>{position}</supplementaryPositionalDescription>" if carriageway else ""}
                {ends.format(direction)}{places}<linearExtension><linearLineStringExtension><gmlLineString><coordinates>{line}</coordinates>
                </gmlLineString></linearLineStringExtension></linearExtension></groupOfLocations>
                <roadOrCarriagewayOrLaneManagementType>roadClosed</roadOrCarriagewayOrLaneManagementType></situationRecord></situation>"""
            [found] = traffic.incidents(body.encode(), table, datetime.fromisoformat("2026-12-07T20:30:00+00:00"))["closures"]
            return found

        drawn = "8.0,51.0 8.001,51.001\n 8.03,51.02"
        found = closure(drawn, carriageway="exitSlipRoad")
        self.assertEqual(([[8.0, 51.0], [8.001, 51.001], [8.03, 51.02]], "A7", True), (found["line"], found["road"], found["slip"]))
        # A gateway from before the line reads only these, so they stay what they were.
        self.assertEqual(([[8.0, 51.0], [8.05, 51.05]], [0, 0], "codes"), (found["points"], found["offsets"], found["placed"]))
        without_codes = closure(drawn, places="")
        self.assertEqual(([[8.0, 51.0], [8.03, 51.02]], "ends"), (without_codes["points"], without_codes["placed"]))
        self.assertNotIn("both", found)
        self.assertIs(False, closure(drawn, carriageway="mainCarriageway")["slip"])
        self.assertNotIn("slip", closure(drawn, carriageway="serviceRoad"))
        self.assertIs(True, closure(drawn, direction="bothWays")["both"])
        self.assertEqual([[8.0, 51.0], [8.001, 51.001]], closure("8.0,51.0 8.001,51.001")["line"])
        # Two points far apart may cut across a winding road.
        for unusable in (
            "8.0,51.0 8.03,51.02",
            "",
            "8.0,51.0",
            "8.0,51.0 8.0,51.0",
            "8.0,51.0 x,51.02",
            "8.0 51.0 8.1 51.1",
            "8.0,51.0 8.0,151.0",
        ):
            with self.subTest(line=unusable):
                self.assertNotIn("line", closure(unusable))

        # Drawn against the ends it names, as 7 of 1000 reports were on 25.12.2026: nobody can tell which direction is meant.
        self.assertIs(True, closure("8.03,51.02 8.02,51.01 8.0,51.0")["both"])
        self.assertIs(True, closure("8.0012,51.0012 8.0010,51.0010", places="")["both"])

    def test_what_holds_now_is_a_closure_or_a_notice_with_its_text_and_line_in_the_direction_of_travel(self):
        found = self.at("2026-12-07T20:30:00+00:00")
        a4, a57 = found["closures"]
        self.assertEqual(("A4", "roadClosed"), (a4["road"], a4["kind"]))
        self.assertEqual(
            "A4 Olpe Richtung Köln, zwischen Reichshof/Bergneustadt und Gummersbach, Baustelle, Richtungsfahrbahn gesperrt, "
            "bis 18.12.2026 10:00 Uhr",
            a4["text"],
        )
        # Placed by its location codes, from the start of the closure to its end.
        self.assertEqual(([[7.6459, 50.9732], [7.5236, 50.9729]], [0, 0]), (a4["points"], a4["offsets"]))
        # Only TPEG coordinates: from its start to its end, the road read from its text.
        self.assertEqual("A57", a57["road"])
        self.assertTrue(a57["text"].startswith("A57 Richtung Krefeld, zwischen Kreuz Köln-Nord und Köln-Chorweiler"))
        self.assertEqual(2, len(a57["points"]))
        # Lane closures only: a notice of its roadworks, placed by TPEG since the table here lacks its codes.
        [a1] = found["notices"]
        self.assertEqual(("A1", "resurfacingWork"), (a1["road"], a1["kind"]))
        # The accident closes a ramp named only as a point: no line a route could be checked against.
        self.assertEqual(1, found["unplaced"])
        # Suspended, planned for later and a jam (from the motorway feed with its delay) are left out.
        self.assertNotIn("L70", json.dumps(found))
        self.assertNotIn("A31", json.dumps(found))
        self.assertNotIn("Stau", json.dumps(found))

    def test_construction_and_non_motorway_queues_reach_the_route_as_notices(self):
        now = datetime.fromisoformat("2026-12-07T20:30:00+00:00")
        works = self.SAMPLE.replace(b"roadMaintenanceType", b"constructionWorkType").replace(b"resurfacingWork", b"constructionWork")
        [notice] = traffic.incidents(works, {}, now)["notices"]
        self.assertEqual("constructionWork", notice["kind"])
        queue = works.replace(b"constructionWorkType", b"abnormalTrafficType").replace(b"constructionWork", b"queuingTraffic")
        self.assertEqual([], traffic.incidents(queue, {}, now)["notices"])
        [notice] = traffic.incidents(queue.replace(b"A1 ", b"B1 "), {}, now)["notices"]
        self.assertEqual(("B1", "queuingTraffic"), (notice["road"], notice["kind"]))
        [notice] = traffic.incidents(queue.replace(b"A1 ", b"B 56n "), {}, now)["notices"]
        self.assertEqual("queuingTraffic", notice["kind"])

    def test_a_report_published_under_several_situations_is_listed_once(self):
        body = self.SAMPLE.decode()
        start = body.index("<situation ")
        end = body.index("</situation>", start) + len("</situation>")
        copy = re.sub(r'id="[^"]*"', 'id="copy"', body[start:end], count=1)
        doubled = (body[:end] + copy + body[end:]).encode()
        once = traffic.incidents(self.SAMPLE, self.A4, datetime.fromisoformat("2026-12-07T20:30:00+00:00"))
        twice = traffic.incidents(doubled, self.A4, datetime.fromisoformat("2026-12-07T20:30:00+00:00"))
        self.assertEqual(once, twice)

    def test_a_closure_planned_for_later_holds_in_its_time_and_one_over_is_gone(self):
        found = self.at("2026-12-08T19:30:00+00:00")
        self.assertEqual(["A4", "L70"], [closure["road"] for closure in found["closures"]])
        self.assertEqual([], found["notices"])
        # Both are over by the time the A4 reopens.
        self.assertEqual([], self.at("2026-12-18T09:30:00+00:00")["closures"])

    def test_a_time_without_offset_counts_as_utc_and_hours_of_the_day_are_not_taken_to_hold_all_day(self):
        def record(period):
            return traffic.ET.fromstring(
                f"<situationRecord><validity><validityStatus>definedByValidityTimeSpec</validityStatus><validityTimeSpecification>"
                f"<overallStartTime>2026-12-07T18:00:00</overallStartTime><validPeriod>{period}</validPeriod>"
                f"</validityTimeSpecification></validity></situationRecord>"
            )

        now = datetime.fromisoformat("2026-12-07T20:30:00+00:00")
        self.assertTrue(traffic.holds(record("<startOfPeriod>2026-12-07T19:00:00</startOfPeriod>"), now))
        self.assertFalse(traffic.holds(record("<startOfPeriod>2026-12-07T21:00:00</startOfPeriod>"), now))
        nightly = "<recurringTimePeriodOfDay><startTimeOfPeriod>20:00:00</startTimeOfPeriod></recurringTimePeriodOfDay>"
        self.assertFalse(traffic.holds(record(nightly), now))

    def test_the_fetcher_writes_them_with_the_time_of_the_publication(self):
        value = traffic.incidents_snapshot(self.SAMPLE, self.A4, datetime.fromisoformat("2026-12-07T20:30:00+00:00").timestamp())
        self.assertEqual((2, 1), (len(value["closures"]), len(value["notices"])))
        self.assertEqual(datetime.fromisoformat("2026-12-07T20:30:00+00:00").timestamp(), value["fetched"])


class TableTest(unittest.TestCase):
    def test_the_bast_zip_becomes_points_with_neighbours_road_and_name(self):
        tables = {
            "POINTS.DAT": "CID;TABCD;LCD;CLASS;TCD;STCD;JUNCTIONNUMBER;RNID;N1ID;N2ID;POL_LCD;OTH_LCD;SEG_LCD;ROA_LCD;INPOS;INNEG;OUTPOS;"
            "OUTNEG;PRESENTPOS;PRESENTNEG;DIVERSIONPOS;DIVERSIONNEG;XCOORD;YCOORD;INTERRUPTSROAD;URBAN;JNID\r\n"
            "58;1;11574;P;1;3;61;;17640;;417;;7127;;1;1;1;1;1;1;15;42;+00781265;+4806140;;0;\r\n"
            "58;1;16000;P;1;3;;;9;;417;;;16587;1;1;1;1;1;1;;;+00700000;+5000000;;0;\r\n",
            "POFFSETS.DAT": "CID;TABCD;LCD;NEG_OFF_LCD;POS_OFF_LCD\r\n58;1;11574;11573;11575\r\n58;1;16000;;\r\n",
            "NAMES.DAT": "CID;LID;NID;NAME;NCOMMENT;OFFICIALNAME\r\n58;1;17640;Freiburg-Nord;;\r\n",
            "ROADS.DAT": "CID;TABCD;LCD;CLASS;TCD;STCD;ROADNUMBER;RNID;N1ID;N2ID;POL_LCD;PES_LEV;RDID\r\n58;1;16587;L;1;3;L3241;;1;2;3;;\r\n",
            "SEGMENTS.DAT": "CID;TABCD;LCD;CLASS;TCD;STCD;ROADNUMBER;RNID;N1ID;N2ID;ROA_LCD;SEG_LCD;POL_LCD;RDID\r\n"
            "58;1;7127;L;1;1;A5;;1;2;9;;417;\r\n",
        }
        buffer = io.BytesIO()
        with zipfile.ZipFile(buffer, "w") as archive:
            for name, content in tables.items():
                archive.writestr(f"LCL22_deutsch/LCL22.0.D_230515/{name}", "﻿" + content)
        path = temporary.folder(self) / "lcl.zip"
        path.write_bytes(buffer.getvalue())
        self.assertEqual(
            {"11574": [7.81265, 48.0614, 11573, 11575, "A5", "Freiburg-Nord"], "16000": [7.0, 50.0, None, None, "L3241", None]},
            traffic.table(path),
        )


if __name__ == "__main__":
    unittest.main()
