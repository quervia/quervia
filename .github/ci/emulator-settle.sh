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

anrs() { adb logcat -d -b events -s am_anr 2>/dev/null | grep -c am_anr; }

# At rest: the launcher holds the focus for 60 s in a row, and no app stopped responding meanwhile. A dialog from before the
# setting above keeps the focus, and Back does not always close it: the app it names is ended. The Home key then brings the
# launcher back and makes it answer; one that does not respond counts as a new ANR. A dialog of our own app is a finding, not a
# leftover, and ends the run.
quiet=0
dialogs=0
last=""
seen=$(anrs)
while [ "$quiet" -lt 60 ]; do
  focus=$(adb shell dumpsys window 2>/dev/null | grep -m 1 'mCurrentFocus' | tr -d '\r')
  case "$focus" in
    *NexusLauncherActivity*) quiet=$((quiet + 5)) ;;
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
        adb shell am force-stop "$package"
        adb shell input keyevent KEYCODE_HOME
      else
        echo "settle: no installed package for the process $process"
      fi
      ;;
    *) echo "settle: $focus"; quiet=0 ;;
  esac
  now=$(anrs)
  [ "$now" = "$seen" ] || { echo "settle: an app stopped responding, $now since boot"; seen=$now; quiet=0; }
  if [ "$(elapsed)" -gt "$limit" ]; then
    echo "settle: the emulator did not come to rest within $limit s; dialogs of apps that did not respond: $dialogs" >&2
    exit 1
  fi
  sleep 5
done
[ "$dialogs" = 0 ] || echo "::warning::settle: dialogs of apps that did not respond, ended: $dialogs"
echo "settle: at rest after $(elapsed) s; ANRs since boot:"
adb logcat -d -b events -v time -s am_anr

# Kept in the snapshot's memory only: the shards check it to know they did not cold-boot.
adb shell setprop debug.ci.settled 1
