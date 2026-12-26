---
name: verify
description: Verifies a change to Quervia with evidence, using verify.sh, the Android emulators on a device-test machine and read-only checks against the hosted service, and writes up the proof. Use before every PR that touches UI, a flow, the gateway or data.
---

# Verify a change to Quervia

Goal: the maintainer reviews evidence instead of diffs.

## 1. Find the affected flows

- `git diff --name-only $(git merge-base origin/main HEAD)`.
- In `docs/feature-map.md` the flows whose triggers or tests the diff touches (`.claude/verify.sh --list-flows` shows the test classes per flow), and in `.claude/reliability.md` every entry whose trigger matches.
- A backend-only change without effect on the app skips step 3, but not step 4 when the server is affected.

## 2. verify.sh

- `.claude/verify-fast.sh` while iterating and for commits; `.claude/verify.sh` without FAIL before the PR is opened, marked ready or merged.
- Plan around the durations (measured December 2026): `verify.sh` about 6 min in a cloud session with the Android SDK; `--device` 25–45 min per variant; CI runs the checks as four parallel jobs (`verify (android|lint|web|rest)`, `--stage`) and stops each after 30 min, each device job after 75 min. Set a reminder for the wait instead of polling.
- Cloud sessions run Android unit tests, lint and build where the environment has the Android SDK; without it `android` is SKIP and has to run on a device-test machine, otherwise it is not verified. Never device tests in the cloud (no KVM).
- WARN on `checks-unchanged`: the diff changes checks or weakens tests. Explain every message in the PR.
- One run per checkout (`.claude/verify-out/verify-run.lock`); a second one waits. Exit 75 means "nothing checked": repeat once the other run is done.
- CI log of a job from an earlier attempt: `gh run view <run> --attempt <n> --job <job> --log`. Without `--attempt`, `gh` prints the log of the latest attempt even for an older job ID, so a re-run failure looks green.

## 3. Emulator on a device-test machine

Device tests run on a maintainer's machine with Android emulators. Which machines these are and how to reach them is in the project's notes, not in this repository. Never on a real phone: the tests delete the saved destinations.

From the cloud: push the branch, start a Remote Control session on the device-test machine and work there in a worktree of your own (`git worktree add /tmp/quervia-verify-<branch> origin/<branch>`), never in the maintainer's working copy.

On a shared device machine, from any session: no `./gradlew --stop`. It also ends the daemons of other checkouts, and with them a running device test.

1. `.claude/emulator-pool.sh status` shows the emulators (`emulator-5554`, `emulator-5556`), who holds them and the load; `start` starts missing ones without a window and says when one has no network. Never end an emulator with `adb emu kill`.
2. Everything on an emulator runs under `.claude/emulator-lock.sh <command>`: it takes a free emulator and sets `ANDROID_SERIAL`; address the device only as `"$ANDROID_SERIAL"`, never fixed. Sequences as a script: `.claude/emulator-lock.sh bash steps.sh` with `adb -s "$ANDROID_SERIAL" …`. `verify.sh` takes the lock itself, never wrap it. Exit 69: no usable emulator (none runs, or a system dialog on it stays); a command that starts one itself sets `QUERVIA_LOCK_START=1`. Replace a copy of a script only through a new file and `mv` while someone holds the lock.
3. Start device tests only below a 1-minute load of 8 (10 on a machine with 12 or more cores); otherwise random tests fail on timeouts.
4. `.claude/verify.sh --device <flow>…` with the flows from step 1; for shared code (`PlannerViewModel`, `MainActivity`, `PlannerScreen`, `NavigationScreen`, `PlanningService`, Gradle dependencies) the whole suite without naming flows.
5. Use every affected flow once yourself, in a script under the lock: `./gradlew installDebug`, `adb -s "$ANDROID_SERIAL" shell am start -n de.quervia.app.dev/de.quervia.app.MainActivity`, tap through, see the expected result from the feature map. For visible changes take photos (`adb -s "$ANDROID_SERIAL" exec-out screencap -p > /tmp/<name>.png`), light and dark (`shell cmd uimode night yes|no`).
   Captures from an instrumentation test with a Compose test rule: the test clock stands still during `Thread.sleep`, so a `delay` in a `LaunchedEffect` never ends and the picture shows a state the app does not stay in. Advance the clock before `takeScreenshot()`:

   ```kotlin
   repeat(16) {
       compose.mainClock.advanceTimeBy(500)
       compose.waitForIdle()
       Thread.sleep(500) // tiles and the MapLibre camera, which the test clock does not drive
   }
   ```
6. Location only simulated (`adb -s "$ANDROID_SERIAL" emu geo fix <lon> <lat>`, e.g. Neumarkt Köln `6.9472 50.9356`). Never photograph or pass on a real location.
7. Finally `.claude/emulator-pool.sh stop`: ends only emulators nobody holds and frees the memory.

## Temporary files

- Copies for a comparison or an isolated test run (`git archive`): Python's `tempfile.TemporaryDirectory`, which removes what it created when the block ends.
- Known output files: `rm` with each path written out, without `-f` or `-r`, in a shell call of its own, so that a rejection takes no other work with it.
- Build outputs: `./gradlew clean`. Leave `.claude/verify-out/verify-run.lock` and `~/.local/state/quervia/locks` alone: the files stay when no lock is held, and a lock ends with its process.
- A cleanup still rejected: leave the files and name them in the report.

## 4. Against the hosted service (read-only)

For changes to the gateway, search, routing, transit, map style or data releases, and before releases.

- `.claude/verify.sh --server [<flow>…]` checks `/status` and runs the device tests against the real server and world tiles; with a selection of flows, `regional` and `own-services` always run too (most interaction tests answer from a fixed planning bound). Endpoint via `QUERVIA_ENDPOINT`.
- Never two runs against the server at once (rate limit); `--server` takes a lock of its own for that.
- `labelledMapSearchAndRouteUseOnlyTheOwnEndpoint` is expected to be skipped here (local endpoint only).
- What is allowed on the server without asking, and in which command form: `docs/agents/server.md`.

## Rebuilds without a change in behaviour

Switching or updating the router or search service, a new data release from the same sources, reworking `PlanningService` or `server.py`: green tests are not enough.

- Run old and new with the same requests (fixed public places as in `backend/quality_samples.py` plus random pairs in the area), never real user data.
- Compare the intermediate steps (request to the upstream, its answer, gateway answer, what the app shows); the first step that differs shows the fault.
- Group differences by step and kind, normalise what does not matter (timestamps, ids, rounding within metres), list approved differences in the PR.

## 5. Evidence in the PR description

For new features and visible changes: link the issue, then:

- **Change:** what changes for users.
- **Verification:** per level (JVM, emulator, server, by hand) what ran, with numbers (`x of y green, z skipped`, reason), commit, emulator image, Android version, date.
- **Limits:** what was not checked and why.

Do not commit photos: put them in the project folder (`/mnt/project-files/<topic>/`) and attach them for the maintainer; without a project folder keep them local and name the files in the final report. Into `docs/evidence/` only measurements that operations or decisions rest on (memory, load, cost), linked from `docs/hosting.md`.

## 6. Final report

Always with these three parts:

1. **Verified:** flows with result, `verify.sh` summary (stage, commit), photos.
2. **Not verified:** every SKIP line and every flow without a run, with the reason.
3. **Reliability:** which entries of `.claude/reliability.md` applied and how they were checked.

