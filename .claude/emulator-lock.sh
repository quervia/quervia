#!/usr/bin/env bash
# Quervia: a pool of emulators, several agents. Runs a command only while holding the lock of one emulator, so
# device tests, installDebug, adb input and screenshots of different threads never run into each other.
#
#   .claude/emulator-lock.sh COMMAND...     takes a free emulator of the pool (waits up to QUERVIA_LOCK_WAIT seconds,
#                                           default 3600), exports ANDROID_SERIAL=<that emulator>, runs COMMAND, releases
#
# COMMAND reaches the device only through $ANDROID_SERIAL (adb and Gradle read it), never through a fixed
# "-s emulator-5554": the lock may hand out emulator-5556. For a sequence, e.g. .claude/emulator-lock.sh bash steps.sh.
#   ANDROID_SERIAL=emulator-5556 set beforehand   pins that emulator (waits for it); a non-emulator serial is refused
#   QUERVIA_LOCK_START=1                          COMMAND starts the emulator itself: with none running it gets the pinned
#                                                 one, otherwise emulator-5554
#   QUERVIA_GATEWAY_LOCK=1                        also takes the gateway lock first: tests against the hosted service
#                                                 share its rate limit, so only one such run at a time (verify.sh --server).
#                                                 The emulator then needs a network, within QUERVIA_NETWORK_WAIT s (60)
# Pool = every booted emulator in "adb devices" (start them with .claude/emulator-pool.sh). Each is looked at once its lock is
# held: one that has ended meanwhile, or whose system dialog cannot be cleared, is not handed out.
# Ends with 75 when every emulator is still held after the wait, and with 69 when there is no usable one.
#
# The locks (shared.sh) are /tmp/quervia-emulator.lock for emulator-5554 and /tmp/quervia-emulator-NNNN.lock for the others. One
# taken by hand (mkdir) is waited for; without the emulator in its owner line ("[emulator-NNNN]") the first blocks the whole pool.
# Everything sits in one block that bash reads completely before running it, so replacing this file while a holder
# runs (git checkout, copy over it) cannot break that holder. Still replace it by writing a new file and mv.
{
set -uo pipefail
# shellcheck source=.claude/shared.sh
. "$(dirname "$0")/shared.sh" || exit 2
WAIT="${QUERVIA_LOCK_WAIT:-3600}"
START="${QUERVIA_LOCK_START:-}"
PIN="${ANDROID_SERIAL:-}"
SERIAL=""

[ $# -gt 0 ] || { echo "usage: $0 COMMAND..." >&2; exit 2; }
case "$PIN" in
  ''|emulator-*) ;;
  *) echo "emulator-lock: ANDROID_SERIAL=$PIN is not an emulator; device tests never run on real devices" >&2; exit 2 ;;
esac
find_sdk

say() { echo "emulator-lock: $*" >&2; }
trap '[ -z "$SERIAL" ] || release_lock "$(lock_path "$SERIAL")"; release_lock "$GATEWAY_LOCK"' EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

# Highest port first: the headless pool emulators go before emulator-5554, which someone may also use by hand in its window.
pool() {
  local s
  for s in $(listed | awk '$2 == "device" { print $1 }' | sort -r); do
    if [ "$s" = "${PIN:-$s}" ] && booted "$s"; then echo "$s"; fi
  done
}

# clear_dialog SERIAL: a system dialog ("... isn't responding") keeps the focus from every app, so each test would fail. Ends the
# app it names, as Back does not always close it. Fails when the dialog stays, or the windows cannot be read.
clear_dialog() {
  local focus process package dialog='Application (Not Responding|Error): ([^ }]+)'
  for _ in 1 2 3; do
    focus=$(on "$1" dumpsys window | grep mCurrentFocus) || return 1
    [[ "$focus" =~ $dialog ]] || return 0
    process=${BASH_REMATCH[2]}
    say "$1 shows the system dialog \"${BASH_REMATCH[0]}\", ending that app"
    # Processes are named after their package: "com.google.android.gms.persistent", "a.b:remote".
    package=${process%%:*}
    while [[ "$package" == *.* ]] && [ -z "$(on "$1" pm path "$package")" ]; do package=${package%.*}; done
    [[ "$package" == *.* ]] || return 1   # "android": the system itself
    on "$1" am force-stop "$package"
    on "$1" input keyevent KEYCODE_HOME
    sleep 2
  done
  return 1
}

# usable SERIAL: whether the emulator, whose lock is held, can be handed out.
usable() {
  booted "$1" || { say "$1 is unusable: it has ended"; return 1; }
  clear_dialog "$1" || { say "$1 is unusable: a system dialog keeps the focus, or its windows cannot be read"; return 1; }
  network_on "$1"
  [ -z "${QUERVIA_GATEWAY_LOCK:-}" ] || has_network "$1" || { say "$1 is unusable for a run against the server"; return 1; }
}

waited=0
# wait_for WHAT LOCK...: a pause before the next try; ends the script when the time is up.
wait_for() {
  local d what=$1
  shift
  if [ $((waited % 60)) = 0 ] || [ "$waited" -ge "$WAIT" ]; then
    say "$what, waited $waited of $WAIT s:"
    for d in "$@"; do if [ -d "$d" ]; then echo "  $d: $(holder "$d")" >&2; else echo "  $d: free" >&2; fi; done
  fi
  [ "$waited" -lt "$WAIT" ] || exit 75
  sleep 5; waited=$((waited + 5))
}

if [ -n "${QUERVIA_GATEWAY_LOCK:-}" ]; then
  until take_lock "$GATEWAY_LOCK" "$PWD $*"; do wait_for "tests against the server already run" "$GATEWAY_LOCK"; done
  exec 8>&9   # 9 is for the emulator's lock
fi

unusable=" "
while [ -z "$SERIAL" ]; do
  candidates=""
  for s in $(pool); do [[ "$unusable" == *" $s "* ]] || candidates="$candidates $s"; done
  starts=""
  if [ -z "$candidates" ]; then
    if [ -z "$START" ]; then
      say "no usable emulator${PIN:+ (ANDROID_SERIAL=$PIN)}; adb lists: $(listed | paste -sd, - | grep . || echo none). Start one with .claude/emulator-pool.sh start"
      exit 69
    fi
    candidates=${PIN:-emulator-5554}; starts=1
  fi
  if [ "${candidates# }" != emulator-5554 ] && [ -d "$LOCK" ] && ! grep -qF "[emulator-" "$LOCK/owner" 2>/dev/null; then
    wait_for "a lock that names no emulator blocks the whole pool" "$LOCK"
    continue
  fi
  looked=""; busy=()
  for s in $candidates; do
    take_lock "$(lock_path "$s")" "$PWD [$s] $*" || { busy+=("$(lock_path "$s")"); continue; }
    SERIAL=$s
    if [ -n "$starts" ] || usable "$s"; then break; fi
    release_lock "$(lock_path "$s")"
    SERIAL=""; unusable="$unusable$s "; looked=1
  done
  [ -n "$SERIAL$looked" ] || wait_for "all emulators held" "${busy[@]}"
done

export ANDROID_SERIAL="$SERIAL"
say "device $SERIAL (lock $(lock_path "$SERIAL"))"
"$@" 8>&- 9>&-
exit $?
}
