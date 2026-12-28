# Review rules

What a review in Quervia looks for. Reviews always read this file from `main`, never from the branch under review. Rate findings as **Important** (a bug the change introduces or makes worse), **Nit** (small) or **Pre-existing** (was there before).

## Privacy

- The app talks only to the configured endpoint of our own: no third-party map, search, routing, font or analytics services, not as a fallback either, nor through a new dependency.
- No search texts, results, coordinates or favourites in logs (`Log.*`, `println`, exceptions carrying user data), in app and gateway.
- Search texts in the POST body, not in the URL. Round coordinates before the gateway passes them on.
- Gateway: no request logs, no tracebacks to the outside, Docker logging off; runtime services in the internal network without a route to the outside (exception: the fetch services).
- New locally stored data: app-private, not in backups (`allowBackup=false`, `data_extraction_rules.xml`).

## Location

- Ask for permission only after a user action, never at app start.
- Location only in the foreground, in the background only during a started navigation.
- Only Android's `LocationManager`, no Play services.
- The location leaves the device only as the start of a plan.

## State and concurrency

- Every new asynchronous request (search, mode, time choice, location, route) discards late answers of the previous one; a test shows it.
- State lives in the ViewModel and survives an activity recreation (rotation); the camera position stays.
- What is chosen or typed in an open dialog is held by `rememberSaveable`, not `remember`: switching light/dark also recreates the activity.
- Errors name the cause and the next step; inputs stay; a general server or network error is never presented as missing coverage; never a stale result as a new one.
- A notice, refusal or wish kept beside the answers it belongs to (a mode the server refused, the mode a link asked for) ends with them: after a change of mode, a new or swapped start or destination, closing, a newer answer or its failure. Only filling in a point that was missing keeps it. Tests show each case that applies.

## Guidance

- A change to where guidance places the user or to when it speaks, moves on or ends (`Navigator`, `RoutePlace`, the announcers, `TransitGuide`, `GettingOff`) is compared with `main` on the same simulated rides (`RandomRide`, `RideArrivalTest`, `WalkArrivalTest`, `LiveGuidanceTest`), not only on the case it fixes: every mode it touches, with good positions, single stray ones, a steady drift and none for a while, and in transit also with live data that grows old or flickers. The PR gives the turns, arrivals and calls to get off that are lost, early or repeated on both sides. A missing comparison is an **Important** finding: the faults are in ordinary rides beside the fixed case, and green tests do not show them.

## Time

- All times in Europe/Berlin; mind the clock change (missing and doubled times) and midnight.
- Logic gets the clock injected; no `System.currentTimeMillis()` or `LocalDateTime.now()` directly in testable logic.
- An age or a waiting time (how old live data is, when to ask or search again) goes by a clock that only moves forward and counts sleep (`SystemClock.elapsedRealtime()`, `Clock.elapsed()` in `web/src/clock.ts`), or takes a device clock set back as "time is up". On the wall clock alone, setting it back keeps old data current or blocks the next try.

## Compose and interaction

- Every tappable element has a readable label; selection and expanded states are announced.
- At double system font size every step stays reachable.
- A number and its unit (`Min.`, `m`, `km`, `Umstiege`) are joined by `NBSP` or `unbroken()`, never a plain space; facts joined by „·“ go through `SEP` and `JoinedText`, not `joinToString(" · ")` in a text that can wrap. At large fonts a plain space splits „11 Min.“ and leaves a line starting or ending with „·“.
- New UI texts in German, in the same wording as the existing app.

## Backend and operation

- Validate inputs at the gateway; faulty upstream answers become clear errors, no invented data.
- Type annotations evaluated at import (aliases, class attributes, signatures) also run under Python 3.11 (the target of the host scripts; `array.array`, for example, is subscriptable only from 3.12, so quote it). mypy does not find this.
- Pass on live data (delay, cancellation) only when MOTIS has it from the fresh real-time feed; never guess.
- `data_release.py` and `backend/pipeline/`: activate only validated releases; a failure after the switch leads back; check downloads against checksums.
- No fixed calendar day and no feed-specific ID (stop or trip ID from gtfs.de or DELFI) as a constant in code, tools or fixture generators: the timetable starts anew every day, and the feeds assign new IDs. Pick days relative to the run; when a reference to feed data no longer holds, validation fails instead of only writing a manifest line.
- New sources or components: add the licence to the README.
- Scripts and CI steps (`.claude/*.sh`, `.github/workflows/`, host and test scripts) fail closed: a failed command inside a pipe or substitution fails the step (`set -o pipefail`, exit status checked, `grep -q` fed by `<<<` rather than a pipe), and an empty input (no changed files, no stages, no modules, no cache entries, no services) is an error or runs everything, never a green "nothing to do" unless the script says why empty is valid. A change to such a script shows with a deliberately failing or empty input that it ends red. A step that deletes (cache prune, `rm`, `docker compose rm`) names in the PR what it would delete on a quiet day.

## Quality of the solution

- Does the change solve the problem or only make the check pass? Warning signs: hard-coded expected values, special cases for test data or fixed test coordinates, a stand-in (fake, `testLocation`, stub gateway) exactly where the behaviour is checked, copied answers instead of real calls, longer timeouts instead of the cause. Green checks do not replace looking at the solution.

## Readability

- Comments only where the code does not show the how or why (a reason, an outside constraint, a trap). Comments that retell the code, history ("before …", "since …") or ticket references (`#123`) in code are a **Nit**.
- New code stays within the limits of detekt, Biome and ruff; nothing new goes into `config/detekt-baseline.xml`.

## Tests and evidence

- New logic has tests that check behaviour (what is shown, stored or sent to the server), not the implementation (which method how often). Only the outer boundary is replaced (planning boundary, location source, Docker), never the logic under test. UI flows have an interaction test with real touch events.
- New test classes are assigned to a flow in `.claude/verify.sh`.
- Device tests wait for the end state and check that it holds before they measure (pixel, colour, camera, bounds, request sent), never the first moment a condition is true: a camera still for a moment can be mid-flight, a plain pixel can be before the ripple reaches it, the last request can be the one before the debounced one. The first wait after a step waits for something only that step produces (new label, one more request) and that appears no earlier than the state the next assertions read; a condition that already held before the step returns at once, and the next assertion reads the old screen.
- Device tests that count lines or compare heights and widths of text hold at every font scale CI runs (1.0, 1.3, 2.0, upright and across): they compare against what the same screen measures (a row's own height, the line the text really takes, nothing clipped, inside the window) or branch on the running font scale with the case for each scale named. A count or height worked out at 1.0 ("two lines", "as high as one row") is an **Important** finding: larger type wraps by design (`DESIGN.md`), and a pull request runs none of those variants (`quer13` and `hoch20` run on main, `quer20` nightly).
- Device tests that look at something in the column beside the map (a leg, note, fact, button) scroll to it where the column is low, across above font scale 1.3 (`scrolledToWhere(scenario.lowColumn())`, or `inView` where it must stand clear of the fade), and require it in view without scrolling everywhere else. Content that just fits at `quer20` is pushed out of view by one more line above it, and only the nightly run shows it.
- Device tests check visible things with `assertIsDisplayed`, not just nodes in the tree (`assertExists`, `fetchSemanticsNodes`): a sheet pushed below the screen keeps all its nodes.
- No new `@Ignore`, `assumeTrue`, `Thread.sleep` or retries to get a test green.
- Test changes are **Important** unless the PR justifies them: removed or loosened assertions (value → `assertNotNull`, `assertIsDisplayed` → `assertExists`, `assertEquals` → `contains`), skipped tests (`@Ignore`, `assumeTrue`, `skipTest`, `test.skip`, `test.fixme`, `.only`), placeholders (`assertTrue(true)`, `toBeDefined()`, `toBeTruthy()`).
- Every claim in the evidence (PR description or `docs/evidence/*.md`) is backed by a test, picture or measurement; pictures never show a real location. README and evidence match the code.
- A PR that changes views, texts or layouts under `app/src/main` names in its description the `quer13` and `hoch20` device runs on its branch and their result (local `verify.sh --device --variant …` or `gh workflow run android-device.yml --ref <branch>`, which runs these two by default). "Not run locally" or "runs in CI" is an **Important** finding: CI runs those variants by itself only on main, after the merge.
- Test scripts that occupy Docker containers, networks or host ports run in parallel with other checkouts on the same Docker (several checkouts on one machine): names and ports unique per run (Compose project with `$$`, host port `0`), and only the own run is cleaned up, independent of the current directory.
