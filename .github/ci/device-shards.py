"""Splits the device tests into shards of about equal duration (android-device.yml, job device-shard).

  device-shards.py select SHARD COUNT   the runner arguments for this shard, as lines for ~/.gradle/gradle.properties
  device-shards.py balance DIR COUNT    new shard lists from the JUnit results of a CI run
                                        (gh run download RUN -p 'device-results-*' -D DIR)

.github/ci/device-shards.txt lists the classes of every shard but the last; the last shard runs every class not listed,
so a new test class is never left out. Each test still runs in exactly one shard of every variant.
"""

import sys
import xml.etree.ElementTree as ET
from collections import defaultdict
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
LIST = ROOT / ".github/ci/device-shards.txt"
TESTS = ROOT / "app/src/androidTest/java/de/quervia/app"
PACKAGE = "de.quervia.app"
# Measured on the GitHub runner: the emulator step lasts this much longer per test than the JUnit times add up to.
ORCHESTRATOR_SECONDS = 2.0


def read_list(count: int) -> dict[int, list[str]]:
    shards: dict[int, list[str]] = defaultdict(list)
    for line in LIST.read_text().splitlines():
        if not line.strip() or line.startswith("#"):
            continue
        index, *classes = line.split()
        shards[int(index)].extend(classes)
    if sorted(shards) != list(range(count - 1)):
        sys.exit(f"{LIST}: needs a line for each shard 0 to {count - 2}, has {sorted(shards)}")
    listed = [c for classes in shards.values() for c in classes]
    missing = [c for c in listed if not (TESTS / f"{c}.kt").is_file()]
    if missing:
        sys.exit(f"{LIST}: no such test class {', '.join(missing)}; run 'balance' again")
    if len(listed) != len(set(listed)):
        sys.exit(f"{LIST}: a class is listed twice")
    return shards


def select(shard: int, count: int) -> None:
    shards = read_list(count)
    if shard < count - 1:
        print("android.testInstrumentationRunnerArguments.class=" + ",".join(f"{PACKAGE}.{c}" for c in shards[shard]))
    else:
        others = [c for classes in shards.values() for c in classes]
        print("android.testInstrumentationRunnerArguments.notClass=" + ",".join(f"{PACKAGE}.{c}" for c in others))


def balance(results: Path, count: int) -> None:
    # Seconds per class and variant; the heaviest class goes to the shard with the least so far. Each test also costs
    # the orchestrator's own process start, which the JUnit time leaves out.
    seconds: dict[str, float] = defaultdict(float)
    files = list(results.rglob("TEST-*.xml"))
    variants = len({path.relative_to(results).parts[0].rsplit("-", 1)[0] for path in files})
    for path in files:
        for case in ET.parse(path).iter("testcase"):
            name = case.get("classname", "").rsplit(".", 1)[-1]
            seconds[name] += (float(case.get("time", "0")) + ORCHESTRATOR_SECONDS) / variants
    if not seconds:
        sys.exit(f"no JUnit results under {results}")
    load = [0.0] * count
    shards: list[list[str]] = [[] for _ in range(count)]
    for name, secs in sorted(seconds.items(), key=lambda item: -item[1]):
        target = load.index(min(load))
        shards[target].append(name)
        load[target] += secs
    # The shard with the most classes becomes the last, the one that takes every class not listed.
    order = sorted(range(count), key=lambda i: len(shards[i]))
    print("# Written by .github/ci/device-shards.py balance; estimated seconds per shard and variant:")
    print("# " + ", ".join(f"{load[i]:.0f}" for i in order))
    for index, source in enumerate(order[:-1]):
        print(index, *sorted(shards[source]))


def main() -> None:
    if len(sys.argv) == 4 and sys.argv[1] == "select":
        select(int(sys.argv[2]), int(sys.argv[3]))
    elif len(sys.argv) == 4 and sys.argv[1] == "balance":
        balance(Path(sys.argv[2]), int(sys.argv[3]))
    else:
        sys.exit(__doc__)


if __name__ == "__main__":
    main()
