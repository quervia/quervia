"""How .claude/verify.sh judges a device-test run: with a list of known failures (quer20 in CI) and without.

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
MISSING = ("a list that does not exist",)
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
        (folder / "log").write_text(f"{self.log}hang-guard: {self.announced} Tests angekündigt\n")
        (folder / "rc").write_text(str(self.rc))


class DeviceVerdictTest(unittest.TestCase):
    def verify(self, *runs: Run, known: tuple[str, ...] | None) -> tuple[int, str, set[str], list[str]]:
        """Runs verify.sh over RUNS; returns its exit code, the line with its verdict, the judged tests and the commands."""
        folder = self.folder = temporary.folder(self)
        (folder / ".claude").mkdir()
        shutil.copy(ROOT / ".claude" / "verify.sh", folder / ".claude" / "verify.sh")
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
            "VERIFY_KNOWN_FAILURES": "",
        }
        if known == MISSING:
            env["VERIFY_KNOWN_FAILURES"] = str(folder / "missing.txt")
        elif known is not None:
            listed = folder / "known.txt"
            listed.write_text("# a reason with # in it\n\n" + "".join(f"{CLASS}#{name}   why it fails\n" for name in known))
            env["VERIFY_KNOWN_FAILURES"] = str(listed)
        command = [str(folder / ".claude" / "verify.sh"), "--device", "--device-only", "--variant", "quer20"]
        result = subprocess.run(command, env=env, capture_output=True, text=True, timeout=60)
        summary = result.stdout[result.stdout.index("=== verify.sh Ergebnis") :].splitlines()
        verdict = next(line for line in summary if line.startswith(("PASS", "WARN", "FAIL")))
        judged = folder / ".claude" / "verify-out" / "device-quer20.judged"
        lines = {line.replace(f"{CLASS}#", "") for line in judged.read_text().splitlines()} if judged.exists() else set()
        commands = [path.read_text() for path in sorted((folder / "runs").glob("command-*"))]
        return result.returncode, verdict, lines, commands

    def test_only_listed_failures_are_a_warning_that_names_them(self) -> None:
        code, verdict, judged, commands = self.verify(Run(a="failed", b="passed", c="skipped"), known=("a", "b", "c", "elsewhere"))
        self.assertEqual((code, verdict.split()[0]), (0, "WARN"))
        self.assertIn(f"{CLASS}#a", verdict)
        # b is listed but green; c was skipped and "elsewhere" ran in another shard, so neither says it passes.
        self.assertEqual(judged, {"known a", "passes b"})
        self.assertEqual(len(commands), 1)

    def test_a_failure_off_the_list_is_red_and_named(self) -> None:
        code, verdict, judged, _ = self.verify(Run(a="failed", b="failed", c="passed"), known=("a",))
        self.assertEqual((code, verdict.split()[0]), (1, "FAIL"))
        self.assertEqual(judged, {"known a", "new b"})

    def test_a_green_run_names_the_listed_tests_that_pass(self) -> None:
        code, verdict, judged, _ = self.verify(Run(a="passed", b="passed"), known=("a",))
        self.assertEqual((code, verdict.split()[0]), (0, "PASS"))
        self.assertEqual(judged, {"passes a"})

    def test_listed_failures_do_not_hide_what_else_went_wrong_in_the_run(self) -> None:
        runs = {
            "the display never stood across (device-variant.sh)": Run(a="failed", rc=3),
            "ended at the variant's time limit": Run(a="failed", rc=143),
            "tests missing: the runner stopped early": Run(a="failed", announced=2),
            "the number of tests is unknown": Run(a="failed", announced=""),
            "Gradle failed for another reason": Run(a="failed", log="> Could not install the APK\n"),
            "listed test crashed": Run(a="failed", log=FAILING + "Process crashed.\n"),
            "listed test lost its process": Run(a="failed", log=FAILING + "hang-guard: a endete ohne Ergebnis (Prozess weg)\n"),
            "listed test's process is gone in the results": Run(a="failed", crashed=("a",)),
            "partial green shard": Run(a="passed", announced=2),
            "empty green shard": Run(),
            "green despite failing XML": Run(a="failed", rc=0),
            "no results at all": Run(rc=1),
        }
        for name, run in runs.items():
            with self.subTest(name):
                code, verdict, _, _ = self.verify(run, known=("a",))
                self.assertEqual((code, verdict.split()[0]), (1, "FAIL"))

    def test_a_listed_hang_needs_a_passing_result_for_that_test(self) -> None:
        for second in (Run(), Run(b="passed"), Run(a="skipped"), Run(a="failed", hung=("a",))):
            code, verdict, _, commands = self.verify(Run(a="failed", hung=("a",)), second, known=("a",))
            self.assertEqual((code, verdict.split()[0], len(commands)), (1, "FAIL", 2))

    def test_without_a_list_every_failure_is_red(self) -> None:
        code, verdict, judged, _ = self.verify(Run(a="failed"), known=None)
        self.assertEqual((code, verdict.split()[0]), (1, "FAIL"))
        self.assertEqual(judged, set())

    def test_a_missing_list_is_red_before_any_test_runs(self) -> None:
        code, verdict, _, commands = self.verify(Run(a="passed"), known=MISSING)
        self.assertEqual((code, verdict.split()[0], commands), (1, "FAIL", []))

    def test_a_hung_test_runs_once_more_alone_also_next_to_listed_failures(self) -> None:
        for known, first in ((None, Run(h="failed", hung=("h",))), (("a",), Run(a="failed", h="failed", hung=("h",)))):
            with self.subTest(known=known):
                code, verdict, judged, commands = self.verify(first, Run(h="passed"), known=known)
                self.assertEqual((code, verdict.split()[0]), (0, "WARN"))
                self.assertIn(f"{CLASS}#h", verdict)
                self.assertTrue(commands[1].endswith(f".class={CLASS}#h\n"), commands[1])
                self.assertEqual(judged, {"known a"} if known else set())
                code, verdict, judged, _ = self.verify(first, Run(h="failed", hung=("h",)), known=known)
                self.assertEqual((code, verdict.split()[0]), (1, "FAIL"))
                self.assertEqual(judged, {"known a", "new h"} if known else set())

    def test_a_test_the_system_ended_as_not_responding_is_no_crash_next_to_listed_failures(self) -> None:
        log = FAILING + f"hang-guard: {CLASS}#h endete ohne Ergebnis (Prozess weg)\n"
        first = Run(a="failed", h="failed", hung=("h",), log=log)
        code, verdict, judged, commands = self.verify(first, Run(h="passed"), known=("a",))
        self.assertEqual((code, verdict.split()[0], judged, len(commands)), (0, "WARN", {"known a"}, 2))

    def test_a_crash_next_to_a_hang_is_red_at_once(self) -> None:
        lost = f"hang-guard: {CLASS}#a endete ohne Ergebnis (Prozess weg)\n"
        for name, first in {
            "in the results": Run(a="failed", h="failed", hung=("h",), crashed=("a",)),
            "in the guard's log": Run(a="failed", h="failed", hung=("h",), log=FAILING + lost),
        }.items():
            for known in (None, ("a",)):
                with self.subTest(name, known=known):
                    code, verdict, _, commands = self.verify(first, Run(h="passed"), known=known)
                    self.assertEqual((code, verdict.split()[0], len(commands)), (1, "FAIL", 1))

    def test_only_the_guarded_test_can_report_its_own_process_loss(self) -> None:
        crash = f"Test instrumentation process crashed. Check {CLASS}#h.txt for details"
        for first in (
            Run(a="failed", h="failed", hung=("h",), messages={"a": crash}),
            Run(h="failed", hung=("h",), messages={"h": "java.lang.AssertionError: " + crash}),
            Run(h="failed", hung=("h",), announced=2),
            Run(h="failed", hung=("h",), log=FAILING + "INSTRUMENTATION_FAILED"),
            Run(a="failed", hung=("h",)),
        ):
            for known in (None, ("a",)):
                with self.subTest(first=vars(first), known=known):
                    code, verdict, _, commands = self.verify(first, Run(h="passed"), known=known)
                    self.assertEqual((code, verdict.split()[0], len(commands)), (1, "FAIL", 1))

    def test_both_hung_tests_must_pass_on_the_single_retry(self) -> None:
        first = Run(a="failed", h="failed", j="failed", hung=("j", "h"))
        for second, expected in ((Run(h="passed", j="passed"), "WARN"), (Run(h="passed"), "FAIL")):
            code, verdict, _, commands = self.verify(first, second, known=("a",))
            self.assertEqual((code, verdict.split()[0], len(commands)), (int(expected == "FAIL"), expected, 2))

    def test_a_hung_test_next_to_a_new_failure_is_red_at_once(self) -> None:
        code, verdict, judged, commands = self.verify(Run(h="failed", b="failed", hung=("h",)), known=("a",))
        self.assertEqual((code, verdict.split()[0], len(commands)), (1, "FAIL", 1))
        self.assertEqual(judged, {"new b", "new h"})

    def diagnostics(self) -> set[str]:
        """The files the last run left for CI to upload."""
        root = self.folder / ".claude" / "verify-out" / "device-quer20-diagnostics"
        return {str(path.relative_to(root)) for path in root.rglob("*") if path.is_file()}

    def test_a_red_run_leaves_the_diagnostics_of_its_failed_tests(self) -> None:
        self.verify(Run(a="failed", ab="passed", b="failed", h="failed", hung=("h",)), known=("a",))
        # Neither of the known failure nor of the test that passed.
        expected = {"b.logcat.txt", "b.screen-at-pause.png", "h.logcat.txt", "h.window-at-hang.txt"}
        self.assertEqual(self.diagnostics(), {f"SomeFlowTest.{file}" for file in expected})

    def test_a_hang_keeps_its_diagnostics_whether_or_not_the_second_run_is_green(self) -> None:
        first = {"SomeFlowTest.h.logcat.txt", "SomeFlowTest.h.window-at-hang.txt"}
        self.verify(Run(h="failed", hung=("h",)), Run(h="passed"), known=None)
        self.assertEqual(self.diagnostics(), first)
        self.verify(Run(h="failed", hung=("h",)), Run(h="failed"), known=None)
        self.assertEqual(self.diagnostics(), first | {"again/SomeFlowTest.h.logcat.txt", "again/SomeFlowTest.h.screen-at-pause.png"})

    def test_green_runs_and_known_failures_leave_no_diagnostics(self) -> None:
        for run in (Run(a="passed"), Run(a="failed", b="passed")):
            self.verify(run, known=("a",))
            self.assertEqual(self.diagnostics(), set())

    def test_when_everything_fails_only_the_first_tests_leave_diagnostics(self) -> None:
        self.verify(Run(**{f"t{number}": "failed" for number in range(9)}, hung=("t8",)), known=None)
        expected = {f"SomeFlowTest.t{number}.{file}" for number in range(5) for file in ("logcat.txt", "screen-at-pause.png")}
        self.assertEqual(self.diagnostics(), expected | {"README.txt"})


if __name__ == "__main__":
    unittest.main()
