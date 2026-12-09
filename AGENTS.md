# Quervia

Android app (`de.quervia.app`, debug `de.quervia.app.dev`) with a self-hosted backend and the website quervia.de.

## Docs to read when they apply

- Tickets: GitHub Issues in `quervia/quervia`, see `docs/agents/issue-tracker.md` (also the board on github.com/orgs/quervia/projects/1: move an issue with `.claude/board.sh set <n> arbeit|mensch|review|offen` when you start, when it waits on a human, when its PR waits for review and when you hand it back; never to Done yourself, that closes it). Triage labels: `docs/agents/triage-labels.md`. Domain terms and decisions: `docs/agents/domain.md`.
- Production server `root@api.quervia.de`: agents may deploy, build/check/activate/roll back data releases, measure, clean up their own test files and restart services without asking. Use only the command forms in `docs/agents/server.md`; it also lists what still needs Niels.
- Checking a change: `.claude/verify.sh --help`, the `verify` skill (`.claude/skills/verify/SKILL.md`) and the flows in `docs/feature-map.md`.

## Public repository

This repository is public (AGPL-3.0); anyone can read every file, commit, issue and PR.

- Write in English in the repository: code, comments, commits, issues, PRs and new docs. Docs still in German are being translated; when you rewrite a section of one, write it in English. The app and website UI stay German; so does the chat with Niels.
- Never put private data into the repository, an issue, a PR or a commit: no home or postal address, no routes or places from someone's own trips, no tester feedback, no secrets. The real imprint data (`web/operator.json`, ignored) stays outside the repository.
- Commit only as `Niels <15807499+SpLinD@users.noreply.github.com>` or a bot; never a private email address.
- CI runs only on GitHub-hosted runners. Never a self-hosted runner: pull requests from forks would run on it.

## Code style

Formatters decide the layout; `verify.sh` and CI run the linters: ktlint and detekt (Kotlin), Biome (`web/`), ruff (Python), mypy strict for the gateway modules in `mypy.ini` (new code there fully annotated). Before a commit format what you changed: `./gradlew :app:ktlintFormat`, `npm --prefix web run format`, `ruff check --fix . && ruff format .` (ruff and mypy live in `.claude/verify-out/python-tools/bin/`, run from the repo root).

- Never add a finding to `config/detekt-baseline.xml`. When you change code listed there, fix the finding and drop its line.
- Suppress a wrong rule only at that place, with the reason: `@Suppress("Rule") // why`, `# noqa: RULE` with a comment above, `// biome-ignore lint/group/rule: why`.
- Comments only for what the code cannot show: a reason, an outside constraint, a trap. No restating the code, no history ("before …", "since …"), no ticket numbers (they go in commits and PRs).

## Verification

Prove work before calling it done.

- Iterate with `.claude/verify-fast.sh` (changed files only); it never replaces the full run. Before every commit `.claude/verify.sh` must end without FAIL; CI runs the same script.
- UI or flow changes: also `.claude/verify.sh --device <flow>` on an emulator, following the `verify` skill. Emulators only: never on a real phone. Anything on an emulator runs under `.claude/emulator-lock.sh <command>` and addresses the device only as `"$ANDROID_SERIAL"`; `verify.sh` takes the lock itself, never wrap it.
- A SKIP is not a pass. Every final report says what was verified, what was not, and why.
- A check still failing after 3 fix attempts: stop and report.
- Never skip, `@Ignore`, `assumeTrue` away, sleep around or retry a flaky test until green; find the cause or report it. Never loosen or remove an assertion to get green; if a test is really wrong, say why in the PR and the report.
- Tests check behaviour (what the user sees, what is stored, what reaches the server), not just "it loads".
- Solve the problem, not the check: no hard-coded expected values, no special cases for test inputs, no fake or stand-in exactly where the behaviour is checked. When in doubt, stop and ask.
- Before a PR, go through every entry of `.claude/reliability.md` whose trigger matches the diff.
- Before merging, `/simplify`, then `/code-review` (reads `REVIEW.md`) in a fresh subagent or session that gets only the PR or branch and `REVIEW.md`, never your reasoning. Fix the findings or say why not; one line per review in the PR (`Review: …`). Green checks are not a review.
- Every bug that slipped through becomes a test, a `REVIEW.md` rule or a `.claude/reliability.md` entry.

## Who merges

Agents merge their own PRs once they are reviewed as above, `verify.sh` and CI are green and there are no conflicts. Niels merges, never an agent, PRs that change checks or rules: `.claude/verify.sh`, `.claude/verify-fast.sh`, `.claude/hooks/`, `.claude/settings.json`, `REVIEW.md`, `.claude/reliability.md`, the rules in `AGENTS.md`, CI workflows and linter configs (`.editorconfig`, `config/detekt*`, `ruff.toml`, `mypy.ini`, `web/biome.jsonc`). Never weaken a check in the same change that has to pass it; `verify.sh` warns when a diff does. The weekly memory loop and the monthly test audit (`docs/agents/verification-loops.md`) only propose.
