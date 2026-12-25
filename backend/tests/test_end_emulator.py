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

    def step(self, limit: int, lasts: int, code: int = 0) -> tuple[int, str, float]:
        """A step with an emulator that LASTS so many seconds, whose tests exit with CODE: its exit code, output and duration."""
        script = f'"{self.emulator}" {lasts} & "{SCRIPT}" {limit} sh -c "echo tests; exit {code}"'
        env = os.environ | {"ANDROID_HOME": str(self.sdk), "RUNNER_TEMP": str(self.folder)}
        start = time.monotonic()
        run = subprocess.run(["bash", "-c", script], env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, timeout=50)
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
        env = os.environ | {"ANDROID_HOME": str(self.sdk), "RUNNER_TEMP": str(self.folder)}
        emulator = subprocess.Popen([str(self.emulator), "30"])
        try:
            run = subprocess.run([str(SCRIPT), "1", "sleep", "4"], env=env, timeout=50)
            self.assertEqual((run.returncode, emulator.poll()), (0, None))
        finally:
            emulator.kill()
            emulator.wait()

    def test_a_missing_argument_ends_red(self) -> None:
        for arguments in ([], ["60"], ["soon", "true"]):
            with self.subTest(arguments):
                env = os.environ | {"ANDROID_HOME": str(self.sdk), "RUNNER_TEMP": str(self.folder)}
                self.assertEqual(subprocess.run([str(SCRIPT), *arguments], env=env, capture_output=True, timeout=50).returncode, 2)

    def test_every_emulator_of_the_workflow_has_the_limit(self) -> None:
        steps = re.split(r"\n      - ", WORKFLOW.read_text())
        emulators = [step for step in steps if "uses: reactivecircus/android-emulator-runner@" in step]
        self.assertEqual(len(emulators), 2)
        for step in emulators:
            self.assertRegex(step, r"\n          script: \.github/ci/end-emulator\.sh \d+ \.github/ci/\S+\.sh")
            self.assertRegex(step, r"(^|\n        )timeout-minutes: \d+\n")


if __name__ == "__main__":
    unittest.main()
