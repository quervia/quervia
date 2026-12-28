# Quervia

Android app (`de.quervia.app`, debug `.dev`), self-hosted backend, website quervia.de. Public repo (AGPL-3.0): everything is world-readable.

## Read when it applies

- Tickets: GitHub Issues in `quervia/quervia`, `docs/agents/issue-tracker.md`; labels `docs/agents/triage-labels.md`; terms `docs/agents/domain.md`. Board github.com/orgs/quervia/projects/1: `.claude/board.sh set <n> doing|human|review|todo` when you start, when it waits on a human, when its PR waits for review, when you hand it back; never to Done (closes it).
- Server `root@api.quervia.de`: agents may deploy, build/check/activate/roll back data releases, measure, clean up own test files, restart services without asking. Only the command forms in `docs/agents/server.md`, which also lists what needs the maintainer.
- Verifying: `.claude/verify.sh --help`, skill `verify`, flows in `docs/feature-map.md`.
- Harness problems (a command the classifier blocks, a missing tool, a hung emulator, expired access, a rule that does not fit the situation): file an issue labelled `agent-harness` with the exact command and what happened, then carry on; the weekly memory loop reads them.

## Public repository

- English in the repo (code, comments, commits, issues, PRs, new docs; rewrite German docs into English when you touch a section). App and website UI and chat with the maintainer stay German.
- No private data in repo, issues, PRs or commits: no addresses, no routes/places from own trips, no tester feedback, no secrets. Real imprint data (`web/operator.json`, ignored) stays outside.
- Commit only with the maintainer's GitHub noreply identity (as configured in the checkout) or as a bot, never a private email.
- CI only on GitHub-hosted runners, never self-hosted (fork PRs).

## Code style

Formatters decide layout; `verify.sh` and CI run ktlint, detekt, Biome (`web/`), ruff, mypy strict for modules in `mypy.ini` (new code there fully annotated), shellcheck (warnings) and actionlint. Format before commit: `./gradlew :app:ktlintFormat`, `npm --prefix web run format`, `ruff check --fix . && ruff format .` (ruff, mypy, shellcheck, actionlint in `.claude/verify-out/python-tools/bin/`, run from repo root).

- Never add to `config/detekt-baseline.xml`; when you change code listed there, fix the finding and drop its line.
- Suppress a wrong rule only in place, with the reason: `@Suppress("Rule") // why`, `# noqa: RULE` with comment above, `// biome-ignore lint/group/rule: why`.
- Comments only for a reason, outside constraint or trap; no restating code, no history, no ticket numbers (those go in commits/PRs).

## Verification

- Iterate and commit with `.claude/verify-fast.sh`. Before a PR is opened, marked ready or merged, `.claude/verify.sh` ends without FAIL; CI runs the same script on every push, so a full run per commit only repeats it.
- UI/flow changes also `.claude/verify.sh --device <flow>` on an emulator per the `verify` skill. Emulators only, never a real phone; anything on one runs under `.claude/emulator-lock.sh <command>`, addressed only as `"$ANDROID_SERIAL"`; `verify.sh` locks itself, never wrap it.
- A SKIP is not a pass. The final report says what was verified, what not, why. A check still failing after 3 fixes: stop and report.
- Never skip, `@Ignore`, `assumeTrue` away, sleep around, retry until green, or loosen/remove an assertion; find the cause or report it (a really wrong test: say why in PR and report). Only exception (maintainer, 14 Dec 2026): `verify.sh` runs a device test that `.claude/hang-guard.sh` had to end once more on its own; green then is a WARN naming it, never a PASS.
- Tests check behaviour (what the user sees, what is stored, what reaches the server). No hard-coded expected values, special cases for test inputs, or fakes where the behaviour is checked. In doubt, ask.
- Before a PR, go through each `.claude/reliability.md` entry whose trigger matches the diff.
- Before merging a PR that changes code (anything besides Markdown): `/simplify` unless the PR is small, then always `/code-review` (reads `REVIEW.md`) in a fresh subagent/session given only PR or branch and `REVIEW.md`. Fix findings or say why not; one `Review: …` line per review in the PR.
- Small is at most 50 changed lines outside tests and at most 250 in all: added plus deleted lines of `git diff --numstat origin/main...HEAD`, counted once, before the code review. Tests are `app/src/test/`, `app/src/androidTest/`, `backend/tests/` and the `.ts` files in `web/tests/`. Markdown, `fixtures/`, `app/src/test/resources/`, `web/package-lock.json`, `config/detekt-baseline.xml` and `.github/ci/device-times.txt` do not count. Instead of the `/simplify` line the PR says `Review: no /simplify, small PR (<n> lines outside tests, <m> in all)`.
- Every bug that slipped through becomes a test, a `REVIEW.md` rule or a `reliability.md` entry.

## Who merges

Agents merge their own PRs once reviewed as above, `verify.sh` and CI green, no conflicts. The maintainer merges, never an agent, PRs that change checks or rules: `.claude/verify.sh`, `.claude/verify-fast.sh`, `.claude/hooks/`, `.claude/settings.json`, `REVIEW.md`, `.claude/reliability.md`, rules in `AGENTS.md`, CI workflows, linter configs (`.editorconfig`, `config/detekt*`, `ruff.toml`, `mypy.ini`, `web/biome.jsonc`). Exception: a PR that touches only `config/detekt-baseline.xml` of these, only deletes lines there and adds no `@Suppress` is merged by agents like any other. Never weaken a check in the change that has to pass it. The weekly memory loop and monthly test audit (`docs/agents/verification-loops.md`) only propose.
