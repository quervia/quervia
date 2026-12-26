"""How .github/ci/start-emulator.sh starts the CI emulator: what the next steps find, and that it ends red when it cannot."""

import os
import subprocess
import time
import unittest
from pathlib import Path

import temporary
from test_hang_guard import executable

ROOT = Path(__file__).resolve().parents[2]
START = ROOT / ".github" / "ci" / "start-emulator.sh"

# Answers from the look on that $FOLDER/answers names, and notes every setting it is told.
FAKE_ADB = """#!/usr/bin/env bash
case "$*" in
  *"getprop sys.boot_completed"*)
    echo >> "$FOLDER/looks"
    [ "$(wc -l < "$FOLDER/looks")" -lt "$(cat "$FOLDER/answers")" ] || printf '1\\r\\n' ;;
  *"settings put"*) echo "$*" >> "$FOLDER/settings"; [ ! -e "$FOLDER/broken" ] ;;
esac
"""
FAKE_EMULATOR = """#!/usr/bin/env bash
echo "$*" > "$FOLDER/options"
echo 'INFO | Loading snapshot'
[ ! -e "$FOLDER/ends" ] || { echo 'no KVM'; exit 1; }
exec sleep 20
"""


class StartEmulatorTest(unittest.TestCase):
    def setUp(self) -> None:
        self.folder = temporary.folder(self)
        executable(self.folder / "adb", FAKE_ADB)
        emulator = self.folder / "sdk" / "emulator" / "emulator"
        emulator.parent.mkdir(parents=True)
        executable(emulator, FAKE_EMULATOR)
        (self.folder / "answers").write_text("3")

    def start(self, limit: int = 15) -> tuple[int, str, float]:
        env = os.environ | {
            "PATH": f"{self.folder}{os.pathsep}{os.environ['PATH']}",
            "FOLDER": str(self.folder),
            "ANDROID_HOME": str(self.folder / "sdk"),
            "RUNNER_TEMP": str(self.folder),
            "START_LIMIT": str(limit),
        }
        start = time.monotonic()
        run = subprocess.run([str(START), "-no-window"], env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, timeout=50)
        return run.returncode, run.stdout, time.monotonic() - start

    def test_returns_once_the_emulator_answers_and_leaves_it_running(self) -> None:
        code, output, seconds = self.start()
        self.assertEqual(0, code, output)
        # The fake runs 20 s: the step did not wait for its end.
        self.assertLess(seconds, 15)
        self.assertEqual(3, len((self.folder / "looks").read_text().splitlines()))
        self.assertEqual("-avd test -port 5554 -no-window -no-snapshot-save\n", (self.folder / "options").read_text())
        self.assertEqual(3, len((self.folder / "settings").read_text().splitlines()))
        self.assertIn("Loading snapshot", output)

    def test_an_emulator_that_ends_or_does_not_answer_ends_red_with_its_log(self) -> None:
        (self.folder / "answers").write_text("1000")
        code, output, _ = self.start(limit=1)
        self.assertEqual(1, code, output)
        self.assertIn("::error::the emulator did not answer within 1 s", output)
        self.assertIn("Loading snapshot", output)
        (self.folder / "ends").touch()
        code, output, seconds = self.start()
        self.assertEqual(1, code, output)
        self.assertLess(seconds, 10)
        self.assertIn("no KVM", output)

    def test_a_setting_that_fails_ends_red(self) -> None:
        (self.folder / "broken").touch()
        self.assertEqual(1, self.start()[0])


if __name__ == "__main__":
    unittest.main()
