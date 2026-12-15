---
version: 1
slug: "app-src-main-java-de-quervia-app-mainactivity-kt"
primary_target: "app/src/main/java/de/quervia/app/MainActivity.kt"
related_targets:
  - "app/src/main/java/de/quervia/app/planner/PlannerScreen.kt"
  - "app/src/main/java/de/quervia/app/planner/PlannerLayouts.kt"
  - "app/src/main/java/de/quervia/app/planner/MapFrame.kt"
  - "app/src/main/java/de/quervia/app/planner/SavedViews.kt"
  - "app/src/main/java/de/quervia/app/planner/RoutePanel.kt"
  - "app/src/main/java/de/quervia/app/planner/TransitHeader.kt"
  - "app/src/main/java/de/quervia/app/planner/SearchField.kt"
  - "app/src/main/java/de/quervia/app/planner/ConnectionList.kt"
  - "app/src/main/java/de/quervia/app/planner/SearchViews.kt"
  - "app/src/main/java/de/quervia/app/place/PlaceSheet.kt"
  - "app/src/main/java/de/quervia/app/place/PlaceStatus.kt"
  - "app/src/main/java/de/quervia/app/guidance/NavigationScreen.kt"
  - "app/src/main/java/de/quervia/app/guidance/StepHead.kt"
  - "app/src/main/java/de/quervia/app/guidance/FootBar.kt"
  - "app/src/main/java/de/quervia/app/guidance/GuidanceLayout.kt"
  - "app/src/main/java/de/quervia/app/guidance/ReplanPanel.kt"
  - "app/src/main/java/de/quervia/app/planner/Dialogs.kt"
  - "app/src/main/java/de/quervia/app/ui/Controls.kt"
  - "app/src/main/java/de/quervia/app/ui/ModeSwitch.kt"
---

## Scope

Planning on the phone (Android, Compose): start map, search, results for bike, transit and car, the chosen trip. Mode: Operate. Light and dark, font scale up to 1.3. Guidance (bike and transit), landscape (from 600 dp: 360 dp column left, map right; Niels, 2026-12-02), website and Android Auto were built in the same world through the tickets of Epic #205.

## Audience and task

Someone on the pavement or at the bike, one hand, deciding in seconds: when does what leave, how long does each mode take. Primary action: pick a connection, tap "Begleiten".

Content and constraints: real line colours where the timetable data carries them (MOTIS `routeColor`), one colour per mode otherwise. "Rad + Öffis" is a row inside the transit list and may load later than the rest; the list must not jump. Durations in the mode switch come from one request per mode; they may appear one after another. No new features promised: lines at a stop on tap are out of scope.

## Chosen direction

"Liniennetzplan, erst wenn du fährst" (Niels, 2026-12-01): no network lines on the idle map, stops in walking reach instead; the route screen with line band, interchange capsule and header in line colour stays. Structure: list leads, comparison at the thumb, three fields (Niels, 2026-12-01). Memorable moment: the connection looks the same on the map and in the list.

## Decisions after the contract

All by Niels unless marked.

- Start: "Suche oben, Ziele am Daumen" (2026-12-01, decision card).
- Search hits and favourites go straight into planning; the place view opens only by a tap on the map: "Ich finde das mit dem Treffer gut so wie in deinem Vorschlag. Direkt zur Navigation bei Suche und Favoriten. Und erst Ort wenn man ihn auf der Karte anklickt" (2026-12-01). The proposal he accepted carried the row "Geöffnet · Ort ansehen" under the planning app bar as the way to the place view; in the landscape column the same content sits in the app bar ("von … · Zustand", "i").
- Guidance sketches approved; on the bike the map turns into the travel direction and an arrow replaces the dot (2026-12-01).
- Landscape, from 600 dp: 360 dp column left, map right (2026-12-02, decision card).
- Landscape planning shows two whole connections and the cut third one; the time row stays visible above the list (2026-12-03, decision card). This replaces "at least three" from FIRST VIEWPORT for the landscape column.
- Trip header in the landscape column: direction at most two lines with ellipsis, three in portrait (2026-12-02, decision card).
- A place opened by a map tap after a search leaves the search field empty ("Wohin?"); the name stands once in the sheet; Back restores the search (2026-12-03, decision card).
- Design thread, not Niels: border role `control`, place symbols one zoom step later on the idle map and only from zoom 18 in guidance, a cancelled ride struck and at 45 % in row, band and map.

## Finish review

- 2026-12-02, main 8fb62e4: `fix`, eight material fixes (#281 to #285, with #280 and #298).
- 2026-12-03, main 7a50a1b: `fix`; five resolved, three partial, two regressions from the fix batch (#300, #301).
- 2026-12-03, main d0e74d4: `ship`, covering the scored fixes. Records are the comments on Epic #205; captures in the project folder under `design/abschluss2/` and `design/abschluss3b/`.

## Unresolved

- Not judged in any pass: motion, system Back, TalkBack.
- Niels has approved the built screens by photo but has not explicitly confirmed: ink location dot instead of red, Barlow, dropping the green accent.
- Stop H next to yellow lines.
- Reviewer notes without a ticket: map labels in Noto Sans; the dark banner barely separates from the dark surface; "von Mein Standort · Geöffnet" can be read as if the origin were open; at font scale 1.3 the landscape app bar shortens to "von Mein S…".

## Direction contract

THESIS: Colour belongs only to what runs. Until a trip is chosen the map is silent: location and the stops in walking reach. The chosen route brings its line colours, as the same band on the map and in the list. Refused: the floating white pill over a pastel POI map with one accent, mode tabs on top, the answer hidden in a peeking sheet.

OWN-WORLD: Network diagram. Values as built (2026-12-02, `Theme.kt`, canonical in DESIGN.md): map grey `ground` #EFEFEB, white surfaces, ink #111418; dark #101316 / #20252B / #F1F2F3, layers by tonal step and hairline, no shadows. Border roles `line` #E0E1DD, `edge` #C3C6C1, `control` #81868D (the edge of anything tappable). States: `live` #0A6B35, `warn` #B42318, `transfer` #8A4B00; `banner` for the guidance head without a line colour (dark #2C323A). No brand accent: colour is line colour plus the yellow/green stop H (#F7D117, #0A7A3B). Barlow through the Material type roles, Barlow Semi Condensed in line badges, tabular figures. Line band of pills sized by duration, dotted walks, white ringed stops, interchange capsule, ink location dot.

STORY: The rider sees when what leaves and how long each mode takes, picks one connection, taps "Begleiten".

FIRST VIEWPORT: After the destination is chosen, transit: small top app bar (back, destination, "von Mein Standort", swap); map strip of about 160dp with the first connection as bands; one row with "Ab jetzt", "Nur Nahverkehr" and "Früher"; at least three connection rows without scrolling (times bold, duration right, line band, punctuality); at the bottom the mode switch with three fields, Öffis, Rad, Auto, each with its duration. Bike: the map takes the height, a panel with the duration at display size, distance, arrival and the primary action "Begleiten". Tapping a connection opens the trip: map, sheet headed in the first line's colour, vertical band, "Begleiten". Start: full map, search bar on top, stop H, five-minute ring.

FORM: World: candidate 1 of 7 (Liniennetzplan) with the idle map of candidate 3 (Umgebungsplan), crossed by the user. Structure: the user's cross of two dealt structures (list leads, comparison first). seed:be8e26bbedd4de64

FINISH: unreviewed and undocumented is unfinished; this build ends with the finish review, the verdict, DESIGN.md, and every shipping raster carrying its provenance
