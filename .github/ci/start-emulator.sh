#!/usr/bin/env bash
# Starts the CI emulator from its snapshot and returns once it answers; the emulator runs on for the steps after this one and ends
# with the job.
#
#   .github/ci/start-emulator.sh OPTIONS...     the emulator's options, as the snapshot was taken with
#
# In place of the emulator runner action, which looks for updates of the SDK first, polls every 10 s and waits for the emulator's
# end after the tests. The action still creates the AVD and takes the snapshot (android-device.yml).
# START_LIMIT=SECONDS (default 180): a snapshot loads within 10 s, a cold boot within 2 minutes; device-shard.sh refuses the latter.
set -uo pipefail

: "${ANDROID_HOME:?}" "${RUNNER_TEMP:?}"
serial="emulator-5554"
log="$RUNNER_TEMP/emulator.log"
limit=${START_LIMIT:-180}

# No output of its own: the step would last as long as the emulator holds it.
"$ANDROID_HOME/emulator/emulator" -avd test -port "${serial#emulator-}" "$@" -no-snapshot-save > "$log" 2>&1 < /dev/null &
emulator=$!

failed() { cat "$log"; echo "::error::$1"; exit 1; }
start=$SECONDS
until [ "$(adb -s "$serial" shell getprop sys.boot_completed 2> /dev/null | tr -d '\r')" = 1 ]; do
  kill -0 "$emulator" 2> /dev/null || failed 'the emulator ended while it started; its log is above'
  [ $((SECONDS - start)) -lt "$limit" ] || failed "the emulator did not answer within $limit s; its log is above"
  sleep 0.5
done
# The tests wait for the app, not for its animations.
for scale in window_animation_scale transition_animation_scale animator_duration_scale; do
  adb -s "$serial" shell settings put global "$scale" 0.0 || failed "could not switch off $scale"
done
grep -i snapshot "$log"
echo "$serial answers after $((SECONDS - start)) s"
