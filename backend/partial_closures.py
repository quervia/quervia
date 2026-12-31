"""Whether a report of VIZ.NRW or of a city that is published as a closed road says that cars still get through, for traffic.py.
The publications have only one mark for a road closed altogether, on one side or for lorries. Their reports close roads people rely
on, so a report stays a closure unless a known clause spares the cars and all else in the text is known to change nothing about
that. The patterns are read off the deliveries of 30. and 31.12.2026 with about 1,000 different texts."""

import re
from typing import NamedTuple

import bavaria_works
import saxony_works

# From this limit on, in tonnes, a car gets through.
HEAVY = 3.0
# Vehicle types of DATEX II that are no car.
LORRIES = frozenset(("lorry", "articulatedVehicle", "tanker"))


class Limit(NamedTuple):
    """The vehicles one element of a record names as those it is for."""

    types: frozenset[str]
    load: str | None
    comparison: str | None
    weight: float | None  # in tonnes

    def spares_cars(self) -> bool:
        # Lower Saxony writes "Schwerverkehr über 16 t" as cars of more than 16 t, so the weight comes first.
        if self.weight is not None:
            return self.comparison in ("greaterThan", "greaterThanOrEqualTo") and self.weight >= HEAVY
        return self.load == "abnormalLoad" or (bool(self.types) and self.types <= LORRIES)


# Weights from HEAVY on and heights that cars stay below; any other figure or unit makes a clause unknown.
WEIGHT = r"(?:[3-9]|[1-9]\d)(?:,\d+)? ?t"
HEIGHT = r"(?:2,[5-9]\d?|[3-9](?:,\d+)?) ?m"
WHOM = (
    rf"für (?:(?:LKW|Schwer(?:last)?verkehr)(?: mit Anhänger)?(?: über {WEIGHT})?|(?:Kraftf|F)ahrzeuge über {WEIGHT}"
    rf"|Fahrzeuge mit einer Höhe von mehr als {HEIGHT})"
)
SPARING = (
    rf"halbseitig gesperrt|halbseitige Sperrung|(?:Durchfahrt )?gesperrt {WHOM}|Sperrung {WHOM}|Sperrung Parkplätze|Rastplatz [\w-]+, gesperrt"
    # The road is the report's own, not one at its ends.
    rf"|Aufgrund (?:Straßenschäden|der Durchfahrtshöhe von {HEIGHT}) (?:wird|ist) die (?:(?P=road)|Unterführung) {WHOM} (?:dauerhaft )?gesperrt"
)
DATE, TIME = r"\d\d\.\d\d\.\d{4}", r"\d\d:\d\d"
PERIOD = (
    rf"(?:(?:am {DATE} )?von (?:{DATE} )?(?:ca\. )?{TIME} Uhr )?bis (?:voraussichtlich )?(?:{DATE}(?: (?:ca\. )?{TIME} Uhr)?|{TIME} Uhr)"
    rf"|\w\w(?: - \w\w)? zwischen {TIME} Uhr und {TIME} Uhr"
)
HARMLESS = (
    rf"{PERIOD}|(?:Bau|Brücken)arbeiten|(?:Dauerb|B)austelle|Brückenschäden|Unfall mit LKW|Polizei ist benachrichtigt|Blockabfertigung"
    r"|vorübergehende Regelung durch provisorische Ampelanlagen|Fahrbahn auf einen Fahrstreifen verengt|mit Vorsicht passierbar"
    r"|der Umleitungsbeschilderung folgen|bitte folgen Sie der Beschilderung und nicht dem Navigationsgerät"
    rf"|vorübergehende Beschränkung des zulässigen Gesamtgewichts auf {WEIGHT}|PWC \w+ / FR: \w+"
    r"|Ausgenommen von der Lastbeschränkung ist der ÖPNV"
    r"|Land- und Forstwirtschaftliche Fahrzeuge sowie der Linienverkehr sind ausgenommen"
)
# German writes every noun with a capital, so one that says something looks like a name. A place therefore has one of the forms
# places have, and none of its names may hold a word on passing, vehicles, bans, detours, directions or sides.
REFUSED = (
    r"fahr|auto|fußgänger|verbot|erlaub|umweg|umleit|passier|passage|vorrang|gebot|kein|nicht|ausweich|umgehung|ersatz|neben|bypass|durchlass"
    r"|unterführung|geschlossen|\b(?:nur|alle|niemand|zu|dicht|tagsüber|die|der|das)\b"
    rf"|{bavaria_works.LIMIT.pattern}|{saxony_works.LIMITED.pattern}"
)
# Mitte and Rechteck are districts.
NAME = rf"(?:Mitte\b|Rechteck\b|(?!\w*?(?i:{REFUSED}))[A-ZÄÖÜ][a-zäöüß]+)"
NUMBER = r"[ABLK]\d+"
TOWN = rf"(?:Bad )?{NAME}(?:-{NAME})*(?: (?:am|im) {NAME}| \({NAME}\))?"
REGION = rf"(?:(?:Kreis|{NAME}kreis) )?{TOWN}"
STREET = (
    rf"(?:Im {NAME}|In der {NAME} {NAME}|(?:{NAME} )?(?:{NAME}-)*(?!\w*?(?i:{REFUSED}))"
    r"(?:[A-ZÄÖÜ][a-zäöüß]*)?(?:[Ss]traße|[Ss]tr\.|[Bb]rücken?|[Ww]eg|[Rr]ing|[Dd]eich|[Dd]rift|[Gg]arten))"
)
END = rf"(?:{NUMBER}(?:, (?:{TOWN}/)?{STREET})?|Abzweig nach {TOWN}|(?:An der |Am |Im )?{NAME}(?:[ -]{NAME})*(?: im {NAME})?)"
BETWEEN = rf"(?:,? zwischen {END} und {END})?"
PLACE = (
    rf"(?:(?:{REGION}, )?(?P<road>{NUMBER})(?: {STREET}| Brücke über den {NAME} {NAME})?{BETWEEN}"
    rf"|(?:{NUMBER} )?{REGION}(?: - {TOWN})?(?:, {STREET}(?: bis {STREET})?(?:, {TOWN} - {TOWN})?)?{BETWEEN}"
    rf"|A\d+ (?:Abzweig )?{TOWN}(?:, {STREET})? Richtung {TOWN}(?:, Dreieck {TOWN} Überleitung zur A\d+ Richtung {TOWN})?)"
)
ENTRY = rf"(?:Ein|Durch)fahrt {STREET}(?:/{STREET})?(?: zum Gewerbegebiet {NAME} {NAME})? {WHOM} gesperrt"
FORMS = {
    limited: re.compile(
        rf"(?:{ENTRY}|{PLACE}(?: Baustelle, (?:Richtungsfahrbahn )?gesperrt, (?:{PERIOD}) |, (?:in beiden Richtungen )?)"
        rf"(?:(?:{HARMLESS}), )*(?:{sparing})(?:[.,;]+ (?:{HARMLESS}))*)\.?"
    )
    for limited, sparing in ((False, SPARING), (True, f"{SPARING}|gesperrt"))
}


def leaves_open(text: str, limited: bool) -> bool:
    """Whether the text says of its road that cars get through and nothing that is not known; limited tells that the fields already
    close the road to other vehicles only."""
    return FORMS[limited].fullmatch(re.sub(r"\b([ABLK]) (?=\d)", r"\1", " ".join(text.split()))) is not None
