# Website load test

27.11.2026, 22:44–22:58 UTC (at night, hardly any real users), release `20261127T124830Z` (Germany, MOTIS with real time), netcup VPS Lite 4 (32 GB RAM). Measured with `load_test.py --web` (commit `9e271de`, archive repository) on the server via the loopback port, so without rate limiting, as if every visitor had their own address. The website uses the same services as the app under `/api/`; Caddy serves HTML, scripts and glyphs as static files, and they are not measured here.

One visitor: map view (12 tiles over 6 parallel connections like a browser) at zoom 11, 12, 13, one pan, search while typing (3 requests), one bike (60 %) or transit route (40 %), view at the destination; 2–6 s pause between steps. 60 % of the views in the Cologne–Bonn area, the rest anywhere in Germany. Values in ms.

## 10 concurrent visitors (3.4 min, 22.2 requests/s, 70 visits)

| Kind | Requests | Errors | Throttled | Median | p95 | max |
| --- | --- | --- | --- | --- | --- | --- |
| Map view (to the last tile) | 350 | 0 | 0 | 26 | 425 | 1280 |
| Tile | 4200 | 0 | 0 | 11 | 113 | 1245 |
| Search | 210 | 0 | 0 | 16 | 1264 | 2299 |
| Bike | 42 | 0 | 0 | 16 | 59 | 98 |
| Transit | 28 | 0 | 0 | 1105 | 7351 | 7835 |

The slow transit and search requests fall in the first minutes (cold caches since the data switch at noon); in the later steps both are faster.

## 25 concurrent visitors (3.4 min, 55.6 requests/s, 178 visits)

| Kind | Requests | Errors | Throttled | Median | p95 | max |
| --- | --- | --- | --- | --- | --- | --- |
| Map view (to the last tile) | 890 | 0 | 0 | 25 | 1037 | 1471 |
| Tile | 10680 | 0 | 0 | 10 | 97 | 1470 |
| Search | 534 | 0 | 0 | 14 | 36 | 1075 |
| Bike | 108 | 0 | 0 | 15 | 49 | 60 |
| Transit | 70 | 0 | 0 | 336 | 1230 | 2136 |

## 50 concurrent visitors (3.5 min, 107.2 requests/s, 353 visits)

| Kind | Requests | Errors | Throttled | Median | p95 | max |
| --- | --- | --- | --- | --- | --- | --- |
| Map view (to the last tile) | 1765 | 0 | 0 | 28 | 1056 | 2085 |
| Tile | 21180 | 0 | 0 | 11 | 120 | 2071 |
| Search | 1059 | 0 | 0 | 15 | 45 | 1058 |
| Bike | 198 | 0 | 0 | 15 | 49 | 1044 |
| Transit | 155 | 0 | 0 | 372 | 857 | 1449 |

Peaks at 50 visitors (`docker stats` every 10 s): transit 4.2 GiB / 286 % CPU, bicycle 4.3 GiB / 8 %, search 1.9 GiB / 56 %, gateway 48 MiB / 41 %, tiles 332 MiB / 18 %, edge 8 MiB / 28 %. The server stayed at 10 GiB used and 20 GiB free, without swap; no container restarted, `/health` answered between the steps in 2 ms. `realtime-fetch` was at 100 % CPU at times, independent of the step (its own fetch cycle).

**Result:** 50 concurrent visitors (about 350 visits in 3.5 minutes, extrapolated 6000 per hour) without errors; a map view is complete after 28 ms in the median and after a good second in 95 % of cases. More than 50 concurrent visitors were not measured.

**Open:** from 25 visitors on, the p95 of the map view and the maxima of search and bike sit at almost exactly one second, although single tiles stay below 120 ms at p95. That fits a retry during connection setup (TCP SYN after 1 s, e.g. with a full listen queue); not investigated. In the measurement setup every view opens up to six new connections, while a browser keeps them open over HTTP/2.

## From outside

One visitor from a laptop over the internet and TLS against `https://api.quervia.de` (`--web 1 --minutes 2`, 5 visits): map view median 154, p95 511, max 1055; tile median 62, p95 202; search median 40; bike median 38; no `429`, so rate limiting leaves a website visitor unthrottled.
