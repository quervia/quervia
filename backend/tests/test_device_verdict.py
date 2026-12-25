"""How .claude/verify.sh judges a device-test run.

Only the emulator is replaced: .claude/emulator-lock.sh, which would take one and run Gradle on it, writes the results a run
leaves behind instead. verify.sh runs in a scratch checkout of its own."""

import os
import shutil
import subprocess
import unittest
from pathlib import Path

import temporary
from test_hang_guard import executable

ROOT = Path(__file__).resolve().parents[2]
CLASS = "de.quervia.app.SomeFlowTest"

# Each run takes the next folder run-N: results/ as Gradle leaves them, the hang guard's list, the exit code and the log's end.
FAKE_LOCK = """#!/usr/bin/env bash
number=$(( $(cat "$RUNS/count" 2>/dev/null || echo 0) + 1 ))
echo "$number" > "$RUNS/count"
echo "$*" > "$RUNS/command-$number"
run="$RUNS/run-$number"
mkdir -p app/build/outputs/androidTest-results/connected
cp -R "$run/results/." app/build/outputs/androidTest-results/connected/
mkdir -p app/build/outputs/connected_android_test_additional_output
cp -R "$run/additional/." app/build/outputs/connected_android_test_additional_output/
if [ -s "$run/hung" ]; then
  cat "$run/hung" >> "$VERIFY_HUNG_FILE"
  mkdir -p "$VERIFY_DIAGNOSTICS"
  for test in $(cut -d'#' -f2 "$run/hung"); do echo hung > "$VERIFY_DIAGNOSTICS/SomeFlowTest.$test.window-at-hang.txt"; done
fi
cat "$run/log"
exit "$(cat "$run/rc")"
"""
FAKE_ADB = "#!/usr/bin/env bash\nprintf 'List of devices attached\\nemulator-5554\\tdevice\\n'\n"
FAILING = "> There were failing tests. See the report at: file:///report\n"


class Run:
    """What one Gradle run leaves: each test's result (passed, failed or skipped), and what else happened."""

    def __init__(
        self,
        hung: tuple[str, ...] = (),
        crashed: tuple[str, ...] = (),
        messages: dict[str, str] | None = None,
        rc: int | None = None,
        log: str | None = None,
        announced: int | str | None = None,
        focus: str = "",
        **tests: str,
    ):
        failed = "failed" in tests.values()
        self.tests = tests
        self.hung = hung
        self.crashed = crashed
        self.messages = messages or {}
        self.rc = int(failed) if rc is None else rc
        self.log = (FAILING if failed else "") if log is None else log
        self.announced = len(tests) if announced is None else announced
        self.focus = focus

    def write(self, folder: Path) -> None:
        device = folder / "results" / "debug" / "test(AVD) - 15"
        device.mkdir(parents=True)
        # Gradle keeps a logcat of every test; a failed one wrote down its screen, too.
        saved = folder / "additional" / "debugAndroidTest" / "connected" / "test(AVD) - 15"
        saved.mkdir(parents=True)
        for name, result in self.tests.items():
            (device / f"logcat-{CLASS}-{name}.txt").write_text(f"log of {name}")
            if result == "failed" and name not in self.hung:
                (saved / f"SomeFlowTest.{name}.screen-at-pause.png").write_text(f"screen of {name}")
                if self.focus:
                    (saved / f"SomeFlowTest.{name}.window-at-end.txt").write_text(f"  mCurrentFocus=Window{{5d20d2 u0 {self.focus}}}\n")
        inner = {"passed": "", "failed": "<failure>java.lang.AssertionError</failure>", "skipped": "<skipped />"}
        # What Gradle writes for a test whose process went away, by the guard's hand or in a crash.
        gone = "<failure>Test instrumentation process crashed. Check {0}#{1}.txt for details\n</failure>"

        def result_xml(name: str, result: str) -> str:
            if name in self.messages:
                return f"<failure>{self.messages[name]}</failure>"
            return gone.format(CLASS, name) if name in self.hung + self.crashed else inner[result]

        cases = "".join(
            f'<testcase name="{name}" classname="{CLASS}">{result_xml(name, result)}</testcase>\n' for name, result in self.tests.items()
        )
        counts = f'tests="{len(self.tests)}" failures="{list(self.tests.values()).count("failed")}" errors="0" skipped="0"'
        (folder / "results" / "debug" / "TEST-test(AVD) - 15.xml").write_text(
            f'<testsuites>\n<testsuite name="all" {counts}>\n{cases}</testsuite>\n</testsuites>'
        )
        (folder / "hung").write_text("".join(f"{CLASS}#{name}\n" for name in self.hung))
        (folder / "log").write_text(f"{self.log}hang-guard: {self.announced} tests announced\n")
        (folder / "rc").write_text(str(self.rc))


class DeviceVerdictTest(unittest.TestCase):
    def verify(self, *runs: Run) -> tuple[int, str, list[str]]:
        """Runs verify.sh over RUNS; returns its exit code, the line with its verdict and the commands."""
        folder = self.folder = temporary.folder(self)
        (folder / ".claude").mkdir()
        for script in ("verify.sh", "shared.sh"):
            shutil.copy(ROOT / ".claude" / script, folder / ".claude" / script)
        executable(folder / ".claude" / "emulator-lock.sh", FAKE_LOCK)
        tools = folder / "sdk" / "platform-tools"
        tools.mkdir(parents=True)
        executable(tools / "adb", FAKE_ADB)
        for number, run in enumerate(runs, 1):
            run.write(folder / "runs" / f"run-{number}")
        env = os.environ | {
            "PATH": f"{tools}{os.pathsep}{os.environ['PATH']}",
            "ANDROID_HOME": str(folder / "sdk"),
            "RUNS": str(folder / "runs"),
        }
        command = [str(folder / ".claude" / "verify.sh"), "--device", "--device-only", "--variant", "quer20"]
        result = subprocess.run(command, env=env, capture_output=True, text=True, timeout=60)
        summary = result.stdout[result.stdout.index("=== verify.sh result") :].splitlines()
        verdict = next(line for line in summary if line.startswith(("PASS", "WARN", "FAIL")))
        commands = [path.read_text() for path in sorted((folder / "runs").glob("command-*"))]
        return result.returncode, verdict, commands

    def assert_red_at_once(self, *runs: Run) -> None:
        code, verdict, commands = self.verify(*runs)
        self.assertEqual((code, verdict.split()[0], len(commands)), (1, "FAIL", 1))

    def test_a_run_in_which_every_test_passed_or_was_skipped_is_green(self) -> None:
        code, verdict, commands = self.verify(Run(a="passed", b="skipped"))
        self.assertEqual((code, verdict.split()[0], len(commands)), (0, "PASS", 1))

    def test_any_failure_is_red_also_across_at_twice_the_font_size(self) -> None:
        self.assert_red_at_once(Run(a="failed", b="passed"))

    def test_a_system_dialog_that_had_the_focus_is_named_and_the_run_stays_red(self) -> None:
        dialog = "Application Not Responding: com.android.systemui"
        code, verdict, commands = self.verify(Run(a="failed", b="failed", c="passed", focus=dialog))
        self.assertEqual((code, verdict.split()[0], len(commands)), (1, "FAIL", 1))
        self.assertIn(f"a system dialog had the focus: {dialog},", verdict)
        _, verdict, _ = self.verify(Run(a="failed", focus="de.quervia.app.dev/de.quervia.app.MainActivity"))
        self.assertNotIn("dialog", verdict)

    def test_a_run_that_got_no_emulator_is_red_and_says_so(self) -> None:
        code, verdict, commands = self.verify(Run(rc=69, log="emulator-lock: no usable emulator\n", announced=""))
        self.assertEqual((code, verdict.split()[0], len(commands)), (1, "FAIL", 1))
        self.assertIn("no emulator, nothing tested", verdict)

    def test_a_run_without_every_result_or_without_a_passed_test_is_red(self) -> None:
        runs = {
            "partial green shard": Run(a="passed", announced=2),
            "green, the number of tests is unknown": Run(a="passed", announced=""),
            "empty green shard": Run(),
            "nothing but skipped tests": Run(a="skipped"),
            "green despite failing XML": Run(a="failed", rc=0),
            "no results at all": Run(rc=1),
        }
        for name, run in runs.items():
            with self.subTest(name):
                self.assert_red_at_once(run)

    def test_a_hung_test_runs_once_more_alone(self) -> None:
        first = Run(h="failed", b="passed", hung=("h",))
        code, verdict, commands = self.verify(first, Run(h="passed"))
        self.assertEqual((code, verdict.split()[0]), (0, "WARN"))
        self.assertIn(f"{CLASS}#h", verdict)
        self.assertTrue(commands[1].endswith(f".class={CLASS}#h\n"), commands[1])

    def test_the_run_alone_needs_a_passing_result_for_the_hung_test(self) -> None:
        for second in (Run(), Run(b="passed"), Run(h="skipped"), Run(h="failed"), Run(h="failed", hung=("h",))):
            with self.subTest(second=vars(second)):
                code, verdict, commands = self.verify(Run(h="failed", hung=("h",)), second)
                self.assertEqual((code, verdict.split()[0], len(commands)), (1, "FAIL", 2))

    def test_a_hang_does_not_hide_what_else_went_wrong_in_the_run(self) -> None:
        lost = f"hang-guard: {CLASS}#a ended without a result (process gone)\n"
        crash = f"Test instrumentation process crashed. Check {CLASS}#h.txt for details"
        runs = {
            "another test failed": Run(h="failed", b="failed", hung=("h",)),
            "the display never stood across (device-variant.sh)": Run(h="failed", hung=("h",), rc=3),
            "ended at the variant's time limit": Run(h="failed", hung=("h",), rc=143),
            "tests missing: the runner stopped early": Run(h="failed", hung=("h",), announced=2),
            "the number of tests is unknown": Run(h="failed", hung=("h",), announced=""),
            "Gradle failed for another reason": Run(h="failed", hung=("h",), log="> Could not install the APK\n"),
            "a crash in the log": Run(h="failed", hung=("h",), log=FAILING + "Process crashed.\n"),
            "an instrumentation error in the log": Run(h="failed", hung=("h",), log=FAILING + "INSTRUMENTATION_FAILED"),
            "another test crashed": Run(a="failed", h="failed", hung=("h",), crashed=("a",)),
            "another test lost its process": Run(a="failed", h="failed", hung=("h",), log=FAILING + lost),
            "a passed test lost its process": Run(a="passed", h="failed", hung=("h",), log=FAILING + lost),
            "another test reports the hung one's crash": Run(a="failed", h="failed", hung=("h",), messages={"a": crash}),
            "the hung test failed by itself": Run(h="failed", hung=("h",), messages={"h": "java.lang.AssertionError: " + crash}),
            "no result for the hung test": Run(a="failed", hung=("h",)),
        }
        for name, first in runs.items():
            with self.subTest(name):
                self.assert_red_at_once(first, Run(h="passed"))

    def test_a_test_the_system_ended_as_not_responding_is_a_hang_and_no_crash(self) -> None:
        log = FAILING + f"hang-guard: {CLASS}#h ended without a result (process gone)\n"
        code, verdict, commands = self.verify(Run(h="failed", hung=("h",), log=log), Run(h="passed"))
        self.assertEqual((code, verdict.split()[0], len(commands)), (0, "WARN", 2))

    def test_both_hung_tests_must_pass_on_the_single_retry(self) -> None:
        first = Run(h="failed", j="failed", hung=("j", "h"))
        for second, expected in ((Run(h="passed", j="passed"), "WARN"), (Run(h="passed"), "FAIL")):
            code, verdict, commands = self.verify(first, second)
            self.assertEqual((code, verdict.split()[0], len(commands)), (int(expected == "FAIL"), expected, 2))

    def diagnostics(self) -> set[str]:
        """The files the last run left for CI to upload."""
        root = self.folder / ".claude" / "verify-out" / "device-quer20-diagnostics"
        return {str(path.relative_to(root)) for path in root.rglob("*") if path.is_file()}

    def test_a_red_run_leaves_the_diagnostics_of_its_failed_tests(self) -> None:
        self.verify(Run(ab="passed", b="failed", h="failed", hung=("h",)))
        # Not of the test that passed.
        expected = {"b.logcat.txt", "b.screen-at-pause.png", "h.logcat.txt", "h.window-at-hang.txt"}
        self.assertEqual(self.diagnostics(), {f"SomeFlowTest.{file}" for file in expected})

    def test_a_hang_keeps_its_diagnostics_whether_or_not_the_second_run_is_green(self) -> None:
        first = {"SomeFlowTest.h.logcat.txt", "SomeFlowTest.h.window-at-hang.txt"}
        self.verify(Run(h="failed", hung=("h",)), Run(h="passed"))
        self.assertEqual(self.diagnostics(), first)
        self.verify(Run(h="failed", hung=("h",)), Run(h="failed"))
        self.assertEqual(self.diagnostics(), first | {"again/SomeFlowTest.h.logcat.txt", "again/SomeFlowTest.h.screen-at-pause.png"})

    def test_a_green_run_leaves_no_diagnostics(self) -> None:
        self.verify(Run(a="passed"))
        self.assertEqual(self.diagnostics(), set())

    def test_when_everything_fails_only_the_first_tests_leave_diagnostics(self) -> None:
        self.verify(Run(**{f"t{number}": "failed" for number in range(9)}, hung=("t8",)))
        expected = {f"SomeFlowTest.t{number}.{file}" for number in range(5) for file in ("logcat.txt", "screen-at-pause.png")}
        self.assertEqual(self.diagnostics(), expected | {"README.txt"})


if __name__ == "__main__":
    unittest.main()
