"""DELFI's SIRI ET Bahndaten as GTFS-Realtime trip updates for the release's DELFI trips.

The Mobilithek's GTFS-RT stream leaves out many trains that DELFI's SIRI ET Bahndaten report: on 5.12.2026 about 1,500 of
5,000 SIRI journeys had no trip update there, 430 of them late and 60 with cancellations. SIRI names neither DELFI's trip ids
nor its stops (`DatedVehicleJourneyRef` is train number, operator, first stop and time; stops come as EVA numbers or IFOPT), and
DELFI's trip_short_name rarely carries the train number (554 of 5,086 found that way). A journey is therefore matched by its line
name and its planned minutes: the DELFI trip of that line, running that service day, that has most of the journey's planned
arrival and departure minutes, and no other trip as many, provided the journey's stations agree: on a dense line the trip
before or after shares the minutes too, and a journey whose own trip the timetable lacks must reach none (see agrees). That
matched 4,197 of 5,132 journeys (82 %), 94 % of those with a German stop; most others run abroad (see german), and 161 were
too short to tell S-Bahn trips apart or matched two DELFI trips with the very same times. Stops therefore break such ties:
SIRI's IFOPT ids name DELFI's stations directly, and its EVA numbers either sit in DELFI's IFOPT id (de:16073:8012222) or are
learned from the journeys matched by times alone (the stop each call lands on). Trips that still tie on every planned minute
and station are the same train listed twice, and all of them get the update. The stops are then found by their planned minutes
along the trip, in order."""

import collections
import csv
import gzip
import io
import itertools
import re
import sys
import xml.etree.ElementTree as ElementTree
import zipfile
from datetime import date, datetime
from zoneinfo import ZoneInfo

from protobuf import field

BERLIN = ZoneInfo("Europe/Berlin")
SKIPPED = 1
CANCELED = 3
# A journey needs this many tenths of its planned minutes, and at least MIN_SHARED of them, on one trip; with fewer, all of them.
# Of the calls whose station can be told, as many tenths must lie there on that trip.
SHARE_TENTHS = 6
MIN_SHARED = 3
# Planned minutes a journey must have, all of them on its trip, to teach where its EVA numbers lie.
MIN_TEACHING = 10
# Rail in GTFS and the extended route types: SIRI ET Bahndaten report regional and suburban trains only, so their journeys are
# matched to these trips alone (a replacement bus can carry the train's line name and minutes).
RAIL = re.compile(r"2|1\d\d")
PLATFORM_SECTIONS = re.compile(r"\s*[A-Z] ?- ?[A-Z]$")
WEEKDAYS = ("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday")

Call = collections.namedtuple(
    "Call",
    "arrival departure arrival_delay departure_delay cancelled stop arrival_platform departure_platform",
    defaults=(None, None, None),
)
Journey = collections.namedtuple("Journey", "day line cancelled calls domestic", defaults=(True,))


def line_name(value):
    return re.sub(r"\s+", "", value or "").upper()


def local(tag):
    return tag.rsplit("}", 1)[-1]


def child(element, name):
    return next((item for item in element if local(item.tag) == name), None)


def text(element, name):
    item = child(element, name) if element is not None else None
    return item.text.strip() if item is not None and item.text and item.text.strip() else None


def moment(value):
    try:
        return datetime.fromisoformat(value) if value else None
    except ValueError:
        return None


def minute_of(moment_, day):
    """Minutes after the service day's local midnight, past 1440 after midnight, as GTFS counts them."""
    here = moment_.astimezone(BERLIN)
    return (here.date() - day).days * 1440 + here.hour * 60 + here.minute


def station(stop):
    """The station part of an IFOPT id (de:05315:11201 of de:05315:11201:1:2); other ids as they are."""
    if stop and stop.startswith("de:"):
        return sys.intern(":".join(stop.split(":")[:3]))
    return stop


def plain(place):
    """A station without the "_G" DELFI appends, once or more, where it lists the same station again."""
    return place.split("_")[0] if place and place.startswith("de:") else place


def german(stop):
    """A German EVA number (80…, seven digits) or IFOPT id. The Bahndaten also carry trains of neighbouring countries with their
    own stop numbers, which DELFI does not have: on 5.12.2026, 675 of the 935 journeys without a trip had no German stop."""
    return bool(stop) and (stop.startswith("de:") or (len(stop) == 7 and stop.startswith("80")))


def delay(aimed, *reported):
    later = next((value for value in reported if value is not None), None)
    return None if aimed is None or later is None else round((later - aimed).total_seconds())


def journeys(data):
    """The journeys of a SIRI ET delivery, plain or gzipped; journeys without service day, line or planned times are left out."""
    if data[:2] == b"\x1f\x8b":
        data = gzip.decompress(data)
    found = []
    for _, element in ElementTree.iterparse(io.BytesIO(data), events=("end",)):
        if local(element.tag) != "EstimatedVehicleJourney":
            continue
        frame = child(element, "FramedVehicleJourneyRef")
        service_day = text(frame, "DataFrameRef") or text(element, "DataFrameRef")
        line = line_name(text(element, "PublishedLineName") or text(element, "LineRef"))
        cancelled_journey = text(element, "Cancellation") == "true"
        calls, domestic = [], False
        for holder in ("RecordedCalls", "EstimatedCalls"):
            for call in child(element, holder) if child(element, holder) is not None else ():
                times = {
                    name: moment(text(call, name))
                    for name in (
                        "AimedArrivalTime",
                        "ExpectedArrivalTime",
                        "ActualArrivalTime",
                        "AimedDepartureTime",
                        "ExpectedDepartureTime",
                        "ActualDepartureTime",
                    )
                }
                stop = text(call, "StopPointRef")
                named = (text(call, "ArrivalPlatformName"), text(call, "DeparturePlatformName"))
                calls.append((times, text(call, "Cancellation") == "true", stop, named))
                domestic = domestic or german(stop)
        element.clear()
        try:
            day = date.fromisoformat(service_day or "")
        except ValueError:
            continue
        timed = [
            Call(
                times["AimedArrivalTime"] and minute_of(times["AimedArrivalTime"], day),
                times["AimedDepartureTime"] and minute_of(times["AimedDepartureTime"], day),
                delay(times["AimedArrivalTime"], times["ActualArrivalTime"], times["ExpectedArrivalTime"]),
                delay(times["AimedDepartureTime"], times["ActualDepartureTime"], times["ExpectedDepartureTime"]),
                cancelled,
                stop,
                *named,
            )
            for times, cancelled, stop, named in calls
            if times["AimedArrivalTime"] or times["AimedDepartureTime"]
        ]
        if line and timed:
            found.append(Journey(day, line, cancelled_journey, timed, domestic))
    return found


class Lines:
    """The release's DELFI trips for matching SIRI journeys: per trip its line name, service, whether it is rail and its stations
    by stop sequence (one shared tuple per distinct value); per station and line the stop patterns calling there; the services'
    days; the trips by line and hour and by line and pattern, indexed once for every day, as planned minutes count from the
    service day; the DELFI station of the EVA numbers that are part of its own ids; and that of those learned, None for a number
    that two matches put at different stations: it stays unknown."""

    def __init__(self):
        self.trips, self.calendar, self.exceptions, self.patterns = {}, {}, {}, {}
        self.numbers, self.learned = {}, {}
        self.by_hour = self.by_pattern = self.rail_lines = None

    def stations(self, trip):
        value = self.trips.get(trip)
        return (value and value[3]) or ()

    def given_station_of(self, stop):
        """The DELFI station an IFOPT id or an EVA number inside one of DELFI's own ids names, without anything learned."""
        return station(stop) if stop and stop.startswith("de:") else self.numbers.get(stop)

    def station_of(self, stop):
        """The DELFI station a SIRI stop names, EVA numbers also as learned; None while unknown."""
        return self.given_station_of(stop) or self.learned.get(stop)

    def learn(self, journey, trip, times):
        """Each call's EVA number is the station of the stop it lands on, unless DELFI's own ids say so already."""
        stations = self.stations(trip)
        for call, at in zip(journey.calls, placed(journey, times)):
            if at is not None and at < len(stations) and stations[at] and call.stop and not self.given_station_of(call.stop):
                place = plain(stations[at])
                self.learned[call.stop] = place if self.learned.get(call.stop, place) == place else None

    def __bool__(self):
        return bool(self.trips)

    def runs(self, service, day):
        exception = self.exceptions.get((service, day))
        if exception is not None:
            return exception
        rule = self.calendar.get(service)
        return bool(rule) and rule[0] <= day <= rule[1] and rule[2][day.weekday()] == "1"

    def index(self, planned):
        """Builds, on first use, line -> hour -> trips, (line, pattern) -> hour -> trips and the lines with rail trips; a trip
        without planned minutes is left out."""
        if self.by_hour is not None:
            return
        by_hour, by_pattern, rail_lines = (
            collections.defaultdict(lambda: collections.defaultdict(list)),
            collections.defaultdict(lambda: collections.defaultdict(list)),
            set(),
        )
        for trip, (line, _, rail, pattern) in self.trips.items():
            known = planned_minutes(planned(trip))
            if not known:
                continue
            if rail:
                rail_lines.add(line)
            for hour in range(min(known) // 60, max(known) // 60 + 1):
                by_hour[line][hour].append(trip)
                if pattern:
                    by_pattern[(line, pattern)][hour].append(trip)
        self.by_hour, self.by_pattern, self.rail_lines = by_hour, by_pattern, rail_lines

    def candidates(self, journey, planned, aimed, known, rail):
        """The trips of the journey's line running on its day in the hours of its planned minutes that call at one of its known
        stations; without any known station, all those of its line in these hours, and with rail also when the line calls at
        none of them. With rail, rail trips only; None when the line has no such trips at all."""
        self.index(planned)
        if journey.line not in (self.rail_lines if rail else self.by_hour):
            return None

        def fits(trip):
            _, service, is_rail, _ = self.trips[trip]
            return (is_rail or not rail) and self.runs(service, journey.day)

        hours = {minute // 60 for minute in aimed}
        patterns = {pattern for place in known for pattern in self.patterns.get((place, journey.line), ())}
        by_hour = [self.by_pattern[(journey.line, pattern)] for pattern in patterns if (journey.line, pattern) in self.by_pattern]
        found = {trip for trips in by_hour for hour in hours for trip in trips.get(hour, ()) if fits(trip)}
        # Regional line names repeat all over the country ("1", "U2"): a journey whose stations the line never calls at is
        # somewhere else, and the hours alone would find a namesake.
        if not found and (rail or not known):
            found = {trip for hour in hours for trip in self.by_hour[journey.line].get(hour, ()) if fits(trip)}
        return found


def read_lines(path):
    """The trips of a GTFS zip as Lines; an unreadable or incomplete zip gives none."""
    lines = Lines()
    try:
        with zipfile.ZipFile(path) as timetable:

            def rows(name):
                return csv.DictReader(io.TextIOWrapper(timetable.open(name), "utf-8-sig", newline=""))

            names = {
                route["route_id"]: (
                    sys.intern(line_name(route.get("route_short_name"))),
                    bool(RAIL.fullmatch(route.get("route_type") or "")),
                )
                for route in rows("routes.txt")
                if line_name(route.get("route_short_name"))
            }
            # Trips share their value tuples: millions of trips, far fewer distinct lines, services and stop patterns.
            shared = {}
            for trip in rows("trips.txt"):
                if trip["route_id"] in names:
                    line, rail = names[trip["route_id"]]
                    key = (line, sys.intern(trip["service_id"]), rail, None)
                    lines.trips[trip["trip_id"]] = shared.setdefault(key, key)
            services = {service for _, service, _, _ in shared}
            if "calendar.txt" in timetable.namelist():
                for rule in rows("calendar.txt"):
                    if rule["service_id"] in services:
                        lines.calendar[rule["service_id"]] = (
                            datetime.strptime(rule["start_date"], "%Y%m%d").date(),
                            datetime.strptime(rule["end_date"], "%Y%m%d").date(),
                            "".join(rule[weekday] for weekday in WEEKDAYS),
                        )
            if "calendar_dates.txt" in timetable.namelist():
                for exception in rows("calendar_dates.txt"):
                    if exception["service_id"] in services:
                        lines.exceptions[(exception["service_id"], datetime.strptime(exception["date"], "%Y%m%d").date())] = (
                            exception["exception_type"] == "1"
                        )
            read_stations(lines, timetable, shared)
    except (OSError, KeyError, ValueError, csv.Error, zipfile.BadZipFile):
        return Lines()
    return lines


def read_stations(lines, timetable, shared):
    """Each trip's station by stop sequence, a gap in the sequences None, and each station's patterns per line. stop_times.txt
    lists a trip's rows in one block, so only one trip is collected at a time; a trip whose rows come apart again is completed
    from its pattern."""
    patterns, served = {}, collections.defaultdict(set)

    def keep(trip, by_sequence):
        if trip is None or not by_sequence:
            return
        value = tuple(by_sequence.get(sequence) for sequence in range(max(by_sequence) + 1))
        pattern = patterns.setdefault(value, value)
        line, service, rail, _ = lines.trips[trip]
        key = (line, service, rail, pattern)
        lines.trips[trip] = shared.setdefault(key, key)
        served[pattern].add(line)

    with timetable.open("stop_times.txt") as raw:
        rows = csv.reader(io.TextIOWrapper(raw, "utf-8-sig", newline=""))
        header = next(rows, [])
        if not {"trip_id", "stop_id", "stop_sequence"} <= set(header):
            return
        trip_column, stop_column, sequence_column = (header.index(name) for name in ("trip_id", "stop_id", "stop_sequence"))
        current, collected = None, {}
        for row in rows:
            try:
                trip = row[trip_column]
            except IndexError:
                continue
            if trip != current:
                keep(current, collected)
                current = trip if trip in lines.trips else None
                collected = {index: value for index, value in enumerate(lines.stations(trip)) if value} if current else {}
            if current is None:
                continue
            try:
                collected[int(row[sequence_column])] = station(row[stop_column])
            except (ValueError, IndexError):
                continue
        keep(current, collected)
    by_place = collections.defaultdict(set)
    for pattern, names in served.items():
        for place in set(pattern) - {None}:
            for name in names:
                by_place[(place, name)].add(pattern)
    lines.patterns = {key: tuple(value) for key, value in by_place.items()}
    # Many DELFI stations of DB stops carry the EVA number in their IFOPT id (de:16073:8012222): known from the start.
    for key in {place for place, _ in lines.patterns}:
        number = key.rsplit(":", 1)[-1]
        if german(number) and not number.startswith("de:"):
            lines.numbers[number] = key


def planned_minutes(times):
    return {minute for stop in times or () if stop for minute in (stop[0] // 60, stop[1] // 60)}


def aimed_minutes(journey):
    return {minute for call in journey.calls for minute in (call.arrival, call.departure) if minute is not None}


def match(journey, lines, planned, minutes=None, rail=True):
    """The DELFI trips the journey is (one, or several listed twice in DELFI), or why there are none: "line", "times",
    "stations" or "ambiguous". minutes caches each trip's planned minutes across the journeys of one delivery. With rail, only
    rail trips are looked at. With "stations" the trips are those the minutes alone would give: not the journey's as far as is
    known, but teachers may be among them (see teaches)."""
    minutes = {} if minutes is None else minutes
    aimed = aimed_minutes(journey)
    known = {lines.station_of(call.stop) for call in journey.calls} - {None}
    candidates = lines.candidates(journey, planned, aimed, known, rail)
    if candidates is None:
        return None, "line"
    for trip in candidates - minutes.keys():
        minutes[trip] = planned_minutes(planned(trip))
    shared = {trip: len(aimed & minutes[trip]) for trip in candidates}
    needed = max(MIN_SHARED, (len(aimed) * SHARE_TENTHS + 9) // 10) if len(aimed) >= MIN_SHARED else len(aimed)
    fitting = [trip for trip, count in shared.items() if count >= needed]
    if not fitting:
        return None, "times"

    def rank(trip):
        return shared[trip], len(known & set(lines.stations(trip)))

    there = {}

    def closest(trips):
        """Of trips equal in minutes and stations the one, or one listed several times, with the most calls at their stations;
        else none."""
        top = max(there[trip] for trip in trips)
        best = sorted(trip for trip in trips if there[trip] == top)
        alike = {(tuple(planned(trip)), lines.stations(trip)) for trip in best} if len(best) > 1 else ()
        return best if len(alike) <= 1 else None

    # No trip ranked below an agreeing one can win, and placing calls is costly: stop at the first rank that has one.
    ranks = [list(trips) for _, trips in itertools.groupby(sorted(fitting, key=rank, reverse=True), rank)]
    for trips in ranks:
        agreeing = []
        for trip in trips:
            there[trip], elsewhere = at_their_stations(journey, lines, planned(trip), trip)
            if agrees(there[trip], elsewhere):
                agreeing.append(trip)
        if agreeing:
            best = closest(agreeing)
            return best, None if best else "ambiguous"
    return closest(ranks[0]), "stations"


def agrees(there, elsewhere):
    """Whether enough of the calls that can be told lie at their stations; without any, the minutes alone decide."""
    return there * 10 >= (there + elsewhere) * SHARE_TENTHS


def teaches(journey, lines, times, trip):
    """Whether the journey is this trip for certain without any learned number: a long journey with every planned minute on it, and
    no call elsewhere by the ids DELFI itself gives. Learned numbers have no say, for or against: a wrong one could otherwise
    confirm itself, delivery after delivery, or keep out the trains that contradict it."""
    aimed = aimed_minutes(journey)
    if len(aimed) < MIN_TEACHING or not aimed <= planned_minutes(times):
        return False
    return not at_their_stations(journey, lines, times, trip, lines.given_station_of)[1]


def at_their_stations(journey, lines, times, trip, station_of=None):
    """How many calls fall, by their minutes, on a stop of the trip at the very station they name, and how many do not: a line's
    trips in both directions, or one after the other, call at the same stations, often at the same minutes, but not at the same
    station at the same minute. A call tells nothing when its station is unknown, when no trip of the line calls there, or when
    the trip's stop has an id of its own instead of an IFOPT one: DELFI names many stops in Hamburg, the Eifel and the Altmark
    "000019002808" where SIRI has their IFOPT id."""
    stations, there, elsewhere = lines.stations(trip), 0, 0
    for call, at in zip(journey.calls, placed(journey, times)):
        named = (station_of or lines.station_of)(call.stop)
        stop = stations[at] if at is not None and at < len(stations) else None
        if named is None:
            continue
        if named in (stop, plain(stop)):
            there += 1
        elif (named, journey.line) in lines.patterns and (stop is None or stop.startswith("de:")):
            elsewhere += 1
    return there, elsewhere


def placed(journey, times):
    """Per call the trip's stop sequence it is at, found by planned minutes in order; None for a call that fits no stop."""
    at, sequence = [], 0
    for call in journey.calls:
        found = next(
            (
                index
                for index in range(sequence, len(times or ()))
                if times[index]
                and (
                    (call.arrival is not None and times[index][0] // 60 == call.arrival)
                    or (call.departure is not None and times[index][1] // 60 == call.departure)
                )
            ),
            None,
        )
        at.append(found)
        if found is not None:
            sequence = found + 1
    return at


def trip_update(trip, journey, times):
    """A GTFS-RT FeedEntity for the matched trip, or None when the journey tells nothing about it; calls that fit no stop are
    left out."""
    descriptor = field(1, trip.encode()) + field(3, journey.day.strftime("%Y%m%d").encode())
    entity_id = field(1, f"siri:{trip}:{journey.day:%Y%m%d}".encode())
    # Only the journey as a whole cancels the trip: SIRI may list just the calls still ahead, all of them cancelled.
    if journey.cancelled:
        return entity_id + field(3, field(1, descriptor + field(4, CANCELED)))
    stops = []
    for call, at in zip(journey.calls, placed(journey, times)):
        if at is None:
            continue
        if call.cancelled:
            stops.append(field(1, at) + field(5, SKIPPED))
        elif reports(call):
            stops.append(
                field(1, at)
                + (field(2, field(1, call.arrival_delay)) if call.arrival_delay is not None else b"")
                + (field(3, field(1, call.departure_delay)) if call.departure_delay is not None else b"")
            )
    if not stops:
        return None
    return entity_id + field(3, field(1, descriptor + field(4, 0)) + b"".join(field(2, stop) for stop in stops))


def track(platform):
    """The track alone: the Bahndaten add its sections ("10 A-B", "7A-D"), the timetables never do."""
    return PLATFORM_SECTIONS.sub("", platform) if platform else None


def platforms(trip, journey, lines, at_stops):
    """{station: [arrival track, departure track]} at the trip's stations where the journey names a platform; at_stops is
    placed(journey, the trip's times). DELFI puts every train of many DB stations (Köln, Bonn, Frankfurt, Hamburg Hbf) on one
    stop without platform_code, while the Bahndaten name the platform at nearly every call. A station the trip calls at twice is
    left out: which call a leg means is unknown."""
    stations, found, twice = lines.stations(trip), {}, set()
    for call, at in zip(journey.calls, at_stops):
        if at is None or at >= len(stations) or not stations[at] or not (call.arrival_platform or call.departure_platform):
            continue
        if stations[at] in found:
            twice.add(stations[at])
        found[stations[at]] = [track(call.arrival_platform), track(call.departure_platform)]
    return {place: value for place, value in found.items() if place not in twice}


def reports(call):
    """Whether the call reports anything beyond its plan: an expected or actual time, or a cancellation."""
    return call.cancelled or call.arrival_delay is not None or call.departure_delay is not None


def told(journey):
    return journey.cancelled or any(reports(call) for call in journey.calls)


def trip_updates(data, lines, planned, rail=True):
    """{trip: FeedEntity} for the delivery's journeys, counts of how they fared, and {trip: {service day: platforms}} (see
    platforms). Journeys that tie are tried again once the others have taught their EVA numbers. With rail, journeys are matched
    to rail trips only (the Bahndaten)."""
    counts = collections.Counter(journeys=0, matched=0, line=0, times=0, stations=0, ambiguous=0)
    found, minutes, tied = {}, {}, []
    named = collections.defaultdict(dict)

    def teach(journey, trips):
        if trips and len(trips) == 1 and teaches(journey, lines, planned(trips[0]), trips[0]):
            lines.learn(journey, trips[0], planned(trips[0]))

    def matched(journey, trips):
        counts["matched"] += 1
        counts["matchedDomestic"] += journey.domestic
        for trip in trips:
            times = planned(trip)
            entity = trip_update(trip, journey, times)
            if entity:
                found[trip] = entity
            at_stations = platforms(trip, journey, lines, placed(journey, times))
            if at_stations:
                named[trip][journey.day.strftime("%Y%m%d")] = at_stations

    def look_up(journey, last=False):
        trips, missing = match(journey, lines, planned, minutes, rail)
        if missing == "ambiguous" and not last:
            tied.append(journey)
            return
        teach(journey, trips)
        if missing:
            counts[missing] += 1
        else:
            matched(journey, trips)

    for journey in journeys(data):
        counts["journeys"] += 1
        counts["domestic"] += journey.domestic
        # A regional journey that reports nothing but its plan has nothing to add (three of four VBB journeys on 5.12.2026).
        # The Bahndaten's are still matched, to learn where their EVA numbers lie.
        if not rail and not told(journey):
            counts["planOnly"] += 1
            continue
        look_up(journey)
    for journey in tied:
        look_up(journey, last=True)
    return (
        found,
        {
            "journeys": counts["journeys"],
            "matched": counts["matched"],
            "unknownLine": counts["line"],
            "timesDoNotFit": counts["times"],
            "stationsDoNotFit": counts["stations"],
            "ambiguous": counts["ambiguous"],
            "domesticJourneys": counts["domestic"],
            "matchedDomestic": counts["matchedDomestic"],
            "planOnly": counts["planOnly"],
        },
        dict(named),
    )
