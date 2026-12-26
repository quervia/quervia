#!/usr/bin/env bash
# Runs COMMAND on the CI emulator that takes the snapshot; from its end on the emulator has SECONDS to end, then it is killed.
#
#   .github/ci/end-emulator.sh SECONDS COMMAND...
#
# The emulator runner sends "emu kill" after its script and then waits, without a limit, until every process that holds the
# step's output has gone. The emulator normally ends within 25 s and kills itself after 20 s of a stuck shutdown, but it can hang
# before that timer starts: the job then ran into its own limit and was cancelled.
# The watch runs on in the background, so COMMAND's exit code goes to the runner at once and stays the step's result.
# When it had to kill, it leaves the emulator's processes and what each of their threads waited for in
# $RUNNER_TEMP/emulator-killed.txt; without that file the emulator ended by itself.
set -uo pipefail

if [ $# -lt 2 ] || ! [[ "$1" =~ ^[0-9]+$ ]]; then echo "usage: $0 SECONDS COMMAND..." >&2; exit 2; fi
: "${ANDROID_HOME:?}" "${RUNNER_TEMP:?}"
limit=$1; shift
killed="$RUNNER_TEMP/emulator-killed.txt"

# The process IDs of everything started from the emulator's folder: qemu, and its helpers (crashpad_handler, netsimd), which hold
# the output as well.
emulator_processes() { ps -A -ww -o pid= -o args= | awk -v start="$ANDROID_HOME/emulator/" 'index($2, start) == 1 { print $1 }'; }

watch() {
  local end=$((SECONDS + limit)) pids
  while pids=$(grep -Fx -f <(emulator_processes) <<< "$started"); [ -n "$pids" ]; do
    [ "$SECONDS" -lt "$end" ] || break
    sleep 1
  done
  [ -n "$pids" ] || return 0
  # Written before the kill, as the step may end with it.
  {
    echo "still there $limit s after the tests:"
    ps -ww -o pid,ppid,stat,etime,time,args -p "$(paste -sd, - <<< "$pids")"
    ps -L -o pid,tid,stat,wchan:32,time,comm -p "$(paste -sd, - <<< "$pids")"
  } > "$killed" 2>&1
  # shellcheck disable=SC2086 # one argument per process
  kill -KILL $pids
}

"$@"
rc=$?
# Taken before the runner goes on: a later step may start the next emulator, which the watch must leave alone.
started=$(emulator_processes)
if [ -n "$started" ]; then watch < /dev/null > /dev/null 2>&1 & fi
exit $rc
