# Verification loops

Two scheduled runs only propose; the maintainer decides. Neither fixes code or tests. Use `gh api` (REST); the board needs GraphQL, which cloud sessions lack; new issues land there by themselves.

## Test audit (monthly, 1st)

Look only at the tests: `app/src/test`, `app/src/androidTest`, `backend/tests`, `web/tests`.

1. **Weak assertions**: placeholders (`assertTrue(true)`, `toBeDefined()`, `toBeTruthy()` as the only check), `assertNotNull`/`assertExists()` where a value or `assertIsDisplayed()` is meant, tests without an assertion (a throwing `waitUntil` counts, but name it), "status 200" without checking content.
2. **Skipped tests**: `@Ignore`, `assumeTrue`/`assumeFalse`, `@unittest.skip`, `skipTest`, `test.skip`, `test.fixme`, `.only`. The `realBackend`/`worldTiles` guards are intended; list only new ones.
3. **Waiting on real time**: `Thread.sleep`, `SystemClock.sleep`, `time.sleep`, `waitForTimeout` outside polling loops.
4. **Tests mirroring the implementation**: mocks of the code under test, call-count checks. Fakes at the boundary (planning service, location source, Docker, `chown`) are fine.
5. **Critical flows without a test** that checks the expected result in `docs/feature-map.md`.
6. **Loosened since the last audit**: `git log -p --since=<last audit>` on the test dirs; commits removing more assertion lines than they add or swapping a concrete check for a weaker one, and whether they explain why.
7. **Speed**: time `python3 backend/tests/parallel.py` (it prints the seconds of each module); name tests that wait instead of compute.

Report: one issue `Test-Audit <Monat Jahr>`, label `needs-triage`, with a table (finding, file:line, judgement, proposal), counts checked, what was clean, and what changed since the previous audit issue. Fix nothing.

## Memory loop (weekly, Monday)

Collect the last 7 days:

- The maintainer's review comments and change requests: `repos/quervia/quervia/pulls?state=all&sort=updated&direction=desc`, then `pulls/<n>/reviews`, `pulls/<n>/comments`, `issues/<n>/comments` from the maintainer's login. Agents may post under that login, so many such comments are not the maintainer's own; real corrections are mostly in issues and in the project memory.
- Reverts and fix commits: `git log --since='7 days ago' --oneline -i --grep='revert' --grep='fix'` on `main`.
- Bugs found after a merge: issues opened in the week (`issues?since=…`, also closed), reopened issues.
- Failed CI runs: `actions/runs?status=failure&created=>=<date>`. Failed in CI but passed `verify.sh` locally = a gap in the local checks.
- Open and recently closed issues labelled `agent-harness`: problems agents hit with their environment or rules.
- Corrections in the project memory, where the session has it.

A pattern becomes a proposal only if it happened at least twice and is recognisable from a diff. Each names its origin (issues, PRs, commits) and its place: `AGENTS.md` (how agents work), `REVIEW.md` (what a review looks for), `.claude/reliability.md` (a check with a trigger in the diff), or a new test. Also propose removing rules that no longer apply (code gone, problem fixed for good).

Report: PR on `claude/regeln-<yyyy>-kw<nn>`, body lists each proposal with origin and the line "Nicht automatisch mergen: Die Maintainer entscheiden über Regeln." Agents never merge it, even when green. Nothing reached the bar: no PR, list the single occurrences in the run's summary.
