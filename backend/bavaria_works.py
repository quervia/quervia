"""What Bavaria's publication of roadworks says about a report, for traffic.py: whether it closes the road, and its text. The
publication marks a closure by a field of its own, and every text follows one form that repeats the fields: the place, what holds
there, the period, a detour and remarks. So the fields decide, and the text only takes a closure back: each of its parts must be
of the known form as a whole. The patterns are read off the delivery of 30.12.2026 with 3,461 reports."""

import math
import re
from datetime import datetime
from typing import NamedTuple
from zoneinfo import ZoneInfo

BERLIN = ZoneInfo("Europe/Berlin")
# All that a record may consist of while the road is closed; any other field may limit the closure.
FIELDS = re.compile(
    "situationRecordCreationTime|situationRecordVersionTime|probabilityOfOccurrence|validity|"
    "generalPublicComment|groupOfLocations|complianceOption|roadOrCarriagewayOrLaneManagementType|"
    "roadMaintenanceType|constructionWorkType|subjects|publicEventType|"
    "authorityOperationType|authorityOperationExtension|obstructionType|reroutingManagementType|"
    "reroutingItineraryDescription|alternativeRoute|supplementaryPositionalDescription|"
    "affectedCarriagewayAndLanes|carriageway"
)
# What is closed, by the carriageway its field names.
CLOSED = {
    None: "(?:Richtungsfahrbahn |in beiden Richtungen |Bahnübergang )?gesperrt",
    "mainCarriageway": "(?:Richtungsfahrbahn )?gesperrt",
    "entrySlipRoad": "Einfahrt gesperrt",
    "exitSlipRoad": "Ausfahrt gesperrt",
    "connectingCarriageway": "Verbindungsfahrbahn gesperrt",
}
REASON = (
    "Fahrbahnerneuerung|Baustelle|Brückenarbeiten|Brückenabriss|Tunnelwartungsarbeiten|Kraneinsatz|Baumfällarbeiten|Markt"
    "|Karnevalsumzug|Veranstaltung|Treibjagd|(?:Radweg|Bahnübergang) gesperrt"
)
MOMENT = r"\d\d\.\d\d\.\d{4} \d\d:\d\d"
REMARK = (
    r"(?:Eine|Die) Umleitung ist (?:ausgeschildert|eingerichtet)\."
    r"|Bitte (?:folgen Sie der ausgeschilderten Umleitung|benutzen Sie die ausgeschilderte Umleitung"
    r"|benutzen Sie die benachbarten Anschlussstellen)\."
    r"|Es (?:folgen ggf\. weitere Bauphasen|wird ggf\. weitere Bauphasen geben)\."
    r"|Bitte informieren Sie sich auf unserem Baustellenkalender\."
)
FORMS = {
    carriageway: re.compile(
        rf"(?P<place>.+?) {closed}(?:, (?:{REASON}))*, (?:(?:von (?P<start>{MOMENT}) Uhr )?bis (?P<end>{MOMENT}) Uhr"
        rf"|am (?P<day>\d\d\.\d\d\.\d{{4}}) von (?P<since>\d\d:\d\d) Uhr bis (?P<until>\d\d:\d\d) Uhr)"
        rf"(?:, empfohlene Umleitung: (?P<detour>.+?))?(?: (?:{REMARK}))*"
    )
    for carriageway, closed in CLOSED.items()
}
REMARKS = re.compile(rf"(?:{REMARK}| )*")
# Places and detours are full of names, which cannot be listed. German writes only names and nouns with a capital, so the words
# that link them are known one by one, numbers only as part of a road's, and nouns that may limit a closure are not allowed.
ROAD_NUMBER = r"(?<!\w)(?:[A-ZÄÖÜ]{1,3}|St) ?\d+(?!\w|[.,:]\d)"
LINKS = re.compile(
    "a|ab|abgedeckt|am|an|aus|ausgeschildert|b|bei|beide|bis|d|das|der|die|durch|i|im|in|ist|kommend|nach|ob|sowie|über|umgekehrt|"
    "und|von|vor|vorm|weiträumig|zu|zur|zwischen"
)
SIGNS = re.compile(r"[\w ,:./()–-]*")
LIMIT = re.compile(
    r"(?<!kreis)verkehr|sperr|\bfrei(?:gabe|gegeben)?\b|anlieg|anwohn|\bbuss?e?\b|\b[lp]kws?\b|\bkfz|fahrzeug"
    r"|rad(?:weg|fahr|ler)|fahrrad|rädern?\b|moped|mofa|(?:schul|linien|reise)bus|gehweg|fuß|spur|streifen|ampel|parkplatz|parkplätz|parkhaus|parkbucht|rastplatz|rastanlage|rasthof"
    r"|(?:ein|aus|auf|ab|zu)fahrt|einbahn|\bhalb|seitig|gegenrichtung|richtungsfahrbahn|seitenstr|betrieb|regelung|überleitung|behelf|provisor|schwerlast|tonnen|\buhr\b"
    r"|\boffen\b|geöffnet|nacht|\btags?\b|woche|ferien|durchgang|zeit(?:en|weise|weilig)?\b",
    re.I,
)
# A second sentence or a word all in capitals says more than names do. A full stop also ends some short forms.
SENTENCE = re.compile(r"(?<!\b[a-z])(?<![Ss]tr)(?<!Abzw)(?<!i\.Bay)(?<!i\.d\.OPf)\. *\w")
CAPITALS = re.compile(r"\b(?!(?:AS|BAB|FC|GVS|KV|KVP|AN)\b)[A-ZÄÖÜ]{2,}\b")
# Which way a detour is meant for may also be the only way that is closed.
WAY = re.compile(r"richtung|wärts", re.I)
# A detour that begins with a noun and goes on "über" may name for whom it is ("Fahrräder über die L 11") as well as a place.
FOR_WHOM = re.compile(r"(?!Ab\b)[A-ZÄÖÜ].*\büber\b")
# The slip road a closure of one is placed at.
SLIP_PLACE = re.compile(r"\b(?:Einfahrt|Ausfahrt|Überleitung)\b")
LORRIES = re.compile(r"LKW|Schwer(?:verkehr|last)")
# A closure nobody has touched for this many seconds may have been forgotten.
FORGOTTEN = 2 * 365 * 24 * 3600


class Site(NamedTuple):
    """What the records of a situation say of a road given as closed."""

    texts: frozenset[tuple[str | None, str | None]]  # the comments with their type
    fields: frozenset[str]
    managements: frozenset[str | None]
    uniform: bool  # whether all of them hold at the same times
    certain: bool  # whether each record is certain and what it demands mandatory
    carriageway: str | None
    start: float
    end: float
    written: float  # these three in epoch seconds

    def closes(self, now: float) -> bool:
        """Whether the road is surely closed: no field and no part of a text says anything else. A road wrongly taken as closed is
        worse than a closure given as a notice."""
        if (
            self.managements != {"roadClosed"}
            or not self.uniform
            or not self.certain
            or not all(map(FIELDS.fullmatch, self.fields))
            or now - self.written > FORGOTTEN
        ):
            return False
        return any(sort == "description" for sort, _ in self.texts) and all(self.known(sort, value) for sort, value in self.texts)

    def known(self, sort: str | None, value: str | None) -> bool:
        """Whether nothing in the text may limit the closure."""
        text = " ".join((value or "").split())
        slip = self.carriageway not in (None, "mainCarriageway")
        if sort == "other":
            return REMARKS.fullmatch(text) is not None
        if sort == "locationDescriptor":
            return only_names(text, slip)
        found = FORMS[self.carriageway].fullmatch(text) if sort == "description" and self.carriageway in FORMS else None
        if not found or not only_names(found["place"], slip):
            return False
        if found["detour"] and (WAY.search(found["detour"]) or FOR_WHOM.match(found["detour"]) or not only_names(found["detour"], True)):
            return False
        day = found["day"]
        start, end = (f"{day} {found['since']}", f"{day} {found['until']}") if day else (found["start"], found["end"])
        return (start is None or same_time(start, self.start)) and same_time(end, self.end)


def only_names(text: str, slip: bool) -> bool:
    """Whether the text only names places and roads; slip allows the name of a slip road."""
    rest = re.sub(ROAD_NUMBER, " ", SLIP_PLACE.sub(" ", text) if slip else text)
    words: list[str] = re.findall(r"[^\W\d_]+", rest)
    return (
        SIGNS.fullmatch(rest) is not None
        and not re.search(r"\d", rest)
        and all(word[0].isupper() or LINKS.fullmatch(word) for word in words)
        and not any(more.search(rest) for more in (LIMIT, SENTENCE, CAPITALS))
    )


def same_time(told: str, given: float) -> bool:
    """Whether the German local time told is the time given to the minute."""
    return math.isfinite(given) and datetime.fromtimestamp(given, BERLIN).strftime("%d.%m.%Y %H:%M") == told


def for_lorries(text: str) -> bool:
    """Whether what is closed is closed to lorries only."""
    return LORRIES.search(text) is not None


def road(text: str, descriptor: str, motorway: str | None) -> str | None:
    """The number of the road the text begins with. A district road may be called "A1" too, so a motorway is named only when the
    location table, whose road is given, says the same and the descriptor does not name a district."""
    found = re.match(r"(?:Kreis [^,]+, )?(?P<road>(?:[A-ZÄÖÜ]{1,3}|St) ?\d+)\b", text)
    number = found["road"].replace(" ", "") if found else None
    if number and re.match(r"A\d", number) and (number != motorway or text.startswith("Kreis ") or descriptor.startswith("Kreis ")):
        return None
    return number


def named(text: str, descriptor: str) -> str:
    """The text, with the district in front of a road that would else read like a motorway."""
    found = re.match(r"Kreis [^,]+, (?=A ?\d)", descriptor)
    return found[0] + text if found and re.match(r"A ?\d", text) else text
