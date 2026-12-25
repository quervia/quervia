# shellcheck shell=bash
# Quervia: the locks of this machine and the way to its emulators, for verify.sh, emulator-lock.sh and emulator-pool.sh.
# Sourced, runs nothing by itself. Written for macOS bash 3.2 and Linux.

# The locks of the emulators (emulator-NNNN.lock) and of the runs against the hosted service (gateway.lock). One folder for every
# session of this user, which nothing cleans up: /tmp ages files out, and XDG_RUNTIME_DIR is not set everywhere and goes at logout.
# shellcheck disable=SC2034 # for the emulator scripts
LOCKS="${QUERVIA_LOCKS:-$HOME/.local/state/quervia/locks}"

# take_lock FILE WHAT: 0 if this process holds FILE from now on, 1 if another one does. Ends the script when there can be no lock.
# The lock is the system's flock on FILE, open as 9: it is gone with the process, however that ends, so nothing is released or
# cleared by hand. What FILE says (process, time, WHAT) is only for people. FILE is never deleted: a new one would be another lock.
# Everything started under the lock gets 9>&-, as a child that keeps it open (Gradle's daemon, adb's server) would keep the lock.
take_lock() {
  mkdir -p "$(dirname "$1")" && exec 9>> "$1" || { echo "cannot lock $1: folder missing or not writable" >&2; exit 2; }
  # Python's flock, as macOS has no command for it. 75: held, also by a process whose FILE was deleted meanwhile (its open files
  # are only known on Linux), or FILE was deleted since it was opened above.
  python3 -I - "$1" <<'PYTHON'
import fcntl, glob, os, sys
def link(fd):
    try: return os.readlink(fd)
    except OSError: return ""
try: fcntl.flock(9, fcntl.LOCK_EX | fcntl.LOCK_NB)
except BlockingIOError: sys.exit(75)
path = os.path.realpath(sys.argv[1])
if not os.path.exists(path) or not os.path.samestat(os.fstat(9), os.stat(path)): sys.exit(75)
if path + " (deleted)" in map(link, glob.glob("/proc/[0-9]*/fd/[89]")): sys.exit(75)
PYTHON
  case $? in
    0) echo "$$ $(date '+%H:%M:%S') $2" > "$1"; return 0 ;;
    75) exec 9>&-; return 1 ;;
    *) echo "cannot lock $1 (message above)" >&2; exit 2 ;;
  esac
}
holder() { head -n 1 "$1"; }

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
# Both go off first and on together: a network that is just going down still answers, and has_network would take it for the new one.
network_on() {
  local off
  off=$(on "$1" "settings get global wifi_on; settings get global mobile_data")
  grep -qx 0 <<< "$off" || return 0
  on "$1" "svc wifi disable; svc data disable"
  for _ in 1 2 3 4 5 6 7 8 9 10; do
    [[ "$(on "$1" dumpsys connectivity)" != *"Active default network: none"* ]] || break
    sleep 1
  done
  on "$1" "svc wifi enable; svc data enable"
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
