"""Whether a report of VIZ.NRW or of a city that is published as a closed road says that cars still get through, for traffic.py.
The publications have only one mark for a road closed altogether, on one side or for lorries. Their reports close roads people rely
on, so a report stays a closure unless its fields or its text clearly say otherwise; a closure of one direction, for residents only
or at unknown hours stays one. The patterns are read off the deliveries of 30. and 31.12.2026 with about 1,000 different texts."""

import re
from typing import NamedTuple

# From this limit on in tonnes, or beyond this height in metres, a car gets through.
HEAVY = 3.0
HIGH = 2.5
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


# Rhineland-Palatinate writes "Baustelle, gesperrt" in each of these reports; what holds is only said behind the period.
MOMENT = r"(?:\d\d\.\d\d\.\d{4} )?\d\d:\d\d"
FORM = re.compile(
    r"(?P<place>.+?) Baustelle, (?:Richtungsfahrbahn )?gesperrt, "
    rf"(?:bis {MOMENT}|(?:am \d\d\.\d\d\.\d{{4}} )?von {MOMENT} Uhr bis {MOMENT}|\w\w(?: - \w\w)? zwischen {MOMENT} Uhr und {MOMENT}) Uhr"
    r"(?P<remark>.*)"
)
# For whom a road is closed when it is open to cars. Nobody else may be named beside them.
WHOM = (
    r"(?:(?:LKW|Lkw|Schwer(?:last)?verkehr)(?: mit Anhänger)?(?: über [\d,]+ ?t\b)?+|(?:Kraftf|F)ahrzeuge über [\d,]+ ?t\b"
    r"|Fahrzeuge mit einer Höhe von mehr als [\d,]+ m\b)"
)
NOBODY_ELSE = r"(?=\s*(?:[.,;(]|$))(?!,? ?(?:(?:und|sowie|oder) )?(?i:pkw|kfz|kraftfahrzeuge|alle\b))"
# What leaves the road open: a limit, one side closed, or only a car park or a rest area closed.
OPEN = re.compile(
    rf"\bgesperrt für {WHOM}{NOBODY_ELSE}"
    rf"|\bfür {WHOM} (?:dauerhaft )?gesperrt\b"
    rf"|\bSperrung(?: [^.;,]+)?,? für {WHOM}{NOBODY_ELSE}"
    r"|(?<!weg )\bhalbseitig gesperrt\b|\bhalbseitige Sperrung\b(?! de[rs]\b)"
    r"|\b(?:Sperrung|Vollsperrung)(?: de[rs])? Parkpl(?:atz|ätze)\b"
    r"|\bA ?\d+ [^,]+, Rastplatz [^,]+, gesperrt\b"
)
# Without another word on a closure these say that only heavy vehicles must not pass.
WEIGHT_LIMIT = re.compile(r"\bVerbot ab [\d,]+ ?t\b|\bTonnagen ?[Bb]egrenzung\b|\bTraglastbegrenzung\b")
SIZE = re.compile(r"(\d+(?:,\d+)?) ?([tm])\b")
HALF_OF = re.compile(r"\bhalbseitige Sperrung de[rs] (?P<road>[A-ZÄÖÜ][\w-]*(?: [A-ZÄÖÜ][\w-]*)*)")
FULL_OF = re.compile(r"\bVollsperrung de[rs] [A-ZÄÖÜ]")
PATH = re.compile(r"\bSperrung des (?:Geh-/Radweges|Gehweges)")
NARROWED = re.compile(r"\bEinengung der Fahrbahn\b")
CLOSED = re.compile("sperr", re.I)
# A road given over to one direction is closed to the other.
ONE_WAY = re.compile("einbahn", re.I)
NUMBER = re.compile(r"\b[ABLK] ?\d+\b")
DETOUR = re.compile("umleitung|umfahr", re.I)


def leaves_open(text: str) -> bool:
    """Whether the text says of its road that cars get through. That counts only when nothing else in the text is closed."""
    text = " ".join(text.split())
    form = FORM.fullmatch(text)
    place, said = (form["place"], form["remark"]) if form else (text, text)
    if half_of_this_road(place, said):
        return True
    if CLOSED.search(PATH.sub(" ", OPEN.sub(" ", said))) or not spares_cars(said):
        return False
    found = list(OPEN.finditer(said))
    if found:
        return not any(elsewhere(place, said, part) for part in found)
    limited = WEIGHT_LIMIT.search(said) and not DETOUR.search(said)
    return bool(limited or (NARROWED.search(said) and not ONE_WAY.search(said)))


def spares_cars(said: str) -> bool:
    """Whether every weight and height in the text is one that cars stay below."""
    return all(float(size.replace(",", ".")) >= (HEAVY if unit == "t" else HIGH) for size, unit in SIZE.findall(said))


def elsewhere(place: str, said: str, part: re.Match[str]) -> bool:
    """Whether the clause of this part is about a detour or names only roads by number that the report is not placed on."""
    clause = re.split("[.,;]+ ", said[: part.start()])[-1] + part.group()
    here, named = ({number.replace(" ", "") for number in NUMBER.findall(words)} for words in (place, clause))
    return DETOUR.search(clause) is not None or (bool(named) and not named & here)


def half_of_this_road(place: str, said: str) -> bool:
    """Whether the text closes one side of the very road it is placed on, and altogether only others that it names."""
    half = HALF_OF.search(said)
    if half is None:
        return False
    road = place.partition(" zwischen ")[0].rpartition(", ")[2]
    rest = said.replace(half.group(), " ")
    return road == half["road"] and road not in rest and not CLOSED.search(FULL_OF.sub(" ", rest))
