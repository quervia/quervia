# World map from our own server: evidence

Checked on 19.11.2026 on the hosted system from [hosted-alpha.md](hosted-alpha.md) (`https://api.quervia.de`, netcup VPS Lite 3, 8 vCores, 16 GB RAM, 320 GB SSD). World tiles from the OpenFreeMap planet run `20261115_080022_pt` (`osm_date` 2026-11-09, 87.5 GB, 276 million addressed tiles, z0–14). Search and routing stay Cologne–Bonn.

Screenshots of the world, Tokyo, New York, Cairo and Moscow: `world-map-*.png` (removed, see [README](README.md)).

## Build and disk

| Step | Duration | Disk (`df`, GiB) |
| --- | --- | --- |
| Before: two regional data releases | – | 20 |
| First world release: download planet 44 min (≈ 33 MB/s), check SHA-256 12 min, graph 4 min, search index 37 min | 93 min | 108 |
| Second world release next to the active one and two more: planet not downloaded again, hard link | 44 min | peak 114.7, then 115 |
| `prune` of the two regional releases | – | 101 (200 free) |

The disk peak was measured every 15 s. Planet file, both world releases: the same file with 3 hard links; otherwise a release takes 527 MB plus a 6.7 GB search index volume.

The first download attempt broke off unnoticed before the end and was refused by the checksum; the active release stayed unchanged. Since then `build` resumes broken downloads by range request until the announced size is reached.

## Check, switch, rollback

| Step | Duration | For users |
| --- | --- | --- |
| `validate` (incl. tiles z0 whole world, z8 on six continents, Cologne, Aachen, Gummersbach) | 91 s / 85 s | no interruption |
| `activate` regional → world | 67 s | 68 s 503 `maintenance`, no 502, no 429 |
| `activate` world → second world release | 71 s | 70 s 503 `maintenance` |
| `rollback` to the first world release | 69 s | 68 s 503 `maintenance`, then 200 |

Measured with a search every 2 s from outside (at the first switch from a laptop, afterwards from the server via its public address). Old regional releases do not fit the app's new map style and were deleted afterwards.

## Load and memory

On the server via the loopback port, page cache cleared first, 8 users without pauses, 5 minutes, 18.1 requests/s. 60 % tiles, half of them random around twelve cities on every continent (z2–14), the other half Cologne–Bonn (z10–14):

| Kind | Requests | Errors | Median ms | p95 ms | max ms |
| --- | --- | --- | --- | --- | --- |
| Tile | 3265 | 0 | 7 | 82 | 493 |
| Search | 826 | 0 | 38 | 147 | 236 |
| Bike | 228 | 0 | 751 | 1739 | 2382 |
| Transit | 1135 | 0 | 1653 | 3817 | 6157 |

- **Martin:** 187 MiB idle, peak 262 MiB under load (limit 512 MiB). The planet file is not loaded into memory; only requested ranges sit in the page cache.
- **Tiles from outside over HTTPS (gzip):** z0 world 49 KB in 107 ms, z8 Tokyo, New York, Sydney, Rio and Moscow 11–177 KB in 92–145 ms, z14 Cologne 332 KB in 149 ms.
- **Comparison:** compared with the regional measurement (tile p95 12 ms) p95 is higher, because worldwide tiles come from the SSD at first. Bike and transit are slower because twice as many users planned at once.

## App

Emulator (Android 15, API 35) with the app against the HTTPS endpoint:

- **`WorldMapTest`:** visits Cologne, Tokyo, New York, Rio, Cairo, Moscow (z14) and the whole world, waits until MapLibre has loaded every tile and requires labels. Every label must have a German or Latin name from the bundled glyphs. All requests went to our own endpoint: 42 tile requests, all 200, none throttled by rate limiting.
- **Whole suite:** 35 of 36 tests green against the hosted service. `OwnServicesOnlyTest` with the network turned off was skipped, because it works only with a local endpoint via `adb reverse`; locally it ran green.

**Finding, fixed:** in Moscow a footpath showed "1-", because it has only a Cyrillic name and the style fell back to `name_int`, for which no glyphs ship. Now objects without a German or Latin name stay unlabelled. The test failed at exactly that place before.

## Privacy

`privacy_check.py https://api.quervia.de` on the server: no synthetic search texts, coordinates or sender addresses in logs, changed container files or the WAL. The check now skips read-only mounts; before, it searched the 87 GB of world tiles for over an hour. That a deliberately planted marker is still found was checked on the server.

## Open findings

- **Real phone:** the device tests ran on the emulator. On a real phone they are still pending, because none was connected.
- **Cold search:** right after clearing the page cache, one sample search each in the first and second pass ran into the gateway's 10 s time limit. In three more runs, one of them again with a cleared cache, it did not happen again. Since the world tiles compete with search and routing for the page cache, this stays to be watched.
- **Other scripts:** places without a German or Latin name stay unlabelled until the app ships more glyphs.
