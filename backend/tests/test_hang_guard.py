"""How .claude/hang-guard.sh classifies a test whose app process was gone before it finished, replayed from real logcat.

The fixtures are the guard's logcat filter (TestRunner:I ActivityManager:E AndroidRuntime:E) taken on an emulator under the
Test Orchestrator: the app frozen while a NavigationService start waited for startForeground, as the emulator's graphics
deadlock leaves it, so the system declared it not responding and ended it; and the app process killed outright instead.
"""

import itertools
import os
import shutil
import stat
import subprocess
import unittest
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

import temporary

ROOT = Path(__file__).resolve().parents[2]
GUARD = ROOT / ".claude" / "hang-guard.sh"
FIXTURES = Path(__file__).resolve().parent / "fixtures" / "hang_guard"
REAL_SLEEP = shutil.which("sleep")

# Stand-ins on PATH. The guard's "sleep 5" between two looks at the log is counted and kept short. adb's logcat writes
# one process of the test run (from its "run started") per look, so the guard sees each test running, whatever the timing:
# look N does not return before part N-1 is written (adb acknowledges it with a file), so a loaded machine cannot delay
# a part past the look that is meant to read it.
FAKE_SLEEP = """#!/usr/bin/env bash
if [ "$1" = 5 ]; then
  echo >> "$POLLS"
  part=$(printf '%03d' $(( $(wc -l < "$POLLS") - 1 )))
  if [ -e "$PARTS/$part" ]; then
    for _ in $(seq 400); do [ -e "$ACKS/$part" ] && break; "$REAL_SLEEP" 0.05; done
    [ -e "$ACKS/$part" ] || { echo "fake sleep: part $part was never read" >&2; exit 1; }
  fi
fi
exec "$REAL_SLEEP" 0.2
"""
FAKE_ADB = """#!/usr/bin/env bash
polls() { wc -l < "$POLLS"; }
case "$*" in
  *logcat*)
    for part in "$PARTS"/*; do
      until [ "$(polls)" -gt "${part##*/}" ]; do "$REAL_SLEEP" 0.05; done
      cat "$part"
      touch "$ACKS/${part##*/}"
    done
    exec "$REAL_SLEEP" 60 ;;
esac
exit 0
"""
# The command the guard watches: done two looks after the last part, so the guard has read all of it.
COMMAND = """#!/usr/bin/env bash
until [ "$(wc -l < "$POLLS")" -gt "$(( $(ls "$PARTS" | wc -l) + 2 ))" ]; do "$REAL_SLEEP" 0.05; done
"""


def executable(path: Path, text: str) -> Path:
    path.write_text(text)
    path.chmod(path.stat().st_mode | stat.S_IEXEC)
    return path


def guard(log: list[str], cuts: list[str], folder: Path) -> tuple[str, str]:
    """Runs the guard over a test run that logs LOG, its stand-ins in FOLDER; returns its stderr and VERIFY_HUNG_FILE.

    Each process of the run comes in one look of the guard. After each of CUTS (each found after the one before) the rest
    comes a look later, so that a cut in a line leaves it half written when the guard reads it, as logcat may."""
    parts = folder / "parts"
    parts.mkdir()
    acks = folder / "acks"
    acks.mkdir()
    starts = [0, *[i for i, line in enumerate(log) if "run started:" in line][1:], len(log)]
    texts = ["".join(log[begin:end]) for begin, end in itertools.pairwise(starts)]
    at = -1
    for cut in cuts:
        at = next(i for i, text in enumerate(texts) if i > at and cut in text)
        end = texts[at].index(cut) + len(cut)
        texts[at : at + 1] = [texts[at][:end], texts[at][end:]]
    for number, text in enumerate(texts):
        (parts / f"{number:03d}").write_text(text)
    executable(folder / "sleep", FAKE_SLEEP)
    executable(folder / "adb", FAKE_ADB)
    command = executable(folder / "command", COMMAND)
    polls = folder / "polls"
    polls.touch()
    hung = folder / "hung"
    env = os.environ | {
        "PATH": f"{folder}{os.pathsep}{os.environ['PATH']}",
        "ANDROID_SERIAL": "emulator-test",
        "REAL_SLEEP": str(REAL_SLEEP),
        "POLLS": str(polls),
        "PARTS": str(parts),
        "ACKS": str(acks),
        "VERIFY_HUNG_FILE": str(hung),
    }
    run = subprocess.run([str(GUARD), str(command)], env=env, capture_output=True, text=True, timeout=60)
    return run.stderr, hung.read_text() if hung.exists() else ""


def fixture(name: str) -> list[str]:
    return (FIXTURES / name).read_text().splitlines(keepends=True)


def after(log: list[str], marker: str, insert: list[str]) -> list[str]:
    """LOG with INSERT after the last line that holds MARKER."""
    at = max(i for i, line in enumerate(log) if marker in line) + 1
    return log[:at] + insert + log[at:]


METHOD = "aCancelledRideIsOfferedAReplacementTakenWithNehmen"
# A parameterized name the runner might log; awk -v would read its backslash as an escape.
ODD_METHOD = "aCancelledRide[a\\b]"


class HangGuardTest(unittest.TestCase):
    def test_only_the_lost_tests_own_process_reported_not_responding_counts_as_hung(self) -> None:
        anr = fixture("service-start-anr.log")
        killed = fixture("process-killed.log")
        report = [line for line in anr if "ANR in" in line or "PID:" in line or "Reason:" in line]
        # The killed run's lost test ran in process 31444; the ANR run's report names its own, 24855.
        own_report = [line.replace("PID: 24855", "PID: 31444") for line in report]
        # The ANR run up to the lost test's report, without the next test's process: the lost one is the last of the run.
        last = anr[: max(i for i, line in enumerate(anr) if "Frozen:" in line) + 1]

        def during_lost(lines: list[str]) -> list[str]:
            return after(killed, "(31444): started:", lines)

        # Name: (log, cuts between looks of the guard, lost test's method, whether it counts as hung).
        runs = {
            # The system ended the frozen app as not responding: the same deadlock, only faster than the guard's limit.
            "not responding": (anr, [], METHOD, True),
            "not responding, last test of the run": (last, [], METHOD, True),
            # The next test's start read half written while it runs: its cut name must not look lost.
            "not responding, the next start read half written": (
                anr,
                ["(25876): started: theNavigationService", "TheRide(de.quervia.app.TransitGuidanceFlowTest)\n"],
                METHOD,
                True,
            ),
            "not responding, a name with a backslash": ([line.replace(METHOD, ODD_METHOD) for line in anr], [], ODD_METHOD, True),
            # Killed without any such report: a crash, which stays an ordinary failure.
            "killed": (killed, [], METHOD, False),
            # A report from before the test's own run (the orchestrator's listing pass) or from the next test's run.
            "report before its run": (after(killed, "run finished: 2 tests", own_report), [], METHOD, False),
            "report in the next run": (after(killed, "started: theNavigationService", own_report), [], METHOD, False),
            # During the test's run, but of another process or another package.
            "report of another process": (during_lost(report), [], METHOD, False),
            "report of another package": (
                during_lost([line.replace("de.quervia.app.dev", "com.android.systemui") for line in own_report]),
                [],
                METHOD,
                False,
            ),
            "report of a package that starts the same": (
                during_lost([line.replace("ANR in de.quervia.app.dev", "ANR in de.quervia.app.dev.test") for line in own_report]),
                [],
                METHOD,
                False,
            ),
        }
        with ThreadPoolExecutor() as pool:
            results = pool.map(
                guard, [log for log, *_ in runs.values()], [cuts for _, cuts, *_ in runs.values()], [temporary.folder(self) for _ in runs]
            )
            for (name, (_, _, method, counts)), (stderr, hung) in zip(runs.items(), results):
                lost = f"de.quervia.app.TransitGuidanceFlowTest#{method}"
                with self.subTest(name):
                    # Only the lost test, not the one before or after it.
                    self.assertEqual(
                        [line for line in stderr.splitlines() if "endete ohne Ergebnis" in line],
                        [f"hang-guard: {lost} endete ohne Ergebnis (Prozess weg)"],
                    )
                    if counts:
                        self.assertIn(f"{lost} war blockiert (ANR)", stderr)
                        self.assertEqual(hung.splitlines(), [lost])
                    else:
                        self.assertNotIn("war blockiert", stderr)
                        self.assertEqual(hung, "")

    def test_it_says_how_many_tests_the_run_was_to_have(self) -> None:
        # The whole run, although its first test was lost, and not the one test of each process.
        stderr, _ = guard(fixture("process-killed.log"), [], temporary.folder(self))
        self.assertEqual(stderr.splitlines()[-1], "hang-guard: 2 Tests angekündigt")


if __name__ == "__main__":
    unittest.main()
