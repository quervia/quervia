#!/usr/bin/env bash
# Decides which variants a run of android-device.yml tests, and writes that to $GITHUB_OUTPUT:
#
#   checks       the variants this run reports a check "device (VARIANT)" for
#   shard-count  shards per variant, and shards, their numbers
#   note         empty: test those variants. Otherwise why nothing needs testing; their checks then pass with it.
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

output() { echo "$1=$2" | tee -a "$GITHUB_OUTPUT"; }
fail() { echo "::error::$1"; exit 1; }

# The changed files the device tests depend on. Keep in step with the push paths of android-device.yml
# (backend/tests/test_device_plan.py compares them). Unit tests under app/src/test run in the check build.
relevant() {
  awk '/^app\/src\/test\// { next }
    /^(app|gradle|\.github\/ci)\// || /^[^\/]*\.gradle\.kts$/ || $0 == "gradle.properties" ||
    /^\.claude\/(verify|shared|device-variant|clean-install|emulator-lock|hang-guard)\.sh$/ ||
    $0 == ".github/workflows/android-device.yml"'
}

# The id of a nightly run other than this one that brought all shards of quer20 to a result on this commit, if there is one.
tested_nightly() {
  local runs run results
  runs=$(gh api --paginate "repos/$GITHUB_REPOSITORY/actions/workflows/android-device.yml/runs?event=schedule&head_sha=$GITHUB_SHA&per_page=100" \
    --jq '.workflow_runs[].id') || return
  for run in $runs; do
    [ "$run" != "$GITHUB_RUN_ID" ] || continue
    results=$(gh api --paginate "repos/$GITHUB_REPOSITORY/actions/runs/$run/jobs?filter=latest&per_page=100" \
      --jq '.jobs[] | select(.name | startswith("device (quer20, shard ")) | .conclusion // "none"') || return
    if [ "$(grep -cxE 'success|failure' <<< "$results")" = "$shards" ] && [ "$(wc -l <<< "$results")" = "$shards" ]; then echo "$run"; return; fi
  done
}

note=""
case "$EVENT" in
  pull_request) checks=(hoch quer); shards=9 ;;
  push) checks=(hoch quer quer13 hoch20) ;;
  schedule) checks=(quer20) ;;
  workflow_dispatch)
    read -ra names <<< "${VARIANTS//[$',\n\r\t']/ }"
    [ "${#names[@]}" -gt 0 ] || fail "no variant given; give a list of ${all[*]}, or all"
    [ "${names[*]}" != all ] || names=("${all[@]}")
    for name in "${names[@]}"; do
      [[ " ${all[*]} " == *" $name "* ]] || fail "unknown variant '$name'; give a list of ${all[*]}, or all"
    done
    checks=()   # each once, in the order of all
    for name in "${all[@]}"; do
      [[ " ${names[*]} " != *" $name "* ]] || checks+=("$name")
    done ;;
  *) fail "no variants defined for the event '$EVENT'" ;;
esac
checks_json=$(jq -nc '$ARGS.positional' --args -- "${checks[@]}")
shards_json=$(jq -nc "[range($shards)]")
output checks "$checks_json"
output shard-count "$shards"
output shards "$shards_json"

case "$EVENT" in
  pull_request)
    # Without rename detection a file moved out of app/ still counts, with -z git leaves names with umlauts unquoted.
    # A failing git diff ends the script here (set -e, pipefail).
    : "${BASE:?missing base}" "${HEAD:?missing head}"
    files=$(git diff --name-only --no-renames -z "$BASE...$HEAD" | tr '\0' '\n')
    needed=$(relevant <<< "$files")
    # An empty list says nothing about the app: then the tests run.
    if [ -n "$files" ] && [ -z "$needed" ]; then
      note="No file changed that the device tests depend on (unit tests under app/src/test run in the check build); device tests not needed."
    fi ;;
  schedule)
    run=$(tested_nightly) || fail "the earlier nightly runs could not be listed"
    [ -z "$run" ] ||
      note="main has not changed since the nightly run $GITHUB_SERVER_URL/$GITHUB_REPOSITORY/actions/runs/$run; not tested again." ;;
esac

output note "$note"
[ -z "$note" ] || echo "$note" >> "$GITHUB_STEP_SUMMARY"
