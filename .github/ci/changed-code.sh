#!/usr/bin/env bash
# Decides whether a run of android.yml has to check anything, and writes that to $GITHUB_OUTPUT: code=true, or code=false for
# a pull request that changes nothing but documentation. Keep in step with the push paths of android.yml.
#
# Fails closed: every command that fails ends the script red without an answer, and the required check "build" is then red.
set -euo pipefail

code=true
if [ "$EVENT" = pull_request ]; then
  : "${BASE:?missing base}" "${HEAD:?missing head}"
  # Without rename detection a file moved into docs/ still counts, with -z git leaves names with umlauts unquoted.
  files=$(git diff --name-only --no-renames -z "$BASE...$HEAD" | tr '\0' '\n')
  # verify.sh checks the feature map. An empty list says nothing about the change: then everything is checked.
  needed=$(awk '$0 == "docs/feature-map.md" || !/\.md$|^docs\//' <<< "$files")
  if [ -n "$files" ] && [ -z "$needed" ]; then code=false; fi
fi
echo "code=$code" | tee -a "$GITHUB_OUTPUT"
