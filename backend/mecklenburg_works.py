"""What Mecklenburg-Vorpommern's publication of current roadworks says about a report, for traffic.py: whether it closes the road,
its text, and where its coordinates lie. A closure has no field of its own, only the restriction "Vollsperrung", and no direction:
a closure of one carriageway or one half is called otherwise. The wordings are those of the deliveries of 30. and 31.12.2026 with
39 reports; any other makes a report a notice."""

import math
import re
from typing import NamedTuple

import bavaria_works
import saxony_works

# The kind of comment that says what holds at the site.
RESTRICTION, CLOSED = "additionalRestriction", "Vollsperrung"
# Works on the road itself, on pipes in it, on a bridge that carries it or a railway that crosses it. "Sonstiges" does not say
# what is closed, and works "neben der Fahrbahn" may close only what lies beside.
WORKS = (
    "Erneuerung der Fahrbahn",
    "Erneuerung an der Decke",
    "Fahrbahninstandsetzung",
    "Straßenausbau",
    "Straßenneubau",
    "Leitungsarbeiten",
    "Brückenersatzneubau",
    "Brückeninstandsetzung",
    "Bauarbeiten durch DB-AG",
)
KINDS = ("constructionWork", "roadWideningWork", "resurfacingWork", "repairWork", "installationWork", "other")
# "requested" and "approved" count: the publisher does not keep this field up (L131 in Bützow, closed since May by the town's own
# word, is still requested; works of March 2027 are being implemented).
STATUSES = ("beingImplemented", "approved", "requested")
FINISHED = "implemented"
# All that a closed road's records may consist of; any other field may limit the closure.
FIELDS = re.compile(
    "situationRecordCreationTime|situationRecordVersionTime|probabilityOfOccurrence|severity|validity|generalPublicComment|"
    "groupOfLocations|linearWithinLinearElement|linearExtension|actionPlanIdentifier|operatorActionStatus|operatorActionExtension|"
    "operatorActionExtended|mainSpeedLimit|constructionWorkType|roadMaintenanceType|impact|impactExtension|impactExtended|laneStatusCoded"
)
# The place has Saxony's form for one, or is one of these two.
WHERE = re.compile(rf"vor dem Rostocker Tor|{saxony_works.NAME} Bahnübergang")
# What stands in detours beside the names.
AROUND = re.compile(r"\bparallel verlaufende\b")
DISTRICT_ROAD = re.compile(r"\b(?:Kreisstraße|K NWM) (?=\d)")
# The ellipsoid GRS 80 and UTM's scale.
AXIS, FLATTENING, SCALE = 6378137.0, 1 / 298.257222101, 0.9996
# The state with some room, in degrees.
WEST, SOUTH, EAST, NORTH = AREA = (10.5, 53.0, 14.5, 54.8)


class Site(NamedTuple):
    """What the records of a situation say of it."""

    named: bool  # whether each record says what holds
    speeds: frozenset[str | None]  # the limit of each record, 0 where nobody may drive
    texts: frozenset[tuple[str | None, str | None]]  # the comments with their type
    places: frozenset[str | None]
    kinds: frozenset[str | None]
    statuses: frozenset[str | None]
    lanes: frozenset[str]  # what is told of single lanes
    fields: frozenset[str]
    uniform: bool  # whether all of them hold at the same times, which are plain ones that can be read
    certain: bool
    written: float  # when it was last written, in epoch seconds

    def closes(self, now: float) -> bool:
        """Whether the road is surely closed: no record, no field and no part of a text says anything else. A road wrongly taken as
        closed is worse than a closure given as a notice."""
        return (
            self.named
            and self.speeds == {"0.0"}
            and self.kinds <= set(KINDS)
            and self.statuses <= set(STATUSES)
            and self.lanes <= {""}
            and self.uniform
            and self.certain
            and all(map(FIELDS.fullmatch, self.fields))
            and now - self.written <= bavaria_works.FORGOTTEN
            and all(place is None or known_place(place) for place in self.places)
            and any(sort == "roadworksType" for sort, _ in self.texts)
            and all(known(sort, value) for sort, value in self.texts)
        )


def known(sort: str | None, value: str | None) -> bool:
    """Whether the comment leaves a closure whole."""
    said = saxony_works.joined(value)
    if sort == RESTRICTION:
        return said == CLOSED
    if sort == "roadworksType":
        return said in WORKS
    if sort == "routeRecommendation":
        return said != "" and only_names(said)
    return sort == "trafficInformation" and said in ("", ".")


def known_place(value: str) -> bool:
    return WHERE.fullmatch(value) is not None or (saxony_works.WHERE.fullmatch(value) is not None and only_names(value))


def only_names(value: str) -> bool:
    return saxony_works.only_names(DISTRICT_ROAD.sub("K ", AROUND.sub(" ", value)))


def text(road: str | None, place: str | None, comments: dict[str | None, str | None], closed: bool) -> str:
    """The road's number, the place, what holds there, the works, and what else is told; a closure in doubt is only reported as one."""
    sorts = (RESTRICTION, "roadworksType", "trafficInformation", "routeRecommendation")
    restriction, works, more, way = (saxony_works.joined(comments.get(sort)) for sort in sorts)
    parts = [
        road,
        place,
        "als Vollsperrung gemeldet" if restriction == CLOSED and not closed else restriction,
        works if works != "Sonstiges" else None,
        more if more != "." else None,
        f"Umleitung: {way}" if way else None,
    ]
    return ", ".join(part for part in parts if part) or "Baustelle"


def degrees(east: float, north: float) -> list[float]:
    """[lon, lat] of ETRS89 / UTM zone 33N with the zone in front of the easting (EPSG 5650), by the first terms of Krüger's
    series, which are right to two decimetres in all of the state, though its west lies in zone 32."""
    n = FLATTENING / (2 - FLATTENING)
    radius = AXIS / (1 + n) * (1 + n**2 / 4)
    xi, eta = north / (SCALE * radius), (east - 33_500_000) / (SCALE * radius)
    back = n / 2 - 2 * n**2 / 3
    x = xi - back * math.sin(2 * xi) * math.cosh(2 * eta)
    y = eta - back * math.cos(2 * xi) * math.sinh(2 * eta)
    chi = math.asin(math.sin(x) / math.cosh(y))
    lat = chi + (2 * n - 2 * n**2 / 3) * math.sin(2 * chi) + 7 * n**2 / 3 * math.sin(4 * chi)
    place = [round(15 + math.degrees(math.atan2(math.sinh(y), math.cos(x))), 6), round(math.degrees(lat), 6)]
    if not (WEST <= place[0] <= EAST and SOUTH <= place[1] <= NORTH):
        raise ValueError("not in the state")
    return place
