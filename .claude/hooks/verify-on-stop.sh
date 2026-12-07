#!/usr/bin/env bash
# Stop hook: runs the fast stage of .claude/verify.sh on the parts the branch changed.
#
# VERIFY_MODE=observe (default, set in .claude/settings.json): runs in the background and only
#   appends to .claude/verify.log, so a turn never waits for Gradle. The log shows how often
#   enforce would have blocked.
# VERIFY_MODE=enforce: runs in the foreground; a failure blocks the stop and hands the summary
#   back to the agent (fix it, at most 3 attempts, then stop and report).
#
# The same diff state is verified once: the fingerprint of the diff against main is remembered.
# verify.sh allows one run per checkout (#307). The hook never waits for a run already going (started by hand or by
# an earlier stop): it logs BUSY and leaves the fingerprint unset, so the next stop tries again.

input=$(cat)
mode="${VERIFY_MODE:-observe}"
cd "${CLAUDE_PROJECT_DIR:-$(dirname "$0")/../..}" || exit 0
[ -x .claude/verify.sh ] || exit 0
git rev-parse --git-dir >/dev/null 2>&1 || exit 0

# Already blocked once in this stop: let it through instead of looping.
echo "$input" | grep -q '"stop_hook_active": *true' && exit 0

base=$(git merge-base origin/main HEAD 2>/dev/null || true)
[ -n "$base" ] || exit 0
untracked=$(git ls-files --others --exclude-standard | grep -v '^\.claude/verify')
if git diff --quiet "$base" && [ -z "$untracked" ]; then
  exit 0   # nothing changed against main
fi
fingerprint=$({ git diff "$base"; echo "$untracked" | while read -r f; do [ -f "$f" ] && { echo "$f"; cat "$f"; }; done; } | git hash-object --stdin)
state=.claude/verify-state
[ "$(cat "$state" 2>/dev/null)" = "$fingerprint" ] && exit 0

log=.claude/verify.log
branch=$(git symbolic-ref -q --short HEAD 2>/dev/null || git rev-parse --short HEAD)
verify_and_log() {
  local output status summary
  output=$(VERIFY_IF_BUSY=skip .claude/verify.sh --scope auto 2>&1); status=$?
  if [ $status = 75 ]; then   # another verify.sh runs in this checkout: nothing was checked
    echo "$(date -u +%Y-%m-%dT%H:%M:%SZ) BUSY mode=$mode branch=$branch $(echo "$output" | tail -n 1)" >> "$log"
    echo "$output"
    return 75
  fi
  summary=$(echo "$output" | sed -n '/^=== verify.sh Ergebnis/,$p' | grep -E '^(FAIL|SKIP|WARN)' | awk '{print $1":"$2}' | tr '\n' ' ')
  if [ $status = 0 ]; then
    echo "$(date -u +%Y-%m-%dT%H:%M:%SZ) PASS mode=$mode branch=$branch ${summary}" >> "$log"
  else
    echo "$(date -u +%Y-%m-%dT%H:%M:%SZ) FAIL mode=$mode branch=$branch ${summary}" >> "$log"
  fi
  echo "$fingerprint" > "$state"
  echo "$output"
  return $status
}

if [ "$mode" = enforce ]; then
  output=$(verify_and_log); status=$?
  [ $status = 75 ] && exit 0   # a run is already going; this one never blocks on someone else's run
  if [ $status != 0 ]; then
    echo "verify.sh ist fehlgeschlagen. Beheben (höchstens 3 Versuche, dann stoppen und berichten):" >&2
    echo "$output" | tail -n 60 >&2
    exit 2
  fi
  exit 0
fi

# observe: detach, never block the turn; verify.sh's own lock keeps it to one run per checkout
( verify_and_log >/dev/null 2>&1 & ) >/dev/null 2>&1
exit 0
