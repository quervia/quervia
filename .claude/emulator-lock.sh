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
#   QUERVIA_GATEWAY_LOCK=1                        also takes the gateway lock first: tests against the hosted service
#                                                 share its rate limit, so only one such run at a time (verify.sh --server)
# Pool = every emulator in "adb devices" (start them with .claude/emulator-pool.sh). With none running, emulator-5554
# is locked, so COMMAND may start it.
# Locks are directories (mkdir is atomic); "owner" in each says who holds it. emulator-5554 keeps the old path
# /tmp/quervia-emulator.lock, so older copies of this script and locks taken by hand (mkdir) still exclude it;
# emulator-NNNN uses /tmp/quervia-emulator-NNNN.lock. A lock whose holder process (first word of "owner") is gone is
# taken over; a lock taken by hand is waited for. A holder of /tmp/quervia-emulator.lock whose owner line names no
# emulator ("[emulator-NNNN]", written since the pool) is an older script or a hand: it blocks the whole pool. Written for macOS bash 3.2 and Linux.
# Everything sits in one block that bash reads completely before running it, so replacing this file while a holder
# runs (git checkout, copy over it) cannot break that holder. Still replace it by writing a new file and mv.
{
LOCK="${QUERVIA_LOCK:-/tmp/quervia-emulator.lock}"
GATEWAY_LOCK="${LOCK%.lock}-gateway.lock"
WAIT="${QUERVIA_LOCK_WAIT:-3600}"

[ $# -gt 0 ] || { echo "usage: $0 COMMAND..." >&2; exit 2; }

PIN="${ANDROID_SERIAL:-}"
case "$PIN" in
  ''|emulator-*) ;;
  *) echo "emulator-lock: ANDROID_SERIAL=$PIN ist kein Emulator; Gerätetests nie auf echten Geräten" >&2; exit 2 ;;
esac

ADB="adb"
if ! command -v adb >/dev/null 2>&1; then
  sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
  props="$(dirname "$0")/../local.properties"
  [ -z "$sdk" ] && [ -f "$props" ] && sdk=$(sed -n 's/^sdk\.dir=//p' "$props" | tail -n 1)
  [ -z "$sdk" ] && for d in "$HOME/Library/Android/sdk" "$HOME/Android/Sdk"; do [ -d "$d" ] && { sdk=$d; break; }; done
  ADB="$sdk/platform-tools/adb"
fi

lock_path() { if [ "$1" = emulator-5554 ]; then echo "$LOCK"; else echo "${LOCK%.lock}-${1#emulator-}.lock"; fi; }
# Running emulators that finished booting (one still booting already shows "device" in adb devices). Highest port
# first: the headless pool emulators go before emulator-5554, which someone may also use by hand in its window.
emulators() {
  local s
  for s in $("$ADB" devices 2>/dev/null | awk '$2 == "device" && $1 ~ /^emulator-[0-9]+$/ { print $1 }' | sort -r); do
    [ "$("$ADB" -s "$s" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && echo "$s"
  done
}

HELD=""
release() { local d; for d in $HELD; do rm -f "$d/owner"; rmdir "$d" 2>/dev/null; done; }
trap release EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

# try_lock DIR [SERIAL]: 0 if this process holds DIR now. The owner line names the emulator in brackets.
try_lock() {
  local holder pid
  if ! mkdir "$1" 2>/dev/null; then
    holder=$(cat "$1/owner" 2>/dev/null)
    pid=${holder%% *}
    # Only a lock taken by a script names a process; one taken by hand (mkdir) is respected until it is removed.
    expr "$pid" : '[0-9][0-9]*$' >/dev/null || return 1
    kill -0 "$pid" 2>/dev/null && return 1
    echo "emulator-lock: Halter von $1 ($holder) läuft nicht mehr, Sperre wird übernommen" >&2
    rm -f "$1/owner"; rmdir "$1" 2>/dev/null
    mkdir "$1" 2>/dev/null || return 1
  fi
  echo "$$ $(date '+%H:%M:%S') $(pwd) ${2:+[$2] }$CMD" > "$1/owner"
  HELD="$HELD $1"
}

# Older copies of this script (and verify.sh before the pool) take /tmp/quervia-emulator.lock but may then use
# whichever emulator adb lists first, and a lock taken by hand names none. Such a holder blocks the whole pool.
legacy_holder() {
  local owner pid
  [ -d "$LOCK" ] || return 1
  owner=$(cat "$LOCK/owner" 2>/dev/null)
  case "$owner" in *" [emulator-"*) return 1 ;; esac
  pid=${owner%% *}
  if expr "$pid" : '[0-9][0-9]*$' >/dev/null && ! kill -0 "$pid" 2>/dev/null; then return 1; fi
  return 0
}

holders() {
  local d
  for d in "$@"; do
    if [ -d "$d" ]; then printf '  %s: %s\n' "$d" "$(cat "$d/owner" 2>/dev/null || echo 'von Hand gesetzt')"; else printf '  %s: frei\n' "$d"; fi
  done
}

CMD="$*"
waited=0
if [ -n "${QUERVIA_GATEWAY_LOCK:-}" ]; then
  until try_lock "$GATEWAY_LOCK"; do
    [ "$waited" -ge "$WAIT" ] && { echo "emulator-lock: nach $WAIT s Gateway-Sperre noch belegt:" >&2; holders "$GATEWAY_LOCK" >&2; exit 75; }
    [ $((waited % 60)) = 0 ] && { echo "emulator-lock: Tests gegen den Server laufen schon, warte …" >&2; holders "$GATEWAY_LOCK" >&2; }
    sleep 5; waited=$((waited + 5))
  done
fi

SERIAL=""
while :; do
  if [ -n "$PIN" ]; then pool="$PIN"; else pool=$(emulators); [ -n "$pool" ] || pool=emulator-5554; fi
  if [ "$pool" != emulator-5554 ] && legacy_holder; then
    pool_note="Sperre ohne Gerätevermerk (ältere Skriptkopie oder von Hand) sperrt den ganzen Pool"
  else
    pool_note=""
    for s in $pool; do
      if try_lock "$(lock_path "$s")" "$s"; then SERIAL=$s; break; fi
    done
  fi
  [ -n "$SERIAL" ] && break
  busy="$LOCK"; for s in $pool; do [ "$s" = emulator-5554 ] || busy="$busy $(lock_path "$s")"; done
  if [ "$waited" -ge "$WAIT" ]; then
    echo "emulator-lock: nach $WAIT s alle Emulatoren noch belegt:" >&2; holders $busy >&2
    exit 75
  fi
  [ $((waited % 60)) = 0 ] && { echo "emulator-lock: alle Emulatoren belegt ($(echo $pool))${pool_note:+; $pool_note}, warte …" >&2; holders $busy >&2; }
  sleep 5; waited=$((waited + 5))
done

export ANDROID_SERIAL="$SERIAL"
echo "emulator-lock: Gerät $SERIAL (Sperre $(lock_path "$SERIAL"))" >&2
"$@"
exit $?
}
