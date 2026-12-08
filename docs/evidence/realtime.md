# Live delays in public transport: evidence

Sources: timetables `fv_free`, `rv_free`, `nv_free` and the GTFS-RT stream of [gtfs.de](https://gtfs.de/de/realtime/). Measurements from 20.11.2026.

## Source

| | Timetables | Real time |
| --- | --- | --- |
| Licence | Creative Commons 4.0, data from DELFI e.V. | CC BY-SA 4.0; for the VRS area via SIRI Rhein/Sieg (CC BY-SA) and a separate agreement gtfs.de–VRS |
| Warranty | none | none, not even for availability |
| Updates | weekly, last Sat 14.11.2026 09:28 UTC; period 30 days (here 14.11.–12.12.2026) | every 10 s |
| Size | 266 MB + 11 MB + 0.3 MB packed, local transport 2.0 GB `stop_times.txt` | 29 MB per snapshot unpacked, 5 MB with gzip (Friday evening), ETag and Last-Modified |
| Content | no line shapes (`shapes.txt`), no transfer rules (`transfers.txt`) | TripUpdates and ServiceAlerts for all of Germany, `FULL_DATASET` |

The three timetables use the same agency, route, service and stop IDs for different things (agency `3` is, depending on the file, the Danish State Railways, the Kasbachtalbahn or the Ortenau fare association); only the trip IDs are unique across all three. That is why they stay three separate OTP feeds (`fv`, `rv`, `nv`), and the fetch service assigns each message to its feed by trip ID.

**Matching:** all 40,027 trip messages of a snapshot from Friday 22:22 matched a trip in the timetables from 14.11. (fv 168, rv 6,001, nv 33,858). Cancellations come as trips whose stops are all skipped (`SKIPPED`), in the area 11 regional and 88 local trips; whole-trip cancellations (`CANCELED`) did not occur.

## Cut to Cologne–Bonn

Bounds of the OSM extract (5.52–7.79° E, 50.23–51.25° N). Every trip with at least one stop inside keeps all its stops, because real-time messages name stops by their position in the whole trip.

| Feed | Trips | Stops | packed | Duration (laptop) |
| --- | --- | --- | --- | --- |
| Long distance | 1,411 | 329 | 0.1 MB | < 1 s |
| Regional | 9,662 | 1,710 | 1.2 MB | 2 s |
| Local | 152,788 | 56,849 | 27.9 MB | 56 s |

For comparison: the previous VRS timetable was 37.7 MB packed. Routing graph locally in 1:45 min, 278 MB, 38,094 stops.

## Real time in OTP (local)

Snapshot Friday 22:22, only trips in the area: fv 69, rv 431, nv 3,623 messages, cut in 0.1 s. Of these OTP accepted 3,373 of 3,552 (95 %) for local transport. Rejected were 171 messages with actual times running backwards (`NEGATIVE_HOP_TIME`) and 8 without times. These trips stay on the timetable.

Examples:
- IC 55 from Bonn Hbf 22:44 with +2 min.
- RB 48 and RE 5 on time.
- KVB lines 5 and 16 with live data.
- OTP does not offer a cancelled S6 Köln-Dellbrück 00:08, but the S11 at 00:28 instead.
- Trips without a message (e.g. the S6 at 00:38) appear by timetable; the app writes „ohne Live-Daten“ there.

## Hosted system

Data release `20261120T214636Z` on the server from [hosted-alpha.md](hosted-alpha.md), activated on 20.11.2026 at 23:34 by `data_release.py update`. OSM from 19.11., gtfs.de timetables from 14.11., world tiles taken over from the active release.

| Step | Value |
| --- | --- |
| Download (OSM 225 MB, three timetables) | 10 s |
| Cutting the timetables | 127 s |
| Routing graph | 301 s, peak 5.8 GB |
| Search index | 2,319 s, peak 4.3 GB |
| Validation | 58 s |
| Maintenance during the switch | 64 s |
| Disk | 102 GiB used as before; release folder 0.53 GB plus 6.7 GB search volume |

The first attempt failed at the download, because Geofabrik had moved the extract to a new path and the old address redirects to a 404 page. The active release stayed unchanged. `update` now retries a publication when the build itself fails; only a built release that fails the check is not retried hourly.

- **Live data:** `/status` reports `"realtime": true`; shortly after start the fetch service held 3,152 messages in the area (fv 54, rv 332, nv 2,766).
- **Timer:** `open-maps-update.timer` is on and checks hourly.
- **Privacy:** `privacy_check.py https://api.quervia.de` finds no markers, also not in the new fetch service.

**Load test** with `load_test.py --minutes 5` (4 users without pauses, 35.5 requests/s):

| Kind | Requests | Errors | Median ms | p95 ms | max ms |
| --- | --- | --- | --- | --- | --- |
| Tile | 6,426 | 0 | 7 | 27 | 523 |
| Search | 1,577 | 0 | 38 | 160 | 241 |
| Bike | 445 | 0 | 135 | 750 | 1,040 |
| Transit | 2,215 | 0 | 386 | 670 | 1,196 |

Peaks: OTP 3.2 GiB (before, with VRS, 2.3–3.4 GiB), fetch service 80 MiB. Transit under load is faster than with the VRS timetable (p95 before 2.6 s); the cause was not investigated.

**Samples** (`quality_samples.py 2026-11-25`) return the same connections as with VRS (`private-alpha.md`, removed, see [README](README.md)). Bonn UN Campus → Köln Zoo now also offers the IC 55, because long-distance trains were added, and Aachen → Köln names the RE1 instead of an unnamed trip.

**App:** emulator against the HTTPS endpoint, 39 tests green. `connectionsDepartingNowCarryLiveDataFromTheOwnService` requires fresh live data and at least one trip with a live time; on the evening of 20.11. those were the RB24 with +1 min at arrival and line 16 on time. By hand: Bonn Hbf → Köln Neumarkt at 23:41, the RB26 with +15 min, transfer at Köln West to line 4.

Screenshot: `realtime-app.png` (removed, see [README](README.md)).

## Open findings

- **Timetable change on Saturdays:** gtfs.de assigns new trip IDs with every timetable. Between the releases of 14.11. and 21.11., 0 of 1,411 long-distance, 0 of 9,662 regional and 125 of 152,788 local IDs in the area stayed the same. Until the rebuild the live messages therefore no longer fit, and OTP plans by timetable. On 21.11. the timetable appeared at 10:42. The timer noticed it at 11:03, and release `20261121T100347Z` was active at 11:46. Afterwards 12,030 messages matched trips in the area again. The gap lasted 64 minutes, in the worst case about 100 (up to 60 minutes until the timer notices the timetable, plus about 42 minutes of build). Since then the timer asks every five minutes on Saturdays, and a pure timetable change takes over the search index and world tiles instead of reimporting the search index. Measured on the server on 28.11.2026: target missed, the gap was 39 minutes instead of under 20 (details below).

  **Measurement 28.11.2026** (read-only, times UTC): gtfs.de published already at night, `Last-Modified` fv 02:37:41, nv 02:37:55, rv 02:38:13, and not around 09:30–10:00 as assumed. So the five-minute window (Saturdays 08–12 UTC) did not apply. The hourly check at 02:00:22 was before the publication, the one at 03:00:35 noticed it, ran `prune` first and then built. Built 03:15:05, validated 03:16:40, release `20261128T030035Z` active at 03:17:15. The gap from nv was therefore 39 min 20 s: 22 min 40 s until detection, 16 min 40 s for build, check and switch. From 08:00 the timer ran every five minutes as planned, but no longer asked gtfs.de, because this week's publication was already there.

  | Step | Value |
  | --- | --- |
  | Download | 6 s |
  | Timetable cut | 10 s |
  | Routing graph (MOTIS import) | 853 s, transit peak 13.7 GB |
  | Tiles | 0 s (taken over) |
  | Validation | 95 s, passed, `searchProbed: false` |
  | Maintenance during the switch | 35 s |

  `reusedFrom` is `20261127T234054Z`; search index, world tiles, bike and car graphs were taken over. Timetable period 28.11.–28.12.2026. `/status` at 12:31: `"realtime": true`, no maintenance. The internal status of `realtime` at 12:32 counted 72,584 trip messages (fv 265, rv 8,504, nv 63,814) and 0 without a matching trip. The area is all of Germany by now, so the number is not comparable with the 12,030 from 21.11. How many messages matched right after 03:17 was not measured, because the services do not log.
  The nightly full build was not due yet: the OSM extract is from 26.11.; after six days it is due in the night to 02.12. between 01 and 04 UTC. No error in the journal.
  Conclusion: the check window must cover early Saturday morning (this week 02:38) or the whole Saturday. Even with immediate detection about 17 minutes would remain, almost all MOTIS import. Under 20 minutes is therefore only possible if the publication is noticed within about 3 minutes. Since then the timer also asks every 15 minutes on Saturdays from 00:00 to 07:45 UTC. A night-time publication like this one is thus active after about 32 minutes at most; the 20-minute target is deliberately missed at night so as not to ask gtfs.de more often.
- **Line shapes:** gtfs.de delivers no `shapes.txt`. Bus and train trips appear on the map as straight lines from stop to stop, walks still along the streets.
- **Cancellations:** gtfs.de reports a cancellation as a trip whose stops are all `SKIPPED`. OTP left such trips out but did not call them cancelled. So the fetch service rewrites a trip as a whole-trip `CANCELED` only when the message skips every one of its stops. In a snapshot from the afternoon of 23.11. that affected 227 trips in the area (fv 2, rv 14, nv 211); 50 more messages skipped all the stops they named but did not name every stop of the trip. These stayed unchanged. Here OTP marks the trip with `realTimeTripState.canceled`, for example the cancelled bus 420 from Overath Bf at 20:05.
  With live data the gateway first plans including cancelled trips. If one is among them, it searches a second time without them, so they do not push out a running connection, and puts the cancelled connections between the running ones. Without a cancellation it stays at one search. The app shows „Fällt aus“ and strikes the times through. It does not show single skipped stops, because OTP does not mark them in the connection; nobody boards or alights at such stops.
  On the server on 23.11. at 16:45: the fetch service reported 224 cancelled trips in the area (fv 2, rv 17, nv 205). A Stadtbahn connection in Cologne searched for „jetzt“ on a real phone showed line 12 at 16:52 as cancelled, followed by the running trains at 17:01 and 17:11. Bonn Hbf → Stadthaus from 17:38 returns the cancelled 62 at 17:43 between the 62 at 17:41 and the 61 at 17:46. Where a running connection arrives earlier, OTP does not offer the cancelled one, for example Bonn Hbf → Beuel.

  Screenshot: `cancelled-app.png` (removed, see [README](README.md)).
- **Fetch service fails:** OTP keeps delays as long as its updater gets no answer. That is why `realtime-fetch` now only fetches and writes the snapshot into a volume, and the internal service `realtime` serves it and checks the age itself. If the fetch service does not run or hangs, the snapshot is stale after five minutes: `realtime` gives OTP an empty snapshot, OTP plans by timetable at most 30 s later, and `/status` reports `"realtime": false`. Only the fetch service is still attached to the outer network. If `realtime` itself fails, the old gap remains; but it only reads a local file. Checked on the server on 23.11.: fetch service stopped at 16:30:47. The last snapshot was from 16:29:44, and at 16:34:45 `/status` reported `"realtime": false`. At 16:35:27 OTP had live times for none of 40 sample trips that had live data before (36 before). After the restart at 16:35:33 the snapshot was fresh again at 16:35:54, and at 16:36:30 36 of the 40 trips had live times again.
- **Real phone:** on 23.11. 35 of 36 device tests ran green on a real phone against the server; the outlier in the world map test has since been fixed.
