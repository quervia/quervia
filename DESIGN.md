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
  live: "#0a6b35"
  warn: "#b42318"
  warn-surface: "#fbeceb"
  transfer: "#8a4b00"
  transfer-surface: "#fff1dc"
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
  live-dark: "#6fd49a"
  warn-dark: "#ff8a7a"
  warn-surface-dark: "#3a2220"
  transfer-dark: "#f5b25a"
  transfer-surface-dark: "#33281a"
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
    lineHeight: 1.5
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
    lineHeight: 1.43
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
    lineHeight: 1.33
    letterSpacing: "0px"
    fontFeature: "tnum"
  line-number:
    fontFamily: "Barlow Semi Condensed, Barlow, system-ui, sans-serif"
    fontSize: "13px"
    fontWeight: 700
    letterSpacing: "0px"
  line-badge:
    fontFamily: "Barlow Semi Condensed, Barlow, system-ui, sans-serif"
    fontSize: "14px"
    fontWeight: 700
    letterSpacing: "0px"
rounded:
  badge: "6px"
  field: "12px"
  here: "14px"
  notice: "18px"
  chip: "20px"
  sheet: "24px"
  button: "26px"
  pill: "999px"
spacing:
  band-gap: "3px"
  xs: "4px"
  sm: "8px"
  md: "12px"
  lg: "16px"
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
  button-edge:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.text}"
    rounded: "{rounded.chip}"
    padding: "0 14px"
    height: "40px"
  button-round:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.text}"
    rounded: "{rounded.pill}"
    size: "48px"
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
    backgroundColor: "{colors.accent}"
    textColor: "{colors.on-accent}"
    rounded: "{rounded.field}"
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
  connection-row-shown:
    backgroundColor: "{colors.track}"
    textColor: "{colors.text}"
    padding: "10px 16px 12px"
  line-pill:
    backgroundColor: "{colors.line-tram}"
    textColor: "#ffffff"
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
  line-badge:
    backgroundColor: "{colors.line-tram}"
    textColor: "#ffffff"
    typography: "{typography.line-badge}"
    rounded: "{rounded.badge}"
    padding: "3px 7px"
    height: "24px"
  trip-head:
    backgroundColor: "{colors.line-tram}"
    textColor: "#ffffff"
    padding: "12px 16px 14px"
  guidance-head:
    backgroundColor: "{colors.banner}"
    textColor: "#ffffff"
    typography: "{typography.display}"
    padding: "12px 16px 14px"
  guidance-row:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.text}"
    padding: "8px 16px"
    height: "40px"
  guidance-row-transfer:
    backgroundColor: "{colors.transfer-surface}"
    textColor: "{colors.transfer}"
    padding: "8px 16px"
    height: "40px"
  guidance-message-certain:
    backgroundColor: "{colors.warn-surface}"
    textColor: "{colors.warn}"
    typography: "{typography.title}"
  here-marker:
    backgroundColor: "{colors.accent}"
    textColor: "{colors.on-accent}"
    rounded: "{rounded.here}"
    padding: "6px 10px"
  notice-panel:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.text}"
    rounded: "{rounded.notice}"
  timeline-sheet:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.text}"
    rounded: "{rounded.sheet}"
---

# Design System: Quervia

<!-- Read from the shipped state on 02.12.2026 with `/impeccable document`. This file fully replaces the inventory of the old look (green accent, system font) from 01.12.2026. The values come from `app/src/main/java/de/quervia/app/ui/Theme.kt` and `LineColors.kt`, for the website from `web/src/theme.css`. All px values in the front matter are dp or sp in the app. Colours ending in `-dark` are the dark counterparts of the same role. The map colours live only in the Kotlin code (`WorldStyle.kt`) and in the `web/src/generated/map-style.json` generated from it, so they are listed in the text. Checked against the released state (main d0e74d4) on 03.12.2026: type steps, landscape column, landscape guidance, cancelled trip, map. Quoted UI texts („…“) are the app's German wording. -->

## Overview

**Creative North Star: "The transit network map that only takes on colour once you ride"**

Quervia looks like the network map at a stop: map grey, white surfaces, ink. There is no brand colour. Colour belongs only to what runs. Until a route is chosen the map stays quiet and shows only your own position, the ring for five minutes on foot and the stops inside it as a yellow sign with a green H. Only the chosen connection brings its line colours, and it brings them the same everywhere: as a band in the list, as a rail in the itinerary, as a track on the map and as the head of the guidance.

Surfaces do not lie on top of the map, they stand next to it. A bar at the top, the list or panel at the bottom and the switch for the three modes under the thumb. The map gets the space in between and is never covered by a surface. Layers differ by tone and a hairline, never by a shadow.

The mood is plain and dependable like a printed timetable. Times are bold and in tabular figures, one under the other; line numbers in the narrow bold face of the signs. Whatever does not run and reports nothing stays ink or grey.

**Key Characteristics:**
- No brand accent: `accent` is the ink the controls are drawn in.
- Colour only for lines, the stop H and three states (on time, disruption, transfer).
- The same connection looks the same in the list, itinerary, map and guidance.
- Rows with hairlines instead of cards, surfaces without shadows.
- Barlow for everything, Barlow Semi Condensed for line numbers, tabular figures everywhere.
- The map sits next to the surfaces: between them in portrait, right of a column in landscape.
- Light and dark are equal; the line colours stay the same in both.

## Colors

Map grey, white and ink; added to them only the line colours, the yellow and green of the stop sign and three state colours.

### Primary
- **Ink** (`accent`, `text`, dark `accent-dark`): the colour of every control. It carries the main button „Begleiten“, the selected field in the mode switch, text buttons, focus and cursor, your own position and its arrow, the bike track and the walking path. `on-accent` goes on top of it. In the dark theme the pair inverts: light ink, dark text.
- **Head** (`banner`, dark `banner-dark`): the surface of the head when no line colours it, that is on foot and by bike in the guidance and above a trip without a vehicle. In light it is ink, in dark a muted grey so it does not glare at night. Text on it is always white.

### Secondary
- **Line colours**: where the timetable data supplies a colour, it applies. Otherwise one colour per vehicle type, each legible with white text: long distance `line-long-distance`, S-Bahn `line-suburban`, other rail `line-rail`, U-Bahn `line-subway`, tram `line-tram`, bus `line-bus`, ferry `line-ferry`, everything else `line-other`. Text on a line colour is white or ink, whichever contrasts better, and keeps 4.5:1.
- **Stop H** (`stop-disc`, `stop-glyph`): yellow disc with green border and green H on the map. The same by day and night, like the sign itself.

### Tertiary
- **On-time green** (`live`): „pünktlich“ in the list, itinerary and guidance, and the dot in front of the live notice.
- **Warning red** (`warn` on `warn-surface`): delay, cancellation, disrupted guidance, expired timetable. As a surface only behind a failed plan and behind a guidance disruption that is certain (trip cancelled or missed).
- **Transfer amber** (`transfer` on `transfer-surface`): the tight or endangered transfer and the transfer row of the guidance.

### Neutral
- **Map grey** (`ground`): the ground of the map and the background behind everything.
- **Surface** (`surface`): bars, lists, panels, the column. The same colour outlines track, position and stops on the map.
- **Muted** (`muted`): secondary details, notes, sources, unselected fields, past stops.
- **Line** (`line`): the hairline between rows and under bars (1 dp), the handle of the itinerary.
- **Edge** (`edge`): the outline of a surface that does sit on the map (notice, itinerary), and the fine border around a very light line colour.
- **Control edge** (`control`): the border of everything you tap that is not filled: switch fields, saved places, chips, outlined buttons, round buttons. At least 3:1 against the surface, unlike `line` and `edge`, which only structure.
- **Track** (`track`): the quiet tint of the row whose connection the map strip shows, and the track of the progress indicator.
- **Walk grey** (`walk`): the dot in front of the notice „keine Live-Daten“.

### Map
The map stays close to grey (`WorldStyle.kt`): ground like `ground`, buildings #dddfd9, roads almost white (#fdfdfc, main roads #fafaf6 with edge #c6c9c3), water #b8d2e1, parks #dde6d5, forest #e0e6d9. Place names are ink with a white halo, in Noto Sans. Place symbols all share the same grey (#737980, name #4f555c); the symbol tells the kind, not the colour. Blue names belong to water that is visible as an area; a fountain's name appears only from zoom 17 and in the grey of place names. For night every colour is replaced one by one with its dark counterpart (`NIGHT`). The website uses the same style, generated from the app.

### Named Rules
**The Riding-Colour Rule.** Only what runs is colourful: a line in its colour. Add the stop H and the three states. A button, a heading or a decorative surface is never colourful.

**The Edge Rule.** A line colour that would disappear on the surface gets a fine border in `edge`: light ones below 3:1 against white, dark ones below 1.5:1 against `surface-dark`. As a rail or stop it is then drawn in ink.

**The State-Beside-Line Rule.** There is no red on a line colour: there it would just be another line colour. In a coloured head a delay is bold, not red. Red, amber and green stand on the surface, in a row of their own.

**The Two-Themes Rule.** Every role has a light and a dark counterpart. Colours come only from the palette (`Quervia.colors` in the app, `var(--…)` on the web), never as a fixed value in a component. Exceptions are the line colours from the data and the stop H.

## Typography

**Display Font:** Barlow (shipped with the app, served from our own origin on the web; fallback `system-ui`)
**Body Font:** Barlow, weights 400, 500, 600, 700
**Label/Mono Font:** Barlow Semi Condensed Bold, only for line numbers
**Map labels:** Noto Sans, shipped with the app as glyphs

**Character:** The type of traffic signs: narrow, clear, with figures that line up. Expression comes from weight and size, not from a second typeface.

### Hierarchy
The steps are named as in `Theme.kt` (`Quervia.type`). A step brings face and size; the component sets the weight.
- **Display** (`display`, 700, 36 sp; `displayWide`, 45 sp, in the landscape column where it fits on one line): the one figure that matters now. Duration of the bike or car route, in the guidance head the distance to the turn, „in 4 Min.“, „Noch 3 Halte“, „Jetzt aussteigen“.
- **Headline** (`headline`, 700, 28 sp with 30 sp line height; `headlineSmall`, 24 sp): arrival time in the guidance footer and „Ziel erreicht“ (28 sp), the times in the head of the chosen trip (24 sp).
- **Place name** (`placeName`, 700, 22 sp with 26 sp line height): the name of a place on its panel.
- **Time** (`time`, 18 sp): departure and arrival of a connection in the list (700); the line under the big figure in the guidance head (500); „Verlauf“; „Ankunft offen“ in the footer (600, muted).
- **Title** (`title`, 16 sp): labels of the big buttons, „Früher“ and „Später“ (600), stop and time in the itinerary (time 600, line height 22 sp), the message of a certain disruption in the guidance (600). The destination in the top bar has the same size through the Material role.
- **Body** (`body`, 15 sp, 400 to 700): guidance rows (500), place names in search (600), the first line in the trip head (600), the message of a merely likely disruption (600). Distance and arrival under the duration on the panel are 16 sp, muted, through the Material role.
- **Body small** (`bodySmall`, 14 sp): the working size for dense content. Duration at the right of a row (600), „pünktlich“ and „+12 Min.“ (700), chips (500), small buttons (600), „noch 12 Min.“.
- **Note** (`note`, 13 sp): notes and warnings under a row, list headings, kind and distance of a search result.
- **Label** (`label`, 12 sp): sources and timetable date, the names in the short stop band. The word in a switch field („Bahn“, 600, muted) above its duration (14 sp, 700) and „von Mein Standort“ have this size through the Material roles. The attribution on the map, at 10 sp, is the smallest type and the only size set in place.
- **Line number** (`lineNumber`, Barlow Semi Condensed 700, 13 sp; `lineBadge`, 14 sp in the badge): the number of a line on its colour.

### Named Rules
**The Tabular-Figures Rule.** Figures have equal width everywhere (`tnum`), because times line up in lists. Letter spacing is 0 everywhere.

**The Sign Rule.** Barlow Semi Condensed appears only on a line colour or the bike pill. No body text, no heading, no button.

**The Grow-Along Rule.** Sizes are sp in the app and rem on the web. Fixed columns for times and „pünktlich“ are measured in the actual font, not set in sp or dp, because Android does not scale large text linearly. Up to font scale 1.3 everything wraps or scrolls; nothing is clipped. Short words in bars, the labels under the footer's „Beenden“, „Ton“ and „Schritte“ and the attribution on the map, grow only up to 1.3, as the system's own bars do; they never give way to a bare sign. Where the attribution does not fit the map in one line, or would cover a tenth of it, an „i“ opens it instead.

**The No-Dot-At-Line-Start Rule.** Parts of a row are separated by „ · “. The space before the dot never breaks, so no line starts with a separator dot. „Gleis 2“, „in 6 Min.“, „+1 Min.“ and „1 Umstieg“ do not break internally either.

Current state: the steps are named styles in `Theme.kt` (`Quervia.type`: `display`, `displayWide`, `headline`, `headlineSmall`, `placeName` for the name on the panel at 22 sp, `time`, `title`, `body`, `bodySmall` for 14 sp, `note` for 13 sp, `label`, `lineNumber`, `lineBadge`). Bars, panel, switch and the waiting states in the guidance head read the Material roles, which `Theme.kt` also sets to Barlow. A size set in place remains only in the map attribution; `TypeStepsTest` enforces this.

## Layout

In portrait the parts stack and share the height instead of overlapping:

- **Top** a bar on `surface`, at least 64 dp, with a hairline below. At start the search „Wohin?“ with a magnifier. After choosing a destination, in the same place: back, the destination with „von …“ under it, star, swap.
- **In between** the map. At start and for bike and car it takes the whole free height. For bus and rail the list leads, and the map is a 160 dp strip above it. Above the chosen trip it gets about 40 % of the height.
- **Below** the answer: the list of connections, or for bike and car a panel with duration, distance, arrival and „Begleiten“ (at most 55 % of the height).
- **At the very bottom** the switch with three fields, Bahn, Rad, Auto, each with its duration. At start its place holds the row of saved places in the same form.
- **On the map** sits very little: „Zur Position“ at the bottom right (16 dp from the edge), the attribution at the bottom left, at start one row of chips.

In landscape and on wide screens (window width from 600 dp) everything stands in a 360 dp column on the left with a vertical hairline, and the map on the right keeps the full height. The column has the same structure as the phone in portrait: bar, content, switch. Only search opens across the full width. Height is scarce in the column, so there: the top bar has exactly two lines at every font size, the destination and under it „von … · state“ of the place; there is no separate row for the place, an „i“ before the star opens it. The row with time, „Nur Nahverkehr“ and „Früher“ stays one row and moves up close under the bar. The landscape promise: two whole connections and the third cut off, so you see there is more. On a low screen without a column the map strip shrinks to 96 dp and the panel to a quarter of the height.

Guidance has the same three zones: head at the top, rows below it, footer at the bottom, the map in between. In landscape head, rows and footer stand in the column, and the rows scroll between head and footer. Head and footer are measured first and up to font scale 1.3 are always whole; a message sits fixed under the head and never pushes the footer off screen. Whatever has no room in between gives way completely: no row stays half visible.

Spacing: 16 dp to the edge, in rows 10 dp top and 12 dp bottom, 8 dp between neighbours, 6 dp between the switch fields, 3 dp between the pieces of a line band. Touch targets are at least 44 dp tall, fields and round buttons 48 dp, the main buttons 52 dp. A row that loads later (Rad + Bahn) keeps its place at full height so the list does not jump. Whatever expands on tap („Hinweise“) scrolls itself into view, in landscape too, in the low panel.

The web has the same structure: from 700 px a fixed column on the left (23.75 rem, at most half the width) with the map next to it; below that, like the app in portrait, a bar at the top, content and switch at the bottom, and a 160 px map strip above the connections.

## Elevation & Depth

There are no shadows, neither in the app nor on the web. Depth has only two means: tone (map grey against white surface, `track` for the shown row) and line. A surface at the screen edge is separated by a hairline in `line` from what borders it. A surface that does sit on the map gets a 1 dp outline in `edge`. A control on the map gets its border in `control`.

### Named Rules
**The Tone-and-Hairline Rule.** Layers separate by tone and a 1 dp line. A shadow, a gradient as a surface or a blur never appears. The only fade is the fade-out of a row that scrolls on sideways (the chips before „Früher“, 24 dp): it shows that there is more and does not separate layers. MapLibre's zoom buttons on the web are set to `box-shadow: none` for this reason.

**The Beside-Not-Over Rule.** Content gets its own zone next to the map. On the map sit only the „Zur Position“ button, the attribution, the chips at start and a short notice.

## Shapes

Two shapes carry the system. What runs is a pill with fully round ends: the piece in the line band, the number in the head. What you tap is either a field with 12 dp radius and border (switch, saved places) or a button with fully round ends (main button 26 dp at 52 dp height, chips and small buttons 20 dp at 40 to 44 dp, round buttons 48 and 52 dp). Bars, rows, heads and the guidance rows are square and span the full width.

Rounded surfaces are the exception: the notice on the map (18 dp), the „Du bist hier“ marker (14 dp), the line badge and the attribution (6 dp), the itinerary in the guidance (24 dp at the top, with a 36 × 4 dp handle).

Icons are our own line drawings on a 24 grid with a stroke of 2 units and round caps and joins (`Glyphs.kt`), without fill. Only a favourite's star is filled. The app loads no icon font and no icon library. The map's place symbols sit on the same grid.

### Named Rules
**The Band Rule.** A ride is a pill or a bar in its line colour, a bike leg the same in ink, a walk a row of round ink dots. This holds in the list band, in the itinerary rail (6 dp bar) and on the map (track 6 wide with a surface-colour border 10 wide, walk dashed 4 wide).

**The Stop Rule.** A stop is a white dot with a ring: in the line colour on the map, in ink in the itinerary. A transfer is a white capsule with an ink border around the arrival stop and the departure stop, on the map as in the itinerary.

**The Ring-and-Dot Rule.** The start is a hollow ring, the destination a filled dot, in the input fields as on the map and on the web.

**The Arrow Rule.** Your own position is an ink dot with a surface-colour border and a translucent halo. As soon as there is a heading it becomes an arrow in the same colour with the same border, flat on the map and turned to the heading.

**The Gone Rule.** Whatever no longer runs is struck through and dimmed to 45 % (`GONE_ALPHA`): a cancelled connection in the list, in the guidance the certainly cancelled or missed ride and everything after it, the same in the band, the departure row and on the map.

## Components

### Buttons
One filled button per surface, everything else has only a border.
- **Shape:** fully round ends (26 dp at a height of at least 52 dp).
- **Primary:** ink with `on-accent`, full width, 20 dp icon and 16 sp semibold label („Begleiten“, „Route hierhin“). It sits at the bottom edge of its surface, set off by a hairline. In the column beside the map at font scales above 1.3, with the start and destination fields open, „Begleiten“ scrolls with the route instead.
- **Outlined:** surface with a 1 dp border in `control`, text in ink („Verbindungen aktualisieren“, „Route neu berechnen“).
- **Edge:** the small form next to a message, 40 dp tall, radius 20 dp, 14 sp semibold („Andere Verbindungen“, „Erneut suchen“). Several stand side by side where they fit, otherwise stacked at full width.
- **Text:** ink only, 16 sp semibold, for secondary paths („Früher“, „Später“, „Übernehmen“). „Hinweise“ is muted and expands sources and data dates; once expanded they scroll into view.
- **Round:** circle with a 1 dp border in `control`, 48 dp in the guidance footer, 52 dp on the map and next to „Route hierhin“. When switched on (itinerary open), border and icon turn ink.
- **End:** an outlined button like the others (48 dp tall, radius 24 dp), not red. Ending is not a danger.
- **Focus (web):** everywhere a visible 2 px ink outline with 2 px offset; `:hover` tints in `track`.

### Chips
- **Style:** surface with a `control` border, radius 20 dp, at least 44 dp tall, 16 dp icon in ink, 14 sp medium text. As suggestions at start („Mein Standort als Start“, favourites) and as time choice („Ab jetzt“ with a down arrow). In the landscape column the time choice and „Nur Nahverkehr“ share one row that scrolls sideways and fades out before „Früher“; „Früher“ stays on the right.
- **State:** „Nur Nahverkehr“ has the same shape and shows a check mark when on; on the web also an ink border on `track`.

### Mode switch
Three equally wide fields at the bottom edge on a bar with a hairline (10 dp inside, 6 dp gap). Each field: radius 12 dp, at least 48 dp tall, border in `control`, the word on top (12 sp, 600, muted), the duration below (14 sp, 700). The selected field is solid ink with `on-accent`. Until the answer arrives it shows „…“, without a route „–“; durations may appear one after another. The saved places at start have the same form, each at most 160 dp wide, in a row that scrolls sideways.

### Cards / Containers
- **Bar:** square, `surface`, full width, hairline towards the map. Top at least 64 dp. Line 1 the destination (16 sp semibold), line 2 „von …“ (12 sp, muted). In the column the place's state follows after „ · “ („Geöffnet“ in `live`, „Bei Ankunft geschlossen“ in `warn`, semibold) and always stays whole; when space is tight the start first loses its precision, then is shortened with „…“. On the right „i“ (only in the column, for a place), star, swap.
- **Row instead of card:** connections, search results, saved places and guidance rows are full-width rows separated by hairlines. In search the line starts where the text starts (52 dp).
- **Notice on the map:** surface, radius 18 dp, outline in `edge`, 13 sp text, „OK“ on the right.
- **Failed plan:** `warn-surface`, radius 16 dp, 16 dp inside, text in `warn`, below it exactly the one action that makes the next attempt succeed.
- **Itinerary in the guidance:** the only sheet. Top rounded 24 dp, outline in `edge`, handle, „Verlauf“ and a close cross, at most 55 % of the height.

### Inputs / Fields
- **Style:** no border and no underline in the top bar; the label floats up („Wohin?“, „Start“, „Ziel · Suche oder Karte“). In front a ring for the start or a dot for the destination (12 dp), at the end the magnifier. A hairline between the two fields.
- **Focus:** label, cursor and handle turn ink; search opens as a list over the map.
- **Empty:** placeholder „Adresse, Ort oder Haltestelle“; the magnifier is greyed out until there are two characters.
- **Above a place view:** the field is empty („Wohin?“), even after a search. The name appears once, on the panel. Back brings search back with its results.
- **Web:** fields with a `control` border and 12 px radius where they are not in the bar.

### Navigation
There is no tab bar and no menu. The switch under the thumb changes modes. Back closes layer by layer: place view, search, fields, trip, planning, only then the app. The back arrow always sits at the left of the top bar.

### Connection row and line band
The row: top left the times (18 sp bold), right the duration (14 sp semibold); below the line band and on the right in a fixed column „pünktlich“ in `live` or „+12 Min.“ in `warn` (14 sp bold). Below, when needed, a 13 sp bold warning: cancellation in `warn`, endangered connection in `transfer`. A cancelled connection is struck through, its pills dimmed to 45 %. The row the map strip shows lies on `track`.

The band: each ride a pill in its line colour with its number (at least 22 dp tall, 8 dp inside), a bike leg an ink pill „Rad“, a walk round ink dots (2.6 dp). Each piece is as wide as its share of the time, a pill never narrower than its number, a walk never narrower than 10 dp, 3 dp between them. As soon as one row has live data, all keep the right column so every band ends at the same place. In the guidance the same band carries an ink dot with a white ring (16 dp) where you are.

### Chosen trip
Under the map a head in the colour of the first line, square, 16 dp inside: the times (24 sp bold), the duration on the right (18 sp bold), below „line · direction“ (15 sp semibold, at most three lines in portrait, two in the column) and a line that starts with boarding: „ab … · 1 Umstieg · pünktlich“ (14 sp). No line of the head starts with a separator dot. Without a vehicle the head is `banner`. Below it the itinerary as a vertical band: on the left the times in a measured column, in the middle the rail (28 dp wide, 6 dp bar, stop radius 6 dp, transfer capsule), on the right stop, platform and punctuality, the line as the same pill as in the band, intermediate stops expandable behind „3 Halte“. A tight transfer shows as an amber badge (radius 6 dp). „Begleiten“ sits fixed at the bottom. In landscape and at large font sizes the head scrolls with the band.

### Guidance
- **Head:** square across the full width, up under the status bar. On foot and by bike in `banner` with an icon (40 dp): the turn, on the walk to the stop a walking person, on the bike the bicycle; in a vehicle in the line colour without an icon, because colour and number say enough. Large is the one thing that matters now, below it in 18 sp, 500 the where and when, in a vehicle preceded by the line number as a pill in inverted colours. Under a very light line colour an edge in `edge`.
- **Rows:** directly under the head, on the surface, at least 40 dp, 16 × 8 dp inside, each with a hairline. What comes next („Dann … nach 200 m“, departure with pill and punctuality), in a vehicle a short band of the next stops up to the exit (past ones filled and dimmed to 55 %, exit bold), before getting off the transfer row on `transfer-surface`. A ride that is certainly cancelled or missed is struck through and dimmed in its row, without minutes and without punctuality; its transfer then sits on the surface, no longer in amber.
- **Problems:** what is certain (ride cancelled, connection missed) is a break: it stands in the head with the red warning sign, the only place where red marks text. What is only likely (delay at the destination, tight connection) is a row of its own under the head, on the surface in ink, 15 sp semibold, with „Andere Verbindungen“ next to it at the row's end; where both do not fit side by side, a delay's button stands below it, a problem's above font scale 1.3.
- **Footer:** fixed at the bottom with a hairline. Above everything the line band of the whole connection with the position dot, below on the left the arrival (28 sp bold) with „noch 12 Min.“ (14 sp, muted; a single word such as „angekommen“ takes 13 or 12 sp rather than break), on the right the round buttons (itinerary, recalculate, sound) and „Beenden“, 8 dp apart. When space runs out the buttons wrap below the arrival. While a message offers its own „Neu berechnen“, the footer drops its own: the action appears once. When a ride is certainly gone, „Ankunft offen“ (18 sp semibold, muted, two lines) replaces the arrival until a new connection is taken over, and in the band that ride is struck through and everything after it dimmed.
- **Map:** follows the arrow, tilted and turned to the heading; the arrow sits in the lower third between head and footer. After a touch it follows again only via „Zur Position“. While guiding the map is quiet: place symbols appear only from zoom 18, stops stay.
- **Landscape:** head, rows and footer in the column. A message sits fixed under the head, outside the scrolling rows; only if it alone is taller than its space does it scroll within itself. When space is tight the line band in the footer gives way first if that lets the first row stand whole, otherwise that row; arrival and „Beenden“ always stay. The stops in a vehicle stand there one under another along the rail with their times; if not all fit, the past stop goes first, then the middle ones fold into „4 weitere Halte“ so the next stop and the exit stay visible. A stop row stands whole between head (or message) and footer or not at all: with little space the stops in between go first, then the next stop, last the exit; the head names exit and time anyway. Above font scale 1.3 the head first tightens, except for an offer, and stays tight until the column changes; a late departure at the stop leaves out „statt 10:24“ beside „5 Min. später“. Then the band goes for a message before the head's second line (turn, stop, direction and platform) does. For an open offer, and for any message under a break, the head's second line goes first and the band last; the offer then keeps its first row and its departure, without „Bleib in …“ and „Losgehen spätestens …“. Where the head keeps one line, the line's pill stands in it at the stop, in the vehicle and in a break, so it says which ride it means; on a walk only the distance is left.

### Map marks
Track: 6 wide, in a vehicle in the line colour, by bike and car in ink, with a surface-colour border (10 wide) and round caps; walks dashed in ink (4 wide). Track, stops and transfers lie below the map's labels so a name keeps its letters above the line. Start, destination and your own position lie above everything and keep 12 dp around their centre clear: a place name moves beside the dot or gives way instead of being cut by it. In the guidance a certainly cancelled ride and everything after it are at 45 % opacity, as in the line band; the way before it stays full. Stops of a ride: white dot with a ring in the line colour. Stops: from zoom 14 a small yellow dot, from zoom 16 the H (22 dp) with the name beside it; those within walking distance already from zoom 14. One H per stop: poles named after their bay („Hauptbahnhof A1“) stand under the shared name. Five-minute ring: 1.5 wide in ink at 35 % opacity, labelled „5 Min.“. Imprecise position: an ink area at 12 % instead of a sharp dot.

### Website and Android Auto
- **Website:** the same palette as `var(--…)`, the same font from our own origin, the same map style, the same components (switch, row, band, trip head, vertical band with capsule). Radii are 12 px for fields and boxes and fully round for buttons and pills. The website does not guide, so there is no guidance head or footer there.
- **Android Auto:** the same map style and palette. Track 8 wide with a 12 border, destination as an ink dot, the car as a dot or an arrow, half again as large as on the phone. Stops are hidden and place symbols appear only from zoom 18 (the same threshold as in the guidance on the phone), so road and route speak alone.

## Do's and Don'ts

### Do:
- **Do** give colour only to what runs, and show it the same everywhere: band, rail, track, head.
- **Do** use colours only through the palette and check every surface in light and dark.
- **Do** separate surfaces with tone and hairline: `line` between rows, `edge` around a surface on the map, `control` around everything you tap.
- **Do** give a very light or very dark line colour the fine edge and choose its text by the better contrast.
- **Do** place new content as a row, as a zone next to the map, or in the column in landscape.
- **Do** plan exactly one filled ink button per surface, fixed at the bottom edge.
- **Do** put problems in the guidance in their own row under the head, with the one action next to them, or below them where both do not fit.
- **Do** set line numbers in Barlow Semi Condensed Bold and all figures as tabular figures.
- **Do** measure fixed columns in the actual font and keep placeholders at full row height, so nothing jumps and nothing is clipped up to font scale 1.3.
- **Do** show every row whole or not at all in landscape, and up to font scale 1.3 the guidance head and footer always whole.
- **Do** strike through and dim to 45 % whatever no longer runs, the same in band, row and map.
- **Do** use a non-breaking space before a separator dot and in „Gleis 2“ or „in 6 Min.“.
- **Do** draw new icons as lines on the 24 grid with a 2-unit stroke and round caps in `Glyphs.kt`.

### Don't:
- **Don't** introduce a brand colour or a colourful accent for buttons, links or headings.
- **Don't** use shadows, gradients as surfaces or blur.
- **Don't** put red, amber or on-time green on a line colour or use them for anything other than their state. „Beenden“ is not red.
- **Don't** write a disruption into the guidance head or show an arrival time that no longer exists.
- **Don't** build lists as cards with radius and border.
- **Don't** cover the map with a surface or hide the answer in a sheet that has to be pulled up first.
- **Don't** make place symbols or map areas colourful: the map stays close to grey.
- **Don't** load fonts, icons, images or styles from third-party servers; on the web also no inline scripts and inline styles.
