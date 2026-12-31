import functools
import gc
import gzip
import io
import itertools
import json
import re
import sys
import threading
import tracemalloc
import unittest
import zipfile
from datetime import datetime, timedelta
from pathlib import Path
from unittest import mock
from xml.sax.saxutils import escape

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import temporary
import traffic

NS = 'xmlns="http://datex2.eu/schema/2/2_0" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"'


def point(name, code, offset):
    return (
        f"<{name}><alertCLocation><alertCLocationName><values><value/></values></alertCLocationName>"
        f"<specificLocation>{code}</specificLocation></alertCLocation>"
        f"<offsetDistance><offsetDistance>{offset}</offsetDistance></offsetDistance></{name}>"
    )


def record(ident, head, tail, direction="positive", delay="221.0", length="1300", table="01", kind="queuingTraffic"):
    """One situation as Die Autobahn GmbH sends it (7.12.2026): every record has exactly this shape."""
    return f"""<situation id="{ident}" version="4"><situationRecord id="{ident}" version="4" xsi:type="AbnormalTraffic">
<probabilityOfOccurrence>certain</probabilityOfOccurrence>
<validity><validityStatus>definedByValidityTimeSpec</validityStatus>
<validityTimeSpecification><overallStartTime>2026-12-07T17:04:00+01:00</overallStartTime></validityTimeSpecification></validity>
<impact><delays><delayTimeValue>{delay}</delayTimeValue></delays></impact>
<groupOfLocations xsi:type="Linear"><alertCLinear xsi:type="AlertCMethod4Linear">
<alertCLocationCountryCode>D</alertCLocationCountryCode><alertCLocationTableNumber>{table}</alertCLocationTableNumber>
<alertCLocationTableVersion>22.0</alertCLocationTableVersion>
<alertCDirection><alertCDirectionCoded>{direction}</alertCDirectionCoded></alertCDirection>
{point("alertCMethod4PrimaryPointLocation", head[0], head[1])}{point("alertCMethod4SecondaryPointLocation", tail[0], tail[1])}
</alertCLinear></groupOfLocations>
<abnormalTrafficType>{kind}</abnormalTrafficType>{f"<queueLength>{length}</queueLength>" if length else ""}
</situationRecord></situation>"""


def publication(*records):
    return (
        f'<?xml version="1.0" encoding="UTF-8"?><d2LogicalModel {NS} modelBaseVersion="2"><exchange/>'
        f'<payloadPublication xsi:type="SituationPublication" lang="DE"><publicationTime>2026-12-07T17:13:00+01:00</publicationTime>'
        f"{''.join(records)}</payloadPublication></d2LogicalModel>"
    ).encode()


# A5 near Freiburg (positive: northwards) and A7 near Garlstorf with parking places in between, as in LCL 22.0.
POINTS = {
    "11573": [7.8109, 48.0497, 11572, 11574, "A5", "Schauinsland"],
    "11574": [7.81265, 48.0614, 11573, 11575, "A5", "Freiburg-Nord"],
    "11575": [7.7877, 48.1152, 11574, 11576, "A5", "Teningen"],
    "12362": [10.0797, 53.238, 54383, 54384, "A7", "Garlstorf"],
    "54384": [10.08755, 53.2533, 12362, 54385, "A7", "Utspann"],
    "54385": [10.0772, 53.29135, 54384, 12363, "A7", "Eichberg"],
}


def incidents(body, points, now, cities=()):
    """What is published at now (epoch seconds) of deliveries that arrive just then; cities as (fetched, body)."""
    national = traffic.read_incidents(body, points, now, national=True)
    return snapshot(national, now, [(fetched, traffic.read_incidents(city, points, now)) for fetched, city in cities])


def snapshot(national, now, cities=()):
    """What is published at now of these readings."""
    return json.loads(traffic.incidents_snapshot(national, now, cities))


class Mobilithek:
    """Stands in for realtime.fetch: one delivery per call until they run out, unchanged for a matching ETag; an exception is
    raised, and None is an unchanged one whatever was asked. The clock moves on by step after each round and stops the fetcher
    at the end."""

    def __init__(self, deliveries, start, step=60, rounds=None):
        self.deliveries, self.now, self.step = list(deliveries), start, step
        self.rounds = rounds or len(self.deliveries)
        self.asked, self.full, self.stopped = [], 0, threading.Event()

    def fetch(self, etag, url, *_, **__):
        self.asked.append(etag)
        index = min(len(self.asked), len(self.deliveries)) - 1
        delivery = self.deliveries[index]
        if isinstance(delivery, Exception):
            raise delivery
        if delivery is None:
            return None, etag
        # The same object again is the same delivery, whatever its place in the list.
        name = f'"{next(i for i, value in enumerate(self.deliveries) if value is delivery)}"'
        if etag == name:
            return None, etag
        self.full += 1
        return delivery, name

    def wait(self, _):
        self.each()
        self.now += self.step
        if len(self.asked) >= self.rounds:
            self.stopped.set()

    def run(self, fetcher, each=lambda: None):
        self.each = each
        with mock.patch.object(traffic.realtime, "fetch", self.fetch), mock.patch.object(self.stopped, "wait", self.wait):
            fetcher(self.stopped, lambda: self.now)


class JamsTest(unittest.TestCase):
    def test_a_jam_is_read_with_its_delay_length_kind_start_and_both_locations(self):
        [jam] = traffic.jams(publication(record("vi-avl.1", (11575, 1274), (11574, 0))))
        self.assertEqual(
            {
                "id": "vi-avl.1",
                "delay": 221,
                "length": 1300,
                "kind": "queuingTraffic",
                "since": "2026-12-07T17:04:00+01:00",
                "direction": "positive",
                "head": (11575, 1274),
                "tail": (11574, 0),
            },
            jam,
        )

    def test_records_of_another_table_or_without_location_or_delay_are_left_out(self):
        body = publication(
            record("other-table", (11575, 0), (11574, 0), table="02"),
            record("no-delay", (11575, 0), (11574, 0), delay=""),
            record("no-code", ("x", 0), (11574, 0)),
            record("kept", (11575, 0), (11574, 0), length=None),
        )
        self.assertEqual([("kept", None)], [(jam["id"], jam["length"]) for jam in traffic.jams(body)])

    def test_jams_are_placed_from_tail_to_head_in_either_direction_of_the_table(self):
        body = publication(
            record("north", (11575, 1274), (11574, 0)),
            # Southbound on the A7: from Eichberg past Utspann to Garlstorf, against the table's positive direction.
            record("south", (12362, 0), (54385, 1203), direction="negative", kind="stationaryTraffic"),
            # Named the wrong way round: still found by stepping the other way.
            record("swapped", (11575, 0), (11573, 0), direction="negative"),
            record("unknown", (11575, 0), (99999, 0)),
            # One location only: no direction to check a route against.
            record("single", (11575, 0), (11575, 300)),
        )
        value = traffic.snapshot(body, POINTS, 1234.0)
        self.assertEqual((1234.0, 2), (value["fetched"], value["unplaced"]))
        north, south, swapped = value["jams"]
        self.assertEqual([[7.81265, 48.0614], [7.7877, 48.1152]], north["points"])
        self.assertEqual(([0, 1274], "A5", "Freiburg-Nord", "Teningen"), (north["offsets"], north["road"], north["from"], north["to"]))
        self.assertEqual([[10.0772, 53.29135], [10.08755, 53.2533], [10.0797, 53.238]], south["points"])
        self.assertEqual(([1203, 0], "Eichberg", "Garlstorf"), (south["offsets"], south["from"], south["to"]))
        self.assertEqual(3, len(swapped["points"]))

    def test_a_publication_without_change_keeps_the_jams_and_renews_their_age_and_a_failure_is_noted(self):
        folder = temporary.folder(self)
        path = str(folder / "current.json")
        stopped = threading.Event()
        answers = iter([(publication(record("a", (11575, 0), (11574, 0))), "e1"), (None, "e1"), OSError("down")])

        def fetch(etag, *_, **__):
            answer = next(answers)
            if isinstance(answer, Exception):
                stopped.set()
                raise answer
            return answer

        # Each round reads the clock at its start, for the file and for the wait.
        clock = iter(range(10, 100))
        with mock.patch.object(traffic.realtime, "fetch", fetch), mock.patch.object(stopped, "wait", lambda _: stopped.is_set()):
            traffic.keep_fetching(path, POINTS, stopped, clock=lambda: next(clock))
        value = json.loads(Path(path).read_text())
        self.assertEqual((14, ["a"]), (value["fetched"], [jam["id"] for jam in value["jams"]]))
        self.assertEqual("OSError: down", Path(path + ".error").read_text())

    def test_a_clock_set_back_during_a_request_neither_renews_the_old_jams_nor_delays_the_next_request(self):
        path = str(temporary.folder(self) / "current.json")
        body, waits = publication(record("a", (11575, 0), (11574, 0))), []
        source = Mobilithek([body, None, body], 10_000)
        fetch, wait = source.fetch, source.wait

        def answer(etag, url, *_, **__):
            if len(source.asked) == 1:
                source.now -= 3600
            return fetch(etag, url)

        def waited(seconds):
            waits.append(seconds)
            written.append(json.loads(Path(path).read_text())["fetched"])
            wait(seconds)

        written = []
        source.fetch, source.wait = answer, waited
        source.run(lambda stopped, clock: traffic.keep_fetching(path, POINTS, stopped, clock))
        self.assertEqual([10_000, 10_000, 6520], written)
        self.assertEqual([None, '"0"', None], source.asked)
        self.assertLessEqual(max(waits), traffic.INTERVAL)


class IncidentsTest(unittest.TestCase):
    """The closures and notices of VIZ.NRW: an excerpt of its publication of 7.12.2026 with one situation of each kind."""

    def test_city_reports_fill_gaps_only_while_fresh_and_active(self):
        now = datetime.fromisoformat("2026-12-07T20:30:00+00:00").timestamp()

        def report(identifier, coordinates):
            return f"""<situation id="{identifier}"><situationRecord>
                <validity><validityStatus>active</validityStatus></validity>
                <groupOfLocations><linearExtension><linearExtended><gmlLineString>
                <srsName>WGS84</srsName><posList>{coordinates}</posList>
                </gmlLineString></linearExtended></linearExtension></groupOfLocations>
                <roadMaintenanceType>installationWork</roadMaintenanceType></situationRecord>
                <situationExtension><situationExtended><overallSituation><generalPublicComment>
                <comment><values><value>{identifier}</value></values></comment>
                </generalPublicComment></overallSituation></situationExtended></situationExtension>
                </situation>""".encode()

        national = report("national", "51 8 51 8.01")
        city = report("city", "52 8 52 8.01")
        feeds = [report("national", "53 8 53 8.01"), report("local", "51.0001 8 51 8.01"), city, report("copy", "52 8 52 8.01")]
        result = incidents(national, {}, now, [(now, body) for body in feeds])
        self.assertEqual(["national", "city"], [item["text"] for item in result["notices"]])
        self.assertEqual([[8, 52], [8.01, 52]], result["notices"][1]["points"])
        reverse = report("reverse", "51 8.0005 51 8")
        both = incidents(report("forward", "51 8 51 8.0005"), {}, now, [(now, reverse)])
        self.assertEqual(["forward", "reverse"], [item["id"] for item in both["notices"]])
        expired = incidents(national, {}, now, [(now - 300, city)])
        self.assertEqual(["national"], [item["text"] for item in expired["notices"]])
        last = incidents(national, {}, now, [(now - 299, city)])
        self.assertEqual(["national", "city"], [item["text"] for item in last["notices"]])

    def test_extended_linear_preserves_intermediate_points(self):
        body = b"""<situation id="works"><situationRecord><validity><validityStatus>active</validityStatus></validity>
            <constructionWorkType>constructionWork</constructionWorkType>
            <generalPublicComment><comment><values><value>Baustelle</value></values></comment></generalPublicComment>
            <groupOfLocations><linearExtension><extendedLinear><linearWithinLinearElement><linearElement>
            <startPointOfLinearElement><pointCoordinates><latitude>51</latitude><longitude>8</longitude></pointCoordinates></startPointOfLinearElement>
            <intermediatePointOnLinearElement><pointCoordinates><latitude>51.1</latitude><longitude>8.1</longitude></pointCoordinates></intermediatePointOnLinearElement>
            <endPointOfLinearElement><pointCoordinates><latitude>51</latitude><longitude>8.2</longitude></pointCoordinates></endPointOfLinearElement>
            </linearElement></linearWithinLinearElement></extendedLinear></linearExtension></groupOfLocations>
            </situationRecord></situation>"""
        [notice] = incidents(body, {}, 0)["notices"]
        self.assertEqual([[8, 51], [8.1, 51.1], [8.2, 51]], notice["points"])

    def test_a_linear_element_is_cut_to_the_section_its_report_names(self):
        def works(start, end, kinds=("DistanceFromLinearElementStart", "DistanceFromLinearElementStart")):
            return f"""<situation id="works" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"><situationRecord>
                <validity><validityStatus>active</validityStatus></validity>
                <roadMaintenanceType>roadworks</roadMaintenanceType>
                <generalPublicComment><comment><values><value>Baustelle</value></values></comment></generalPublicComment>
                <groupOfLocations><linearExtension><extendedLinear><linearWithinLinearElement><linearElement>
                <startPointOfLinearElement><pointCoordinates><latitude>51</latitude><longitude>9</longitude></pointCoordinates></startPointOfLinearElement>
                <intermediatePointOnLinearElement><pointCoordinates><latitude>51.001</latitude><longitude>9</longitude></pointCoordinates></intermediatePointOnLinearElement>
                <endPointOfLinearElement><pointCoordinates><latitude>51.002</latitude><longitude>9</longitude></pointCoordinates></endPointOfLinearElement>
                </linearElement>
                <fromPoint xsi:type="{kinds[0]}"><distanceAlong>{start}</distanceAlong></fromPoint>
                <toPoint xsi:type="{kinds[1]}"><distanceAlong>{end}</distanceAlong></toPoint>
                </linearWithinLinearElement></extendedLinear></linearExtension></groupOfLocations>
                </situationRecord></situation>""".encode()

        def points(body):
            [notice] = incidents(body, {}, 0)["notices"]
            return [[round(lon, 6), round(lat, 6)] for lon, lat in notice["points"]]

        # 111.2 m between the element's points, northwards.
        self.assertEqual([[9, 51.0005], [9, 51.001], [9, 51.0015]], points(works(55.6, 166.8)))
        self.assertEqual([[9, 51.0005], [9, 51.002]], points(works(55.6, 222.4))[::2])
        self.assertEqual([[9, 51], [9, 51.001], [9, 51.002]], points(works(0, 230)))
        whole = [[9, 51], [9, 51.001], [9, 51.002]]
        self.assertEqual(whole, points(works(0, 0, ("DistanceFromLinearElementStart", "DistanceFromLinearElementReferent"))))
        self.assertEqual(whole, points(works(300, 400)))

    def test_a_broken_city_delivery_is_noted_and_the_last_readable_one_kept(self):
        folder = temporary.folder(self)
        whole = gzip.compress(self.SAMPLE)
        start = datetime.fromisoformat("2026-12-07T20:30:00+00:00").timestamp()
        down = OSError("down")
        for case, broken, then, reason in (
            ("no XML", b"<html><body>Wartung", b"<html><body>Wartung", "ParseError"),
            ("no change named after it", b"<html><body>Wartung", None, "ValueError: unchanged though"),
            ("empty", b"", b"", "ParseError"),
            ("cut off", whole[: len(whole) // 2], whole[: len(whole) // 2], "EOFError"),
            ("no answer", down, down, "OSError: down"),
        ):
            with self.subTest(case):
                latest = {"city": None}
                source = Mobilithek([whole, broken, then], start)
                with mock.patch.object(traffic, "INCIDENTS_FILE", str(folder / "nrw.json")):
                    source.run(lambda stopped, clock, latest=latest: traffic.keep_fetching_city("city", self.A4, latest, stopped, clock))
                fetched, reading = latest["city"]
                self.assertEqual(start, fetched)
                self.assertEqual(2, len(snapshot(reading, start)["closures"]))
                self.assertTrue((folder / "nrw.json.city.error").read_text().startswith(reason))
                # After a broken delivery the next request asks for the whole publication again.
                self.assertEqual([None, '"0"', None], source.asked)

    def national(self, path, points, stopped, clock):
        """The fetcher of the national publication, without cities."""
        with (
            mock.patch.object(traffic.threading, "Thread") as thread,
            mock.patch.dict(traffic.os.environ, {"CITY_SUBSCRIPTIONS": ""}),
            mock.patch.object(traffic, "INCIDENTS_FILE", path),
        ):
            traffic.start_incidents(points, stopped)
        started = thread.call_args.kwargs
        started["target"](*started["args"], clock=clock, **started["kwargs"])

    def test_a_broken_national_delivery_leaves_the_file_as_it_was_until_the_next_good_one(self):
        path = temporary.folder(self) / "nrw.json"
        start = datetime.fromisoformat("2026-12-07T20:30:00+00:00").timestamp()
        written = []
        source = Mobilithek([self.SAMPLE, b"<broken", b"", OSError("down"), self.SAMPLE], start)
        source.run(
            lambda stopped, clock: self.national(str(path), self.A4, stopped, clock),
            lambda: written.append((json.loads(path.read_text())["fetched"] - start, Path(f"{path}.error").exists())),
        )
        self.assertEqual([(0, False), (0, True), (0, True), (0, True), (240, False)], written)

    ARRIVED = datetime.fromisoformat("2026-12-07T20:30:00+00:00")

    def closure(self, name, start, end):
        """A closure that holds from start to end, in hours after ARRIVED."""
        return f"""<situation id="{name}"><situationRecord><validity><validityStatus>definedByValidityTimeSpec</validityStatus>
            <validityTimeSpecification><overallStartTime>{(self.ARRIVED + timedelta(hours=start)).isoformat()}</overallStartTime>
            <overallEndTime>{(self.ARRIVED + timedelta(hours=end)).isoformat()}</overallEndTime></validityTimeSpecification></validity>
            <generalPublicComment><comment><values><value>{name}</value></values></comment></generalPublicComment>
            <groupOfLocations><linearExtension><linearLineStringExtension><gmlLineString><coordinates>8,51 8.001,51
            </coordinates></gmlLineString></linearLineStringExtension></linearExtension></groupOfLocations>
            <roadOrCarriagewayOrLaneManagementType>roadClosed</roadOrCarriagewayOrLaneManagementType></situationRecord></situation>"""

    def test_an_unchanged_delivery_still_brings_what_begins_and_drops_what_ends(self):
        """Read once a day at most: a closure that begins 15 days after the delivery arrived was not kept from its first reading."""
        names = {"now": (-5, 30), "soon": (50, 60), "later": (15 * 24, 16 * 24)}
        body = gzip.compress(publication(*(self.closure(name, *times) for name, times in names.items())))
        path = temporary.folder(self) / "nrw.json"
        seen = []
        source = Mobilithek([body], self.ARRIVED.timestamp(), step=3600, rounds=17 * 24)
        source.run(
            lambda stopped, clock: self.national(str(path), {}, stopped, clock),
            lambda: seen.append([item["text"] for item in json.loads(path.read_text())["closures"]]),
        )
        self.assertEqual([[name for name, (start, end) in names.items() if start <= hour < end] for hour in range(17 * 24)], seen)
        self.assertEqual(17, source.full)

    def test_no_change_named_to_a_full_request_does_not_renew_the_file(self):
        """The reading lacks what begins beyond its 14 days, so it must not pass for the whole delivery."""
        path = temporary.folder(self) / "nrw.json"
        written = []
        body = publication(self.closure("now", -5, 30))
        source = Mobilithek([body, None, body], self.ARRIVED.timestamp(), step=24 * 3600)
        source.run(
            lambda stopped, clock: self.national(str(path), {}, stopped, clock),
            lambda: written.append((json.loads(path.read_text())["fetched"] - source.now, Path(f"{path}.error").exists())),
        )
        self.assertEqual([None, None, None], source.asked)
        self.assertEqual([(0, False), (-24 * 3600, True), (0, False)], written)

    def test_a_clock_set_back_brings_back_what_had_ended(self):
        path = temporary.folder(self) / "nrw.json"
        body = publication(self.closure("short", -5, 1))
        seen = []
        # Read ten minutes after its end, then the clock is found half an hour fast.
        source = Mobilithek([body], self.ARRIVED.timestamp() + 70 * 60, step=-30 * 60, rounds=2)
        source.run(
            lambda stopped, clock: self.national(str(path), {}, stopped, clock),
            lambda: seen.append([item["text"] for item in json.loads(path.read_text())["closures"]]),
        )
        self.assertEqual([[], ["short"]], seen)

    def test_a_broken_delivery_is_not_held_until_the_next_one(self):
        down = OSError("down")
        folder = temporary.folder(self)
        # Released at once, not when the garbage collector happens to run.
        gc.disable()
        self.addCleanup(gc.enable)
        whole = publication(self.closure("a", -5, 30))
        packed = gzip.compress(whole)
        for read, broken in (
            (traffic.snapshot, whole[:-9]),
            (traffic.read_incidents, whole[:-9]),
            (traffic.read_incidents, whole.replace(b"</situation>", b"</x>")),
            (traffic.read_incidents, packed[:-9]),
            (traffic.read_incidents, packed),
        ):
            # The last one can be read, but would take too much.
            bound = 1 if broken is packed else traffic.MAX_KEPT
            with self.subTest(read=read.__name__, broken=broken[-9:]), mock.patch.object(traffic, "MAX_KEPT", bound):
                source, held = Mobilithek([broken, down, down], self.ARRIVED.timestamp()), []
                error = folder / "nrw.json.error"
                fetcher = functools.partial(traffic.keep_fetching, str(folder / "nrw.json"), {}, read=read)

                def look(source=source, held=held, error=error):
                    held.append((sys.getrefcount(source.deliveries[0]), error.exists() and error.read_text()))

                error.unlink(missing_ok=True)
                look()
                source.run(lambda *of, run=fetcher: run(*of), look)
                self.assertEqual(held[0][0:1] * 3, tuple(count for count, _ in held[1:]))
                self.assertNotIn("down", held[1][1])

    def test_a_city_closure_wins_over_its_notice_under_the_same_id(self):
        closed = self.SAMPLE.decode()
        closed = closed[closed.index("<situation ") : closed.index("</situation>") + len("</situation>")]
        closed = re.sub(r'<situation id="[^"]*"', '<situation id="same"', closed, count=1)
        kinds = "roadOrCarriagewayOrLaneManagementType>"
        notice = closed.replace(f"<{kinds}roadClosed</{kinds}", "<roadMaintenanceType>roadworks</roadMaintenanceType>")
        self.assertNotEqual(closed, notice)
        now = self.ARRIVED.timestamp()
        empty = self.SAMPLE[: self.SAMPLE.index(b"<situation ")] + self.SAMPLE[self.SAMPLE.rindex(b"</situation>") + 12 :]
        for order in ((notice, closed), (closed, notice)):
            city = empty.replace(b"</payloadPublication>", "".join(order).encode() + b"</payloadPublication>")
            found = incidents(empty, self.A4, now, [(now, city)])
            self.assertEqual((["same"], []), ([item["id"] for item in found["closures"]], found["notices"]))

    def test_a_text_shared_by_many_records_is_kept_once(self):
        record = """<situationRecord><validity><validityStatus>active</validityStatus></validity><groupOfLocations><linearExtension>
            <linearLineStringExtension><gmlLineString><coordinates>8,51 8.001,51</coordinates></gmlLineString></linearLineStringExtension>
            </linearExtension></groupOfLocations><roadMaintenanceType>roadworks</roadMaintenanceType></situationRecord>"""
        words = "x" * 65536
        shared = f"""<situationExtension><situationExtended><overallSituation><generalPublicComment><comment><values><value>{words}</value>
            </values></comment></generalPublicComment></overallSituation></situationExtended></situationExtension>"""
        body = f'<situation id="{words}">{record * 128}{shared}</situation>'.encode()
        tracemalloc.start()
        self.addCleanup(tracemalloc.stop)
        reading = traffic.read_incidents(body, {}, 0)
        self.assertLess(tracemalloc.get_traced_memory()[0], 1 << 20)
        [notice] = snapshot(reading, 0)["notices"]
        self.assertEqual((words, words), (notice["id"], notice["text"]))

    def test_a_delivery_that_would_take_too_much_memory_counts_as_broken(self):
        now = self.ARRIVED.timestamp()
        several = publication(*(self.closure(str(name), -5, 30) for name in range(50)))
        with mock.patch.object(traffic, "MAX_KEPT", 20_000), self.assertRaisesRegex(ValueError, "too much to keep"):
            traffic.read_incidents(several, {}, now)
        with mock.patch.object(traffic, "MAX_KEPT", 20_000), self.assertRaisesRegex(ValueError, "too much to keep"):
            traffic.read_incidents(publication(self.closure("x" * 20_000, -5, 30)), {}, now)
        # The bound on the tree is one for each situation, not for the delivery.
        padded = [self.closure(str(name), -5, 30) + f"<!-- {'-+' * 40_000} -->" for name in range(5)]
        with mock.patch.object(traffic, "MAX_TREE", 200_000):
            self.assertEqual(5, len(traffic.read_incidents(publication(*padded), {}, now)))
            with self.assertRaisesRegex(ValueError, "too large"):
                traffic.read_incidents(publication(self.closure("one", -5, 30).replace("one", "one" * 40_000)), {}, now)

    def test_a_reading_gives_what_reading_the_delivery_anew_at_any_time_within_the_horizon_gives(self):
        arrived = datetime.fromisoformat("2026-12-07T20:30:00+00:00").timestamp()
        kept = traffic.read_incidents(gzip.compress(self.SAMPLE), self.A4, arrived, national=True)
        found = set()
        for hour in range(14 * 24):
            now = arrived + hour * 3600
            value = snapshot(kept, now)
            self.assertEqual(incidents(self.SAMPLE, self.A4, now), value)
            found.add((len(value["closures"]), len(value["notices"]), value["unplaced"]))
        self.assertGreater(len(found), 3)

    def test_only_what_can_be_published_before_the_next_reading_is_kept(self):
        def kept(moment):
            return traffic.read_incidents(self.SAMPLE, self.A4, datetime.fromisoformat(moment).timestamp())

        # Years later only the accident is left: it is active and names no end.
        [[ramp, _]] = kept("2030-01-01T00:00:00+00:00")
        self.assertEqual([traffic.ALWAYS], list(ramp.windows))
        self.assertLess(len(kept("2026-10-01T00:00:00+00:00")), len(kept("2026-12-07T20:30:00+00:00")))

    def test_a_delivery_is_unpacked_while_it_is_read_up_to_the_limit_and_one_at_a_time(self):
        body = publication(record("a", (11575, 0), (11574, 0)))
        self.assertEqual(["a"], [jam["id"] for jam in traffic.jams(gzip.compress(body))])
        with mock.patch.object(traffic.realtime, "MAX_BYTES", len(body) - 1), self.assertRaisesRegex(ValueError, "too large"):
            traffic.read_incidents(gzip.compress(body), {}, 0)
        alone = []
        source = Mobilithek([body], 0)
        source.run(
            lambda stopped, clock: traffic.poll(
                "",
                stopped,
                lambda *_: alone.append(traffic.READING.locked()),
                lambda *_: None,
                str(temporary.folder(self) / "error"),
                clock,
            )
        )
        self.assertEqual([True], alone)

    SAMPLE = (Path(__file__).parent / "data" / "nrw_sample.xml").read_bytes()
    # The A4 between Reichshof/Bergneustadt and Gummersbach, westbound the negative direction.
    A4 = {
        "11132": [7.6459, 50.9732, 11131, None, "A4", "Reichshof/Bergneustadt"],
        "11131": [7.5236, 50.9729, None, 11132, "A4", "Gummersbach"],
    }

    def at(self, moment):
        return incidents(self.SAMPLE, self.A4, datetime.fromisoformat(moment).timestamp())

    def test_the_drawn_line_places_a_closure_with_its_directions_and_carriageway(self):
        """VIZ.NRW draws the closed road itself; codes and ends only name the junctions around it."""
        ends = """<tpegLinearLocation><tpegDirection>{}</tpegDirection>
            <to><pointCoordinates><latitude>51.02</latitude><longitude>8.03</longitude></pointCoordinates></to>
            <from><pointCoordinates><latitude>51.0</latitude><longitude>8.0</longitude></pointCoordinates></from></tpegLinearLocation>"""
        codes = """<alertCLinear><alertCLocationCountryCode>D</alertCLocationCountryCode><alertCLocationTableNumber>1</alertCLocationTableNumber>
            <alertCDirection><alertCDirectionCoded>positive</alertCDirectionCoded></alertCDirection>
            <alertCMethod4PrimaryPointLocation><alertCLocation><specificLocation>2</specificLocation></alertCLocation></alertCMethod4PrimaryPointLocation>
            <alertCMethod4SecondaryPointLocation><alertCLocation><specificLocation>1</specificLocation></alertCLocation></alertCMethod4SecondaryPointLocation>
            </alertCLinear>"""
        table = {"1": [8.0, 51.0, None, 2, "A7", "Nord"], "2": [8.05, 51.05, 1, None, "A7", "Süd"]}

        def closure(line, direction="unknown", carriageway=None, places=codes):
            position = f"<affectedCarriagewayAndLanes><carriageway>{carriageway}</carriageway></affectedCarriagewayAndLanes>"
            body = f"""<situation id="c"><situationRecord><validity><validityStatus>active</validityStatus></validity>
                <generalPublicComment><comment><values><value>Ausfahrt gesperrt</value></values></comment></generalPublicComment>
                <groupOfLocations>{f"<supplementaryPositionalDescription>{position}</supplementaryPositionalDescription>" if carriageway else ""}
                {ends.format(direction)}{places}<linearExtension><linearLineStringExtension><gmlLineString><coordinates>{line}</coordinates>
                </gmlLineString></linearLineStringExtension></linearExtension></groupOfLocations>
                <roadOrCarriagewayOrLaneManagementType>roadClosed</roadOrCarriagewayOrLaneManagementType></situationRecord></situation>"""
            [found] = incidents(body.encode(), table, datetime.fromisoformat("2026-12-07T20:30:00+00:00").timestamp())["closures"]
            return found

        drawn = "8.0,51.0 8.001,51.001\n 8.03,51.02"
        found = closure(drawn, carriageway="exitSlipRoad")
        self.assertEqual(([[8.0, 51.0], [8.001, 51.001], [8.03, 51.02]], "A7", True), (found["line"], found["road"], found["slip"]))
        # A gateway from before the line reads only these, so they stay what they were.
        self.assertEqual(([[8.0, 51.0], [8.05, 51.05]], [0, 0], "codes"), (found["points"], found["offsets"], found["placed"]))
        without_codes = closure(drawn, places="")
        self.assertEqual(([[8.0, 51.0], [8.03, 51.02]], "ends"), (without_codes["points"], without_codes["placed"]))
        self.assertNotIn("both", found)
        self.assertIs(False, closure(drawn, carriageway="mainCarriageway")["slip"])
        self.assertNotIn("slip", closure(drawn, carriageway="serviceRoad"))
        self.assertIs(True, closure(drawn, direction="bothWays")["both"])
        self.assertEqual([[8.0, 51.0], [8.001, 51.001]], closure("8.0,51.0 8.001,51.001")["line"])
        # Two points far apart may cut across a winding road.
        for unusable in (
            "8.0,51.0 8.03,51.02",
            "",
            "8.0,51.0",
            "8.0,51.0 8.0,51.0",
            "8.0,51.0 x,51.02",
            "8.0 51.0 8.1 51.1",
            "8.0,51.0 8.0,151.0",
        ):
            with self.subTest(line=unusable):
                self.assertNotIn("line", closure(unusable))

        # Drawn against the ends it names, as 7 of 1000 reports were on 25.12.2026: nobody can tell which direction is meant.
        self.assertIs(True, closure("8.03,51.02 8.02,51.01 8.0,51.0")["both"])
        self.assertIs(True, closure("8.0012,51.0012 8.0010,51.0010", places="")["both"])

    def test_what_holds_now_is_a_closure_or_a_notice_with_its_text_and_line_in_the_direction_of_travel(self):
        found = self.at("2026-12-07T20:30:00+00:00")
        a4, a57 = found["closures"]
        self.assertEqual(("A4", "roadClosed"), (a4["road"], a4["kind"]))
        self.assertEqual(
            "A4 Olpe Richtung Köln, zwischen Reichshof/Bergneustadt und Gummersbach, Baustelle, Richtungsfahrbahn gesperrt, "
            "bis 18.12.2026 10:00 Uhr",
            a4["text"],
        )
        # Placed by its location codes, from the start of the closure to its end.
        self.assertEqual(([[7.6459, 50.9732], [7.5236, 50.9729]], [0, 0]), (a4["points"], a4["offsets"]))
        # Only TPEG coordinates: from its start to its end, the road read from its text.
        self.assertEqual("A57", a57["road"])
        self.assertTrue(a57["text"].startswith("A57 Richtung Krefeld, zwischen Kreuz Köln-Nord und Köln-Chorweiler"))
        self.assertEqual(2, len(a57["points"]))
        # Lane closures only: a notice of its roadworks, placed by TPEG since the table here lacks its codes.
        [a1] = found["notices"]
        self.assertEqual(("A1", "resurfacingWork"), (a1["road"], a1["kind"]))
        # The accident closes a ramp named only as a point: no line a route could be checked against.
        self.assertEqual(1, found["unplaced"])
        # Suspended, planned for later and a jam (from the motorway feed with its delay) are left out.
        self.assertNotIn("L70", json.dumps(found))
        self.assertNotIn("A31", json.dumps(found))
        self.assertNotIn("Stau", json.dumps(found))

    def test_construction_and_non_motorway_queues_reach_the_route_as_notices(self):
        now = datetime.fromisoformat("2026-12-07T20:30:00+00:00").timestamp()
        works = self.SAMPLE.replace(b"roadMaintenanceType", b"constructionWorkType").replace(b"resurfacingWork", b"constructionWork")
        [notice] = incidents(works, {}, now)["notices"]
        self.assertEqual("constructionWork", notice["kind"])
        queue = works.replace(b"constructionWorkType", b"abnormalTrafficType").replace(b"constructionWork", b"queuingTraffic")
        self.assertEqual([], incidents(queue, {}, now)["notices"])
        [notice] = incidents(queue.replace(b"A1 ", b"B1 "), {}, now)["notices"]
        self.assertEqual(("B1", "queuingTraffic"), (notice["road"], notice["kind"]))
        [notice] = incidents(queue.replace(b"A1 ", b"B 56n "), {}, now)["notices"]
        self.assertEqual("queuingTraffic", notice["kind"])

    def test_a_report_published_under_several_situations_is_listed_once(self):
        body = self.SAMPLE.decode()
        start = body.index("<situation ")
        end = body.index("</situation>", start) + len("</situation>")
        copy = re.sub(r'id="[^"]*"', 'id="copy"', body[start:end], count=1)
        doubled = (body[:end] + copy + body[end:]).encode()
        now = datetime.fromisoformat("2026-12-07T20:30:00+00:00").timestamp()
        self.assertEqual(incidents(self.SAMPLE, self.A4, now), incidents(doubled, self.A4, now))
        # A city's report under the copy's id is the same report, wherever the city places it.
        moved = re.sub(r"<(latitude|longitude)>(\d+)", r"<\1>1", copy)
        city = (body[:start] + moved + body[body.rindex("</situation>") + len("</situation>") :]).encode()
        once = incidents(self.SAMPLE, {}, now)
        self.assertEqual(once, incidents(doubled, {}, now, [(now, city)]))
        self.assertEqual(len(once["closures"]) + 1, len(incidents(self.SAMPLE, {}, now, [(now, city)])["closures"]))

    def test_a_closure_planned_for_later_holds_in_its_time_and_one_over_is_gone(self):
        found = self.at("2026-12-08T19:30:00+00:00")
        self.assertEqual(["A4", "L70"], [closure["road"] for closure in found["closures"]])
        self.assertEqual([], found["notices"])
        # Both are over by the time the A4 reopens.
        self.assertEqual([], self.at("2026-12-18T09:30:00+00:00")["closures"])

    def test_a_time_without_offset_counts_as_utc_and_hours_of_the_day_are_not_taken_to_hold_all_day(self):
        def record(period):
            return traffic.ET.fromstring(
                f"<situationRecord><validity><validityStatus>definedByValidityTimeSpec</validityStatus><validityTimeSpecification>"
                f"<overallStartTime>2026-12-07T18:00:00</overallStartTime><validPeriod>{period}</validPeriod>"
                f"</validityTimeSpecification></validity></situationRecord>"
            )

        now = datetime.fromisoformat("2026-12-07T20:30:00+00:00").timestamp()

        def holds(record):
            return any(since <= now < until for since, until in traffic.windows(record))

        self.assertTrue(holds(record("<startOfPeriod>2026-12-07T19:00:00</startOfPeriod>")))
        self.assertFalse(holds(record("<startOfPeriod>2026-12-07T21:00:00</startOfPeriod>")))
        nightly = "<recurringTimePeriodOfDay><startTimeOfPeriod>20:00:00</startTimeOfPeriod></recurringTimePeriodOfDay>"
        self.assertFalse(holds(record(nightly)))

    def test_the_fetcher_writes_them_with_the_time_of_the_publication(self):
        value = incidents(self.SAMPLE, self.A4, datetime.fromisoformat("2026-12-07T20:30:00+00:00").timestamp())
        self.assertEqual((2, 1), (len(value["closures"]), len(value["notices"])))
        self.assertEqual(datetime.fromisoformat("2026-12-07T20:30:00+00:00").timestamp(), value["fetched"])


def comments(**texts):
    """NRW's texts by their sort: name (roadworksName) and sort (roadworksType)."""
    kinds = {"name": "roadworksName", "sort": "roadworksType"}
    return "".join(
        f"""<generalPublicComment><comment><values><value lang="de">{escape(value)}</value></values></comment><commentExtension>
        <commentExtended><commentType2>{kinds[sort]}</commentType2></commentExtended></commentExtension></generalPublicComment>"""
        for sort, value in texts.items()
        if value
    )


def nrw_record(
    ident,
    line,
    inner,
    relative="",
    road="K9",
    start="2026-10-25T23:00:00Z",
    end="2027-01-29T22:59:00Z",
    written=None,
    status="definedByValidityTimeSpec",
    more_times="",
):
    places = " ".join(f"{lat} {lon}" for lon, lat in line)
    direction = f"<directionRelativeOnLinearSection>{relative}</directionRelativeOnLinearSection>" if relative else ""
    return f"""<situationRecord id="{ident}"><situationRecordVersionTime>{written or "2026-12-15T07:47:59Z"}</situationRecordVersionTime>
        <validity><validityStatus>{status}</validityStatus><validityTimeSpecification>
        <overallStartTime>{start}</overallStartTime><overallEndTime>{end}</overallEndTime>{more_times}</validityTimeSpecification></validity>{inner}
        <groupOfLocations><supplementaryPositionalDescription><affectedCarriagewayAndLanes><carriageway>mainCarriageway</carriageway>
        </affectedCarriagewayAndLanes></supplementaryPositionalDescription><linearExtension><linearExtended><gmlLineString>
        <srsName>WGS84</srsName><posList>{places}</posList><roadInformation><roadNumber>{road}</roadNumber>{direction}</roadInformation>
        </gmlLineString></linearExtended></linearExtension></groupOfLocations></situationRecord>"""


ROUTE = [[8.0861, 51.556], [8.0801, 51.552], [8.0722, 51.5471]]


def site(name="Meiningser Weg", layout="0 + 0", lanes="xx", shut=("LOC", "OPP"), line=ROUTE, ident="NRW/1", sort=None, other=None, **more):
    """A main record of NRW's works with the records it causes: shut names the directions given as closed, other what the one for
    the other direction says differently."""
    impact = f"""<impact><impactExtension><impactExtended><laneStatusCoded>{lanes}</laneStatusCoded></impactExtended>
        </impactExtension></impact>"""
    main = f"""{impact if lanes else ""}{comments(name=name, sort=sort)}<roadworksExtension><roadworksExtended>
        {f"<roadworksLayout>{layout}</roadworksLayout>" if layout else ""}</roadworksExtended></roadworksExtension>
        <roadMaintenanceType>other</roadMaintenanceType>"""
    caused = f"""<cause><managedCause id="{ident}"/></cause>
        <roadOrCarriagewayOrLaneManagementType>roadClosed</roadOrCarriagewayOrLaneManagementType>"""
    closing = [
        nrw_record(f"{ident}-{way}", line if way == "LOC" else line[::-1], caused, **more, **((other or {}) if way == "OPP" else {}))
        for way in shut
    ]
    return "".join((nrw_record(ident, line, main, **more), *closing))


def nrw_situation(*sites, whole=None):
    overall = f"<situationExtension><situationExtended><overallSituation>{comments(name=whole)}</overallSituation></situationExtended></situationExtension>"
    return f'<situation id="239653">{"".join(sites)}{overall if whole else ""}</situation>'


class RoadworksTest(unittest.TestCase):
    """The works off the motorways in NRW, whose records are cut down from its publication of 30.12.2026."""

    NOW = datetime.fromisoformat("2026-12-30T17:00:00+00:00").timestamp()
    NOTHING = b"<publication/>"

    def published(self, *situations, national=NOTHING, cities=(), now=NOW, points=None):
        body = f"<publication>{''.join(situations)}</publication>".encode()
        others = [(now, traffic.read_incidents(city, {}, now)) for city in cities]
        whole = traffic.read_incidents(national, points or {}, now, national=True)
        return json.loads(traffic.incidents_snapshot(whole, now, others, [(now, traffic.read_roadworks(body, now))]))

    def sort(self, *sites, **more):
        """Whether the works are published as "closure", "notice" or not at all."""
        result = self.published(nrw_situation(*sites, **more))
        self.assertLessEqual(len(result["closures"]) + len(result["notices"]), 1)
        return "closure" if result["closures"] else "notice" if result["notices"] else None

    def test_a_road_without_a_lane_left_is_closed_in_the_directions_given(self):
        [closure] = self.published(nrw_situation(site("Meiningser Weg (K 9) in Soest: Vollsperrung wg. Hausanschlüssen")))["closures"]
        self.assertEqual(
            {
                "id": "NRW/1",
                "road": "K9",
                "kind": "roadClosed",
                "text": "Meiningser Weg (K 9) in Soest: Vollsperrung wg. Hausanschlüssen",
                "points": ROUTE,
                "offsets": [0, 0],
                "placed": "line",
                "line": ROUTE,
                "both": True,
                "slip": False,
            },
            closure,
        )
        for case, shut, relative, name, line, both in (
            ("one direction", ("LOC",), "", "Weg", ROUTE, None),
            ("the other direction", ("OPP",), "", "Weg", ROUTE[::-1], None),
            ("one, marked as both", ("LOC",), "both", "Weg", ROUTE, True),
        ):
            with self.subTest(case):
                [closure] = self.published(nrw_situation(site(name, shut=shut, relative=relative)))["closures"]
                self.assertEqual((line, both), (closure["line"], closure.get("both")))

    def test_a_road_given_as_closed_with_a_lane_left_is_a_notice(self):
        self.assertEqual("notice", self.sort(site("Poststraße", "1n + 0", "ux", ("LOC",))))
        self.assertEqual("notice", self.sort(site("Escher Straße halbseitige Sperrung", None, "ux", ("LOC",))))
        # Standard plan for one closed direction of three lanes; the lanes alone do not tell more.
        self.assertEqual("notice", self.sort(site("L903, Oberbauerneuerung", "B I/15")))
        self.assertEqual("closure", self.sort(site("L891, Schwelm - Vollsperrung infolge Bergschaden", "B I/15")))
        # The text and the lanes contradict each other.
        self.assertEqual("notice", self.sort(site("Vollsperrung des Brückenbauwerkes", "1 + 1", "uo", ())))
        self.assertEqual("notice", self.sort(site("Vollsperrung Rümmecketal", "1 + 0", "wx", ())))
        self.assertEqual("notice", self.sort(site("Vollsperrung Hafenstraße", None, "uo", ())))
        self.assertEqual("notice", self.sort(site("Vollsperrung Hafenstraße", None, "wx")))
        self.assertEqual("notice", self.sort(site("Vollsperrung Hafenstraße", "0 + 1", None, ())))
        self.assertEqual("notice", self.sort(site("Erneuerung einer Wasserleitung", shut=())))

    def test_a_time_that_cannot_be_read_closes_no_road(self):
        period = "<validPeriod><startOfPeriod>2026-12-01T00:00:00Z</startOfPeriod><endOfPeriod>{}</endOfPeriod></validPeriod>"
        for case, more, expected in (
            ("a period", {"more_times": period.format("2027-01-20T00:00:00Z")}, "closure"),
            ("no end of the period", {"more_times": period.format("20.01.2027")}, "notice"),
            ("no end", {"end": "29.01.2027"}, "notice"),
            ("no end of a road called closed", {"name": "Meiningser Weg, Vollsperrung", "end": "29.01.2027"}, "notice"),
            ("no end of the direction closed", {"shut": ("OPP",), "other": {"end": "29.01.2027"}}, "notice"),
            ("no end of one of two directions", {"other": {"end": "29.01.2027"}}, "notice"),
        ):
            with self.subTest(case):
                self.assertEqual(expected, self.sort(site(**more)))
        # The measure as a whole names the closure for a time of its own.
        for end, expected in (("2027-01-29T22:59:00Z", "closure"), ("29.01.2027", "notice")):
            with self.subTest(end):
                held = f"""<overallSituation><validity><validityStatus>definedByValidityTimeSpec</validityStatus><validityTimeSpecification>
                    <overallStartTime>2026-10-25T23:00:00Z</overallStartTime><overallEndTime>{end}</overallEndTime>
                    </validityTimeSpecification></validity>"""
                measure = nrw_situation(site(), whole="Meiningser Weg, Vollsperrung").replace("<overallSituation>", held)
                found = self.published(measure)
                self.assertEqual([expected == "closure", expected == "notice"], [len(found[key]) == 1 for key in ("closures", "notices")])

    def test_a_second_value_of_a_comment_takes_the_closure_back(self):
        second = nrw_situation(site("Hauptstraße, Vollsperrung")).replace(
            "</value></values>", "</value><value>Northbound only</value></values>"
        )
        self.assertEqual([], self.published(second)["closures"])
        self.assertEqual(["Hauptstraße, Vollsperrung, Northbound only"], [item["text"] for item in self.published(second)["notices"]])

    def test_a_text_closes_nothing_without_a_direction_given_as_closed_or_all_lanes_gone(self):
        for case, layout, lanes, shut, expected in (
            ("text alone", None, None, (), "notice"),
            ("a direction given", None, None, ("LOC",), "closure"),
            ("no lane in the layout", "0 + 0", None, (), "closure"),
            ("every lane closed", None, "xx", (), "closure"),
        ):
            with self.subTest(case):
                self.assertEqual(expected, self.sort(site("Große Straße, Vollsperrung", layout, lanes, shut)))

    def test_only_words_known_to_mean_the_whole_road_close_it(self):
        for name in (
            "Vollsperrung",
            "Große Straße, Vollsperrung",
            "Vollsperrung der K9",
            "vsp. Lannerstraße",
            "Rheinberger Straße 1. BA Vollsperrung",
            "Vollsperrung Alte Linner Straße",
            "Meiningser Weg (K 9) in Soest: Vollsperrung wg. Wasserhausanschlüsse neu verlegen für die Stadtwerke Soest",
            "Vollsperrung der Bennauerstraße aufgrund von Gas-, Wasser- und Stromleitungsbau",
            "L 427 / Velbert, Erneuerung der Fahrbahn unter Vollsperrung, Bauabschnitt 7",
            "L193 Abs.8, Ersatzneubau, Vollsperrung",
            "Vollsperrung Körnerstraße Steinhagen",
        ):
            with self.subTest(name):
                self.assertEqual("closure", self.sort(site(name)))
        for name in (
            # Not any more, not yet or perhaps.
            "Vollsperrung entfällt",
            "K9: Vollsperrung aufgehoben",
            "Aufhebung der Vollsperrung",
            "Vollsperrung beendet",
            "K9, keine Vollsperrung",
            "Kanalbau ohne Vollsperrung",
            "Vorankündigung K9: Vollsperrung",
            "Mögliche Vollsperrung",
            "Vollsperrung bei Bedarf",
            "Ab Montag: Vollsperrung",
            # Not always.
            "Vollsperrung nur von 22 bis 5 Uhr",
            "Vollsperrung nachts",
            "Vollsperrung wegen Kanalbau Mittwochs",
            "Vollsperrung wegen Kanalbau 22-5",
            "Vollsperrung am Wochenende",
            "Vollsperrung in den Ferien",
            "Vollsperrung vom 3. bis 5. Januar",
            "Hauptstraße unter kurzzeitiger Vollsperrung",
            "K 9 (22–6 h): Vollsperrung",
            "Sa + So: Vollsperrung Hauptstraße",
            "Hauptstraße, in den Ferien: Vollsperrung",
            "Hauptstraße, zeitw. Vollsperrung",
            "Hauptstraße, 02.01.2027: Vollsperrung",
            "Hauptstraße, Vollsperrung 1x wöchentl.",
            # Not for everyone.
            "Hauptstraße, für Lastkraftwagen: Vollsperrung",
            "Hauptstraße, >3500 kg: Vollsperrung",
            "Hauptstraße, Linksabbieger: Vollsperrung",
            "Hauptstraße, Vollsperrung (Pkw frei)",
            "Vollsperrung nur für Radfahrer",
            "Vollsperrung für Schwerlastverkehr",
            "Vollsperrung für Lkw",
            "Vollsperrung für Fahrzeuge über 3,5 t",
            "Vollsperrung, Anlieger frei",
            "Vollsperrung außer Linienbusse",
            "Vollsperrung für den Busverkehr",
            "Vollsperrung für Durchgangsverkehr",
            # Not everywhere.
            "Teil- und Vollsperrungen an der Heerstraße",
            "Teil und Vollsperrung Sternbuschweg",
            "Halbseitige Sperrung, Vollsperrung Langenberger Weg",
            "Kanalbau unter abschnittsweiser Vollsperrung",
            "Vollsperrungen (in 3 Bauabschnitten nacheinander)",
            "Vollsperrung Gartzenweg in 50 m Abschnitten",
            "Vollsperrung Boserother Str. als Wanderbaustelle",
            "Vollsperrung wegen Kanalbau Südseite",
            "Vollsperrung der linken Spur",
            "Vollsperrung zwischen Hausnummer 3 und 5",
            "Vollsperrung Hauptstraße, 1 Spur je Ri.",
            "Hauptstraße (Einbanstraße): Vollsperrung",
            "Vollsperrung Einbahnstraße",
            "Hauptstraße, Vollsperrung einer Fahrbahn",
            "Hauptstraße, Vollsperrung der Fahrbahn Köln",
            # Something else than the road.
            "Hauptstraße, Veloroute: Vollsperrung",
            "Vollsperrung Hauptstraße-Radweg",
            "Vollsperrung Fahrradstraße",
            "Vollsperrung Fußgängerüberweg",
            "Vollsperrung Rettungstreppe Hauptstraße",
            # A place not known as one is not told from such words.
            "DB-Brücke Dollendorf, Ersatzneubau, Vollsperrung",
            "Vollsperrung der Auffahrt",
            "Vollsperrung Einfahrt Hochstraße",
            "Vollsperrung Parkplatz An der Steinert",
            "Vollsperrung des Radwegs",
            "Vollsperrung Radweg K9",
            "Radweg an der K9: Vollsperrung",
            "Bürgersteig Hauptstraße: Vollsperrung",
            "Vollsperrung der Treppe",
            "Vollsperrung Nebenstraße",
            # Only one direction, which the text does not tell for sure.
            "Vollsperrung nur stadteinwärts",
            "Vollsperrung stadtauswärts",
            "Vollsperrung, Fahrtrichtung Ladbergen",
            "Vollsperrung Richtung Soest",
            "Vollsperrung der rheinseitigen Röhre",
            "Karl-Carstens-Ring (FR Alkenrath), Vollsperrung",
            "Hauptstraße (Ri. Köln): Vollsperrung",
            "Hauptstraße (stadtausw.): Vollsperrung",
            "B9, Rtg. Bonn: Vollsperrung",
            "Hauptstraße -> Köln, Vollsperrung",
            "Vollsperrung Hauptstraße Köln-Richtung Bonn",
            "Innerer Ring, Vollsperrung",
            # Of two closures it is not known which one is meant.
            "Vollsperrung Moselstraße, Vollsperrung Lessingstraße",
            # No word for a closure of the whole road, but one of something else.
            "Hauptstraße, Sperrung der Einfahrt",
            "Hauptstraße, Sperrung für Radfahrer",
            "Dollendorf, absolute Halteverbote Heisterbacher Straße",
            "L 402, Rodungsarbeiten",
            "Hauptstraße, Vorarbeiten",
            "K9, Neubau Radweg",
            "Gehweg Hauptstraße",
            # No road named.
            "Kanalbau",
            "Herstellung einer Freitreppe Uferbereich",
            "Hauptstraße, Traglast der Brücke beschränkt",
            "Hauptstraße, befahrbar",
            "Hauptstraße, Durchfahrt für Pkw gestattet",
            "Hauptstraße, Gewichtsbeschränkung 3500 kg",
            "Hauptstraße, Baustellenampel",
            "Hauptstraße, Durchfahrt mit Ampelregelung",
            "Hauptstraße, Markierung der Linksabbieger",
            "K9, Einrichtungsverkehr",
            "K9, LSA-Betrieb",
            "Hauptstraße: Gehwegsanierung",
        ):
            for relative in ("", "both"):
                with self.subTest(name, relative=relative):
                    self.assertEqual("notice", self.sort(site(name, relative=relative)))
            with self.subTest(name, lanes="not given"):
                self.assertEqual("notice", self.sort(site(name, None, None)))

    def test_what_restricts_a_closure_counts_from_every_text(self):
        half = "Hauptstraße, halbseitige Sperrung"
        second = site("Kirchweg", "1n + 0", "ux", ("LOC",), ident="NRW/2", line=[[lon + 0.02, lat] for lon, lat in ROUTE])
        for name in ("Hauptstraße, Vollsperrung", "Hauptstraße"):
            for case, sort, whole, expected in (
                ("nothing against it", "Straßenbau", "Hauptstraße, Kanalbau", ["NRW/1"]),
                ("office of the authority", "Straßenbau", "L39 Viersen - Straßen.NRW RNL Mönchengladbach", ["NRW/1"]),
                ("kind of works", "Halbseitige Sperrung", "Hauptstraße, Kanalbau", []),
                ("name of the measure", "Straßenbau", half, []),
            ):
                with self.subTest(case, name=name):
                    result = self.published(nrw_situation(site(name, sort=sort), second, whole=whole))
                    self.assertEqual(expected, [item["id"] for item in result["closures"]])
                    self.assertEqual("closure" if expected else "notice", self.sort(site(name, sort=sort), whole=whole))

    def test_a_record_counts_only_for_the_time_it_holds_itself(self):
        exception = "<exceptionPeriod><startOfPeriod>2026-12-30T{}:00:00Z</startOfPeriod><endOfPeriod>2026-12-30T18:00:00Z</endOfPeriod></exceptionPeriod>"
        for case, other in (
            ("suspended", {"status": "suspended"}),
            ("excepted", {"more_times": exception.format(16)}),
            ("without a time it can be read by", {"status": "planned"}),
        ):
            for relative in ("", "both"):
                with self.subTest(case, relative=relative):
                    [closure] = self.published(nrw_situation(site(other=other, relative=relative)))["closures"]
                    self.assertEqual((ROUTE, None), (closure["line"], closure.get("both")))
            with self.subTest(case, direction="the only one"):
                self.assertEqual("notice", self.sort(site("K9, Vollsperrung", shut=("OPP",), other=other)))
        # The site's own time: an exception from 16 to 18 h, seen at 17 h, and one that is over.
        self.assertIsNone(self.sort(site(more_times=exception.format(16))))
        early = exception.replace("T18", "T16").format(12)
        self.assertEqual("closure", self.sort(site(more_times=early)))
        # On which days it recurs is not read.
        recurring = early.replace("</exceptionPeriod>", "<recurringDayWeekMonthPeriod/></exceptionPeriod>")
        self.assertIsNone(self.sort(site(more_times=recurring)))
        # The measure is suspended, so its name says nothing.
        validity = "<overallSituation><validity><validityStatus>suspended</validityStatus></validity>"
        works = nrw_situation(site("Meiningser Weg", None, None, ("LOC",)), whole="Vollsperrung")
        self.assertEqual(1, len(self.published(works)["closures"]))
        self.assertEqual([], self.published(works.replace("<overallSituation>", validity))["closures"])

    def test_works_that_do_not_concern_a_car_are_left_out(self):
        self.assertIsNone(self.sort(site("Rheinbrücke Gewichtsbeschränkung (30t)", "1n + 1n", "uo", ())))
        self.assertIsNone(self.sort(site("Lkw Sperrung K36", None, "uo", ())))
        self.assertIsNone(self.sort(site("L 721; Fahrbahnsanierung; Winterpause", None, "uo", ())))
        self.assertIsNone(self.sort(site("L 677 / Holzwickede", None, None, ()), whole="Neubau Ortsumgehung In Planung"))
        self.assertEqual("notice", self.sort(site("Kiesbergtunnel, Ablastung 3,5t", None, "xu2ox", ())))

    def test_a_placeholder_for_the_end_closes_only_what_the_text_calls_closed_and_was_written_lately(self):
        lasting = {"start": "2025-09-30T22:00:00Z", "end": "2036-07-31T21:59:00Z"}
        for case, name, written, expected in (
            ("only the lanes", "Brücke Friedrichshammer", "2026-11-01T00:00:00Z", "notice"),
            ("text, lately", "Vollsperrung Brückenstraße", "2026-11-01T00:00:00Z", "closure"),
            ("text, long ago", "Vollsperrung Brückenstraße", "2024-11-01T00:00:00Z", "notice"),
        ):
            with self.subTest(case):
                self.assertEqual(expected, self.sort(site(name, written=written, **lasting)))
        # A programme for the year, entered from New Year to New Year's Eve in German time.
        year = {"start": "2025-12-31T23:00:00Z", "end": "2026-12-31T22:59:00Z", "written": "2026-01-10T00:00:00Z"}
        self.assertEqual("notice", self.sort(site("K 23, Grunderneuerung", **year)))
        self.assertEqual("closure", self.sort(site("K 23, Vollsperrung", **year)))

    def test_each_site_of_a_measure_is_listed_and_a_short_name_completed(self):
        other = [[lon + 0.02, lat] for lon, lat in ROUTE]
        [first, second] = self.published(
            nrw_situation(
                site("Vollsperrung", sort="Kanalarbeiten"),
                site("Victoriastraße", ident="NRW/2", line=other, sort="Sonstiges"),
                whole="Kanalerneuerung Hauptstraße",
            )
        )["closures"]
        self.assertEqual(("NRW/1", "Vollsperrung, Kanalarbeiten"), (first["id"], first["text"]))
        [only] = self.published(nrw_situation(site("Vollsperrung", sort="Kanalarbeiten"), whole="Kanalerneuerung Hauptstraße"))["closures"]
        self.assertEqual("Vollsperrung, Kanalerneuerung Hauptstraße", only["text"])
        self.assertEqual(("NRW/2", "Victoriastraße"), (second["id"], second["text"]))
        # The measure says what its only site does not.
        long_name = "Straßenausbau Steinmetzstraße, 2. Bauabschnitt"
        [closure] = self.published(nrw_situation(site(long_name), whole="Vollsperrung Steinmetzstraße"))["closures"]
        self.assertEqual("Vollsperrung Steinmetzstraße", closure["text"])

    def test_the_name_of_the_measure_closes_and_names_no_other_site(self):
        other = [[lon + 0.02, lat] for lon, lat in ROUTE]

        def texts(*sites, whole):
            result = self.published(nrw_situation(*sites, whole=whole))
            return [[item["text"] for item in result[key]] for key in ("closures", "notices")]

        # Without a name of its own that of the measure is shown, but it closes nothing.
        k9 = {"layout": None, "lanes": None, "shut": ("LOC",), "sort": "Kanalarbeiten"}
        l12 = site("Vollsperrung L12", ident="NRW/2", line=other, road="L12")
        self.assertEqual(
            [["Vollsperrung L12, Kanalarbeiten"], ["Vollsperrung L12, Kanalarbeiten"]],
            texts(site(None, **k9), l12.replace("<roadMaint", comments(sort="Kanalarbeiten") + "<roadMaint"), whole="Vollsperrung L12"),
        )
        self.assertEqual([["Vollsperrung L12"], ["2. BA, Kanalarbeiten"]], texts(site("2. BA", **k9), l12, whole="Vollsperrung L12"))
        for first, name in (("Vollsperrung Kirchweg", "Hauptstr."), ("Marktplatz", "Kölner Ring")):
            shown = texts(site(first, road=""), site(name, ident="NRW/2", line=other, road=""), whole=f"Vollsperrung {name}")
            self.assertEqual({first, name}, set(itertools.chain(*shown)))
        # As published: the measure bears the name of one of its two streets.
        streets = [
            site("Vollsperrung Kronenweg wg. Kanalbau", road=""),
            site("Vollsperrung Lessingstraße", ident="NRW/2", line=other, road=""),
        ]
        self.assertEqual(
            [["Vollsperrung Kronenweg wg. Kanalbau", "Vollsperrung Lessingstraße"], []],
            texts(*streets, whole="Vollsperrung Kronenweg wg. Kanalbau"),
        )

    def test_a_site_that_cannot_be_read_takes_no_other_along(self):
        good = nrw_situation(site("K9, Vollsperrung", ident="NRW/9", line=[[lon + 0.02, lat] for lon, lat in ROUTE]))
        whole = nrw_situation(site())
        for case, damage, expected in (
            ("no place", lambda text: re.sub("<groupOfLocations>.*?</groupOfLocations>", "", text, count=1, flags=re.S), []),
            ("no place anywhere", lambda text: re.sub("<groupOfLocations>.*?</groupOfLocations>", "", text, flags=re.S), []),
            ("no place of the closing records", self.placeless, ["notice"]),
            ("odd coordinates", lambda text: text.replace("<posList>", "<posList>51.5 "), []),
            ("no numbers", lambda text: text.replace("<posList>51.556", "<posList>north"), []),
            ("off the earth", lambda text: text.replace("<posList>51.556", "<posList>951.556"), []),
            ("empty line", lambda text: re.sub("<posList>.*?</posList>", "<posList/>", text), []),
            ("no validity", lambda text: re.sub("<validity>.*?</validity>", "", text, flags=re.S), []),
            ("no dates", lambda text: text.replace("2026-10-25T23:00:00Z", "soon"), []),
            ("a date out of range", lambda text: text.replace("2027-01-29T22:59:00Z", "0000-00-00T99:00:00Z"), ["notice"]),
            ("no ids", lambda text: re.sub('id="[^"]*"', "", text), ["notice"]),
            ("no texts", lambda text: re.sub("<value .*?</value>", "", text), []),
        ):
            for order in (lambda bad: (bad, good), lambda bad: (good, bad)):
                with self.subTest(case):
                    result = self.published(*order(damage(whole)))
                    found = [(sort[:-1], item["id"]) for sort in ("closures", "notices") for item in result[sort]]
                    self.assertIn(("closure", "NRW/9"), found)
                    self.assertEqual(expected, [sort for sort, ident in found if ident != "NRW/9"])
        # Whatever else goes wrong with one site.
        read = traffic.remark
        broken = mock.Mock(side_effect=lambda record, sort: read(record, sort) if record.get("id") != "NRW/1" else record.missing)
        with mock.patch.object(traffic, "remark", broken):
            result = self.published(whole, good)
        self.assertEqual((["NRW/9"], 1), ([item["id"] for item in result["closures"]], result["unplaced"]))

    @staticmethod
    def placeless(text):
        """The situation with only its first record placed."""
        first, *others = re.split("(?=<situationRecord )", text)[1:]
        return "<situation>" + first + re.sub("<groupOfLocations>.*?</groupOfLocations>", "", "".join(others), flags=re.S)

    def test_the_road_is_named_by_its_number_but_never_as_a_motorway(self):
        for number, name, expected in (("L193", "Weg", "L193"), ("A4", "L 286n Köln", None), ("A4", "B 54 Hagen", "B54")):
            with self.subTest(number=number, name=name):
                [closure] = self.published(nrw_situation(site(name, road=number)))["closures"]
                self.assertEqual(expected, closure["road"])

    @staticmethod
    def elsewhere(line, closed=True, both=False):
        """One report of VIZ.NRW with a drawn line."""
        drawn = " ".join(f"{lon},{lat}" for lon, lat in line)
        (west, south), (east, north) = line[0], line[-1]
        what = (
            "<roadOrCarriagewayOrLaneManagementType>roadClosed</roadOrCarriagewayOrLaneManagementType>"
            if closed
            else "<roadMaintenanceType>roadworks</roadMaintenanceType>"
        )
        return f"""<situation id="viz"><situationRecord><validity><validityStatus>active</validityStatus></validity>{what}
            <generalPublicComment><comment><values><value>K9 Soest, gesperrt</value></values></comment></generalPublicComment>
            <groupOfLocations><tpegLinearLocation><tpegDirection>{"bothWays" if both else "unknown"}</tpegDirection>
            <to><pointCoordinates><latitude>{north}</latitude><longitude>{east}</longitude></pointCoordinates></to>
            <from><pointCoordinates><latitude>{south}</latitude><longitude>{west}</longitude></pointCoordinates></from></tpegLinearLocation>
            <linearExtension><linearLineStringExtension><gmlLineString><coordinates>{drawn}</coordinates></gmlLineString>
            </linearLineStringExtension></linearExtension></groupOfLocations></situationRecord></situation>""".encode()

    def test_works_already_told_are_not_listed_twice(self):
        # Drawn on past both ends of the works.
        longer = [[8.095, 51.562], *ROUTE, [8.065, 51.543]]
        # 16 m east and 15 m south of a road running to the southwest.
        beside = [[lon + 0.000232, lat - 0.000135] for lon, lat in ROUTE]
        closed, notice = site("Meiningser Weg: Vollsperrung"), site("Meiningser Weg", "1n + 0", "ux", ("LOC",))
        for case, works, national, expected in (
            ("closure told", closed, self.elsewhere(longer, both=True), (["viz"], [])),
            ("closure told against its direction", closed, self.elsewhere(longer[::-1], both=True), (["viz"], [])),
            ("closed only one way there", closed, self.elsewhere(longer), (["viz", "NRW/1"], [])),
            ("one direction told", site(shut=("LOC",)), self.elsewhere(longer), (["viz"], [])),
            ("other direction told", site(shut=("LOC",)), self.elsewhere(longer[::-1]), (["viz", "NRW/1"], [])),
            ("only a notice there", closed, self.elsewhere(longer, closed=False, both=True), (["NRW/1"], ["viz"])),
            ("notice on a closed road", notice, self.elsewhere(longer), (["viz"], [])),
            ("notice told", notice, self.elsewhere(longer, closed=False), ([], ["viz"])),
            (
                "a short site across",
                site(line=[[8.0801, 51.55195], [8.08, 51.55205]]),
                self.elsewhere(longer, both=True),
                (["viz", "NRW/1"], []),
            ),
            (
                "another road 22 m beside it",
                site(road="L12", line=beside),
                self.elsewhere(longer, both=True),
                (["viz", "NRW/1"], []),
            ),
            (
                "a road without a number 22 m beside it",
                site(road="", line=beside),
                self.elsewhere(longer, both=True),
                (["viz", "NRW/1"], []),
            ),
            (
                "drawn 15 m beside it all along",
                site(road="", line=[[lon + 0.000153, lat - 0.0000954] for lon, lat in ROUTE]),
                self.elsewhere(longer, both=True),
                (["viz"], []),
            ),
            (
                "21 m of a road 15 m beside it",
                site(road="", line=[[8.079153, 51.551223], [8.078938, 51.551089]]),
                self.elsewhere(longer, both=True),
                (["viz", "NRW/1"], []),
            ),
            (
                "21 m of the same road",
                site(road="", line=[[8.079, 51.551318], [8.078785, 51.551184]]),
                self.elsewhere(longer, both=True),
                (["viz"], []),
            ),
            ("another road number", site(road="L12"), self.elsewhere(longer, both=True), (["viz", "NRW/1"], [])),
            ("only half of it told", closed, self.elsewhere(ROUTE[:2], both=True), (["viz", "NRW/1"], [])),
        ):
            with self.subTest(case):
                result = self.published(nrw_situation(works), national=national)
                self.assertEqual(expected, tuple([item["id"] for item in result[key]] for key in ("closures", "notices")))

    def test_a_city_report_comes_before_nrws_and_a_site_is_listed_once(self):
        works = nrw_situation(site("Weg", "1n + 0", "ux", ("LOC",)))
        result = self.published(works, cities=[self.elsewhere(ROUTE, closed=False)])
        self.assertEqual(["viz"], [item["id"] for item in result["notices"]])
        # Two sites of the publication are the same only when all of it is.
        for other, expected in (
            (site("Vollsperrung", ident="NRW/2"), (["NRW/1"], [])),
            (site("Vollsperrung", ident="NRW/2", end="2027-02-28T22:59:00Z"), (["NRW/1", "NRW/2"], [])),
            (site("Vollsperrung", ident="NRW/2", shut=("LOC",)), (["NRW/1", "NRW/2"], [])),
            (site("Umleitung", ident="NRW/2"), (["NRW/1"], ["NRW/2"])),
        ):
            with self.subTest(expected):
                both = self.published(nrw_situation(site("Vollsperrung"), other))
                self.assertEqual(expected, tuple([item["id"] for item in both[key]] for key in ("closures", "notices")))

    def fetched(self, subscription, deliveries, minutes):
        """What the fetchers write minute by minute when NRW's works answer with these deliveries, and what was asked for."""
        path = temporary.folder(self) / "nrw.json"
        with (
            mock.patch.object(traffic, "ROADWORKS_SUBSCRIPTION", subscription),
            mock.patch.object(traffic, "INCIDENTS_FILE", str(path)),
            mock.patch.dict(traffic.os.environ, {"CITY_SUBSCRIPTIONS": ""}),
            mock.patch.object(traffic.threading, "Thread") as thread,
        ):
            traffic.start_incidents({}, threading.Event())
            started = {call.kwargs["target"]: call.kwargs for call in thread.call_args_list}
            works = started.pop(traffic.keep_fetching_roadworks, None)
            [national] = started.values()
            source, urls, waits = Mobilithek(deliveries, self.NOW, step=300), [], []
            if works:
                fetch, wait = source.fetch, source.wait
                source.fetch = lambda etag, url, *_, **__: urls.append(url) or fetch(etag, url)
                source.wait = lambda seconds: waits.append(seconds) or wait(seconds)
                source.run(lambda stopped, clock: works["target"](*works["args"][:2], stopped, clock))
        written = []
        for minute in minutes:
            now = self.NOW + 60 * minute
            written.append(len(json.loads(national["kwargs"]["convert"]([], now))["closures"]))
        return written, urls, waits, source.asked, path

    def test_nrws_works_are_fetched_every_five_minutes_under_the_subscription_given(self):
        body = f"<publication>{nrw_situation(site())}</publication>".encode()
        written, urls, waits, asked, _ = self.fetched("4711", [body, body], [5, 24, 25])
        self.assertEqual([1, 1, 0], written)
        address = "https://mobilithek.info:8443/mobilithek/api/v1.0/subscription/4711/clientPullService?subscriptionID=4711"
        self.assertEqual([address, address], urls)
        self.assertEqual([300, 300], waits)
        # The second time only a change is asked for, and an unchanged delivery counts as fetched anew.
        self.assertEqual([None, '"0"'], asked)

    def test_two_failed_fetches_do_not_drop_nrws_works(self):
        body = f"<publication>{nrw_situation(site())}</publication>".encode()
        down = OSError("down")
        written, *_, path = self.fetched("4711", [body, down, down], [10, 16, 20])
        self.assertEqual([1, 1, 0], written)
        error = path.with_name("nrw.json.roadworks.error")
        self.assertEqual("OSError: down", error.read_text())

    def test_without_a_subscription_nothing_is_fetched(self):
        written, urls, *_ = self.fetched("", [], [0])
        self.assertEqual(([0], []), (written, urls))

    def test_a_subscription_that_is_no_number_leaves_the_source_off_and_is_not_repeated(self):
        for value in ("47 11", "4711/..", "https://example.org/4711", "４７１１", "4711\n4712"):
            with self.subTest(value):
                written, urls, _, _, path = self.fetched(value, [], [0])
                self.assertEqual(([0], []), (written, urls))
                error = path.with_name("nrw.json.roadworks.error").read_text()
                self.assertEqual("NRW_ROADWORKS_SUBSCRIPTION is not a number, the source stays off", error)

    def test_no_error_of_nrws_works_tells_the_address(self):
        address = traffic.ROADWORKS_URL.format("4711")
        for error in (ValueError(f"unknown url type: {address}"), OSError("no answer for 4711"), ValueError("at /mobilithek/api/v1.0")):
            with self.subTest(str(error)):
                *_, path = self.fetched("4711", [error], [])
                self.assertEqual(type(error).__name__, path.with_name("nrw.json.roadworks.error").read_text())


class TableTest(unittest.TestCase):
    def test_the_bast_zip_becomes_points_with_neighbours_road_and_name(self):
        tables = {
            "POINTS.DAT": "CID;TABCD;LCD;CLASS;TCD;STCD;JUNCTIONNUMBER;RNID;N1ID;N2ID;POL_LCD;OTH_LCD;SEG_LCD;ROA_LCD;INPOS;INNEG;OUTPOS;"
            "OUTNEG;PRESENTPOS;PRESENTNEG;DIVERSIONPOS;DIVERSIONNEG;XCOORD;YCOORD;INTERRUPTSROAD;URBAN;JNID\r\n"
            "58;1;11574;P;1;3;61;;17640;;417;;7127;;1;1;1;1;1;1;15;42;+00781265;+4806140;;0;\r\n"
            "58;1;16000;P;1;3;;;9;;417;;;16587;1;1;1;1;1;1;;;+00700000;+5000000;;0;\r\n",
            "POFFSETS.DAT": "CID;TABCD;LCD;NEG_OFF_LCD;POS_OFF_LCD\r\n58;1;11574;11573;11575\r\n58;1;16000;;\r\n",
            "NAMES.DAT": "CID;LID;NID;NAME;NCOMMENT;OFFICIALNAME\r\n58;1;17640;Freiburg-Nord;;\r\n",
            "ROADS.DAT": "CID;TABCD;LCD;CLASS;TCD;STCD;ROADNUMBER;RNID;N1ID;N2ID;POL_LCD;PES_LEV;RDID\r\n58;1;16587;L;1;3;L3241;;1;2;3;;\r\n",
            "SEGMENTS.DAT": "CID;TABCD;LCD;CLASS;TCD;STCD;ROADNUMBER;RNID;N1ID;N2ID;ROA_LCD;SEG_LCD;POL_LCD;RDID\r\n"
            "58;1;7127;L;1;1;A5;;1;2;9;;417;\r\n",
        }
        buffer = io.BytesIO()
        with zipfile.ZipFile(buffer, "w") as archive:
            for name, content in tables.items():
                archive.writestr(f"LCL22_deutsch/LCL22.0.D_230515/{name}", "﻿" + content)
        path = temporary.folder(self) / "lcl.zip"
        path.write_bytes(buffer.getvalue())
        self.assertEqual(
            {"11574": [7.81265, 48.0614, 11573, 11575, "A5", "Freiburg-Nord"], "16000": [7.0, 50.0, None, None, "L3241", None]},
            traffic.table(path),
        )


if __name__ == "__main__":
    unittest.main()
