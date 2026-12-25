#!/usr/bin/env bash
# Quervia: one entry point for every check an agent or CI runs before calling work done.
#
#   .claude/verify.sh                      fast stage: code style, backend tests, Android unit tests, lint, build, website (like CI)
#   .claude/verify.sh --device [FLOW...]   + instrumented tests on an emulator (all, or only these flows)
#     --variant hoch,quer,quer13             … once per variant: upright/across, font 1.3 or 2.0 (13, 20); default as the emulator stands
#     --device-only                          … only the instrumented tests, without the fast stage (CI runs that separately)
#   .claude/verify.sh --server [FLOW...]   + hosted /status and instrumented tests against the hosted service
#   .claude/verify.sh --scope auto         fast stage, but only the parts the diff against main touches (hook)
#   .claude/verify.sh --stage android,web  fast stage, only these parts: android (unit tests, lint, build), web (website
#                                          and end-to-end), rest (everything else); CI runs the three as parallel jobs
#   .claude/verify.sh --fast               inner loop (= .claude/verify-fast.sh): only changed files, seconds to a minute
#   .claude/verify.sh --list-flows         flow keys and their test classes
#
# Every check ends as PASS, FAIL, SKIP (with reason) or WARN. Exit code 1 if any check failed.
# A skipped check is never a pass: name it in the report as not verified. --fast never replaces the
# full run before a PR. One run per checkout: a second one waits for the first (exit 75 if it gives up).
# Written for macOS bash 3.2 and Linux.

set -uo pipefail
cd "$(dirname "$0")/.." || exit 2
ROOT=$(pwd)
OUT="$ROOT/.claude/verify-out"
mkdir -p "$OUT"

# Hosted service; override with QUERVIA_ENDPOINT (e.g. https://api.quervia.de once it exists).
ENDPOINT="${QUERVIA_ENDPOINT:-https://api.quervia.de}"
PKG="de.quervia.app"

# Flow key -> instrumented test classes. docs/feature-map.md uses the same keys.
# Every class under app/src/androidTest must appear here (checked below).
flow_classes() {
  case "$1" in
    search)           echo "SearchFlowTest StartScreenTest" ;;
    bicycle)          echo "BicycleFlowTest StartScreenTest ModeSwitchFlowTest" ;;
    transit)          echo "TransitFlowTest" ;;
    navigation)       echo "NavigationFlowTest" ;;
    own-services)     echo "OwnServicesOnlyTest" ;;
    position)         echo "OwnPositionFlowTest LocationFlowTest" ;;
    failures)         echo "FailureFlowTest" ;;
    transit-guidance) echo "TransitGuidanceFlowTest" ;;
    destinations)     echo "SavedDestinationsFlowTest" ;;
    accessibility)    echo "AccessibilityFlowTest" ;;
    route-link)       echo "RouteLinkFlowTest RouteLinkColdStartTest" ;;
    world-map)        echo "WorldMapTest" ;;
    regional)         echo "RealBackendTest" ;;
    *) return 1 ;;
  esac
}
FLOWS="search bicycle transit navigation own-services position failures transit-guidance destinations accessibility route-link world-map regional"
HELPERS="NoLocation LayoutGuard FailureEvidence OnlyIn"   # androidTest files without tests

usage() { sed -n '2,17p' "$0" | sed 's/^# \{0,1\}//'; }

ORIG_ARGS="$*"
DEVICE=0; SERVER=0; FAST=0; SCOPE=all; SELECTED=""; EXTRA_FLOWS=""; VARIANTS=""; DEVICE_ONLY=0; STAGES=""
while [ $# -gt 0 ]; do
  case "$1" in
    --fast) FAST=1 ;;
    --device) DEVICE=1 ;;
    --server) SERVER=1 ;;
    --scope) shift; SCOPE="${1:-all}" ;;
    --variant) shift; VARIANTS=$(echo "${1:-}" | tr ',' ' ')
       [ -n "$VARIANTS" ] || { echo "--variant needs a list, e.g. hoch,quer,quer13" >&2; exit 2; }
       for v in $VARIANTS; do
         grep -qE '^(hoch|quer)(13|20)?$' <<< "$v" || { echo "Unknown variant: $v (hoch, quer, hoch13, quer13, hoch20, quer20)" >&2; exit 2; }
       done ;;
    --stage) shift; STAGES=$(echo "${1:-}" | tr ',' ' ' | xargs)   # xargs trims, so "," counts as empty
       [ -n "$STAGES" ] || { echo "--stage needs a list of android, web, rest" >&2; exit 2; }
       for st in $STAGES; do
         case "$st" in android|web|rest) ;; *) echo "Unknown stage: $st (android, web, rest)" >&2; exit 2 ;; esac
       done ;;
    --device-only) DEVICE_ONLY=1 ;;
    --list-flows) for f in $FLOWS; do printf '%-17s %s\n' "$f" "$(flow_classes "$f")"; done; exit 0 ;;
    -h|--help) usage; exit 0 ;;
    -*) echo "Unknown option: $1" >&2; usage >&2; exit 2 ;;
    *) flow_classes "$1" >/dev/null || { echo "Unknown flow: $1 (see --list-flows)" >&2; exit 2; }
       SELECTED="$SELECTED $1" ;;
  esac
  shift
done
if [ $FAST = 1 ] && { [ $DEVICE = 1 ] || [ $SERVER = 1 ] || [ -n "$SELECTED" ]; }; then
  echo "--fast checks only changed files, without a device; --device/--server/flows only without --fast" >&2; exit 2
fi
if [ -n "$STAGES" ] && { [ $FAST = 1 ] || [ $DEVICE_ONLY = 1 ]; }; then
  echo "--stage picks parts of the full stage; not with --fast or --device-only" >&2; exit 2
fi
# stage NAME: true if this part of the fast stage runs (every part without --stage).
stage() { [ -z "$STAGES" ] || case " $STAGES " in *" $1 "*) true ;; *) false ;; esac; }
if { [ -n "$VARIANTS" ] || [ $DEVICE_ONLY = 1 ]; } && [ $DEVICE = 0 ] && [ $SERVER = 0 ]; then
  echo "--variant and --device-only only with --device or --server" >&2; exit 2
fi

# --- One run per checkout --------------------------------------------------------------------
# Two runs in the same checkout build into the same app/build and write the same verify-out logs: Gradle then fails
# with "Could not write XML test results" and the logs mix (#307: the stop hook started a second run next to a
# run started by hand). So every run (also --fast) holds .claude/verify-out/verify.lock; "owner" in it names the
# process. A lock whose process is gone is taken over, by one waiting run only.
#   VERIFY_IF_BUSY=wait (default)  wait for the other run, at most VERIFY_LOCK_WAIT seconds (default 1800)
#   VERIFY_IF_BUSY=skip            do not wait (stop hook)
# Either way a busy checkout ends with exit code 75 and the holder named; nothing is checked then.
RUN_LOCK="$OUT/verify.lock"
run_lock_release() { if [ "$(cat "$RUN_LOCK/owner" 2>/dev/null | cut -d' ' -f1)" = "$$" ]; then rm -f "$RUN_LOCK/owner"; rmdir "$RUN_LOCK" 2>/dev/null; fi; return 0; }
own_run_lock() { mkdir "$RUN_LOCK" 2>/dev/null && echo "$$ $(date '+%H:%M:%S') verify.sh $ORIG_ARGS" > "$RUN_LOCK/owner"; }
run_lock_abandoned() {
  local holder pid
  holder=$(cat "$RUN_LOCK/owner" 2>/dev/null)
  pid=${holder%% *}
  if expr "$pid" : '[0-9][0-9]*$' >/dev/null; then
    ! kill -0 "$pid" 2>/dev/null
  else
    [ -n "$(find "$RUN_LOCK" -maxdepth 0 -mmin +1 2>/dev/null)" ]   # younger: just created, owner not written yet
  fi
}
try_run_lock() {
  own_run_lock && return
  run_lock_abandoned || return 1
  # Runs take over one after the other, and each looks again when its turn comes: a second one would otherwise remove the
  # lock that the first has just taken. The system drops the flock with the subshell, however that ends (Python's, as macOS
  # has no flock command).
  (
    python3 -c 'import fcntl; fcntl.flock(9, fcntl.LOCK_EX)' && run_lock_abandoned || exit 1
    echo "verify.sh: the holder of the lock ($(cat "$RUN_LOCK/owner" 2>/dev/null)) no longer runs, taking the lock over" >&2
    rm -f "$RUN_LOCK/owner"; rmdir "$RUN_LOCK" 2>/dev/null
    own_run_lock
  ) 9> "$RUN_LOCK.takeover"
}
lock_waited=0
until try_run_lock; do
  if [ "${VERIFY_IF_BUSY:-wait}" = skip ] || [ "$lock_waited" -ge "${VERIFY_LOCK_WAIT:-1800}" ]; then
    echo "verify.sh: verify.sh already runs in this checkout ($(cat "$RUN_LOCK/owner" 2>/dev/null)); nothing checked" >&2
    exit 75
  fi
  [ $((lock_waited % 60)) = 0 ] && echo "verify.sh: verify.sh already runs in this checkout ($(cat "$RUN_LOCK/owner" 2>/dev/null)), waiting …" >&2
  sleep 5; lock_waited=$((lock_waited + 5))
done
trap run_lock_release EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

RESULTS=""; FAILED=0
record() { RESULTS="$RESULTS$1|$2|$3
"; [ "$1" = FAIL ] && FAILED=1; return 0; }

# run NAME COMMAND...: output goes to .claude/verify-out/NAME.log, the tail is shown on failure.
run() {
  local name="$1"; shift
  local log="$OUT/$name.log" start end
  echo "==> $name: $*"
  start=$(date +%s)
  if "$@" >"$log" 2>&1; then
    end=$(date +%s); record PASS "$name" "$((end - start)) s"
  else
    end=$(date +%s); record FAIL "$name" "$((end - start)) s, log: .claude/verify-out/$name.log"
    tail -n 40 "$log" | sed 's/^/    /'
  fi
}

# --- Base for diff-based checks ------------------------------------------------------------
BASE=""
if git rev-parse --verify -q origin/main >/dev/null; then
  BASE=$(git merge-base origin/main HEAD 2>/dev/null || true)
fi
# git_names ARGUMENTS...: the file names a git command prints, one per line. Without quotePath git leaves umlauts as they are and
# puts only names with a line break, a quote or the like in quotes. Those are refused, as every list here would misread them.
git_names() {
  local names
  names=$(git -c core.quotePath=false "$@") || return
  if grep '^"' <<< "$names" >&2; then echo "verify.sh: file names with line breaks, quotes, backslashes or control characters cannot be checked; rename the files above" >&2; return 1; fi
  printf '%s\n' "$names"
}
# A moved file counts with its old path, too. Fails when git does, or a name is refused.
changed_files() {
  local tracked untracked
  tracked=$(git_names diff --name-only --no-renames "${BASE:-HEAD}") || return
  untracked=$(git_names ls-files --others --exclude-standard) || return
  printf '%s\n%s\n' "$tracked" "$untracked" | sed '/^$/d' | sort -u
}

# --- Which parts of the fast stage run -----------------------------------------------------
# A part is left out only when the list of changed files is there and names none of its own.
DO_BACKEND=1; DO_ANDROID=1; DO_WEB=1
if [ "$SCOPE" = auto ] && [ -n "$BASE" ]; then
  # Exactly 1 is "no match"; an error of grep must not pass for one.
  untouched() { grep -qE "$1" <<< "$files"; [ $? = 1 ]; }
  if ! files=$(changed_files); then
    echo "verify.sh: the changed files could not be listed; checking everything" >&2
  elif [ -n "$files" ]; then
    # The backend tests also run the scripts, and cut the device tests in app/src/androidTest into shards.
    untouched '^(backend/|tools/.*\.py$|app/prepare_glyphs\.py$|app/src/androidTest/|ruff\.toml$|mypy\.ini$|requirements-dev\.txt$|\.claude/([^/]*|hooks/.*)\.sh$|scripts/|web/tests/(e2e\.sh|compose\.e2e\.yaml)$|\.github/)' && DO_BACKEND=0
    untouched '^(app/|gradle|build\.gradle\.kts$|settings\.gradle\.kts$|gradle\.properties$|\.editorconfig$|config/detekt|\.claude/verify\.sh$|\.github/)' && DO_ANDROID=0
    untouched '^(web/|backend/Caddyfile$|backend/compose\.proxy\.yaml$|\.claude/verify\.sh$|\.github/)' && DO_WEB=0
  fi
fi

# --- Android SDK ---------------------------------------------------------------------------
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [ -z "$SDK" ] && [ -f local.properties ]; then
  SDK=$(sed -n 's/^sdk\.dir=//p' local.properties | tail -n 1)
fi
[ -n "$SDK" ] && [ ! -d "$SDK" ] && SDK=""
# Default places (Android Studio on macOS, ~/Android/Sdk on Linux); Gradle then needs it as ANDROID_HOME.
if [ -z "$SDK" ]; then
  for d in "$HOME/Library/Android/sdk" "$HOME/Android/Sdk"; do [ -d "$d" ] && { SDK=$d; export ANDROID_HOME="$d"; break; }; done
fi
ADB="adb"
command -v adb >/dev/null 2>&1 || ADB="$SDK/platform-tools/adb"

if [ $DEVICE_ONLY = 0 ]; then
# --- 0. Secrets, in every stage and before all tools --------------------------------------------
# The repository is public: no secrets, and none of the operator's private data (address, private e-mail).
# Secrets are found by their shape. A bcrypt hash needs its full 53 characters, so the placeholder '$2a$14$…' in the docs passes.
SECRETS='-----BEGIN ([A-Z]+ )?PRIVATE KEY-----|gh[pousr]_[A-Za-z0-9]{36}|github_pat_[A-Za-z0-9_]{40,}|AKIA[0-9A-Z]{16}|AIza[0-9A-Za-z_-]{35}|xox[abpr]-[A-Za-z0-9-]{10,}|sk-[A-Za-z0-9_-]{32,}|\$2[aby]\$[0-9]{2}\$[./A-Za-z0-9]{53}'
# search COMMAND...: runs a grep and prints what it prints. Returns 0 for a match, 1 for none, 2 when it could not search: any other
# exit code, or an error message, as git grep ends with 1 when it cannot read a file, too. The message itself is not repeated: for
# an invalid pattern it quotes the pattern, which may be private.
search() {
  local errors rc
  { errors=$("$@" 2>&1 >&3); rc=$?; } 3>&1
  [ -z "$errors" ] && [ $rc -le 1 ] || return 2
  return $rc
}
# Both checks name files and commits, never the value they found.
check_secrets() {
  search git grep -IlE --untracked -e "$SECRETS"
  case $? in
    0) echo "Looks like a secret (files above)."; return 1 ;;
    1) return 0 ;;
    *) echo "git grep failed: not checked for secrets."; return 1 ;;
  esac
}
run secrets check_secrets
SECRETS_CHECKED=$((1 - FAILED))   # nothing ran before it

if stage rest; then
# --- 1. Feature map and test classes stay in step ------------------------------------------
check_feature_map() {
  local ok=0 cls f found
  for file in app/src/androidTest/java/de/quervia/app/*.kt; do
    cls=$(basename "$file" .kt)
    case " $HELPERS " in *" $cls "*) continue ;; esac
    found=0
    for f in $FLOWS; do case " $(flow_classes "$f") " in *" $cls "*) found=1 ;; esac; done
    [ $found = 1 ] || { echo "Test class $cls belongs to no flow (verify.sh, flow_classes)"; ok=1; }
  done
  for f in $FLOWS; do
    grep -q "\`$f\`" docs/feature-map.md || { echo "Flow $f is missing in docs/feature-map.md"; ok=1; }
  done
  return $ok
}
run feature-map check_feature_map

# --- 1b. CI artifacts stay small -----------------------------------------------------------
# The Free plan has 500 MB of Actions storage; artifacts count with every hour they are kept.
# Every upload needs its own short retention-days (at most 7), not the 90-day default.
check_artifact_retention() {
  local f ups keeps days ok=0
  for f in .github/workflows/*.yml .github/workflows/*.yaml; do
    [ -f "$f" ] || continue
    ups=$(grep -c 'actions/upload-artifact' "$f" || true)
    keeps=$(grep -cE '^[[:space:]]*retention-days:' "$f" || true)
    [ "$ups" -le "$keeps" ] || { echo "$f: $ups artifact uploads, only $keeps with retention-days"; ok=1; }
    for days in $(grep -oE '^[[:space:]]*retention-days:[[:space:]]*[0-9]+' "$f" | grep -oE '[0-9]+$'); do
      [ "$days" -le 7 ] || { echo "$f: retention-days $days > 7"; ok=1; }
    done
  done
  return $ok
}
run artifact-retention check_artifact_retention

# The private patterns cannot live in the public repository, so they come from a file on the maintainer's machines
# (extended regular expressions, one per line, matched case-insensitively).
PRIVATE_PATTERNS="${QUERVIA_PRIVATE_PATTERNS:-$HOME/.quervia-release/private-patterns.txt}"
check_private_data() {
  local ok=0 people found
  search git grep -IliE --untracked -f "$PRIVATE_PATTERNS"
  case $? in
    0) echo "Private data in the files above."; ok=1 ;;
    1) ;;
    *) echo "git grep failed (an invalid pattern, a file it cannot read?): files not checked."; ok=1 ;;
  esac
  [ -n "$BASE" ] || return $ok
  if ! people=$(git log --format='%h %an <%ae> / %cn <%ce>' "$BASE..HEAD"); then
    echo "git log failed: commits not checked."; return 1
  fi
  [ -n "$people" ] || return $ok
  found=$(search grep -iE -f "$PRIVATE_PATTERNS" <<< "$people")
  case $? in
    0) cut -d' ' -f1 <<< "$found"; echo "Private data in author or committer of the commits above."; ok=1 ;;
    1) ;;
    *) echo "grep failed (an invalid pattern?): commits not checked."; ok=1 ;;
  esac
  return $ok
}
if [ -s "$PRIVATE_PATTERNS" ]; then
  run private-data check_private_data
  [ -n "$BASE" ] || record SKIP private-data-commits "no origin/main to compare with; authors of the commits not checked"
else
  record SKIP private-data "no pattern file $PRIVATE_PATTERNS (only on the maintainer's machines)"
fi

# --- 2. Changes that weaken their own checks ------------------------------------------------
TEST_DIRS=(app/src/test app/src/androidTest backend/tests web/tests)
if [ -z "$BASE" ]; then
  record SKIP checks-unchanged "no origin/main to compare with"
elif ! files=$(changed_files) || ! test_diff=$(git diff "$BASE" -- "${TEST_DIRS[@]}") \
    || ! deleted=$(git diff --name-only --diff-filter=D "$BASE" -- "${TEST_DIRS[@]}" | tr '\n' ' ' | sed 's/ $//'); then
  record FAIL checks-unchanged "no comparison with origin/main (message above)"
else
  warn=""
  touched=$(grep -E '^(\.claude/verify\.sh|\.claude/verify-fast\.sh|\.claude/hooks/|\.claude/settings\.json|\.claude/reliability\.md|REVIEW\.md|\.github/workflows/|\.editorconfig$|config/detekt|ruff\.toml$|mypy\.ini$|web/biome\.jsonc$)' <<< "$files" | tr '\n' ' ' | sed 's/ $//')
  [ -n "$touched" ] && warn="changes checks: $touched"
  [ -n "$deleted" ] && warn="$warn; deletes tests: $deleted"
  weakened=$(echo "$test_diff" | grep -cE '^\+.*(@Ignore|assumeTrue|@unittest\.skip|skipTest\(|test\.skip|test\.fixme|describe\.skip|\.only\()' || true)
  [ "$weakened" != 0 ] && warn="$warn; $weakened new skip/ignore/assume/only lines"
  # More assertions gone than added: a test may have been loosened (version 2: tests are watched too).
  removed=$(echo "$test_diff" | grep -E '^-[^-]' | grep -cE 'assert|expect\(' || true)
  added=$(echo "$test_diff" | grep -E '^\+[^+]' | grep -cE 'assert|expect\(' || true)
  [ "$removed" -gt "$added" ] && warn="$warn; $removed assertion lines removed, $added added"
  # Placeholders that pass without checking a value.
  placeholders=$(echo "$test_diff" | grep -E '^\+[^+]' | grep -cE 'assertTrue\((true|True|1)\)|toBeDefined\(\)|toBeTruthy\(\)|\.assertExists\(\)' || true)
  [ "$placeholders" != 0 ] && warn="$warn; $placeholders new placeholders (assertTrue(true), toBeDefined/toBeTruthy, assertExists instead of assertIsDisplayed)"
  if [ -n "$warn" ]; then
    record WARN checks-unchanged "${warn#; } (only with a reason in the PR)"
  else
    record PASS checks-unchanged "no check changed"
  fi
fi
fi  # stage rest

# --- Code style -------------------------------------------------------------------------------
# Formatters and linters (AGENTS.md, "Code style"): ruff for Python, ktlint and detekt for Kotlin, Biome for the website;
# for shell scripts shellcheck, for the workflows and the scripts in them actionlint.
# ruff, mypy, shellcheck and actionlint come in the versions of requirements-dev.txt, in a virtual environment of their own
# under .claude/verify-out. It keeps the file it was installed from, so a new version there installs anew.
PY_TOOLS="$OUT/python-tools"
python_tools_ready() {
  local tool installed=1
  cmp -s requirements-dev.txt "$PY_TOOLS/requirements-dev.txt" || installed=0
  for tool in ruff mypy shellcheck actionlint; do "$PY_TOOLS/bin/$tool" --version >/dev/null 2>&1 || installed=0; done
  [ $installed = 0 ] || return 0
  python3 -m venv "$PY_TOOLS" && "$PY_TOOLS/bin/pip" install -q --disable-pip-version-check -r requirements-dev.txt \
    && cp requirements-dev.txt "$PY_TOOLS/" \
    || { echo "requirements-dev.txt cannot be installed (python3 -m venv, pip, network?)"; return 1; }
}
# python_style [FILE...]: lint and format check, of the whole repository without files. Fix with: ruff check --fix; ruff format
python_style() {
  python_tools_ready || return 1
  "$PY_TOOLS/bin/ruff" check "$@" && "$PY_TOOLS/bin/ruff" format --check "$@"
}
# python_types: strict type check of the gateway modules (mypy.ini).
python_types() {
  python_tools_ready || return 1
  "$PY_TOOLS/bin/mypy"
}
# shell_style: every shell script of the repository, and the workflows with the scripts in them.
shell_style() {
  local listed file scripts=()
  python_tools_ready || return 1
  listed=$(git_names ls-files --cached --others --exclude-standard -- '*.sh') || return 1
  while IFS= read -r file; do [ -f "$file" ] && scripts+=("$file"); done <<< "$listed"
  [ ${#scripts[@]} -gt 0 ] || { echo "no shell scripts found"; return 1; }
  # Below "warning" shellcheck reports style, such as words split on purpose, which these scripts do a lot.
  "$PY_TOOLS/bin/shellcheck" --severity=warning -- "${scripts[@]}" && "$PY_TOOLS/bin/actionlint" -shellcheck "$PY_TOOLS/bin/shellcheck" -pyflakes=
}
KOTLIN_STYLE=":app:ktlintCheck :app:detekt"   # fix the layout with ./gradlew :app:ktlintFormat

# --- Fast stage (--fast, .claude/verify-fast.sh): only what the changed files need ------------
# The inner loop while iterating. It never replaces the full run before a PR.
fast_stage() {
  local files shell py fixtures mods m tests t f u kt cls classes gradle_args web
  if ! files=$(changed_files); then record FAIL fast "the changed files could not be listed (message above)"; return; fi
  if [ -z "$files$BASE" ]; then record SKIP fast "no origin/main to compare with, and nothing uncommitted"; return; fi
  if [ -z "$files" ]; then record PASS fast "nothing changed against main"; return; fi

  # Shell: all scripts and workflows, as that takes a second.
  shell=$(echo "$files" | grep -E '\.sh$|^\.github/workflows/')
  [ -n "$shell" ] && run fast-shell-style shell_style

  # Python: compile the changed files, then only the test modules that use them (or a module importing them).
  py=$(echo "$files" | grep -E '^(backend|tools|\.github/ci)/.*\.py$|^app/prepare_glyphs\.py$' | while read -r f; do [ -f "$f" ] && echo "$f"; done)
  # Types cross module boundaries: any backend change, or one to the check itself, checks all gateway modules.
  if [ -n "$py" ] || grep -qE '^(mypy\.ini|requirements-dev\.txt)$' <<< "$files"; then
    run fast-python-types python_types
  fi
  if [ -n "$py" ]; then
    # shellcheck disable=SC2086
    run fast-python-syntax python3 -m py_compile $py
    # shellcheck disable=SC2086
    run fast-python-style python_style $py
  fi
  fixtures=$(echo "$files" | grep '^backend/tests/fixtures/')
  if [ -n "$py$fixtures" ]; then
    if [ -n "$fixtures" ]; then
      tests=$(cd backend/tests && ls test_*.py | sed 's/\.py$//')
    else
      mods=""
      for f in $(echo "$py" | grep -vE '^backend/tests/test_.*\.py$'); do
        if [ "$f" = backend/pipeline/__init__.py ]; then m=pipeline; else m=$(basename "$f" .py); fi
        mods="$mods $m"
        for u in backend/*.py backend/pipeline/*.py backend/tests/*.py tools/*.py; do
          case "$u" in backend/tests/test_*.py) continue ;; esac
          if grep -qE "^[[:space:]]*(import|from)[[:space:]](.*[^[:alnum:]_])?${m}([^[:alnum:]_]|$)" "$u"; then
            if [ "$u" = backend/pipeline/__init__.py ]; then mods="$mods pipeline"; else mods="$mods $(basename "$u" .py)"; fi
          fi
        done
      done
      tests=$(echo "$py" | grep -E '^backend/tests/test_.*\.py$' | xargs -n1 basename 2>/dev/null | sed 's/\.py$//')
      for m in $mods; do
        for t in backend/tests/test_*.py; do grep -qw "$m" "$t" && tests="$tests $(basename "$t" .py)"; done
      done
      tests=$(echo $tests | tr ' ' '\n' | sort -u | tr '\n' ' ')
    fi
    if [ -n "$(echo $tests)" ]; then
      # Modules as arguments, never inside the -c string: a newline in $tests would end the command there.
      # shellcheck disable=SC2086
      run fast-backend-tests bash -c 'cd backend/tests && python3 -m unittest "$@"' unittest $tests
    else
      record SKIP fast-backend-tests "no test module uses the changed files; only syntax checked"
    fi
  fi

  # Android: compile, and run only the unit tests of the changed classes.
  kt=$(echo "$files" | grep -E '^(app/|gradle/|build\.gradle\.kts$|settings\.gradle\.kts$|gradle\.properties$)')
  if [ -n "$kt" ]; then
    if [ -z "$SDK" ]; then
      record SKIP fast-android "no Android SDK; Kotlin not verified"
    else
      gradle_args="$KOTLIN_STYLE compileDebugKotlin compileDebugUnitTestKotlin"
      grep -q '^app/src/androidTest/' <<< "$kt" && gradle_args="$gradle_args compileDebugAndroidTestKotlin"
      classes=""
      for f in $(echo "$kt" | grep -E '^app/src/(main|test)/.*\.kt$'); do
        cls=$(basename "$f" .kt)
        case "$f" in
          app/src/test/*) [ -f "$f" ] && classes="$classes $cls" ;;
          *) [ -z "$(find app/src/test -name "${cls}Test.kt" 2>/dev/null)" ] || classes="$classes ${cls}Test" ;;
        esac
      done
      classes=$(echo $classes | tr ' ' '\n' | sort -u | tr '\n' ' ')
      if [ -n "$(echo $classes)" ]; then
        gradle_args="$gradle_args testDebugUnitTest"
        for cls in $classes; do gradle_args="$gradle_args --tests *.$cls"; done
      fi
      # No globbing: "--tests *.FooTest" goes to Gradle as written.
      set -f
      # shellcheck disable=SC2086
      run fast-android ./gradlew --console=plain $gradle_args
      set +f
      [ -z "$(echo $classes)" ] && record INFO fast-android "compiled only: no unit test class for the changed files"
    fi
  fi

  # Website: code style, types of the app and of the tests, and the unit tests without a browser (seconds, #328); Playwright
  # stays in the full run.
  web=$(echo "$files" | grep -E '^web/' | grep -vE '^web/(node_modules|dist)/')
  if [ -n "$web" ]; then
    if [ ! -d web/node_modules ]; then
      record SKIP fast-web "web/node_modules is missing (npm --prefix web ci); types and unit tests not checked"
    else
      run fast-web bash -c "cd web && npm run --silent lint && npx tsc --noEmit && npx tsc --noEmit -p tsconfig.tests.json && npm run --silent test"
    fi
  fi
  [ -z "$shell$py$fixtures$kt$web" ] && record PASS fast "only files without a fast check changed (docs); verify.sh before the PR"
  return 0
}

if [ $SECRETS_CHECKED = 0 ]; then
  # Linters, compilers and tests quote the code they complain about, and CI's logs are public.
  record SKIP tools "the check secrets is not green; linters, tests and builds could print what it found"
  DEVICE=0; SERVER=0
elif [ $FAST = 1 ]; then
  fast_stage
else
# --- 3. Backend ------------------------------------------------------------------------------
if stage rest; then
run shell-style shell_style
if [ $DO_BACKEND = 1 ]; then
  run python-style python_style
  run python-types python_types
  run backend python3 -m unittest discover -s backend/tests
else
  record SKIP backend "the diff does not touch backend/ or a script"
fi
fi  # stage rest

# --- 4. Android: code style (stage rest); unit tests, lint, build (stage android) -------------
# Code style sits in rest, not android: the android stage is CI's longest job, and ktlint/detekt would lengthen it.
if stage android || stage rest; then
ANDROID_CHECK=android; stage android || ANDROID_CHECK=kotlin-style
if [ $DO_ANDROID = 0 ]; then
  record SKIP "$ANDROID_CHECK" "the diff does not touch app/ or Gradle"
elif [ -z "$SDK" ] && [ -n "${VERIFY_REQUIRE_ANDROID:-}" ]; then
  record FAIL "$ANDROID_CHECK" "no Android SDK, but VERIFY_REQUIRE_ANDROID is set"
elif [ -z "$SDK" ]; then
  record SKIP "$ANDROID_CHECK" "no Android SDK (ANDROID_HOME/local.properties); not verified"
else
  # shellcheck disable=SC2086
  stage rest && run kotlin-style ./gradlew --console=plain $KOTLIN_STYLE
  stage android && run android ./gradlew --console=plain testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest
fi
fi  # stage android, rest

# --- 4b. Website: types, build, and the real proxy configuration in Docker -------------------
# The e2e checks start backend/Caddyfile with compose.proxy.yaml and a stub gateway, so they also guard the app's endpoint.
if stage web; then
if [ $DO_WEB = 0 ]; then
  record SKIP web "the diff does not touch web/ or the proxy configuration"
elif ! command -v npm >/dev/null 2>&1; then
  if [ -n "${VERIFY_REQUIRE_WEB:-}" ]; then record FAIL web "no npm, but VERIFY_REQUIRE_WEB is set"; else record SKIP web "no npm (Node.js); not verified"; fi
else
  # The real operator file is never committed; without one, check against the placeholders (operator.example.json).
  if [ -z "${QUERVIA_OPERATOR:-}" ] && [ ! -f web/operator.json ]; then export QUERVIA_EXAMPLE_OPERATOR=1; fi
  web_build() {
    npm --prefix web ci --no-fund --no-audit && npm --prefix web run build && (cd web && npx tsc --noEmit -p tsconfig.tests.json)
  }
  run web-build web_build
  run web-style npm --prefix web run --silent lint
  # The modules of web/src in Node, without browser or Docker (web/tests/*.test.ts, #328).
  run web-unit npm --prefix web run --silent test
  if ! docker info >/dev/null 2>&1; then
    if [ -n "${VERIFY_REQUIRE_WEB:-}" ]; then record FAIL web-e2e "no Docker, but VERIFY_REQUIRE_WEB is set"; else record SKIP web-e2e "Docker is not running; proxy and website not verified"; fi
  else
    web_e2e() {
      # A no-op when the browser is already there; CI and the cloud container bring their own.
      [ -n "${PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD:-}" ] || (cd web && npx playwright install chromium) || return 1
      web/tests/e2e.sh
    }
    run web-e2e web_e2e
  fi
fi
fi  # stage web
fi  # --fast
fi  # --device-only


# --- 5./6. Instrumented tests -----------------------------------------------------------------
class_filter() {
  local list="" f c seen=" "
  for f in $SELECTED $EXTRA_FLOWS; do
    for c in $(flow_classes "$f"); do
      case "$seen" in *" $c "*) continue ;; esac
      seen="$seen$c "; list="$list${list:+,}$PKG.$c"
    done
  done
  echo "$list"
}

# Only emulators: physical phones hold real favourites, and the tests clear the app's store.
pick_emulator() {
  "$ADB" devices 2>/dev/null | awk '$2 == "device" && $1 ~ /^emulator-/ { print $1; exit }'
}

connected() {  # connected NAME EXTRA_GRADLE_ARGS...
  local name="$1"; shift
  local filter timeout v
  if [ -z "$SDK" ]; then record FAIL "$name" "requested, but no Android SDK"; return; fi
  if [ -z "$(pick_emulator)" ]; then
    record FAIL "$name" "requested, but no emulator is running (adb devices); a phone is never used"
    return
  fi
  filter=$(class_filter)
  [ -n "${VERIFY_TRANSIT_DATE:-}" ] && set -- "$@" "-Pandroid.testInstrumentationRunnerArguments.transitDate=$VERIFY_TRANSIT_DATE"
  # A test that fails slowly ends by its name after this limit (VERIFY_TEST_TIMEOUT, seconds; tests take seconds, the
  # limit is far above them). A test whose app hangs outright (the emulator's graphics deadlock) never reaches it; .claude/hang-guard.sh ends that one from outside
  # a little later (VERIFY_TEST_HANG).
  timeout=${VERIFY_TEST_TIMEOUT:-180}
  set -- "$@" "-Pandroid.testInstrumentationRunnerArguments.timeout_msec=$((timeout * 1000))"
  export VERIFY_TEST_HANG="${VERIFY_TEST_HANG:-$((timeout + 30))}"
  GRADLE_ARGS=("$@")
  # Several agents share a pool of emulators. The lock takes a free one and sets ANDROID_SERIAL for Gradle, so
  # runs, installs and adb input of different threads stay apart; it refuses a pinned ANDROID_SERIAL that is no emulator.
  # A variant turns the emulator and sets the font scale inside that lock and puts both back after (device-variant.sh).
  if [ -z "$VARIANTS" ]; then
    device_run "$name" "" "$filter"
    return
  fi
  for v in $VARIANTS; do
    device_run "$name-$v" "$v" "$filter"
  done
}

# device_run NAME VARIANT FILTER: one instrumented run (VARIANT empty: the emulator as it stands), with GRADLE_ARGS.
# If the hang guard had to end tests and they are the run's only failures, just those run once more: every such hang
# so far lay in the emulator's graphics driver, not in the app. Green the second time is a WARN that names them; anything else,
# or a second hang, is a FAIL.
# A FAIL, and a WARN after a hang, leaves NAME-diagnostics: per failed test its logcat, and the screen, windows and input focus
# from before it gave way (FailureEvidence.kt; hang-guard.sh for a test it ended, with the stacks of all its threads). CI uploads it.
device_run() {
  local name="$1" variant="$2" filter="$3"
  local results=app/build/outputs/androidTest-results/connected
  local log="$OUT/$1.log" hung="$OUT/$1.hung" diagnostics="$OUT/$1-diagnostics" start end rc again failed_again passed failed hanging
  local cmd=("$ROOT/.claude/emulator-lock.sh")
  [ -n "$variant" ] && cmd+=("$ROOT/.claude/device-variant.sh" "$variant")
  cmd+=("$ROOT/.claude/clean-install.sh" "$ADB")
  cmd+=("$ROOT/.claude/hang-guard.sh" ./gradlew --console=plain connectedDebugAndroidTest "${GRADLE_ARGS[@]}")
  rm -f "$hung"
  rm -rf "$results" "$diagnostics" "$ADDITIONAL_OUTPUT"
  echo "==> $name: ${cmd[*]}"
  start=$(date +%s)
  VERIFY_HUNG_FILE="$hung" VERIFY_DIAGNOSTICS="$diagnostics" "${cmd[@]}" ${filter:+"-Pandroid.testInstrumentationRunnerArguments.class=$filter"} >"$log" 2>&1
  rc=$?
  end=$(date +%s)
  summarize_instrumented "$name"
  keep_reports "$name"
  if ! failed=$(failed_tests "$results") || ! passed=$(passed_tests "$results"); then
    record FAIL "$name" "Unreadable device test results: $log"
    return
  fi
  if [ "$rc" = 0 ] && { [ -z "$passed" ] || [ -n "$failed" ] || [ -s "$hung" ]; }; then
    record FAIL "$name" "No passing tests or inconsistent device results: $log"
    return
  fi
  if ! complete_results "$log" "$results"; then
    echo "Missing or inconsistent test count in $log and $results"
    rc=2
  fi
  if [ "$rc" = 1 ] && [ -s "$hung" ] && ! only_tests_failed "$log" "$results" "$hung"; then rc=2; fi
  if [ $rc = 0 ]; then rm -rf "$hung" "$diagnostics"; record PASS "$name" "$((end - start)) s"; return; fi
  tail -n 40 "$log" | sed 's/^/    /'
  keep_diagnostics "$diagnostics" "$results" "$failed"
  hanging=$(sort -u "$hung" 2>/dev/null)
  if [ "$rc" != 1 ] || [ -z "$hanging" ] || [ "$failed" != "$hanging" ]; then
    record FAIL "$name" "$((end - start)) s, log: .claude/verify-out/$name.log"
    return
  fi
  again=$(paste -sd, - <<< "$failed")
  echo "==> $name: hung in the emulator, once more alone: $again"
  rm -f "$hung"
  rm -rf "$results" "$ADDITIONAL_OUTPUT"
  if VERIFY_HUNG_FILE="$hung" VERIFY_DIAGNOSTICS="$diagnostics/again" "${cmd[@]}" "-Pandroid.testInstrumentationRunnerArguments.class=$again" \
      >"$OUT/$name-rerun.log" 2>&1 && [ ! -s "$hung" ] \
      && failed_again=$(failed_tests "$results") && [ -z "$failed_again" ] \
      && passed=$(passed_tests "$results") && [ "$passed" = "$failed" ]; then
    rm -f "$hung"
    record WARN "$name" "$((end - start)) s; hung for good (pattern emulator graphics driver, #162), ended by the guard, green when run again alone: $again"
  else
    keep_diagnostics "$diagnostics/again" "$results" "$(failed_tests "$results")"
    record FAIL "$name" "$((end - start)) s; hung and was red alone, too$([ -s "$hung" ] && echo ' (hung again)'): $again, log: .claude/verify-out/$name-rerun.log"
    tail -n 40 "$OUT/$name-rerun.log" | sed 's/^/    /'
  fi
}
# keep_diagnostics DIR RESULTS TESTS: collects in DIR what the run left about TESTS, for at most 5 of them: when everything
# fails, the first ones show why, and 18 such shards would fill CI's 500 MB of artifact storage.
ADDITIONAL_OUTPUT=app/build/outputs/connected_android_test_additional_output
keep_diagnostics() {
  local dir="$1" test name number=0
  while IFS= read -r test; do
    [ -n "$test" ] || continue
    number=$((number + 1))
    name=${test%#*}; name="${name##*.}.${test#*#}"
    if [ $number -gt 5 ]; then rm -f "$dir/$name."*; continue; fi
    mkdir -p "$dir"
    find "$2" -name "logcat-${test%#*}-${test#*#}.txt" -exec cp {} "$dir/$name.logcat.txt" \;
    [ -d "$ADDITIONAL_OUTPUT" ] && find "$ADDITIONAL_OUTPUT" -name "$name.*" -exec cp {} "$dir/" \;
  done <<< "$3"
  [ $number -le 5 ] || echo "diagnostics only of the first 5 of $number tests" | tee "$dir/README.txt"
}

# Gradle reports a guard stop as a crash. Only accept that exact failure on the test the guard ended.
only_tests_failed() {
  local hung="" lost
  if [ -e "$3" ]; then hung=$(cat "$3") || return 1; fi
  grep -q 'There were failing tests' "$1" || return 1
  if grep -Ei 'Process crashed|INSTRUMENTATION_FAILED' "$1"; then return 1; fi
  lost=$(sed -n 's/^hang-guard: \(.*\) ended without a result.*/\1/p' "$1") || return 1
  if comm -23 <(sort -u <<< "$lost") <(sort -u <<< "$hung") | grep .; then return 1; fi
  python3 - "$2" "$hung" <<'PYTHON'
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

hung = set(sys.argv[2].splitlines())
for path in Path(sys.argv[1]).rglob("TEST-*.xml"):
    root = ET.parse(path).getroot()
    for case in root.iter("testcase"):
        test = f"{case.get('classname')}#{case.get('name')}"
        if test in hung:
            expected = f"Test instrumentation process crashed. Check {test}.txt for details"
            failures = case.findall("failure")
            if len(failures) != 1 or (failures[0].text or "").strip() != expected or failures[0].attrib:
                sys.exit(f"Unexpected result for hung test {test}")
            case.remove(failures[0])
            hung.remove(test)
    remaining = ET.tostring(root, encoding="unicode").lower()
    if root.find(".//error") is not None or "process crashed" in remaining or "instrumentation_failed" in remaining:
        sys.exit(f"Unexpected crash or instrumentation error in {path}")
if hung:
    sys.exit(f"Missing results for {sorted(hung)}")
PYTHON
}
complete_results() {
  local announced reported
  announced=$(sed -n 's/^hang-guard: \([0-9]*\) tests announced$/\1/p' "$1")
  reported=$(find "$2" -name 'TEST-*.xml' -exec grep -h '<testcase ' {} + | wc -l) || return 1
  [ -n "$announced" ] && [ "$announced" -gt 0 ] && [ "$announced" -eq "$reported" ]
}

# Each variant's run overwrites Gradle's results; keep a copy per variant for the failure reports.
keep_reports() {
  rm -rf "$OUT/$1-results"
  [ -d app/build/outputs/androidTest-results/connected ] && cp -R app/build/outputs/androidTest-results/connected "$OUT/$1-results"
  return 0
}

# Counts from the JUnit XML, so "green" also says how many tests ran and how many were skipped.
suite_attr() { local v; v=$(sed -n "s/.*<testsuite[^>]* $1=\"\([0-9]*\)\".*/\1/p" "$2" | head -n 1); echo "${v:-0}"; }
# Each failed test with the start of its message: CI keeps no reports, and the tail of the Gradle log names only some.
list_failures() {
  find "$1" -name 'TEST-*.xml' -print0 2>/dev/null | xargs -0 python3 -c '
import sys, xml.etree.ElementTree as ET
for path in sys.argv[1:]:
    for case in ET.parse(path).iter("testcase"):
        for bad in list(case.findall("failure")) + list(case.findall("error")):
            text = (bad.text or bad.get("message") or "").strip().splitlines()
            print("  x %s.%s" % (case.get("classname", "").split(".")[-1], case.get("name")))
            for line in text[:8]:
                print("      " + line)
'
}
# Class#method of each failed or passed test, sorted, in the form the runner's class argument takes.
failed_tests() { tests_that failed "$1"; }
passed_tests() { tests_that passed "$1"; }
tests_that() {
  find "$2" -name 'TEST-*.xml' -print0 2>/dev/null | xargs -0 python3 -c '
import sys, xml.etree.ElementTree as ET
for path in sys.argv[2:]:
    for case in ET.parse(path).iter("testcase"):
        failed = case.find("failure") is not None or case.find("error") is not None
        result = "failed" if failed else "skipped" if case.find("skipped") is not None else "passed"
        if result == sys.argv[1]:
            print("%s#%s" % (case.get("classname", ""), case.get("name")))
' "$1" | sort -u
}
summarize_instrumented() {
  local t=0 f=0 s=0 x serial
  # AGP names the files after the device, e.g. "TEST-Medium_Phone_API_35(AVD) - 15-_app-.xml".
  while IFS= read -r x; do
    t=$((t + $(suite_attr tests "$x")))
    f=$((f + $(suite_attr failures "$x") + $(suite_attr errors "$x")))
    s=$((s + $(suite_attr skipped "$x")))
  done < <(find app/build/outputs/androidTest-results/connected -name 'TEST-*.xml' 2>/dev/null)
  if [ "$t" = 0 ]; then
    record FAIL "$1" "no test results found (app/build/outputs/androidTest-results/connected)"
    return
  fi
  [ "$f" -gt 0 ] && list_failures app/build/outputs/androidTest-results/connected
  serial=$(sed -n 's/^emulator-lock: device \(emulator-[0-9]*\).*/\1/p' "$OUT/$1.log" | head -n 1)
  echo "$1: $t tests, $f failed, $s skipped${serial:+ on $serial}" >> "$OUT/$1.log"
  RESULTS="$RESULTS""INFO|$1|$t tests, $f failed, $s skipped${serial:+ on $serial} (reports: app/build/reports/androidTests/connected)
"
}

if [ $DEVICE = 1 ] && [ $SERVER = 0 ]; then
  connected device
fi

if [ $SERVER = 1 ]; then
  status_check() {
    local body
    body=$(curl -fsS -m 15 "$ENDPOINT/status") || return 1
    echo "$body"
    echo "$body" | python3 -c 'import json,sys; s=json.load(sys.stdin); r=s.get("release") or {}; assert not s.get("maintenance"), "maintenance"; assert r.get("id"), "no active release"; print("release", r["id"], "timetable", (r.get("timetable") or {}).get("firstDay"), "to", (r.get("timetable") or {}).get("lastDay"), "realtime", s.get("realtime"))'
  }
  run server-status status_check
  # Most flow tests answer from a fixed planning boundary and never reach the server. With a flow
  # selection, also run the tests that do, so --server really talks to the hosted service.
  [ -n "$SELECTED" ] && EXTRA_FLOWS="regional own-services"
  # One run against the hosted service at a time: the gateway's rate limit is shared by all emulators.
  QUERVIA_GATEWAY_LOCK=1 connected server-device "-PquerviaEndpoint=$ENDPOINT" \
    -Pandroid.testInstrumentationRunnerArguments.realBackend=true \
    -Pandroid.testInstrumentationRunnerArguments.worldTiles=true
fi

# --- Summary -------------------------------------------------------------------------------
echo
echo "=== verify.sh result ($(git rev-parse --short HEAD 2>/dev/null)$( { ! git diff --quiet HEAD 2>/dev/null || [ -n "$(git ls-files --others --exclude-standard 2>/dev/null)" ]; } && echo ', with local changes')) ==="
printf '%s' "$RESULTS" | while IFS='|' read -r state name detail; do
  [ -n "$state" ] && printf '%-5s %-24s %s\n' "$state" "$name" "$detail"
done
[ -n "$STAGES" ] && echo "Only the stages: $STAGES (other runs check the rest)"
[ -n "$SELECTED" ] && echo "Flows:$SELECTED${EXTRA_FLOWS:+ (also, for the server: $EXTRA_FLOWS)}"
exit $FAILED
