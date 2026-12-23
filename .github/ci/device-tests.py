"""Plan AndroidJUnitRunner exclusions and check each variant's JUnit reports against its plan."""

import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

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
            name = f"de.quervia.app.{path.stem}#{method}"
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


def check(reports: list[Path], expected: set[str], server: set[str]) -> None:
    seen = set()
    for report in reports:
        for case in ET.parse(report).iter("testcase"):
            name = f"{case.attrib['classname']}#{case.attrib['name']}"
            if name in seen or name not in expected:
                sys.exit(f"Duplicate or unexpected test: {name}")
            if case.find("skipped") is not None and name not in server:
                sys.exit(f"Unexpected skip: {name}")
            seen.add(name)
    if seen != expected:
        sys.exit(f"Missing tests: {sorted(expected - seen)}")
    print(f"Found all {len(seen)} planned tests including {len(server)} server tests")


if __name__ == "__main__":
    included, excluded, server = plan(sys.argv[1])
    if len(sys.argv) == 3:
        check(latest_reports(Path(sys.argv[2]), sys.argv[1]), included, server)
    elif excluded:
        print("android.testInstrumentationRunnerArguments.notClass=" + ",".join(sorted(excluded)))
