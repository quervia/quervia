"""How .github/ci/end-emulator.sh ends a CI emulator that does not end by itself, without touching the result of its tests.

GitHub's step lasts until every process that holds its output has gone. subprocess.run waits for the same."""

import os
import re
import shutil
import subprocess
import time
import unittest
from pathlib import Path

import temporary
from test_hang_guard import executable

ROOT = Path(__file__).resolve().parents[2]
SCRIPT = ROOT / ".github" / "ci" / "end-emulator.sh"
WORKFLOW = ROOT / ".github" / "workflows" / "android-device.yml"


class EndEmulatorTest(unittest.TestCase):
    def setUp(self) -> None:
        self.folder = temporary.folder(self)
        self.sdk = self.folder / "sdk"
        # A real program under the SDK's path, as the watch finds the emulator by it. It keeps its name: where coreutils are one
        # binary, that decides which program runs.
        self.emulator = self.sdk / "emulator" / "sleep"
        self.emulator.parent.mkdir(parents=True)
        shutil.copy(shutil.which("sleep") or "sleep", self.emulator)
        self.killed = self.folder / "emulator-killed.txt"
        self.env = os.environ | {"ANDROID_HOME": str(self.sdk), "RUNNER_TEMP": str(self.folder)}

    def step(self, limit: int, lasts: int, code: int = 0) -> tuple[int, str, float]:
        """A step with an emulator that LASTS so many seconds, whose tests exit with CODE: its exit code, output and duration."""
        script = f'"{self.emulator}" {lasts} & "{SCRIPT}" {limit} sh -c "echo tests; exit {code}"'
        start = time.monotonic()
        run = subprocess.run(["bash", "-c", script], env=self.env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, timeout=50)
        return run.returncode, run.stdout, time.monotonic() - start

    def test_an_emulator_that_does_not_end_is_killed_and_the_result_of_the_tests_stays(self) -> None:
        for code in (0, 1, 7):
            with self.subTest(code):
                self.killed.unlink(missing_ok=True)
                result, output, seconds = self.step(limit=2, lasts=60, code=code)
                self.assertEqual((result, output), (code, "tests\n"))
                self.assertLess(seconds, 30)
                self.assertIn(str(self.emulator), self.killed.read_text())

    def test_an_emulator_that_ends_in_time_leaves_no_trace(self) -> None:
        self.assertEqual(self.step(limit=30, lasts=2)[:2], (0, "tests\n"))
        self.assertFalse(self.killed.exists())

    def test_the_tests_may_take_longer_than_the_limit(self) -> None:
        emulator = subprocess.Popen([str(self.emulator), "30"])
        try:
            run = subprocess.run([str(SCRIPT), "1", "sleep", "4"], env=self.env, timeout=50)
            self.assertEqual((run.returncode, emulator.poll()), (0, None))
        finally:
            emulator.kill()
            emulator.wait()

    def test_the_next_emulator_is_left_alone(self) -> None:
        # The first one ends and the next one starts between two looks of the watch.
        emulators = subprocess.Popen(["bash", "-c", '"$1" 2; "$1" 6; exit $?', "emulators", str(self.emulator)])
        self.assertEqual(subprocess.run([str(SCRIPT), "4", "true"], env=self.env, timeout=50).returncode, 0)
        self.assertEqual(emulators.wait(timeout=50), 0)
        self.assertFalse(self.killed.exists())

    def test_an_emulator_started_right_after_is_left_alone(self) -> None:
        # A slow ps: whatever the script still looks up after it has ended, it looks up once the next emulator runs.
        executable(self.folder / "ps", f'#!/bin/sh\nsleep 1\nexec "{shutil.which("ps")}" "$@"\n')
        env = self.env | {"PATH": f"{self.folder}{os.pathsep}{os.environ['PATH']}"}
        self.assertEqual(subprocess.run([str(SCRIPT), "1", "true"], env=env, timeout=50).returncode, 0)
        emulator = subprocess.Popen([str(self.emulator), "6"])
        self.assertEqual(emulator.wait(timeout=50), 0)
        self.assertFalse(self.killed.exists())

    def test_a_missing_argument_ends_red(self) -> None:
        for arguments in ([], ["60"], ["soon", "true"]):
            with self.subTest(arguments):
                self.assertEqual(subprocess.run([str(SCRIPT), *arguments], env=self.env, capture_output=True, timeout=50).returncode, 2)

    def test_the_emulator_that_takes_the_snapshot_has_the_limit(self) -> None:
        steps = re.split(r"\n      - ", WORKFLOW.read_text())
        emulators = [step for step in steps if "uses: reactivecircus/android-emulator-runner@" in step]
        self.assertEqual(len(emulators), 1)
        for step in emulators:
            self.assertRegex(step, r"\n          script: \.github/ci/end-emulator\.sh \d+ \.github/ci/\S+\.sh")
            self.assertRegex(step, r"(^|\n        )timeout-minutes: \d+\n")


if __name__ == "__main__":
    unittest.main()
