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
KINDS = "constructionWork|roadWideningWork|resurfacingWork|repairWork|installationWork|other"
FINISHED = "implemented"
# Every element a closed road's records and the situation as a whole may consist of, by its path, with the values that leave the
# closure whole. The texts of comments and the place's name are looked at by themselves. "requested" and "approved" count: the
# publisher does not keep this field up (L131 in Bützow, closed since May by the town's own word, is still requested; works of
# March 2027 are being implemented).
ANY, NUMBER = ".+", r"-?\d+(?:\.\d+)?"
COMMENT, ROAD = "/generalPublicComment", "/groupOfLocations/linearWithinLinearElement"
SPEED = "/operatorActionExtension/operatorActionExtended/mainSpeedLimit"
PLACE_NAME = f"{ROAD}/linearElement/roadName/values/value"
START, END = (f"/validity/validityTimeSpecification/overall{name}Time" for name in ("Start", "End"))
WORK_TYPES = {"/constructionWorkType", "/roadMaintenanceType"}
VALUES = {
    "/situationRecordCreationTime": ANY,
    "/situationRecordVersionTime": ANY,
    "/probabilityOfOccurrence": "certain",
    "/severity": "unknown",
    "/validity/validityStatus": "definedByValidityTimeSpec",
    START: ANY,
    END: ANY,
    **{
        f"/validity/validityTimeSpecification/{period}/{name}OfPeriod": ANY
        for period in ("validPeriod", "exceptionPeriod")
        for name in ("start", "end")
    },
    "/impact/impactExtension/impactExtended/laneStatusCoded": "",
    f"{COMMENT}/comment/values/value": ".*",
    f"{COMMENT}/commentExtension/commentExtended/commentType2": ANY,
    f"{ROAD}/linearElement/roadNumber": ANY,
    PLACE_NAME: ANY,
    **{
        f"{ROAD}/{end}/{path}": value
        for end in ("fromPoint", "toPoint")
        for path, value in (
            ("distanceAlong", NUMBER),
            *(
                (f"{referent}/{name}", value)
                for referent in ("fromReferent", "towardsReferent")
                for name, value in (
                    ("referentIdentifier", ANY),
                    ("referentType", "referenceMarker"),
                    ("pointCoordinates/latitude", NUMBER),
                    ("pointCoordinates/longitude", NUMBER),
                )
            ),
        )
    },
    "/groupOfLocations/linearExtension/linearExtended/gmlLineString/srsName": "ETRS89 EPSG 5650",
    "/groupOfLocations/linearExtension/linearExtended/gmlLineString/posList": f"{NUMBER}(?:\\s+{NUMBER})+",
    "/actionPlanIdentifier": ANY,
    "/operatorActionStatus": "beingImplemented|approved|requested",
    SPEED: r"0\.0",
    **dict.fromkeys(WORK_TYPES, KINDS),
}
PARTS = {"/".join(path.split("/")[:end]) for path in VALUES for end in range(2, path.count("/") + 2)}
# What a record may hold several of; the texts and times in them are looked at by themselves.
REPEATED = {COMMENT, "/validity/validityTimeSpecification/validPeriod", "/validity/validityTimeSpecification/exceptionPeriod"}
# The place has Saxony's form for one, or is one of these two.
WHERE = re.compile(rf"vor dem Rostocker Tor|{saxony_works.NAME} Bahnübergang")
# What stands in detours beside the names.
AROUND = re.compile(r"\bparallel verlaufende\b")
DISTRICT_ROAD = re.compile(r"\bKreisstraße (?=\d)")
# The ellipsoid GRS 80 and UTM's scale.
AXIS, FLATTENING, SCALE = 6378137.0, 1 / 298.257222101, 0.9996
# The state with some room, in degrees.
WEST, SOUTH, EAST, NORTH = AREA = (10.5, 53.0, 14.5, 54.8)
# Between two points of a line lie at most 1.1 km in the deliveries; one that leaps further, in metres, is no line of a road.
LEAP = 3000


class Site(NamedTuple):
    """What the records of a situation say of it."""

    records: tuple[dict[str, str], ...]  # the values of each record by their path; a second value has a path nobody knows
    overall: dict[str, str]  # the same of the situation as a whole
    comments: tuple[tuple[tuple[str | None, str | None], ...], ...]  # of each of them, with their type
    uniform: bool  # whether all of them hold at the same times, which can be read
    written: float  # when it was last written, in epoch seconds

    def closes(self, now: float) -> bool:
        """Whether the road is surely closed: no element of a record and no part of a text says anything else. A road wrongly taken as
        closed is worse than a closure given as a notice."""
        said = (*self.records, self.overall)
        return (
            all(harmless(path, value) for values in said for path, value in values.items())
            and all(START in values and END in values and WORK_TYPES & values.keys() for values in said)
            and all(SPEED in values for values in self.records)
            and len({place_of(values) for values in said}) == 1
            and self.uniform
            and now - self.written <= bavaria_works.FORGOTTEN
            and all(len({sort for sort, _ in comments}) == len(comments) for comments in self.comments)
            and all("roadworksType" in dict(comments) for comments in self.comments)
            and all(RESTRICTION in dict(comments) for comments in self.comments[: len(self.records)])
            and all(known(sort, value) for comments in self.comments for sort, value in comments)
        )


def harmless(path: str, value: str) -> bool:
    return path in VALUES and re.fullmatch(VALUES[path], value, re.DOTALL) is not None and (path != PLACE_NAME or known_place(value))


def place_of(values: dict[str, str]) -> frozenset[tuple[str, str]]:
    """All that a record says of where it lies."""
    return frozenset((path, value) for path, value in values.items() if path.startswith("/groupOfLocations"))


def known(sort: str | None, value: str | None) -> bool:
    """Whether the comment leaves a closure whole."""
    said = saxony_works.joined(value)
    if sort == RESTRICTION:
        return said == CLOSED
    if sort == "roadworksType":
        return said in WORKS
    if sort == "routeRecommendation":
        return said != "" and bavaria_works.FOR_WHOM.match(said) is None and only_names(said)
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
