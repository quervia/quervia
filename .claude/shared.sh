# shellcheck shell=bash
# Quervia: the locks of this machine and the way to its emulators, for verify.sh, emulator-lock.sh and emulator-pool.sh.
# Sourced, runs nothing by itself. Written for macOS bash 3.2 and Linux.

# take_lock DIR WHAT: 0 if this process holds DIR from now on. "owner" in DIR says who that is: process, time, "flock", WHAT.
# What counts is the system's lock on the file DIR.flock, open as 9: one process at a time has it, and it is gone with that
# process, however it ends. So a DIR that says "flock" while the file is free was left behind. Everything started under the
# lock gets 9>&-, as a child that keeps the file open (Gradle's daemon, adb's server, an emulator) would keep the lock.
# Other holders are only seen by DIR: a hand (mkdir), which is waited for, and older copies of these scripts in other
# checkouts, which respect DIR in turn; theirs is taken over when their process is gone.
take_lock() {
  local pid="" kind=""
  exec 9>> "$1.flock" || return 1
  # Python's flock, as macOS has no command for it.
  if python3 -c '
import fcntl, sys
try: fcntl.flock(9, fcntl.LOCK_EX | fcntl.LOCK_NB)
except BlockingIOError: sys.exit(1)'; then
    [ ! -f "$1/owner" ] || read -r pid _ kind _ < "$1/owner"
    if [ "$kind" = flock ] || { [[ "$pid" =~ ^[0-9]+$ ]] && ! kill -0 "$pid" 2>/dev/null; }; then
      echo "the holder of $1 ($(cat "$1/owner")) no longer runs, taking the lock over" >&2
      rm -f "$1/owner"; rmdir "$1"
    fi
    if mkdir "$1" 2>/dev/null; then echo "$$ $(date '+%H:%M:%S') flock $2" > "$1/owner"; return 0; fi
  fi
  exec 9>&-
  return 1
}
# release_lock DIR: does nothing unless this process holds DIR.
release_lock() {
  local pid=""
  [ ! -f "$1/owner" ] || read -r pid _ < "$1/owner"
  [ "$pid" = "$$" ] || return 0
  rm -f "$1/owner"; rmdir "$1"
  exec 9>&-
}
holder() { cat "$1/owner" 2>/dev/null || echo "taken by hand"; }

# The lock of each emulator, and the one of the runs against the hosted service.
LOCK="${QUERVIA_LOCK:-/tmp/quervia-emulator.lock}"
# shellcheck disable=SC2034 # for the emulator scripts
GATEWAY_LOCK="${LOCK%.lock}-gateway.lock"
lock_path() { if [ "$1" = emulator-5554 ]; then echo "$LOCK"; else echo "${LOCK%.lock}-${1#emulator-}.lock"; fi; }

# find_sdk: the Android SDK as SDK, and its adb as ADB unless there is one on the PATH.
find_sdk() {
  local d props
  props="$(dirname "${BASH_SOURCE[0]}")/../local.properties"
  SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
  [ -z "$SDK" ] && [ -f "$props" ] && SDK=$(sed -n 's/^sdk\.dir=//p' "$props" | tail -n 1)
  # Default places: Android Studio on macOS, then Linux.
  [ -z "$SDK" ] && for d in "$HOME/Library/Android/sdk" "$HOME/Android/Sdk"; do [ -d "$d" ] && { SDK=$d; break; }; done
  ADB=adb; command -v adb >/dev/null 2>&1 || ADB="$SDK/platform-tools/adb"
}
# The first call of adb starts its server, which stays: without the locks (8 is the gateway's in emulator-lock.sh).
adb_() { "$ADB" "$@" 8>&- 9>&-; }
on() { local serial=$1; shift; adb_ -s "$serial" shell "$@" < /dev/null 2>/dev/null | tr -d '\r'; }
# "SERIAL STATE" of every emulator adb knows. One that still boots is a "device", too: see booted.
listed() { adb_ devices 2>/dev/null | awk '$1 ~ /^emulator-[0-9]+$/ { print $1, $2 }' | sort; }
booted() { [ "$(on "$1" getprop sys.boot_completed)" = 1 ]; }

# The offline test switches Wi-Fi and mobile data off. When it is ended before it switches them on again, they stay off in the
# AVD, through a cold boot, too.
network_on() {
  [ "$(on "$1" settings get global wifi_on)" != 0 ] || on "$1" svc wifi enable
  [ "$(on "$1" settings get global mobile_data)" != 0 ] || on "$1" svc data enable
}
# has_network SERIAL: whether SERIAL can look up the hosted service. An emulator gets its network 10 to 20 s after it has booted.
has_network() {
  local host="${QUERVIA_ENDPOINT:-https://api.quervia.de}" end=$((SECONDS + ${QUERVIA_NETWORK_WAIT:-60}))
  host=${host#*://}; host=${host%%[:/]*}
  until [[ "$(on "$1" "timeout 5 ping -c 1 -W 1 $host 2>&1")" == *"PING "* ]]; do
    [ "$SECONDS" -lt "$end" ] || { echo "$1 has no network: it cannot resolve $host" >&2; return 1; }
    sleep 2
  done
}
