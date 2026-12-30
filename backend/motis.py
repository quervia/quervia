"""MOTIS as the router behind transit.py's port: the only place that knows MOTIS' REST interface.

MotisRouter turns a Query into MOTIS' plan parameters, asks the timetable as planned, as it runs or annotated, falls back to the
point where MOTIS no longer knows a stop the client named, reads MOTIS' error for a time outside the loaded timetable, and turns
its itineraries into connections in the shape the app reads. It also places a chosen station on its nearest train stop, reads
how one trip runs and finds the whole way on foot. Whatever MOTIS answers that cannot be read becomes transit.Unavailable.
"""

import contextlib
import http.client
import itertools
import json
import math
import queue
import re
import socket
import time
import unicodedata
import urllib.parse
from collections.abc import Callable, Iterator, Mapping, Sequence
from dataclasses import dataclass, replace
from datetime import date as date_type
from datetime import datetime, timedelta
from typing import Any, TypeGuard
from zoneinfo import ZoneInfo

from release import JSON, LONG_DISTANCE_TRAIN, Location
from transit import Connection, Cycling, NotPlannable, OutsideSchedule, Place, Plan, Query, TimedOut, Timetable, Unavailable, distance

BERLIN = ZoneInfo("Europe/Berlin")
# The timetable a plan is asked in, as transit.py names it.
REALTIME_MODES = {"planned": "OFF", "running": "REALTIME", "annotated": "REALTIME_ANNOTATION_ONLY"}
# Clamp cos(lat) near the poles so bounding-box longitude spans never divide by zero or explode.
MIN_COS_LAT = 1e-4
UNKNOWN_TRIP: JSON = {"cancelled": False, "departureDelay": None, "arrivalDelay": None}


def finite_non_negative(value: object) -> TypeGuard[int | float]:
    """True for finite int/float >= 0 without overflowing on huge JSON integers."""
    if type(value) is int:
        return 0 <= value <= 10**15
    return type(value) is float and math.isfinite(value) and value >= 0


def valid_coordinate(lat: object, lon: object) -> bool:
    """True for finite WGS84 coordinates, checking range before float conversion so huge ints never overflow."""
    if not (isinstance(lat, int | float) and type(lat) is not bool and isinstance(lon, int | float) and type(lon) is not bool):
        return False
    return -90 <= lat <= 90 and -180 <= lon <= 180 and math.isfinite(lat) and math.isfinite(lon)


def place_coordinate(place: object) -> list[float] | None:
    if not isinstance(place, dict):
        return None
    if not valid_coordinate(place.get("lat"), place.get("lon")):
        return None
    return [float(place["lon"]), float(place["lat"])]


class HttpPool:
    """Bounded keep-alive connection pool for one local HTTP upstream, using only the standard library."""

    def __init__(self, url: str, *, max_idle: int = 8) -> None:
        parts = urllib.parse.urlsplit(url)
        if parts.scheme not in ("http", "https") or not parts.hostname:
            raise ValueError("url")
        self.scheme = parts.scheme
        self.host = parts.hostname
        self.port = parts.port
        self.base_path = parts.path.rstrip("/")
        self._idle: queue.LifoQueue[http.client.HTTPConnection] = queue.LifoQueue(maxsize=max_idle)

    def _connect(self, timeout: float) -> http.client.HTTPConnection:
        if self.scheme == "https":
            return http.client.HTTPSConnection(self.host, self.port, timeout=timeout)
        return http.client.HTTPConnection(self.host, self.port, timeout=timeout)

    def close(self) -> None:
        while True:
            try:
                conn = self._idle.get_nowait()
            except queue.Empty:
                return
            with contextlib.suppress(OSError):
                conn.close()

    @staticmethod
    def _read(sock: socket.socket, response: http.client.HTTPResponse, deadline: float) -> bytes:
        """The whole body by the deadline. The socket's own timeout starts anew with every piece, so one that trickles in never ends."""
        pieces: list[bytes] = []
        while not pieces or pieces[-1]:
            left = deadline - time.monotonic()
            if left <= 0:
                raise TimeoutError("timeout")
            if not response.isclosed():
                sock.settimeout(left)
            pieces.append(response.read1(65536))
        if response.length:
            raise http.client.IncompleteRead(b"".join(pieces), response.length)
        response.close()
        return b"".join(pieces)

    def request(
        self,
        method: str,
        path: str,
        *,
        body: bytes | None = None,
        headers: Mapping[str, str] | None = None,
        timeout: float = 20.0,
        retry_stale: bool | None = None,
    ) -> tuple[int, bytes, dict[str, str]]:
        if timeout <= 0:
            raise TimeoutError("timeout")
        deadline = time.monotonic() + timeout
        target = f"{self.base_path}{path}"
        request_headers = dict(headers) if headers else {}
        can_retry = (method == "GET") if retry_stale is None else retry_stale
        for attempt in range(2):
            conn: http.client.HTTPConnection | None = None
            reused = False
            if attempt == 0:
                with contextlib.suppress(queue.Empty):
                    conn = self._idle.get_nowait()
                    reused = True
            if conn is None:
                conn = self._connect(timeout)
            else:
                conn.timeout = timeout
                if conn.sock is not None:
                    conn.sock.settimeout(timeout)
            try:
                conn.request(method, target, body=body, headers=request_headers)
                sock = conn.sock  # The connection lets go of it when MOTIS closes after the answer, but the body still comes from it.
                response = conn.getresponse()
                data = self._read(sock, response, deadline)
                status = response.status
                response_headers = {key.lower(): value for key, value in response.getheaders()}
                keep = not response.will_close and conn.sock is not None
            except (http.client.RemoteDisconnected, http.client.BadStatusLine, ConnectionResetError, BrokenPipeError):
                conn.close()
                if reused and can_retry:
                    continue
                raise
            except Exception:
                conn.close()
                raise
            if keep:
                try:
                    self._idle.put_nowait(conn)
                except queue.Full:
                    conn.close()
            else:
                conn.close()
            return status, data, response_headers
        raise OSError("connection_reset")


def text(value: object) -> str | None:
    return value.strip() if isinstance(value, str) and value.strip() else None


def decode_polyline(encoded: str, precision: object = 5) -> list[list[float]]:
    """Google's polyline format; MOTIS states its precision per line."""
    if type(precision) is not int or not 1 <= precision <= 7:
        raise ValueError("geometry")
    factor = 10**precision
    coords: list[list[float]] = []
    index, lat, lon = 0, 0, 0
    while index < len(encoded):
        changes: list[int] = []
        for _ in range(2):
            result, shift = 0, 0
            while True:
                if index >= len(encoded) or shift > 30:
                    raise ValueError("geometry")
                byte = ord(encoded[index]) - 63
                index += 1
                if not 0 <= byte <= 63:
                    raise ValueError("geometry")
                result |= (byte & 31) << shift
                shift += 5
                if byte < 32:
                    break
            changes.append(~(result >> 1) if result & 1 else result >> 1)
        lat += changes[0]
        lon += changes[1]
        if not (-90 <= lat / factor <= 90 and -180 <= lon / factor <= 180):
            raise ValueError("geometry")
        coords.append([lon / factor, lat / factor])
    return coords


TURNS = {
    "DEPART": "DEPART",
    "CONTINUE": "CONTINUE",
    "SLIGHTLY_LEFT": "SLIGHT_LEFT",
    "LEFT": "LEFT",
    "HARD_LEFT": "SHARP_LEFT",
    "SLIGHTLY_RIGHT": "SLIGHT_RIGHT",
    "RIGHT": "RIGHT",
    "HARD_RIGHT": "SHARP_RIGHT",
    "UTURN_LEFT": "UTURN",
    "UTURN_RIGHT": "UTURN",
    "CIRCLE_CLOCKWISE": "ROUNDABOUT",
    "CIRCLE_COUNTERCLOCKWISE": "ROUNDABOUT",
}
# MOTIS (releases whose manifest says "transitRouter": "motis"): connections from MOTIS' REST interface.
MOTIS_MODES = {
    "HIGHSPEED_RAIL": "RAIL",
    "LONG_DISTANCE": "RAIL",
    "NIGHT_RAIL": "RAIL",
    "REGIONAL_RAIL": "RAIL",
    "REGIONAL_FAST_RAIL": "RAIL",
    "SUBURBAN": "RAIL",
    "RAIL": "RAIL",
    "SUBWAY": "SUBWAY",
    "METRO": "SUBWAY",
    "TRAM": "TRAM",
    "BUS": "BUS",
    "COACH": "COACH",
    "FERRY": "FERRY",
    "FUNICULAR": "FUNICULAR",
    "AERIAL_LIFT": "GONDOLA",
    "AREAL_LIFT": "GONDOLA",
    "CABLE_CAR": "CABLE_CAR",
    "WALK": "WALK",
    "BIKE": "BICYCLE",
    "RENTAL": "BICYCLE",
}
# Bike & Ride: by bicycle to the first stop instead of on foot. MOTIS knows no bicycle parkings, the bicycle stays at the stop;
# without requireBikeTransport no ride has to carry it. Later stops are reached on foot as before.
# With the bicycle MOTIS also plans the whole way by bicycle; a connection that takes longer is a detour.
# Rental bicycles: on foot or with a rental bicycle to the first stop and from the last one; MOTIS picks it up at a station
# or a free-floating one and leaves it where the system allows. No cargo bicycles, scooters or cars. The whole way by rental bicycle
# is asked as well: without it MOTIS has to ride something and adds a minute by bus behind a rental ride that passes the
# destination; a connection that takes as long as riding the rental bicycle the whole way is left out, and that ride comes along.
# MOTIS searches the streets once per rental system within reach, in both directions, and that search grows with the square of
# the time allowed: with 30 minutes a rental suggestion took 5 to 15 s in Köln, Berlin and München (measured 1.12.2026).
# 20 minutes halve that and kept every suggestion that was quicker than the connections on foot on 11 routes in 9 cities; 15
# minutes lost some (München, Frankfurt). The connections on foot are asked separately and keep their 30 minutes.
MOTIS_RENTAL_ACCESS_SECONDS = 1200
BICYCLE_ACCESS = {
    "park": {"preTransitModes": "BIKE", "directModes": "BIKE"},
    "rental": {
        "preTransitModes": "WALK,RENTAL",
        "postTransitModes": "WALK,RENTAL",
        "preTransitRentalFormFactors": "BICYCLE",
        "postTransitRentalFormFactors": "BICYCLE",
        "maxPreTransitTime": str(MOTIS_RENTAL_ACCESS_SECONDS),
        "maxPostTransitTime": str(MOTIS_RENTAL_ACCESS_SECONDS),
    },
}
# The whole way by rental bicycle, in a plan of its own beside both sides (see transit.by_rental), within MOTIS' 30 minutes.
RENTAL_DIRECT = {
    "directModes": "RENTAL",
    "directRentalFormFactors": "BICYCLE",
    "maxDirectTime": "1800",
    "preTransitModes": "WALK",
    "postTransitModes": "WALK",
}
# Regional transit only: every transit mode MOTIS 2.11 knows but the long-distance trains (HIGHSPEED_RAIL, LONG_DISTANCE,
# NIGHT_RAIL), coaches and planes; RAIL and TRANSIT would take those in again.
REGIONAL_MODES = "TRAM,SUBWAY,METRO,FERRY,BUS,REGIONAL_FAST_RAIL,REGIONAL_RAIL,SUBURBAN,FUNICULAR,AERIAL_LIFT,AREAL_LIFT,CABLE_CAR,OTHER"
# MOTIS is asked for more than three and the slower ones are left out, so the three shown are worth taking.
MOTIS_ITINERARIES = 6
# Walks to the first and from the last stop up to 30 minutes; MOTIS' own 15 minutes missed the S6 at Leverkusen.
MOTIS_ACCESS_SECONDS = 1800
# Unnamed walking steps shorter than this are no manoeuvre of their own.
MOTIS_JOG_METERS = 15
# The whole way on foot: MOTIS searches at most this long, and cuts a longer wish to it.
WALK_LIMIT_SECONDS = 21_600
# At MOTIS' 1.2 m/s no walk gets further than this in that time, so points further apart as the crow flies are not asked for.
WALK_LIMIT_METERS = 26_000
# MOTIS answers a walk over its limit like one that does not exist: with nothing. At this speed (m/s) the same time reaches 65 km,
# enough for any likely detour within WALK_LIMIT_METERS; a longer one counts as no route. MOTIS 2.11.4 ignores 10 m/s and more.
WALK_PROBE_SPEED = "3"
# Shared by all questions to MOTIS about one walk, well below the 25 s the app waits.
WALK_BUDGET_SECONDS = 10.0
# A walk that starts and ends this close to the chosen points needs no second look: it is the way beside them, a building's width off.
WALK_BESIDE_METERS = 50
# MOTIS looks for ways this far around a point, and only further when there is none. A walk that starts or ends further away is none
# from there: at Berlin's airport it led 0 m along a path 800 m away.
WALK_APART_METERS = 250
# How far to step aside from a point no way leads away from, nearest first; see MotisRouter.footing.
WALK_ASIDE_METERS = (5, 10, 20)
# Whether a way leads away from a point: to any place this far around it, on foot within this time (s), from ways within this distance
# unless there is none. Takes MOTIS about 7 ms.
WALK_AWAY_METERS = 150
WALK_AWAY_SECONDS = 900
WALK_AWAY_MATCH_METERS = 25
# How far MOTIS' steps, in whole metres, may be from joining up into the whole way. On 424 recorded legs they do so exactly.
WALK_GAP_METERS = 0.5
# Flights of stairs with at most this much level way between them, all of it straight on, are one: a landing is no way of its own.
WALK_LANDING_METERS = 30
# A bend on foot is measured between the directions over this much way on either side; single segments of a pavement jitter.
WALK_BEND_METERS = 15
# From this bend (degrees) a turn onto a way without a name is announced; below it the way itself winds.
WALK_UNNAMED_BEND = 45
# ... and from this one a turn along the same street.
WALK_SAME_STREET_BEND = 60
# A name the way carries for less than this while going straight on is a street passed or crossed, not one to follow.
WALK_NAME_METERS = 50
# Two bends that together turn this far round stay two turns; as one they would read as turning round.
WALK_ROUND_BEND = 135
# Places closer than this are one to somebody walking: a turn may be told at either, and at the start and the destination, which
# lie beside the way, this much way to them is no turn.
WALK_SPOT_METERS = 5
# MOTIS' answer to a time outside the loaded timetable, e.g. "... outside of loaded timetable window [2026-11-25 00:00, 2027-01-05 00:00[".
MOTIS_WINDOW = re.compile(r"outside of loaded timetable window \[(\d{4}-\d{2}-\d{2}) [\d:]+, (\d{4}-\d{2}-\d{2}) ([\d:]+)\[")


def https_link(value: object) -> str | None:
    link = text(value)
    if not link or len(link) > 500:
        return None
    parts = urllib.parse.urlsplit(link)
    return link if parts.scheme == "https" and parts.hostname and not parts.username and not parts.password else None


def motis_rental(value: Any) -> JSON | None:
    """What the app shows of a rental bicycle: the system, where to pick it up and leave it (None where it stands free), and a
    web link to it. Links come from the operator's feed, so only plain https ones are passed on."""
    value = value if isinstance(value, dict) else {}
    return {
        "system": text(value.get("systemName")) or text(value.get("systemId")),
        "pickUp": text(value.get("fromStationName")),
        "dropOff": text(value.get("toStationName")),
        "electric": value.get("propulsionType") in ("ELECTRIC_ASSIST", "ELECTRIC"),
        "returnTo": {"ANY_STATION": "station", "ROUNDTRIP_STATION": "same_station"}.get(value.get("returnConstraint")),
        "link": https_link(value.get("rentalUriWeb")) or https_link(value.get("url")),
    }


def instant(value: object) -> int:
    """MOTIS times are ISO 8601 with offset or Z; the app gets epoch milliseconds."""
    if not isinstance(value, str):
        raise RuntimeError("upstream")
    try:
        moment = datetime.fromisoformat(value)
    except ValueError:
        raise RuntimeError("upstream") from None
    if moment.tzinfo is None:
        raise RuntimeError("upstream")
    return int(moment.timestamp() * 1000)


def motis_time(date: str, time: str) -> str:
    """Local date/time in Europe/Berlin as an instant; in the autumn overlap the earlier (summer time) offset, on purpose: the app
    sends such a time only for an arrive-by at "now", where the earlier instant is never later than asked."""
    local = datetime.strptime(f"{date} {time}", "%Y-%m-%d %H:%M").replace(tzinfo=BERLIN, fold=0)
    return local.astimezone(ZoneInfo("UTC")).strftime("%Y-%m-%dT%H:%M:%SZ")


def motis_geometry(line: object) -> list[list[float]]:
    if not isinstance(line, dict) or not isinstance(line.get("points"), str) or not line["points"]:
        return []
    return decode_polyline(line["points"], line.get("precision", 5))


def meters_along(coordinates: list[list[float]]) -> float:
    total = 0.0
    for (lon1, lat1), (lon2, lat2) in itertools.pairwise(coordinates):
        x = math.radians(lon2 - lon1) * math.cos(math.radians((lat1 + lat2) / 2))
        total += 6371000 * math.hypot(x, math.radians(lat2 - lat1))
    return total


def bearing(a: list[float], b: list[float]) -> float:
    """Compass direction from one [lon, lat] to the next, in degrees."""
    x = math.radians(b[0] - a[0]) * math.cos(math.radians((a[1] + b[1]) / 2))
    return math.degrees(math.atan2(x, math.radians(b[1] - a[1])))


def signed_angle(coming: float, going: float) -> float:
    """The change from one compass direction into the next, from -180 to 180 degrees, to the right positive."""
    return (going - coming + 540) % 360 - 180


def turn_between(coming: float, going: float) -> str:
    """The turn from one direction into the next; MOTIS 2.11 names only stairs and lifts, every other step goes straight on."""
    angle = signed_angle(coming, going)
    side = "RIGHT" if angle > 0 else "LEFT"
    size = abs(angle)
    return (
        "CONTINUE" if size < 25 else f"SLIGHT_{side}" if size < 60 else side if size < 135 else f"SHARP_{side}" if size < 170 else "UTURN"
    )


def heading(line: list[list[float]], backwards: bool = False) -> float | None:
    points = line[::-1] if backwards else line
    other = next((p for p in points[1:] if p != points[0]), None)
    if other is None:
        return None
    return bearing(other, points[0]) if backwards else bearing(points[0], other)


def readable_steps(values: Any) -> Iterator[tuple[JSON, list[list[float]], float]]:
    """MOTIS' steps that have a line and a length, each with both."""
    for value in values if isinstance(values, list) else []:
        if not isinstance(value, dict):
            continue
        line = motis_geometry(value.get("polyline"))
        meters: Any = value.get("distance")
        if line and finite_non_negative(meters):
            yield value, line, meters


def motis_steps(values: Any) -> list[JSON]:
    """The manoeuvres of a walk or ride; MOTIS gives each step its own line, which starts where the manoeuvre is.
    The turn comes from the bend between the steps. Steps straight on along the same street are one, and short unnamed
    jogs, such as across a station hall, go into the step before, so the turn after them is the whole bend."""
    steps: list[JSON] = []
    previous: list[list[float]] = []
    for value, line, meters in readable_steps(values):
        street = text(value.get("streetName"))
        exit_number: Any = value.get("exit")
        exit_number = exit_number if isinstance(exit_number, str) and exit_number.isdigit() else None
        named = value.get("relativeDirection")
        if named in TURNS and named not in ("CONTINUE", "DEPART"):
            turn = TURNS[named]
        elif not steps:
            turn = "DEPART"
        else:
            coming, going = heading(previous, backwards=True), heading(line)
            turn = "CONTINUE" if coming is None or going is None else turn_between(coming, going)
        if (
            steps
            and not exit_number
            and turn not in ("DEPART", "ROUNDABOUT")
            and ((turn == "CONTINUE" and street in (None, steps[-1]["street"])) or (street is None and meters < MOTIS_JOG_METERS))
        ):
            steps[-1]["meters"] += meters
            if turn == "CONTINUE":
                previous = line
            continue
        steps.append({"turn": turn, "street": street, "at": line[0], "meters": meters, **({"exit": exit_number} if exit_number else {})})
        previous = line
    return steps


@dataclass
class Stretch:
    """The part of a walk from one manoeuvre to the next, starting at at. lines are its main course, which gives the directions
    before and after a turn, interrupted where a jog is left out of it. pieces are the lengths of all its lines in order, each with
    whether it is such a jog. named is how much of it carries the street's name. meters are MOTIS' whole metres, only to be told:
    what they round to depends on where MOTIS cuts the way."""

    at: list[float]
    lines: list[list[list[float]]]
    pieces: list[tuple[float, bool]]
    street: str | None
    named: float
    stairs: bool
    meters: float

    @property
    def length(self) -> float:
        return sum(meters for meters, _ in self.pieces)

    @property
    def short(self) -> bool:
        return not self.stairs and self.length < MOTIS_JOG_METERS

    def extend(self, after: "Stretch") -> None:
        if self.pieces[-1][1] or after.pieces[0][1]:
            self.lines = self.lines + after.lines
        else:
            self.lines = [*self.lines[:-1], self.lines[-1] + after.lines[0], *after.lines[1:]]
        self.pieces, self.meters = self.pieces + after.pieces, self.meters + after.meters
        self.street, self.named = self.street or after.street, self.named + after.named

    def loose(self, backwards: bool = False) -> float:
        """How much of it are jogs at its start, or with backwards at its end, before it settles into its line. Jogs that follow each
        other closely add up, or a flight of them would hide a whole change of direction."""
        settled = found = 0.0
        for meters, jog in reversed(self.pieces) if backwards else self.pieces:
            settled, found = (0.0, found + meters) if jog else (settled + meters, found)
            if settled >= MOTIS_JOG_METERS:
                break
        return found


def direction(line: list[list[float]], backwards: bool = False) -> float | None:
    """The compass direction a line starts in over WALK_BEND_METERS, or with backwards the one it ends in; None without length."""
    here = there = line[-1] if backwards else line[0]
    left = float(WALK_BEND_METERS)
    for point in reversed(line) if backwards else line:
        meters = meters_along([there, point])
        if meters >= left:
            there = [a + (b - a) * left / meters for a, b in zip(there, point, strict=True)]
            break
        there, left = point, left - meters
    if there == here:
        return None
    return bearing(there, here) if backwards else bearing(here, there)


def bend(before: Stretch, after: Stretch) -> float:
    """The change of direction from one stretch into the next, as signed_angle gives it; 0 where either has no direction."""
    coming, going = direction(before.lines[-1], backwards=True), direction(after.lines[0])
    return 0.0 if coming is None or going is None else signed_angle(coming, going)


def goes_on(before: Stretch, after: Stretch) -> bool:
    """Whether the next stretch needs no announcement: the same street or a way without a name, more or less ahead."""
    if before.stairs or after.stairs or after.street not in (None, before.street):
        return False
    return abs(bend(before, after)) < (WALK_SAME_STREET_BEND if after.street else WALK_UNNAMED_BEND)


def is_landing(before: Stretch, level: list[Stretch], after: Stretch) -> bool:
    """Whether the level way between two flights of stairs belongs to them: without another street's name, and either no longer
    than a jog or straight on."""
    meters = sum(part.length for part in level)
    if meters > WALK_LANDING_METERS or any(part.street not in (None, before.street, after.street) for part in level):
        return False
    return meters < MOTIS_JOG_METERS or all(abs(bend(before, part)) < WALK_UNNAMED_BEND for part in [*level, after])


def join_flights(stretches: list[Stretch]) -> list[Stretch]:
    """Flights of stairs with only a landing between them become one."""
    joined: list[Stretch] = []
    level: list[Stretch] = []
    for stretch in stretches:
        if not stretch.stairs:
            level.append(stretch)
            continue
        if joined and is_landing(joined[-1], level, stretch):
            for part in [*level, stretch]:
                joined[-1].extend(part)
        else:
            joined += [*level, stretch]
        level = []
    return joined + level


def join_ahead(stretches: list[Stretch]) -> list[Stretch]:
    """Stretches that only go on become one."""
    joined = stretches[:1]
    for stretch in stretches[1:]:
        if goes_on(joined[-1], stretch):
            joined[-1].extend(stretch)
        else:
            joined.append(stretch)
    return joined


def is_sidestep(stretches: list[Stretch], index: int) -> bool:
    """Whether the way goes on after the stretch at index as it did before it, only beside itself."""
    if not 0 < index < len(stretches) - 1:
        return False
    before, jog, after = stretches[index - 1 : index + 2]
    return turn_between(0, bend(before, jog) + bend(jog, after)) == "CONTINUE"


def take_in(stretches: list[Stretch], index: int) -> bool:
    """Gives the short stretch at index to a neighbour, if that hides nothing: the way goes on beside itself, as on the other
    pavement, or both its bends make one turn, told where the way bends more. False where it has to stay a step of its own, such
    as a step to the left before a turn to the right. Stairs take in no level way."""
    jog = stretches[index]
    spot = jog.length < WALK_SPOT_METERS
    before = stretches[index - 1] if index else None
    after = stretches[index + 1] if index + 1 < len(stretches) else None
    if before and after:
        if before.loose(backwards=True) + jog.length + after.loose() >= MOTIS_JOG_METERS:
            return False
        first, second = bend(before, jog), bend(jog, after)
        sidestep = is_sidestep(stretches, index)
        one_turn = first * second >= 0 or min(abs(first), abs(second)) < WALK_UNNAMED_BEND
        if abs(first + second) >= WALK_ROUND_BEND or not (sidestep or one_turn):
            return False
        ahead = abs(first) >= abs(second)
        if (sidestep or spot) and (after if ahead else before).stairs:
            ahead = not ahead
    else:
        ahead = before is None
        turned = bend(before, jog) if before else bend(jog, after) if after else 0.0
        if not spot and abs(turned) >= WALK_UNNAMED_BEND:
            return False
    taker = after if ahead else before
    if taker is None or taker.stairs:
        return False
    if ahead:
        taker.at, taker.pieces = jog.at, [(jog.length, True), *taker.pieces]
    else:
        taker.pieces = [*taker.pieces, (jog.length, True)]
    taker.meters += jog.meters
    del stretches[index]
    return True


def condense(stretches: list[Stretch]) -> list[Stretch]:
    """Joins what only goes on and takes in the short jogs until neither is left: sidesteps first, as the way before and after them
    is the same, then the shortest."""
    stretches = join_ahead(stretches)
    while any(
        take_in(stretches, index)
        for index in sorted(range(len(stretches)), key=lambda index: (not is_sidestep(stretches, index), stretches[index].length))
        if stretches[index].short
    ):
        stretches = join_ahead(stretches)
    return stretches


def walk_steps(values: Any) -> list[JSON]:
    """The steps of a whole way on foot, each worth announcing. MOTIS cuts a walk at every crossing path (63 steps on 1.3 km in
    Köln) and names only stairs, so the turns come from the course of the way: what goes on along the same street or, without a
    name, more or less ahead is one step, jogs of a few metres, such as to a crossing, go into the steps around them (take_in),
    and so do streets the way only passes. Where MOTIS cuts the way
    makes no difference: its pieces are cut at every corner first, as many of them have turns inside. A step MOTIS sent that cannot be read is an error: without it the rest would mislead.
    A lift that covers no way has no line either, and is left out.
    Stairs always stay a step of their own ("way": "stairs"), with the name MOTIS has for them. MOTIS does not say reliably
    whether they lead up or down."""
    if not isinstance(values, list):
        raise RuntimeError("upstream")
    lifts = [
        value for value in values if isinstance(value, dict) and value.get("relativeDirection") == "ELEVATOR" and value.get("distance") == 0
    ]
    values = [value for value in values if value not in lifts]
    stretches: list[Stretch] = []
    readable = 0
    for value, line, meters in readable_steps(values):
        stairs = value.get("relativeDirection") == "STAIRS"
        street = text(value.get("streetName"))
        # Cut at each corner, every part with its share of MOTIS' metres.
        whole = meters_along(line)
        for part in [[a, b] for a, b in itertools.pairwise(line) if a != b] or [line]:
            length = meters_along(part)
            share = meters * length / whole if whole else meters
            stretches.append(Stretch(part[0], [part], [(length, False)], street, length if street else 0.0, stairs, share))
        readable += 1
    if not values or readable != len(values):
        raise RuntimeError("upstream")
    stretches = condense(join_flights(stretches))
    for before, after in itertools.pairwise(stretches):
        if after.named < WALK_NAME_METERS and goes_on(before, replace(after, street=None)):
            after.street = None
    stretches = condense(stretches)
    turns = ["DEPART", *(walk_turn(before, after) for before, after in itertools.pairwise(stretches))]
    return [
        {
            "turn": turn,
            "street": stretch.street,
            "at": stretch.at,
            "meters": stretch.meters,
            **({"way": "stairs"} if stretch.stairs else {}),
        }
        for turn, stretch in zip(turns, stretches, strict=False)
    ]


def walk_turn(before: Stretch, after: Stretch) -> str:
    """The turn from one stretch into the next. Where the way almost turns back and its first metres bend to the other side than its
    course, neither side is right."""
    turn = turn_between(0, bend(before, after))
    if turn.startswith("SHARP"):
        coming, going = heading(before.lines[-1], backwards=True), heading(after.lines[0])
        if coming is not None and going is not None and signed_angle(coming, going) * bend(before, after) < 0:
            return "UTURN"
    return turn


def walk_legs(direct: Any) -> list[tuple[JSON, float, float]]:
    """The ways on foot in MOTIS' direct answer: each leg with its metres and seconds. Only walks were asked for, so anything
    else is an answer that cannot be read."""
    walks = []
    for itinerary in direct:
        (leg,) = itinerary["legs"]
        meters, seconds = leg["distance"], itinerary["duration"]
        if leg["mode"] != "WALK" or not (finite_non_negative(meters) and finite_non_negative(seconds)):
            raise RuntimeError("upstream")
        walks.append((leg, meters, seconds))
    return walks


def covers(steps: Any, coordinates: list[list[float]], meters: float) -> bool:
    """Whether the steps lead from the start of the way to its end without a gap and are as long as it is; one that is missing would
    lose a turn."""
    read = list(readable_steps(steps))
    ends = [coordinates[0], *(end for _, line, _ in read for end in (line[0], line[-1])), coordinates[-1]]
    gaps = [meters_along([a, b]) for a, b in zip(ends[::2], ends[1::2], strict=True)]
    return max(*gaps, abs(sum(length for _, _, length in read) - meters)) <= WALK_GAP_METERS


def motis_walk(direct: Any) -> JSON | None:
    """The quickest way on foot in MOTIS' direct answer, in the shape of a street route; None when it has none."""
    walks = walk_legs(direct)
    if not walks:
        return None
    # The duration, not the times: those are cut to whole minutes, while a walk to a stop is rounded up like the app does.
    leg, meters, seconds = min(walks, key=lambda walk: walk[2])
    coordinates, steps = motis_geometry(leg["legGeometry"]), walk_steps(leg["steps"])
    if len(coordinates) < 2 or not covers(leg["steps"], coordinates, meters):
        raise RuntimeError("upstream")
    return {"coordinates": coordinates, "meters": meters, "seconds": seconds, "steps": steps}


def walk_gap(walk: JSON, start: Location, destination: Location) -> float:
    """How far the walk starts from the start or ends from the destination, whichever is more."""
    ends = zip((start, destination), (walk["coordinates"][0], walk["coordinates"][-1]), strict=True)
    return max(distance(chosen, {"lat": lat, "lon": lon}) for chosen, (lon, lat) in ends)


# gtfs.de names stops "<town> <stop>", so a stop named like its town reads "Wesseling Wesseling", and headsigns copy that.
# Only whole words of three letters or more count: "L ü b b e c k e" is spaced out, not doubled.
DOUBLED_WORD = re.compile(r"(?<![^\s/])(\w[\w.-]{2,})\s+\1(?=[\s,/]|$)")
HEX_COLOUR = re.compile(r"#?([0-9a-fA-F]{6})")


def line_colour(value: object) -> str | None:
    """A line's colour as the timetable data carries it ("c00000"), as "#c00000"; anything that is no such colour is left out."""
    match = HEX_COLOUR.fullmatch(value.strip()) if isinstance(value, str) else None
    return "#" + match.group(1).lower() if match else None


# Which kind of train a RAIL leg is, so the app can colour a line without its own colour like its kind. gtfs.de gives every
# train route_type 2 (MOTIS: REGIONAL_RAIL); pipeline/feeds.py marks long-distance routes 102 (LONG_DISTANCE), none as S-Bahn.
# Names fill the gaps: an S-Bahn line is "S" and a number in every German network, and an IC in the regional feed is still an IC.
RAIL_SERVICES = {"HIGHSPEED_RAIL": "LONG_DISTANCE", "LONG_DISTANCE": "LONG_DISTANCE", "NIGHT_RAIL": "LONG_DISTANCE", "SUBURBAN": "SUBURBAN"}
SUBURBAN_LINE = re.compile(r"S ?\d+[A-Z]?")
# By look an IC is a long-distance train, also where it takes regional tickets (release.LONG_DISTANCE_TRAIN leaves it out).
INTERCITY = re.compile(r"IC( ?\d+)?")


def rail_service(motis_mode: object, line: str | None, trip_name: str | None) -> str:
    """LONG_DISTANCE, SUBURBAN or REGIONAL for a train."""
    if motis_mode in RAIL_SERVICES:
        return RAIL_SERVICES[motis_mode]
    if line and SUBURBAN_LINE.fullmatch(line):
        return "SUBURBAN"
    if any(name and (LONG_DISTANCE_TRAIN.fullmatch(name) or INTERCITY.fullmatch(name)) for name in (line, trip_name)):
        return "LONG_DISTANCE"
    return "REGIONAL"


def stop_name(value: object) -> str | None:
    name = text(value)
    return DOUBLED_WORD.sub(r"\1", name) if name else name


def motis_stop(place: Any) -> JSON | None:
    """Only real stops are named; the start and end coordinates of a walk are not."""
    if not isinstance(place, dict) or not text(place.get("stopId")):
        return None
    name = stop_name(place.get("name"))
    return (
        {
            "name": name,
            "platform": motis_track(place.get("track")) or motis_track(place.get("scheduledTrack")),
            "id": text(place.get("stopId")),
        }
        if name
        else None
    )


# MOTIS names a trip by its service day, first departure, feed and the feed's trip id: 20261207_07:45_delfi_3501345462.
DELFI_TRIP = re.compile(r"(\d{8})_\d{2}:\d{2}_delfi_(.+)")


def add_platforms(connections: list[JSON], named: Callable[[list[str]], Mapping[str, Any]]) -> None:
    """Fills in the platforms of rides that MOTIS has none for from what DELFI's SIRI deliveries name; see fill_platforms."""
    fill_platforms(
        [
            (leg.get("trip"), stop, end == "from")
            for connection in connections
            for leg in connection.get("legs") or []
            for end, stop in (("from", leg["from"]), ("to", leg["to"]))
        ],
        named,
    )


def fill_platforms(calls: Sequence[tuple[str | None, JSON | None, bool]], named: Callable[[list[str]], Mapping[str, Any]]) -> None:
    """Fills in the platform of each (trip, stop, departing) that MOTIS has none for from what DELFI's SIRI deliveries name
    (realtime.Snapshots.platforms: {trip: {service day: {station: [arrival, departure]}}}); a departure takes the departure's
    platform first, an arrival the arrival's. DELFI puts every train at many DB stations (Köln, Bonn, Frankfurt, Hamburg Hbf)
    on a single stop without a platform, so the timetable cannot tell; SIRI only knows trains of the coming hours."""
    wanted = []
    for trip, stop, departing in calls:
        found = DELFI_TRIP.fullmatch(trip or "")
        if found and stop and not stop.get("platform"):
            wanted.append((stop, departing, found[1], found[2]))
    if not wanted:
        return
    known = named(sorted({trip for *_, trip in wanted}))
    for stop, departing, day, trip in wanted:
        days = known.get(trip)
        stations = days.get(day) if isinstance(days, dict) else None
        platforms = stations.get(delfi_station(stop.get("id"))) if isinstance(stations, dict) else None
        if isinstance(platforms, list) and len(platforms) == 2:
            first, then = (1, 0) if departing else (0, 1)
            stop["platform"] = text(platforms[first]) or text(platforms[then])


def delfi_station(stop: object) -> str | None:
    """The station part of a DELFI stop's id in MOTIS (delfi_de:05315:11201 of delfi_de:05315:11201:1:2)."""
    value = text(stop)
    if not value or not value.startswith("delfi_"):
        return None
    return ":".join(value.removeprefix("delfi_").split(":")[:3])


def motis_track(value: object) -> str | None:
    """gtfs.de names no platform for many bus stops as "-"."""
    track = text(value)
    return track if track and track.strip("-– ") else None


def motis_passed_stop(place: Any, live: bool) -> JSON | None:
    lat, lon = place.get("lat"), place.get("lon")
    if not valid_coordinate(lat, lon):
        return None
    try:
        scheduled = instant(place.get("scheduledArrival") or place.get("scheduledDeparture"))
        actual = instant(place.get("arrival") or place.get("departure"))
    except RuntimeError:
        return None
    return {"name": stop_name(place.get("name")), "at": [lon, lat], "arrival": actual if live else scheduled, "live": live}


def motis_delay(actual: object, scheduled: object, live: bool) -> int | None:
    return (instant(actual) - instant(scheduled)) // 1000 if live else None


def motis_leg(leg: Any, local_dates: Callable[[int], str]) -> JSON:
    mode = MOTIS_MODES.get(leg.get("mode"))
    if not mode:
        raise RuntimeError("upstream")
    start, end = instant(leg.get("startTime")), instant(leg.get("endTime"))
    if end < start:
        raise RuntimeError("upstream")
    coordinates = motis_geometry(leg.get("legGeometry"))
    if len(coordinates) < 2:
        start_point, end_point = place_coordinate(leg.get("from")), place_coordinate(leg.get("to"))
        if start_point is None or end_point is None:
            raise RuntimeError("upstream")
        coordinates = [start_point, end_point]
    meters = leg.get("distance")
    if meters is None:
        meters = meters_along(coordinates)
    if not finite_non_negative(meters):
        raise RuntimeError("upstream")
    walking = mode in ("WALK", "BICYCLE")
    live = leg.get("realTime") is True
    return {
        "mode": mode,
        "line": text(leg.get("routeShortName")),
        "lineName": text(leg.get("routeLongName")),
        "tripName": text(leg.get("tripShortName")),
        "headsign": stop_name(leg.get("headsign")),
        "from": motis_stop(leg.get("from")),
        "to": motis_stop(leg.get("to")),
        "departure": start,
        "arrival": end,
        "departureDelay": None if walking else motis_delay(leg["startTime"], leg.get("scheduledStartTime"), live),
        "arrivalDelay": None if walking else motis_delay(leg["endTime"], leg.get("scheduledEndTime"), live),
        "cancelled": leg.get("cancelled") is True,
        "meters": meters,
        "coordinates": coordinates,
        "steps": motis_steps(leg.get("steps")) if walking else [],
        "stops": []
        if walking
        else list(
            filter(None, (motis_passed_stop(place, live) for place in leg.get("intermediateStops") or [] if isinstance(place, dict)))
        ),
        # MOTIS trip ids carry their own service day; the app sends this date back with /trips, where it is not needed.
        **({} if walking else {"trip": text(leg.get("tripId")), "serviceDate": local_dates(start)}),
        # The operator's own line colours, where its timetable data has them; the app falls back to one colour per vehicle type.
        **({} if walking else {"color": line_colour(leg.get("routeColor")), "textColor": line_colour(leg.get("routeTextColor"))}),
        **(
            {"service": rail_service(leg.get("mode"), text(leg.get("routeShortName")), text(leg.get("tripShortName")))}
            if mode == "RAIL"
            else {}
        ),
        **({"rental": motis_rental(leg.get("rental"))} if leg.get("mode") == "RENTAL" else {}),
    }


# A transfer walk is drawn the way MOTIS routes it through OSM from the two stops' points, which gtfs.de sometimes puts in the wrong
# place: Bonn Hbf's underground Stadtbahn sits on the DB station's point at street level, so the way to the ZOB went 526 m along the
# tracks to the Kaiserplatz and back, 140 m apart as the crow flies and timed with the station's 2 minutes. Stairs and
# underpasses make short walks inside a station up to eight times their straight line (recorded: 84 m for 11 m at Berlin Westkreuz),
# but never more than about 180 m longer; a way twice as long and over 200 m longer is a detour from a misplaced stop.
TRANSFER_DETOUR_FACTOR = 2.0
TRANSFER_DETOUR_METERS = 200.0


def motis_transfer_walk(raw: Any, leg: JSON) -> JSON:
    """A transfer walk drawn as a clear detour is shown as the straight line between its two stops instead."""
    ends = [raw.get("from"), raw.get("to")]
    if not all(isinstance(end, dict) and valid_coordinate(end.get("lat"), end.get("lon")) for end in ends):
        return leg
    straight = distance(*ends)
    if leg["meters"] <= max(straight * TRANSFER_DETOUR_FACTOR, straight + TRANSFER_DETOUR_METERS):
        return leg
    return leg | {"coordinates": [[end["lon"], end["lat"]] for end in ends], "meters": float(round(straight)), "steps": []}


def motis_connections(itineraries: list[Any]) -> list[Connection]:
    def local(millis: int) -> str:
        return datetime.fromtimestamp(millis / 1000, BERLIN).date().isoformat()

    connections: list[Connection] = []
    for itinerary in itineraries:
        if not isinstance(itinerary, dict):
            raise RuntimeError("upstream")
        raw = [leg for leg in itinerary.get("legs") or [] if isinstance(leg, dict)]
        legs = [motis_leg(leg, local) for leg in raw]
        if not legs:
            raise RuntimeError("upstream")
        for index in range(1, len(legs) - 1):
            if legs[index]["mode"] == "WALK" and all(legs[side]["mode"] not in ("WALK", "BICYCLE") for side in (index - 1, index + 1)):
                legs[index] = motis_transfer_walk(raw[index], legs[index])
        transfers = itinerary.get("transfers")
        if type(transfers) is not int:
            transfers = max(0, sum(leg["mode"] not in ("WALK", "BICYCLE") for leg in legs) - 1)
        connections.append(
            Connection(
                instant(itinerary.get("startTime")),
                instant(itinerary.get("endTime")),
                transfers,
                any(leg["cancelled"] for leg in legs),
                legs,
            )
        )
    return connections


def motis_fastest_cycling(direct: object) -> Cycling | None:
    """The quickest way by bicycle alone from MOTIS' direct answer, as seconds and meters; None when it has none."""
    rides: list[Cycling] = []
    for itinerary in direct if isinstance(direct, list) else []:
        legs = itinerary.get("legs") if isinstance(itinerary, dict) else None
        if not legs or not all(isinstance(leg, dict) and leg.get("mode") == "BIKE" for leg in legs):
            continue
        try:
            seconds = (instant(itinerary.get("endTime")) - instant(itinerary.get("startTime"))) // 1000
        except RuntimeError:
            continue
        meters = sum(leg.get("distance") for leg in legs if finite_non_negative(leg.get("distance")))
        if seconds > 0:
            rides.append(Cycling(seconds=seconds, meters=round(meters)))
    return min(rides, key=lambda ride: ride["seconds"], default=None)


def motis_rental_ride(direct: object) -> Connection | None:
    """The quickest way with a rental bicycle alone from MOTIS' direct answer, as a connection; None when it has none. MOTIS also
    lists the way on foot there, which the connections on foot already cover."""
    rides = []
    for itinerary in direct if isinstance(direct, list) else []:
        legs = itinerary.get("legs") if isinstance(itinerary, dict) else None
        if not isinstance(legs, list) or not any(isinstance(leg, dict) and leg.get("mode") == "RENTAL" for leg in legs):
            continue
        try:
            rides += motis_connections([itinerary])
        except (RuntimeError, ValueError):
            continue
    return min(rides, key=lambda ride: ride.millis, default=None)


def motis_window(answer: object) -> list[str] | None:
    """The days of the loaded timetable from MOTIS' error; the window ends before its last instant, so midnight leaves that day out."""
    error = answer.get("error") if isinstance(answer, dict) else None
    window = MOTIS_WINDOW.search(error) if isinstance(error, str) else None
    if not window:
        return None
    last = date_type.fromisoformat(window[2])
    if window[3].strip("0:") == "":
        last -= timedelta(days=1)
    return [window[1], last.isoformat()]


# A stop counts as a train stop by the modes MOTIS says serve it; the feed in its id no longer tells, since DELFI brings trams, buses
# and trains in one feed. On gtfs.de releases no stop of the local feed has a train mode (none of 442,636 stops in Germany,
# 5.12.2026), so this picks from the same stops as the long-distance and regional feeds did.
MOTIS_TRAIN_MODES = {mode for mode, kind in MOTIS_MODES.items() if kind == "RAIL"}
MOTIS_STATION_METERS = 250


# What each way to and from the stops is in MOTIS' plan parameters (see transit.Query.access).
ACCESS = {
    None: {},
    "park": BICYCLE_ACCESS["park"],
    "rental": BICYCLE_ACCESS["rental"],
    "rental_start": BICYCLE_ACCESS["rental"] | {"postTransitModes": "WALK"},
    "rental_destination": BICYCLE_ACCESS["rental"] | {"preTransitModes": "WALK"},
    "rental_alone": BICYCLE_ACCESS["rental"] | RENTAL_DIRECT,
}
# Errors reading MOTIS' answer; the gateway only tells the client that planning failed.
UNREADABLE = (RuntimeError, ValueError, TypeError, KeyError, AttributeError)


class MotisRouter:
    """The own MOTIS at url, as transit.py's router."""

    def __init__(self, url: str) -> None:
        self.url = url
        self._pool = HttpPool(url)

    def get(self, path: str, params: dict[str, str], *, timeout: float = 20.0) -> tuple[int, Any]:
        """MOTIS' answer as (status, body); an unreadable error body becomes an empty one, timeouts TimedOut, no answer Unavailable."""
        try:
            status, data, _ = self._pool.request("GET", f"{path}?{urllib.parse.urlencode(params)}", timeout=timeout)
        except TimeoutError as error:
            raise TimedOut("transit") from error
        except (OSError, http.client.HTTPException) as error:
            raise Unavailable("transit") from error
        if status >= 400:
            try:
                return status, json.loads(data)
            except ValueError:
                return status, {}
        try:
            return status, json.loads(data)
        except ValueError as error:
            raise Unavailable("transit") from error

    def place(self, location: Location) -> Place:
        """Where MOTIS starts or ends. A chosen station goes in as its nearest train stop: MOTIS ties the walk to a stop to a platform
        level, and where trams below and trains above share one stop (Bonn Hbf) the station point never reaches the trains."""
        point: Location = {"lat": location["lat"], "lon": location["lon"]}
        if location.get("stop"):
            return Place(point, location["stop"], named=True)
        if not location.get("station"):
            return Place(point)
        status, stops = self.get("/api/v6/map/stops", around(location, MOTIS_STATION_METERS))
        if status != 200 or not isinstance(stops, list):
            return Place(point)
        near = []
        for stop in stops:
            if (
                not isinstance(stop, dict)
                or not isinstance(stop.get("stopId"), str)
                or not isinstance(stop.get("modes"), list)
                or not any(isinstance(mode, str) and mode in MOTIS_TRAIN_MODES for mode in stop["modes"])
            ):
                continue
            if not valid_coordinate(stop.get("lat"), stop.get("lon")):
                continue
            meters = distance(location, stop)
            if meters <= MOTIS_STATION_METERS:
                near.append((meters, stop["stopId"]))
        return Place(point, min(near)[1]) if near else Place(point)

    def plan(self, query: Query, timetable: Timetable) -> Plan:
        """Connections for the query in the timetable "planned", "running" or "annotated"; see transit.Plan."""
        params = {
            "fromPlace": motis_place(query.start),
            "toPlace": motis_place(query.destination),
            "time": motis_time(query.date, query.time),
            "arriveBy": "true" if query.arrive_by else "false",
            "numItineraries": str(MOTIS_ITINERARIES),
            "detailedTransfers": "true",
            "detailedLegs": "true",
            "maxPreTransitTime": str(MOTIS_ACCESS_SECONDS),
            "maxPostTransitTime": str(MOTIS_ACCESS_SECONDS),
            "language": "de",
            **ACCESS[query.access],
            **({"transitModes": REGIONAL_MODES} if query.regional else {}),
            "realtimeMode": REALTIME_MODES[timetable],
        }
        status, answer = self.get("/api/v6/plan", params)
        loaded = motis_window(answer) if status == 400 else None
        if loaded:
            raise OutsideSchedule(loaded)
        if status in (400, 404) and (query.start.named or query.destination.named):
            # A stop MOTIS does not know (a newer timetable since the connection was planned): from its point instead. MOTIS answers
            # an unknown stop id with 404 "Could not find timetable location".
            status, answer = self.get(
                "/api/v6/plan",
                params | {"fromPlace": motis_place(query.start, named=False), "toPlace": motis_place(query.destination, named=False)},
            )
        if status != 200 or not isinstance(answer, dict):
            raise Unavailable("transit")
        try:
            return Plan(
                motis_connections(answer.get("itineraries") or []),
                motis_fastest_cycling(answer.get("direct")) if query.access == "park" else None,
                motis_rental_ride(answer.get("direct")) if query.access == "rental_alone" else None,
            )
        except UNREADABLE as error:
            raise Unavailable("transit") from error

    def walk(self, start: Location, destination: Location) -> JSON:
        """The whole way on foot. Raises NotPlannable "too_far" for more than WALK_LIMIT_SECONDS and "no_route" where no way leads."""
        if distance(start, destination) > WALK_LIMIT_METERS:
            raise NotPlannable({"error": "too_far"})
        deadline = time.monotonic() + WALK_BUDGET_SECONDS
        chosen = start, destination
        detailed = {"detailedLegs": "true"}
        try:
            found = motis_walk(self.direct_walk(start, destination, detailed, deadline))
            if found is None or walk_gap(found, *chosen) > WALK_BESIDE_METERS:
                # Without this second look a walk found is no answer either: it may be a far-off piece of path.
                start, destination = self.footing(start, deadline), self.footing(destination, deadline)
                if (start, destination) != chosen:
                    found = motis_walk(self.direct_walk(start, destination, detailed, deadline))
            if found:
                if walk_gap(found, *chosen) <= WALK_APART_METERS:
                    return found
                raise NotPlannable({"error": "no_route"})
            quicker = {"detailedLegs": "false", "pedestrianSpeed": WALK_PROBE_SPEED}
            too_far = walk_legs(self.direct_walk(start, destination, quicker, deadline))
        except UNREADABLE as error:
            raise Unavailable("transit") from error
        raise NotPlannable({"error": "too_far" if too_far else "no_route"})

    def footing(self, point: Location, deadline: float) -> Location:
        """The point itself, or the nearest place beside it when no way leads away from it. MOTIS mixes up the levels of stairs drawn
        from the top down, so a walk cannot start or end on them, nor behind a closed gate, and next to such a way it leaves out every
        other as the same network further off (Bonn Hbf's point lies beside such an escalator). A few metres aside another way is
        the nearest one."""
        if self.leads_away(point, deadline):
            return point
        for meters in WALK_ASIDE_METERS:
            for aside in places_around(point, meters):
                if self.leads_away(aside, deadline):
                    return aside
        return point

    def leads_away(self, point: Location, deadline: float) -> bool:
        """Whether MOTIS finds a way on foot from a point to any place around it."""
        places = places_around(point, WALK_AWAY_METERS)
        status, answer = self.get(
            "/api/v1/one-to-many",
            {
                "one": semicolon_point(point),
                "many": ",".join(map(semicolon_point, places)),
                "mode": "WALK",
                "max": str(WALK_AWAY_SECONDS),
                "maxMatchingDistance": str(WALK_AWAY_MATCH_METERS),
                "arriveBy": "false",
            },
            timeout=deadline - time.monotonic(),
        )
        # One entry per place, empty where no way leads.
        if (
            status != 200
            or not isinstance(answer, list)
            or len(answer) != len(places)
            or not all(way == {} or (isinstance(way, dict) and finite_non_negative(way.get("duration"))) for way in answer)
        ):
            raise Unavailable("transit")
        return any(answer)

    def direct_walk(self, start: Location, destination: Location, params: dict[str, str], deadline: float) -> list[Any]:
        """MOTIS' ways on foot between two points; with transitModes empty it leaves the timetable alone, which takes milliseconds."""
        status, answer = self.get(
            "/api/v6/plan",
            {
                "fromPlace": motis_place(Place(start)),
                "toPlace": motis_place(Place(destination)),
                "transitModes": "",
                "directModes": "WALK",
                "maxDirectTime": str(WALK_LIMIT_SECONDS),
                **params,
            },
            timeout=deadline - time.monotonic(),
        )
        direct = answer.get("direct") if status == 200 and isinstance(answer, dict) else None
        if not isinstance(direct, list):
            raise Unavailable("transit")
        return direct

    def trip_raw(self, trip: str, *, timeout: float = 20.0) -> JSON | None:
        """MOTIS' raw /api/v6/trip answer for trip, or None when MOTIS does not know the trip (400/404)."""
        status, answer = self.get("/api/v6/trip", {"tripId": trip}, timeout=timeout)
        if status in (400, 404):
            return None
        if status != 200 or not isinstance(answer, dict):
            raise Unavailable("transit")
        return answer

    def trip(self, trip: str, boarding: str, alighting: str, *, live: bool = True, timeout: float = 20.0) -> JSON:
        """The live state of one ride for a guided connection: cancelled, and delays at the boarding and alighting stop."""
        if not live:
            return dict(UNKNOWN_TRIP)
        answer = self.trip_raw(trip, timeout=timeout)
        if answer is None:
            return dict(UNKNOWN_TRIP)
        try:
            return motis_trip_status(answer, trip, boarding, alighting, live=live)
        except UNREADABLE as error:
            raise Unavailable("transit") from error

    def stop_at(self, location: Location, name: str | None) -> str | None:
        """The id of MOTIS' stop that a stop of the map or the search means; None when there is none near."""
        status, stops = self.get("/api/v6/map/stops", around(location, STOP_MATCH_METERS))
        if status != 200 or not isinstance(stops, list):
            raise Unavailable("transit")
        return matching_stop(stops, location, name)

    def lines_at(self, location: Location, name: str | None) -> list[JSON]:
        """The lines that leave in the next hours from the MOTIS stop a stop of the map or the search means; none without one."""
        stop = self.stop_at(location, name)
        if stop is None:
            return []
        try:
            lines: list[JSON] = self.departures(stop, None, 1, False)["lines"]
        except NotPlannable:
            return []
        return lines

    def nearest_stop(self, location: Location) -> JSON | None:
        """The nearest MOTIS stop within NEAREST_STOP_METERS of a place, with its point, its distance and its lines; None without."""
        status, stops = self.get("/api/v6/map/stops", around(location, NEAREST_STOP_METERS))
        if status != 200 or not isinstance(stops, list):
            raise Unavailable("transit")
        near = []
        for stop in stops:
            if not isinstance(stop, dict) or not text(stop.get("stopId")) or not text(stop.get("name")):
                continue
            if not valid_coordinate(stop.get("lat"), stop.get("lon")):
                continue
            meters = distance(location, stop)
            if meters <= NEAREST_STOP_METERS:
                near.append((meters, stop))
        # The nearest pole may serve nothing today (a school bus, a stop out of use): the next ones still help.
        for meters, stop in sorted(near, key=lambda item: item[0])[:NEAREST_STOPS_TRIED]:
            try:
                lines: list[JSON] = self.departures(stop["stopId"], None, 1, False)["lines"]
            except NotPlannable:
                continue
            if lines:
                return {
                    "name": stop_name(stop["name"]),
                    "lat": stop["lat"],
                    "lon": stop["lon"],
                    "meters": round(meters),
                    "lines": lines,
                }
        return None

    def departures(self, stop: str, time: str | None, limit: int, live: bool) -> JSON:
        """The next departures of a stop and all its platforms, from time (an instant as motis_time gives it) or now, and the
        lines that leave there in the STOP_LINES_SECONDS after it. MOTIS groups a stop's platforms and stops of the same name
        by itself. Without fresh realtime the timetable as planned, so a delay of an hour ago is not shown as live."""
        params = {
            "stopId": stop,
            # Rides that take nobody on here (set-down only, or none by timetable) are among the n and dropped; a few more
            # leave room for them.
            "n": str(limit + 5),
            "window": str(STOP_LINES_SECONDS),
            "withAlerts": "false",
            "language": "de",
            "realtimeMode": "REALTIME" if live else "OFF",
            **({"time": time} if time else {}),
        }
        status, answer = self.get("/api/v6/stoptimes", params)
        loaded = motis_window(answer) if status == 400 else None
        if loaded:
            raise OutsideSchedule(loaded)
        if status == 404:
            raise NotPlannable({"error": "no_stop"})
        if status != 200 or not isinstance(answer, dict):
            raise Unavailable("transit")
        try:
            place = answer.get("place")
            place = place if isinstance(place, dict) else {}
            found = [
                departure
                for departure in (motis_departure(item, live) for item in answer.get("stopTimes") or [] if isinstance(item, dict))
                if departure
            ]
            return {
                "stop": {"name": stop_name(place.get("name")), "id": stop},
                "departures": found[:limit],
                "lines": stop_lines(found),
            }
        except UNREADABLE as error:
            raise Unavailable("transit") from error


def degrees_spanned(lat: float, meters: float) -> tuple[float, float]:
    """How many degrees of latitude and of longitude meters are at this latitude."""
    return meters / 110_574, meters / (111_320 * max(MIN_COS_LAT, math.cos(math.radians(lat))))


def around(location: Location, meters: float) -> dict[str, str]:
    """MOTIS' map box reaching meters to each side of location, clamped to valid geographic bounds."""
    lat, lon = location["lat"], location["lon"]
    dlat, dlon = degrees_spanned(lat, meters)
    south, north = max(-90.0, lat - dlat), min(90.0, lat + dlat)
    west, east = max(-180.0, lon - dlon), min(180.0, lon + dlon)
    return {"min": f"{south},{west}", "max": f"{north},{east}"}


def places_around(location: Location, meters: float) -> list[Location]:
    """The eight places this far from location, from the north clockwise."""
    lat, lon = location["lat"], location["lon"]
    dlat, dlon = degrees_spanned(lat, meters)
    return [
        {"lat": round(lat + dlat * math.cos(angle), 7), "lon": round(lon + dlon * math.sin(angle), 7)}
        for angle in (math.radians(degrees) for degrees in range(0, 360, 45))
    ]


def semicolon_point(location: Location) -> str:
    """A point as MOTIS' one-to-many reads it, where commas separate the points."""
    return f"{location['lat']};{location['lon']}"


def motis_place(place: Place, named: bool = True) -> str:
    """A place as MOTIS reads it: a stop id, or lat,lon for a point; without named a stop the client sent is its point."""
    return place.stop if place.stop and (named or not place.named) else f"{place.location['lat']},{place.location['lon']}"


def motis_trip_status(answer: Any, trip: str, boarding: str, alighting: str, live: bool = True) -> JSON:
    if not live:
        return dict(UNKNOWN_TRIP)
    legs = [leg for leg in answer.get("legs") or [] if isinstance(leg, dict)]
    matching = [leg for leg in legs if leg.get("tripId") == trip]
    places: dict[str, tuple[Any, bool, bool]] = {}
    for leg in matching or [leg for leg in legs if not leg.get("tripId")]:
        for place in [leg.get("from"), *list(leg.get("intermediateStops") or []), leg.get("to")]:
            if isinstance(place, dict) and text(place.get("stopId")):
                places.setdefault(place["stopId"], (place, leg.get("realTime") is True, leg.get("cancelled") is True))

    def shift(stop_id: str, kind: str) -> int | None:
        place, leg_live, _ = places.get(stop_id, ({}, False, False))
        actual, scheduled = place.get(kind.lower()), place.get(f"scheduled{kind}")
        return motis_delay(actual, scheduled, leg_live) if leg_live and actual and scheduled else None

    chosen = [places[s] for s in (boarding, alighting) if s in places]
    cancelled = (
        any(leg_cancelled or place.get("cancelled") is True for place, _, leg_cancelled in chosen)
        if chosen
        else any(leg.get("cancelled") is True for leg in matching)
    )
    return {
        "cancelled": cancelled,
        "departureDelay": shift(boarding, "Departure"),
        "arrivalDelay": shift(alighting, "Arrival"),
    }


# How far MOTIS' stop may lie from the point of a stop on the map or in the search, which come from OpenStreetMap: a platform
# of a large station can be 200 m from the station's point.
STOP_MATCH_METERS = 250
# The nearest stop of a place: about ten minutes on foot, a straight line being a little shorter than the way.
NEAREST_STOP_METERS = 700
# How many of the stops nearest to a place are asked for their lines before a place goes without one.
NEAREST_STOPS_TRIED = 3
# Lines serving a stop are the lines of its departures in this window; departures are counted from the time asked.
STOP_LINES_SECONDS = 7200
# The order a rider reads lines in: trains first, from long-distance to S-Bahn, then the city's own, then the rest.
LINE_ORDER = ["LONG_DISTANCE", "REGIONAL", "SUBURBAN", "SUBWAY", "TRAM", "BUS", "COACH", "FERRY", "FUNICULAR", "GONDOLA", "CABLE_CAR"]
# The same stop on the map and in the timetable: "Köln Hauptbahnhof" and "Köln Hbf", "Bonner Straße" and "Bonner Str.".
STOP_WORDS = {"hauptbahnhof": "hbf", "bahnhof": "bf", "strasse": "str", "platz": "pl"}


def stop_words(name: str) -> set[str]:
    folded = unicodedata.normalize("NFKD", name.casefold().replace("ß", "ss"))
    plain = "".join(char for char in folded if not unicodedata.combining(char))
    words: set[str] = set()
    for word in re.findall(r"\w+", plain):
        for long, short in STOP_WORDS.items():
            if word.endswith(long):
                word = word.removesuffix(long) + short
                break
        words.add(word)
    return words


def matching_stop(stops: object, location: Location, name: str | None) -> str | None:
    """The MOTIS stop meant by a stop of the map or the search: the nearest one whose name holds all words of name (MOTIS names
    stops "<town> <stop>", OpenStreetMap often only "<stop>"), else, when no name fits, the nearest one at all."""
    named: list[tuple[float, str]] = []
    near: list[tuple[float, str]] = []
    wanted = stop_words(name) if name else set()
    for stop in stops if isinstance(stops, list) else []:
        if not isinstance(stop, dict) or not text(stop.get("stopId")) or not isinstance(stop.get("name"), str):
            continue
        if not all(type(stop.get(key)) in (int, float) and math.isfinite(stop[key]) for key in ("lat", "lon")):
            continue
        meters = distance(location, stop)
        if meters > STOP_MATCH_METERS:
            continue
        near.append((meters, stop["stopId"]))
        if wanted and wanted <= stop_words(stop["name"]):
            named.append((meters, stop["stopId"]))
    found = min(named or near, default=None)
    return found[1] if found else None


def motis_line(stop_time: Any, mode: str) -> JSON:
    """The line of a departure: its label, mode and colours, as a leg carries them."""
    label, trip_name = text(stop_time.get("routeShortName")), text(stop_time.get("tripShortName"))
    return {
        "line": label or trip_name or text(stop_time.get("displayName")),
        "mode": mode,
        **({"service": rail_service(stop_time.get("mode"), label, trip_name)} if mode == "RAIL" else {}),
        "color": line_colour(stop_time.get("routeColor")),
        "textColor": line_colour(stop_time.get("routeTextColor")),
    }


def motis_departure(stop_time: Any, live: bool) -> JSON | None:
    """One departure from the stop; None for a ride that takes nobody on here by timetable (it ends here or only lets off) and
    for a mode the app shows no ride of.
    The expected time only where MOTIS has realtime for the ride and the realtime feed is fresh."""
    place = stop_time.get("place")
    if not isinstance(place, dict):
        raise RuntimeError("upstream")
    # On-demand buses (MOTIS' ODM, DELFI's route type 715) run only when booked, which a departure board cannot say.
    mode = MOTIS_MODES.get(stop_time.get("mode"))
    if not mode or mode in ("WALK", "BICYCLE"):
        return None
    cancelled = stop_time.get("cancelled") is True or stop_time.get("tripCancelled") is True
    if stop_time.get("pickupDropoffType") == "NOT_ALLOWED" and not cancelled:
        return None
    scheduled = instant(place.get("scheduledDeparture"))
    running = live and stop_time.get("realTime") is True
    return {
        **motis_line(stop_time, mode),
        "lineName": text(stop_time.get("routeLongName")),
        "tripName": text(stop_time.get("tripShortName")),
        "headsign": stop_name(stop_time.get("headsign")),
        "scheduled": scheduled,
        "expected": instant(place.get("departure")) if running and not cancelled else None,
        "live": running,
        # A changed platform counts only with realtime; motis_stop takes the scheduled one where there is no other.
        "platform": motis_track(place.get("track") if running else None) or motis_track(place.get("scheduledTrack")),
        "stop": text(place.get("stopId")),
        "cancelled": cancelled,
        "trip": text(stop_time.get("tripId")),
    }


def line_key(line: Mapping[str, Any]) -> tuple[int, list[tuple[int, int | str]]]:
    """Lines by kind, then by number: 5 before 16 before 133, letters after the number of the same digits."""
    kind = line.get("service") or line["mode"]
    rank = LINE_ORDER.index(kind) if kind in LINE_ORDER else len(LINE_ORDER)
    parts: list[tuple[int, int | str]] = [
        (0, int(part)) if part.isdigit() else (1, part) for part in re.findall(r"\d+|\D+", line["line"] or "")
    ]
    return rank, parts


def stop_lines(departures: list[JSON]) -> list[JSON]:
    """The distinct lines of the departures, in the order a rider expects; the first colour a line carries is its colour."""
    lines: dict[tuple[str, str | None, str], JSON] = {}
    for departure in departures:
        if not departure["line"]:
            continue
        key = (departure["mode"], departure.get("service"), departure["line"])
        known = lines.setdefault(key, {name: departure.get(name) for name in ("line", "mode", "service", "color", "textColor")})
        for colour in ("color", "textColor"):
            known[colour] = known[colour] or departure.get(colour)
    return sorted(({k: v for k, v in line.items() if v is not None or k != "service"} for line in lines.values()), key=line_key)
