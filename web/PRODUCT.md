# Product

<!-- impeccable:product-schema 1 -->

Product knowledge for design work on the website quervia.de, created with `/impeccable init` on 01.12.2026. For everything under `web/` this file replaces the one at the root, because a file can name only one platform. It records only what is different for the website. **Users, purpose, positioning, brand and principles are in [../PRODUCT.md](../PRODUCT.md) and apply here just the same: read that first.**

## Platform

web

## Users

The same people as in the app ([../PRODUCT.md](../PRODUCT.md)), in two other situations:

- at a computer or tablet, when they want to plan a trip at leisure and then travel it with the phone;
- on a phone without the app installed, for example via a shared route link or on the way to the download.

## Product Purpose

quervia.de is Quervia in the browser: the same map, search and planning for bike, public transport and car as in the app, from the same server. The website does not guide on the way; instead it hands the route to the app and offers the app for download.

## Operating Context

- `/`: the page about Quervia: what the app and the website do, with photos of the app, „Karte öffnen“ as its one filled button and a link to the app test (`/testen`); written for people and search engines (title, description, structured data, `sitemap.xml`).
- `/karte`: the map with the search field; a route link `/route#…` opens it too.
- „An die App senden“: link, QR code or, on Android, „In der App öffnen“. The route sits behind the `#` and never reaches the server.
- `/app`: download the test version of the Android app, with version, date, „Neu“ and checksum.
- `/datenschutz`: privacy policy for app and website, reachable without a password.
- Test phase: the website has been public since 04.12.2026; only `/app` and `/downloads` are still behind the tester password and blocked for search engines.

## Capabilities and Constraints

Expected behaviour and tests are in the "Website" section of [../docs/feature-map.md](../docs/feature-map.md).

- No live navigation in the browser, only the turn list and the itinerary.
- Texts, terms, error messages and map style are the same as in the app. The map style is generated from the app (`src/generated/map-style.json`) and never edited by hand.
- Everything comes from our own origin: no third-party scripts, fonts, images or analytics. The Content Security Policy in `backend/Caddyfile` allows only our own files, so also no inline scripts and no inline styles.
- Favourites and recent destinations live only in the browser's `localStorage`, never on the server.
- Location permission is requested only after a click, never when the page opens.

## Accessibility & Inclusion

The pages pass axe-core (WCAG 2.1 A and AA) in light and dark, are fully keyboard operable with visible focus, and survive double font size on phone and desktop without clipping (`tests/a11y.spec.ts`). New interfaces keep to this.
