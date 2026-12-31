"""Reports of VIZ.NRW and the cities that are marked as a closed road although cars get through, with texts of 30. and 31.12.2026."""

import json
import sys
import unittest
from datetime import datetime
from pathlib import Path
from xml.sax.saxutils import escape

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import traffic

NOW = datetime.fromisoformat("2026-12-30T17:00:00+00:00").timestamp()
PERIOD = "<overallStartTime>2026-12-01T00:00:00Z</overallStartTime>{}"
END = "<overallEndTime>2027-03-31T00:00:00Z</overallEndTime>"
CLOSED = "<roadOrCarriagewayOrLaneManagementType>roadClosed</roadOrCarriagewayOrLaneManagementType>"
WORKS = "<roadMaintenanceType>roadworks</roadMaintenanceType>"
RP = "Baustelle, gesperrt, bis 11.06.2027 18:00 Uhr"


def record(text, inner=CLOSED, times=END, second=None, both=False):
    values = "".join(f"<value>{escape(value)}</value>" for value in (text, second) if value)
    return f"""<situationRecord><validity><validityStatus>definedByValidityTimeSpec</validityStatus>
        <validityTimeSpecification>{PERIOD.format(times)}</validityTimeSpecification></validity>
        <generalPublicComment><comment><values>{values}</values></comment><commentType>description</commentType></generalPublicComment>
        <groupOfLocations><tpegLinearLocation><tpegDirection>{"bothWays" if both else "unknown"}</tpegDirection>
        <to><pointCoordinates><latitude>50.01</latitude><longitude>8.0</longitude></pointCoordinates></to>
        <from><pointCoordinates><latitude>50.0</latitude><longitude>8.0</longitude></pointCoordinates></from></tpegLinearLocation>
        </groupOfLocations>{inner}</situationRecord>"""


def published(*records, city=False, now=NOW):
    body = f'<publication><situation id="1">{"".join(records)}</situation></publication>'.encode()
    reading = traffic.read_incidents(body, {}, now, national=not city)
    national, cities = ([], [(now, reading)]) if city else (reading, [])
    return json.loads(traffic.incidents_snapshot(national, now, cities))


def vehicles(inner):
    return f"{CLOSED}<forVehiclesWithCharacteristicsOf>{inner}</forVehiclesWithCharacteristicsOf>"


def weight(tonnes, comparison="greaterThan"):
    return f"""<grossWeightCharacteristic><comparisonOperator>{comparison}</comparisonOperator>
        <grossVehicleWeight>{tonnes}</grossVehicleWeight></grossWeightCharacteristic>"""


class PartialClosuresTest(unittest.TestCase):
    def outcome(self, *records, **more):
        found = published(*records, **more)
        return ["closure"] * len(found["closures"]) + ["notice"] * len(found["notices"])

    def test_a_road_open_to_cars_by_its_text_is_a_notice_with_that_text(self):
        for text in (
            "Altmarkkreis Salzwedel, L19, zwischen B71 und Zichtau, Unfall mit LKW, halbseitig gesperrt, mit Vorsicht passierbar, "
            "Polizei ist benachrichtigt",
            "Hamburg, Billhorner Deich, zwischen Marckmannstraße und Billstraße, in beiden Richtungen halbseitig gesperrt, Blockabfertigung, "
            "vorübergehende Regelung durch provisorische Ampelanlagen, Dauerbaustelle, bis voraussichtlich 31.03.2027",
            "Hamburg, Saarlandstraße bis Schleidenstraße, zwischen Jarrestraße und Brucknerstraße, in beiden Richtungen Fahrbahn auf einen "
            "Fahrstreifen verengt, gesperrt für Fahrzeuge über 7,5 t, Brückenarbeiten",
            "Kreis Harburg, K69, zwischen Tötensen und Maldfeldstraße, in beiden Richtungen gesperrt für LKW, vorübergehende Beschränkung des "
            "zulässigen Gesamtgewichts auf 3,5 t, bitte folgen Sie der Beschilderung und nicht dem Navigationsgerät",
            "Kreis Celle, K48 Allerbrücke, zwischen Abzweig nach Nordburg und Langlingen, in beiden Richtungen gesperrt für Schwerverkehr über "
            "16 t, bis 31.12.2027 ca. 18:00 Uhr, Land- und Forstwirtschaftliche Fahrzeuge sowie der Linienverkehr sind ausgenommen.",
            "Einfahrt Heidenkopfstraße/Ochshäuser Straße für LKW gesperrt.",
            f"Rhein-Lahn-Kreis, K4 zwischen Abzweig nach Winden und Abzweig nach Hübingen {RP} Aufgrund Straßenschäden wird die K 4  für "
            "Kraftfahrzeuge über 3,5 t gesperrt.",
            "Ludwigshafen am Rhein, Hemshofstraße zwischen Carl-Bosch-Straße und Böhlstraße Baustelle, Richtungsfahrbahn gesperrt, bis "
            "31.12.2032 23:30 Uhr Sperrung für LKW mit Anhänger",
            f"Kreis Bad Dürkheim, Im Diedel zwischen Ruppertsberg und Abzweig nach Deidesheim {RP} Aufgrund der Durchfahrtshöhe von 2,9 m ist "
            "die Unterführung für Fahrzeuge mit einer Höhe von mehr als 2,9 m dauerhaft gesperrt.",
            f"Oberlahnstein zwischen Pfarrgasse und Ortsausgang {RP} Sperrung Parkplätze",
            "A71 Suhl Richtung Schweinfurt, Rastplatz Dolmar, gesperrt, Bauarbeiten, PWC Dolmar / FR: SW",
        ):
            with self.subTest(text):
                for city in (False, True):
                    found = published(record(text), record(text, WORKS), city=city)
                    self.assertEqual([], found["closures"])
                    self.assertEqual([(text, "roadworks")], [(item["text"], item["kind"]) for item in found["notices"]])
                self.assertEqual("other", published(record(text))["notices"][0]["kind"])

    def test_a_text_that_does_not_clearly_open_the_road_to_cars_leaves_it_closed(self):
        for text in (
            # The other road is closed on one side.
            f"Schönbach, Utzerather Straße zwischen Mühlenweg und Ortsausgang {RP} Vollsperrung der Utzerather Straße, sowie Im Graben, "
            "Lehmflur, Kirchstraße, Gartenstraße und Gassenflur, halbseitige Sperrung der Hauptstraße",
            f"Gillenfeld, Pulvermaarstraße bis Am Kirchberg zwischen Holzmaarstraße und Florinsweg {RP} Vollsperrung der Straße am Kirchberg, "
            "sowie halbseitige Sperrung der Pulvermaarstraße im Einmündungsbereich aufgrund eines Straßenausbaus",
            # One direction.
            "Berlin-Mitte, Behrenstraße, Richtung Ebertstraße, zwischen Friedrichstraße und B5, Glinkastraße, gesperrt, Bauarbeiten, bis "
            "voraussichtlich 30.09.2033, In der Gegenrichtung bleibt ein Fahrstreifen offen (Einbahnstraße).",
            "Hamburg, Haakestraße, zwischen Thörlstraße und Niemannstraße, gesperrt, Bauarbeiten, Einbahnstraßenregelung Richtung Westen",
            f"Ludwigshafen am Rhein, Von-der-Tann-Straße bis Gräfenaustraße zwischen Limburgstraße und Kanalstraße {RP} Gehwegsperrung/Sperrung "
            "einer Fahrtrichtung",
            "Apfelallee: Einbahnstraßenregelung in Richtung Oberneulander Landstraße An den Wühren: Einengung der Fahrbahn; Halteverbot;",
            f"Bad Kreuznach, Mannheimer Straße bis Bosenheimer Straße zwischen Wilhelmstraße und Alzeyer Straße {RP} Sperrung der "
            '"Ochsenbrücke" in Bad Kreuznach in Fahrtrichtung Innenstadt. Umleitung erfolgt über Mannheimer Straße, Ringstraße',
            # Only residents, or cars at some hours.
            f"Rhein-Lahn-Kreis, K30 zwischen Abzweig nach Aull und Altendiez {RP} Aufgrund gravierender Straßenschäden im Zuge der K30 wird diese "
            "für den Durchgangsverkehr voll gesperrt. Für Anlieger und Busse ist der Verkehr frei.",
            "Hamburg, Neuwiedenthaler Straße, in beiden Richtungen gesperrt, Unfall, Polizei ist vor Ort, Anwohner können passieren",
            f"Kreis Mayen-Koblenz, L208 zwischen Abzweig nach Mariaroth und B49 {RP} Vollsperrung der L208 Kondertal, Nach Abschluss der "
            "arbeitstäglichen Arbeiten sowie am Wochenende wird der Verkehrs mittels Lichtsignalanlage geregelt.",
            # Cars are named, or lorries only for the detour.
            "Durchfahrt Wahlershäuser Straße von/zu Zentgrafenstraße und Brunnenstraße für Kraftfahrzeuge gesperrt. Fußgänger und Radfahrer frei.",
            f"Dedenbach, Hauptstraße bis Kapellenstraße zwischen Schulweg und Seiferweg {RP} Sperrung der L88 in der Ortsgemeinde Dedenbach., Der "
            "Schwerlastverkehr wird über die L 86 sowie L 82 nach Niederzissen geführt., Der PKW-Verkehr wird innerörtlich umgeleitet.",
            "Sperrung des Trogbauwerkes; Einengung der Fahrbahn oberhalb des Troges; die Verkehrsregelung übernimmt eine Baustellenampel;",
            f"Kreis Bernkastel-Wittlich, K121 zwischen Abzweig nach Bäsch und Ende der Straße {RP} Vollsperrung der K 121 / K 50 im "
            "Zufahrtsbereich zum Erbeskopf und K 130 zw. Parkplatz und Hunsrückhaus",
            "A71 Suhl Richtung Schweinfurt, zwischen Rastplatz Dolmar und Meiningen-Süd, gesperrt, Bauarbeiten",
            # Cars get through here, but the text also says what is not known.
            "Hamburg, Brödermannsweg, zwischen Borsteler Chaussee und Holunderweg, halbseitig gesperrt, Blockabfertigung, Bauarbeiten, "
            "Blockverkehr über die Winterpause # bisherige Einbahnstraßenregelung wird ab 06.01.2027 wieder eingerichtet",
            "B42 Koblenz Richtung Rüdesheim zwischen Sankt Goarshausen und Abzweig nach Kaub Baustelle, gesperrt, von 28.09.2026 08:30 Uhr bis "
            '30.11.2026 23:59 Uhr B 42 "Loreley" nach Felsbruch halbseitige Sperrung; Die genaue Dauer kann aktuell noch nicht benannt werden.',
            f"B410 Gerolstein, Sarresdorfer Straße bis Brunnenstraße zwischen Kreisverkehr und Kyllweg {RP} Sperrung der Hochbrücke Gerolstein "
            "für Schwerlastverkehr., Eine Umleitung wird großräumig über Dohm-Lammersdorf und Rockeskyll eingerichtet.",
            f"Kreis Kaiserslautern, L363 zwischen A6, Ramstein-Miesenbach und Landstuhl {RP} Sperrung der L 363 in Landstuhl von dem "
            "Brückenbauwerk 6511538, für Fahrzeuge über 3,5t., Die Umleitung ist auch in die Gegenrichtung befahrbar.",
            f"Asselheim, Langgasse zwischen Ostergasse und Im Auweg {RP} Tonnagen Begrenzung wegen Brückenschäden",
            f"Obernhof, Alte Poststraße zwischen Neuer Weg und Ende der Straße {RP} Gelbachbrücke Weinähr, Traglastbegrenzung aufgrund "
            "Brückenschäden auf 7,5t zulässiges Gewicht.",
            "B49 Koblenz Richtung Montabaur zwischen LKW-Umgehung und Abzweig nach Niederelbert Baustelle, gesperrt, von 27.11.2026 00:00 Uhr "
            'bis 31.12.2030 23:59 Uhr Verbot ab 3 t tatsächlichem Gewicht wg. Gefälle/Steigung "Großer Herrgott"',
            f"Gillenfeld, Pulvermaarstraße zwischen Am Kirchberg und Holzmaarstraße {RP} Vollsperrung der Straße am Kirchberg, sowie halbseitige "
            "Sperrung der Pulvermaarstraße im Einmündungsbereich aufgrund eines Straßenausbaus",
            f"Unkel, Rabenhorststraße zwischen Am Schröterkreuz und In der Persch {RP} Vollsperrung Parkplatz am Güterbahnhof in 53572 Unkel, "
            "Rabenhorststraße, Einrichten eines Baustellenlagers. Verlegung einer Bushaltestelle",
            "Einengung der Fahrbahn; einseitig Sperrung des Geh-/Radweges; bitte Gegenseite nutzen! Halteverbot",
            # Made up from those above, where one more word changes the meaning.
            "Kreis Harburg, K69, in beiden Richtungen gesperrt für LKW und PKW, Baustelle",
            "Kreis Harburg, K69, in beiden Richtungen gesperrt für LKW, PKW und Busse, Baustelle",
            "Kreis Harburg, K69, in beiden Richtungen gesperrt für Fahrzeuge über 1,5 t, Baustelle",
            f"Kreis Harburg, K69 zwischen Tötensen und Leversen {RP} Vollausbau der K 69. Die L 213 ist für LKW gesperrt.",
            f"Kreis Harburg, K69 zwischen Tötensen und Leversen {RP} Vollausbau. Die Umleitung ist für LKW gesperrt.",
            f"Kreis Harburg, K69 zwischen Tötensen und Leversen {RP} Vollausbau, Umleitung mit Traglastbegrenzung auf 7,5 t",
            "Hamburg, Oberstraße, gesperrt, ab 15.01.2027 halbseitig gesperrt",
            "Kreis Harburg, K69, gesperrt für LKW, Busse und PKW, Baustelle",
            "Kreis Harburg, K69, gesperrt für LKW, Vollsperrung für alle Fahrzeuge",
            "Hamburg, Oberstraße, halbseitig gesperrt, Einbahnstraße Richtung Westen",
            "Hamburg, Oberstraße, Einbahnstraße Richtung Westen, halbseitig gesperrt",
            "Hamburg, Oberstraße, Keine Durchfahrt, halbseitig gesperrt",
            "Hamburg, Oberstraße, Die Umleitung für LKW gesperrt",
            "Kreis Harburg, K69, Vollausbau, Die L 213 ist für LKW gesperrt",
            "Kreis Harburg, K69, Vollausbau, L 213 für LKW gesperrt",
            "Hamburg, Oberstraße, Bis 31.12.2026 keine Durchfahrt. Ab 01.01.2027 halbseitig gesperrt",
            "A71 Suhl Richtung Schweinfurt, zwischen Meiningen-Süd und Rastplatz Dolmar, gesperrt, Bauarbeiten",
            f"Kreis Harburg, K69 zwischen K1 und L213 {RP} Keine Durchfahrt. Die L 213 ist für LKW gesperrt",
            f"Kreis Harburg, K69 zwischen K1 und L213 {RP} Aufgrund Straßenschäden wird die L 213 für Kraftfahrzeuge über 3,5 t gesperrt.",
            f"Gillenfeld, Pulvermaarstraße zwischen Am Kirchberg und Holzmaarstraße {RP} Vollsperrung der Fahrbahn Richtung Osten, "
            "halbseitige Sperrung der Pulvermaarstraße",
            f"Obernhof, Alte Poststraße zwischen Neuer Weg und Ende der Straße {RP} Traglastbegrenzung auf 1.500 kg",
            "Kreis Harburg, K69, gesperrt für Fahrzeuge über 1.500 kg, Baustelle",
        ):
            with self.subTest(text):
                self.assertEqual(["closure"], self.outcome(record(text), record(text, WORKS)))

    def test_a_statement_in_the_place_leaves_the_road_closed(self):
        for statement in (
            "Verbot der Durchfahrt Richtung Westen",
            "Verbot der Durchfahrt",
            "Durchfahrtsverbot Hauptstraße",
            "Durchfahrt von Autos und Lastwagen gesperrt",
            "Durchfahrt Autos",
            "Passage Personenwagen",
            "Umfahrung über die Hauptstraße",
            "Umfahrung Hauptstraße",
            "Hauptstraße Umleitung",
            "Die Ausweichstraße",
            "Fahrbahn Richtung Osten",
            "Richtung Westen",
            "Nordseite",
            "Einbahnstraße",
        ):
            for text in (
                f"{statement}, K69, {{}}",
                f"{statement} K69, {{}}",
                f"K69, {statement}, {{}}",
                f"K69 {statement}, {{}}",
                f"K69, {statement} {{}}",
                f"Kreis Harburg, K69, zwischen Tötensen und Maldfeldstraße, {statement}, {{}}",
                f"Kreis Harburg, K69, zwischen Tötensen und {statement}, {{}}",
                f"Hamburg, Oberstraße, {statement}, zwischen Grindelberg und Brahmsallee, {{}}",
                f"K69, {{}}, {statement}",
            ):
                for limit in ("halbseitig gesperrt", "gesperrt für LKW", "für LKW gesperrt"):
                    with self.subTest(text.format(limit)):
                        self.assertEqual(["closure"], self.outcome(record(text.format(limit))))
            with self.subTest(statement, field="lorry"):
                lorries = vehicles("<vehicleType>lorry</vehicleType>")
                self.assertEqual(["closure"], self.outcome(record(f"K69, {statement.removesuffix(' gesperrt')} gesperrt", lorries)))

    def test_a_closure_for_heavy_vehicles_by_its_fields_is_a_notice(self):
        lorry, car = "<vehicleType>lorry</vehicleType>", "<vehicleType>car</vehicleType>"
        for case, inner, expected in (
            ("lorries", vehicles(lorry), "notice"),
            ("lorries over a weight", vehicles(lorry + weight(3.5)), "notice"),
            ("over a weight", vehicles(weight(44)), "notice"),
            ("as Lower Saxony writes heavy traffic", vehicles(car + weight(16)), "notice"),
            ("abnormal loads", vehicles("<loadType>abnormalLoad</loadType>"), "notice"),
            ("cars", vehicles(car), "closure"),
            ("lorries and cars", vehicles(lorry + car), "closure"),
            ("lorries, and cars beside them", vehicles(lorry) + vehicles(car).removeprefix(CLOSED), "closure"),
            ("light vehicles", vehicles(weight(3.5, "lessThan")), "closure"),
            ("over a weight cars have", vehicles(weight(1.5)), "closure"),
            ("nothing named", vehicles(""), "closure"),
            ("through traffic", f"{CLOSED}<applicableForTrafficType>throughTraffic</applicableForTrafficType>", "closure"),
        ):
            with self.subTest(case):
                self.assertEqual([expected], self.outcome(record("B1 Berlin-Mitte, Gertraudenstraße, gesperrt, Brückenschäden", inner)))

    def test_fields_and_text_that_contradict_each_other_leave_the_road_closed(self):
        lorry, car = "<vehicleType>lorry</vehicleType>", "<vehicleType>car</vehicleType>"
        for text, inner in (
            ("K69, gesperrt, Vollsperrung für alle Fahrzeuge", lorry),
            ("K69, gesperrt für LKW, Busse und PKW", lorry),
            ("K69, gesperrt für Fahrzeuge über 1,5 t", weight(3.5)),
            ("K69, gesperrt für LKW", car),
        ):
            with self.subTest(text):
                self.assertEqual(["closure"], self.outcome(record(text, vehicles(inner))))

    def test_a_closure_keeps_its_directions_and_speaks_before_a_partial_one_of_its_situation(self):
        open_road, closed = record("K48, gesperrt für LKW, Baustelle", both=True), record("K48, gesperrt, Baustelle")
        [notice] = published(open_road)["notices"]
        self.assertTrue(notice["both"])
        found = published(open_road, closed)
        self.assertEqual((1, []), (len(found["closures"]), found["notices"]))
        self.assertNotIn("both", found["closures"][0])

    def test_a_second_value_of_a_comment_counts(self):
        self.assertEqual(["notice"], self.outcome(record("Hamburg, Oberstraße, Bauarbeiten", second="halbseitig gesperrt")))

    def test_a_closure_whose_end_cannot_be_read_is_a_notice(self):
        for city in (False, True):
            with self.subTest(city=city):
                for end, expected in ((END, "closure"), ("", "closure"), ("<overallEndTime>31.03.2027</overallEndTime>", "notice")):
                    self.assertEqual([expected], self.outcome(record("K9, gesperrt", times=end), city=city))

    def test_a_report_does_not_hold_during_its_exceptions(self):
        def pause(start, end):
            return f"""{END}<exceptionPeriod><startOfPeriod>2026-12-30T{start}:00:00Z</startOfPeriod>
                <endOfPeriod>2026-12-30T{end}:00:00Z</endOfPeriod></exceptionPeriod>"""

        for inner, sort in ((CLOSED, "closure"), (WORKS, "notice")):
            for city in (False, True):
                with self.subTest(sort, city=city):
                    self.assertEqual([], self.outcome(record("K9, gesperrt", inner, pause(16, 18)), city=city))
                    self.assertEqual([sort], self.outcome(record("K9, gesperrt", inner, pause(12, 16)), city=city))
        always = record("K9, gesperrt", times=pause(16, 18)).replace("definedByValidityTimeSpec", "active")
        self.assertEqual([], self.outcome(always))

    def test_a_source_fetched_before_the_clock_was_set_back_does_not_count(self):
        for name in ("cities", "works", "directed", "saxon", "mecklenburg"):
            reading = traffic.read_incidents(f'<p><situation id="1">{record("K9, gesperrt")}</situation></p>'.encode(), {}, NOW)
            for ahead, count in ((0, 1), (60, 1), (3600, 0)):
                with self.subTest(name, ahead=ahead):
                    found = json.loads(traffic.incidents_snapshot([], NOW, **{name: [(NOW + ahead, reading)]}))
                    self.assertEqual(count, len(found["closures"]))


if __name__ == "__main__":
    unittest.main()
