#!/usr/bin/env bash
# Builds the public repository's tree from a commit of this private one and, with a target, commits it there.
#
#   scripts/export-public.sh --check [REV]          export REV (default HEAD) into a temporary folder and only check it
#   scripts/export-public.sh TARGET [REV]           replace the files of the public checkout TARGET with the export of
#                                                   REV and commit them there ("Sync with internal <short sha>")
#
# What leaves: every tracked file of REV, minus the paths in publish/exclude.txt, plus the files under publish/public/
# (for example the public CI). Before anything is written to TARGET the export is checked, and it stops without a
# change when a file matches publish/forbidden.txt (our server, the operator's address, local paths) or looks like
# a secret (private keys, access tokens, password hashes). Pushing stays a separate step.
# Written for macOS bash 3.2 and Linux.

set -euo pipefail
cd "$(dirname "$0")/.."

fail() { echo "export-public: $*" >&2; exit 1; }

CHECK_ONLY=0
TARGET=""
case "${1:-}" in
  --check) CHECK_ONLY=1; shift ;;
  ""|-h|--help) sed -n '2,12p' "$0"; exit 0 ;;
  *) TARGET="$1"; shift ;;
esac
REV="${1:-HEAD}"
SHA=$(git rev-parse --verify -q "$REV^{commit}") || fail "$REV ist kein Commit"

WORK=$(mktemp -d "${TMPDIR:-/tmp}/quervia-export.XXXXXX")
trap 'rm -rf "$WORK"' EXIT
TREE="$WORK/tree"
mkdir "$TREE"

# The rules come from the exported commit itself, so an old commit is exported with its own rules.
git show "$SHA:publish/exclude.txt" > "$WORK/exclude" 2>/dev/null || fail "publish/exclude.txt fehlt in $SHA"
git show "$SHA:publish/forbidden.txt" > "$WORK/forbidden" 2>/dev/null || fail "publish/forbidden.txt fehlt in $SHA"
sed -e 's/#.*//' -e 's/[[:space:]]*$//' -e '/^$/d' "$WORK/forbidden" > "$WORK/forbidden.re"
[ -s "$WORK/forbidden.re" ] || fail "publish/forbidden.txt enthält keine Muster"

# All tracked files of the commit, then drop excluded paths.
git archive --format=tar "$SHA" | tar -x -C "$TREE"
while IFS= read -r line; do
  path=$(printf '%s' "$line" | sed -e 's/#.*//' -e 's/^[[:space:]]*//' -e 's/[[:space:]]*$//')
  [ -n "$path" ] || continue
  case "$path" in /*|*..*) fail "unzulässiger Pfad in publish/exclude.txt: $path" ;; esac
  rm -rf "${TREE:?}/${path%/}"
done < "$WORK/exclude"

# Files only the public repository has; publish/ itself was excluded above, so take them from the commit.
if git cat-file -e "$SHA:publish/public" 2>/dev/null; then
  git archive --format=tar "$SHA" publish/public | tar -x -C "$WORK"
  (cd "$WORK/publish/public" && tar -cf - .) | tar -x -C "$TREE"
fi

# --- Checks ----------------------------------------------------------------------------------------------------
problems=0
if hits=$(grep -rIniE -f "$WORK/forbidden.re" "$TREE" | sed "s|^$TREE/||"); then
  echo "export-public: verbotene Angaben im Export (publish/forbidden.txt):" >&2
  printf '%s\n' "$hits" | cut -c1-200 | sed 's/^/  /' >&2
  problems=1
fi
# Secrets by their shape. A bcrypt hash needs its full 53 characters, so the placeholder '$2a$14$…' in the docs passes.
SECRETS='-----BEGIN ([A-Z]+ )?PRIVATE KEY-----|gh[pousr]_[A-Za-z0-9]{36}|github_pat_[A-Za-z0-9_]{40,}|AKIA[0-9A-Z]{16}|AIza[0-9A-Za-z_-]{35}|xox[abpr]-[A-Za-z0-9-]{10,}|sk-[A-Za-z0-9_-]{32,}|\$2[aby]\$[0-9]{2}\$[./A-Za-z0-9]{53}'
if hits=$(grep -rIlE -- "$SECRETS" "$TREE" | sed "s|^$TREE/||"); then
  echo "export-public: Datei sieht nach einem Geheimnis aus:" >&2
  printf '%s\n' "$hits" | sed 's/^/  /' >&2
  problems=1
fi
# Keys and key stores never belong in the public repository, whatever their content.
if hits=$(cd "$TREE" && find . -type f \( -name '*.jks' -o -name '*.keystore' -o -name '*.p12' -o -name '*.key' \
    -o -name 'keystore.properties' -o -name '.env' -o -name 'proxy.env' -o -name 'operator.json' \) | sed 's|^\./||'); [ -n "$hits" ]; then
  echo "export-public: Schlüssel- oder Einstellungsdatei im Export:" >&2
  printf '%s\n' "$hits" | sed 's/^/  /' >&2
  problems=1
fi
# A .pem may leave only when it holds public certificates and nothing else (the Mobilithek's root in
# backend/certificates/): every PEM block a CERTIFICATE, at least one, and no line outside the blocks but blank ones.
pem_is_certificates_only() {
  awk '
    /^-----BEGIN CERTIFICATE-----$/ { if (inside) bad = 1; inside = 1; blocks++; next }
    /^-----END CERTIFICATE-----$/   { if (!inside) bad = 1; inside = 0; next }
    /-----(BEGIN|END) /             { bad = 1; next }
    inside && /^[A-Za-z0-9+\/=]+$/  { next }
    !inside && /^[[:space:]]*$/     { next }
    { bad = 1 }
    END { exit (bad || inside || blocks == 0) ? 1 : 0 }
  ' "$1"
}
if hits=$(cd "$TREE" && find . -type f -name '*.pem' | sed 's|^\./||' | while IFS= read -r pem; do
    pem_is_certificates_only "$pem" || printf '%s\n' "$pem"
  done); [ -n "$hits" ]; then
  echo "export-public: .pem-Datei im Export, die nicht nur aus Zertifikaten besteht:" >&2
  printf '%s\n' "$hits" | sed 's/^/  /' >&2
  problems=1
fi
[ $problems = 0 ] || fail "nichts exportiert"

files=$(cd "$TREE" && find . -type f | wc -l | tr -d ' ')
echo "export-public: $SHA geprüft, $files Dateien"
if [ $CHECK_ONLY = 1 ]; then
  exit 0
fi

# --- Into the public checkout ---------------------------------------------------------------------------------------
[ -d "$TARGET/.git" ] || fail "$TARGET ist kein Git-Checkout"
git -C "$TARGET" diff --quiet && git -C "$TARGET" diff --cached --quiet || fail "$TARGET hat ungesicherte Änderungen"
# Everything but .git is replaced, so files removed here disappear there too.
find "$TARGET" -mindepth 1 -maxdepth 1 ! -name .git -exec rm -rf {} +
(cd "$TREE" && tar -cf - .) | tar -x -C "$TARGET"
git -C "$TARGET" add -A
if git -C "$TARGET" diff --cached --quiet; then
  echo "export-public: keine Änderung gegenüber dem öffentlichen Stand"
  exit 0
fi
# A merge of a pull request says "Merge pull request #n from <branch>" in its subject; its title is the body's first line.
SUBJECT=$(git log -1 --format=%s "$SHA")
case "$SUBJECT" in "Merge pull request "*) SUBJECT=$(git log -1 --format=%b "$SHA" | sed -n '/./{p;q;}') ;; esac
git -C "$TARGET" commit -q -m "Sync with internal ${SHA:0:12}" ${SUBJECT:+-m "$SUBJECT"}
echo "export-public: Commit $(git -C "$TARGET" rev-parse --short HEAD) in $TARGET (noch nicht gepusht)"
