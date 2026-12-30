"""What NRW's publication of the works off its motorways says about a site, for traffic.py: whether it closes the road, whether it
concerns cars at all, and its text. The publication marks a road closed on one side like one closed altogether, so the text and the
lanes left decide. The patterns are read off its delivery of 30.12.2026."""

import math
import re
from datetime import UTC, datetime
from typing import NamedTuple

# What says that a road is closed altogether ("vsp." is Vollsperrung), and what says that this is not so everywhere, always or
# for everyone.
FULL = re.compile(r"vollsperr|\bvsp\b|(voll|komplett|ganz)(ständig)? gesperrt|sperrung der durchfahrt", re.I)
PARTLY = re.compile(
    r"halbseit|\beinseitig|teilsperr|teilweise|\bteil\b|einbahn|einengung|einspurig|einstreifig|\bfahrstreifen|\bfahrspur"
    r"|wechselseitig|abschnittsweise|nacheinander|wanderbaustelle|\d ?m[- ]abschnitt|sperrung (der )?(ein|aus|zu)fahrt"
    r"|tagsüber|nachts|zeitweise|kurzzeitig|parkplatz|parkstreifen"
    r"|(keine|ohne|aufhebung der) vollsperr|aufgehoben|vollsperrung (des |der )?(geh|rad|fuß)",
    re.I,
)
WEIGHT = re.compile(r"\blkw|\d ?(t|to|tonnen)\b|ablastung", re.I)
# Works that name something beside the carriageway, or a way into the road, close it only if the text says so.
BESIDE = re.compile(r"halteverbot|umleitung|absperrung|vorarbeiten|rodung|radweg|gehweg|bankett|(ein|aus|zu|auf|ab)fahrt", re.I)
# Neither works on the road nor of use to a car.
IDLE = re.compile(r"in planun?g|winterpause", re.I)
# A closure of only one direction, whatever the records beside it say.
ONE_WAY = re.compile(r"fahrtrichtung|richtungsfahrbahn|\bröhre", re.I)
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
    shut: bool  # whether a direction is given as closed
    start: float
    end: float
    written: float  # when the report was last written; these three in epoch seconds

    @property
    def said(self) -> str:
        """What is said of the whole measure holds for a site only when it is the only one, or says nothing itself."""
        return ", ".join(filter(None, (self.own, self.whole if self.own is None or self.only else None)))

    def for_cars(self) -> bool:
        """Whether there are works now that a car may meet, not only a limit for lorries while the lanes stay open."""
        lorries = WEIGHT.search(self.said) and not FULL.search(self.said) and not re.search("[xw]", self.lanes)
        return not lorries and not IDLE.search(self.said)

    def closes(self, now: float) -> bool:
        """Whether the site surely closes the road: the text says so, or no lane is left and a direction is given as closed, and
        nothing speaks against it. A road wrongly taken as closed is worse than a closure given as a notice."""
        said, gone = self.said, self.layout == "0 + 0"
        if PARTLY.search(said) or WEIGHT.search(said) or re.search("[uow]", self.lanes) or (LANES_LEFT.match(self.layout) and not gone):
            return False
        placeholder = self.end - self.written > PLACEHOLDER
        if FULL.search(said):
            return not placeholder or now - self.written <= PLACEHOLDER
        return gone and self.shut and not BESIDE.search(self.own or said) and not placeholder and not whole_year(self.start, self.end)

    def text(self, closed: bool) -> str | None:
        """Its own name, and when that is short also the name of the whole measure and the kind of works, unless one is part of
        another. Of a closed road it is the name that says so."""
        own, whole, sort = self.own, self.whole, self.sort
        if own and whole and closed and len(own) >= NAMED and FULL.search(whole) and not FULL.search(own):
            return whole
        parts: list[str] = []
        for part in (own, whole, sort if sort and len(sort) <= SORT and sort != "Sonstiges" else None):
            said = ", ".join(parts)
            if part is None or not re.search("[^\\W\\d]", part) or part.lower() in said.lower():
                continue
            if len(said) < NAMED:
                parts = [*(earlier for earlier in parts if earlier.lower() not in part.lower()), part]
        return ", ".join(parts) or None


def whole_year(start: float, end: float) -> bool:
    """Whether it lasts from New Year to New Year's Eve, as measures do that are only planned for some time in that year."""
    if math.inf in (-start, end):
        return False
    # In winter the clocks are an hour ahead of UTC.
    first, last = (datetime.fromtimestamp(value + 3600, UTC) for value in (start, end - 1))
    return (first.month, first.day) == (1, 1) and (last.month, last.day) == (12, 31)
