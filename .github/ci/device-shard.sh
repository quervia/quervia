#!/usr/bin/env bash
# Runs a shard's device tests on the emulator that android-device.yml has started from the snapshot.
#
#   .github/ci/device-shard.sh VARIANT
set -uo pipefail
variant=${1:?usage: $0 VARIANT}

# debug.ci.settled lives only in the emulator's memory: set before the snapshot was saved, it is gone after a cold boot, which the
# emulator falls back to with no more than a warning when it refuses the snapshot.
if [ "$(adb shell getprop debug.ci.settled | tr -d '\r')" != 1 ]; then
  echo '::error::the emulator cold-booted instead of loading the snapshot; see "Loading snapshot" in this log'
  exit 1
fi
# An ANR dialog of another app would take the window focus and fail every later Espresso step with
# RootViewWithoutFocusException. Without error dialogs (also set in the snapshot) the system ends the process that does not
# respond instead; an unresponsive app under test still fails its test.
adb shell settings put global hide_error_dialogs 1 || exit 1

# verify.sh writes the Gradle run only to its log, and a run cut off by a time limit would show nothing, so the log is followed
# live. --pid ends tail with this script; otherwise it holds the step's output open and the step never ends.
tail -n +1 -F --pid=$$ ".claude/verify-out/device-$variant.log" 2>/dev/null &
# Each ANR and focus change, so a focus cascade shows its cause.
adb logcat -b events -v time 'am_anr:*' 'input_focus:*' '*:S' > /tmp/focus.log 2>&1 &
.claude/verify.sh --device --device-only --variant "$variant"
rc=$?
echo '--- ANRs and window focus on the emulator during the run:'
cat /tmp/focus.log
exit $rc
