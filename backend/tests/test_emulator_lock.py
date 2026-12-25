"""Who gets which emulator from .claude/emulator-lock.sh, and what .claude/emulator-pool.sh stops.

The locks are the real ones, in a scratch folder. Only adb is a stand-in: each emulator is a folder, and a file in it is
something about it that adb would report."""

import contextlib
import os
import re
import shutil
import signal
import subprocess
import sys
import time
import unittest
from pathlib import Path

import temporary
from test_hang_guard import executable

ROOT = Path(__file__).resolve().parents[2]
ADB = r"""#!/usr/bin/env bash
if [ "$1" = devices ]; then
  echo "List of devices attached"
  for d in "$DEVICES"/emulator-*; do [ -d "$d" ] && printf '%s\t%s\n' "${d##*/}" "$(cat "$d/state")"; done
  exit 0
fi
d="$DEVICES/$2"; shift 2
[ -d "$d" ] || { echo "error: device not found" >&2; exit 1; }
echo "$*" >> "$DEVICES/calls"
case "$*" in
  *sys.boot_completed*) [ "$(cat "$d/state")" = device ] && echo 1; [ ! -e "$d/ends-after-a-look" ] || rm -r "$d" ;;
  *"dumpsys window"*) echo "  mCurrentFocus=Window{5d20d2 u0 $(cat "$d/dialog" 2>/dev/null || echo com.launcher/com.launcher.Home)}" ;;
  *"pm path com.google.android.gms"|*"pm path com.android.systemui"|*"pm path android") echo package:/an.apk ;;
  *"pm path "*) exit 1 ;;
  *"am force-stop"*) [ -e "$d/stubborn" ] || rm -f "$d/dialog" ;;
  *"settings get global wifi_on; settings get global mobile_data"*)
    for radio in wifi_on mobile_data; do if [ -e "$d/$radio-0" ]; then echo 0; else echo 1; fi; done ;;
  *"svc wifi disable; svc data disable"*) touch "$d/wifi_on-0" "$d/mobile_data-0" ;;
  *"svc wifi enable; svc data enable"*) rm -f "$d/wifi_on-0" "$d/mobile_data-0" ;;
  # The network that was switched off goes down a moment later, at the second look at it. Until then it still answers.
  *"dumpsys connectivity"*)
    if [ ! -e "$d/going-down" ]; then echo "Active default network: none"; exit; fi
    echo "Active default network: 100"
    if [ -s "$d/going-down" ]; then rm "$d/going-down"; else echo looked > "$d/going-down"; fi ;;
  *ping*) if [ -e "$d/going-down" ]; then echo "PING by the old network" | tee "$d/too-early"; elif [ -e "$d/wifi_on-0" ] || [ -e "$d/no-network" ]; then echo "ping: unknown host"; exit 2; else echo "PING api"; fi ;;
  "emu kill") rm -r "$d" ;;
esac
"""


class EmulatorLockTest(unittest.TestCase):
    def setUp(self) -> None:
        self.devices = temporary.folder(self)
        self.bin = temporary.folder(self)
        self.locks = temporary.folder(self)
        self.lock = self.locks / "emulator-5554.lock"
        executable(self.bin / "adb", ADB)
        self.env = {key: value for key, value in os.environ.items() if key != "ANDROID_SERIAL" and not key.startswith("QUERVIA_")}
        self.env |= {
            "PATH": f"{self.bin}{os.pathsep}{os.environ['PATH']}",
            "DEVICES": str(self.devices),
            "QUERVIA_LOCKS": str(self.locks),
            "QUERVIA_LOCK_WAIT": "0",
            "QUERVIA_NETWORK_WAIT": "0",
        }

    def emulator(self, serial: str = "emulator-5554", state: str = "device", **files: str) -> Path:
        folder = self.devices / serial
        folder.mkdir()
        (folder / "state").write_text(state)
        for name, text in files.items():
            (folder / name.replace("_", "-")).write_text(text)
        return folder

    def start(self, script: str, **env: str) -> subprocess.Popen[str]:
        """The lock running SCRIPT in a process group of its own, which is gone when the test ends."""
        command = [str(ROOT / ".claude" / "emulator-lock.sh"), "bash", "-c", script]
        output = subprocess.PIPE
        process = subprocess.Popen(command, env=self.env | env, stdout=output, stderr=output, text=True, start_new_session=True)

        def end() -> None:
            with contextlib.suppress(ProcessLookupError):
                os.killpg(process.pid, signal.SIGKILL)
            process.communicate()

        self.addCleanup(end)
        return process

    def run_locked(self, script: str = 'echo "$ANDROID_SERIAL"', **env: str) -> tuple[int, str, str]:
        process = self.start(script, **env)
        out, err = process.communicate(timeout=60)
        return process.returncode, out.strip(), err

    def wait_for(self, path: Path) -> None:
        end = time.monotonic() + 20
        while not path.exists():
            self.assertLess(time.monotonic(), end, f"{path} did not appear")
            time.sleep(0.05)

    def hold(self, script: str = "sleep 300", **env: str) -> subprocess.Popen[str]:
        """The lock, held by a command that runs SCRIPT."""
        holder = self.start(f'touch "$DEVICES/started"; {script}', **env)
        self.wait_for(self.devices / "started")
        return holder

    def test_a_free_emulator_is_handed_out_and_free_again_afterwards(self) -> None:
        self.emulator()
        self.emulator("emulator-5556")
        self.hold(ANDROID_SERIAL="emulator-5556")
        self.assertEqual(self.run_locked()[:2], (0, "emulator-5554"))
        self.assertEqual(self.run_locked("exit 7")[0], 7)
        self.assertEqual(self.run_locked()[:2], (0, "emulator-5554"))

    def test_a_held_emulator_is_waited_for_and_its_holder_named(self) -> None:
        self.emulator()
        holder = self.hold("sleep 300 # the tests")
        code, out, err = self.run_locked()
        self.assertEqual((code, out), (75, ""))
        self.assertRegex(err, rf"{holder.pid} .*the tests")

    def test_waiters_get_the_lock_one_after_the_other(self) -> None:
        self.emulator()
        script = 'mkdir "$DEVICES/alone" || exit 9; sleep 1; rmdir "$DEVICES/alone"'
        waiters = [self.start(script, QUERVIA_LOCK_WAIT="30") for _ in range(3)]
        for waiter in waiters:
            waiter.communicate(timeout=60)
        # 9 is a command that met another one.
        self.assertEqual([waiter.returncode for waiter in waiters], [0, 0, 0])

    def test_a_killed_holder_frees_its_locks_whatever_it_left_running(self) -> None:
        self.emulator()
        # What it started stands for a Gradle daemon or an emulator, and is still there.
        holder = self.hold(QUERVIA_GATEWAY_LOCK="1")
        self.assertEqual(self.run_locked()[0], 75)
        os.kill(holder.pid, signal.SIGKILL)
        holder.wait()
        self.assertEqual(self.run_locked(QUERVIA_GATEWAY_LOCK="1")[:2], (0, "emulator-5554"))

    def test_a_holder_killed_while_it_takes_the_lock_leaves_nothing_to_clear(self) -> None:
        self.emulator()
        for program in ("date", "python3"):
            with self.subTest(program):
                killing = temporary.folder(self)
                executable(killing / program, "#!/bin/sh\nkill -KILL $PPID\n")
                code, _, _ = self.run_locked(PATH=f"{killing}{os.pathsep}{self.env['PATH']}")
                self.assertEqual(code, -signal.SIGKILL)
                self.assertEqual(self.run_locked()[:2], (0, "emulator-5554"))

    def test_the_end_of_a_command_is_waited_for_when_the_lock_is_told_to_end(self) -> None:
        self.emulator()
        holder = self.hold('until [ -e "$DEVICES/end" ]; do sleep 0.1; done')
        holder.terminate()
        self.assertEqual(self.run_locked()[0], 75)
        (self.devices / "end").touch()
        self.assertEqual(holder.wait(timeout=20), 143)

    @unittest.skipUnless(Path("/proc/self/fd").exists(), "the holder of a deleted file is only known on Linux")
    def test_a_deleted_lock_file_does_not_free_a_lock_that_is_held(self) -> None:
        self.emulator()
        holder = self.hold(QUERVIA_GATEWAY_LOCK="1")
        shutil.rmtree(self.locks)
        self.assertEqual(self.run_locked()[0], 75)
        self.assertEqual(self.run_locked(QUERVIA_GATEWAY_LOCK="1")[0], 75)
        os.kill(holder.pid, signal.SIGKILL)
        holder.wait()
        self.assertEqual(self.run_locked()[:2], (0, "emulator-5554"))

    def test_a_lock_file_that_is_deleted_while_it_is_being_locked_is_not_the_lock(self) -> None:
        self.emulator()
        # The file goes between its opening and its locking.
        executable(self.bin / "python3", f'#!/bin/sh\nrm "{self.lock}"\nexec "{sys.executable}" "$@"\n')
        self.assertEqual(self.run_locked()[0], 75)

    def test_without_a_folder_to_write_to_it_fails_at_once(self) -> None:
        self.emulator()
        self.locks.chmod(0o500)
        self.addCleanup(self.locks.chmod, 0o700)
        for folder in (self.locks, self.locks / "missing"):
            with self.subTest(folder):
                begin = time.monotonic()
                code, out, err = self.run_locked(QUERVIA_LOCKS=str(folder), QUERVIA_LOCK_WAIT="30")
                self.assertEqual((code, out), (2, ""))
                self.assertIn(f"cannot lock {folder}", err)
                self.assertLess(time.monotonic() - begin, 20)

    def test_without_an_emulator_only_who_starts_one_gets_the_lock(self) -> None:
        for pin in ({}, {"ANDROID_SERIAL": "emulator-5556"}):
            with self.subTest(pin):
                code, out, err = self.run_locked(**pin)
                self.assertEqual((code, out), (69, ""))
                self.assertIn("no usable emulator", err)
                serial = pin.get("ANDROID_SERIAL", "emulator-5554")
                self.assertEqual(self.run_locked(QUERVIA_LOCK_START="1", **pin)[:2], (0, serial))
        self.emulator(state="offline")
        code, _, err = self.run_locked()
        self.assertEqual(code, 69)
        self.assertIn("offline", err)

    def test_an_emulator_that_ended_before_its_lock_was_taken_is_not_handed_out(self) -> None:
        self.emulator(ends_after_a_look="")
        code, out, err = self.run_locked()
        self.assertEqual((code, out), (69, ""))
        self.assertIn("emulator-5554 is unusable: it has ended", err)

    def test_a_system_dialog_is_cleared_before_the_emulator_is_handed_out(self) -> None:
        for title, package in {
            "Application Not Responding: com.android.systemui": "com.android.systemui",
            "Application Not Responding: com.google.android.gms.persistent": "com.google.android.gms",
            "Application Error: com.google.android.gms:remote": "com.google.android.gms",
        }.items():
            with self.subTest(title):
                device = self.emulator(dialog=title)
                code, out, err = self.run_locked()
                self.assertEqual((code, out), (0, "emulator-5554"))
                self.assertIn(title, err)
                self.assertIn(f"shell am force-stop {package}\n", (self.devices / "calls").read_text())
                shutil.rmtree(device)

    def test_an_emulator_whose_dialog_stays_is_unusable_and_another_one_is_taken(self) -> None:
        # The process belongs to the system itself, which is never ended.
        self.emulator("emulator-5556", dialog="Application Not Responding: android.process.media", stubborn="")
        code, _, err = self.run_locked()
        self.assertEqual(code, 69)
        self.assertIn("emulator-5556 is unusable", err)
        self.assertNotIn("force-stop", (self.devices / "calls").read_text())
        self.emulator()
        self.assertEqual(self.run_locked()[:2], (0, "emulator-5554"))

    def test_a_running_emulator_that_is_unusable_is_not_handed_out_to_be_started(self) -> None:
        self.emulator(dialog="Application Not Responding: com.android.systemui", stubborn="")
        self.assertEqual(self.run_locked(QUERVIA_LOCK_START="1")[0], 69)

    def test_a_network_that_an_ended_test_switched_off_is_on_again(self) -> None:
        device = self.emulator()
        for radio in ("wifi_on", "mobile_data"):
            (device / f"{radio}-0").touch()
        (device / "going-down").touch()
        self.assertEqual(self.run_locked(QUERVIA_GATEWAY_LOCK="1")[:2], (0, "emulator-5554"))
        self.assertEqual([path.name for path in device.iterdir()], ["state"])

    def test_only_a_run_against_the_server_needs_the_network(self) -> None:
        self.emulator(no_network="")
        self.assertEqual(self.run_locked()[0], 0)
        code, out, err = self.run_locked(QUERVIA_GATEWAY_LOCK="1")
        self.assertEqual((code, out), (69, ""))
        self.assertIn("no network", err)
        self.assertIn("api.quervia.de", err)

    def test_one_run_against_the_server_at_a_time(self) -> None:
        self.emulator()
        self.emulator("emulator-5556")
        self.hold(QUERVIA_GATEWAY_LOCK="1")
        self.assertEqual(self.run_locked(QUERVIA_GATEWAY_LOCK="1")[0], 75)
        self.assertEqual(self.run_locked()[0], 0)

    def test_the_pool_stops_free_emulators_only(self) -> None:
        self.emulator()
        self.emulator("emulator-5556")
        self.hold(ANDROID_SERIAL="emulator-5556")
        status = subprocess.run([str(ROOT / ".claude" / "emulator-pool.sh")], env=self.env, capture_output=True, text=True, timeout=60)
        self.assertRegex(status.stdout, re.compile(r"^emulator-5554 +device +free$", re.MULTILINE))
        self.assertRegex(status.stdout, re.compile(r"^emulator-5556 +device +held: .*sleep 300", re.MULTILINE))
        command = [str(ROOT / ".claude" / "emulator-pool.sh"), "stop"]
        run = subprocess.run(command, env=self.env, capture_output=True, text=True, timeout=60)
        self.assertEqual(run.returncode, 1)
        self.assertRegex(run.stdout, re.compile(r"^emulator-5554 stopped$", re.MULTILINE))
        self.assertRegex(run.stdout, re.compile(r"^emulator-5556 held .*keeps running$", re.MULTILINE))
        self.assertEqual([path.name for path in self.devices.glob("emulator-*")], ["emulator-5556"])


if __name__ == "__main__":
    unittest.main()
