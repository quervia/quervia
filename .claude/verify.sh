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
    suche)            echo "SearchFlowTest StartScreenTest" ;;
    fahrrad)          echo "BicycleFlowTest StartScreenTest ModeSwitchFlowTest" ;;
    oepnv)            echo "TransitFlowTest" ;;
    navigation)       echo "NavigationFlowTest" ;;
    eigene-dienste)   echo "OwnServicesOnlyTest" ;;
    position)         echo "OwnPositionFlowTest LocationFlowTest" ;;
    fehler)           echo "FailureFlowTest" ;;
    oepnv-begleiten)  echo "TransitGuidanceFlowTest" ;;
    ziele)            echo "SavedDestinationsFlowTest" ;;
    barrierefreiheit) echo "AccessibilityFlowTest" ;;
    routenlink)       echo "RouteLinkFlowTest RouteLinkColdStartTest" ;;
    weltkarte)        echo "WorldMapTest" ;;
    regional)         echo "RealBackendTest" ;;
    *) return 1 ;;
  esac
}
FLOWS="suche fahrrad oepnv navigation eigene-dienste position fehler oepnv-begleiten ziele barrierefreiheit routenlink weltkarte regional"
HELPERS="NoLocation LayoutGuard FailureEvidence"   # androidTest files without tests

KNOWN_QUER20=.claude/quer20-known-failures.txt
# The tests a list of known failures names (Class#method first on the line, "#" starts a comment line), sorted.
known_tests() { awk '!/^#/ && NF { print $1 }' "$1" | sort -u; }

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
       [ -n "$VARIANTS" ] || { echo "--variant braucht eine Liste, z. B. hoch,quer,quer13" >&2; exit 2; }
       for v in $VARIANTS; do
         echo "$v" | grep -qE '^(hoch|quer)(13|20)?$' || { echo "Unbekannte Variante: $v (hoch, quer, hoch13, quer13, hoch20, quer20)" >&2; exit 2; }
       done ;;
    --stage) shift; STAGES=$(echo "${1:-}" | tr ',' ' ' | xargs)   # xargs trims, so "," counts as empty
       [ -n "$STAGES" ] || { echo "--stage braucht eine Liste aus android, web, rest" >&2; exit 2; }
       for st in $STAGES; do
         case "$st" in android|web|rest) ;; *) echo "Unbekannte Stufe: $st (android, web, rest)" >&2; exit 2 ;; esac
       done ;;
    --device-only) DEVICE_ONLY=1 ;;
    --list-flows) for f in $FLOWS; do printf '%-17s %s\n' "$f" "$(flow_classes "$f")"; done; exit 0 ;;
    -h|--help) usage; exit 0 ;;
    -*) echo "Unbekannte Option: $1" >&2; usage >&2; exit 2 ;;
    *) flow_classes "$1" >/dev/null || { echo "Unbekannter Flow: $1 (siehe --list-flows)" >&2; exit 2; }
       SELECTED="$SELECTED $1" ;;
  esac
  shift
done
if [ $FAST = 1 ] && { [ $DEVICE = 1 ] || [ $SERVER = 1 ] || [ -n "$SELECTED" ]; }; then
  echo "--fast prüft nur geänderte Dateien ohne Gerät; --device/--server/Flows nur ohne --fast" >&2; exit 2
fi
if [ -n "$STAGES" ] && { [ $FAST = 1 ] || [ $DEVICE_ONLY = 1 ]; }; then
  echo "--stage wählt Teile der vollen Stufe; nicht mit --fast oder --device-only" >&2; exit 2
fi
# stage NAME: true if this part of the fast stage runs (every part without --stage).
stage() { [ -z "$STAGES" ] || case " $STAGES " in *" $1 "*) true ;; *) false ;; esac; }
if { [ -n "$VARIANTS" ] || [ $DEVICE_ONLY = 1 ]; } && [ $DEVICE = 0 ] && [ $SERVER = 0 ]; then
  echo "--variant und --device-only nur mit --device oder --server" >&2; exit 2
fi

# --- One run per checkout --------------------------------------------------------------------
# Two runs in the same checkout build into the same app/build and write the same verify-out logs: Gradle then fails
# with "Could not write XML test results" and the logs mix (#307: the stop hook started a second run next to a
# run started by hand). So every run (also --fast) holds .claude/verify-out/verify.lock; "owner" in it names the
# process. A lock whose process is gone is taken over.
#   VERIFY_IF_BUSY=wait (default)  wait for the other run, at most VERIFY_LOCK_WAIT seconds (default 1800)
#   VERIFY_IF_BUSY=skip            do not wait (stop hook)
# Either way a busy checkout ends with exit code 75 and the holder named; nothing is checked then.
RUN_LOCK="$OUT/verify.lock"
run_lock_release() { if [ "$(cat "$RUN_LOCK/owner" 2>/dev/null | cut -d' ' -f1)" = "$$" ]; then rm -f "$RUN_LOCK/owner"; rmdir "$RUN_LOCK" 2>/dev/null; fi; return 0; }
try_run_lock() {
  local holder pid
  if ! mkdir "$RUN_LOCK" 2>/dev/null; then
    holder=$(cat "$RUN_LOCK/owner" 2>/dev/null)
    pid=${holder%% *}
    if expr "$pid" : '[0-9][0-9]*$' >/dev/null; then
      kill -0 "$pid" 2>/dev/null && return 1
    elif [ -z "$(find "$RUN_LOCK" -maxdepth 0 -mmin +1 2>/dev/null)" ]; then
      return 1   # just created, owner not written yet
    fi
    echo "verify.sh: Halter der Sperre ($holder) läuft nicht mehr, Sperre wird übernommen" >&2
    rm -f "$RUN_LOCK/owner"; rmdir "$RUN_LOCK" 2>/dev/null
    mkdir "$RUN_LOCK" 2>/dev/null || return 1
  fi
  echo "$$ $(date '+%H:%M:%S') verify.sh $ORIG_ARGS" > "$RUN_LOCK/owner"
}
lock_waited=0
until try_run_lock; do
  if [ "${VERIFY_IF_BUSY:-wait}" = skip ] || [ "$lock_waited" -ge "${VERIFY_LOCK_WAIT:-1800}" ]; then
    echo "verify.sh: in diesem Checkout läuft schon verify.sh ($(cat "$RUN_LOCK/owner" 2>/dev/null)); nichts geprüft" >&2
    exit 75
  fi
  [ $((lock_waited % 60)) = 0 ] && echo "verify.sh: in diesem Checkout läuft schon verify.sh ($(cat "$RUN_LOCK/owner" 2>/dev/null)), warte …" >&2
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
    end=$(date +%s); record FAIL "$name" "$((end - start)) s, Log: .claude/verify-out/$name.log"
    tail -n 40 "$log" | sed 's/^/    /'
  fi
}

# --- Base for diff-based checks ------------------------------------------------------------
BASE=""
if git rev-parse --verify -q origin/main >/dev/null; then
  BASE=$(git merge-base origin/main HEAD 2>/dev/null || true)
fi
changed_files() {
  { if [ -n "$BASE" ]; then git diff --name-only "$BASE"; else git diff --name-only HEAD; fi
    git ls-files --others --exclude-standard; } 2>/dev/null | sort -u
}

# --- Which parts of the fast stage run -----------------------------------------------------
DO_BACKEND=1; DO_ANDROID=1; DO_WEB=1
if [ "$SCOPE" = auto ]; then
  if [ -z "$BASE" ]; then
    : # no base to compare against: run everything
  else
    files=$(changed_files)
    echo "$files" | grep -qE '^(backend/|tools/.*\.py$|ruff\.toml$|mypy\.ini$|requirements-dev\.txt$|\.claude/verify\.sh$|\.github/)' || DO_BACKEND=0
    echo "$files" | grep -qE '^(app/|gradle|build\.gradle\.kts$|settings\.gradle\.kts$|gradle\.properties$|\.editorconfig$|config/detekt|\.claude/verify\.sh$|\.github/)' || DO_ANDROID=0
    echo "$files" | grep -qE '^(web/|backend/Caddyfile$|backend/compose\.proxy\.yaml$|\.claude/verify\.sh$|\.github/)' || DO_WEB=0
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
if stage rest; then
# --- 1. Feature map and test classes stay in step ------------------------------------------
check_feature_map() {
  local ok=0 cls f found
  for file in app/src/androidTest/java/de/quervia/app/*.kt; do
    cls=$(basename "$file" .kt)
    case " $HELPERS " in *" $cls "*) continue ;; esac
    found=0
    for f in $FLOWS; do case " $(flow_classes "$f") " in *" $cls "*) found=1 ;; esac; done
    [ $found = 1 ] || { echo "Testklasse $cls keinem Flow zugeordnet (verify.sh, flow_classes)"; ok=1; }
  done
  for f in $FLOWS; do
    grep -q "\`$f\`" docs/feature-map.md || { echo "Flow $f fehlt in docs/feature-map.md"; ok=1; }
  done
  return $ok
}
run feature-map check_feature_map

# A renamed or deleted test must leave the list, or its next failure under the new name counts as new.
check_known_failures() {
  local test class ok=0
  while read -r test; do
    class=${test%%#*}; class=${class##*.}
    grep -qF "fun ${test#*#}(" "app/src/androidTest/java/de/quervia/app/$class.kt" \
      || { echo "$test steht in $KNOWN_QUER20, aber nicht im Testcode"; ok=1; }
  done < <(known_tests "$KNOWN_QUER20")
  return $ok
}
run bekannte-fehler check_known_failures

# --- 1b. CI artifacts stay small -----------------------------------------------------------
# The Free plan has 500 MB of Actions storage; artifacts count with every hour they are kept.
# Every upload needs its own short retention-days (at most 7), not the 90-day default.
check_artifact_retention() {
  local f ups keeps days ok=0
  for f in .github/workflows/*.yml .github/workflows/*.yaml; do
    [ -f "$f" ] || continue
    ups=$(grep -c 'actions/upload-artifact' "$f" || true)
    keeps=$(grep -cE '^[[:space:]]*retention-days:' "$f" || true)
    [ "$ups" -le "$keeps" ] || { echo "$f: $ups Artefakt-Uploads, nur $keeps mit retention-days"; ok=1; }
    for days in $(grep -oE '^[[:space:]]*retention-days:[[:space:]]*[0-9]+' "$f" | grep -oE '[0-9]+$'); do
      [ "$days" -le 7 ] || { echo "$f: retention-days $days > 7"; ok=1; }
    done
  done
  return $ok
}
run artefakt-aufbewahrung check_artifact_retention

# The repository is public: no secrets, and none of the operator's private data (address, private e-mail).
# Secrets are found by their shape. A bcrypt hash needs its full 53 characters, so the placeholder '$2a$14$…' in the docs passes.
SECRETS='-----BEGIN ([A-Z]+ )?PRIVATE KEY-----|gh[pousr]_[A-Za-z0-9]{36}|github_pat_[A-Za-z0-9_]{40,}|AKIA[0-9A-Z]{16}|AIza[0-9A-Za-z_-]{35}|xox[abpr]-[A-Za-z0-9-]{10,}|sk-[A-Za-z0-9_-]{32,}|\$2[aby]\$[0-9]{2}\$[./A-Za-z0-9]{53}'
check_secrets() {
  if git grep -IlE --untracked -e "$SECRETS"; then echo "Sieht nach einem Geheimnis aus (Dateien oben)."; return 1; fi
}
run geheimnisse check_secrets
# The private patterns cannot live in the public repository, so they come from a file on the maintainer's machines
# (extended regular expressions, one per line, matched case-insensitively).
PRIVATE_PATTERNS="${QUERVIA_PRIVATE_PATTERNS:-$HOME/.quervia-release/private-patterns.txt}"
check_private_data() {
  local ok=0
  if git grep -IniE --untracked -f "$PRIVATE_PATTERNS"; then echo "Private Angaben in den Dateien oben."; ok=1; fi
  if [ -n "$BASE" ] && git log --format='%h %an <%ae> / %cn <%ce>' "$BASE..HEAD" | grep -iE -f "$PRIVATE_PATTERNS"; then
    echo "Private Angaben in Autor oder Committer der Commits oben."; ok=1
  fi
  return $ok
}
if [ -s "$PRIVATE_PATTERNS" ]; then
  run private-angaben check_private_data
else
  record SKIP private-angaben "keine Musterdatei $PRIVATE_PATTERNS (liegt nur auf den Rechnern des Maintainers)"
fi

# --- 2. Changes that weaken their own checks ------------------------------------------------
if [ -z "$BASE" ]; then
  record SKIP pruefungen-unveraendert "kein origin/main zum Vergleich"
else
  warn=""
  touched=$(changed_files | grep -E '^(\.claude/verify\.sh|\.claude/verify-fast\.sh|\.claude/hooks/|\.claude/settings\.json|\.claude/reliability\.md|REVIEW\.md|\.claude/quer20-known-failures\.txt|\.github/workflows/|\.editorconfig$|config/detekt|ruff\.toml$|mypy\.ini$|web/biome\.jsonc$)' | tr '\n' ' ' | sed 's/ $//')
  [ -n "$touched" ] && warn="ändert Prüfungen: $touched"
  TEST_DIRS="app/src/test app/src/androidTest backend/tests web/tests"
  # shellcheck disable=SC2086
  deleted=$(git diff --name-only --diff-filter=D "$BASE" -- $TEST_DIRS | tr '\n' ' ' | sed 's/ $//')
  [ -n "$deleted" ] && warn="$warn; löscht Tests: $deleted"
  # shellcheck disable=SC2086
  test_diff=$(git diff "$BASE" -- $TEST_DIRS)
  weakened=$(echo "$test_diff" | grep -cE '^\+.*(@Ignore|assumeTrue|@unittest\.skip|skipTest\(|test\.skip|test\.fixme|describe\.skip|\.only\()' || true)
  [ "$weakened" != 0 ] && warn="$warn; $weakened neue Skip/Ignore/assume/only-Zeilen"
  # More assertions gone than added: a test may have been loosened (version 2: tests are watched too).
  removed=$(echo "$test_diff" | grep -E '^-[^-]' | grep -cE 'assert|expect\(' || true)
  added=$(echo "$test_diff" | grep -E '^\+[^+]' | grep -cE 'assert|expect\(' || true)
  [ "$removed" -gt "$added" ] && warn="$warn; $removed Assertion-Zeilen entfernt, $added hinzugefügt"
  # Placeholders that pass without checking a value.
  placeholders=$(echo "$test_diff" | grep -E '^\+[^+]' | grep -cE 'assertTrue\((true|True|1)\)|toBeDefined\(\)|toBeTruthy\(\)|\.assertExists\(\)' || true)
  [ "$placeholders" != 0 ] && warn="$warn; $placeholders neue Platzhalter (assertTrue(true), toBeDefined/toBeTruthy, assertExists statt assertIsDisplayed)"
  if [ -n "$warn" ]; then
    record WARN pruefungen-unveraendert "${warn#; } (nur mit Begründung im PR)"
  else
    record PASS pruefungen-unveraendert "keine Prüfung geändert"
  fi
fi
fi  # stage rest

# --- Code style -------------------------------------------------------------------------------
# Formatters and linters (AGENTS.md, "Code style"): ruff for Python, ktlint and detekt for Kotlin, Biome for the website.
# ruff and mypy come in the versions of requirements-dev.txt, in a virtual environment of their own under .claude/verify-out.
PY_TOOLS="$OUT/python-tools"
python_tools_ready() {
  local ruff mypy
  ruff="ruff $(sed -n 's/^ruff==//p' requirements-dev.txt)"
  mypy="mypy $(sed -n 's/^mypy==//p' requirements-dev.txt)"
  # mypy appends "(compiled: yes)" to its version.
  [ "$("$PY_TOOLS/bin/ruff" --version 2>/dev/null)" = "$ruff" ] \
    && "$PY_TOOLS/bin/mypy" --version 2>/dev/null | grep -q "^$mypy " && return 0
  python3 -m venv "$PY_TOOLS" && "$PY_TOOLS/bin/pip" install -q --disable-pip-version-check -r requirements-dev.txt \
    || { echo "$ruff / $mypy nicht installierbar (python3 -m venv, pip, Netz?)"; return 1; }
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
KOTLIN_STYLE=":app:ktlintCheck :app:detekt"   # fix the layout with ./gradlew :app:ktlintFormat

# --- Fast stage (--fast, .claude/verify-fast.sh): only what the changed files need ------------
# The inner loop while iterating. It never replaces the full run before a PR.
fast_stage() {
  local files py fixtures mods m tests t f u kt cls classes gradle_args web
  files=$(changed_files)
  if [ -z "$files" ]; then record PASS schnell "nichts geändert gegenüber main"; return; fi

  # Backend: compile the changed files, then only the test modules that use them (or a module importing them).
  py=$(echo "$files" | grep -E '^backend/.*\.py$' | while read -r f; do [ -f "$f" ] && echo "$f"; done)
  # Types cross module boundaries: any backend change, or one to the check itself, checks all gateway modules.
  if [ -n "$py" ] || echo "$files" | grep -qE '^(mypy\.ini|requirements-dev\.txt)$'; then
    run schnell-python-typen python_types
  fi
  if [ -n "$py" ]; then
    # shellcheck disable=SC2086
    run schnell-python-syntax python3 -m py_compile $py
    # shellcheck disable=SC2086
    run schnell-python-stil python_style $py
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
        for u in backend/*.py backend/pipeline/*.py backend/tests/*.py; do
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
      run schnell-backend-tests bash -c 'cd backend/tests && python3 -m unittest "$@"' unittest $tests
    else
      record SKIP schnell-backend-tests "kein Testmodul nutzt die geänderten Dateien; nur Syntax geprüft"
    fi
  fi

  # Android: compile, and run only the unit tests of the changed classes.
  kt=$(echo "$files" | grep -E '^(app/|gradle/|build\.gradle\.kts$|settings\.gradle\.kts$|gradle\.properties$)')
  if [ -n "$kt" ]; then
    if [ -z "$SDK" ]; then
      record SKIP schnell-android "kein Android-SDK; Kotlin nicht verifiziert"
    else
      gradle_args="$KOTLIN_STYLE compileDebugKotlin compileDebugUnitTestKotlin"
      echo "$kt" | grep -q '^app/src/androidTest/' && gradle_args="$gradle_args compileDebugAndroidTestKotlin"
      classes=""
      for f in $(echo "$kt" | grep -E '^app/src/(main|test)/.*\.kt$'); do
        cls=$(basename "$f" .kt)
        case "$f" in
          app/src/test/*) [ -f "$f" ] && classes="$classes $cls" ;;
          *) for t in $(find app/src/test -name "${cls}Test.kt" 2>/dev/null); do classes="$classes $(basename "$t" .kt)"; done ;;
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
      run schnell-android ./gradlew --console=plain $gradle_args
      set +f
      [ -z "$(echo $classes)" ] && record INFO schnell-android "nur kompiliert: keine Unit-Testklasse zu den geänderten Dateien"
    fi
  fi

  # Website: code style, types of the app and of the tests, and the unit tests without a browser (seconds, #328); Playwright
  # stays in the full run.
  web=$(echo "$files" | grep -E '^web/' | grep -vE '^web/(node_modules|dist)/')
  if [ -n "$web" ]; then
    if [ ! -d web/node_modules ]; then
      record SKIP schnell-web "web/node_modules fehlt (npm --prefix web ci); Typen und Unit-Tests nicht geprüft"
    else
      run schnell-web bash -c "cd web && npm run --silent lint && npx tsc --noEmit && npx tsc --noEmit -p tsconfig.tests.json && npm run --silent test"
    fi
  fi
  [ -z "$py$fixtures$kt$web" ] && record PASS schnell "nur Dateien ohne schnelle Prüfung geändert (Doku, Skripte); vor dem PR verify.sh"
  return 0
}

if [ $FAST = 1 ]; then
  fast_stage
else
# --- 3. Backend ------------------------------------------------------------------------------
if stage rest; then
if [ $DO_BACKEND = 1 ]; then
  run python-stil python_style
  run python-typen python_types
  run backend python3 -m unittest discover -s backend/tests
else
  record SKIP backend "Diff berührt backend/ nicht"
fi
fi  # stage rest

# --- 4. Android: code style (stage rest); unit tests, lint, build (stage android) -------------
# Code style sits in rest, not android: the android stage is CI's longest job, and ktlint/detekt would lengthen it.
if stage android || stage rest; then
ANDROID_CHECK=android; stage android || ANDROID_CHECK=kotlin-stil
if [ $DO_ANDROID = 0 ]; then
  record SKIP "$ANDROID_CHECK" "Diff berührt app/ und Gradle nicht"
elif [ -z "$SDK" ] && [ -n "${VERIFY_REQUIRE_ANDROID:-}" ]; then
  record FAIL "$ANDROID_CHECK" "kein Android-SDK, aber VERIFY_REQUIRE_ANDROID gesetzt"
elif [ -z "$SDK" ]; then
  record SKIP "$ANDROID_CHECK" "kein Android-SDK (ANDROID_HOME/local.properties); nicht verifiziert"
else
  # shellcheck disable=SC2086
  stage rest && run kotlin-stil ./gradlew --console=plain $KOTLIN_STYLE
  stage android && run android ./gradlew --console=plain testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest
fi
fi  # stage android, rest

# --- 4b. Website: types, build, and the real proxy configuration in Docker -------------------
# The e2e checks start backend/Caddyfile with compose.proxy.yaml and a stub gateway, so they also guard the app's endpoint.
if stage web; then
if [ $DO_WEB = 0 ]; then
  record SKIP web "Diff berührt web/ und die Proxy-Konfiguration nicht"
elif ! command -v npm >/dev/null 2>&1; then
  if [ -n "${VERIFY_REQUIRE_WEB:-}" ]; then record FAIL web "kein npm, aber VERIFY_REQUIRE_WEB gesetzt"; else record SKIP web "kein npm (Node.js); nicht verifiziert"; fi
else
  # The real operator file is never committed; without one, check against the placeholders (operator.example.json).
  if [ -z "${QUERVIA_OPERATOR:-}" ] && [ ! -f web/operator.json ]; then export QUERVIA_EXAMPLE_OPERATOR=1; fi
  web_build() {
    npm --prefix web ci --no-fund --no-audit && npm --prefix web run build && (cd web && npx tsc --noEmit -p tsconfig.tests.json)
  }
  run web-build web_build
  run web-stil npm --prefix web run --silent lint
  # The modules of web/src in Node, without browser or Docker (web/tests/*.test.ts, #328).
  run web-unit npm --prefix web run --silent test
  if ! docker info >/dev/null 2>&1; then
    if [ -n "${VERIFY_REQUIRE_WEB:-}" ]; then record FAIL web-e2e "kein Docker, aber VERIFY_REQUIRE_WEB gesetzt"; else record SKIP web-e2e "kein laufendes Docker; Proxy und Website nicht verifiziert"; fi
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
  if [ -z "$SDK" ]; then record FAIL "$name" "angefordert, aber kein Android-SDK"; return; fi
  if [ -z "$(pick_emulator)" ]; then
    record FAIL "$name" "angefordert, aber kein laufender Emulator (adb devices); Pixel wird bewusst nicht genutzt"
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
# VERIFY_KNOWN_FAILURES=FILE (CI, for quer20) names tests that may fail: a run in which only they failed is a WARN that names
# them, and the rules above apply to the others. NAME.judged then holds a line per test: new (failed, not listed), known
# (failed, listed) or passes (listed, green).
# A FAIL, and a WARN after a hang, leaves NAME-diagnostics: per failed test its logcat, and the screen, windows and input focus
# from before it gave way (FailureEvidence.kt; hang-guard.sh for a test it ended). CI uploads it.
device_run() {
  local name="$1" variant="$2" filter="$3"
  local results=app/build/outputs/androidTest-results/connected
  local log="$OUT/$1.log" hung="$OUT/$1.hung" judged="$OUT/$1.judged" diagnostics="$OUT/$1-diagnostics" start end rc again failed_again passed failed hanging listed="" known=""
  local cmd=("$ROOT/.claude/emulator-lock.sh")
  [ -n "$variant" ] && cmd+=("$ROOT/.claude/device-variant.sh" "$variant")
  cmd+=("$ROOT/.claude/clean-install.sh" "$ADB")
  cmd+=("$ROOT/.claude/hang-guard.sh" ./gradlew --console=plain connectedDebugAndroidTest "${GRADLE_ARGS[@]}")
  rm -f "$hung" "$judged"
  rm -rf "$results" "$diagnostics" "$ADDITIONAL_OUTPUT"
  if [ -n "${VERIFY_KNOWN_FAILURES:-}" ]; then
    [ -r "$VERIFY_KNOWN_FAILURES" ] || { record FAIL "$name" "VERIFY_KNOWN_FAILURES: $VERIFY_KNOWN_FAILURES nicht lesbar"; return; }
    if ! listed=$(known_tests "$VERIFY_KNOWN_FAILURES"); then
      record FAIL "$name" "Cannot read $VERIFY_KNOWN_FAILURES"
      return
    fi
  fi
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
  if { [ -n "${VERIFY_KNOWN_FAILURES:-}" ] || [ -s "$hung" ]; } && ! complete_results "$log" "$results"; then
    echo "Missing or inconsistent test count in $log and $results"
    rc=2
  fi
  if [ "$rc" = 1 ] && { [ -n "$listed" ] || [ -s "$hung" ]; } && ! only_tests_failed "$log" "$results" "$hung"; then
    rc=2
  fi
  if [ -n "$listed" ]; then
    both "$listed" "$passed" | sed 's/^/passes /' >> "$judged"
    if [ "$rc" = 1 ]; then
      known=$(both "$listed" "$failed")
      if [ -s "$hung" ]; then known=$(without "$known" "$(cat "$hung")"); fi
      failed=$(without "$failed" "$known")
      [ -n "$known" ] && sed 's/^/known /' <<< "$known" >> "$judged"
    fi
  fi
  if [ $rc = 0 ]; then rm -rf "$hung" "$diagnostics"; record PASS "$name" "$((end - start)) s"; return; fi
  tail -n 40 "$log" | sed 's/^/    /'
  if [ -z "$failed" ] && [ -n "$known" ]; then
    rm -f "$hung"
    record WARN "$name" "$((end - start)) s; nur bekannte Fehler ($VERIFY_KNOWN_FAILURES): $(paste -sd, - <<< "$known")"
    return
  fi
  keep_diagnostics "$diagnostics" "$results" "$failed"
  hanging=$(without "$(cat "$hung" 2>/dev/null)" "$known")
  if [ "$rc" != 1 ] || [ -z "$hanging" ] || [ "$failed" != "$hanging" ]; then
    [ -n "$listed" ] && [ -n "$failed" ] && sed 's/^/new /' <<< "$failed" >> "$judged"
    record FAIL "$name" "$((end - start)) s, Log: .claude/verify-out/$name.log"
    return
  fi
  again=$(paste -sd, - <<< "$failed")
  echo "==> $name: hing im Emulator, einmal einzeln: $again"
  rm -f "$hung"
  rm -rf "$results" "$ADDITIONAL_OUTPUT"
  if VERIFY_HUNG_FILE="$hung" VERIFY_DIAGNOSTICS="$diagnostics/again" "${cmd[@]}" "-Pandroid.testInstrumentationRunnerArguments.class=$again" \
      >"$OUT/$name-wiederholung.log" 2>&1 && [ ! -s "$hung" ] \
      && failed_again=$(failed_tests "$results") && [ -z "$failed_again" ] \
      && passed=$(passed_tests "$results") && [ "$passed" = "$failed" ]; then
    rm -f "$hung"
    record WARN "$name" "$((end - start)) s; hing ohne Ende (Muster Emulator-Grafiktreiber, #162), vom Wächter beendet, einzeln wiederholt grün: $again${known:+; dazu bekannte Fehler: $(paste -sd, - <<< "$known")}"
  else
    keep_diagnostics "$diagnostics/again" "$results" "$(failed_tests "$results")"
    [ -n "$listed" ] && sed 's/^/new /' <<< "$failed" >> "$judged"
    record FAIL "$name" "$((end - start)) s; hing und war auch einzeln rot$([ -s "$hung" ] && echo ' (hing wieder)'): $again, Log: .claude/verify-out/$name-wiederholung.log"
    tail -n 40 "$OUT/$name-wiederholung.log" | sed 's/^/    /'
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
  [ $number -le 5 ] || echo "Diagnose nur für die ersten 5 von $number Tests" | tee "$dir/README.txt"
}
# Lists of tests, one per line: those in both, and those of the first that are not in the second; sorted, no empty line.
both() { comm -12 <(sort -u <<< "$1") <(sort -u <<< "$2") | grep . || true; }
without() { comm -23 <(sort -u <<< "$1") <(sort -u <<< "$2") | grep . || true; }

# Gradle reports a guard stop as a crash. Only accept that exact failure on the test the guard ended.
only_tests_failed() {
  local hung="" lost
  if [ -e "$3" ]; then hung=$(cat "$3") || return 1; fi
  grep -q 'There were failing tests' "$1" || return 1
  if grep -Ei 'Process crashed|INSTRUMENTATION_FAILED' "$1"; then return 1; fi
  lost=$(sed -n 's/^hang-guard: \(.*\) endete ohne Ergebnis.*/\1/p' "$1") || return 1
  [ -z "$(without "$lost" "$hung")" ] || return 1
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
  announced=$(sed -n 's/^hang-guard: \([0-9]*\) Tests angekündigt$/\1/p' "$1")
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
    record FAIL "$1" "keine Testergebnisse gefunden (app/build/outputs/androidTest-results/connected)"
    return
  fi
  [ "$f" -gt 0 ] && list_failures app/build/outputs/androidTest-results/connected
  serial=$(sed -n 's/^emulator-lock: Gerät \(emulator-[0-9]*\).*/\1/p' "$OUT/$1.log" | head -n 1)
  echo "$1: $t Tests, $f fehlgeschlagen, $s übersprungen${serial:+ auf $serial}" >> "$OUT/$1.log"
  RESULTS="$RESULTS""INFO|$1|$t Tests, $f fehlgeschlagen, $s übersprungen${serial:+ auf $serial} (Berichte: app/build/reports/androidTests/connected)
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
    echo "$body" | python3 -c 'import json,sys; s=json.load(sys.stdin); r=s.get("release") or {}; assert not s.get("maintenance"), "Wartung"; assert r.get("id"), "kein aktiver Stand"; print("Stand", r["id"], "Fahrplan", (r.get("timetable") or {}).get("firstDay"), "bis", (r.get("timetable") or {}).get("lastDay"), "Echtzeit", s.get("realtime"))'
  }
  run server-status status_check
  # Most flow tests answer from a fixed planning boundary and never reach the server. With a flow
  # selection, also run the tests that do, so --server really talks to the hosted service.
  [ -n "$SELECTED" ] && EXTRA_FLOWS="regional eigene-dienste"
  # One run against the hosted service at a time: the gateway's rate limit is shared by all emulators.
  QUERVIA_GATEWAY_LOCK=1 connected server-device "-PquerviaEndpoint=$ENDPOINT" \
    -Pandroid.testInstrumentationRunnerArguments.realBackend=true \
    -Pandroid.testInstrumentationRunnerArguments.worldTiles=true
fi

# --- Summary -------------------------------------------------------------------------------
echo
echo "=== verify.sh Ergebnis ($(git rev-parse --short HEAD 2>/dev/null)$( { ! git diff --quiet HEAD 2>/dev/null || [ -n "$(git ls-files --others --exclude-standard 2>/dev/null)" ]; } && echo ', mit lokalen Änderungen')) ==="
printf '%s' "$RESULTS" | while IFS='|' read -r state name detail; do
  [ -n "$state" ] && printf '%-5s %-24s %s\n' "$state" "$name" "$detail"
done
[ -n "$STAGES" ] && echo "Nur die Stufen: $STAGES (die übrigen prüfen andere Läufe)"
[ -n "$SELECTED" ] && echo "Flows:$SELECTED${EXTRA_FLOWS:+ (dazu für den Server: $EXTRA_FLOWS)}"
exit $FAILED
