# Search and bike for all of Germany: evidence

Checked on 25.11.2026 on the hosted system from [hosted-alpha.md](hosted-alpha.md) (`https://api.quervia.de`). The server is a netcup VPS Lite 4 with 16 vCores, 31 GiB RAM and 629 GB disk. Live is data release `20261125T193153Z` with OSM state 24.11.2026 and timetable 21.11. to 21.12.2026. Search and bike cover all of Germany, transit stays Cologne–Bonn. Code state is commit `1a7655b` (archive repository).

## Router choice: measured first

Before the build, GraphHopper 11.1 ran in separate containers with a fixed memory limit next to operation. Build and operation for Germany were measured, plus the Photon import for Germany:

| Measurement | Result |
| --- | --- |
| GraphHopper build Germany (profile `bike`, CH) | 22 min, peak 11.6 GiB, graph 2.7 GB |
| GraphHopper operation | 4.1 GiB; Cologne–Munich 0.06–0.08 s, Flensburg–Garmisch 0.13 s |
| Photon import Germany | 53 min for 27.6 million places, peak 5.5 GiB, 754 MiB in operation |

An OTP street graph for Germany would have needed 24 GB and more to build. That is why a separate GraphHopper service now computes the bike routes. OTP plans only transit and keeps the street network of the Cologne region for it.

## Build, check, switch

| Step | Duration | Memory peak (every 30 s) |
| --- | --- | --- |
| `build --new-bicycle-graph`: bike graph, search index, OTP transit graph | 2 h 10 min | bike graph 10.7 GiB, Photon 4.9 GiB, OTP 4.5 GiB; always at least 16 GiB free |
| `validate` with samples from several federal states | 53 s | bike 3.8 GiB, OTP 2.2 GiB, search 0.7 GiB; at least 20 GiB free |
| `activate` | 49 s maintenance, no switch back | bike 4.2 GiB, OTP 2.4 GiB; at least 23 GiB free |

We paused the hourly timetable timer for the duration. Afterwards it ran once immediately and reported no new timetable. The previous release `20261124T184608Z` stays for a `rollback`. Disk use rose from 116 to 209 GB, 395 GB stay free.

`/status` after the switch:

```json
"planningAreas": {"search": "Deutschland", "bicycle": "Deutschland", "transit": "Köln–Bonn"}
```

## Memory per service in operation

| Service | after the samples | peak in the load test | limit |
| --- | --- | --- | --- |
| bicycle (GraphHopper) | 4.2 GiB | 5.4 GiB | 8 GiB |
| otp (transit only) | 2.5 GiB | 3.5 GiB | 8 GiB |
| search (Photon) | 909 MiB | 1.0 GiB | 4 GiB |
| tiles | 44 MiB | 407 MiB | 512 MiB |
| gateway, edge, realtime, realtime-fetch, proxy | each under 70 MiB | each under 70 MiB | – |

23 GiB were free in operation.

## Quality samples

`quality_samples.py` on the server, exit 0:

- **Search:** Köln Hbf, Bonn Hbf, Messe/Deutz, Aachen Dom, Gummersbach, Bad Honnef, Leverkusen Mitte, Euskirchen, Berlin Hbf, Hamburg Hbf, München Marienplatz, Freiburg Münster, Unter den Linden, Düsseldorf Hbf and Koblenz Hbf each come as the first result, in 21 to 202 ms. „Bahnhofstraße 10, Siegburg“ matches. Vienna and Amsterdam return no result, as intended.
- **Bike:** 9 of 9 routes in 12 to 65 ms, among them Mainz → Wiesbaden across the state border and Cologne → Frankfurt with 189.7 km.
- **Transit Cologne–Bonn:** 5 of 5 connections with transfers, in 271 to 513 ms.

Open weaknesses of search:
- „Dresden Frauenkirche“ first returns an OSM object at the church (fire alarm system), not the church itself.
- Ambiguous addresses without a town like „Hauptstraße 1“ or „Am Hof 1“ land anywhere in Germany, on the first call in 616 and 323 ms. The app sends the map view along, so nearby results come first.

## Load

`load_test.py --minutes 5` on the server via the loopback port, without restart, values in ms:

| Kind | Requests | Errors | Median | p95 | max |
| --- | --- | --- | --- | --- | --- |
| Bike | 1195 | 0 | 13 | 43 | 75 |
| Tile | 10884 | 0 | 5 | 11 | 268 |
| Search | 2763 | 0 | 17 | 46 | 81 |
| Transit | 3288 | 0 | 297 | 491 | 821 |

That is 4 parallel users at 60.4 requests/s. Warm without load the median was 13 ms for bike, 23 ms for search and 288 ms for transit.

`load_test.py --endpoint https://… --minutes 2` from a laptop through the internet and TLS ran warm with a median of 29 ms for bike, 30 ms for search and 270 ms for transit. Under load (152 requests/s from one sender) rate limiting kicked in: 1133 of 1197 bike and 3276 of 3300 transit requests got `429`, no error.

The cold measurement after a restart (`--restart`) is still pending, because it briefly interrupts the live service.

### Rate limiting

The limits in [hosting.md](../hosting.md#rate-limiting) stay unchanged. A bike route costs 13 ms with GraphHopper instead of going through OTP before, even across all of Germany. The limit of 20 at once and then one route every 2 s therefore leaves the service more reserve than before. Search and transit cost as much as before. Rate limiting worked as intended in the test.

## Privacy

`privacy_check.py https://api.quervia.de` on the server, exit 0: no synthetic search texts, coordinates or sender addresses in logs, changed container files or the search index. All services are checked including `bicycle`, there `/tmp` and the graph folder. Among the 16 requests is a bike route with its destination in Vienna, which covers GraphHopper's error path (422 `outside_area`). The route to Munich now returns 200, because bike covers all of Germany.

## Android on the emulator

Debug app from `1a7655b` against the hosted server, emulator `Medium_Phone_API_35`. The locations are invented points: Berlin 52.5219, 13.4132 and München Hbf 48.1402, 11.5600. The screenshots are kept only locally by the operator.

- **Planning area:** the route panel shows „Karte: ganze Welt. Suche und Fahrrad: Deutschland. ÖPNV bisher nur Köln–Bonn.“
- **Search:** „Hamburg Hauptbahnhof“ returns „Hamburg Hauptbahnhof – Historischer Ort · Altstadt, Hamburg“. The bike route there from the Berlin point is 308.4 km long.
- **Bike Berlin:** Alexanderplatz → Brandenburger Tor, 3.0 km, 11 min. Navigation shows „50 m Links abbiegen“.
- **Bike Munich:** Hbf → Marienplatz, 2.1 km, 9 min. Navigation shows „50 m Rechts abbiegen“ and then right onto Bayerstraße.
- **Transit in Berlin:** the app says clearly that start and destination are outside the Cologne–Bonn area in which transit can be planned.

Device tests (`connectedDebugAndroidTest` with `realBackend=true`) ran 38 min: 57 tests, 54 passed, 2 skipped, 1 failed. The failed test expected a bike route Cologne → Munich to be outside the area. It now checks the area limit with a destination in Vienna and is green on the emulator afterwards (commit `a185d47`, archive repository). `GatewayAnswersTest` is green.
