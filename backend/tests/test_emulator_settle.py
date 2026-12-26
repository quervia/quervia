"""How .github/ci/emulator-settle.sh brings the CI emulator to rest: whose dialog it ends, and when it ends red instead."""

import os
import shutil
import subprocess
import unittest
from pathlib import Path

import temporary
from test_hang_guard import executable

SETTLE = Path(__file__).resolve().parents[2] / ".github" / "ci" / "emulator-settle.sh"

LAUNCHER = "com.google.android.apps.nexuslauncher"
AT_HOME = f"Window{{6a1 u0 {LAUNCHER}/{LAUNCHER}.NexusLauncherActivity}}"
INSTALLED = ["android", LAUNCHER, "com.google.android.gms", "com.google.android.googlesdksetup", "de.quervia.app.dev"]

# The device is files in $DEVICE: the focused window, the packages, the ANRs since boot, and every call that changes something.
# Ending the app that $DEVICE/hung names closes its dialog; the launcher then has the focus. Back closes nothing. A command that
# contains the text in $DEVICE/broken fails.
FAKE_ADB = """#!/usr/bin/env bash
broken=$(cat "$DEVICE/broken")
[ -z "$broken" ] || [[ "$*" != *"$broken"* ]] || exit 1
case "$*" in
  *"dumpsys window"*) printf '  mCurrentFocus=%s\\r\\n' "$(cat "$DEVICE/focus")" ;;
  *"pm list packages"*) sed 's/^/package:/; s/$/\\r/' "$DEVICE/packages" ;;
  *"logcat -d -b events"*) cat "$DEVICE/anrs" ;;
  *"am force-stop "*)
    echo "force-stop ${@: -1}" >> "$DEVICE/calls"
    [ "${@: -1}" != "$(cat "$DEVICE/hung")" ] || cp "$DEVICE/home" "$DEVICE/focus" ;;
  *"su 0 sh"*) cat > /dev/null; echo "empty memory" >> "$DEVICE/calls" ;;
  *"input keyevent "*|*"setprop "*) shift; echo "$*" >> "$DEVICE/calls" ;;
esac
"""
# One look at the device is one "sleep 5". The files of $DEVICE/later/N replace the device's at look N.
FAKE_SLEEP = """#!/usr/bin/env bash
echo >> "$DEVICE/looks"
later="$DEVICE/later/$(wc -l < "$DEVICE/looks" | tr -d ' ')"
[ ! -d "$later" ] || cp "$later"/* "$DEVICE"
exec "$REAL_SLEEP" 0.02
"""


def anr(process: str, time: str) -> str:
    return f"12-23 {time} I/am_anr  (  568): [0,1517,{process},814267973,Input dispatching timed out]\n"


def dialog(process: str, window: str = "ba00a62") -> str:
    return f"Window{{{window} u0 Application Not Responding: {process}}}"


class EmulatorSettleTest(unittest.TestCase):
    def setUp(self) -> None:
        self.folder = temporary.folder(self)
        self.device = self.folder / "device"
        executable(self.folder / "adb", FAKE_ADB)
        executable(self.folder / "sleep", FAKE_SLEEP)

    def settle(
        self, focus: str, hung: str = "", broken: str = "", later: dict[int, dict[str, str]] | None = None, limit: int = 30
    ) -> tuple[int, str]:
        """Runs the script on a new device whose focused window is FOCUS, a dialog that closes once the package HUNG is ended."""
        files = {"focus": focus, "home": AT_HOME, "hung": hung, "broken": broken, "anrs": "", "calls": ""}
        files["packages"] = "\n".join(INSTALLED) + "\n"
        shutil.rmtree(self.device, ignore_errors=True)
        self.device.mkdir()
        for name, text in files.items():
            (self.device / name).write_text(text)
        for look, changed in (later or {}).items():
            folder = self.device / "later" / str(look)
            folder.mkdir(parents=True)
            for name, text in changed.items():
                (folder / name).write_text(text)
        env = os.environ | {
            "PATH": f"{self.folder}{os.pathsep}{os.environ['PATH']}",
            "DEVICE": str(self.device),
            "REAL_SLEEP": str(shutil.which("sleep")),
            "SETTLE_LIMIT": str(limit),
        }
        run = subprocess.run([str(SETTLE)], env=env, capture_output=True, text=True, timeout=60)
        return run.returncode, run.stdout + run.stderr

    def calls(self) -> list[str]:
        return (self.device / "calls").read_text().splitlines()

    def looks(self) -> int:
        return len((self.device / "looks").read_text().splitlines())

    def settled(self) -> bool:
        """Whether the script marked the emulator as at rest, which the shards check after loading the snapshot."""
        return "setprop debug.ci.settled 1" in self.calls()

    def test_a_launcher_that_keeps_the_focus_for_a_minute_is_at_rest(self) -> None:
        code, output = self.settle(AT_HOME)
        self.assertEqual((0, True, 12), (code, self.settled(), self.looks()), output)
        self.assertEqual(1, self.calls().count("empty memory"))
        self.assertNotIn("::warning::", output)

    def test_ends_the_app_a_dialog_names_and_says_so(self) -> None:
        for process, package in {
            LAUNCHER: LAUNCHER,
            "com.google.android.googlesdksetup": "com.google.android.googlesdksetup",
            "com.google.android.gms.persistent": "com.google.android.gms",
            "com.google.android.gms:car": "com.google.android.gms",
        }.items():
            with self.subTest(process):
                code, output = self.settle(dialog(process), hung=package)
                self.assertEqual(0, code, output)
                ended = [f"force-stop {package}", "input keyevent KEYCODE_HOME", "empty memory", "setprop debug.ci.settled 1"]
                self.assertEqual(ended, self.calls())
                self.assertEqual(13, self.looks(), "a whole minute at rest after the dialog")
                self.assertIn("::warning::settle: dialogs of apps that did not respond: 1", output)

    def test_counts_each_dialog_once(self) -> None:
        second = {"focus": dialog("com.google.android.gms", "77"), "hung": "com.google.android.gms"}
        code, output = self.settle(dialog(LAUNCHER), hung="", later={3: {"hung": LAUNCHER}, 8: second})
        self.assertEqual(0, code, output)
        self.assertIn("did not respond: 2", output)

    def test_a_dialog_of_our_own_app_ends_red_and_is_left_alone(self) -> None:
        for process in ("de.quervia.app.dev", "de.quervia.app.dev:remote", "de.quervia.app"):
            with self.subTest(process):
                code, output = self.settle(dialog(process), hung="de.quervia.app.dev")
                self.assertEqual((1, []), (code, self.calls()), output)
                self.assertIn(f"::error::settle: our own app {process} does not respond", output)

    def test_never_ends_the_system_for_a_process_without_a_package(self) -> None:
        code, output = self.settle(dialog("android.process.media"), limit=0)
        self.assertEqual((1, []), (code, self.calls()), output)
        self.assertIn("no installed package for the process android.process.media", output)

    def test_a_dialog_that_stays_ends_red(self) -> None:
        code, output = self.settle(dialog(LAUNCHER), hung="", limit=1)
        self.assertEqual((1, False), (code, self.settled()), output)
        self.assertIn("did not come to rest within 1 s; dialogs of apps that did not respond: 1", output)

    def test_an_app_that_could_not_be_ended_is_said(self) -> None:
        code, output = self.settle(dialog(LAUNCHER), broken="force-stop", later={3: {"focus": AT_HOME}})
        self.assertEqual((0, 14), (code, self.looks()), output)
        self.assertIn(f"settle: could not end {LAUNCHER}", output)
        self.assertIn("::warning::settle: dialogs of apps that did not respond: 1", output)

    # From here on the dialogs are off: the system ends an app that does not respond, and only the event log tells.

    def test_an_app_that_stops_responding_starts_the_minute_again_up_to_the_last_look(self) -> None:
        for look in (5, 12):
            with self.subTest(look):
                code, output = self.settle(AT_HOME, later={look: {"anrs": anr(LAUNCHER, "17:19:59.492")}})
                self.assertEqual((0, look + 12), (code, self.looks()), output)

    def test_a_memory_that_cannot_be_emptied_only_leaves_the_snapshot_larger(self) -> None:
        code, output = self.settle(AT_HOME, broken="su 0 sh")
        self.assertEqual((0, True, 12), (code, self.settled(), self.looks()), output)
        self.assertIn("settle: the memory could not be emptied", output)

    def test_an_app_that_suffers_from_the_emptied_memory_starts_the_minute_again(self) -> None:
        code, output = self.settle(AT_HOME, later={11: {"anrs": anr(LAUNCHER, "17:19:59.492")}})
        self.assertEqual((0, 23), (code, self.looks()), output)

    def test_a_new_anr_that_pushes_the_old_one_out_of_the_log_starts_the_minute_again(self) -> None:
        old, new = anr(LAUNCHER, "17:19:59.492"), anr(LAUNCHER, "17:21:10.007")
        code, output = self.settle(AT_HOME, later={2: {"anrs": old}, 6: {"anrs": new}})
        self.assertEqual((0, 18), (code, self.looks()), output)

    def test_an_event_log_that_cannot_be_read_is_no_rest(self) -> None:
        code, output = self.settle(AT_HOME, broken="logcat", limit=1)
        self.assertEqual((1, False), (code, self.settled()), output)
        self.assertIn("settle: cannot read the event log", output)
        code, output = self.settle(AT_HOME, later={5: {"broken": "logcat"}, 6: {"broken": ""}})
        self.assertEqual((0, 17), (code, self.looks()), output)


if __name__ == "__main__":
    unittest.main()
