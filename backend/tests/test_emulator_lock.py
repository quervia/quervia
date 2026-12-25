"""Who gets which emulator from .claude/emulator-lock.sh, and what .claude/emulator-pool.sh stops.

The locks are the real ones, in a scratch folder. Only adb is a stand-in: each emulator is a folder, and a file in it is
something about it that adb would report."""

import contextlib
import os
import re
import shutil
import signal
import subprocess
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
  *"settings get global "*) if [ -e "$d/${!#}-0" ]; then echo 0; else echo 1; fi ;;
  *"svc wifi enable"*) rm -f "$d/wifi_on-0" ;;
  *"svc data enable"*) rm -f "$d/mobile_data-0" ;;
  *ping*) if [ -e "$d/wifi_on-0" ] || [ -e "$d/no-network" ]; then echo "ping: unknown host"; exit 2; else echo "PING api"; fi ;;
  "emu kill") rm -r "$d" ;;
esac
"""
# The first process to remove an abandoned lock is quick, the next one slow: it would remove the lock the first has taken since.
STAGGERED_RM = """#!/usr/bin/env bash
case "$*" in
  *.lock/owner*) if mkdir "$DEVICES/first" 2>/dev/null; then sleep 0.5; else sleep 1.5; fi ;;
esac
exec "$REAL_RM" "$@"
"""


def gone() -> int:
    """The number of a process that has ended."""
    process = subprocess.Popen(["true"])
    process.wait()
    return process.pid


class EmulatorLockTest(unittest.TestCase):
    def setUp(self) -> None:
        self.devices = temporary.folder(self)
        self.bin = temporary.folder(self)
        self.locks = temporary.folder(self)
        self.lock = self.locks / "emulator.lock"
        self.lock_5556 = self.locks / "emulator-5556.lock"
        self.gateway = self.locks / "emulator-gateway.lock"
        executable(self.bin / "adb", ADB)
        self.env = {key: value for key, value in os.environ.items() if key != "ANDROID_SERIAL" and not key.startswith("QUERVIA_")}
        self.env |= {
            "PATH": f"{self.bin}{os.pathsep}{os.environ['PATH']}",
            "DEVICES": str(self.devices),
            "QUERVIA_LOCK": str(self.lock),
            "QUERVIA_LOCK_WAIT": "0",
            "QUERVIA_NETWORK_WAIT": "0",
            "REAL_RM": shutil.which("rm") or "rm",
        }

    def emulator(self, serial: str = "emulator-5554", state: str = "device", **files: str) -> Path:
        folder = self.devices / serial
        folder.mkdir()
        (folder / "state").write_text(state)
        for name, text in files.items():
            (folder / name.replace("_", "-")).write_text(text)
        return folder

    def held(self, lock: Path, owner: str) -> None:
        lock.mkdir()
        (lock / "owner").write_text(owner)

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

    def assert_free(self) -> None:
        self.assertEqual([path.name for path in self.locks.iterdir() if path.is_dir()], [])

    def test_a_free_emulator_is_handed_out_and_free_again_afterwards(self) -> None:
        self.emulator()
        self.emulator("emulator-5556")
        self.held(self.lock_5556, f"{os.getpid()} 12:00:00 /somewhere [emulator-5556] tests")
        self.assertEqual(self.run_locked()[:2], (0, "emulator-5554"))
        self.assertEqual(self.run_locked("exit 7")[0], 7)
        self.assertTrue(self.lock_5556.exists())
        self.assertFalse(self.lock.exists())

    def test_a_held_emulator_is_waited_for_and_its_holder_named(self) -> None:
        self.emulator()
        for owner in (f"{os.getpid()} 12:00:00 /somewhere [emulator-5554] tests", "by hand"):
            with self.subTest(owner):
                self.held(self.lock, owner)
                code, out, err = self.run_locked()
                self.assertEqual((code, out), (75, ""))
                self.assertIn(owner, err)
                shutil.rmtree(self.lock)

    def test_a_lock_without_a_device_blocks_the_whole_pool(self) -> None:
        self.emulator()
        self.emulator("emulator-5556")
        self.lock.mkdir()
        self.assertEqual(self.run_locked()[0], 75)

    def test_only_one_of_two_waiters_takes_over_an_abandoned_lock(self) -> None:
        self.emulator()
        self.held(self.lock, f"{gone()} 12:00:00 /somewhere [emulator-5554] tests")
        executable(self.bin / "rm", STAGGERED_RM)
        script = 'mkdir "$DEVICES/alone" || exit 9; sleep 3; rmdir "$DEVICES/alone"'
        waiters = [self.start(script, QUERVIA_LOCK_WAIT="30") for _ in range(2)]
        for waiter in waiters:
            waiter.communicate(timeout=60)
        # One after the other; 9 is a command that met the other one.
        self.assertEqual([waiter.returncode for waiter in waiters], [0, 0])
        self.assert_free()

    def test_a_killed_holder_frees_the_lock_whoever_has_its_number_and_whatever_it_left_running(self) -> None:
        self.emulator()
        # Stands for a Gradle daemon or an emulator: started under the lock, and still there.
        holder = self.start('touch "$DEVICES/started"; sleep 300')
        self.wait_for(self.devices / "started")
        self.assertEqual(self.run_locked()[0], 75)
        os.kill(holder.pid, signal.SIGKILL)
        holder.wait()
        # The number of the killed holder now belongs to a process that has nothing to do with it.
        owner = self.lock / "owner"
        owner.write_text(owner.read_text().replace(str(holder.pid), str(os.getpid()), 1))
        self.assertEqual(self.run_locked()[:2], (0, "emulator-5554"))
        self.assert_free()

    def test_what_a_command_leaves_running_does_not_keep_the_lock(self) -> None:
        self.emulator()
        code, _, _ = self.run_locked("sleep 300 > /dev/null 2>&1 &", QUERVIA_GATEWAY_LOCK="1")
        self.assertEqual(code, 0)
        self.assertEqual(self.run_locked(QUERVIA_GATEWAY_LOCK="1")[:2], (0, "emulator-5554"))

    def test_only_the_owner_releases_a_lock(self) -> None:
        self.emulator()
        other = "1 12:00:00 /somewhere [emulator-5554] tests"
        code, _, _ = self.run_locked(f"echo '{other}' > '{self.lock}/owner'")
        self.assertEqual(code, 0)
        self.assertEqual((self.lock / "owner").read_text().strip(), other)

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
        self.assert_free()

    def test_an_emulator_that_ended_before_its_lock_was_taken_is_not_handed_out(self) -> None:
        self.emulator(ends_after_a_look="")
        code, out, err = self.run_locked()
        self.assertEqual((code, out), (69, ""))
        self.assertIn("emulator-5554 is unusable: it has ended", err)
        self.assert_free()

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
        self.assert_free()

    def test_a_network_that_an_ended_test_switched_off_is_on_again(self) -> None:
        device = self.emulator()
        for radio in ("wifi_on", "mobile_data"):
            (device / f"{radio}-0").touch()
        self.assertEqual(self.run_locked(QUERVIA_GATEWAY_LOCK="1")[:2], (0, "emulator-5554"))
        self.assertEqual([path.name for path in device.iterdir()], ["state"])

    def test_only_a_run_against_the_server_needs_the_network(self) -> None:
        self.emulator(no_network="")
        self.assertEqual(self.run_locked()[0], 0)
        code, out, err = self.run_locked(QUERVIA_GATEWAY_LOCK="1")
        self.assertEqual((code, out), (69, ""))
        self.assertIn("no network", err)
        self.assertIn("api.quervia.de", err)
        self.assert_free()

    def test_one_run_against_the_server_at_a_time(self) -> None:
        self.emulator()
        self.emulator("emulator-5556")
        self.start('touch "$DEVICES/started"; sleep 300', QUERVIA_GATEWAY_LOCK="1")
        self.wait_for(self.devices / "started")
        self.assertEqual(self.run_locked(QUERVIA_GATEWAY_LOCK="1")[0], 75)
        self.assertEqual(self.run_locked()[0], 0)

    def test_the_pool_stops_free_emulators_only(self) -> None:
        self.emulator()
        self.emulator("emulator-5556")
        self.start('touch "$DEVICES/started"; sleep 300', ANDROID_SERIAL="emulator-5556")
        self.wait_for(self.devices / "started")
        command = [str(ROOT / ".claude" / "emulator-pool.sh"), "stop"]
        run = subprocess.run(command, env=self.env, capture_output=True, text=True, timeout=60)
        self.assertEqual(run.returncode, 1)
        self.assertRegex(run.stdout, re.compile(r"^emulator-5554 stopped$", re.MULTILINE))
        self.assertRegex(run.stdout, re.compile(r"^emulator-5556 held .*keeps running$", re.MULTILINE))
        self.assertEqual([path.name for path in self.devices.glob("emulator-*")], ["emulator-5556"])
        self.assertFalse(self.lock.exists())


if __name__ == "__main__":
    unittest.main()
