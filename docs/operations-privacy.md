# Operations: egress, logs, backups and deletion rules

As of 17.11.2026, local stack from `backend/compose.yaml`. Applies to our own operation; what a hosting provider logs in addition is under "Not under our control".

## Runtime egress

| Service | Network | Outbound | Purpose |
| --- | --- | --- | --- |
| `edge` (socat) | `edge` + `internal` | technically possible, the code only forwards to `gateway:8080` | the only published port `127.0.0.1:18750` |
| `proxy` (Caddy, hosted only, [hosting.md](hosting.md)) | `edge` | Let's Encrypt for the certificate, otherwise only to `edge:8080` | public 80/443 with TLS |
| `gateway` | `internal` only | no route, no DNS resolution | search/route/transit/tiles to fixed internal services |
| `realtime-fetch` | `outside` only | only `https://realtime.gtfs.de/realtime-free.pb` and, for DELFI releases, the subscriptions "DELFI-Realtime GTFS-RT", "DELFI-Realtime SIRI ET Bahndaten" and the 14 regional SIRI ET subscriptions (VBB, VRR, Nord, Bayern, VRS, RMV, VRN, VVO, NASA, VMT, Saarland, NAH.SH, VMV, Baden-Württemberg) on `mobilithek.info:8443` (with the project's machine certificate), each once a minute, SIRI every five minutes, fixed timer, no user reference | writes the real-time messages for the trips of the active release into the volume `realtime-snapshot`; no path into the internal network, no incoming requests |
| `rental-fetch` (only releases with `rental`) | `outside` only | only `https://api.nextbike.net` (list of German systems, once a day), `https://gbfs.nextbike.net` and for Call a Bike `https://api.mobidata-bw.de/sharing/gbfs/v2/callabike/…` (GBFS feeds, availability once a minute, stations and zones hourly), fixed timer, no user reference | writes the rental bikes into the volume `rental`, which MOTIS only reads; a system whose availability is older than five minutes drops from the list; without a single system a group lists the placeholder `keine` without stations and bikes, because MOTIS 2.11.4 stops rental updates for good on an empty list; no path into the internal network, no incoming requests |
| `traffic-fetch` | `outside` only | only the subscriptions "Verkehrsmeldungen BAB" of Autobahn GmbH and nationwide "Verkehrsmeldungen" of VIZ.NRW, the municipal ones named in [hosting.md](hosting.md) and, where the operator set it, NRW's works off the motorways, Bavaria's, Saxony's and Mecklenburg-Vorpommern's roadworks on `mobilithek.info:8443` (with the project's machine certificate), once a minute, NRW's and Bavaria's works every five minutes, Saxony's and Mecklenburg-Vorpommern's every half hour, fixed timer, no user reference | writes the traffic jams on motorways and the current closures, roadworks, accidents and queues on B, L and K roads across Germany, located with the BASt TMC location table, into the volume `traffic`, which the gateway only reads; no path into the internal network, no incoming requests |
| `realtime` | `internal` only | no route, no DNS resolution | only reads the volume and serves the snapshot to MOTIS and gateway; if it is older than five minutes, an empty one |
| `search` (Photon), `bicycle`/`car` (GraphHopper), `transit` (MOTIS), `tiles` (Martin) | `internal` only | no route, no DNS resolution | search, routing, tiles |

Docker cannot publish a port from an `internal` network (checked locally); that is why only the TCP forwarder `edge` is attached to the outer network. Public bulk downloads run only in `backend/data_release.py build` and `app/prepare_glyphs.py`, separate from operation and never with user parameters; routing graph and search index are built with `--network none`. Apart from the proxy, the fetch services are the only runtime services allowed onto the internet. They always request the same files, even when nobody is planning, and accept no requests; gtfs.de and the Mobilithek therefore see only the server's IP once a minute, the Mobilithek also the subscription's machine certificate (GTFS-RT every minute, SIRI ET Bahndaten and the 14 regional SIRI ET subscriptions every five minutes), which is mounted readable only for `realtime-fetch` and `traffic-fetch`. `realtime-fetch` shares only the volume `realtime-snapshot` with the other services; MOTIS and gateway fetch over the internal network from `realtime`, which only reads the volume. Whether gtfs.de has published new timetables, `update` asks with a conditional HEAD request (`If-Modified-Since`) on the local-transport timetable file: hourly, on Saturdays every 15 minutes from 00:00 to 07:45 UTC and every five minutes from 08:00 to 12:55 UTC, but only until that Saturday's publication has arrived. The night polling exists because gtfs.de published as early as 02:38 UTC on 28.11.2026. The reason is that gtfs.de assigns new trip IDs with every timetable, and the live data only fit again after the rebuild; gtfs.de sees only the server's IP, at most 92 of these requests on a Saturday. `build` downloads the world tiles as a whole from OpenFreeMap (or cuts a fixed extract by range requests with `--world-extract`); OpenFreeMap sees only the server's IP, never which tiles users look at.

The GeoIP table for the first map view is built by `backend/geoip.py` on the host, not in a container: once a month, as soon as DB-IP has published the new month (until then at most one attempt a day), `data_release.py update` downloads the free file `https://download.db-ip.com/free/dbip-city-lite-<YYYY-MM>.csv.gz` (CC BY 4.0) and keeps only the address ranges in Germany with the city centre, rounded to two decimals, in `backend/data/geoip/de.bin`. DB-IP sees only the server's IP, never a user's address. The gateway reads the table read-only (`/geoip`) and still has no path to the internet.

The app loads tiles, search and routing only from the configured endpoint. Map style and glyphs (Noto Sans, SIL OFL 1.1, licence in `assets/glyphs/OFL.txt`) are part of the app; the app draws the symbols for places such as restaurants or shops itself, and the style loads no sprite. MapLibre sends no telemetry; failed tile URLs are not written to the system log, because z/x/y would reveal the viewed area.

## Logs

| Source | What is produced | Retention / deletion |
| --- | --- | --- |
| All containers | stdout/stderr | `logging: driver none`: not stored, `docker logs` has nothing to read |
| Proxy (Caddy) | no access log; volumes contain only certificates, keys and automatically saved configuration; `data/state` read-only for the maintenance flag | file system otherwise read-only |
| Gateway | no access log, no tracebacks (`Server.handle_error`); `/locate` only looks up the sender address without keeping it; the rate limiter keeps senders only in memory, as an HMAC with a key rolled anew at every start (IPv6 per /64), no addresses in plain text | counters expire 5 minutes after the last request, everything disappears on restart; file system read-only |
| Photon | writes messages only to the console, which Docker discards; search requests end up neither in files nor in the index, the container file system is read-only except `/tmp` (tmpfs) and the index volume | – |
| MOTIS (`transit`) | messages only on stdout; reads the release read-only (`/release:ro`, container read-only except `/tmp`); import logs under `motis/data/logs` arise only during the build, without user reference | stdout not stored; import logs deleted with the release |
| Martin | stdout | not stored |
| Fetch service `rental-fetch` | no access log, no tracebacks; only the latest public GBFS files from nextbike and Call a Bike in the volume `rental`, without user reference | each file is replaced in one step at the next fetch; file system otherwise read-only |
| Fetch service `traffic-fetch` | no access log, no tracebacks; only the latest public jam and traffic messages in the volume `traffic`, without user reference | replaced in one step at every fetch; file system otherwise read-only |
| Fetch service `realtime-fetch` and `realtime` | no access log, no tracebacks; only the latest public real-time snapshot in the volume `realtime-snapshot`, without user reference | replaced at every fetch and deleted when the fetch service starts; file system otherwise read-only |
| Android app | no logs of its own with content; system crash reports contain stack traces, the app's error messages contain no search or place data | on the device, managed by the system |

Search requests are pure reads; the search service's write-ahead log therefore contains no search texts (checked, see below).

At start the app, the website (via `/api/locate`) and Android Auto ask `GET /locate` as long as they know no location: without location permission, or with permission when the device has no position at most 24 hours old. The request has no body. The gateway only looks up the address that the TLS proxy entered last in `X-Forwarded-For`, never one named by the client; private, documentation and foreign addresses find nothing. The answer is the city centre or `null`, with `Cache-Control: no-store`. Neither address nor answer is stored; the rate limiter (10 requests, then one every 10 s) counts only the HMAC, as for every other path. With location permission the app instead opens the map at the device's last position and then at the first fix, and so does Android Auto; the website only when the browser already has permission (`getCurrentPosition`, at most a day old). All of this stays on the device or in the browser. `privacy_check.py` also sends `/locate` with the synthetic sender addresses.

The departures of a stop (`POST /departures`, for Start, search and the place view) are asked by the stop's MOTIS id or by the name and position of the stop symbol on the map or the search hit, both public places; the gateway looks for the timetable's stop within 250 m of that position and asks MOTIS for its next departures. Your own location is not sent for it. Nothing about the request is kept: no log, and the rate limiter (30 requests, then one a second) counts only the HMAC. `privacy_check.py` also sends this request with markers.

When you tap a place symbol on the map in the app, it sends its name and the symbol's position to `/place`; the gateway searches only within a box of about 100 m around this public place and gives Photon the centre rounded to about 100 m. Your own location is not involved. `privacy_check.py` also sends this request with markers. The app opens a place's phone number and website only on tap, in the phone or browser app.

## Backups

On the server there is nothing private to back up: routing graph and search index are built entirely from public data, the world tiles are a public planet run; everything with recorded checksums (a manifest per data release in `backend/data/releases/<ID>/manifest.json`). Recommendation: no backups of the volumes, rebuild instead. If hosting snapshots are used anyway, they contain only this public data; delete old snapshots after a data switch.

In the app, cloud backup and device transfer are excluded for all data (`allowBackup=false`, `data_extraction_rules.xml`). On the device are: endpoint, favourites, recent destinations and the MapLibre tile cache (`files/mbgl-offline.db`, shows viewed map areas). Delete via „Letzte Ziele löschen“, removing favourites, "Clear app data" or uninstalling.

## Not under our control

A hosting provider can keep connection and flow data, hypervisor and snapshot data and its own operational logs; that is a trust boundary, not technically excluded access. Likewise the Docker runtime and Android keep their own system logs (container events, crash reports) without app content. These logs are not part of this document and are not presented as under our control.

## Checking

```sh
python3 backend/privacy_check.py
./gradlew connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.realBackend=true
```

`privacy_check.py` (optionally with `https://HOST` to send through the proxy; if the proxy runs, its volumes are checked too) sends search, bike and transit requests, some of them with synthetic sender addresses from documentation ranges directly to the gateway, with fresh synthetic markers (text, coordinate and sender address), including failing and broken ones, and then looks for the markers in container logs, all files changed in the container layer, log and temp directories and the Postgres WAL. Read-only mounts (data release with world tiles, configuration) are skipped, because nothing can be written into them at runtime. `OwnServicesOnlyTest` turns off the device's Wi-Fi and mobile data, clears the tile cache and plans a route with a labelled map and real search; every map request must go to our own endpoint. A second test searches for a synthetic text and checks the system log and app files.
