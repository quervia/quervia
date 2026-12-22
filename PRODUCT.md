# Product

<!-- impeccable:product-schema 1 -->

Product knowledge for design work on Quervia, created with `/impeccable init` on 01.12.2026. This file records what is settled about the product, not how it looks: colours, type and components belong in `DESIGN.md`. It covers the Android app and Android Auto. The website has its own short file in [web/PRODUCT.md](web/PRODUCT.md), which points here. Quoted UI texts („…“) are the app's German wording.

## Platform

android

## Users

Confirmed on 01.12.2026.

People in Germany who make their everyday trips by bike, bus and train. Ordinary phone users, not tinkerers: whoever opens Quervia wants to know how to get from A to B now or at a given time, and to be guided on the way.

Typical situation: on the move, one hand on the phone, or the phone on the handlebar. On buses and trains the phone is often in a pocket, and the app speaks up for getting off and changing.

Drivers and Android Auto belong to the audience but are secondary for now, because Quervia has little traffic data so far.

There are also testers who try early versions and write to the project directly.

## Product Purpose

Quervia plans routes by bike, by car and by bus and train across Germany and guides you on the way with spoken instructions. Map, search and routes come only from our own server.

The idea: work as well as Google Maps, but without harvesting data.

Success means: someone plans and travels their everyday trips with Quervia without having to reach for another app for a better result.

Quervia is a private, non-commercial project: free, without ads, funded only by donations.

## Positioning

The unique selling point is privacy: the app and website talk only to our own server, and it stores nothing. No access logs, no search terms, no routes, no account, no ads, no tracking, no Google services in the app, no third-party map, search or routing services as a fallback.

For most users, though, what counts day to day is that planning is good: bike and public transport thought together (Bike & Ride, rental bikes), with real-time data and guidance on the way. Privacy is the reason Quervia exists; whether people stay is decided by the quality of the routes.

Open: how loudly the interface itself talks about privacy. Until that is decided it stays as it is: the texts around the app mention it (store, website, privacy policy), the interface does not put it in the foreground.

## Operating Context

- No detour on entry: the app opens with the map and the search field „Wohin?“, without a start menu, account or setup. At start the map shows where the user is.
- Planning: search for a destination or tap it on the map, switch mode (bike, public transport, car), for public transport choose a time („Abfahrt jetzt“, „Abfahrt“, „Ankunft bis“). Results are in a panel next to the map.
- On the way: navigation with turn announcements and vibration, also with the screen off, on the lock screen and without network. Public-transport guidance with notices for getting off and changing, and a new connection when a connection is lost.
- In the car: Android Auto shows the map, the next turn and the arrival on the car display; destinations come from favourites, recent destinations or search.
- At the desk: the website plans in the browser and sends the route to the app by link or QR code.
- Light and dark follow the system, in the car the vehicle.
- Open source: the code has been under AGPL-3.0 since 04.12.2026 and has been developed directly in the public repository [quervia/quervia](https://github.com/quervia/quervia) since 07.12.2026; name and logo are excluded ([TRADEMARK.md](TRADEMARK.md)).
- Distribution: Google Play (internal test as of 30.11.2026, closed test next) and the APK on quervia.de/app, both signed with the same key.

## Capabilities and Constraints

What the app does, with expected behaviour and tests, is in [docs/feature-map.md](docs/feature-map.md). In short:

- Search for addresses, stops and places across Germany, nearby places first; place view with opening hours, phone, website and wheelchair access where OpenStreetMap has them.
- Bike and car routes across Germany with navigation. Car with motorway traffic jams only.
- Bus and train across Germany, local and long distance, with real-time data where available; „Früher“/„Später“, „Nur Nahverkehr“, suggestions with Bike & Ride and rental bikes (nextbike, Call a Bike).
- Favourites and recent destinations, on the device only.
- A map of the whole world from our own server.

Limits every design must respect:

- Our own services only: no third-party servers, fonts, map tiles, analytics or ad services, not even as a fallback. Fonts for the map and place symbols ship with the app.
- No account, no sync. Data is stored only on the device.
- Location permission is never requested at start, only when the user taps the location or starts navigation; the app never asks for background location.
- Promise nothing the data cannot back: never present the scheduled timetable as real time, never promise bike racks at stops, no invented times, no stale result after an error.
- Errors name the cause and the next step; the inputs stay.
- Sources and licences (OpenStreetMap, OpenMapTiles, DELFI, gtfs.de and others) stay visible.
- Android 8 and later (API 26). Interface in German only, times in local time Europe/Berlin.

Fixed interface terms:

- Modes and guidance: „Wohin?“, „Öffis“, „Rad“, „Auto“, „Begleiten“, „Beenden“, „Ton“, „Schritte“, „Andere Verbindungen“, „Zur Position“.
- Lists and options: „Favorit“, „Zuletzt“, „Nur Nahverkehr“, „Früher“/„Später“, „mit dem Rad“, „mit Leihrad“, „Hinweise“.
- States: „reicht“, „knapp“, „fällt aus“, „‹Linie› schaffst du nicht“, „Stattdessen“, „‹Linie› nehmen“, „Andere“, „ohne Live-Daten“, „ohne Verkehrslage“.
- Delays in words: „5 Min. später“, „10:29 statt 10:24“; never „+5 Min.“.

Not decided yet:

- Other languages and other countries. The name was chosen to work internationally.
- The donation channel ([#3](https://github.com/quervia/quervia/issues/3)).

## Brand Commitments

Confirmed on 01.12.2026.

- The name **Quervia** is fixed.
- Voice: plain and honest, informal „du“, no marketing language. About the project in the „wir“ form („unser eigener Server“). Weaknesses are stated too („Es ist noch früh: Wenn etwas nicht klappt, freuen wir uns über eine Nachricht“).
- The logo is not binding and may change. In use is the logo kit in [docs/brand/](docs/brand/GUIDELINES.md); as long as it applies, its rules apply.
- There is no tagline yet. „Fahrrad und ÖPNV, ohne Umwege über Google“ in the brand guide is a placeholder.

## Evidence on Hand

- Texts: store listing in [docs/play.md](docs/play.md), tester guide in [docs/tester.md](docs/tester.md), privacy policy in `web/datenschutz.html`, operations and privacy in [docs/operations-privacy.md](docs/operations-privacy.md).
- Measurements from our own server in [docs/evidence/](docs/evidence/README.md): coverage of Germany, car, public transport, real time, world map, website load test.
- Screenshots from the emulator and Android Auto are kept in the project folder (not in the repository), as are the Play icon and feature graphic. Never use pictures with a real location.
- Logo files in `docs/brand/svg/`.

Not available, so do not invent: user numbers, ratings, user quotes, press, awards, comparison tests with other apps.

## Product Principles

1. **As good as the big ones, without harvesting data.** The benchmark for every feature is the best known map app. Privacy is the difference, never the excuse for a worse result.
2. **Bike, bus and train first.** Everyday trips without a car are the core, combinations included. The car follows once the data for it is there.
3. **Show only what is true.** Better to name a gap than to guess or gloss over it: distinguish timetable and real time, explain errors, promise nothing the data does not know.
4. **Usable on the move.** One hand, a quick glance, announcements instead of reading. The most important information must also arrive at the handlebar, on the lock screen and with the phone in a pocket.
5. **Usable at once.** Map and „Wohin?“ first, no account, no setup; permissions only at the moment they bring something.

## Accessibility & Inclusion

The device check `barrierefreiheit` records what holds today: every tappable element has a readable label, selection and expanded states are announced, the result panel works without a drag gesture, and at double system font size every step stays reachable. Light and dark are equal. New interfaces keep to this.
