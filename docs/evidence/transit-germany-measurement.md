# Public transport for all of Germany: router measurement

Measured on 26.11.2026 from 08:00 to 09:30 UTC. The server is the hosted system from [germany.md](germany.md): netcup VPS Lite 4 with 16 vCores, 31 GiB RAM and 629 GB disk. Measured next to live operation, with the script `tools/measure_transit.py` (removed after the decision for MOTIS; in the archive repository at commit `cf25970`). Each candidate ran in turn in its own container with a fixed memory limit and 6 CPUs. A watchdog would have stopped the measurement container if less than 3 GiB RAM or 60 GB disk had been free. It never had to step in.

Nothing on the live service was changed. `/health` answered 200 in all 169 checks (every 30 s). The least free RAM was 5.6 GiB during the GraphHopper build for Germany.

## Source

| Feed | Size packed | Stop times | Date |
| --- | --- | --- | --- |
| gtfs.de long distance `fv_free` | 0.4 MB | 65,329 | 21.11.2026 |
| gtfs.de regional `rv_free` | 15 MB | 2.0 million | 21.11.2026 |
| gtfs.de local `nv_free` | 282 MB (2 GB unpacked) | 38.8 million | 21.11.2026 |
| OSM Germany (Geofabrik) | 4.9 GB, MD5 checked | – | 25.11.2026 |

We already use the gtfs.de feeds for Cologne–Bonn: data from DELFI e.V., CC BY 4.0, public bulk download without registration, new every Saturday, one month of timetable (here 21.11. to 21.12.2026). The official DELFI full feed is available only after registration, so not as a public download.

## Result

Limits: Cologne–Bonn 8 GiB per container, Germany 16 GiB during the build and 12 GiB in operation. Java got 2 GiB less as heap each time. Samples on Wednesday 02.12.2026 at 08:00, each asked twice (first / second call).

| Candidate | Area | Build | Build peak | Data | ready after | Operation | Response times |
| --- | --- | --- | --- | --- | --- | --- | --- |
| OTP 2.10 | Cologne–Bonn | 234 s | 3.8 GiB | 0.3 GB | 39 s | 2.1 GiB | 246–536 ms |
| MOTIS 2.11.4 | Cologne–Bonn | 30 s | 2.2 GiB | 0.5 GB | 10 s | 0.2–0.4 GiB | 42–74 ms |
| GraphHopper 11.1 PT | Cologne–Bonn | 131 s | 6.4 GiB | 1.7 GB | 21 s | 4.5–5.7 GiB | 48–2781 ms |
| **MOTIS 2.11.4** | **Germany** | **451 s** | **13.2 GiB** | **8.3 GB** | **11 s** | **2.9–3.2 GiB** | **132–744 ms** |
| OTP 2.10 | Germany | aborted after 528 s | 14.4 GiB, heap OOM at 14 GiB | – | – | – | – |
| GraphHopper 11.1 PT | Germany | aborted after 2833 s | 16.0 GiB, heap OOM at 14 GiB | – | – | – | – |

OTP fails already while reading the OSM nodes (10 % of the Germany extract). GraphHopper PT fails after 47 minutes. That fits reports in the GraphHopper forum, where GTFS for Germany needed 21 to 50 GB of heap. Neither fits next to operation with the 16 GiB limit.

## Samples

### Cologne–Bonn

| Route | OTP 2.10 | MOTIS | GraphHopper PT |
| --- | --- | --- | --- |
| Bonn UN Campus → Köln Zoo | 51 min, 2 transfers (16 → IC 55 → 18); 66 min, 1 transfer | 87 min, 0 transfers (16); 67 min, 1 transfer (RB26 → 18) | 78 min, 2 transfers; 81 min, 0 transfers |
| Bonn-Beuel Bf → Bonn Hbf | 18 min (62) | 19 min (62) | 18 min |
| Euskirchen Bf → Köln Dom | 45 min (RE22), 51 min (RB24) | 45 min (RE22), 51 min (RB24) | 42 min; 423 min walk |
| Gummersbach Bf → Siegburg Bf | 103 min, 1 transfer (RB25 → 557) | 104 min, 1 transfer (RB25 → 557) | 120 min, 1 transfer; 495 min walk |
| Aachen Hbf → Köln Dom | 57 min (RE1), 58 min (RE9) | 58 min (RE1), 59 min (RE9) | 75 min; 859 min walk |

MOTIS finds almost everywhere the same connections as OTP. From Bonn UN Campus to Köln Zoo OTP shows a 51-minute trip and MOTIS does not. But both arrive equally early, at 09:21 (see the quality comparison below). GraphHopper PT suggests walks of several hours and gives only internal GTFS IDs as the line.

### Germany (MOTIS)

| Route | Connections | ms |
| --- | --- | --- |
| Köln Dom → München Hbf | 268 min, 1 transfer (ICE 43 → ICE 11); 260 min, 1 transfer (S11 → ICE 47) | 314 / 363 |
| Hamburg Hbf → Freiburg Hbf | 369 min, direct (ECE 20); 401 min, 1 transfer (ICE 22 → ICE 43) | 419 / 377 |
| Berlin Alexanderplatz → Dresden Hbf | 147 min, 1 transfer (S3 → 27); 182 min, direct (070) | 302 / 347 |
| Aachen Hbf → Koblenz Hbf | 118 min, 1 transfer (RE1 → ICE 91); 147 min, 1 transfer (RE9 → RE5) | 265 / 253 |
| Mainz Hbf → Frankfurt Hbf | 45 min, direct (S8, RE3) | 215 / 257 |
| Gummersbach Bf → Siegen Hbf | 149 min, 1 transfer (301 → SB1); 145 min, 3 transfers (RB25 → R52 → R52 → SB1) | 177 / 137 |
| Flensburg Bf → Garmisch-Partenkirchen Bf | 614 min, 2 transfers (RE7 → ICE 25 → RB60) | 744 / 697 |
| Bonn UN Campus → Köln Zoo | as Cologne–Bonn | 155 / 236 |
| Aachen Hbf → Köln Dom | as Cologne–Bonn | 156 / 132 |

All 9 samples find connections: long distance with a transfer, regional transport across several associations (AVV, VRS, VRM, RMV, VBB, VVO) and a route right across Germany.

## Assessment

On this server only MOTIS manages all of Germany. The build takes 7.5 minutes and at most 13.2 GiB, operation 3 GiB. At least 14 GiB always stayed free alongside. For Cologne–Bonn too MOTIS is leaner and about five times faster than OTP.

A switch costs work:
- The gateway (`backend/server.py`) talks to OTP's GraphQL interface: connections, trip course for guidance, timetable period and real time. These parts would have to move to the MOTIS API (`/api/v5/plan` and trip queries), with the same answers to the app.
- Real time: MOTIS reads GTFS Realtime per dataset. Our own fetcher (`realtime.py`) could stay.
- `data_release.py` would have to build, check and switch MOTIS instead of OTP.
- Combined bike and transit: MOTIS can do access and egress by bike. Not measured yet.

## Quality comparison Cologne–Bonn

On the same day from 09:37 to 10:00 UTC `tools/compare_transit.py` ran (also removed; archive repository, commit `cf25970`). It asks 32 routes in the Cologne region at 6 times: Wednesday 02.12. at 08:00, 13:00, 18:00 and 22:30, Saturday 05.12. at 10:00 and Sunday 06.12. at 07:00. Asked were the live gateway with OTP and a MOTIS measurement container with the same timetables of data release `20261125T193153Z`. Compared is the earliest arrival among the suggestions that do not depart before the requested time.

| 192 requests | Count |
| --- | --- |
| Both find a connection | 190 |
| Only MOTIS finds one (night trips from 22:30 from Gummersbach and Waldbröl) | 2 |
| Only OTP finds one | 0 |
| Same arrival (±2 min) | 127 |
| MOTIS arrives earlier | 59, median 8 min, at most 34 min |
| MOTIS arrives later | 4, median 5.5 min, at most 30 min |

Median response time: OTP via the gateway 272 ms, MOTIS directly 45 ms.

What stands out:
- Where MOTIS arrives earlier, it usually accepts one more transfer, for example from Köln Neumarkt to Chorweiler: 18 → S11 until 08:30 instead of S6 direct until 08:38.
- MOTIS's biggest disadvantage: Leverkusen Mitte → Köln Hbf on Sunday at 07:00. MOTIS takes bus 152 and S6 until 08:25, OTP the S6 direct until 07:54. A 60-minute search window does not change that either. The other three later cases are also on Sunday morning and 3 to 7 minutes later.
- Bonn UN Campus → Köln Zoo at 08:00: both find the earliest arrival at 09:21. OTP shows three connections that all arrive at 09:21. MOTIS sorts by departure and shows first two slower direct trips of line 16 (08:00–09:27 and 08:10–09:37), then RB26 → 18 until 09:21. For the app the gateway would have to fetch more suggestions and drop the slow direct trips when a later departure arrives earlier.

## Load with MOTIS

4 parallel users for 5 minutes each, random routes and times, directly to the MOTIS measurement container (without gateway):

| Area | Requests | Errors | per second | Median | p95 | max | Memory peak |
| --- | --- | --- | --- | --- | --- | --- | --- |
| Cologne–Bonn | 21,781 | 0 | 72.6 | 51 ms | 97 ms | 206 ms | 0.7 GiB |
| Germany | 3,080 | 0 | 10.3 | 328 ms | 900 ms | 1398 ms | 3.8 GiB |

For comparison OTP Cologne–Bonn via the gateway in [germany.md](germany.md#load): median 297 ms, p95 491 ms. The MOTIS build for Germany ran a second time in 444 s with a peak of 13.2 GiB. The live service's `/health` answered 200 in all 42 checks, at least 14.8 GiB always stayed free.

The Sunday case Leverkusen is resolved: the test point is 880 m as the crow flies from Chempark S-Bahn, and without a setting MOTIS allows only 15 minutes of access. With `maxPreTransitTime`/`maxPostTransitTime` 1800 s MOTIS takes the same S6 as OTP; across all 192 requests none then arrives later than before (median 41 → 55 ms). The gateway sends these values. The recorded answers are under `backend/tests/fixtures/motis/`, the investigation in `leverkusen.md` there.

## Data release Germany with MOTIS

Built on the server on 26.11.2026 with `data_release.py build --router motis --keep-active-base` (code state 0cd7e33, archive repository) and checked with `validate`, not activated. It was built from a code copy whose `data` points to the real data folder; the live code stayed unchanged, the update timer kept running.

| | Value |
| --- | --- |
| Release | 20261126T105423Z, search and world tiles taken over from 20261125T193153Z |
| Sources | Geofabrik Germany from 24.11. (4.9 GB, MD5 checked), gtfs.de from 21.11. uncut |
| Timetable | 21.11. to 21.12.2026, 6,402 + 133,865 + 1,835,946 trips (fv/rv/nv) |
| Build | download 61 s, `motis import` 393 s without network, peak 13.1 GiB (limit 16g) |
| Size | release 13.5 GB, of which `motis/data` 7.8 GB |
| `validate` | passed in 57 s, including Cologne–Munich, Aachen–Koblenz, Mainz–Frankfurt, Berlin–Dresden |
| Memory in the check | transit 3.3 GiB, bicycle 3.3 GiB, realtime-fetch 47 MiB; no restart, no OOM |
| Live operation | `/health` 67 of 67 checks 200, free RAM never below 14.4 GiB, active release unchanged |

MOTIS ran read-only (`read_only`, release as `/release:ro`, only `/tmp` as tmpfs). Reading the trip IDs for real time takes 109 s and 188 MiB Germany-wide (`release_trips()` measured on the host); `realtime-fetch` therefore now has 1 GiB instead of 256 MiB. Not measured is the memory for parsing the Germany-wide real-time feed every minute; only operation will show that.

## Switch and operation

Switched on 26.11.2026 around 11:35 UTC with `data_release.py activate 20261126T105423Z`; the previous release 20261125T193153Z (OTP) stays for `rollback`. `privacy_check.py` passed locally and via the public endpoint.

Load test right afterwards, 4 users, 5 minutes, 57.8 requests/s, 0 errors:

| Kind | Median | p95 | max |
| --- | --- | --- | --- |
| Transit | 286 ms | 621 ms | 1333 ms |
| Bike | 13 ms | 46 ms | 175 ms |
| Tiles | 6 ms | 19 ms | 309 ms |
| Search | 21 ms | 56 ms | 184 ms |

Memory peaks: transit 4.07 GiB, bicycle 6.2 GiB, realtime-fetch 304 MiB. OTP Cologne–Bonn was at median 297 ms, p95 491 ms, max 821 ms before.

**Real time was missing at first.** The `realtime` service (limit 128 MiB) was killed for memory about every minute with the Germany-wide feed; MOTIS therefore got no data in many cycles (`nigiri_gtfsrt_feed_timestamp_seconds` 0). It now has 512 MiB. Observation 10 minutes after the restart (12:08–12:18 UTC): no oom/die, memory peak 177 MiB (128 MiB would have been exceeded twice), `updates_error_total` per feed constant, `updates_successful_total` 37 → 48, feed timestamps rising steadily, 126,745 to 128,378 trips with real time, `/health` 20 of 20 with 200. This led to the entry in `.claude/reliability.md`.

**Summary times by schedule.** With `realtimeMode=REALTIME_ANNOTATION_ONLY` MOTIS plans by schedule: the summary and walks of a connection keep the scheduled times, only the rides carry real time. Measured live: an IC 55 at +26 min showed 14:40–15:08 in the summary but arrived at 15:31. Now the running connections come from `REALTIME`; the annotation query runs in parallel and supplies only cancellations. The answers of both modes (Bonn–Köln with delays, Leipzig–Dresden with a cancellation) are stored as `rt_*.json` under `backend/tests/fixtures/motis/`.

After rolling that out (gateway restarted 12:32 UTC, 5 minutes without oom/die): in 9 of 9 live connections (Bonn–Köln, Köln–München, Leipzig–Dresden) summary and rides fit together, e.g. ICE 50 +28 min with summary 14:55–16:12. The second, parallel MOTIS query costs little for a single user (median over 5 requests each: Bonn–Köln 473 ms, Köln–München 863 ms, Leipzig–Dresden 514 ms; before 553, 556–743 and 450 ms). Under load it doubles the time: 4 users, 2 minutes, 32 requests/s, transit median 548 ms, p95 1372 ms, max 2414 ms, 0 errors (before 286/621/1333 ms).

Open: Bonn Hbf as start or destination does not connect to the trains.

Live sample 13:50 CET (before the summary-time fix), all 200 with `schedule: realtime`: Bonn Hbf → Köln Hbf 553 ms, Köln Dom → München 596 ms with ICE 43 +10 min, `/trips` with `live: true` in 76 ms. Stops without a platform no longer show „Gl. -“. Emulator against the server (`verify.sh --server` with the flows now called `transit`, `transit-guidance` and `failures`, main e5cc341 in the archive repository): TransitFlowTest 8/8, TransitGuidanceFlowTest 2/2, FailureFlowTest 8/8, GatewayAnswersTest 6/6; RealBackendTest still expected Munich outside the area and is green after the fix.

## Cleanup

The graphs and all measurement containers (`om-measure-*`) are deleted. 5.6 GB remain on the server in `/root/measure-transit`: the sources (5.1 GB), the MOTIS program and the logs. The code copy `/root/motis93` of the release build is deleted, its logs stay. After the measurement 20 GiB RAM and 408 GB disk were free.
