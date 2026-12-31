"""Whether a report of VIZ.NRW or of a city that is published as a closed road says that cars still get through, for traffic.py.
The publications have only one mark for a road closed altogether, on one side or for lorries. Their reports close roads people rely
on, so a report stays a closure unless a known clause spares the cars and all else in the text is known to change nothing about
that. The patterns are read off the deliveries of 30. and 31.12.2026 with about 1,000 different texts."""

import re
from typing import NamedTuple

import bavaria_works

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
# A road named right before the limit must be the report's own, not one at its ends.
SPARING = (
    rf"halbseitig gesperrt|halbseitige Sperrung|(?:Durchfahrt )?gesperrt {WHOM}|(?<!\d ){WHOM} gesperrt|Sperrung {WHOM}|Sperrung Parkplätze"
    rf"|(?<=, )Rastplatz [\w-]+, gesperrt"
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
FORMS = {
    limited: re.compile(
        rf"(?P<place>(?:(?:[^,]+, )?(?P<road>[ABLK]\d+) zwischen )?.+?)(?: Baustelle, (?:Richtungsfahrbahn )?gesperrt, (?:{PERIOD}))?"
        rf",? (?:in beiden Richtungen )?(?:(?:{HARMLESS}), )*(?:{sparing})(?:[.,;]+ (?:{HARMLESS}))*\.?"
    )
    for limited, sparing in ((False, SPARING), (True, f"{SPARING}|gesperrt"))
}
# What stands in places beside the names and the words that link them.
BESIDE = re.compile(r"\b(?:zum|den)\b")
# These would pass for a name or a link, but make a statement of their own or speak of another road.
DENIED = re.compile(r"\b(?:kein|nur|nicht|ist\b)|umleit", re.I)


def leaves_open(text: str, limited: bool) -> bool:
    """Whether the text says of its road that cars get through and nothing that is not known; limited tells that the fields already
    close the road to other vehicles only."""
    text = re.sub(r"\b([ABLK]) (?=\d)", r"\1", " ".join(text.split()))
    found = FORMS[limited].fullmatch(text)
    return found is not None and not DENIED.search(found["place"]) and bavaria_works.only_names(BESIDE.sub(" ", found["place"]), True)
