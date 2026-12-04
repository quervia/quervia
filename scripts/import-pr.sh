#!/usr/bin/env bash
# Brings a pull request of the public repository into this private one, as a branch with one commit.
#
#   scripts/import-pr.sh NUMBER        pull request NUMBER of $QUERVIA_PUBLIC_REPO (default quervia/quervia)
#
# The public tree is this one minus publish/exclude.txt (scripts/export-public.sh), so a public change applies here
# unchanged: identical files have identical blobs, which lets `git apply --3way` merge even when main moved on. Paths
# under .github/ live in publish/public/ here. A change to an excluded path stops the import, and so does a commit
# without "Signed-off-by" (the DCO in CONTRIBUTING.md). The result is the branch public-pr-NUMBER, based on
# origin/main, with the contributor as author; push it and open a pull request as usual. The sync after the merge
# brings the change back to the public repository, where the pull request is then closed by hand with a link.
# Written for macOS bash 3.2 and Linux.

set -euo pipefail
cd "$(dirname "$0")/.."

fail() { echo "import-pr: $*" >&2; exit 1; }

N="${1:-}"
case "$N" in ''|*[!0-9]*) sed -n '2,12p' "$0"; exit 2 ;; esac
REPO="${QUERVIA_PUBLIC_REPO:-quervia/quervia}"
URL="https://github.com/$REPO.git"
BRANCH="public-pr-$N"

git diff --quiet && git diff --cached --quiet || fail "Arbeitsverzeichnis hat ungesicherte Änderungen"
git rev-parse --verify -q "refs/heads/$BRANCH" >/dev/null && fail "Zweig $BRANCH gibt es schon"

git fetch -q origin main
git fetch -q "$URL" "refs/pull/$N/head:refs/public/pr-$N" "refs/heads/main:refs/public/main"
HEAD_SHA=$(git rev-parse "refs/public/pr-$N")
BASE_SHA=$(git merge-base refs/public/main "$HEAD_SHA") || fail "PR $N hat keinen gemeinsamen Stand mit $REPO main"

# DCO: every commit of the pull request is signed off by its author.
unsigned=""
for c in $(git rev-list --no-merges "$BASE_SHA..$HEAD_SHA"); do
  email=$(git log -1 --format=%ae "$c")
  git log -1 --format=%B "$c" | grep -qiE "^Signed-off-by: .*<$email>\$" || unsigned="$unsigned $(git rev-parse --short "$c")"
done
[ -z "$unsigned" ] || fail "Commits ohne Signed-off-by ihres Autors:$unsigned (DCO, CONTRIBUTING.md)"

# Paths: nothing the public repository does not have, .github/ maps to publish/public/.github/.
excluded=$(sed -e 's/#.*//' -e 's/[[:space:]]*$//' -e '/^$/d' publish/exclude.txt)
blocked=""
for path in $(git diff --name-only "$BASE_SHA" "$HEAD_SHA"); do
  case "$path" in .github/*) continue ;; esac
  for ex in $excluded; do
    case "$ex" in
      */) case "$path" in "$ex"*) blocked="$blocked $path" ;; esac ;;
      *) [ "$path" = "$ex" ] && blocked="$blocked $path" ;;
    esac
  done
done
[ -z "$blocked" ] || fail "PR $N ändert Pfade, die es öffentlich nicht gibt:$blocked"

PATCH=$(mktemp "${TMPDIR:-/tmp}/quervia-pr.XXXXXX")
trap 'rm -f "$PATCH"' EXIT
git diff --binary "$BASE_SHA" "$HEAD_SHA" | sed -E \
  -e 's#^(diff --git) a/\.github/(.*) b/\.github/#\1 a/publish/public/.github/\2 b/publish/public/.github/#' \
  -e 's#^(---) a/\.github/#\1 a/publish/public/.github/#' -e 's#^(\+\+\+) b/\.github/#\1 b/publish/public/.github/#' \
  -e 's#^(rename from|rename to|copy from|copy to) \.github/#\1 publish/public/.github/#' > "$PATCH"

git checkout -q -b "$BRANCH" origin/main
if ! git apply --3way --index "$PATCH"; then
  echo "import-pr: Konflikte, im Zweig $BRANCH von Hand lösen und dann committen" >&2
  exit 1
fi

AUTHOR=$(git log -1 --format='%an <%ae>' "$HEAD_SHA")
SUBJECT=$(git log -1 --format=%s "$HEAD_SHA")
git commit -q --author="$AUTHOR" -m "$SUBJECT" -m "Übernommen aus https://github.com/$REPO/pull/$N ($(git rev-parse --short "$HEAD_SHA"))." \
  -m "$(git log --format='Signed-off-by: %an <%ae>' "$BASE_SHA..$HEAD_SHA" | sort -u)"
echo "import-pr: Zweig $BRANCH mit $(git diff --stat HEAD~1 | tail -n 1)"
