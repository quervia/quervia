#!/usr/bin/env bash
# Quervia: runs COMMAND with the emulator $ANDROID_SERIAL turned and at the font scale of VARIANT, and puts both back after.
#
#   .claude/device-variant.sh VARIANT COMMAND...
#
# VARIANT is hoch or quer (upright, across), optionally followed by the font scale without its point: quer13 = across at 1.3,
# hoch20 = upright at 2.0. Without digits the font scale is 1.0.
#
# Runs inside the emulator lock (verify.sh calls it as .claude/emulator-lock.sh .claude/device-variant.sh …), so it only ever
# touches $ANDROID_SERIAL. Turning goes through the emulated accelerometer with auto-rotate on, never `adb emu rotate` or
# `user_rotation`: tests close their activities upright (closeUpright), and a fixed rotation would stay upright after that.
# While COMMAND runs, the display rotation is sampled every two seconds. An across run in which the display never stood across
# fails: everything would have run upright and been green for the wrong reason.
#
# VERIFY_VARIANT_LIMIT=SECONDS ends COMMAND after that long and names the test that was running (from logcat): a hang outside
# the per-test limit (adb, the emulator) would otherwise run into the CI job's limit, which leaves no trace.
set -uo pipefail

[ $# -ge 2 ] || { echo "usage: $0 hoch|quer[13|20] COMMAND..." >&2; exit 2; }
variant="$1"; shift
[ -n "${ANDROID_SERIAL:-}" ] || { echo "device-variant: ANDROID_SERIAL fehlt (nur unter .claude/emulator-lock.sh)" >&2; exit 2; }

case "$variant" in
  hoch*) across=0; size=${variant#hoch} ;;
  quer*) across=1; size=${variant#quer} ;;
  *) echo "device-variant: unbekannte Variante $variant (hoch, quer, hoch13, quer13, hoch20, quer20)" >&2; exit 2 ;;
esac
case "$size" in
  '') font=1.0 ;;
  13) font=1.3 ;;
  20) font=2.0 ;;
  *) echo "device-variant: unbekannte Schriftgröße in $variant (13 oder 20)" >&2; exit 2 ;;
esac

ADB="adb"
if ! command -v adb >/dev/null 2>&1; then
  sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
  [ -z "$sdk" ] && for d in "$HOME/Library/Android/sdk" "$HOME/Android/Sdk"; do [ -d "$d" ] && { sdk=$d; break; }; done
  ADB="$sdk/platform-tools/adb"
fi
dev() { "$ADB" -s "$ANDROID_SERIAL" "$@"; }
setting() { dev shell settings get system "$1" | tr -d '\r'; }
# Exactly axis-parallel values are ignored by the emulator, hence the 0.5.
upright_sensor="0:9.81:0.5"
across_sensor="9.81:0.5:0.5"

old_auto=$(setting accelerometer_rotation)
old_font=$(setting font_scale)
samples=$(mktemp)
events=$(mktemp)
sampler=""; logger=""; watchdog=""; command=""
restore() {
  # The run itself too: a background job ignores Ctrl-C, and the lock is released when this script ends.
  for p in $command $sampler $logger $watchdog; do kill "$p" 2>/dev/null; done
  dev emu sensor set acceleration "$upright_sensor" >/dev/null 2>&1
  case "$old_auto" in 0|1) dev shell settings put system accelerometer_rotation "$old_auto" ;; esac
  case "$old_font" in ''|null) dev shell settings put system font_scale 1.0 ;; *) dev shell settings put system font_scale "$old_font" ;; esac
  rm -f "$samples" "$events"
}
trap restore EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

dev shell settings put system accelerometer_rotation 1
if [ $across = 1 ]; then sensor=$across_sensor; else sensor=$upright_sensor; fi
dev emu sensor set acceleration "$sensor" >/dev/null || { echo "device-variant: adb emu sensor set geht nicht auf $ANDROID_SERIAL" >&2; exit 1; }
dev shell settings put system font_scale "$font"
echo "device-variant: $ANDROID_SERIAL $variant (quer=$across, Schrift $font)"

rotation() { dev shell dumpsys window displays 2>/dev/null | sed -n 's/.*mCurrentRotation=\(ROTATION_[0-9]*\).*/\1/p' | head -n 1; }
(while :; do rotation >> "$samples"; sleep 2; done) &
sampler=$!
# Which test starts and ends, crashes and ANRs: enough to name a test that hangs.
dev logcat -c 2>/dev/null
# adb itself in the background, not the dev function: a backgrounded function runs in a subshell, and killing that would leave
# adb logcat running for good.
"$ADB" -s "$ANDROID_SERIAL" logcat -v time TestRunner:I AndroidRuntime:E ActivityManager:E '*:S' > "$events" 2>/dev/null &
logger=$!

"$@" &
command=$!
if [ "${VERIFY_VARIANT_LIMIT:-0}" -gt 0 ]; then
  # Short sleeps: an orphaned long sleep would hold the step's output open after the run.
  (waited=0; while [ $waited -lt "$VERIFY_VARIANT_LIMIT" ]; do sleep 5; waited=$((waited + 5)); done; echo "device-variant: $variant nach ${VERIFY_VARIANT_LIMIT} s abgebrochen" >&2; kill "$command") &
  watchdog=$!
fi
wait "$command"
rc=$?
command=""

for p in $sampler $logger $watchdog; do kill "$p" 2>/dev/null; done; sampler=""; logger=""; watchdog=""
running=$(sed -n 's/.*TestRunner.*: started: \(.*\)/\1/p' "$events" | while IFS= read -r t; do
  grep -qF "finished: $t" "$events" || echo "$t"; done)
if [ -n "$running" ]; then
  echo "device-variant: begonnen, nicht beendet: $running" >&2
  grep -E 'AndroidRuntime|ActivityManager' "$events" | tail -n 20 >&2
fi
total=$(grep -c . "$samples" || true)
turned=$(grep -cE 'ROTATION_(90|270)' "$samples" || true)
echo "device-variant: $variant, Display quer in $turned von $total Proben"
if [ $across = 1 ] && [ "$turned" = 0 ]; then
  echo "device-variant: Lauf $variant stand nie quer (Sensor nicht angekommen?); als nicht geprüft gewertet" >&2
  # Also when tests failed: a code of its own, so that nobody takes them for the run's only fault.
  rc=3
fi
exit $rc
