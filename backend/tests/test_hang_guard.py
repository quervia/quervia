"""How .claude/hang-guard.sh classifies a test whose app process was gone before it finished, replayed from real logcat.

The fixtures are the guard's logcat filter (TestRunner:I ActivityManager:E AndroidRuntime:E) taken on an emulator under the
Test Orchestrator: the app frozen while a NavigationService start waited for startForeground, as the emulator's graphics
deadlock leaves it, so the system declared it not responding and ended it; and the app process killed outright instead.
"""

import os
import stat
import subprocess
import unittest
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

import temporary

ROOT = Path(__file__).resolve().parents[2]
GUARD = ROOT / ".claude" / "hang-guard.sh"
FIXTURES = Path(__file__).resolve().parent / "fixtures" / "hang_guard"
LOST = "de.quervia.app.TransitGuidanceFlowTest#aCancelledRideIsOfferedAReplacementTakenWithNehmen"

# Stands in for adb: logcat gives the log up to the test after the lost one, then the rest a poll of the guard later.
FAKE_ADB = """#!/usr/bin/env bash
case "$*" in
  *logcat*) head -n "$SPLIT" "$FIXTURE"; sleep 7; tail -n +"$((SPLIT + 1))" "$FIXTURE"; exec sleep 60 ;;
esac
exit 0
"""


def guard(log: list[str], folder: Path) -> tuple[str, str]:
    """Runs the guard over a test run that logs LOG, its fake adb in FOLDER; returns its stderr and VERIFY_HUNG_FILE."""
    # The process after the lost test starts with the last "run started"; the guard sees the lost one running before that.
    split = max(i for i, line in enumerate(log) if "run started:" in line)
    adb = folder / "adb"
    adb.write_text(FAKE_ADB)
    adb.chmod(adb.stat().st_mode | stat.S_IEXEC)
    fixture = folder / "logcat.log"
    fixture.write_text("".join(log))
    hung = folder / "hung"
    env = os.environ | {
        "PATH": f"{folder}{os.pathsep}{os.environ['PATH']}",
        "ANDROID_SERIAL": "emulator-test",
        "FIXTURE": str(fixture),
        "SPLIT": str(split),
        "VERIFY_HUNG_FILE": str(hung),
    }
    run = subprocess.run([str(GUARD), "sleep", "12"], env=env, capture_output=True, text=True, timeout=60)
    return run.stderr, hung.read_text() if hung.exists() else ""


def fixture(name: str) -> list[str]:
    return (FIXTURES / name).read_text().splitlines(keepends=True)


def after(log: list[str], marker: str, insert: list[str]) -> list[str]:
    """LOG with INSERT after the last line that holds MARKER."""
    at = max(i for i, line in enumerate(log) if marker in line) + 1
    return log[:at] + insert + log[at:]


class HangGuardTest(unittest.TestCase):
    def test_only_a_report_of_not_responding_during_the_lost_tests_own_run_counts_as_hung(self) -> None:
        anr = fixture("service-start-anr.log")
        killed = fixture("process-killed.log")
        report = [line for line in anr if "ANR in" in line or "Reason:" in line]
        runs = {
            # The system ended the frozen app as not responding: the same deadlock, only faster than the guard's limit.
            "not responding": anr,
            # Killed without any such report: a crash, which stays an ordinary failure.
            "killed": killed,
            # A report from before the test's own run (the orchestrator's listing pass) or from the next test's run.
            "report before its run": after(killed, "run finished: 2 tests", report),
            "report in the next run": after(killed, "started: theNavigationService", report),
        }
        # Each run takes the guard's polls (about 17 s); side by side they take that once.
        with ThreadPoolExecutor() as pool:
            results = dict(zip(runs, pool.map(guard, runs.values(), [temporary.folder(self) for _ in runs])))
        for name, (stderr, hung) in results.items():
            with self.subTest(name):
                self.assertIn(f"{LOST} endete ohne Ergebnis", stderr)
                if name == "not responding":
                    self.assertIn(f"{LOST} war blockiert (ANR)", stderr)
                    self.assertEqual(hung.splitlines(), [LOST])
                else:
                    self.assertNotIn("war blockiert", stderr)
                    self.assertEqual(hung, "")


if __name__ == "__main__":
    unittest.main()
