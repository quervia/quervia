"""Runs what "unittest discover -s backend/tests" finds, each test module in a process of its own and several at once.

Most of the time goes to tests that wait for a script's clock, one after another in a single process."""

import os
import re
import subprocess
import sys
import time
from collections import Counter
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]


def discovered() -> list[str]:
    """The file names of the modules unittest discovery finds: test*.py here and in packages below. One name stands for all modules
    called so, as discovery by name runs them together. The largest first: they tend to run longest, and a long one started last
    would hold up the end alone."""
    sizes: Counter[str] = Counter()
    for module in HERE.rglob("test*.py"):
        folders = module.relative_to(HERE).parents
        if all((HERE / folder / "__init__.py").is_file() for folder in folders if folder != Path()):
            sizes[module.name] += module.stat().st_size
    return [name for name, _ in sizes.most_common()]


def run(module: str) -> tuple[str, float, int, str]:
    """The module, its seconds, how many tests passed or were skipped (0 when anything went wrong) and its output."""
    start = time.monotonic()
    command = [sys.executable, "-m", "unittest", "discover", "-s", str(HERE), "-p", module]
    result = subprocess.run(command, cwd=ROOT, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, errors="replace")
    ran = re.findall(r"^Ran (\d+) tests? in ", result.stdout, re.MULTILINE)
    count = int(ran[-1]) if result.returncode == 0 and ran else 0
    return module, time.monotonic() - start, count, result.stdout


def main() -> int:
    modules = discovered()
    if not modules:
        print("no test module found")
        return 1
    failed = []
    tests = 0
    with ThreadPoolExecutor(max(2, os.cpu_count() or 2)) as pool:
        for module, seconds, count, output in pool.map(run, modules):
            print(f"{module}: {count or 'FAILED or empty'} ({seconds:.0f} s)", flush=True)
            tests += count
            if not count:
                failed.append(module)
                print(output, flush=True)
    print(f"{tests} tests in {len(modules)} modules" + (f"; not green: {', '.join(failed)}" if failed else ""))
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
