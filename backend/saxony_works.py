"""What Saxony's publication of roadworks says about a report, for traffic.py: whether it closes the road, and its text. A plan
marks what is meant to be closed altogether, yet such a report may only be about site equipment, one direction or a stage that is
over. That stands in short free texts, so a closure needs every one of them to be known as a whole. The patterns are read off the
delivery of 30.12.2026 with 219 reports."""

import re
from typing import NamedTuple

import bavaria_works

# The plans by their first letters: closed altogether, a limit for lorries, works beside the road.
CLOSED, LORRIES, BESIDE = "SP", "VF2", "AA"
# All that a closed road's records may consist of; any other field may limit the closure.
FIELDS = re.compile(
    "situationRecordCreationTime|situationRecordVersionTime|probabilityOfOccurrence|validity|cause|urlLink|groupOfLocations|"
    "generalPublicComment|actionPlanIdentifier|operatorActionStatus|mobility|complianceOption|roadOrCarriagewayOrLaneManagementType|"
    "constructionWorkType|impact|residualRoadWidth|supplementaryPositionalDescription|affectedCarriagewayAndLanes|carriageway|"
    "lengthAffected"
)
# Works on the road itself, on the pipes in it or on what carries it. Works on a building or a site beside it leave it doubtful
# whether the road is closed, and works in several stages which part of it is.
PIPES = "(?:Kanal|Trinkwasser|Abwasser|Mischwasser|Gas|Strom|TWL?|RWL)"
OVER = r"(?:über (?:die|den)|ü\.d\.) [A-ZÄÖÜ]\w+(?: Bach)?"
OBJECT = rf"(?:{PIPES}(?:-?[Vv]ersorgungs)?(?:-?[Ll]eitung|kanal)?|Breitband|Durchlass|Brücke(?: {OVER})?)"
WORKS = re.compile(
    r"(?<![\w-])(?:"
    r"[Gg]rundhafter (?:Aus|Straßen)bau(?: der [BSK] ?\d+| Ortsdurchfahrt)?|Ausbau [BSK] ?\d+|(?:Tief- und )?Straßenbau(?:arbeiten)?|(?:Kanal|Gleis|Trinkwasserleitungs)bau(?:arbeiten)?"
    r"|Hangsicherung|(?:Leitungs|Stützwand)erneuerung|(?:Decken|Straßen|Fahrbahn|Brücken)sanierung|Stützwandinstandsetzung|Kanalauswechselung"
    r"|(?:(?:Teile|E)rsatzneubau|Neubau|Abriss|Verlegung|Erneuerung|Sanierung(?:sarbeiten)?|Havarie(?:beseitigung)?)"
    rf"(?= {OBJECT}(?![\w-])| {PIPES} ?-)|{OBJECT}|{PIPES} ?-(?= und)"
    r"|Altbergbau|Fahrbahneinbruch|DN \d+|\d\. ?BA|(?:erster|zweiter|dritter) Bauabschnitt|\(RB\d+-\d+\)|und"
    r")(?![\w-])"
    r"|^Aus Gründen der Verkehrssicherheit ist das Brückenbauwerk für den Fahrzeugverkehr gesperrt\.$"
)
# Said of the place or in a detour beside the names.
PLACE = re.compile(r"\b(?:OT|[Aa]ußerorts|[Ii]nnerorts|Kreisstraße|Staatsstraße)\b")
# What names must not hold here beyond the words that limit any closure (bavaria_works.LIMIT): site equipment, what stands only
# elsewhere, and the dots a text is cut off with after 200 characters.
DOUBT = re.compile(r"kran|einrichtung|stellung|gerüst|lager|lieferung|container|nutzung|verbot|gebäude|grundstück|siehe|\.\.|…", re.I)
DETOUR = re.compile(
    r"(?:Umleitung|eine Umleitung ist) (?:in beiden Richtungen )?über (?P<both>.+?)(?: sowie in die Gegenrichtung ausgewiesen)?"
    r"|(?P<way>.+?)(?: / Gegenrichtung analog)?"
)
# Remarks that leave a closure whole.
REMARKS = ("Vollsperrung", "Umleitung örtlich", "Umleitung ist ausgeschildert", "entfällt")
UNKNOWN = "Grund unbekannt"


class Site(NamedTuple):
    """What the records of a situation say of it."""

    plans: frozenset[str | None]
    causes: frozenset[str | None]
    comments: frozenset[tuple[str | None, str | None]]  # with their type
    managements: frozenset[str | None]
    fields: frozenset[str]
    widths: frozenset[str | None]  # the metres of road left, where given
    carriageways: frozenset[str | None]
    uniform: bool  # whether all of them hold at the same times
    certain: bool  # whether each record is certain and what it demands mandatory
    both: bool  # whether each stretch is drawn in both directions
    written: float  # when it was last written, in epoch seconds

    def for_cars(self) -> bool:
        """Whether a car may meet the works on the road."""
        return not all(plan is not None and plan.startswith((LORRIES, BESIDE)) for plan in self.plans)

    def closes(self, now: float) -> bool:
        """Whether the road is surely closed: no field and no part of a text says anything else. A road closed in one direction is
        not: some are drawn the way that stays open. A road wrongly taken as closed is worse than a closure given as a notice."""
        return (
            all(plan is not None and plan.startswith(CLOSED) for plan in self.plans)
            and self.managements == {"roadClosed"}
            and self.widths <= {"0"}
            and self.carriageways == {"mainCarriageway"}
            and self.uniform
            and self.certain
            and self.both
            and all(map(FIELDS.fullmatch, self.fields))
            and now - self.written <= bavaria_works.FORGOTTEN
            and bool(self.causes)
            and all(map(known_cause, self.causes))
            and all(known_comment(sort, value) for sort, value in self.comments)
        )


def known_cause(value: str | None) -> bool:
    """Whether the cause names works that close a road, and before them only the place."""
    place, semicolon, works = joined(value).rpartition(";")
    return known_works(works.strip()) and (not semicolon or only_names(place))


def known_comment(sort: str | None, value: str | None) -> bool:
    said = joined(value)
    if sort not in (None, "routeRecommendation"):
        return False
    if said in REMARKS or (sort is None and known_works(said)):
        return True
    detour = DETOUR.fullmatch(said)
    if detour is None or (sort is None and detour["both"] is None):
        return False
    way = detour["both"] or detour["way"]
    return bavaria_works.WAY.search(way) is None and only_names(way)


def known_works(value: str) -> bool:
    return WORKS.search(value) is not None and re.fullmatch("[ ,-]*", WORKS.sub("", value)) is not None


def only_names(value: str) -> bool:
    return DOUBT.search(value) is None and bavaria_works.only_names(PLACE.sub(" ", value).replace("OT:", " "), False)


def joined(value: str | None) -> str:
    return " ".join((value or "").split())


def text(road: str | None, cause: str | None, comments: list[tuple[str | None, str | None]], doubtful: bool) -> str | None:
    """The road's number, the cause and the comments; doubtful adds that the publisher calls the road closed."""
    said = [words for sort, value in comments if sort is None and (words := joined(value)) not in joined(cause)]
    ways = [joined(value) for sort, value in comments if sort is not None]
    cause = joined(cause)
    parts = [
        road if road and road not in cause.replace(" ", "") else None,
        None if cause == UNKNOWN and any(said) else cause,
        "als gesperrt gemeldet" if doubtful else None,
        *said,
        *(way if way.startswith("Umleitung") else f"Umleitung: {way}" for way in ways if way),
    ]
    return ", ".join(part for part in parts if part) or None
