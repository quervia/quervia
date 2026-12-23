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
# a part past the look that is meant to read it. The device's settings are files in $DEVICE; ending the app's process notes
# them, as the next test starts with them at that moment.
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
  *"logcat -d -b events"*) echo "input_focus: some window" ;;
  *logcat*)
    for part in "$PARTS"/*; do
      until [ "$(polls)" -gt "${part##*/}" ]; do "$REAL_SLEEP" 0.05; done
      cat "$part"
      touch "$ACKS/${part##*/}"
    done
    exec "$REAL_SLEEP" 60 ;;
  *"settings get system "*) cat "$DEVICE/${@: -1}" ;;
  *"settings put system "*) [ ! -e "$DEVICE/reset_blocked" ] || exit 1; set -- "${@: -2}"; echo "$2" > "$DEVICE/$1" ;;
  *"dumpsys window"*) echo "  mGlobalConfiguration={$(cat "$DEVICE/font_scale") ?mcc0mnc [de_DE] ldltr" ;;
  *"dumpsys input"*) echo "FocusedWindows: some window" ;;
  *"su 0 timeout -k 2 10 debuggerd -b 31444 "*) [ ! -e "$DEVICE/stacks_hang" ] || exec "$REAL_SLEEP" 60; cat "$DEVICE/font_scale"; echo "a stack" ;;
  *"screencap -p"*) [ ! -e "$DEVICE/screen_hangs" ] || exec "$REAL_SLEEP" 60; echo "a picture" ;;
  *"am force-stop "*) grep -H . "$DEVICE"/*_* > "$DEVICE/ended" ;;
esac
exit 0
"""
# The command the guard watches: done two looks after the last part, so the guard has read all of it.
COMMAND = """#!/usr/bin/env bash
until [ "$(wc -l < "$POLLS")" -gt "$(( $(ls "$PARTS" | wc -l) + 2 ))" ]; do "$REAL_SLEEP" 0.05; done
"""
# A test that has set its own font and rotation and hangs until the guard ends the app's process.
HANGING_COMMAND = """#!/usr/bin/env bash
echo 2.0 > "$DEVICE/font_scale"
echo 0 > "$DEVICE/accelerometer_rotation"
until [ -e "$DEVICE/ended" ]; do "$REAL_SLEEP" 0.05; done
"""


def executable(path: Path, text: str) -> Path:
    path.write_text(text)
    path.chmod(path.stat().st_mode | stat.S_IEXEC)
    return path


def guard(log: list[str], cuts: list[str], folder: Path, script: str = COMMAND, **settings: str) -> tuple[str, str]:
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
    command = executable(folder / "command", script)
    device = folder / "device"
    device.mkdir()
    (device / "font_scale").write_text("1.3\n")
    (device / "accelerometer_rotation").write_text("1\n")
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
        "DEVICE": str(device),
        **settings,
    }
    run = subprocess.run([str(GUARD), str(command)], env=env, capture_output=True, text=True, timeout=60)
    (folder / "exit-code").write_text(str(run.returncode))
    return run.stderr, hung.read_text() if hung.exists() else ""


def fixture(name: str) -> list[str]:
    return (FIXTURES / name).read_text().splitlines(keepends=True)


def after(log: list[str], marker: str, insert: list[str]) -> list[str]:
    """LOG with INSERT after the last line that holds MARKER."""
    at = max(i for i, line in enumerate(log) if marker in line) + 1
    return log[:at] + insert + log[at:]


def hanging() -> list[str]:
    """The log of a run up to the start of the lost test's own run, which never ends."""
    killed = fixture("process-killed.log")
    return killed[: max(i for i, line in enumerate(killed) if "(31444): started:" in line) + 1]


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
                        [line for line in stderr.splitlines() if "ended without a result" in line],
                        [f"hang-guard: {lost} ended without a result (process gone)"],
                    )
                    if counts:
                        self.assertIn(f"{lost} was blocked (ANR)", stderr)
                        self.assertEqual(hung.splitlines(), [lost])
                    else:
                        self.assertNotIn("was blocked", stderr)
                        self.assertEqual(hung, "")

    def test_it_says_how_many_tests_the_run_was_to_have(self) -> None:
        # The whole run, although its first test was lost, and not the one test of each process.
        stderr, _ = guard(fixture("process-killed.log"), [], temporary.folder(self))
        self.assertEqual(stderr.splitlines()[-1], "hang-guard: 2 tests announced")

    def test_a_test_that_hangs_leaves_its_state_and_the_next_one_the_variants_settings(self) -> None:
        folder = temporary.folder(self)
        diagnostics = folder / "diagnostics"
        stderr, hung = guard(hanging(), [], folder, HANGING_COMMAND, VERIFY_TEST_HANG="1", VERIFY_DIAGNOSTICS=str(diagnostics))
        self.assertEqual(hung, f"de.quervia.app.TransitGuidanceFlowTest#{METHOD}\n")
        self.assertIn("ending the app process", stderr)
        # What the device held at the moment the process was ended.
        device = folder / "device"
        ended = (device / "ended").read_text().splitlines()
        self.assertEqual(ended, [f"{device}/accelerometer_rotation:1", f"{device}/font_scale:1.3"])
        saved = {path.name: path.read_text() for path in diagnostics.iterdir()}
        name = f"TransitGuidanceFlowTest.{METHOD}"
        self.assertEqual(
            set(saved),
            {
                f"{name}.{file}"
                for file in ("screen-at-hang.png", "window-at-hang.txt", "input-at-hang.txt", "events-at-hang.txt", "stacks-at-hang.txt")
            },
        )
        self.assertEqual(saved[f"{name}.screen-at-hang.png"], "a picture\n")
        self.assertIn("input_focus", saved[f"{name}.events-at-hang.txt"])
        # Taken while the test still hung: with its font, not yet the variant's.
        self.assertIn("mGlobalConfiguration={2.0", saved[f"{name}.window-at-hang.txt"])
        # Of the test's own process (31444 in the log), also with the test's font.
        self.assertEqual(saved[f"{name}.stacks-at-hang.txt"], "2.0\na stack\n")

    def test_a_crash_or_failure_during_diagnostics_is_never_retried_as_a_hang(self) -> None:
        for event in (
            "E/AndroidRuntime(31444): FATAL EXCEPTION: main",
            "I/FailureEvidence(31444): test failed",
            "I/FailureEvidence(31444): capture started",
        ):
            with self.subTest(event=event):
                folder = temporary.folder(self)
                _, hung = guard([*hanging(), event + "\n"], [], folder, HANGING_COMMAND, VERIFY_TEST_HANG="1")
                self.assertEqual(hung, "")
                self.assertNotEqual((folder / "exit-code").read_text(), "0")

    def test_the_runners_own_time_limit_is_the_hang_itself_and_hides_nothing_from_before_it(self) -> None:
        captured = ["I/FailureEvidence(31444): capture started\n", "I/FailureEvidence(31444): capture finished\n"]
        stalled = captured[:1]
        limit = ["I/FailureEvidence(31444): test timed out\n"]
        failed = ["I/FailureEvidence(31444): test failed\n"]
        crash = ["E/AndroidRuntime(31444): FATAL EXCEPTION: main\n"]
        # Name: (what the test's process logged, whether the test counts as hung).
        runs = {
            "the limit alone": (captured + limit, True),
            "cleanup after the limit, itself stuck": (limit + failed + stalled, True),
            "a waitUntil had run out before": (failed + captured + limit, False),
            "a capture had stalled before": (stalled + limit, False),
            "a crash before": (crash + limit, False),
            "a crash after": (limit + crash, False),
        }
        with ThreadPoolExecutor() as pool:
            results = {
                name: pool.submit(guard, [*hanging(), *log], [], temporary.folder(self), HANGING_COMMAND, VERIFY_TEST_HANG="1")
                for name, (log, _) in runs.items()
            }
        for name, (_, counts) in runs.items():
            with self.subTest(name):
                _, hung = results[name].result()
                self.assertEqual(hung, f"de.quervia.app.TransitGuidanceFlowTest#{METHOD}\n" if counts else "")

    def test_a_completed_capture_and_an_unrelated_crash_do_not_mask_a_real_hang(self) -> None:
        log = [
            *hanging(),
            "I/FailureEvidence(31444): capture started\n",
            "I/FailureEvidence(31444): capture finished\n",
            "E/AndroidRuntime(12345): FATAL EXCEPTION: main\n",
        ]
        _, hung = guard(log, [], temporary.folder(self), HANGING_COMMAND, VERIFY_TEST_HANG="1")
        self.assertEqual(hung, f"de.quervia.app.TransitGuidanceFlowTest#{METHOD}\n")

    def test_a_failed_reset_fails_the_run(self) -> None:
        folder = temporary.folder(self)
        script = HANGING_COMMAND.replace("until", 'touch "$DEVICE/reset_blocked"\nuntil', 1)
        _, hung = guard(hanging(), [], folder, script, VERIFY_TEST_HANG="1")
        self.assertEqual(hung, "")
        self.assertNotEqual((folder / "exit-code").read_text(), "0")

    def test_a_screenshot_or_stack_dump_that_hangs_too_does_not_hold_up_the_end(self) -> None:
        def stuck_run(stuck: str) -> tuple[Path, str, str]:
            folder = temporary.folder(self)
            script = HANGING_COMMAND.replace("until", f'touch "$DEVICE/{stuck}"\nuntil', 1)
            return folder, *guard(hanging(), [], folder, script, VERIFY_TEST_HANG="1", VERIFY_DIAGNOSTICS=str(folder / "diagnostics"))

        stucks = ("screen_hangs", "stacks_hang")
        with ThreadPoolExecutor() as pool:
            results = pool.map(stuck_run, stucks)
            for stuck, (folder, stderr, hung) in zip(stucks, results):
                with self.subTest(stuck):
                    self.assertIn("incomplete", stderr)
                    self.assertEqual(hung, f"de.quervia.app.TransitGuidanceFlowTest#{METHOD}\n")
                    # The settings are back all the same before the process ends.
                    self.assertIn("font_scale:1.3", (folder / "device" / "ended").read_text())
                    saved = folder / "diagnostics" / f"TransitGuidanceFlowTest.{METHOD}.input-at-hang.txt"
                    self.assertIn("FocusedWindows", saved.read_text())


if __name__ == "__main__":
    unittest.main()
