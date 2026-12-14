#!/usr/bin/env bash
# Quervia: runs COMMAND (an instrumented test run on $ANDROID_SERIAL) and ends the app process of a test that runs longer
# than VERIFY_TEST_HANG seconds (default 210).
#
#   .claude/hang-guard.sh COMMAND...
#
# Why from outside: the emulator's guest Vulkan driver can deadlock two map render threads. The app's main thread
# then waits forever in surfaceDestroyed, so neither waitUntil, nor the runner's timeout_msec, nor the rule's teardown ever
# returns: the test never logs "finished" and the run sits until the CI job's limit. Ending the process is the only way out.
# The app runs under the Test Orchestrator, one process per test: the orchestrator records the ended test as failed and
# goes on with the next one in a fresh process.
#
# VERIFY_HUNG_FILE=PATH   the guard appends each test it ended there, one per line as Class#method (for verify.sh).
# Only time between a test's start and end counts: a hang before "started" (process start, @BeforeClass) is left to
# the outer limits (VERIFY_VARIANT_LIMIT, the CI job).
# Runs inside the emulator lock (verify.sh calls it under .claude/emulator-lock.sh), so it only touches $ANDROID_SERIAL.
set -uo pipefail

[ $# -ge 1 ] || { echo "usage: $0 COMMAND..." >&2; exit 2; }
[ -n "${ANDROID_SERIAL:-}" ] || { echo "hang-guard: ANDROID_SERIAL fehlt (nur unter .claude/emulator-lock.sh)" >&2; exit 2; }

ADB="adb"
if ! command -v adb >/dev/null 2>&1; then
  sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
  props="$(dirname "$0")/../local.properties"
  [ -z "$sdk" ] && [ -f "$props" ] && sdk=$(sed -n 's/^sdk\.dir=//p' "$props" | tail -n 1)
  [ -z "$sdk" ] && for d in "$HOME/Library/Android/sdk" "$HOME/Android/Sdk"; do [ -d "$d" ] && { sdk=$d; break; }; done
  ADB="$sdk/platform-tools/adb"
fi
# Without adb the run would go on with no protection at all.
[ -x "$ADB" ] || command -v "$ADB" >/dev/null 2>&1 || { echo "hang-guard: adb nicht gefunden ($ADB)" >&2; exit 2; }
dev() { "$ADB" -s "$ANDROID_SERIAL" "$@"; }

limit="${VERIFY_TEST_HANG:-210}"
app="${VERIFY_APP_PACKAGE:-de.quervia.app.dev}"
events=$(mktemp)
logger=""; command=""
cleanup() {
  for p in $command $logger; do kill "$p" 2>/dev/null; done
  rm -f "$events"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

# Only from now on (-T 1): device-variant.sh may be reading the same buffer, so it is not cleared here.
dev logcat -v brief -T 1 TestRunner:I '*:S' > "$events" 2>/dev/null &
logger=$!

"$@" &
command=$!

# The test running now: the last start or end line names a start. Times are taken on this side, so the device clock
# does not matter.
running() { grep -E 'TestRunner.*: (started|finished): ' "$events" | tail -n 1 | sed -n 's/.*: started: \(.*\)/\1/p'; }
current=""; since=0; ended=""
while kill -0 "$command" 2>/dev/null; do
  sleep 5
  test=$(running)
  if [ "$test" != "$current" ]; then current=$test; since=$(date +%s); continue; fi
  [ -z "$test" ] || [ "$test" = "$ended" ] && continue
  if [ $(( $(date +%s) - since )) -ge "$limit" ]; then
    # "name(de.quervia.app.Class)" as logged by the runner; Class#name is what the runner's class argument takes.
    method=${test%(*}; class=${test##*(}; class=${class%)}
    echo "hang-guard: $class#$method läuft seit $limit s ohne Ende, App-Prozess wird beendet" >&2
    dev shell am force-stop "$app" >/dev/null 2>&1
    [ -n "${VERIFY_HUNG_FILE:-}" ] && echo "$class#$method" >> "$VERIFY_HUNG_FILE"
    ended=$test
  fi
done
wait "$command"
rc=$?
command=""
exit $rc
