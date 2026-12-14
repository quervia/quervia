#!/usr/bin/env bash
# PreToolUse hook: with VERIFY_MODE=enforce, runs .claude/verify.sh before a pull request is opened, marked ready or
# merged, and blocks that call on FAIL with the failing lines. Checks finished work only: commits, pushes of
# work in progress and stops to ask the maintainer are never blocked. VERIFY_MODE=observe (default): does nothing;
# verify-on-stop.sh logs instead.

input=$(cat)
[ "${VERIFY_MODE:-observe}" = enforce ] || exit 0

pr_step='gh pr (create|ready|merge)|/pulls([^a-z_/]|$)|/pulls/[0-9]+/(merge|ready_for_review)|ccr/ready_for_review|create_pull_request|merge_pull_request|update_pull_request'
echo "$input" | grep -Eq "$pr_step" || exit 0
# A read of pull requests (gh api without a write method) is not a PR step.
if echo "$input" | grep -q '"tool_name": *"Bash"' && echo "$input" | grep -Eq 'gh api' \
  && ! echo "$input" | grep -Eq -- '(-X|--method)[ =]*(POST|PUT|PATCH)|ready_for_review|/merge'; then
  exit 0
fi

cd "${CLAUDE_PROJECT_DIR:-$(dirname "$0")/../..}" || exit 0
[ -x .claude/verify.sh ] || exit 0
git rev-parse --git-dir >/dev/null 2>&1 || exit 0

# One full run per diff state: a PASS is remembered, so opening and then merging the same state runs once.
base=$(git merge-base origin/main HEAD 2>/dev/null || true)
fingerprint=$({ git diff "$base"; git ls-files --others --exclude-standard | grep -v '^\.claude/verify'; } | git hash-object --stdin)
state=.claude/verify-pr-state
[ "$(cat "$state" 2>/dev/null)" = "$fingerprint" ] && exit 0

output=$(.claude/verify.sh 2>&1); status=$?
echo "$(date -u +%Y-%m-%dT%H:%M:%SZ) PR-$([ $status = 0 ] && echo PASS || echo FAIL) status=$status" >> .claude/verify.log
if [ $status = 0 ]; then
  echo "$fingerprint" > "$state"
  exit 0
fi
if [ $status = 75 ]; then
  echo "verify.sh läuft schon in diesem Checkout; nach dessen Ende erneut versuchen." >&2
  exit 2
fi
echo "verify.sh ist vor dem PR-Schritt fehlgeschlagen. Beheben (höchstens 3 Versuche, dann stoppen und berichten):" >&2
echo "$output" | sed -n '/^=== verify.sh Ergebnis/,$p' | tail -n 40 >&2
exit 2
