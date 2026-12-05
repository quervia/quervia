"""DELFI's SIRI ET Bahndaten as GTFS-Realtime trip updates for the release's DELFI trips.

The Mobilithek's GTFS-RT stream leaves out many trains that DELFI's SIRI ET Bahndaten report: on 5.12.2026 about 1,500 of
5,000 SIRI journeys had no trip update there, 430 of them late and 60 with cancellations. SIRI names neither DELFI's trip ids
nor its stops (`DatedVehicleJourneyRef` is train number, operator, first stop and time; stops come as EVA numbers or IFOPT), and
DELFI's trip_short_name rarely carries the train number (554 of 5,086 found that way). A journey is therefore matched by its line
name and its planned minutes: the DELFI trip of that line, running that service day, that has most of the journey's planned
arrival and departure minutes, and no other trip as many. That matched 4,197 of 5,132 journeys (82 %), 94 % of those with a
German stop; most others run abroad (see german), and 161 were too short to tell S-Bahn trips apart or matched two DELFI
trips with the very same times. Stops therefore break such ties: SIRI's IFOPT ids name DELFI's stations directly, and its EVA
numbers either sit in DELFI's IFOPT id (de:16073:8012222) or are learned from the journeys matched by times alone (the stop
each call lands on). Trips
that still tie on every planned minute and station are the same train listed twice, and all of them get the update. The stops
are then found by their planned minutes along the trip, in order."""

import collections
import csv
import gzip
import io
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
SHARE_TENTHS = 6
MIN_SHARED = 3
# Rail in GTFS and the extended route types: SIRI ET Bahndaten report regional and suburban trains only.
RAIL = re.compile(r"2|1\d\d")
WEEKDAYS = ("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday")
DAYS_KEPT = 3

Call = collections.namedtuple("Call", "arrival departure arrival_delay departure_delay cancelled stop", defaults=(None,))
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
                calls.append((times, text(call, "Cancellation") == "true", stop))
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
            )
            for times, cancelled, stop in calls
            if times["AimedArrivalTime"] or times["AimedDepartureTime"]
        ]
        if line and timed:
            found.append(Journey(day, line, cancelled_journey, timed, domestic))
    return found


class Lines:
    """Line name and service of the release's DELFI rail trips, their stations by stop sequence, the services' days, per service
    day an index of the running trips by line and hour, and the DELFI station of each EVA number seen so far."""

    def __init__(self):
        self.trips, self.calendar, self.exceptions, self.days = {}, {}, {}, collections.OrderedDict()
        self.stations, self.learned = {}, collections.defaultdict(collections.Counter)

    def station_of(self, stop):
        """The DELFI station a SIRI stop names: an IFOPT id directly, an EVA number as learned; None while unknown."""
        if not stop:
            return None
        if stop.startswith("de:"):
            return station(stop)
        seen = self.learned.get(stop)
        return seen.most_common(1)[0][0] if seen else None

    def learn(self, journey, trip, times):
        """Each call's EVA number is the station of the stop it lands on."""
        stations = self.stations.get(trip, ())
        for call, at in zip(journey.calls, placed(journey, times)):
            if at is not None and at < len(stations) and stations[at] and call.stop and not call.stop.startswith("de:"):
                self.learned[call.stop][stations[at]] += 1

    def __bool__(self):
        return bool(self.trips)

    def runs(self, service, day):
        exception = self.exceptions.get((service, day))
        if exception is not None:
            return exception
        rule = self.calendar.get(service)
        return bool(rule) and rule[0] <= day <= rule[1] and rule[2][day.weekday()] == "1"

    def running(self, day, planned):
        """line -> hour -> trips running on that day in that hour; a trip without planned minutes is left out."""
        if day not in self.days:
            index = collections.defaultdict(lambda: collections.defaultdict(list))
            for trip, (line, service) in self.trips.items():
                if self.runs(service, day):
                    times = planned(trip)
                    known = [minute for stop in times or () if stop for minute in (stop[0] // 60, stop[1] // 60)]
                    for hour in range(min(known) // 60, max(known) // 60 + 1) if known else ():
                        index[line][hour].append(trip)
            self.days[day] = index
            while len(self.days) > DAYS_KEPT:
                self.days.popitem(last=False)
        return self.days[day]


def read_lines(path):
    """The rail trips of a GTFS zip as Lines; an unreadable or incomplete zip gives none."""
    lines = Lines()
    try:
        with zipfile.ZipFile(path) as timetable:

            def rows(name):
                return csv.DictReader(io.TextIOWrapper(timetable.open(name), "utf-8-sig", newline=""))

            names = {
                route["route_id"]: sys.intern(line_name(route.get("route_short_name")))
                for route in rows("routes.txt")
                if RAIL.fullmatch(route.get("route_type") or "") and line_name(route.get("route_short_name"))
            }
            services = set()
            for trip in rows("trips.txt"):
                if trip["route_id"] in names:
                    services.add(sys.intern(trip["service_id"]))
                    lines.trips[trip["trip_id"]] = (names[trip["route_id"]], sys.intern(trip["service_id"]))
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
            read_stations(lines, timetable)
    except (OSError, KeyError, ValueError, zipfile.BadZipFile):
        return Lines()
    return lines


def read_stations(lines, timetable):
    """Each rail trip's station by stop sequence; a gap in the sequences stays None."""
    with timetable.open("stop_times.txt") as raw:
        rows = csv.reader(io.TextIOWrapper(raw, "utf-8-sig", newline=""))
        header = next(rows, [])
        if not {"trip_id", "stop_id", "stop_sequence"} <= set(header):
            return
        trip_column, stop_column, sequence_column = (header.index(name) for name in ("trip_id", "stop_id", "stop_sequence"))
        collected = collections.defaultdict(dict)
        for row in rows:
            if row[trip_column] in lines.trips:
                try:
                    collected[row[trip_column]][int(row[sequence_column])] = station(row[stop_column])
                except (ValueError, IndexError):
                    continue
    for trip, by_sequence in collected.items():
        lines.stations[trip] = tuple(by_sequence.get(sequence) for sequence in range(max(by_sequence) + 1))
    # Many DELFI stations of DB stops carry the EVA number in their IFOPT id (de:16073:8012222): known from the start.
    for key in {key for stations in lines.stations.values() for key in stations if key}:
        number = key.rsplit(":", 1)[-1]
        if german(number) and not number.startswith("de:"):
            lines.learned[number][key] += 1


def planned_minutes(times):
    return {minute for stop in times or () if stop for minute in (stop[0] // 60, stop[1] // 60)}


def match(journey, lines, planned, minutes=None):
    """The DELFI trips the journey is (one, or several listed twice in DELFI), or why there are none: "line", "times" or
    "ambiguous". minutes caches each trip's planned minutes across the journeys of one delivery."""
    minutes = {} if minutes is None else minutes
    by_hour = lines.running(journey.day, planned).get(journey.line)
    if not by_hour:
        return None, "line"
    aimed = {minute for call in journey.calls for minute in (call.arrival, call.departure) if minute is not None}
    candidates = {trip for hour in {minute // 60 for minute in aimed} for trip in by_hour.get(hour, ())}
    for trip in candidates - minutes.keys():
        minutes[trip] = planned_minutes(planned(trip))
    shared = {trip: len(aimed & minutes[trip]) for trip in candidates}
    needed = max(MIN_SHARED, (len(aimed) * SHARE_TENTHS + 9) // 10) if len(aimed) >= MIN_SHARED else len(aimed)
    fitting = [trip for trip, count in shared.items() if count >= needed]
    if not fitting:
        return None, "times"
    known = {lines.station_of(call.stop) for call in journey.calls} - {None}
    score = {trip: (shared[trip], len(known & set(lines.stations.get(trip, ())))) for trip in fitting}
    top = max(score.values())
    best = sorted(trip for trip in fitting if score[trip] == top)
    if len(best) == 1:
        return best, None

    def alike(trip):
        return (planned(trip), lines.stations.get(trip))

    if all(alike(trip) == alike(best[0]) for trip in best[1:]):
        return best, None
    return None, "ambiguous"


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
        elif (call.arrival_delay, call.departure_delay) != (None, None):
            stops.append(
                field(1, at)
                + (field(2, field(1, call.arrival_delay)) if call.arrival_delay is not None else b"")
                + (field(3, field(1, call.departure_delay)) if call.departure_delay is not None else b"")
            )
    if not stops:
        return None
    return entity_id + field(3, field(1, descriptor + field(4, 0)) + b"".join(field(2, stop) for stop in stops))


def trip_updates(data, lines, planned):
    """{trip: FeedEntity} for the delivery's journeys, and counts of how they fared. Journeys that tie are tried again once the
    others have taught their EVA numbers."""
    counts = collections.Counter(journeys=0, matched=0, line=0, times=0, ambiguous=0)
    found, minutes, tied = {}, {}, []

    def matched(journey, trips):
        counts["matched"] += 1
        counts["matchedDomestic"] += journey.domestic
        if len(trips) == 1:
            lines.learn(journey, trips[0], planned(trips[0]))
        for trip in trips:
            entity = trip_update(trip, journey, planned(trip))
            if entity:
                found[trip] = entity

    for journey in journeys(data):
        counts["journeys"] += 1
        counts["domestic"] += journey.domestic
        trips, missing = match(journey, lines, planned, minutes)
        if missing == "ambiguous":
            tied.append(journey)
        elif missing:
            counts[missing] += 1
        else:
            matched(journey, trips)
    for journey in tied:
        trips, missing = match(journey, lines, planned, minutes)
        if missing:
            counts[missing] += 1
        else:
            matched(journey, trips)
    return found, {
        "journeys": counts["journeys"],
        "matched": counts["matched"],
        "unknownLine": counts["line"],
        "timesDoNotFit": counts["times"],
        "ambiguous": counts["ambiguous"],
        "domesticJourneys": counts["domestic"],
        "matchedDomestic": counts["matchedDomestic"],
    }
