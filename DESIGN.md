---
name: Quervia
description: A transit network map that only takes on colour once something runs
colors:
  accent: "#111418"
  on-accent: "#ffffff"
  banner: "#111418"
  ground: "#efefeb"
  surface: "#ffffff"
  text: "#111418"
  muted: "#5a6068"
  line: "#e0e1dd"
  edge: "#c3c6c1"
  control: "#81868d"
  track: "#eeefeb"
  walk: "#8e9399"
  ridden: "#9a9fa5"
  on-banner-outline: "#8b929a"
  alarm-on-banner: "#ff8a7a"
  live-dot: "#0a6b35"
  warn: "#b42318"
  warn-surface: "#fbeceb"
  transfer: "#8a4b00"
  stop-disc: "#f7d117"
  stop-glyph: "#0a7a3b"
  line-long-distance: "#a3122a"
  line-suburban: "#1f7a3a"
  line-rail: "#006e7a"
  line-subway: "#1456b8"
  line-tram: "#d4007a"
  line-bus: "#7a3fa0"
  line-ferry: "#0a75a3"
  line-other: "#5a6068"
  accent-dark: "#f1f2f3"
  on-accent-dark: "#101316"
  banner-dark: "#2c323a"
  ground-dark: "#101316"
  surface-dark: "#20252b"
  text-dark: "#f1f2f3"
  muted-dark: "#a3a9b0"
  line-dark: "#363c44"
  edge-dark: "#4a515b"
  control-dark: "#6f7680"
  track-dark: "#171b1f"
  walk-dark: "#7d848c"
  ridden-dark: "#6f7680"
  live-dot-dark: "#6fd49a"
  warn-dark: "#ff8a7a"
  warn-surface-dark: "#3a2220"
  transfer-dark: "#f5b25a"
typography:
  display-wide:
    fontFamily: "Barlow, system-ui, sans-serif"
    fontSize: "45px"
    fontWeight: 700
    lineHeight: 1.16
    letterSpacing: "0px"
    fontFeature: "tnum"
  display:
    fontFamily: "Barlow, system-ui, sans-serif"
    fontSize: "36px"
    fontWeight: 700
    lineHeight: 1.22
    letterSpacing: "0px"
    fontFeature: "tnum"
  headline:
    fontFamily: "Barlow, system-ui, sans-serif"
    fontSize: "28px"
    fontWeight: 700
    lineHeight: 1.07
    letterSpacing: "0px"
    fontFeature: "tnum"
  headline-small:
    fontFamily: "Barlow, system-ui, sans-serif"
    fontSize: "24px"
    fontWeight: 700
    letterSpacing: "0px"
    fontFeature: "tnum"
  place-name:
    fontFamily: "Barlow, system-ui, sans-serif"
    fontSize: "22px"
    fontWeight: 700
    lineHeight: 1.18
    letterSpacing: "0px"
    fontFeature: "tnum"
  time:
    fontFamily: "Barlow, system-ui, sans-serif"
    fontSize: "18px"
    fontWeight: 700
    letterSpacing: "0px"
    fontFeature: "tnum"
  title:
    fontFamily: "Barlow, system-ui, sans-serif"
    fontSize: "16px"
    fontWeight: 600
    letterSpacing: "0px"
    fontFeature: "tnum"
  body:
    fontFamily: "Barlow, system-ui, sans-serif"
    fontSize: "15px"
    fontWeight: 400
    letterSpacing: "0px"
    fontFeature: "tnum"
  body-small:
    fontFamily: "Barlow, system-ui, sans-serif"
    fontSize: "14px"
    fontWeight: 400
    letterSpacing: "0px"
    fontFeature: "tnum"
  note:
    fontFamily: "Barlow, system-ui, sans-serif"
    fontSize: "13px"
    fontWeight: 400
    letterSpacing: "0px"
    fontFeature: "tnum"
  label:
    fontFamily: "Barlow, system-ui, sans-serif"
    fontSize: "12px"
    fontWeight: 400
    letterSpacing: "0px"
    fontFeature: "tnum"
  line-number:
    fontFamily: "Barlow Semi Condensed, Barlow, system-ui, sans-serif"
    fontSize: "13px"
    fontWeight: 700
    letterSpacing: "0px"
rounded:
  badge: "6px"
  field: "12px"
  here: "14px"
  failure: "16px"
  notice: "18px"
  chip: "20px"
  sheet: "24px"
  button: "26px"
  thumb: "28px"
  pill: "999px"
spacing:
  band-gap: "3px"
  xs: "4px"
  sm: "8px"
  md: "12px"
  lg: "16px"
  fade: "24px"
  fade-top: "16px"
  fade-sideways: "24px"
components:
  button-primary:
    backgroundColor: "{colors.accent}"
    textColor: "{colors.on-accent}"
    typography: "{typography.title}"
    rounded: "{rounded.button}"
    height: "52px"
  button-outlined:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.text}"
    rounded: "{rounded.button}"
    height: "52px"
  button-thumb:
    backgroundColor: "{colors.accent}"
    textColor: "{colors.on-accent}"
    typography: "{typography.title}"
    rounded: "{rounded.thumb}"
    height: "56px"
  button-thumb-side:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.text}"
    typography: "{typography.title}"
    rounded: "{rounded.thumb}"
    height: "56px"
  button-edge:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.text}"
    rounded: "{rounded.chip}"
    padding: "0 14px"
    height: "40px"
  locate-button:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.accent}"
    rounded: "{rounded.button}"
    size: "52px"
  chip-quick:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.text}"
    rounded: "{rounded.chip}"
    padding: "10px 14px"
    height: "44px"
  mode-field:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.text}"
    rounded: "{rounded.field}"
    padding: "6px 4px"
    height: "48px"
  mode-field-selected:
    backgroundColor: "{colors.ground}"
    textColor: "{colors.text}"
    rounded: "{rounded.field}"
    padding: "4px 4px 8px"
    height: "48px"
  saved-field:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.text}"
    rounded: "{rounded.field}"
    padding: "6px 14px"
    height: "48px"
  top-bar:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.text}"
    typography: "{typography.title}"
    height: "64px"
  connection-row:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.text}"
    typography: "{typography.time}"
    padding: "10px 16px 12px"
  line-pill:
    backgroundColor: "{colors.line-tram}"
    textColor: "#ffffff"
    typography: "{typography.line-number}"
    rounded: "{rounded.pill}"
    padding: "1px 8px"
    height: "22px"
  line-pill-behind:
    backgroundColor: "{colors.edge}"
    textColor: "{colors.text}"
    typography: "{typography.line-number}"
    rounded: "{rounded.pill}"
    padding: "1px 8px"
    height: "22px"
  line-pill-neutral:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.text}"
    typography: "{typography.line-number}"
    rounded: "{rounded.pill}"
    padding: "1px 8px"
    height: "22px"
  line-pill-cycle:
    backgroundColor: "{colors.text}"
    textColor: "{colors.surface}"
    typography: "{typography.line-number}"
    rounded: "{rounded.pill}"
    padding: "1px 8px"
    height: "22px"
  trip-head:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.text}"
    typography: "{typography.headline-small}"
    padding: "12px 16px"
  guidance-head:
    backgroundColor: "{colors.banner}"
    textColor: "#ffffff"
    typography: "{typography.display}"
    padding: "12px 16px 14px"
  guidance-head-ride:
    backgroundColor: "{colors.line-tram}"
    textColor: "#ffffff"
    typography: "{typography.display}"
    padding: "12px 16px 14px"
  guidance-row:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.text}"
    padding: "8px 16px"
    height: "40px"
  foot-control:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.text}"
    typography: "{typography.note}"
    rounded: "{rounded.field}"
    padding: "4px"
    width: "64px"
    height: "48px"
  here-marker:
    backgroundColor: "{colors.accent}"
    textColor: "{colors.on-accent}"
    rounded: "{rounded.here}"
    padding: "6px 10px"
  notice-panel:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.text}"
    rounded: "{rounded.notice}"
  failure-panel:
    backgroundColor: "{colors.warn-surface}"
    textColor: "{colors.warn}"
    rounded: "{rounded.failure}"
    padding: "16px"
  steps-sheet:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.text}"
    rounded: "{rounded.sheet}"

---

# Design System: Quervia

<!-- Read from the shipped state of the app on 14.12.2026 (main 390484e) with `/impeccable document`, after the rework of planning, trip view and guidance. It replaces the state of 03.12.2026. The values come from `app/src/main/java/de/quervia/app/ui/Theme.kt`, `transit/LinePill.kt` and `transit/LineColors.kt`, for the website from `web/src/theme.css`. All px values in the front matter are dp or sp in the app. Colours ending in `-dark` are the dark counterparts of the same role. The map colours live only in the Kotlin code (`map/WorldStyle.kt`) and in the `web/src/generated/map-style.json` generated from it, so they are listed in the text. Quoted UI texts („…“) are the app's German wording. "Upright" is the phone in portrait, "across" the column beside the map from 600 dp window width. The website still shows the earlier look in a few places; see **Website and Android Auto**. -->

## Overview

**Creative North Star: "The transit network map that only takes on colour once you ride"**

Quervia looks like the network map at a stop: map grey, white surfaces, ink. There is no brand colour. Colour belongs only to a ride of your own trip that is still ahead of you or running. Until a route is chosen the map stays quiet and shows your own position and the stops around it as a yellow sign with a green H. The chosen connection brings its line colours, and it brings them the same everywhere: as a pill in the list, as a rail in the course, as a track on the map and as the head of the guidance while you sit in that line. What lies behind you turns grey.

Surfaces do not lie on top of the map, they stand next to it. A bar at the top, the list or panel at the bottom and the switch for the modes under the thumb. The map gets the space in between. Layers differ by tone and a hairline, never by a shadow.

The mood is plain and dependable like a printed timetable. Times are bold and in tabular figures, one under the other; line numbers in the narrow bold face of the signs. A state is said by a sign and a word, not by a colour. When a trip breaks, the app does not stop at the alarm: every break ends in an offer with one filled button at the thumb.

**Key Characteristics:**
- No brand accent: `accent` is the ink the controls are drawn in.
- Line colour only for a ride of your trip that is ahead or running; a line named anywhere else is a neutral outline.
- One pill for a line everywhere, in six states: ahead, behind, offered, lost, cancelled, neutral.
- A state is a sign and a word („✓ reicht“, „⚠ knapp“, „5 Min. später“); in the guidance red appears only as the sign in the head of a break.
- One filled button per screen, at the thumb.
- Rows with hairlines instead of cards, surfaces without shadows.
- Barlow for everything, Barlow Semi Condensed for line numbers, tabular figures everywhere.
- The map sits next to the surfaces: between them upright, right of a column across; the column keeps the order of the upright screen.
- A name, a row or a block stands whole or is left out; nothing is cut by an edge without a fade.
- Light and dark are equal; pills, band and map keep the same line colours in both.

## Colors

Map grey, white and ink; added to them only the line colours, the yellow and green of the stop sign and a few state colours with narrow jobs.

### Primary
- **Ink** (`accent`, `text`, dark `accent-dark`): the colour of every control. It carries the one filled button of a screen („Begleiten“, „Linie 18 nehmen“, „Route hierhin“), the frame of the selected field in the mode switch, text buttons, focus and cursor, your own position and its arrow, the bike track, the walking dots and the place pin. `on-accent` goes on top of it. In the dark theme the pair inverts: light ink, dark text.
- **Head** (`banner`, dark `banner-dark`): the surface of the guidance head when no line colours it: on foot, by bike, by car, and for a break. In light it is ink, in dark a muted grey so it does not glare at night. Text on it is always white.

### Secondary
- **Line colours**: where the timetable data supplies a colour, it applies. Otherwise one colour per vehicle type, each legible with white text: long distance `line-long-distance`, S-Bahn `line-suburban`, other rail `line-rail`, U-Bahn `line-subway`, tram `line-tram`, bus `line-bus`, ferry `line-ferry`, everything else `line-other`. Text on a line colour is white or ink, whichever contrasts better, and keeps 4.5:1. As the full surface of the guidance head a line colour is mixed a quarter towards black in the dark theme, and its text is chosen anew; pills, band and map keep the full colour.
- **Stop H** (`stop-disc`, `stop-glyph`): yellow disc with green border and green H, on the map, before a stop in the search and in the head of a stop's pin. The same by day and night, like the sign itself.

### Tertiary
- **Transfer amber** (`transfer`): the tight or endangered transfer, always with the warning sign and a word: „⚠ knapp“ in the list and the departure strip, „⚠ 1 Umstieg, knapp“ in the trip, „⚠ Anschluss RE5 wird knapp.“ in the guidance. Also „Schließt um …“ for a place that closes soon after the arrival.
- **Warning red** (`warn`, on `warn-surface` only behind a failed plan): what stops a plan or makes it pointless: a failed search or route, an expired timetable, a place closed at the arrival („Bei Ankunft geschlossen“, the words alone), a car route that leads through a full closure. Never a ride's delay, never a cancellation in the list.
- **Alarm on the head** (`alarm-on-banner`): the warning sign in the head of a break, on the banner. It is the only red in the guidance and appears nowhere else.
- **Live dot** (`live-dot`, beside it `walk` for „keine Live-Daten“): an 8 dp dot before the note that says whether the list has live data. Never text.

### Neutral
- **Map grey** (`ground`): the ground of the map, the background behind everything and the fill of the selected mode field.
- **Surface** (`surface`): bars, lists, panels, the column, the trip head. The same colour outlines track, position and stops on the map.
- **Muted** (`muted`): secondary details, notes, sources, unselected fields, „pünktlich“, the arrival of an offer not yet taken, the words of what lies behind you in the course.
- **Line** (`line`): the hairline between rows and under bars (1 dp), the handle of „Schritte“, the edge of a control that cannot be pressed.
- **Edge** (`edge`): the outline of a surface that does sit on the map (notice, „Schritte“, the chip at the map's edge), the fine border around a very light line colour, and the fill of a pill that lies behind you.
- **Control edge** (`control`): the border of everything you tap that is not filled, and the outline of a neutral, lost or cancelled pill. At least 3:1 against the surface, unlike `line` and `edge`, which only structure.
- **Ridden** (`ridden`): on the map and on the stop rail, what you have travelled and rides that are done, cancelled or out of reach.
- **On-banner outline** (`on-banner-outline`): the outline and strike of a pill on a dark head, where `control` would vanish.
- **Track** (`track`): the track of the progress indicator.

### Map
The map stays close to grey (`WorldStyle.kt`): ground like `ground`, buildings #dddfd9, roads almost white (#fdfdfc, main roads #fafaf6 with edge #c6c9c3), water #b8d2e1, parks #dde6d5, forest #e0e6d9. Place names are ink with a white halo, in Noto Sans. Place symbols all share the same grey (#737980, name #4f555c); the symbol tells the kind, not the colour. Blue names belong to water that is visible as an area; a fountain's name appears only from zoom 17 and in the grey of place names. For night every colour is replaced one by one with its dark counterpart (`NIGHT`); its streets stay faint but readable: side streets #343b45 keep at least 1.35:1 and main roads #444d59 at least 1.8:1 against the ground, built-up areas and buildings, and the edge under the main roads (#0d1013) is darker than the ground, so a road keeps its outline at junctions and bridges. The website uses the same style, generated from the app.

### Named Rules
**The Riding-Colour Rule.** Line colour means: a ride of your trip, ahead of you or running. A line named outside your trip (departures at a stop, search hits, the place view) is a neutral outline; a ride behind you is grey; an offer is a tint with a dashed edge until you take it. A full surface in a line colour means you sit in that line: only the guidance head in the vehicle has it. A button, a heading or a decorative surface is never colourful.

**The Sign-and-Word Rule.** A state is said by a sign and a word in ink: „✓ reicht“, „pünktlich“ (muted, the quiet case), „5 Min. später“ (bold ink). There is no green text. Amber marks only a tight transfer and a place about to close, red only what stops a plan, and neither ever stands alone without its sign or word.

**The One-Alarm Rule.** A break („fällt aus“, „schaffst du nicht“) is the head of the guidance: the banner, the warning sign in `alarm-on-banner`, the ride's pill struck or lost. Nothing else in the guidance is red: not the message below it, not a delay, not „Beenden“.

**The Known-or-Not Rule.** How a ride runs is one of four things, in the app and on the website alike: on time („pünktlich“), late or early (the delay), cancelled („fällt aus“), or not known („ohne Live-Daten“, muted). „Pünktlich“ is said only where live data say so; a missing delay never passes for it. Where only some rides are known, the open trip says „(nicht für alle Fahrten)“ after its state; the narrow right column of a list row leaves that to the screen reader. In a list row „ohne Live-Daten“ stands as a quiet line below the band as soon as any other row, a bicycle suggestion included, has live data; where none has, the line about the data says so once for the whole list. The screen reader hears the words in every row. A delay, early or on time counts for five minutes from the last answer that told it, the age at which the service drops its own data, measured so that setting the device clock back does not stretch it. After that the ride goes back to its timetable time and to „ohne Live-Daten“. A cancellation does not: a ride last told as cancelled is never shown as running for want of data, because someone would wait at the stop. It stays struck and cancelled, after the same five minutes marked as the last known state with the time it was told („Fällt aus (Stand 14:05)“), also in a new search while the service has no fresh data, until a fresh answer no longer names it cancelled, which takes it back at once, or until its planned arrival has passed. That time counts its day from the same one as the times beside it. What is told of a ride holds wherever that ride stands between the same stops: in the list, the open trip and the bicycle suggestions, one of which is withdrawn when its ride is cancelled. A cancelled connection warns of no endangered transfer. When no ride on screen has fresh live data, the line about the data says „Gerade keine Live-Daten – nach Fahrplan …“. An answer that tells nothing about a ride (`live: false`, `timedOut`, an error) neither renews nor clears it; a fresh answer without a delay clears it at once. The connection you have open or are guided on is asked about once a minute while it is on screen or guiding: every ride, cancelled ones too, in groups of at most six, the current and coming rides in the first group, the groups one after the other. A group that fails leaves the others alone; a service out of reach, overrun, in maintenance or without fresh data is not asked again before the next minute. It is asked about until its latest known live arrival, also while it stands on „ohne Live-Daten“, so live times come back by themselves. A list that is not refreshed ages the same way.

**The Edge Rule.** A line colour that would disappear on the surface gets a fine border in `edge`: light ones below 3:1 against white, dark ones below 1.5:1 against `surface-dark`; a filled pill on the head's `banner` or `banner-dark` (waiting at the stop) gets one in `on-banner-outline` below 1.5:1 against it. The stop rail of the guidance and the ring of a stop on the map are then drawn in ink; the rail of the course keeps the colour inside its border, and the track on the map keeps it on its halo.

**The Two-Themes Rule.** Every role has a light and a dark counterpart. Colours come only from the palette (`Quervia.colors` in the app, `var(--…)` on the web), never as a fixed value in a component. Exceptions are the line colours from the data, the stop H and white on a head. A control with an edge takes its edge and label from `edgeOf(enabled)` and `labelOf(enabled)`, so one that cannot be pressed looks it.

## Typography

**Display Font:** Barlow (shipped with the app, served from our own origin on the web; fallback `system-ui`)
**Body Font:** Barlow, weights 400, 500, 600, 700
**Label/Mono Font:** Barlow Semi Condensed Bold, only for line numbers
**Map labels:** Noto Sans, shipped with the app as glyphs

**Character:** The type of traffic signs: narrow, clear, with figures that line up. Expression comes from weight and size, not from a second typeface.

### Hierarchy
The steps are named as in `Theme.kt` (`Quervia.type`). A step brings face and size; the component sets the weight.
- **Display** (`display`, 700, 36 sp; `displayWide`, 45 sp, across where it fits on one line): the one thing that counts now. Duration of the bike or car route; in the guidance head the distance to the turn, „in 4 Min.“, „Noch 3 Halte“, „Gleich aussteigen“, „Jetzt aussteigen“, and the two words of a break. Across, a head that would wrap steps down (28, 24, at the least 18 sp) instead of taking two lines. Upright at font scale 1.0 a break's words step down through the type steps (28, 24 sp, never smaller) until sign, pill and words stand on one line; above 1.0 they may take two.
- **Headline** (`headline`, 700, 28 sp with 30 sp line height; `headlineSmall`, 24 sp): arrival time in the guidance footer (28 sp; it steps down to 24 or 18 sp before it would break). The times in the head of the chosen trip, the countdown of a departure in the guidance and of an offer (24 sp).
- **Place name** (`placeName`, 700, 22 sp with 26 sp line height): the name of a place or stop on its panel.
- **Time** (`time`, 18 sp): departure and arrival of a connection in the list (700); the duration in the trip head (700); the line under the large one in the guidance head (500); „Schritte“ (700).
- **Title** (`title`, 16 sp): labels of the big buttons (600), the duration at the right of a connection row (700), „Früher“ and „Später“ (600), stop and time in the course (time 600, line height 22 sp). The destination in the top bar has the same size through the Material role.
- **Body** (`body`, 15 sp, 400 to 700): guidance rows (500), place names in search (600), „✓ reicht“ and „⚠ knapp“ in the departure strip (600), departures at a stop, the stops in the vehicle across. Distance and arrival under the duration on the panel are 16 sp, muted, through the Material role.
- **Body small** (`bodySmall`, 14 sp): the working size for dense content. „Los in 20 Min.“ (600), „pünktlich“ and „12 Min. später“ in the list (700), chips (500), small buttons (600), the muted facts of a departure and an offer, the phrase under the arrival („10 Min. später · noch 44 Min.“), „Ankunft offen“.
- **Note** (`note`, 13 sp): notes and warnings under a row, the headings in the search list, kind and distance of a search result, the words under the three controls of the guidance footer.
- **Label** (`label`, 12 sp): sources and timetable date, the names in the short stop band, „Stattdessen“ above an offer. The word in a switch field („Öffis“, 600, muted; 700 in ink when selected) above its duration (14 sp, 700) and „von Mein Standort“ have this size through the Material roles. The attribution on the map, at 10 sp, is the smallest type and the only size set in place.
- **Line number** (`lineNumber`, Barlow Semi Condensed 700, 13 sp): the number of a line in its pill, in the app and drawn at the same size on the map.

### Named Rules
**The Tabular-Figures Rule.** Figures have equal width everywhere (`tnum`), because times line up in lists. Letter spacing is 0 everywhere.

**The Sign Rule.** Barlow Semi Condensed appears only in a line's pill or the bike pill. No body text, no heading, no button.

**The Grow-Along Rule.** Sizes are sp in the app and rem on the web. Fixed columns for times and punctuality are measured in the actual font, not set in sp or dp, because Android does not scale large text linearly. Every screen is built for font scales 1.0, 1.3 and 2.0: text wraps or scrolls, and where room runs out a part gives way whole in a set order (see Layout); nothing is clipped. Across at 2.0 the promises of what stands at once (the List Promise, the Fixed-Foot Rule, the Give-Way Order) are relaxed: a part may scroll away and be reached by scrolling, as long as nothing is clipped, nothing lies under a bar and every control can be reached. Short words in bars grow only up to 1.3, as the system's own bars do: the words under „Beenden“, „Ton“ and „Schritte“, the fields of the mode switch, upright and across, and the fixed transit summary across, the names of route stops on the map and the attribution. They never give way to a bare sign. Where the attribution does not fit the map in one line, or would cover a tenth of it, an „i“ opens it instead.

**The No-Dot-At-The-Edge Rule.** The parts of a row of facts are joined by „ · “ („Köln Neumarkt · Gleis 2 · 10:27“) and shown through `JoinedText`. No line begins or ends with the dot: where the line wraps, the dot is dropped. A part of up to three words („dein Ziel“, „2 Min. Fußweg“) never breaks inside; a number never parts from its unit („Gleis 2“, „in 6 Min.“, „5 Min. später“, „2,3 km“). A name or direction never ends on a lone short word: a last word of up to four characters stays with the word before it („Herler Str.“, „Bonn Hbf“). Every dot between facts is the one joint of `JoinedText`, as wide wherever it stands, also before „dann“ and its pills.

**The Wording Rule.** A ride's delay is words, never „+4 Min.“: „4 Min. später“, „1 Min. früher“. A ride you cannot reach is „schaffst du nicht“, a cancelled one „fällt aus“. The phrase stands whole: where it does not fit beside sign and pill, it moves to the line below them, never one of its words alone on a line. A replacement is always headed „Stattdessen“. The search for another connection is „Andere Verbindungen“ everywhere; leaving transit for bike or car is „Andere Wege“. The switch names the four ways „Öffis“, „Rad“, „Zu Fuß“, „Auto“, and it alone writes a duration from one hour as „2:35 h“, everything else „2 Std. 35 Min.“; prose, headings and the screen reader say „Bus und Bahn“. One walk has one time and one length on a screen, and across screens: a replacement walking the way the guidance already walks keeps its minutes, whatever time the new search gave it; every length of a walk or bike leg goes through the head's rounding (10 m steps below 95 m, 50 m steps below 975 m, then „1,2 km“). „gleich“ alone means only „soon“ („Gleich aussteigen“); an arrival at the planned minute is „gleiche Ankunft“. A clock time stands once: where the first line says „um 10:39“, the line below says only where. Duration and arrival add up.

Current state: the steps are named styles in `Theme.kt` (`Quervia.type`: `display`, `displayWide`, `headline`, `headlineSmall`, `placeName`, `time`, `title`, `body`, `bodySmall`, `note`, `label`, `lineNumber`). Bars, panel, switch and the waiting states in the guidance head read the Material roles, which `Theme.kt` also sets to Barlow. A size set in place remains only in the map attribution; `TypeStepsTest` enforces this.

## Layout

Upright the parts stack and share the height instead of overlapping:

- **Top** a bar on `surface`, at least 64 dp, with a hairline below. At start the search „Wohin?“ with a magnifier. After choosing a destination, in the same place: back, the destination with „von …“ under it, for a place with details an „i“ that opens the place view, star, swap; a place closed at the arrival says so after „von …“. The way to the place takes no row of its own between map and answer.
- **In between** the map. At start and for bike and car it takes the whole free height. For bus and rail the list leads, and the map is a 160 dp strip above it. Above the chosen trip it gets about 40 % of the height; with large type it gives way down to 160 dp, so the course under the head keeps two whole rows.
- **Below** the answer: the list of connections, the chosen trip, or for bike and car a panel with duration, distance, arrival and „Begleiten“ (at most 55 % of the height). A tapped place or stop is a sheet of at most 60 %.
- **At the very bottom** the switch with four fields, Öffis, Rad, Zu Fuß, Auto, each with its duration. At start its place holds the row of saved places in the same form.
- **On the map** sits very little: „Zur Position“ at the bottom right (16 dp from the edge), the attribution at the bottom left, at start one row of chips, over the chosen trip the inset.

Across and on wide screens (window width from 600 dp) everything stands in a 360 dp column on the left with a vertical hairline, and the map on the right keeps the full height and runs under the status bar. The column has the same structure and the same order as the phone upright: bar, content, switch. Height is scarce in the column, so there: the top bar has two lines, the destination and under it „von … · state“ of the place, as upright (where „von Mein Standort · Radius 10 m“ does not fit one line, the accuracy with its dot goes first, then the start wraps to a second line; a number is never cut). From font scale 1.3 only the swap stays beside the destination and the rest moves into „⋮“; above 1.3 a long destination may take two lines rather than be cut. The row with time, „Nur Nahverkehr“ and „Früher“ stays one row, moves up close under the bar and scrolls with the list. The bar of the switch keeps closer to its fields, so the list keeps its rows. The bike or car panel never lets its facts give way: duration and the line with distance and arrival stay, and what follows (the climb, „Hinweise“, the first steps) scrolls under the fixed „Begleiten“ with the 24 dp fade. Above font scale 1.3 „Begleiten“ scrolls with the route there, so duration, distance and arrival stand whole. On a low screen without a column the map strip shrinks to 96 dp and the panel to a quarter of the height.

Guidance has the same zones: head at the top under the status bar, the rows of what comes next below it, the map in between, and a fixed footer. Upright a message (a delay, a search, an offer) is one of the rows under the head; its two buttons stand at the thumb, directly above the footer. Across, head, rows, message and footer stand in the column in that same order; the rows scroll between head and footer, the message and the footer do not.

Spacing: 16 dp to the edge, in rows 10 dp top and 12 dp bottom (4 dp each above font scale 1.3 and in the low column with large type), 8 dp between neighbours, 6 dp between the switch fields, 3 dp between the pieces of a line band. Touch targets are at least 44 dp tall, fields and footer controls 48 dp, the main buttons 52 dp, the two buttons at the thumb 56 dp. A connection that arrives later (Rad + Öffis) reserves no place and is not announced: it joins in order of departure, in view when the list stands at its top; in a scrolled list the visible rows stay where they are. Whatever expands on tap („Hinweise“) scrolls itself into view.

The web has the same structure: from 700 px a fixed column on the left (23.75 rem, at most half the width) with the map next to it; below that, like the app upright, a bar at the top, content and switch at the bottom, and a 160 px map strip above the connections.

### Named Rules
**The Whole-or-Absent Rule.** A row, a labelled block, a stop's name on the route and a pill stand whole or are left out. A block under a fixed button shows its label and at least one whole row or nothing („Zuerst, ab Start“). Where a scrolling list is cut by what lies below it, the cut is a fade of 24 dp (see Elevation), and in the course of a trip and in a message across that scrolls the fade starts below the last whole row, never through its letters: a row the end would cut is not drawn until scrolled to. It holds for controls too: a link or button above a fixed bar („Hinweise“ above „Begleiten“) stands whole above the fade or is not drawn until scrolled to, never half transparent; the fade starts below the last whole row or control.

**The List Promise.** The course of the chosen trip upright shows two whole rows at every font scale where the map can give way down to its 160 dp, the third may be cut. Upright at font scale 1.0 the list shows four connections without scrolling; up to 1.3 three whole and the next may be cut; beyond that two. Across at 1.0 it shows two whole and the third cut, so you see there is more; at larger fonts the list opens with the first connection at its top and the time row scrolled out above it. Wherever a row may be cut, it scrolls whole into view.

**The Fixed-Foot Rule.** The guidance footer stands in every state, upright and across, in the same order: the line band, then the arrival beside „Beenden“, „Ton“, „Schritte“, at least 16 dp apart. Only „Schritte“ across covers it while open, as it takes the whole column. Head, message with its buttons, arrival and the three controls are never scrolled away. Only the band may give way: across above font scale 1.3 it turns compact and, as the last step, goes while a message needs its room (the Give-Way Order).

**The Give-Way Order.** Across, where head, rows, message and footer do not fit the height, parts give way whole and in this order. Always first: the stops in the vehicle (the passed one, then the stops in between folded into „4 weitere Halte“, then the next stop, last the exit, which the head names anyway), then the „Danach“ rows one by one from the last (as many whole rows as fit stay, with their low title, never the title alone), then the reason under a held transfer's notice (it keeps its first sentence, tightly spaced), then the band's marker (the band turns compact), then the second line of the departure strip, which outranks both, and with a message the first row as a whole. Up to font scale 1.3 an open offer then drops lines from the bottom: „Bleib in …“ (dropped, not moved: the head of a break keeps its reason in every variant, nothing about the ride the rider sits in changes, and the stops under the head name the exit), „an … · … später“ (the footer carries it), the walk to the stop where it would take a line of its own; a held transfer's notice keeps only its first sentence; last the band turns compact (one line, without the marker) but stays. Above 1.3, for an offer and for any message under the head of a break: the head keeps only its first line, with the sign and the ride's pill in it (a break's pill then at its own size), the two buttons stand side by side in their short forms („18 nehmen“, „Andere“), the offer keeps only its first row and its departure, the word „Stattdessen“ goes where it would wrap that row, the band turns compact, and last the band goes while the message is open. Above 1.3 with another message under a head that is not a break, whose second line alone says where to go or which ride to take, the band goes first: it turns compact, then goes, and only then the head keeps just its first line. Never given up: the head's first line, the offer's first row and departure, both buttons with their verb, the arrival with „statt …“ or „gleiche Ankunft“, and the three controls with sign and word. The offer never scrolls. What was given up comes back when there is room, and a new message starts whole.

## Elevation & Depth

There are no shadows, neither in the app nor on the web. Depth has only two means: tone (map grey against white surface) and line. A surface at the screen edge is separated by a hairline in `line` from what borders it. A surface that does sit on the map gets a 1 dp outline in `edge`. A control on the map gets its border in `control`.

### Named Rules
**The Tone-and-Hairline Rule.** Layers separate by tone and a 1 dp line. A shadow, a gradient as a surface or a blur never appears. MapLibre's zoom buttons on the web are set to `box-shadow: none` for this reason.

**The Fade-Means-More Rule.** The only gradient is a fade to the colour of the surface, and it means "more this way": 24 dp over the end of a column that scrolls on under a fixed footer, button or bar, and 16 dp at the top of what has scrolled on (the course in „Schritte“, the list across); a row the end cuts shows at least half its first line or is covered from its top, mark included, never a sliver; a head that scrolls within itself keeps its first line of words out of the fade; 24 dp at the end of every chip row that scrolls sideways (saved places, the time choice), so a chip cut there reads as more, not as cut. The 16 dp fade ends the `surface` ground under the status bar where the map runs under it across, so clock and icons never stand on the map's names. A fade never separates layers and never decorates.

**The Beside-Not-Over Rule.** Content gets its own zone next to the map. On the map sit only the „Zur Position“ button, the north needle while the map is turned, the attribution, the chips at start, a short notice, the inset of the chosen trip and, during an offer, the chip at the edge that points to its stop. None of them covers a name of the route, the destination or a line's pill: a card takes a free corner or is left out.

## Shapes

Two shapes carry the system. What runs is a pill with fully round ends. What you tap is either a field with 12 dp radius and border (switch, saved places, the controls of the footer) or a button with fully round ends (main button 26 dp at 52 dp height, the buttons at the thumb 28 dp at 56 dp, chips and small buttons 20 dp at 40 to 44 dp, round buttons 52 dp). Bars, rows, heads and the guidance rows are square and span the full width.

Rounded surfaces are the exception: the notice on the map (18 dp), the failed plan (16 dp), the „Du bist hier“ marker and the inset's card (14 dp), the attribution (6 dp; its short „i“ form with a border in `edge`), „Schritte“ (24 dp at the top, with a 36 × 4 dp handle).

Icons are our own line drawings on a 24 grid with a stroke of 2 units and round caps and joins (`Glyphs.kt`), without fill. The roundabout is a wide ring with the exit as a short stub and the turn arrows' head, never a small ring on a long stem (which reads as a key). Only four are filled: a favourite's star, the square of „Beenden“, the arrow on „Begleiten“ and the three dots of „⋮“. The app loads no icon font and no icon library. The map's place symbols sit on the same grid.

### Named Rules
**The Band Rule.** A ride is a pill or a bar in its line colour, a bike leg the same in ink, a walk a row of round ink dots. This holds in the list band, in the rail of the course (6 dp bar) and on the map (track 6 dp wide on a 10 dp halo in the surface colour, walk as dots of 4.4 dp every 8.5 dp). Nothing of the route is dashed on the map: a dashed edge means an offer and belongs to its pill.

**The Six-States Rule.** One pill names a line everywhere (`LinePill`), and its look says what the ride is to you. Ahead or running: filled in the line colour. Behind: filled in `edge` with an ink number. Offered: the surface tinted with the line colour (16 % light, 7 % dark) with a dashed 2 dp edge. Lost (out of reach): an outline in `control` with a muted number. Cancelled: the same outline with an ink number and a level 1.5 dp strike over the number that ends 5 dp inside each end of the pill and never leaves it. Neutral (a line outside your trip): the outline with an ink number. TalkBack hears the state as a word („Vorschlag“, „nicht mehr erreichbar“, „fällt aus“).

**The Stop Rule.** A stop is a white dot with a ring: in the line colour on the map, in ink in the course. A transfer is a white capsule with an ink border around the stop you leave and the stop you board, in the course as on the map, where it is drawn only while the two stops lie at most 16 dp apart on screen; farther apart each stop keeps its dot and the dotted walk joins them.

**The Ring-and-Dot Rule.** The start is a hollow ring, the destination a filled dot, in the input fields as on the map and on the web.

**The Arrow Rule.** Your own position is an ink dot with a surface-colour border and a translucent halo. As soon as there is a heading it becomes an arrow in the same colour with the same border, flat on the map and turned to the heading. On board you are the vehicle: a disc in the line's colour with a chevron in the direction of travel, on the map and on the stop rail.

**The Pin Rule.** A place you tapped or opened is an ink pin with its tip on the place (head 24 dp, 35 dp tall, a 1.5 dp edge in the surface colour): a white dot in its head for a place, the stop's H for a stop. The stop's own H on the map is hidden under the pin and its name moves beside it. Position is a disc, a place is a pin; they are never confused. The disc (its 20 dp halo, or its accuracy circle where that is larger, up to a radius of 48 dp) stands whole on the free map or not at all: where a frame would cut it at the map's edge or the column, the map shifts by up to 48 dp, without zooming, so it lies whole with 8 dp to spare or wholly beyond the edge, the place kept in view. A larger accuracy circle may run under the column.

## Components

### Buttons
One filled button per screen, everything else has only a border.
- **Shape:** fully round ends (26 dp at a height of at least 52 dp).
- **Primary:** ink with `on-accent`, full width, 20 dp icon and 16 sp semibold label („Begleiten“, „Route hierhin“). It sits fixed at the bottom edge of its surface, set off by a hairline; content scrolls under it and fades. In the column at font scales above 1.3 „Begleiten“ scrolls with the route instead, below the facts of the way.
- **At the thumb (guidance):** two buttons directly above the footer, 56 dp tall, radius 28 dp: the filled one says what to do („Linie 18 nehmen“; after a break with nothing found „Erneut suchen“), the one with an edge the way around it („Andere“, „Andere Wege“). Short of room the filled one takes its short form („18 nehmen“; the verb stays, it is what the button does), then the insets tighten, and only then the two stack, the filled one on top. No label is ever cut.
- **Outlined:** surface with a 1 dp border in `control`, text in ink („Verbindungen aktualisieren“, „Route neu berechnen“).
- **Edge:** the small form next to a message, 40 dp tall, radius 20 dp, 14 sp semibold („Andere Verbindungen“). Beside its message where both fit, otherwise below it.
- **Text:** ink only, 16 sp semibold, for secondary paths („Früher“, „Später“). „Übernehmen“ in the time picker is Material's own text button (14 sp medium). „Hinweise“ (14 sp semibold, ink) expands sources and data dates; once expanded they scroll into view.
- **Round:** circle with a 1 dp border in `control`, 52 dp: „Zur Position“ on the map, the star next to „Route hierhin“.
- **Disabled:** the edge fades to `line`, the label to `control`.
- **End:** „Beenden“ is a control of the footer like „Ton“ and „Schritte“, not red and not a second button elsewhere. Ending is not a danger.
- **Focus (web):** everywhere a visible 2 px ink outline, 2 px outside buttons and links, 2 px inside rows and inputs; `:hover` tints in `track`.

### Chips
- **Style:** surface with a `control` border, radius 20 dp, at least 44 dp tall, 16 dp icon in ink, 14 sp medium text (semibold on the time choice). As suggestions at start („Mein Standort als Start“, favourites) and as time choice („Ab jetzt“ with a down arrow). In the column the time choice and „Nur Nahverkehr“ share one row that scrolls sideways and fades out over 24 dp before „Früher“; „Früher“ stays on the right. From font scale 1.3 „Nur Nahverkehr“ moves into the bar's „⋮“.
- **State:** „Nur Nahverkehr“ has the same shape and shows a check mark when on.
- **At the map's edge:** during an offer whose stop is out of view, a chip with the offered pill, „ab ‹Haltestelle›“, how to get there and an arrow pointing to it (outline in `edge`). It slides along the edge to stay clear of names and is left out where no spot is clear.

### Mode switch
Four equally wide fields, „Öffis“, „Rad“, „Zu Fuß“, „Auto“, at the bottom edge on a bar with a hairline (10 dp inside, 6 dp gap), the same upright and across; across only the hairline comes closer (4 dp above the fields instead of 8), so a route keeps its first steps. Each field: radius 12 dp, at least 48 dp tall, border in `control`, the word on top (12 sp, 600, muted), the duration below (14 sp, 700): „48 Min.“, from one hour „2:35 h“, the short form of this bar alone. Word and duration are one line each at every width from 320 dp and every font scale; both stop growing at 1.3. The screen reader says it in full: „Zu Fuß, 2 Stunden 35 Minuten“. The selected field is a frame, not a second filled black part: `ground` inside, a 2 dp ink edge with a 5 dp ink bottom edge, the word bold in ink. Until the answer arrives it shows „…“; durations may appear one after another. Without a duration the reason stands there in one or two words: „zu weit“ (a walk beyond the service's limit), „keine Route“, „keine Fahrt“, „außerhalb“ (of the planning area), „entfällt“ (the service does not plan this way), „Fehler“ (trying again may help), „Start fehlt“, „Ziel fehlt“; the panel says it in a sentence. A reason wider than its field steps down in size, to 12 dp at the least, and is never cut. „Zu Fuß“ stands there only while the service says that it plans walks, or, in the app, while a link asks for one: a field that could never answer would be a dead end, so without it the other three share the whole width, and it joins them once the service offers it. The website has the same fields, without the „Start fehlt“ and „Ziel fehlt“ (its fields are empty until both points are chosen). The saved places at start have the same form, each as wide as its name up to 160 dp, in a row that scrolls sideways and fades at its end; all fields of the row are equally tall. A word is never broken inside: a field is as wide as its longest word needs at the current font scale, at most the row's visible width minus the 16 dp margins. A map point reads „Kartenpunkt“ and, below in the muted style, its coordinates with three decimals („50.737, 7.095“), whole or not at all, never with an ellipsis; search list and header keep the one-line „Kartenpunkt · 50.7374, 7.0952“.

### Cards / Containers
- **Bar:** square, `surface`, full width, hairline towards the map. Top at least 64 dp. Line 1 the destination (16 sp semibold), line 2 „von …“ (12 sp, muted). Where the destination wraps, the back arrow stands at its first line, not at the middle of all lines. In the column the place's state follows after „ · “ only when it matters: closed at the arrival („Bei Ankunft geschlossen“) in `warn`, the words alone; closing soon after it („Schließt um …“) in `transfer` with the warning sign. That a place is open says nothing the planning needs. It always stays whole; when space is tight the start first loses its precision („Radius 10 m“), then the state takes a line of its own.
- **Row instead of card:** connections, search results, saved places, departures and guidance rows are full-width rows separated by hairlines. In search the line starts where the text starts (52 dp).
- **Notice on the map:** surface, radius 18 dp, outline in `edge`, 13 sp text, „OK“ on the right. It covers no name of the route. Across it stands first in the panel beside the map and scrolls with it, so it never takes the height of the route or the switch. A screen reader says it by itself.
- **A way on foot from a link, in the app:** a link with `mode=walk`, or another app's request with `mode=w`, opens „Zu Fuß“ at once; its field stands and says „…“ until the walk is there, also before the service has said whether it plans walks. If it plans none, the field goes, the bicycle takes its place, and the notice says why: „Dieser Server bietet keine Fußwege an. Gezeigt wird der Weg mit dem Rad.“ Never an error in the walk's place, and never the bicycle without a word. The notice belongs to that one planning: it goes with „OK“, another mode, another start or destination, swapping, a search given up, and once the service offers walks. A point the link left open does not end it. The website opens such a link by bicycle and has no notice; it changes to the walk if the service offers walks while the page is still asking.
- **Planned walk:** duration, then distance and arrival, as by bike, without climb or kinds of way. Left of „Hinweise“ stands „Zeit ohne Steigungen“ (`note`, muted), because the time on foot takes no account of hills. Too far to walk: „Zu Fuß ist das zu weit: Fußwege gibt es bis 6 Stunden, das sind etwa 25 km.“ and, as the way on, „Mit Bus und Bahn“.
- **Failed plan:** `warn-surface`, radius 16 dp, 16 dp inside, text in `warn`, below it exactly the one action that makes the next attempt succeed.
- **Place and stop:** a sheet at the bottom edge (across: the column) with the name (22 sp bold), kind, place and distance in one muted line, then the facts; at its foot „Route hierhin“ and the star. Opening hours say their state in semibold ink („Geöffnet · bis 18:00“), not in green; closed or closing soon in `warn`.
- **„Schritte“:** the only sheet of the guidance. Upright top rounded 24 dp, outline in `edge`, handle, title and a close cross, at most 55 % of the height; across the whole column, square, title and close cross.

### Inputs / Fields
- **Style:** no border and no underline in the top bar; the label floats up („Wohin?“, „Start“, „Ziel · Suche oder Karte“). In front a ring for the start or a dot for the destination (12 dp), at the end the magnifier. A hairline between the two fields.
- **Focus:** label, cursor and handle turn ink; search opens as a list over the map (across: in the column, the map stays beside it).
- **Above the keyboard across:** the window resizes, it never pans. Where both fields and one whole row of the list do not fit above the keyboard, the fields give way in this order, decided on the measured room: first the labels, then the field not typed in (it comes back when the keyboard closes), and the list below takes the rest and scrolls with its headings and notes, its end in the 24 dp fade; only where not even the field typed in and 48 dp of list fit does that field scroll with the list.
- **Empty:** placeholder „Adresse, Ort oder Haltestelle“; the magnifier is greyed out until there are two characters.
- **Above a place view:** the field is empty („Wohin?“), even after a search. The name appears once, on the sheet. Back brings search back with its results.
- **Web:** fields with a `control` border and 12 px radius where they are not in the bar.

### Navigation
There is no tab bar and no menu. The switch under the thumb changes modes. Back closes layer by layer: place view, search, fields, trip, planning, only then the app. The back arrow always sits at the left of the top bar. A hit in the search or a saved place goes straight to the planning; the place view opens for what is tapped on the map.

### Line pill
Fully round, at least 22 dp tall and 30 dp wide, 8 dp inside, the number in Barlow Semi Condensed Bold 13 sp, never wrapped or cut. Its six states are the Six-States Rule. In a head of its own line colour the colours swap so it stands out; on the banner the outline states turn light (`on-banner-outline`, white number). A cycled stretch is the ink pill „Rad“, grey once it lies behind. On the map the same pill is drawn 20 dp tall with a 2 dp halo so it stays apart from the line it stands on.

### Connection row and line band
The row: top left the times (18 sp bold), then „Los in 20 Min.“ (14 sp semibold) and, for a tight transfer, „⚠ knapp“ in `transfer`; on the right the duration (16 sp bold). With large type, or wherever that does not fit one line, „Los in …“ takes its own line below the times. Below it the line band and on the right, in a column as wide as its widest label, the punctuality (14 sp bold): „pünktlich“ muted, „12 Min. später“ in ink. Below, when needed, a 13 sp bold line: which ride is cancelled, in ink; an endangered connection in `transfer`. A cancelled connection has its times struck through and its pill in the cancelled state; red is not used. The row the „Öffis“ field stands for is marked by a 4 dp ink rule at its left edge and the note „Auf der Karte“. Its times and live status stay together above the scrolling list upright and at the top of the map beside the column across. The footer explains what the status means for delays or cancellations.

The band: each ride a pill with its number, a bike leg the ink pill „Rad“, a walk round ink dots (2.6 dp). Each piece is as wide as its share of the time, a pill never narrower than its number, a walk never narrower than 10 dp, 3 dp between them. As soon as one row has live data, all keep the right column so every band ends at the same place. In the guidance the same band carries you as an ink marker above it (a triangle 14 × 9 dp pointing down, edged in the surface colour); the pieces before it are behind you: grey pills, grey dots.

### Chosen trip
A bar with back, the destination and „von …“; the map with the whole trip; under it a neutral head on the surface, 16 dp inside: the times (24 sp bold) with the duration on the right (18 sp bold). In either orientation, including upright at large font scales, use 18 sp bold and 14 sp semibold when the regular pair does not fit or when that change makes room for the departure in the landscape column. Below them comes the trip's line band as in the list, then one line that wraps between its parts: „Los in 20 Min.“, „⚠ 1 Umstieg, knapp“, the punctuality. In the column across „Los in 20 Min.“ stands after the times, on their baseline, when the measured line has room for it, so the course keeps two whole rows above „Begleiten“. The head is never in a line colour: you are not riding yet. Below a hairline the course as a vertical band: on the left the times in a measured column, in the middle the rail (28 dp wide, 6 dp bar, stop radius 6 dp, transfer capsule), on the right stop, platform and punctuality, the line as the same pill as in the band, intermediate stops expandable behind „3 Halte“. A live time that differs stands above the struck timetable time. A tight transfer says why, with the sign: „Umstieg knapp: 11 Min. für 10 Min. Fußweg“. „Begleiten“ sits fixed at the bottom; a cancelled trip says so and has no „Begleiten“.

### Stop view
A stop tapped on the map or chosen in the search opens as a place with its pin: the name, its lines as neutral pills (upright the row wraps; in the short column across it keeps one line of whole pills and ends in „+2“ for the rest, as the search hit does, and does not scroll; TalkBack reads the lines behind „+2“), then up to eight departures as rows of pill, direction and the time until it leaves, the pills in a column as wide as the widest, so every direction starts at the same place („jetzt“, „4 Min.“, from an hour on the clock time), refreshed every minute. A long direction wraps to a second line. A note says when none of them has live data. Line colour stays out: these are not your rides yet. A place names its nearest stop the same way: the sign, „Neumarkt · 3 Min. zu Fuß“ and at most four neutral pills, then „+3“.

### Guidance
- **Head:** square across the full width, up under the status bar. On foot, by bike and by car on the `banner` with an icon (40 dp): the turn, on the walk to the stop a walking person, on the bike the bicycle. Waiting at the stop for the ride still on the `banner`, without an icon: large the countdown („in 3 Min.“), below it the ride's pill, filled in its line colour as a ride ahead (a line colour below 1.5:1 against the head's surface, `banner` or `banner-dark`, gets a 1 dp edge in `on-banner-outline`), and „Richtung … · Gleis 3“. In a vehicle in the line colour without an icon, because colour and number say enough: the head takes the line colour at the moment the ride is boarded, so the change says „you are on it now“. Large is the one thing that counts now; below it in 18 sp, 500, the where and when, in a vehicle preceded by the line's pill in swapped colours. Where the words of a head wrap, its sign and its pill stand on the first line, and the further lines start under the first line's text. A stop name is never broken inside, not after its slash („Köln Dom/Hbf“). Under a very light line colour an edge in `edge`. On board the head counts the stops up to the one to get off at („Noch 3 Halte“); with that stop next but more than 3 minutes before the live arrival „Nächster Halt“ with „Aussteigen: Bonn Hbf · 10:36“ (never „Noch 1 Halt“, which reads as the stop after the next); then, from 3 minutes before the arrival or within 1 km on the line, „Gleich aussteigen“ with „Nächster Halt: …“ (footer, notification and announcement change at the same moment), and „Jetzt aussteigen“ only within 200 m of the stop or, without a usable position, 30 s before the arrival. The arrival meant is the live one while its delay is confirmed, that is for the five minutes a delay counts; after that it is the timetable's, moved later only by a position on the line newer than that delay and earlier by an early arrival last told, as a call too early is a nuisance and one too late a missed stop. The same age ends the waiting: a rider without a precise position for a minute who still waits for, or walks to, a ride told late longer ago than that is taken to be on board when the timetable has them get ready, so the call comes by the timetable at the latest. Not where a position shows them at the stop or on the way to it, nor where the ride can no longer run by its timetable (still confirmed late or the rider still seen there at its planned arrival, or a ride before it that ended after its planned departure): then the departure last told counts. Once said, „Jetzt aussteigen“ stays in the head while live data are gone. A position on the line that shows the ride still on its way, or a fresh answer that puts the arrival more than two minutes ahead, takes it back to the stops still to come; from then on the arrival last told or seen counts, however old, so the timetable does not bring it back. It is said once more, when the ride really arrives or at the latest at that arrival, and never a third time.
- **Bike and car steps:** the head says the manoeuvre in one short line: the turn, the street or road number and of the signs only the first place („Links halten auf die A 4 Richtung Olpe“; a sign's „Bergisch Gladbach - Refrath“ gives its town); a motorway junction or exit stands whole on a second line („Kreuz Köln-Ost“). Further places only the voice says. The „Dann“ row below names the manoeuvre, road number and first place without the junction („Dann ↗ in 4,5 km rechts halten auf die B 55 Richtung Bergisch Gladbach“). A place name is never cut. Across, „Weiter, ab hier“ lists the manoeuvres after it as whole rows only, none cut and no hairline of one that did not fit; a row whose manoeuvre follows the one above within 100 m says „direkt danach“ instead of a distance that would repeat the one above.
- **Steps on foot:** as by bike, with four differences. Stairs are always a step and always named, also straight ahead and also when they carry a street name: „Weiter auf die Treppe“, „Rechts abbiegen auf die Kieseltreppe“, „Weiter über die Treppe auf Hans-Joachim-Thias-Weg“; never whether they lead up or down, which the data does not tell. A walk that begins on stairs has them as its first step, „Los auf die Treppe“, which stays in the head („Start“) for the first metres. A start without a street reads „Losgehen“. A row whose manoeuvre follows the one above within 50 m says „direkt danach“. The head moves on at the manoeuvre's point, not before it.
- **Announcements on foot:** a heads-up 30 to 60 m ahead, „Jetzt …“ at most 10 to 15 m ahead and always past the manoeuvre before. What holds for any steps at any speed: each manoeuvre is named before it is reached, in its order. Words wait for the words before them, except for a manoeuvre not named yet that is only two or three seconds (at least 5 m) ahead, and the arrival; so what lies close together is said together: within 40 m the next manoeuvre follows with its distance („Jetzt links abbiegen, dann in 20 Metern rechts abbiegen“), without it where both look like one corner (15 m), and within 10 m it is afterwards only felt, not said again. Every further one that would have no time for words of its own joins the sentence, and with three and more, or where time is short, only the last is said in full: „Jetzt rechts, dann rechts auf die Treppe, dann links, dann links abbiegen“. What was said while the sound was off counts as not said, but is not felt twice. A heads-up is left out where „Jetzt …“ follows at once. Going straight on is silent, stairs never are. „Ziel erreicht.“ says the destination; it is foretold only where it would cut off the words for the last manoeuvre, which then end with „…, dann ist das Ziel erreicht“. A manoeuvre still ahead at the arrival is said with it: „In 20 Metern rechts abbiegen, dann ist das Ziel erreicht“. A walk is over with less than 15 m of the way left, or beside the destination with less than 30 m left.
- **Arrival by bike and car:** „Ziel erreicht“ comes with less than 25 m of the way left, or within 25 m of the destination in a straight line (with a poor position one and a half times its accuracy) with less than 50 m left. Whoever is that near but has farther to go is on the other side of a building, a canal or the carriageway and is guided on. Before the last turn a place much farther along the way is believed when the next position fits it too: a single position between two carriageways passes no turn, and the turn right behind a short cut is still named. Behind the last turn (but at least on the last 50 m and at most on the last 150 m) only when it is clearly better for two seconds or has held for about eight. Where the position cannot be so wrong that the rider is still on the way before, it is believed at once. Whoever stays within that radius for a minute, longer than most traffic lights are red, and is then hardly farther along the way than a minute before (10 m, with a poor position its accuracy), has arrived, whatever way is left; who creeps past on the other side gets on and has not. „Ziel erreicht“ is also said where the rider was off the route just before and the position is too poor to tell that they are back. Limit: the minute also ends the guidance of someone who waits a minute across from the destination or at a start right beside it. Who parks before the destination is guided on to it. Bike rides and walks within a connection keep the straight line alone: there the stop ends them.
- **Break:** the head on the banner with the warning sign, the ride's pill as cancelled or lost at one and a half times its size, and two words: „fällt aus“ or „schaffst du nicht“; below, which ride and when. It stays until you decide. The message below it is on the surface and only says that a replacement is searched or what was found.
- **Leaving the route:** after six seconds off it a new route is planned. The screen says so at once, the voice only when no route has come after two seconds: „Abseits der Route. Neue Route wird berechnet.“ The new route never waits for these words: „Neue Route. …“ comes as soon as it is there and may cut them off.
- **Where the walker is:** the way goes on from where the walker was. A place much farther along it, on the other side of a building or up the stairs, is believed only after it has held for about eight seconds, clearly better than the place before or with the walker going on there. Whoever has moved away from where they began and then stays at the destination for 40 seconds has arrived, whatever way is left. So „Ziel erreicht“ may come a little late after a shortcut or a gap in the position, but not far too early and not never. Limit: where start and destination lie closer together than a poor position can tell apart, nothing says whether someone went over or still stands there.
- **Rows:** directly under the head, on the surface, at least 40 dp, 16 × 8 dp inside, each with a hairline. A departure to catch is a strip: the pill, the countdown as the largest text („in 4 Min.“, „jetzt“ in the last minute), at the right edge „✓ reicht“ or „⚠ knapp“; below it, muted, „10:24 ab Neumarkt, Gleis 2 · noch 3 Min. Fußweg“ and the direction where it fits. A delay is said once per place: the second line says it as „10:29 statt 10:24 ab …“; where that line has given way the first says the clock time, as the strip before a transfer does („in 9 Min. · 10:29“), never „N Min. später“: the footer alone says how much later you arrive. Waiting at the stop the row says how far the ride takes you, which the head's countdown does not: „Abfahrt 10:06 · 1 Halt bis Köln Heumarkt“ (counted as the head counts, the exit included; across above font scale 1.3 the departure alone), and across „Danach“ begins with the step after that ride. A walk in „Danach“ between two rides at stops of one name is a transfer, „Umsteigen · 3 Min. zu Gleis 2“, or „Umsteigen · 3 Min. Fußweg“ without a known platform; to a stop of another name it is „Zu Fuß zu Köln Hbf · 3 Min.“. In a vehicle a short band of the stops up to the exit: the passed one grey, the rail grey up to the vehicle, the exit bold, stops left out shown as a dotted stretch. Before getting off, the walk to the next ride and its departure. A delay that a transfer survives is „✓ Anschluss RE5 bleibt erreichbar.“ with the reason muted below, the check mark centred on the first line; left tight it is „⚠ Anschluss RE5 wird knapp.“ in `transfer`, never a check mark beside no minute to spare. A delay at the destination is said by the footer („10 Min. später“); from 10 minutes on „Andere Verbindungen“ stands where every other decision of the guidance stands: upright at the thumb directly above the band, outlined, 48 dp tall, at the start, while the notice stays under the head; across as the last row of the column above the band. Below 10 minutes it is found in „Schritte“. A ride gone for sure is struck and muted in its row, without minutes.
- **Offer:** every break ends in an offer. On the surface: „Stattdessen“ (12 sp, muted), then the offered pill with its countdown (24 sp bold; beyond half an hour a clock time) and „✓ reicht“ or „⚠ knapp“; below in muted lines where it leaves („10:30 ab Neumarkt, Gleis 1 · 2 Min. Fußweg“), what it costs („an 11:05 · 11 Min. später · dann [RB48]“; „dann“ and its pills never part: where they do not fit beside the cost they take a line of their own below it, without the dot; at the planned minute „an 10:36 · gleiche Ankunft“), what stays as planned („Bleib in der 16 bis Ebertplatz.“) and when to set off. At the thumb „Linie 18 nehmen“ and „Andere“, which opens the other connections found. While only offered, the old trip can be kept with „Alte behalten“, the offered rides are offered pills in the band and a lighter stroke on the map, and the footer shows the offered arrival muted with „mit Linie 3 · statt 10:54“, or „mit Linie 9 · gleiche Ankunft“ where it arrives at the planned minute (short „statt 10:54“ or „gleiche Ankunft“). Beyond half an hour the line below the clock time says only where („ab Köln Süd Bf, Gleis 2“), and „Losgehen spätestens 10:14 · 25 Min. Fußweg“ names the walk. A further connection under „Andere“ has the offer's whole form in the same order one size smaller: the offered pill and its countdown (`body`, 600) with „✓ reicht“ or „⚠ knapp“ within half an hour, muted where it leaves („10:39 ab Köln Hbf · 5 Min. Fußweg“, far off without the time), what it costs („an 10:55 · 19 Min. später · 1× umsteigen“), what stays as planned and when to set off, and at the right an edge button with the offer's verb („RE5 nehmen“), at least 48 dp tall; above font scale 1.3 the button stands below the facts. No direction, no vehicle type. With nothing found after a break the message says why and the buttons at the thumb are „Erneut suchen“ and „Andere Wege“, which opens the planning to the same destination from here; „Beenden“ stays in the footer. A search by hand or after a delay that finds nothing says so in its message, with two small edge buttons below it: „Erneut suchen“ and „In der Planung suchen“.
- **Footer:** fixed at the bottom edge with a hairline. The line band of the whole trip with you on it; below it the arrival (28 sp bold, one line) with one phrase under it („10 Min. später · noch 44 Min.“; by car „noch 23 Min. · 27,3 km“, by bike „noch 1 Std. 42 Min. · 29,2 km“, on foot the same; where room is short the delay alone, and the line of bike, car or walk without its distance), in one line that grows with the system font only up to 1.3, like the controls' words; it never breaks, „noch“ never stands without its number, and where the whole phrase does not fit its short form stands, which keeps what matters most (the delay; for an offer not taken „statt 10:54“, not the line). At the right the three controls, each a sign (24 dp) over its word (13 sp), at least 48 dp tall and 64 dp wide, in the same places in every state: „Beenden“ (a filled rounded square), „Ton“, „Schritte“. The line under the arrival ends at least 16 dp before the first control, so the two never read as one line; before a part of it gives way the controls move together, down to 8 dp between their words and 48 dp each. With a ride gone for sure there is no time to give: „Ankunft offen“, muted, on one line, holding the same height. At the destination „Beenden“ reads „Fertig“.
- **„Schritte“:** upright it opens above the footer; across it takes the whole column, from the status bar to the lower edge, and covers the footer while it is open, so it shows more rows than the column it covers. On a connection its course with live times, „Du bist hier“ (an ink marker, radius 14 dp, with what is next; where it wraps at the joint, the dot goes) and „Andere Verbindungen“ above it; on a street route the turns to come. Upright, handle, title, close cross and „Andere Verbindungen“ stand fixed at every font size and only the course scrolls; across title and cross stand fixed at every font size, without handle or rounded top, and „Andere Verbindungen“ is the first thing that scrolls, above the course (back closes the sheet). What scrolls fades at both ends and it opens with „Du bist hier“ in view below a whole row; across in the upper third, with the steps after it filling the column. What lies behind you keeps muted, readable words; its rail is drawn at 45 %. A ride's pill stands at the first line of its direction, as in the head.
- **Map:** on a street route it follows the arrow, tilted and turned to the heading, the arrow in the lower third between head and footer. By bike and by car it zooms so that the point of the next manoeuvre lies in the free map, no higher than 80 % of the way from the arrow to its upper edge: at the closest today's street-level zoom, at the widest the zoom that shows 1 km ahead by bike and 3 km by car (a manoeuvre farther away leaves it there). The zoom eases over 900 ms and changes only by a quarter level or more, so the map does not breathe; it closes in as the turn comes near. On foot the map keeps street level, on a whole walk as on the walks of a connection. What lies behind the arrow is `ridden`, the route ahead ink; planning shows the whole route in ink. On a connection it frames what you act on next: on the way to a stop you, the walk and the stop; on board the vehicle and the stop to get off at, from „Gleich aussteigen“ on with the first 150 m of the walk after it. While an offer is open it also frames the walk to the offered ride, the stop where it is boarded and a piece of its track in the lighter stroke (at least 48 dp); the chip at the map's edge then stands only for what still lies outside. The start is not drawn while guiding: the position marks „here“, and the walk you are on shows where you came from in grey dots until its stage is over. After a touch it follows again only via „Zur Position“. Whenever it is turned, the north needle stands (see Map marks). While guiding the map is quiet: place symbols appear only from zoom 18, stops stay.
- **Across:** head, rows, message and footer in the column, in the order of the upright screen; „Schritte“ takes the whole column. The stops in a vehicle stand one under another along the rail with their times, and the steps after the current one follow as „Danach“ rows: as many whole rows as the room holds, under a low title. What gives way when the column is too low is the Give-Way Order in Layout.

### Map marks
- **Track:** rides 6 dp in the line colour on a 10 dp halo in the surface colour, round caps. Ridden stretches and done rides the same width in `ridden`. An offered ride in its full line colour, dashed like its pill (dashes twice, gaps one and a half times the line's width, square ends), on the same halo as a ride, on the light and the dark map alike. A cancelled ride or one out of reach 3 dp in `ridden` on a 7 dp halo. A ride without a track shape a thin straight 3 dp line in its colour. Bike 6 dp solid ink. Car 8.5 dp ink on a 12 dp halo with a light 3.5 dp core, the only hollow line. In the guidance the tilted map shrinks what lies far ahead: the car's band, halo and core alike, is drawn wider (in steps of a tenth, at most twice) until it is still at least 6 dp wide at the mark of the next manoeuvre. In the guidance the bike's and car's stretch behind you is the same band in `ridden` (the car's still hollow). Walks ink dots, walked ones grey dots, a whole way on foot like the walk of a connection: while a walk is walked, the part behind you is grey; once its stage is over (waiting at the stop, on board) the walk is not drawn at all. A walk that only leads to a ride gone for sure, or on from it, is grey dots like that ride. While the next thing to do is to reach a stop, the walk is drawn from where you stand: its part still ahead, and where your position lies more than 10 m off it (or, its stage over, more than 10 m from the stop) a dotted link from you to the nearest point of what is left, or to the stop; for an offered ride not taken yet the link's dots are lighter, mixed half-way towards the surface.
- **Only what is guided:** while a guidance runs its map shows its own route, stops and destination and nothing the planning holds, neither another destination from a link nor an opened place.
- **Order:** track, stops and transfers lie below the map's names so a name keeps its letters above the line. The route's pills, the vehicle and the names of its stops lie above the map's names and take precedence over them: no symbol or name of the base map is drawn under the box of a route stop's name or of a pill, and a name of the base map keeps 8 dp from either box or is left out. No name of the base map lies on the drawn route either (band, track or walk dots, with 4 dp to spare): it takes another of its sides beside the route or is left out, in planning, the chosen trip with its inset and every guidance alike. Names beside the route stay; the head names the street you are on. Start, destination and your own position lie above everything and keep their room clear: a name or pill moves beside the dot or gives way. Where a trip ends with a ride, the destination is the stop you get off at: its dot stands at the end of the track in place of that stop's ring, and the place searched for has no second mark. A trip that ends with a walk keeps ring, walk and dot.
- **Next manoeuvre:** by bike, by car and on a whole walk in the guidance, the point of the manoeuvre the head announces carries a white dot with a 2 dp ink ring, 14 dp across, the shape a stop has on a ride. It keeps that size on the screen wherever it lies in the tilted view. One mark only; it moves on once the manoeuvre is passed and there is none for the destination, which has its own dot. No arrow is drawn on the map.
- **Stops of a ride:** boarded or left a white dot (4.5 dp radius) with a 2.5 dp ring in the line colour, ink where the colour would vanish, `ridden` for a cancelled ride and for every stop behind you, the one where the ride you are on was boarded included; stops passed on the way smaller (3.5 dp), `ridden` once the vehicle has passed them. On the map above the connection list a stop closer than 8 dp to the start has no dot of its own, nor a transfer with both its stops there a capsule: the start marks them. On a map of the whole trip (above the list and for the chosen trip) neither has a stop whose dot lies within 12 dp of your position's disc: the position marks it.
- **Names of route stops:** the stops where rides begin and end, and on board the stops on the ride, in Noto Sans with a halo, 12 sp growing with the font up to 1.3. A platform stands on a second line in the regular weight, without a separator („Köln Neumarkt“ / „Gleis 1“), in the main map and the inset. The stop you act at next is bold ink with the action below it („Aussteigen“) and is placed first: pills, vehicle and other names give way to it. A name stands whole on the free map, 16 dp from its edges, on the side of its ring that leans to the middle, never on the route: not across a walk, not across a ride (its own track included), not over another mark of the route (a stop's ring, the destination's dot, the vehicle), at every font scale; only the stop you act at next, where no other side is left, stands over another mark rather than go unnamed; never under a card or its pointer line, nor in the fade under the status bar across. Where no side fits it is left out, not cut. Where the inset shows a part of the trip, the main map names no route stop inside the inset's frame or within 24 dp of it: the card names them. This holds for the route's names, not for the base map's, which may run off the edge.
  - *Obstacles:* your position with its halo, the north needle and „Zur Position“ count as taken, each with 8 dp around it. A name takes the first side of its ring clear of them; where none is, it is not drawn and the head and the strip name the stop. Only the stop you act at next keeps its name over your halo, as you stand at it while waiting. As the position moves the name is placed again, but it changes its side at most once a second.
  - *Behind you:* a stop behind you has no name: neither the stops of stages that are over nor where the ride you are on was boarded, nor the stops it has passed.
  - *Rank:* where room is short the names are kept in this order: the stop you act at next, on board the stop where the next ride is boarded after getting off, where an offered ride is boarded, the destination, the transfers, the stops a ride only passes.
  - *Next boarding:* on board, after the stop to get off at the stop where the next ride is boarded is named, whole, where a side is free of the route and of the exit's name; where both cannot stand, the exit keeps its name and gives up its second line „Aussteigen“ first.
  - *Above the connection list:* the map shows the whole trip, so a route stop is named only where its ring lies at least 24 dp from the start, from your position and from every route stop already named; the destination is always named, the rest by rank. The chosen trip keeps its inset for this.
- **Pills on the route:** every pill sits on its own ride's track, never hanging at a stop. In planning every running ride carries its pill: the first as close past the stop where it is boarded as it may, each further one near the middle of its track. A pill begins at least 24 dp past the stop where its ride is boarded and stands only where at least 24 dp of that track besides it are on the free map; it never lies on a walk or on another ride and keeps 8 dp from a walk's dots, nor within 16 dp of the start or of the edge of your position's halo, nor within 8 dp of the north needle or „Zur Position“, nor under the inset's card or within 8 dp of its hairline; where it cannot keep that, it moves further along its own track. Otherwise it has no pill; the band in the list, the head and the departure strip carry the line. In the guidance only the ride boarded next has its pill, close past its stop, and a cancelled ride ahead its struck pill (1.15 times the size) where its thin stroke shows by itself, 16 dp clear of every running or offered ride and with none of them across it; where such a ride covers all of it, it has no pill. Two pills keep 24 dp between their boxes, as at a fork where an offered ride leaves the stop of a cancelled one: the cancelled pill moves on along its own track or is left out (the head names the ride).
- **Framing:** the next stop's name is whole in view at every font scale; the camera zooms out before the name is cut and gives the name up only below zoom 5. The vehicle or you keep 48 dp from the edges of the free map. While an offer is open the frame is not closer than the zoom at which 300 m fit the free map's shorter side, so where the offered ride goes shows. In planning, start and destination keep 24 dp for their symbols and 32 dp from the sides; a route never zooms in beyond zoom 17.
- **North needle:** wherever the map is turned more than 5° from north, in guidance and planning alike, a disc of 40 dp in `surface` with a 1 dp `edge` border stands in the upper corner of the map away from the column, 12 dp from its edges and below the head. In it a needle 24 dp long and 8 dp wide at its middle, its north half in `text`, its south half in `edge`, turned with the map so it always points north; no letter, no red. It fades in and out over 150 ms. A tap turns the map north-up and stops the following, as a finger on the map does; „Zur Position“ brings the turning back. TalkBack: „Karte nach Norden drehen“. MapLibre's own compass is off; Android Auto keeps its map without the needle.
- **Inset:** where the first or last legs of a chosen trip are too small to read (under a twentieth of the trip's longer side), they stand enlarged in a card on the map (240 × 186 dp, radius 14 dp, a 2 dp border in the surface colour, scaled to 85 or 70 % before a route name would lose its room) titled by their town („In Köln“). It names at least the stop where its first ride is boarded, whole, and a transfer where it has room: where that stop lies at the area's southern edge, the card's map keeps room below it for its name; where even that name finds no room, the card takes the next larger of its sizes (above its upright share too) before it goes without. Its area is fitted to the legs too small to read, the long ride's track may leave it at its edge; the first walk is at least 28 dp long in it, so the stop where you board stands clear of your position's halo with its ring and its name: where all its legs fitted in leave the walk shorter, the area closes in around the walk and the rides run off the card. A card whose map keeps less than 48 dp between title and bottom, or that cannot name that stop in any of its sizes, is not drawn. An ink frame (1.5 dp) on the map marks the area and an ink hairline of the same width joins card and frame, from the card's corner nearest the area whose line keeps 24 dp from the route and its pills but over its last 48 dp, where it comes to what it points at, and does not run back across the card (the nearest corner where none does), so it reads as no line of the route; a frame whose longer side would be under 24 dp, or that does not lie whole on the free map, is not drawn, and the hairline then ends at the edge of your position's halo. Neither frame nor hairline is drawn beyond the free map, over the bars around it. The card takes the corner farthest from the route that covers neither the destination nor a pill, leaves every end name a side clear of card and line and stays off the frame. Where no corner does all three it may overlap the frame, then give up the names' side; only where every corner would cover the destination or a pill is there no card. The card's map keeps its points, your position's halo included, below the title, and draws no names of cities, towns or suburbs: the title names the place.
- **Stops on the map:** from zoom 14 a small yellow dot (which gives way to every name and pill rather than show through it), from zoom 16 the H (22 dp) with the name beside it; on the start map the stops within about five minutes on foot (400 m) of a precise position already from zoom 14 as H with name. One H per stop: masts of the same name within 250 m, and poles named after their bay („Hauptbahnhof A1“), stand under the shared name. Once a destination is chosen the stops step back to dots, so the route is the only thing in colour. While a guidance runs the dots and H of the stops are `ridden`, the H's glyph in the surface colour; on the idle map, in the search and in the stop view they keep their sign's colours. There is no ring around the position.
- **Position:** ink dot (9 dp radius, 3 dp surface border) with a 20 dp halo at 20 %; imprecise, an ink area at 12 % instead of a sharp dot.
- **Under the status bar:** where the map runs under it across, a strip in `surface` as high as the bar, fading out over 16 dp below it.

### Website and Android Auto
- **Website:** the same palette as `var(--…)`, the same font from our own origin, the same map style, the same components (switch, row, band, vertical band with capsule). A planned walk stands there like the bicycle route: duration, distance and arrival, below them „Zeit ohne Steigungen“, then the steps with stairs named as in the app. Radii are 12 px for fields and boxes and fully round for buttons and pills. The website does not guide, so there is no guidance head or footer there. It still shows the look before the rework in a few places (green „pünktlich“ through `--live`, the trip head in the line colour, the shown row tinted in `--track`; its palette still carries `--live` and lacks `ridden`, `on-banner-outline` and `alarm-on-banner`) and is to follow the rules here; new work on the web follows this file, not those remains.
- **Android Auto:** the same map style and palette. Track 8 wide with a 12 border, destination as an ink dot, the car as a dot (10 dp radius) or an arrow half again as large as on the phone. Stops are hidden and place symbols appear only from zoom 18 (the same threshold as in the guidance on the phone), so road and route speak alone. While the car's display shows a car guidance, the phone does not keep its screen on and goes dark after its own time; once the car no longer shows it, the open guidance keeps the screen on again until the arrival. Bicycle, walking and transit guidance keep it on with a car connected too, because the car then shows only a message.

## Do's and Don'ts

### Do:
- **Do** give line colour only to a ride of the trip that is ahead or running, and show it the same everywhere: pill, rail, track, head in the vehicle.
- **Do** name a line with the one pill and pick its state from the six; a line outside the trip is neutral.
- **Do** say a state with a sign and a word in ink, and keep „pünktlich“ muted.
- **Do** end every break in an offer: „Stattdessen“, the offered ride, and at the thumb „… nehmen“ beside „Andere“; with nothing found after a break „Erneut suchen“ beside „Andere Wege“.
- **Do** plan exactly one filled ink button per screen, fixed at the bottom edge or at the thumb.
- **Do** use colours only through the palette and check every surface in light and dark.
- **Do** separate surfaces with tone and hairline: `line` between rows, `edge` around a surface on the map, `control` around everything you tap.
- **Do** build every screen for font scales 1.0, 1.3 and 2.0, upright and across, and decide which part gives way first when room runs out. Across at 2.0 it is enough that everything can be reached by scrolling.
- **Do** keep the column across in the order of the upright screen, with the guidance footer (arrival, „Beenden“, „Ton“, „Schritte“, and the band above them while it has room) in every state.
- **Do** show a row, a block, a route stop's name and a pill whole or not at all, and end a cut list in the 24 dp fade.
- **Do** let start and destination give way above the keyboard across in their order (labels, then the field not typed in), never pan the column under the status bar.
- **Do** join facts with „ · “ through `JoinedText`, and keep a number with its unit.
- **Do** measure fixed columns in the actual font and keep placeholders at full row height, so nothing jumps.
- **Do** keep the next stop's name whole in the map of the guidance, and every card on the map clear of route names, destination and pills.
- **Do** set line numbers in Barlow Semi Condensed Bold and all figures as tabular figures.
- **Do** draw new icons as lines on the 24 grid with a 2-unit stroke and round caps in `Glyphs.kt`.

### Don't:
- **Don't** introduce a brand colour or a colourful accent for buttons, links or headings.
- **Don't** put a head, a surface or a pill in a line colour for a ride that is not yours, not yet taken or already behind you.
- **Don't** write a state in green or red text. Red is the sign in the head of a break and what stops a plan; „Beenden“ is not red.
- **Don't** write a ride's delay as „+4 Min.“; say „4 Min. später“.
- **Don't** fill a second part of a screen in ink beside its one button: the selected mode field is a frame.
- **Don't** let a line begin or end with „·“, and don't break „Gleis 2“ or „in 6 Min.“.
- **Don't** reduce „Beenden“, „Ton“ or „Schritte“ to bare signs, or drop the verb from „18 nehmen“, at any font scale.
- **Don't** let an offer scroll, or hide its buttons, the arrival or the footer's controls.
- **Don't** use shadows, gradients as surfaces or blur; a fade only where more lies beyond it.
- **Don't** dash anything on the map, draw a ring around the position, or put a pill on a leg that is not its own.
- **Don't** cut a route stop's name at the edge of the map or under a card; leave it out.
- **Don't** build lists as cards with radius and border.
- **Don't** cover the map with a surface or hide the answer in a sheet that has to be pulled up first.
- **Don't** make place symbols or map areas colourful: the map stays close to grey.
- **Don't** load fonts, icons, images or styles from third-party servers; on the web also no inline scripts and inline styles.
