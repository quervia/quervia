"""Runs the backend tests, each test module in a process of its own and several at once.

parallel.py [PATTERN]  the modules matching PATTERN, by default test_*.py

Most of the time goes to tests that wait for a script's clock, one after another in a single process."""

import os
import re
import subprocess
import sys
import time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]


def run(module: Path) -> tuple[Path, float, int, str]:
    """The module, its seconds, how many tests passed or were skipped (0 when anything went wrong) and its output."""
    start = time.monotonic()
    command = [sys.executable, "-m", "unittest", "discover", "-s", str(HERE), "-p", module.name]
    result = subprocess.run(command, cwd=ROOT, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, errors="replace")
    ran = re.findall(r"^Ran (\d+) tests? in ", result.stdout, re.MULTILINE)
    count = int(ran[-1]) if result.returncode == 0 and ran else 0
    return module, time.monotonic() - start, count, result.stdout


def main(pattern: str) -> int:
    # The largest files first: they tend to run longest, and a long one started last would hold up the end alone.
    modules = sorted(HERE.glob(pattern), key=lambda module: module.stat().st_size, reverse=True)
    if not modules:
        print(f"no test module matches {pattern}")
        return 1
    failed = []
    tests = 0
    with ThreadPoolExecutor(max(2, os.cpu_count() or 2)) as pool:
        for module, seconds, count, output in pool.map(run, modules):
            print(f"{module.name}: {count or 'FAILED or empty'} ({seconds:.0f} s)", flush=True)
            tests += count
            if not count:
                failed.append(module.name)
                print(output, flush=True)
    print(f"{tests} tests in {len(modules)} modules" + (f"; not green: {', '.join(failed)}" if failed else ""))
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main(*(sys.argv[1:] or ["test_*.py"])))
