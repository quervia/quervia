#!/usr/bin/env bash
# PreToolUse hook: with VERIFY_MODE=enforce, runs .claude/verify.sh before a pull request is opened, marked ready or
# merged, and blocks that call on FAIL with the failing lines. It checks finished work only: commits, pushes of work
# in progress, PR edits and stops to ask the maintainer are never blocked. VERIFY_MODE=observe (default) only logs
# the PR steps it would have gated.

input=$(cat)

# Decide from the parsed call, not from its raw text: a commit message or a grep that mentions "gh pr create" is no PR
# step. Prints the working directory of the call if it is one, nothing otherwise.
cwd=$(printf '%s' "$input" | python3 -c '
import json, re, shlex, sys

call = json.load(sys.stdin)
tool = call.get("tool_name", "")
args = call.get("tool_input") or {}


def pr_step(words: list[str]) -> bool:
    if words[:2] == ["gh", "pr"] and len(words) > 2:
        return words[2] in ("create", "merge") or (words[2] == "ready" and "--undo" not in words)
    if words[:2] != ["gh", "api"]:
        return False
    text = " ".join(words)
    if "graphql" in words:
        return re.search(r"createPullRequest|mergePullRequest|markPullRequestReadyForReview", text) is not None
    method = next((words[i + 1] for i, w in enumerate(words[:-1]) if w in ("-X", "--method")), "")
    method = method or next((w.split("=", 1)[1] for w in words if w.startswith(("-X", "--method="))), "")
    fields = any(w in ("-f", "-F", "--field", "--raw-field", "--input") for w in words)
    method = (method or ("POST" if fields else "GET")).upper()
    path = next((w for w in words[2:] if w.startswith(("repos/", "/repos/"))), "").split("?")[0]
    return (method == "POST" and re.fullmatch(r"/?repos/[^/]+/[^/]+/pulls", path) is not None) or (
        method == "PUT" and re.fullmatch(r"/?repos/[^/]+/[^/]+/pulls/[0-9]+/merge", path) is not None
    ) or (method in ("POST", "PUT") and path.endswith("/ccr/ready_for_review"))


hit = False
if tool == "Bash":
    for part in re.split(r"&&|\|\||;|\||\n", args.get("command", "")):
        try:
            words = shlex.split(part)
        except ValueError:
            continue
        while words and "=" in words[0] and not words[0].startswith("-"):
            words = words[1:]
        hit = hit or pr_step(words)
elif re.fullmatch(r"mcp__.+__(create|merge)_pull_request", tool):
    hit = True
elif re.fullmatch(r"mcp__.+__update_pull_request", tool):
    hit = args.get("draft") is False
if hit:
    print(call.get("cwd") or ".")
' 2>/dev/null) || exit 0
[ -n "$cwd" ] || exit 0

root=$(git -C "$cwd" rev-parse --show-toplevel 2>/dev/null) || root=${CLAUDE_PROJECT_DIR:-$(dirname "$0")/../..}
cd "$root" || exit 0
[ -x .claude/verify.sh ] || exit 0
log=.claude/verify.log
stamp() { date -u +%Y-%m-%dT%H:%M:%SZ; }

if [ "${VERIFY_MODE:-observe}" != enforce ]; then
  echo "$(stamp) PR-STEP mode=observe (would run verify.sh)" >> "$log"
  exit 0
fi

# One full run per state: a PASS is remembered, so opening and then merging the same state runs once.
fingerprint=$({
  git rev-parse HEAD
  git diff --binary HEAD
  git ls-files --others --exclude-standard | grep -v '^\.claude/verify' | while read -r f; do
    [ -f "$f" ] && { echo "$f"; cat "$f"; }
  done
} | git hash-object --stdin)
state=.claude/verify-pr-state
[ "$(cat "$state" 2>/dev/null)" = "$fingerprint" ] && exit 0

output=$(VERIFY_IF_BUSY=skip .claude/verify.sh 2>&1); status=$?
if [ $status = 75 ]; then
  echo "$(stamp) PR-BUSY" >> "$log"
  echo "verify.sh läuft schon in diesem Checkout (z. B. vom Stop-Hook); nach dessen Ende den PR-Schritt wiederholen." >&2
  exit 2
fi
echo "$(stamp) PR-$([ $status = 0 ] && echo PASS || echo FAIL)" >> "$log"
if [ $status = 0 ]; then
  echo "$fingerprint" > "$state"
  exit 0
fi
echo "verify.sh ist vor dem PR-Schritt fehlgeschlagen. Beheben (höchstens 3 Versuche, dann stoppen und berichten):" >&2
echo "$output" | sed -n '/^=== verify.sh Ergebnis/,$p' | tail -n 40 >&2
exit 2
