"""Cut each variant's device tests into shards and check its JUnit reports against the plan.

device-tests.py VARIANT SHARD COUNT  the runner's exclusions for one of COUNT shards (from 0), as a line for gradle.properties
device-tests.py VARIANT RESULTS      check the shards' reports in RESULTS: every planned test ran once
device-tests.py renew-times          write device-times.txt anew from recent green runs (needs gh)
"""

import re
import statistics
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
from collections.abc import Iterable, Iterator
from concurrent.futures import ThreadPoolExecutor
from itertools import chain
from pathlib import Path

PACKAGE = "de.quervia.app."
# One line per test, "Class#method seconds". It only balances the shards: which tests run comes from the sources alone.
TIMES = Path(".github/ci/device-times.txt")
# Times are rounded to this many seconds: finer ones change with every renewal and cut no better.
STEP = 5
RECENT_RUNS = 30
# What a skipped test costs, in seconds.
SKIPPED = 2

# The device suite has one class per file. Reject unrecognised declarations instead of losing tests.
TEST = re.compile(r'^\s*(?:@OnlyIn\("([\w]+)"\)\s+)?@Test\s+fun\s+(\w+)\(\)', re.MULTILINE)
SERVER = re.compile(
    r'\s*[^\n]*\{\s*assumeTrue\(InstrumentationRegistry.getArguments\(\).getString\("(realBackend|worldTiles)"\) == "true"\)'
)


def plan(variant: str) -> tuple[set[str], set[str], set[str]]:
    included, excluded, server = set(), set(), set()
    for path in Path("app/src/androidTest").rglob("*.kt"):
        source = path.read_text()
        tests = list(TEST.finditer(source))
        if len(tests) != len(re.findall(r"^\s*@Test\b", source, re.MULTILINE)) or sum(bool(t[1]) for t in tests) != source.count("@OnlyIn"):
            sys.exit(f"{path}: expected @OnlyIn directly above @Test fun name()")
        for test in tests:
            owner, method = test.groups()
            name = f"{PACKAGE}{path.stem}#{method}"
            if owner and owner not in ("hoch", "quer"):
                sys.exit(f"{name}: {owner} is not a required pull request variant")
            if SERVER.match(source, test.end()):
                if owner:
                    sys.exit(f"{name}: a server test cannot be assigned to a device variant")
                server.add(name)
            (excluded if owner and owner != variant else included).add(name)
    if not included:
        sys.exit(f"No tests for {variant}")
    return included, excluded, server


def read_times() -> dict[str, int]:
    """The usable lines of the table; a missing table or a broken line only leaves tests without a time."""
    try:
        lines = TIMES.read_text(errors="replace").splitlines()
    except OSError:
        return {}
    entries = (re.fullmatch(r"(\S+) ([1-9][0-9]{0,3})", line) for line in lines)
    return {PACKAGE + entry[1]: int(entry[2]) for entry in entries if entry}


def cut(tests: set[str], server: set[str], count: int) -> list[set[str]]:
    """Longest test first, each into the shard with the least time so far. Every shard's job repeats this cut for itself, so
    nothing in it may depend on the order of a set."""
    times = read_times()
    running = tests - server
    known = [times[name] for name in running if name in times]
    average = round(statistics.mean(known)) if known else 1
    print(f"{len(known)} of {len(running)} tests have a time, the others count {average} s", file=sys.stderr)
    # CI has no server, so the server tests are skipped; each still costs its process. They come last, so that no shard gets
    # them alone while it could have a test that runs.
    seconds = {name: SKIPPED if name in server else times.get(name, average) for name in tests}
    shards: list[set[str]] = [set() for _ in range(count)]
    load = [0] * count
    for name in sorted(tests, key=lambda name: (name in server, -seconds[name], name)):
        shard = load.index(min(load))
        shards[shard].add(name)
        load[shard] += seconds[name]
    print(f"planned seconds per shard: {load}", file=sys.stderr)
    return shards


def latest_reports(results: Path, variant: str) -> list[Path]:
    # Only failed shards may have run again. A successful shard can still be on its first attempt.
    latest: dict[str, tuple[int, Path]] = {}
    for folder in results.iterdir():
        match = re.fullmatch(rf"device-results-{re.escape(variant)}-(\d+)(?:-attempt-(\d+))?", folder.name)
        if not match:
            sys.exit(f"Unexpected result folder: {folder}")
        shard, number = match.groups()
        attempt = int(number or 1)
        if shard not in latest or attempt > latest[shard][0]:
            latest[shard] = (attempt, folder)
    return [report for _, folder in latest.values() for report in folder.rglob("TEST-*.xml")]


def cases(reports: Iterable[Path]) -> Iterator[tuple[str, ET.Element]]:
    for report in reports:
        for case in ET.parse(report).iter("testcase"):
            yield f"{case.attrib['classname']}#{case.attrib['name']}", case


def check(reports: list[Path], expected: set[str], server: set[str]) -> None:
    seen = set()
    for name, case in cases(reports):
        if name in seen or name not in expected:
            sys.exit(f"Duplicate or unexpected test: {name}")
        if case.find("skipped") is not None and name not in server:
            sys.exit(f"Unexpected skip: {name}")
        seen.add(name)
    if seen != expected:
        sys.exit(f"Missing tests: {sorted(expected - seen)}")
    print(f"Found all {len(seen)} planned tests including {len(server)} server tests")
    unknown = sorted(name.removeprefix(PACKAGE) for name in expected - server - read_times().keys())
    if unknown:
        print(f"::notice::{TIMES} has no time for {', '.join(unknown)}; renew it: python3 .github/ci/device-tests.py renew-times")


def download_times(run: str, folder: Path) -> list[tuple[str, float]]:
    """The time of each test that passed in RUN, in every variant it ran in."""
    command = ["gh", "run", "download", run, "--pattern", "device-results-*", "--dir", str(folder / run)]
    download = subprocess.run(command, capture_output=True, text=True)
    if download.returncode != 0:
        # A run that had nothing to test, or one older than the artifacts are kept.
        if re.search("no artifact matches|no valid artifacts", download.stderr):
            return []
        sys.exit(f"Run {run}: {download.stderr}")
    return [(name, float(case.attrib["time"])) for name, case in cases((folder / run).rglob("TEST-*.xml")) if len(case) == 0]


def renew_times() -> None:
    planned = set().union(*(included - server for included, _, server in map(plan, ("hoch", "quer"))))
    command = ["gh", "run", "list", "--workflow", "android-device.yml", "--status", "success", "--limit", str(RECENT_RUNS)]
    runs = subprocess.run([*command, "--json", "databaseId", "--jq", ".[].databaseId"], stdout=subprocess.PIPE, text=True, check=True)
    measured: dict[str, list[float]] = {}
    with tempfile.TemporaryDirectory() as folder, ThreadPoolExecutor(8) as pool:
        results = list(filter(None, pool.map(lambda run: download_times(run, Path(folder)), runs.stdout.split())))
    for name, seconds in chain.from_iterable(results):
        if name in planned:
            measured.setdefault(name, []).append(seconds)
    if not measured:
        sys.exit("No results in the recent runs; the table stays as it is")
    lines = [
        f"{name.removeprefix(PACKAGE)} {max(STEP, STEP * round(statistics.median(measured[name]) / STEP))}\n" for name in sorted(measured)
    ]
    TIMES.write_text("".join(lines))
    print(f"{TIMES}: {len(measured)} of {len(planned)} tests, from {len(results)} runs")


def main(arguments: list[str]) -> None:
    if arguments == ["renew-times"]:
        renew_times()
    elif len(arguments) == 2:
        variant, results = arguments
        included, _, server = plan(variant)
        check(latest_reports(Path(results), variant), included, server)
    elif len(arguments) == 3:
        variant, shard, count = arguments[0], int(arguments[1]), int(arguments[2])
        if not 0 <= shard < count:
            sys.exit(f"No shard {shard} of {count}")
        included, excluded, server = plan(variant)
        own = cut(included, server, count)[shard]
        if not own - server:
            sys.exit(f"Shard {shard} has no test to run: more shards than tests")
        # Exclusions, not the shard's own list: a test this plan misses then runs in every shard, and the check reports it.
        only = (
            "aFasterConnectionWithARentalBicycleIsSuggestedWithItsStationsAndTheOperatorsPage",
            "aMapZoomedOutToTheWholeCountryZoomsInToTheRouteAndToTheOpenedConnection",
        )
        print("android.testInstrumentationRunnerArguments.class=" + ",".join(f"{PACKAGE}TransitFlowTest#{name}" for name in only))
    else:
        sys.exit(__doc__)


if __name__ == "__main__":
    main(sys.argv[1:])
