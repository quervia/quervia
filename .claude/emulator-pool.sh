#!/usr/bin/env bash
# Quervia: the pool of emulators that .claude/emulator-lock.sh hands out, on a device-test machine (Linux or macOS).
#
#   .claude/emulator-pool.sh status        emulators, who holds which, load and memory of the machine
#   .claude/emulator-pool.sh start [N]     makes sure N emulators run (default 2, ports 5554, 5556, …); starts only missing ones
#   .claude/emulator-pool.sh stop          stops every emulator that nobody holds; held ones keep running
#
# emulator-5554 is the base AVD (QUERVIA_AVD, otherwise the first of "emulator -list-avds"); it may also run with
# a window someone uses by hand and counts toward N. Every further emulator runs its own AVD Quervia_Pool_<port> (same system
# image and device, own data; created on first start), without a window and without saving snapshots. Tests install
# the app themselves. stop takes each emulator's lock before it kills it, so it never ends another thread's test run.
# Graphics: QUERVIA_EMULATOR_GPU (default host). On Linux the emulators run at nice QUERVIA_EMULATOR_NICE (default 10),
# so builds on the same machine keep the CPU first. The feature VulkanQueueSubmitWithCommands is off as in CI: with it two map
# renderers in one app can deadlock in the emulator's Vulkan driver. Written for macOS bash 3.2 and Linux.
set -uo pipefail
cd "$(dirname "$0")/.." || exit 2

SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
[ -z "$SDK" ] && [ -f local.properties ] && SDK=$(sed -n 's/^sdk\.dir=//p' local.properties | tail -n 1)
# Default places: Android Studio on macOS, then Linux (~/Android/Sdk).
[ -z "$SDK" ] && for d in "$HOME/Library/Android/sdk" "$HOME/Android/Sdk"; do [ -d "$d" ] && { SDK=$d; break; }; done
ADB="$SDK/platform-tools/adb"; command -v adb >/dev/null 2>&1 && ADB=adb
EMULATOR="$SDK/emulator/emulator"
LOCK="${QUERVIA_LOCK:-/tmp/quervia-emulator.lock}"

lock_path() { if [ "$1" = emulator-5554 ]; then echo "$LOCK"; else echo "${LOCK%.lock}-${1#emulator-}.lock"; fi; }
booted() { [ "$("$ADB" -s "$1" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ]; }
running() { "$ADB" devices 2>/dev/null | awk '$1 ~ /^emulator-[0-9]+$/ { print $1 }' | sort; }

machine() {
  echo "Load: $(uptime | sed 's/.*load average[s]*: //')"
  if command -v sysctl >/dev/null 2>&1 && sysctl -n vm.swapusage >/dev/null 2>&1; then
    echo "Swap: $(sysctl -n vm.swapusage)"
  elif [ -r /proc/meminfo ]; then
    awk '/MemAvailable|SwapFree|SwapTotal/ { printf "%s %d MB  ", $1, $2 / 1024 } END { print "" }' /proc/meminfo
  fi
}

status() {
  local s state d
  for s in $(running); do
    state=$("$ADB" devices | awk -v s="$s" '$1 == s { print $2 }')
    [ "$state" = device ] && ! booted "$s" && state="booting"
    d=$(lock_path "$s")
    if [ -d "$d" ]; then
      printf '%-15s %-8s held: %s\n' "$s" "$state" "$(cat "$d/owner" 2>/dev/null || echo 'taken by hand')"
    else
      printf '%-15s %-8s free\n' "$s" "$state"
    fi
  done
  [ -n "$(running)" ] || echo "no emulator is running (.claude/emulator-pool.sh start)"
  [ -d "${LOCK%.lock}-gateway.lock" ] && echo "Tests against the server: $(cat "${LOCK%.lock}-gateway.lock/owner" 2>/dev/null)"
  machine
}

AVD_HOME="${ANDROID_AVD_HOME:-$HOME/.android/avd}"

# make_avd BASE NAME: a pool AVD with the same system image and device as BASE, but its own data. Two instances of
# one AVD only run together if every instance is -read-only, and the base emulator-5554 is not.
make_avd() {
  local basedir dir
  [ -f "$AVD_HOME/$2.ini" ] && return 0
  basedir=$(sed -n 's/^path=//p' "$AVD_HOME/$1.ini" 2>/dev/null)
  [ -f "$basedir/config.ini" ] || { echo "emulator-pool: $AVD_HOME/$1.ini points to no config.ini" >&2; return 1; }
  dir="$AVD_HOME/$2.avd"
  mkdir -p "$dir" || return 1
  grep -v -E '^(AvdId|avd\.ini\.displayname|hw\.ramSize|hw\.cpu\.ncore|fastboot\.[A-Za-z]+) *=' "$basedir/config.ini" > "$dir/config.ini"
  printf 'AvdId=%s\navd.ini.displayname=%s\nhw.ramSize=2048\nhw.cpu.ncore=2\nfastboot.forceColdBoot=no\nfastboot.forceFastBoot=yes\n' "$2" "$2" >> "$dir/config.ini"
  { echo "avd.ini.encoding=UTF-8"; echo "path=$dir"; echo "path.rel=avd/$2.avd"; grep '^target=' "$AVD_HOME/$1.ini"; } > "$AVD_HOME/$2.ini"
  echo "AVD $2 created (copy of the settings of $1, own data)"
}

# Builds on the same machine come first, the emulators take what is left.
NICE=""
[ "$(uname -s)" = Linux ] && NICE="nice -n ${QUERVIA_EMULATOR_NICE:-10}"

start() {
  local want="${1:-2}" base avd port serial i started="" waited pid log
  base="${QUERVIA_AVD:-$("$EMULATOR" -list-avds 2>/dev/null | grep -v '^Quervia_Pool_' | head -n 1)}"
  [ -n "$base" ] || { echo "emulator-pool: no AVD found ($EMULATOR -list-avds)" >&2; return 1; }
  i=0
  while [ "$i" -lt "$want" ]; do
    port=$((5554 + 2 * i)); serial="emulator-$port"; i=$((i + 1))
    if grep -qx "$serial" <<< "$(running)"; then echo "$serial already runs"; continue; fi
    # emulator-5554 is the base AVD; every further port gets its own pool AVD.
    avd="$base"
    if [ "$port" != 5554 ]; then avd="Quervia_Pool_$port"; make_avd "$base" "$avd" || return 1; fi
    log="/tmp/quervia-$serial.log"
    echo "starting $serial ($avd, without a window), log: $log"
    nohup $NICE "$EMULATOR" -avd "$avd" -port "$port" -no-window -no-audio -no-boot-anim -no-snapshot-save \
      -gpu "${QUERVIA_EMULATOR_GPU:-host}" -cores 2 -feature -VulkanQueueSubmitWithCommands >"$log" 2>&1 &
    started="$started $serial:$!"
  done
  for i in $started; do
    serial=${i%%:*}; pid=${i##*:}; log="/tmp/quervia-$serial.log"; waited=0
    until booted "$serial"; do
      if ! kill -0 "$pid" 2>/dev/null; then
        echo "emulator-pool: $serial exited after $waited s:" >&2; tail -n 15 "$log" >&2; return 1
      fi
      [ "$waited" -ge 300 ] && { echo "emulator-pool: $serial did not boot within 300 s, see $log" >&2; return 1; }
      sleep 5; waited=$((waited + 5))
    done
    echo "$serial ready after $waited s"
  done
  status
}

# stop: every emulator whose lock is free is locked, killed, waited for and released, so no lock hands it out while
# it shuts down. A held emulator is left alone (its holder may run tests).
stop() {
  local s d waited rc=0
  for s in $(running); do
    d=$(lock_path "$s")
    if ! mkdir "$d" 2>/dev/null; then
      echo "$s held ($(cat "$d/owner" 2>/dev/null || echo 'taken by hand')), keeps running"; rc=1; continue
    fi
    echo "$$ $(date '+%H:%M:%S') $(pwd) [$s] emulator-pool stop" > "$d/owner"
    "$ADB" -s "$s" emu kill >/dev/null 2>&1
    waited=0
    while grep -qx "$s" <<< "$(running)" && [ "$waited" -lt 60 ]; do sleep 2; waited=$((waited + 2)); done
    if grep -qx "$s" <<< "$(running)"; then echo "$s still there after 60 s" >&2; rc=1; else echo "$s stopped"; fi
    rm -f "$d/owner"; rmdir "$d" 2>/dev/null
  done
  return $rc
}

case "${1:-status}" in
  status) status ;;
  start) shift; start "$@" ;;
  stop) stop ;;
  *) sed -n '2,14p' "$0" | sed 's/^# \{0,1\}//'; exit 2 ;;
esac
