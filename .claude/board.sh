#!/usr/bin/env bash
# Keeps the GitHub project board (github.com/orgs/quervia/projects/1) in step with the issues.
#
#   .claude/board.sh set ISSUE... STATUS   add the issues to the board (if missing) and move them to STATUS
#   .claude/board.sh sync                  add open issues missing from the board, move closed ones to Done
#   .claude/board.sh show                  every board item with its status
#
# STATUS: todo | doing | human | review, or a column name as on the board. Done closes the issue (board
# workflow "Auto-close issue"), so set never moves there: close the issue with a comment instead.
# Needs a gh login with the `project` scope (gh auth refresh -h github.com -s project).

set -uo pipefail
OWNER=quervia
NUMBER=1
REPO=quervia/quervia
FAILED=0

usage() { sed -n '2,10p' "$0" | sed 's/^# \{0,1\}//'; }
die() { echo "board.sh: $*" >&2; exit 1; }

load_board() {
  local status_field
  PROJECT_ID=$(gh project view "$NUMBER" --owner "$OWNER" --format json --jq .id) \
    || die "Board not readable. Is the scope missing? gh auth refresh -h github.com -s project"
  status_field=$(gh project field-list "$NUMBER" --owner "$OWNER" --format json \
    --jq '.fields[] | select(.name == "Status") | .id as $f | .options[] | "\($f)\t\(.id)\t\(.name)"') \
    || die "Fields of the board not readable"
  FIELD_ID=$(echo "$status_field" | head -n 1 | cut -f1)
  OPTIONS=$(echo "$status_field" | cut -f2-)
  [ -n "$FIELD_ID" ] || die "The board has no field Status"
}

# The German words are input only: sessions and notes from before still pass them.
alias_for() {
  case "$(echo "$1" | tr '[:upper:]' '[:lower:]')" in
    offen|todo|neu) echo "Todo" ;;
    arbeit|in-arbeit|start|doing) echo "In Progress" ;;
    mensch|human|wartet) echo "Needs human" ;;
    review|pruefen) echo "Review" ;;
    fertig|done|zu|closed) echo "Done" ;;
    *) echo "$1" ;;
  esac
}

option_id() {
  local wanted
  wanted=$(alias_for "$1" | tr '[:upper:]' '[:lower:]')
  echo "$OPTIONS" | awk -F'\t' -v w="$wanted" 'tolower($2) == w { print $1; exit }'
}

option_names() { echo "$OPTIONS" | cut -f2 | paste -sd, - | sed 's/,/, /g'; }

set_status() {
  local issue="$1" status="$2" oid item
  oid=$(option_id "$status")
  [ -n "$oid" ] || die "Unknown status '$status'. Columns: $(option_names)"
  item=$(gh project item-add "$NUMBER" --owner "$OWNER" \
    --url "https://github.com/$REPO/issues/$issue" --format json --jq .id) \
    || { echo "#$issue not added" >&2; FAILED=1; return 1; }
  gh project item-edit --id "$item" --project-id "$PROJECT_ID" \
    --field-id "$FIELD_ID" --single-select-option-id "$oid" >/dev/null \
    || { echo "#$issue: status not set" >&2; FAILED=1; return 1; }
  echo "#$issue -> $(alias_for "$status")"
}

items() {
  gh project item-list "$NUMBER" --owner "$OWNER" --limit 1000 --format json \
    --jq ".items[] | select(.content.type == \"Issue\" and (.content.url | startswith(\"https://github.com/$REPO/issues/\"))) | \"\\(.content.number)\\t\\(.status // \"\")\""
}

cmd="${1:-}"; [ $# -gt 0 ] && shift
case "$cmd" in
  set)
    [ $# -ge 2 ] || { usage >&2; exit 2; }
    status="${*: -1}"
    [ "$(alias_for "$status")" = "$(alias_for "done")" ] \
      && die "Done closes the issue. Instead: gh issue comment <n> ... && gh issue close <n>"
    load_board
    for issue in "${@:1:$#-1}"; do set_status "${issue#\#}" "$status"; done
    ;;
  sync)
    load_board
    on_board=$(items) || die "Board items not readable"
    open_issues=$(gh issue list -R "$REPO" --state open --limit 1000 --json number,labels \
      --jq '.[] | "\(.number)\t\(any(.labels[]; .name == "ready-for-human"))"') \
      || die "Open issues not readable"
    closed_issues=$(gh issue list -R "$REPO" --state closed --limit 1000 --json number \
      --jq '.[].number') || die "Closed issues not readable"
    done_name=$(alias_for "done")
    status_of() { echo "$on_board" | awk -F'\t' -v n="$1" '$1 == n { print $2; found = 1 } END { exit !found }'; }
    while IFS="$(printf '\t')" read -r n human; do
      [ -n "$n" ] || continue
      if st=$(status_of "$n"); then
        [ "$st" = "$done_name" ] && set_status "$n" todo
      elif [ "$human" = true ]; then set_status "$n" human
      else set_status "$n" todo
      fi
    done <<EOF_OPEN
$open_issues
EOF_OPEN
    for n in $closed_issues; do
      st=$(status_of "$n") && [ "$st" != "$done_name" ] && set_status "$n" "done"
    done
    [ "$FAILED" = 0 ] && echo "Board in sync."
    ;;
  show) items | sort -t"$(printf '\t')" -k2,2 -k1,1n ;;
  -h|--help|"") usage ;;
  *) usage >&2; exit 2 ;;
esac
exit "$FAILED"
