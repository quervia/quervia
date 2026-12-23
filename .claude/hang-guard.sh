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
# A test's own cleanup dies with its process, so before ending it the guard puts back the font scale and auto-rotation it
# found at its start, those of the variant (device-variant.sh); the next test would inherit what the ended one had set.
#
# VERIFY_DIAGNOSTICS=DIR  the guard saves there the screen, the windows, the input focus, the event log and the stacks of all
#                         threads of a test it ends, while the test still hangs, in files that begin with Class.method.
# VERIFY_HUNG_FILE=PATH   the guard appends each test it ended there, one per line as Class#method (for verify.sh).
# Only time between a test's start and end counts: a hang before "started" (process start, @BeforeClass) is left to
# the outer limits (VERIFY_VARIANT_LIMIT, the CI job).
# Runs inside the emulator lock (verify.sh calls it under .claude/emulator-lock.sh), so it only touches $ANDROID_SERIAL.
set -uo pipefail

[ $# -ge 1 ] || { echo "usage: $0 COMMAND..." >&2; exit 2; }
[ -n "${ANDROID_SERIAL:-}" ] || { echo "hang-guard: ANDROID_SERIAL is not set (only under .claude/emulator-lock.sh)" >&2; exit 2; }

ADB="adb"
if ! command -v adb >/dev/null 2>&1; then
  sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
  props="$(dirname "$0")/../local.properties"
  [ -z "$sdk" ] && [ -f "$props" ] && sdk=$(sed -n 's/^sdk\.dir=//p' "$props" | tail -n 1)
  [ -z "$sdk" ] && for d in "$HOME/Library/Android/sdk" "$HOME/Android/Sdk"; do [ -d "$d" ] && { sdk=$d; break; }; done
  ADB="$sdk/platform-tools/adb"
fi
# Without adb the run would go on with no protection at all.
[ -x "$ADB" ] || command -v "$ADB" >/dev/null 2>&1 || { echo "hang-guard: adb not found ($ADB)" >&2; exit 2; }
dev() { "$ADB" -s "$ANDROID_SERIAL" "$@"; }

limit="${VERIFY_TEST_HANG:-210}"
app="${VERIFY_APP_PACKAGE:-de.quervia.app.dev}"
setting() { dev shell settings get system "$1" | tr -d '\r'; }
font=$(setting font_scale) && rotates=$(setting accelerometer_rotation) && [ -n "$font" ] && [ -n "$rotates" ] ||
  { echo "hang-guard: font size or rotation of $ANDROID_SERIAL not readable" >&2; exit 2; }
[ "$font" != null ] || font=1.0
events=$(mktemp)
window=$(mktemp)
logger=""; command=""
cleanup() {
  for p in $command $logger; do kill "$p" 2>/dev/null; done
  rm -f "$events" "$window"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

# Only from now on (-T 1): device-variant.sh may be reading the same buffer, so it is not cleared here.
# adb itself in the background, not the dev function: a subshell would keep it running after cleanup kills $logger.
"$ADB" -s "$ANDROID_SERIAL" logcat -v brief -T 1 TestRunner:I FailureEvidence:I ActivityManager:E AndroidRuntime:E '*:S' > "$events" 2>/dev/null &
logger=$!

"$@" &
command=$!

# Only whole lines: logcat may be writing the last one while it is read.
logged() { if [ -n "$(tail -c 1 "$events")" ]; then sed '$d' "$events"; else cat "$events"; fi; }
# The test running now: the last start or end line names a start. Times are taken on this side, so the device clock
# does not matter.
running() { logged | grep -E 'TestRunner.*: (started|finished): ' | tail -n 1 | sed -n 's/.*: started: \(.*\)/\1/p'; }
# Writes the log of the test's own run to $window: from its last "started" up to the next test's. The orchestrator first
# runs every test once only to list it, which logs "started" and "finished" for all of them before any runs; those lines
# are not its run. The name goes through ENVIRON, as awk -v would read backslashes in it as escapes.
own_run() {
  logged | TEST="started: $1" awk 'index($0, ENVIRON["TEST"]) { run = ""; on = 1 }
    on && /TestRunner.*: started: / && !index($0, ENVIRON["TEST"]) { on = 0 }
    on { run = run $0 "\n" }
    END { printf "%s", run }' > "$window"
}
# The test's own process, from the runner's "started" line in $window.
own_pid() { sed -n '1s/^.\/TestRunner( *\([0-9]*\)).*/\1/p' "$window"; }
# Whether the system reported the test's own process as not responding: "ANR in <app>" (alone or with its activity, not
# another package that only starts the same) and on the next line the PID from the runner's own "started" line.
not_responding() {
  local pid
  pid=$(own_pid)
  [ -n "$pid" ] && APP="): ANR in $app" PID="): PID: $pid" awk '
    function ends(line, tail) { return length(line) >= length(tail) && substr(line, length(line) - length(tail) + 1) == tail }
    anr && ends($0, ENVIRON["PID"]) { found = 1 }
    { anr = 0; at = index($0, ENVIRON["APP"]) }
    at { rest = substr($0, at + length(ENVIRON["APP"])); anr = rest == "" || substr(rest, 1, 1) == " " }
    END { exit !found }' "$window"
}
# "name(de.quervia.app.Class)" as logged by the runner; Class#name is what the runner's class argument takes.
as_filter() { local method=${1%(*} class=${1##*(}; echo "${class%)}#$method"; }
hung() { [ -n "${VERIFY_HUNG_FILE:-}" ] && echo "$1" >> "$VERIFY_HUNG_FILE"; return 0; }
# A test whose own run has no "finished" lost its process. When the system declared that process not responding during
# the run (e.g. a service start the blocked main thread never reached), its main thread hung: the same deadlock, only the
# system ended the process before the limit. That counts like a hang. Any other loss of the process (a crash) stays an
# ordinary failure.
lost() {
  echo "hang-guard: $(as_filter "$1") ended without a result (process gone)" >&2
  grep -E 'ActivityManager|AndroidRuntime' "$window" | tail -n 15 >&2
  if failed_before_stop; then
    guard_failed=1
  elif not_responding; then
    echo "hang-guard: $(as_filter "$1") was blocked (ANR), counts as a hang" >&2
    hung "$(as_filter "$1")"
  fi
}
# save_state TEST: at most 20 s, as a hung graphics driver may hold up any of the commands. A subshell, so that its jobs
# are these five alone. The stacks (native and Java frames, so also the driver call a render thread waits in) need root: su,
# which the emulator's google_apis image has. Not "adb root", which restarts adbd and so cuts the test run off. Their limit
# runs on the device, as killing adb here would leave debuggerd attached to the app.
save_state() (
  [ -n "${VERIFY_DIAGNOSTICS:-}" ] || exit 0
  filter=$(as_filter "$1"); class=${filter%#*}
  name="$VERIFY_DIAGNOSTICS/${class##*.}.${filter#*#}"
  mkdir -p "$VERIFY_DIAGNOSTICS"
  adb=("$ADB" -s "$ANDROID_SERIAL")   # not dev: the kill below has to reach adb itself
  "${adb[@]}" exec-out screencap -p > "$name.screen-at-hang.png" 2>/dev/null &
  "${adb[@]}" shell dumpsys window > "$name.window-at-hang.txt" 2>&1 &
  "${adb[@]}" shell dumpsys input > "$name.input-at-hang.txt" 2>&1 &
  "${adb[@]}" logcat -d -b events -v threadtime -t 3000 > "$name.events-at-hang.txt" 2>&1 &
  "${adb[@]}" shell "su 0 timeout -k 2 10 debuggerd -b $(own_pid) || echo 'stacks incomplete: exit code '\$?" \
    > "$name.stacks-at-hang.txt" 2>&1 &
  for _ in $(seq 20); do
    [ -n "$(jobs -pr)" ] || exit 0
    sleep 1
  done
  # shellcheck disable=SC2046
  kill $(jobs -pr) 2>/dev/null && echo "hang-guard: diagnostics of $filter incomplete (stopped after 20 s)" >&2
)
# While the hung process still holds the run up, so the next test cannot start before the system has the font.
reset_settings() {
  local now
  dev shell settings put system font_scale "$font" || return 1
  dev shell settings put system accelerometer_rotation "$rotates" || return 1
  [ "$(setting accelerometer_rotation)" = "$rotates" ] || return 1
  for _ in $(seq 20); do
    now=$(dev shell dumpsys window 2>/dev/null | sed -n 's/.*mGlobalConfiguration={\([0-9.]*\).*/\1/p' | head -n 1)
    awk -v now="${now:-0}" -v font="$font" 'BEGIN { exit !(now - font < 0.01 && font - now < 0.01) }' && return
    sleep 0.5
  done
  echo "hang-guard: font size $font did not reach the system (there ${now:-unknown})" >&2
  return 1
}
# A failure may already be on its way out when evidence collection stalls. Never retry that as a graphics hang.
# "test timed out" is the runner's own limit (timeout_msec), which a hang reaches before the guard's: no failure, and what the
# test's cleanup logs after it follows from the hang. A crash counts at any time.
failed_before_stop() {
  awk -F '[()]' 'NR == 1 { pid = $2 }
       $2 != pid { next }
       /FailureEvidence.*: test timed out$/ { over = 1 }
       /FailureEvidence.*: capture started$/ && !over { capture = 1 }
       /FailureEvidence.*: capture finished$/ { capture = 0 }
       /FailureEvidence.*: test failed$/ && !over || /AndroidRuntime.*: FATAL EXCEPTION/ { failed = 1 }
       END { exit !(capture || failed) }' "$window"
}
guard_failed=0
current=""; since=0; ended=""
check_lost() {
  [ -n "$current" ] && [ "$current" != "$ended" ] || return 0
  own_run "$current"
  grep -qF "finished: $current" "$window" || lost "$current"
}
while kill -0 "$command" 2>/dev/null; do
  sleep 5
  test=$(running)
  if [ "$test" != "$current" ]; then
    check_lost
    current=$test; since=$(date +%s); continue
  fi
  [ -z "$test" ] || [ "$test" = "$ended" ] && continue
  if [ $(( $(date +%s) - since )) -ge "$limit" ]; then
    echo "hang-guard: $(as_filter "$test") has been running for $limit s without an end, ending the app process" >&2
    own_run "$test"   # for save_state, which needs the test's process
    save_state "$test"
    [ "$(running)" = "$test" ] || continue   # it did end, while its state was saved
    if ! reset_settings; then
      echo "hang-guard: failed to restore device settings" >&2
      guard_failed=1
    fi
    [ "$(running)" = "$test" ] || continue
    own_run "$test"
    if failed_before_stop; then
      echo "hang-guard: failure or stalled diagnostics in $(as_filter "$test")" >&2
      guard_failed=1
    fi
    dev shell am force-stop "$app" >/dev/null 2>&1 || guard_failed=1
    if [ "$guard_failed" = 0 ]; then hung "$(as_filter "$test")"; fi
    ended=$test
  fi
done
wait "$command"
rc=$?
command=""
# The last test of the run may have lost its process too.
sleep 2
check_lost
# How many tests the run was to have, for verify.sh: the orchestrator lists them all in one run before it starts each in its own.
echo "hang-guard: $(sed -n 's/.*TestRunner.*: run started: \([0-9]*\) tests.*/\1/p' "$events" | sort -n | tail -n 1) tests announced" >&2
[ "$guard_failed" = 0 ] || exit 2
exit $rc
