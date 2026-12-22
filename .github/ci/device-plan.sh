#!/usr/bin/env bash
# Decides which variants a run of android-device.yml tests, and writes that to $GITHUB_OUTPUT:
#
#   checks       the variants this run reports a check "device (VARIANT)" for
#   shard-count  shards per variant, and shards, their numbers
#   variants     the variants it tests: those of checks, or [] when nothing needs testing (note says why)
#
# Which variants run when:
#   pull request  hoch, quer (the required checks), in 9 shards each: 18 jobs fit the 20 the organisation may run at once.
#                 None when only files changed that the device tests do not depend on.
#   push to main  those and the larger fonts quer13, hoch20, in 3 shards each; more would hold every pull request in the queue.
#   nightly       quer20, unless a nightly run already tested this commit of main.
#   manual        VARIANTS: a list of names, or "all" for all five.
#
# Fails closed: every command that fails ends the script red, and the required checks then turn red (job device).
set -euo pipefail

all=(hoch quer quer13 hoch20 quer20)
shards=3

json() { jq -nc '$ARGS.positional' --args -- "$@"; }
output() { echo "$1=$2" | tee -a "$GITHUB_OUTPUT"; }
fail() { echo "::error::$1"; exit 1; }

# The variants named in $1, separated by commas or spaces, each once and in the order of all.
chosen() {
  local names name variant picked=()
  read -ra names <<< "${1//[$',\n\r\t']/ }"
  [ "${#names[@]}" -gt 0 ] || { echo "no variant given" >&2; return 1; }
  if [ "${names[*]}" = all ]; then names=("${all[@]}"); fi
  for name in "${names[@]}"; do
    [[ " ${all[*]} " == *" $name "* ]] || { echo "unknown variant '$name'" >&2; return 1; }
  done
  for variant in "${all[@]}"; do
    [[ " ${names[*]} " != *" $variant "* ]] || picked+=("$variant")
  done
  echo "${picked[*]}"
}

# The changed files the device tests depend on. Keep in step with the push paths of android-device.yml
# (backend/tests/test_device_plan.py compares them). Unit tests under app/src/test run in the check build.
relevant() {
  awk '/^app\/src\/test\// { next }
    /^(app|gradle|\.github\/ci)\// || /^[^\/]*\.gradle\.kts$/ || $0 == "gradle.properties" ||
    /^\.claude\/(verify|device-variant|clean-install|emulator-lock|hang-guard)\.sh$/ ||
    $0 == ".github/workflows/android-device.yml"'
}

# Whether a nightly run other than this one brought all shards of quer20 to a result on this commit.
tested_nightly() {
  local runs run results
  runs=$(gh api --paginate "repos/$GITHUB_REPOSITORY/actions/workflows/android-device.yml/runs?event=schedule&head_sha=$GITHUB_SHA&per_page=100" \
    --jq '.workflow_runs[].id') || return 2
  for run in $runs; do
    [ "$run" != "$GITHUB_RUN_ID" ] || continue
    results=$(gh api --paginate "repos/$GITHUB_REPOSITORY/actions/runs/$run/jobs?filter=latest&per_page=100" \
      --jq '.jobs[] | select(.name | startswith("device (quer20, shard ")) | .conclusion // "none"') || return 2
    if [ -n "$results" ] && ! grep -qvxE 'success|failure' <<< "$results"; then echo "$run"; return 0; fi
  done
  return 1
}

note=""
case "$EVENT" in
  pull_request) checks=(hoch quer); shards=9 ;;
  push) checks=(hoch quer quer13 hoch20) ;;
  schedule) checks=(quer20) ;;
  workflow_dispatch)
    list=$(chosen "$VARIANTS" 2>&1) || fail "$list; give a list of ${all[*]}, or all"
    read -ra checks <<< "$list" ;;
  *) fail "no variants defined for the event '$EVENT'" ;;
esac
output checks "$(json "${checks[@]}")"
output shard-count "$shards"
output shards "$(jq -nc "[range($shards)]")"

case "$EVENT" in
  pull_request)
    # Without rename detection a file moved out of app/ still counts, with -z git leaves names with umlauts unquoted.
    # A failing git diff ends the script here (set -e, pipefail).
    files=$(git diff --name-only --no-renames -z "$BASE...$HEAD" | tr '\0' '\n')
    needed=$(relevant <<< "$files")
    # An empty list says nothing about the app: then the tests run.
    if [ -n "$files" ] && [ -z "$needed" ]; then
      note="No file changed that the device tests depend on (unit tests under app/src/test run in the check build); device tests not needed."
    fi ;;
  schedule)
    rc=0
    run=$(tested_nightly) || rc=$?
    case $rc in
      0) note="main has not changed since the nightly run $GITHUB_SERVER_URL/$GITHUB_REPOSITORY/actions/runs/$run; not tested again." ;;
      1) ;;
      *) fail "the earlier nightly runs could not be listed" ;;
    esac ;;
esac

output note "$note"
if [ -n "$note" ]; then
  echo "$note" >> "$GITHUB_STEP_SUMMARY"
  output variants '[]'
else
  output variants "$(json "${checks[@]}")"
fi
