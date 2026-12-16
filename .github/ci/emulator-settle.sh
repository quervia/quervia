#!/usr/bin/env bash
# Brings the freshly created CI emulator to rest before its snapshot is taken (android-device.yml, in a device shard on a miss).
# The device-test shards start from that snapshot instead of a cold boot. Right after a cold boot the system compiles apps,
# starts Google services and the launcher on a loaded CPU; launcher and Play services ANRs then took the window focus
# from the app under test (RootViewWithoutFocusException cascades 3 to 12 minutes after boot).
set -uo pipefail

limit=${SETTLE_LIMIT:-900}
start=$(date +%s)
elapsed() { echo $(($(date +%s) - start)); }

# The system ends an app that does not respond instead of showing a dialog that holds the focus.
adb shell settings put global hide_error_dialogs 1

# Compile every package now, so no background dexopt competes with the tests later.
echo "settle: compiling packages"
adb shell cmd package bg-dexopt-job >/dev/null || echo "settle: bg-dexopt-job failed, continuing"
echo "settle: compiled after $(elapsed) s"

# At rest: the launcher holds the focus for 60 s in a row. A dialog left over from before is closed with Back.
quiet=0
while [ "$quiet" -lt 60 ]; do
  focus=$(adb shell dumpsys window 2>/dev/null | grep -m 1 'mCurrentFocus' | tr -d '\r')
  case "$focus" in
    *NexusLauncherActivity*) quiet=$((quiet + 5)) ;;
    *Not\ Responding*) echo "settle: $focus"; adb shell input keyevent KEYCODE_BACK; quiet=0 ;;
    *) echo "settle: $focus"; quiet=0 ;;
  esac
  if [ "$(elapsed)" -gt "$limit" ]; then
    echo "settle: the emulator did not come to rest within $limit s" >&2
    exit 1
  fi
  sleep 5
done
echo "settle: at rest after $(elapsed) s; ANRs since boot:"
adb logcat -d -b events -v time -s am_anr

# Kept in the snapshot's memory only: the shards check it to know they did not cold-boot.
adb shell setprop debug.ci.settled 1
