"""What NRW's publication of the works off its motorways says about a site, for traffic.py: whether it closes the road, whether it
concerns cars at all, and its text. The publication marks a road closed on one side like one closed altogether, so a
closure also needs the text to say so in a known form, or no lane left. The patterns are read off its delivery of 30.12.2026."""

import math
import re
from datetime import UTC, datetime
from typing import NamedTuple

VOLLSPERRUNG = re.compile(r"vollsperr|\bvsp\b", re.I)
# The only forms of it that close a road: at the end of the name, alone or with the road and a reason. A reason is made of nouns and
# the small words between them, since what limits a closure ("bis", "außer", "stadteinwärts") is mostly neither.
ROAD = r"(?:[BLK] ?\d+|(?:[A-ZÄÖÜ][\w-]*(?:er|e) ){0,2}(?:[A-ZÄÖÜ][\w-]*)?(?:[Ss]traße|[Ss]tr\.|[Aa]llee|[Gg]asse|[Ww]eg))"
REASON = r"(?:wg\.|wegen|aufgrund|infolge)(?: (?:[A-ZÄÖÜ][\w-]*(?:(?<=-),)?|von|und|der|des|die|einer|eines|an|neu|verlegen|für die Stadtwerke))+"
WHOLE_ROAD = re.compile(
    rf"(?:^|[,;:.)-] ?|\bunter |\bBA |(?:\b|(?<=-)){ROAD} )(?:Vollsperrung|VOLLSPERRUNG|vsp\.)"
    rf"(?: (?:der |des )?{ROAD})?(?: {REASON})?(?:[ ,-]+(?:BA|Bauabschnitt) \d+)?\.?$"
)
# Anywhere in the text these make it doubtful that all of the road is closed, always, for cars and both ways.
DOUBT = re.compile(
    r"\bnur\b|halb|seit|teil|weise|nacheinander|wander|wechsel|abschnitten|einbahn|engung|engstelle|spur|streifen"
    r"|tags?\b|nacht|\buhr\b|wochenende|mittwoch|kurz|geplant|ankündigung|bedarf|möglich"
    r"|\b(kein|ohne|statt|ende|ab\b|außer|frei\b|bis auf)|aufgehoben|aufhebung|entfällt|entfallen|beendet"
    r"|\b(geh|rad|fuß|park)|radweg|gehweg|bürgersteig|rampe|haltestelle|halteverbot|bankett|umleitung|(ein|aus|zu|auf|ab)fahrt|nebenstraße"
    r"|\blkw|\bbus(se|verkehr)?\b|schwer(last|verkehr|transport)|anlieger|anwohner|fahrzeuge|durchgangsverkehr"
    r"|\b(fahrt|gegen)?richtung|wärts\b|röhre|\bfr\b",
    re.I,
)
# Where only the lanes tell that a road is closed, its name must be there, and nothing of another closure or of works before it.
NAMES_ROAD = re.compile(r"\b[BLK] ?\d+|(straße|str\.|allee|gasse|weg)(?![a-zäöü])", re.I)
OTHERWISE = re.compile(r"sperr|vorarbeiten|rodung", re.I)
# What the road authority adds to the name of a measure: its office or file number.
OFFICE = re.compile(r" +- (SM |RNL |Straßen\. ?NRW|Landesbetrieb|\d\d-\d).*$")
WEIGHT = re.compile(r"\blkw|\d ?(t|to|tonnen)\b|ablastung", re.I)
# Neither works on the road nor of use to a car.
IDLE = re.compile(r"in planun?g|winterpause", re.I)
# A lane layout in numbers ("1n + 0": one narrowed lane this way, none the other), unlike the name of a standard plan ("C I/5").
LANES_LEFT = re.compile(r"\d")
# An end this many seconds after the report was last written is a placeholder (up to ten years, 30.12.2026).
PLACEHOLDER = 2 * 365 * 24 * 3600
# Shorter names ("Vollsperrung", "2. BA") say too little without the name of the whole measure.
NAMED = 30
# Kinds of works longer than this are notes with names and telephone numbers.
SORT = 60


class Site(NamedTuple):
    """One site of a measure, as published."""

    own: str | None  # its name
    whole: str | None  # the name of the whole measure
    only: bool  # whether the measure has no other site
    sort: str | None  # the kind of works
    layout: str  # the lanes left in both directions
    lanes: str  # a letter per lane from side to side: x closed, u and o open one and the other way, w open to both in turns
    shut: bool  # whether a direction is given as closed for all of its time
    disputed: bool  # whether that is given, but only for another time or without a place
    siblings: str  # the names and road numbers of the other sites
    number: str | None  # its road number
    start: float
    end: float
    written: float  # when the report was last written; these three in epoch seconds

    @property
    def names(self) -> list[str]:
        """What is said of it. The name of the whole measure holds for a site only when there is no other."""
        return [name for name in (self.own, OFFICE.sub("", self.whole) if self.whole and self.only else None) if name]

    @property
    def said(self) -> str:
        return ", ".join(self.names)

    def for_cars(self) -> bool:
        """Whether there are works now that a car may meet, not only a limit for lorries while the lanes stay open."""
        lorries = WEIGHT.search(self.said) and not VOLLSPERRUNG.search(self.said) and not re.search("[xw]", self.lanes)
        return not lorries and not IDLE.search(self.said)

    def closes(self, now: float) -> bool:
        """Whether the site surely closes the road: a direction is given as closed or no lane is left, nothing speaks against it, and
        the text calls it closed in a form known to mean the whole road; without such a word both must be so. A road wrongly taken
        as closed is worse than a closure given as a notice."""
        said, layout = self.said, self.layout
        none_left = layout == "0 + 0" or (not LANES_LEFT.match(layout) and re.fullmatch("[x2]+", self.lanes) is not None)
        if re.search("[uow]", self.lanes) or (LANES_LEFT.match(layout) and layout != "0 + 0") or not (self.shut or none_left):
            return False
        if self.disputed or DOUBT.search(said) or WEIGHT.search(said):
            return False
        placeholder = self.end - self.written > PLACEHOLDER
        called_closed = [name for name in self.names if VOLLSPERRUNG.search(name)]
        if called_closed:
            sure = all(len(VOLLSPERRUNG.findall(name)) == 1 and WHOLE_ROAD.search(" ".join(name.split())) for name in called_closed)
            return sure and (not placeholder or now - self.written <= PLACEHOLDER)
        named = NAMES_ROAD.search(said) and not OTHERWISE.search(said)
        return bool(named) and self.shut and layout == "0 + 0" and not placeholder and not whole_year(self.start, self.end)

    def text(self, closed: bool) -> str | None:
        """Its own name, and when that is short also the name of the whole measure and the kind of works, unless one is part of
        another. Of a closed road it is the name that says so."""
        own, sort = self.own, self.sort
        whole = None if self.whole and not self.only and self.elsewhere(self.whole) else self.whole
        if own and whole and closed and self.only and len(own) >= NAMED and VOLLSPERRUNG.search(whole) and not VOLLSPERRUNG.search(own):
            return whole
        parts: list[str] = []
        for part in (own, whole, sort if sort and len(sort) <= SORT and sort != "Sonstiges" else None):
            said = ", ".join(parts)
            if part is None or not re.search("[^\\W\\d]", part) or part.lower() in said.lower():
                continue
            if len(said) < NAMED:
                parts = [*(earlier for earlier in parts if earlier.lower() not in part.lower()), part]
        return ", ".join(parts) or None

    def elsewhere(self, name: str) -> bool:
        """Whether the name tells a road that is another site's: one that names it, or a number that is not this site's."""
        mine, others = roads(f"{self.own or ''} {self.number or ''}"), roads(self.siblings)
        foreign = roads(name) - mine
        return bool(foreign & others) or (self.number is not None and any(NUMBER.fullmatch(road) for road in foreign))


NUMBER = re.compile(r"[ABLK]\d+")
ROADS = re.compile(r"\b[ABLK] ?\d+\b|[\w-]*(?:straße|str\.|allee|gasse|weg)\b", re.I)


def roads(name: str) -> set[str]:
    """The road numbers and street names in it, alike however they are written."""
    return {road.upper().replace(" ", "").replace("STRASSE", "STR.").replace("STRAßE", "STR.") for road in ROADS.findall(name)}


def whole_year(start: float, end: float) -> bool:
    """Whether it lasts from New Year to New Year's Eve, as measures do that are only planned for some time in that year."""
    if math.inf in (-start, end):
        return False
    # In winter the clocks are an hour ahead of UTC.
    first, last = (datetime.fromtimestamp(value + 3600, UTC) for value in (start, end - 1))
    return (first.month, first.day) == (1, 1) and (last.month, last.day) == (12, 31)
