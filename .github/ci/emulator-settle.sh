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

# The installed package that the process NAME belongs to: "com.google.android.gms.persistent" and "a.b:remote" run in processes
# named after their package. Never the system itself ("android"), which a name such as "android.process.media" would end at.
package_of() {
  local name=${1%%:*} packages
  packages=$(adb shell pm list packages | tr -d '\r')
  while [ "$name" != android ]; do
    grep -Fxq "package:$name" <<<"$packages" && { echo "$name"; return 0; }
    case "$name" in *.*) name=${name%.*} ;; *) break ;; esac
  done
  return 1
}

# The newest ANR in the event log, nothing when it holds none. Fails when the log cannot be read: that must not pass for "none".
# Not their number: the log is a ring buffer, where a new one can push out an old one.
newest_anr() {
  local events
  events=$(adb logcat -d -b events -s am_anr 2>/dev/null) || return 1
  grep am_anr <<<"$events" | tail -n 1
  return 0
}

# Leaves the snapshot little to keep: drops the files the system holds in memory and overwrites the free memory with zeros, which
# still held what ended processes had left there. That takes a third of a GB off the archive, and 2.7 GB off what each shard writes
# when it unpacks it. 250 MB stay free, so that the system ends no process for it.
empty_memory() {
  adb shell "su 0 sh" <<'GUEST' || echo "settle: the memory could not be emptied; the snapshot stays larger"
set -e
sync
echo 3 > /proc/sys/vm/drop_caches
free=$(sed -n 's/^MemFree: *\([0-9]*\) kB/\1/p' /proc/meminfo)
[ "$free" -gt 512000 ] || exit 0
mkdir -p /mnt/zero
mount -t tmpfs -o size=3500m tmpfs /mnt/zero
dd if=/dev/zero of=/mnt/zero/zero bs=1048576 count=$((free / 1024 - 250)) 2>&1
umount /mnt/zero
rmdir /mnt/zero
GUEST
}

# At rest: the launcher holds the focus for 60 s in a row, and no app stopped responding meanwhile. A dialog from before the
# setting above keeps the focus, and Back does not always close it: the app it names is ended. The Home key then brings the
# launcher back and makes it answer; one that does not respond counts as a new ANR. A dialog of our own app is a finding, not a
# leftover, and ends the run. Each look follows its pause, so the last one is at the end.
quiet=0
dialogs=0
last=""
seen=$(newest_anr)
while [ "$quiet" -lt 60 ]; do
  sleep 5
  focus=$(adb shell dumpsys window 2>/dev/null | grep -m 1 'mCurrentFocus' | tr -d '\r')
  case "$focus" in
    *NexusLauncherActivity*)
      quiet=$((quiet + 5))
      # Late, as the memory fills again; two more looks follow and see whether an app suffered.
      [ "$quiet" != 50 ] || empty_memory ;;
    *"Application Not Responding: "*)
      quiet=0
      echo "settle: $focus"
      process=${focus##*Application Not Responding: }
      process=${process%%\}*}
      case "$process" in
        de.quervia.*) echo "::error::settle: our own app $process does not respond" >&2; exit 1 ;;
      esac
      [ "$focus" = "$last" ] || dialogs=$((dialogs + 1))
      last=$focus
      if package=$(package_of "$process"); then
        echo "settle: ending $package"
        adb shell am force-stop "$package" || echo "settle: could not end $package"
        adb shell input keyevent KEYCODE_HOME
      else
        echo "settle: no installed package for the process $process"
      fi
      ;;
    *) echo "settle: $focus"; quiet=0 ;;
  esac
  if ! now=$(newest_anr); then
    echo "settle: cannot read the event log"
    quiet=0
  elif [ "$now" != "$seen" ]; then
    echo "settle: newest ANR: ${now:-none}"
    seen=$now
    quiet=0
  fi
  if [ "$(elapsed)" -gt "$limit" ]; then
    echo "settle: the emulator did not come to rest within $limit s; dialogs of apps that did not respond: $dialogs" >&2
    exit 1
  fi
done
[ "$dialogs" = 0 ] || echo "::warning::settle: dialogs of apps that did not respond: $dialogs"
echo "settle: at rest after $(elapsed) s; ANRs since boot:"
adb logcat -d -b events -v time -s am_anr

# Kept in the snapshot's memory only: the shards check it to know they did not cold-boot.
adb shell setprop debug.ci.settled 1
