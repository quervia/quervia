# Hosted operation

As of 25.11.2026, tried on a netcup VPS Lite 3 with Debian 13, upgraded to VPS Lite 4 on 25.11.2026 for search and bike across Germany (same host and hostname). Measurements, costs and open findings are in the [operations evidence](evidence/hosted-alpha.md), those for the world map in the [world map evidence](evidence/world-map.md) and those for search and bike across Germany in the [Germany evidence](evidence/germany.md).

## Target system

- Debian 12/13 or Ubuntu 24.04, amd64 or arm64. Every pinned image (gateway base, socat, Eclipse Temurin for Photon and GraphHopper, MOTIS, Martin, go-pmtiles, Caddy) exists for both architectures, checked on 18, 19 and 24.11.2026 from the manifests. On the host `update` needs `zstd` besides Python to unpack the Photon export.
- 32 GB RAM, so that building and checking a new data release run next to operation. Measured on the VPS: bike service Germany 4.1 GiB, MOTIS (transit Germany) about 3 GiB, other services under 1 GiB; building the bike graph needs up to 11.6 GiB more (limit 16 GB), with at least 15 GiB staying free. Search Germany: import 53 minutes for 27.6 million places with a peak of 5.5 GiB (limit 8 GB), 754 MiB in operation.
- About 250 GB free SSD: world tiles about 87 GB per weekly run, two runs side by side during a download, plus per data release search index and graph (a pure timetable change shares the active release's search index and needs only the graph), per search index Germany 8.9 GB (plus 2.4 GB export during the import) and per bike graph 2.7 GB, plus 4.6 GB for the Germany extract during the build. Measured with Cologne–Bonn search: 101 GiB used with one run and two data releases, about 7 GiB more while building another release.
- SSH access with a key. Only the operator orders.

| Item | Assumption | Monthly incl. 19 % VAT |
| --- | --- | --- |
| Server | netcup VPS Lite 4 G12.5s (16 vCores, 32 GB, 640 GB SSD), [offer page](https://www.netcup.com/en/server/vps/vps-lite-4-g12.5s-iv-1m) | €30.86 |
| Domain | `quervia.de` at netcup, `api.quervia.de` for the service | not counted |
| TLS certificate | Let's Encrypt via Caddy | €0 |
| Backups/snapshots | none, rebuild from public sources | €0 |
| Import resources | build on the same server | €0 |
| **Total** | | **€30.86** |

The server price is the amount actually ordered, without the setup fee.

## Setup

From the project root on your own machine; `HOST` is the server's hostname. First install your own key (once, with the hosting provider's password) and compare the host key with the fingerprint from the provisioning mail. Minimal images have no `rsync`, so the setup script comes via `scp`. The code then comes via `rsync` from your checkout instead of `git clone`. The excludes protect data releases and settings on the server.

```sh
ssh-copy-id root@HOST
scp backend/server_setup.sh root@HOST:/root/ && ssh root@HOST sh /root/server_setup.sh
# --inplace keeps the Caddyfile inode: the proxy mounts that single file
rsync -a --inplace --delete --exclude data/ --exclude .env --exclude proxy.env --exclude 'proxy.env.bak*' --exclude __pycache__ backend/ root@HOST:/opt/open-maps/backend/
```

`server_setup.sh` installs Docker from the official Docker repository, Python, `tmux` and automatic security updates. If root has a key, it turns off SSH password login; the hosting provider's console still takes the password. By default Docker stores no container logs, not even for containers started by hand. The firewall allows only SSH, HTTP and HTTPS. Docker publishes ports past `ufw`; the stack publishes only 80/443 (proxy) publicly and 18750 only on loopback.

Build the first data release on the server, in `tmux`, because an SSH disconnect would otherwise end the build:

```sh
cd /opt/open-maps
python3 backend/data_release.py build
python3 backend/data_release.py validate <ID>
python3 backend/data_release.py activate <ID>
```

Put HTTPS in front once the stack runs (the proxy attaches to its network `open-maps-app_edge`):

```sh
echo OPEN_MAPS_HOST=HOST > backend/proxy.env   # plus the three website lines, see "Website" below
docker compose -f backend/compose.proxy.yaml --env-file backend/proxy.env up -d
curl https://HOST/status
```

Caddy fetches and renews the certificate itself over ports 80/443. Without a domain of your own, the hostname the hosting provider assigns serves. Whether Let's Encrypt currently issues certificates for the provider's domain (rate limit per domain) only shows during setup. A certificate directly for the IP address is untested. A domain or subdomain of your own can follow later; the app then needs a new build:

```sh
./gradlew assembleRelease -PquerviaEndpoint=https://HOST
```

### Own domain

Since 26.11.2026 the app reaches the service at `api.quervia.de`; tester APKs have this name built in, so moving the server is only a DNS change. At netcup (CCP → Domains → `quervia.de` → DNS) an A record `api` points to the server's IPv4. Caddy serves both names so older builds with the provider's hostname keep working; several names stand comma-and-space separated in one variable, because Caddy substitutes environment variables before reading the Caddyfile:

```sh
echo 'OPEN_MAPS_HOST="api.quervia.de, HOST"' > backend/proxy.env
docker compose -f backend/compose.proxy.yaml --env-file backend/proxy.env up -d
curl https://api.quervia.de/status
```

`up -d` recreates only the proxy, the stack keeps running; the app sees no service for a few seconds. Caddy fetches the certificate for the new name itself as soon as the DNS record is right.

### Website

The same Caddy serves the website at `quervia.de`; `www.quervia.de` redirects there. The built files live on the server under `/opt/open-maps/web/dist` (next to `backend/`, so the backend's `rsync` does not delete them), and the gateway is reachable for the website under `/api/` on the same origin, so without CORS. `api.quervia.de` serves the app. DNS: A records `@` and `www` to the server's IPv4.

Since 04.12.2026 the website is public and open to search engines. Only the tester page `/app` and `/downloads/` are still behind a password and turn search engines away with `X-Robots-Tag` and `robots.txt` (maintainer: the tester APK is not for everyone yet); meanwhile the map hides the notice about the app (`APP_PAGE_PUBLIC` in `web/src/main.ts`). The password hash is only in `proxy.env` on the server, in single quotes, because Docker Compose otherwise reads `$` as a variable. `compose.proxy.yaml` requires all three values; if one is missing, `up -d` stops before touching the running proxy.

```sh
docker run --rm caddy:2.11.9-alpine caddy hash-password --plaintext 'PASSWORD'
cat >> backend/proxy.env <<'EOF'
OPEN_MAPS_WEB_HOST=quervia.de
OPEN_MAPS_WEB_USER=quervia
OPEN_MAPS_WEB_PASSWORD_HASH='$2a$14$…'
EOF
docker compose -f backend/compose.proxy.yaml --env-file backend/proxy.env up -d
```

Imprint and privacy policy name the operator from `web/operator.json` (name, street, town, e-mail; template `web/operator.example.json`). The real file is never in the repository (`.gitignore`); for the deploy it lives outside the repository at `~/.quervia-release/operator.json` and is included with `QUERVIA_OPERATOR=~/.quervia-release/operator.json npm --prefix web run build`. Without an operator file `npm run build` stops, so placeholders never go online; only check runs set `QUERVIA_EXAMPLE_OPERATOR=1` (`verify.sh` does that itself when there is no file).

Build and deliver the website from the project root on your own machine (Node.js 22). New files apply at once. After a change to `compose.proxy.yaml`, `up -d` recreates the proxy; after a change only to the `Caddyfile`, `up -d` merely reports "Running", because Docker does not compare the mounted file, and `caddy reload` does not work because of `admin off`. Then `docker compose -f backend/compose.proxy.yaml --env-file backend/proxy.env restart proxy` (first `docker compose … exec proxy caddy validate --config /etc/caddy/Caddyfile`). Both also interrupt `api.quervia.de` for a few seconds:

```sh
npm --prefix web ci && QUERVIA_OPERATOR=~/.quervia-release/operator.json npm --prefix web run build
ssh root@HOST mkdir -p /opt/open-maps/web/dist
rsync -a --delete web/dist/ root@HOST:/opt/open-maps/web/dist/
curl https://quervia.de/api/status
```

The tester APK is not in `web/dist` but in `/opt/open-maps/web/downloads` (`OPEN_MAPS_DOWNLOADS` in `compose.proxy.yaml`, default `../web/downloads`), so the website's `rsync --delete` does not delete it and a new version needs no website deploy. The proxy serves the folder under `quervia.de/downloads/` (APK as `application/vnd.android.package-archive` for saving, everything with `no-cache`, no directory listing, hidden files and folders never), and the page `quervia.de/app` reads `latest.json` from it. Upload only with `scripts/publish-apk.sh` ([release.md](release.md)). Docker creates the folder itself at the first `up -d`; until the first APK is uploaded, the page says there is no test version right now.

Tiles may stay on the device for a day, for the website (`quervia.de/api/tiles/…`) and the app (`api.quervia.de/tiles/…`) alike: `Cache-Control: private, max-age=86400`, set by the proxy and only on 200. Without an expiry time MapLibre loads a tile again each time the map takes it up. The app therefore adds the same value itself when a server names no lifetime for a tile (`TileLifetime.kt`), for example one with an older proxy file; a lifetime the server names always counts. `private`, because the address of a tile shows roughly where someone is, so nothing between device and server should keep it. Everything else from the gateway stays `no-store`: routes, search, status, errors, rate limits, maintenance. After a new map release a device may therefore show old tiles next to new ones for up to a day. The website's world map takes style and place symbols from `web/src/generated/map-style.json`; after changes to `WorldStyle.kt` or `PoiSymbols.kt` regenerate the file with `UPDATE_SHARED_MAP_DATA=1 ./gradlew testDebugUnitTest --tests '*SharedMapDataTest'`, otherwise the test fails.

`web/tests/e2e.sh` (runs in `verify.sh` and CI) starts exactly this proxy configuration in Docker with a stand-in for the gateway and checks the website, the tester page password, headers, `/api/`, the download page with a sample APK and `api.quervia.de`: paths and answers pass through as the gateway gives them, and only successful tiles get an expiry time.

Locally the proxy can be tried with `OPEN_MAPS_HOST=localhost OPEN_MAPS_HTTP_PORT=18080 OPEN_MAPS_HTTPS_PORT=18443`. Caddy then uses its own local certificate authority (`/data/caddy/pki/authorities/local/root.crt` in the container).

## Operation

- **Data switch, maintenance, rollback** as in the README: `build`, `validate` and `activate` run on the server, `rollback` switches back. The proxy is a Compose project of its own and keeps running during the switch; during maintenance it passes the gateway's 503 on to the app. In the seconds in which the gateway itself is recreated, Caddy sees the maintenance flag in `data/state` and answers with 503 `maintenance` itself instead of 502. On the VPS a switch takes about a minute.
- **New bike graph:** `python3 backend/data_release.py build --new-bicycle-graph` in `tmux`, then `validate` and `activate` as above. Every release needs the Germany-wide bike graph; without it `build` refuses. Every new release takes over the active release's graph, and the nightly renewal rebuilds it every 27 days. `activate` and `rollback` no longer switch on older releases without MOTIS or without a bike graph (from the OTP era).
- **Turn on car for all of Germany:** once, in `tmux`, `python3 backend/data_release.py build --new-car-graph --keep-active-base`, then `validate` and `activate`. The car graph is built into mapped files (measured 70 minutes, 5.4 GiB heap), and the car service reads it with `MMAP_RO` instead of loading it into the heap: the check stack shares the pages with the live service, and during a build the kernel can evict them. Measurements in [evidence/car.md](evidence/car.md). Every new release takes over the graph; the nightly renewal rebuilds it every 27 days, but never in the same night as the bike graph; when the bike graph is due, the car graph waits for the next full renewal, about a week. A `rollback` to a release without a car graph stops the car service, and `/status` then names no car area.
- **Timetable from DELFI:** `python3 backend/data_release.py build --keep-active-base --timetable delfi` builds a release from DELFI's Germany-wide GTFS (release link on opendata-oepnv.de, weekly, CC BY 4.0) for regional and local transport and from gtfs.de's long-distance feed for DB long-distance, whose real time DELFI lacks. The build takes the trips of „DB Fernverkehr AG“ and „DB Fernverkehr (Codesharing)“ out of DELFI, with their stops, transfers and frequencies; the manifest counts them under `timetable.feeds.delfi.leftOut`. If it finds none, it refuses, otherwise every ICE would run twice. Without `--timetable`, `build` takes the active release's timetable, and `update` follows it: for a DELFI release the publications of DELFI and of gtfs.de long-distance. The MOTIS import may use 20 GB for this (trial: peak 15.2 GiB). DELFI's `shapes.txt` draws most trips straight from stop to stop (only the station points, every inner one twice); the build leaves such shapes out (manifest: `straightShapes`) so MOTIS computes the course itself from OSM. The check refuses a release in which more than half of the train lines in the sample trips run straight from stop to stop.
- **Special days from the VRS:** DELFI carries the plain weekday timetable on Christmas Eve and New Year's Eve for some operators and loses whole lines of others. For the operators named in `backend/pipeline/special_days.py` (Stadtwerke Bonn, KVB, four RSVG lines through Bonn) a DELFI build therefore takes single trips from the VRS' open feed (`vrs.zip`, renewed every night). On 24 and 31 December and 1 January DELFI's trips that the VRS does not have go, and those only the VRS has come; the same stations at the same times are the same trip, whatever its line or id. A line stays DELFI's as a whole when the VRS has under 60 % of its trips that day and on most days too: the VRS leaves out about every second trip of Bonn's line 63. Fewer trips on the special day alone count as its special timetable. On other days only a line of 50 or more trips that DELFI lacks altogether comes. Everything else stays DELFI's, because the VRS lacks trips on normal days, on-demand buses and through rides, and DELFI's GTFS-RT knows only DELFI's trips; those from the VRS get real time through SIRI. The finished timetable is checked: if a line would leave a stop in one direction more often at one time than in either feed, or a line of DELFI's would have no trip left, that operator keeps DELFI's timetable for that day. If anything goes wrong with the VRS feed (missing, broken, too large, older than seven days), all of DELFI's timetable stays. The build prints what it took (`From VRS: …`) and what looks wrong (`Timetable check: …`: also operators without a trip on a day they usually run, and operators that differ from the VRS far more than usual) and never fails over it; the manifest has the same under `timetable.specialDays`. To add an operator, compare both feeds for it first. No other special day is exchanged: in the feeds of 19 and 24 December 2026 these operators run the same in DELFI and VRS on the days of Carnival (4 to 10 February 2027) and Easter (26 to 29 March 2027), apart from the diversions both differ in on ordinary days. Either feed may still change; every build compares the next 60 days and names an operator that differs more than usual. Whitsun (15 to 17 May 2027) can only be compared once DELFI's feed, which ended on 31 March 2027 then, reaches it. To leave the VRS out, remove the operators from the list and build again.
- **Approximate location at start:** the gateway answers `GET /locate` from `backend/data/geoip/de.bin` (DB-IP "IP to City Lite", Germany only, CC BY 4.0). `python3 backend/geoip.py build` builds the table (downloads about 130 MB, keeps a few MB); after that `data_release.py update` renews it by itself as soon as DB-IP publishes a new month. The gateway reads a new file at the next call, without a restart. If the table is missing, `/locate` answers `{"place": null}` and the map starts as before. `python3 backend/geoip.py lookup <address>` shows what the gateway would answer for an address.
- **Shut the stack down completely:** first the proxy (`docker compose -f backend/compose.proxy.yaml --env-file backend/proxy.env down`), otherwise Docker cannot remove the shared network.
- **Server restart:** every service has `restart: unless-stopped` and comes back by itself after a reboot; measured 36 s until `/status`, about 90 s until routing and search answer.
- **Recovery after losing the server:** set up a new server as above and build a new data release. There is nothing private to restore; Caddy fetches a new certificate. The new release is not byte-identical to the lost one, because Geofabrik and gtfs.de deliver newer data by then; the manifest records which. Downtime is roughly setup plus build, measured at about an hour on the VPS.

## Live data

Timetables and real-time data come from gtfs.de. The real-time messages fit only the latest timetable release, and each release covers 30 days. Also, gtfs.de assigns all trip IDs anew with every timetable; until the new release is active, no message fits. That is why `data_release.py update` runs by timer hourly, on Saturdays every 15 minutes from 00:00 to 07:45 UTC and every five minutes from 08:00 to 12:55 UTC:

- **New timetable:** the release takes over OSM extract, search index and world tiles of the active release and rebuilds only the timetable cut and routing graph. The check then runs without its own search, because the live stack's search index must not be opened by a second Photon; the probes at the switch check search, and they switch back on an error as always.
- **OSM and search:** at night between 01:00 and 04:59 UTC `update` builds a complete release (new OSM extract, new search index, world tiles taken over) as soon as the active release's OSM extract is six days old, so at least every seven days.

Each publication and each night is tried only once; if the build fails, the active release stays, and `journalctl -u open-maps-update` shows the reason. Turn on after the first active data release:

```sh
systemctl enable --now open-maps-update.timer
systemctl list-timers open-maps-update.timer
```

On a server already set up, copy the timer file from `server_setup.sh` to `/etc/systemd/system/open-maps-update.timer` and load it with `systemctl daemon-reload` and `systemctl restart open-maps-update.timer`; `server_setup.sh` as a whole restarts Docker.

For a DELFI release the real-time data for the DELFI timetable come from the Mobilithek subscription "DELFI-Realtime GTFS-RT Trip Updates" (CC BY-SA 4.0), for DB long-distance still from gtfs.de. The Mobilithek answers only the subscription's machine certificate. The original is readable only by root in `/root/mobilithek/` and never goes into the repository, a log or a chat. `realtime-fetch` reads a copy as `backend/data/secrets/mobilithek.pem` (folder `root:root 711`, file `65534:65534 400`, mounted only into this service and into `traffic-fetch`). Set up once, without displaying the content: `install -d -m 711 /opt/open-maps/backend/data/secrets && install -m 400 -o 65534 -g 65534 /root/mobilithek/client.pem /opt/open-maps/backend/data/secrets/mobilithek.pem`. The certificate is valid until 4.12.2028. If it is missing, MOTIS plans the DELFI trips by timetable. The fetch trusts the Mobilithek server only via the root "Telekom Security TLS RSA Root 2023" (`backend/certificates/`, valid until 2048), which is missing from the image's CA bundle. Why a source currently delivers nothing is in `/status` under `sources.<source>.lastError` (only kind and text of the error). The `/status` of `realtime` shows under `sources`, per source, how fresh it is and how many messages hit no trip of the release (`unmatchedTripUpdates`). Fresh overall means: all sources of the release are fresh. The scheduled times of the DELFI timetable need about 734 MiB in `realtime-fetch` and a good three minutes to load. Trains that the GTFS-RT stream leaves out, `realtime-fetch` adds every five minutes from the subscription "DELFI-Realtime SIRI ET Bahndaten" (CC BY-SA 4.0, same certificate; `backend/siri.py`). SIRI names neither DELFI's trip nor stop IDs: a trip is found by line name and scheduled minutes on the service day, its stops by scheduled minutes in trip order. At least 60 % of the calls that can be told must also lie at their station at that minute, otherwise the report is dropped: on a dense line the trip before or after shares the minutes too, so a report for a trip the timetable lacks would reach it. A call cannot be told when its station is unknown, when the line never stops there in the timetable, or when the timetable gives the stop an ID of its own instead of an IFOPT one (many stops in Hamburg, the Eifel and the Altmark); if the stream has the trip too, the stream wins. If several trips fit equally well, the stops decide: IFOPT IDs directly, EVA numbers via the DELFI IDs that contain them, all others as learned in the running service, anew after a restart. Only a report that is certain without learned numbers teaches: one trip, at least ten scheduled minutes, all of them on that trip, and no stop elsewhere by DELFI's own IDs. A number that is part of a DELFI ID is never learned anew, and one that two reports put at different stations stays unknown until the restart. Trips that DELFI lists twice with the same minutes and stations all get the message. Likewise it adds every five minutes the regional SIRI ET subscriptions VBB, VRR, Nord, Bayern, VRS, RMV, VRN, VVO, NASA, VMT, Saarland, NAH.SH, VMV and Baden-Württemberg (NVBW) (same certificate; the Nord delivery names trips of the next ten days, and the matching checks for each service day whether the trip runs on it): they report every mode, including U-Bahn, trams and buses that the GTFS-RT stream has not or only partly (the Berlin U-Bahn not at all). Their trips are matched against all trips of the timetable, the Bahndaten only against rail trips. Candidates are the line's trips in the hours of the scheduled times, first only those that stop at one of the reported stations; if the line stops at none of the reported stations, a regional subscription looks no further, because line names like "1" or "U2" exist in many cities. On a tie the trip wins in which most stops lie at the reported station by their scheduled minutes: short VBB trips often name only two or three stops at which both directions of a line stop at the same minutes; if an earlier subscription (Bahndaten before the regions in the order above) has the same trip, the earlier one wins. A fetch may take two minutes; the Mobilithek has already needed 23 s to the first byte. `realtime-fetch` reads the stations of all trips from `stop_times.txt` after the first real-time snapshot (a few minutes). Fetching and matching the SIRI subscriptions run in a thread of their own, so the per-minute GTFS-RT fetch does not wait; after every delivery that brings new messages or a different error, the real-time snapshot is rewritten, and a delivery's age counts from its arrival. `/status` shows under `sources.delfi.siri` the total of added trips (`added`) and under `feeds.<subscription>` (`bahn`, `vbb`, `vrr`, `nord`, `bayern`, `vrs`, `rmv`, `vrn`, `vvo`, `nasa`, `vmt`, `saar`, `sh`, `mv`, `bw`) per subscription how many SIRI journeys were matched (`journeys`, `matched`, `unknownLine`, `timesDoNotFit`, `stationsDoNotFit`, `ambiguous`; `domesticJourneys`/`matchedDomestic` only journeys with a German stop, because the Bahndaten also contain trains of neighbouring countries that DELFI does not have), how many regional journeys reported only their plan and were therefore not looked up (`planOnly`), how many of them were newly added (`added`), when it last delivered (`fetched`) and why the last fetch failed (`lastError`). Without a new SIRI snapshot its messages stay valid for 15 minutes; if the Mobilithek reports the delivery as unchanged, it counts as freshly fetched. If a whole round fails, the reason is under `lastError` for every subscription, and the next round runs anyway.

If gtfs.de is unreachable or the latest snapshot is older than five minutes, MOTIS plans by timetable, and the app says there are no live data right now. `realtime` checks the age and reads the snapshot only from the shared volume; so this also holds when the fetch service `realtime-fetch` itself fails or hangs. Measurements are in the [live data evidence](evidence/realtime.md).

`realtime-fetch` drops trips with impossible real-time values; they run by timetable. Impossible means: departing more than ten minutes before the timetable (at the terminus: arriving), which is almost always a wrongly matched vehicle or a date shifted by a day; or, measured against the scheduled times from `stop_times.txt`, covering ten minutes or more of travel time between two consecutive stops (timetable without planned dwell times) in less than a quarter of the time, up to going backwards. For this `realtime-fetch` keeps the scheduled times of all trips in memory (Germany: about 400 MiB, loading at start about 2.5 minutes; for that long there are no live data after a restart). `implausibleTrips` in the `/status` of `realtime` shows how many there currently are.

### Departures of a stop

`POST /departures` answers what leaves from a stop: `{"stop": "<MOTIS id>"}` or `{"point": {"lat", "lon"}, "name": "…"}` for a stop on the map or a search hit (both from OpenStreetMap; the gateway takes the timetable's stop within 250 m whose name holds all words of `name`, after `Hauptbahnhof`/`Hbf`, `Bahnhof`/`Bf`, `Straße`/`Str.`, else the nearest one), optionally `limit` (1 to 20, default 3) and `date`/`time` (local, as for `/transit`; default now). MOTIS' `/api/v6/stoptimes` groups the stop's platforms and the stops of the same name (DELFI's station and gtfs.de's long-distance stop of Köln Hbf) by itself. The answer: `live` (the realtime feed was fresh; otherwise MOTIS is asked with `realtimeMode=OFF` and nothing is live), `stop` (`name`, `id`), `departures` (each with `line`, `mode`, `service` for trains, `color`/`textColor` where the feed has them, `headsign`, `scheduled` and, only with realtime for that ride, `expected` in epoch milliseconds, `live`, `platform` (the live one, else the timetable's, else from the SIRI deliveries as for `/transit`), `cancelled`, `trip`, `stop`) and `lines`: the distinct lines of the departures in the two hours from the time asked (at least those of the departures listed), trains first (long-distance, regional, S-Bahn), then U-Bahn, Stadtbahn, bus, by number. On-demand buses that must be booked are left out. No stop near the point or an unknown id answers 422 `no_stop`, a time outside the timetable 422 `outside_schedule`, MOTIS down 502. Measured on 8.12.2026 through the gateway on the production release (20 requests each): Köln Hbf by name and point 21 ms median (max 26 ms), with 20 departures 24 ms, a small stop 10 ms.

### Ways of a bicycle route

Bicycle routes (`POST /route` without `mode`) carry `bikeMeters` and `roadMeters`, which add up to `meters`, and each step without a street name a `way`: `cycleway`, `path` (also footway, pedestrian zone, bridleway, steps), `track`, `service` or `road`. The gateway asks GraphHopper for the path details `road_class` and `car_access`, both in the running bicycle graph without a rebuild. A way for bicycles is a stretch of class cycleway, path, footway, pedestrian, bridleway, steps or track that cars may not use; a street closed to cars only in the direction ridden (one-way streets open to bicycles both ways) is still a road, and so is any stretch without details. With more than a fifth of the route without details the split is left out. The app reads both fields as optional („Rechts abbiegen auf den Radweg“, „… auf den Weg“, and „Leicht rechts, weiter auf dem Radweg“ or „…, weiter auf dem Weg“ when the step stays on the same kind of unnamed way).

Bicycle graphs are built with heights: before the offline import, `build` downloads the Terrain Tiles of the AWS open data registry (Skadi format, 1 arc second, gzipped, sea included; 199 tiles: Germany's bounds and the Baltic and Skagerrak, where ferry lines of the extract end as far as Oslo and Helsinki; in Germany from EU-DEM and SRTM, attribution in `NOTICE` and on the imprint page) into `data/ground-heights/`, once, and keeps them for later builds; a tile is kept only when it unpacks to 3601 × 3601 heights. The tiles measure the surface, so buildings and trees stand up to 30 m above the streets (a flat route through Berlin climbed 91 m on 10.12.2026); before a tile is kept, an opening over 11 × 11 cells (about 330 m north to south, 200 m east to west) removes every bump narrower than that and keeps slopes and valleys (Berlin route 18 m, the climb to the Königstuhl 472 m instead of 484 m; about 10 s and 0.9 GB per tile). Larger woods stay a few metres high. NASA's own SRTM mirror at OpenTopography, GraphHopper's default, answered 401 on 10.12.2026. The graph's `info.json` names them under `elevation`, and such a release starts `bicycle` with `bicycle-elevation.yml` (`OPEN_MAPS_BICYCLE_CONFIG`); older graphs keep `bicycle.yml`, which `graphhopper.Dockerfile` derives without heights, for GraphHopper refuses a graph whose dimension differs from its config. The profile adds `bike_climb.json`: uphill the bicycle is slower (from 0.9 at 1.5 % to 6 km/h from 10 %), downhill from 4 % a little faster, and a stretch level from end to end but steep in between (a hilltop) counts by its steepest part; so the fastest route goes around a climb when that is quicker, and its duration counts the climb. On a graph with heights bicycle routes also carry `upMeters` and `downMeters` (whole metres), which the app shows under distance and arrival („230 m bergauf, 180 m bergab“).

### Walking routes

`POST /route` with `mode: walk` is answered by the running MOTIS, which also finds the walks of a connection, so both take the same time; there is no graph of its own, and without MOTIS both fail (502). `/status` says `walk: true` under `release` when the gateway takes the mode and the release has MOTIS. The answer has the shape of a bicycle route: `coordinates`, `meters`, `seconds` and `steps`. MOTIS cuts a walk at every crossing path, and leaves turns inside its pieces, so the gateway cuts the way at every corner and condenses it itself (`walk_steps` in `motis.py`), whatever MOTIS' cuts: what goes on more or less ahead is one step, jogs under 15 m go into the steps around them where that hides no turn (a step to the left before a turn to the right stays its own, and so does a last turn into a short way), and a street the way only passes gives it no name. Whatever is joined, the steps add up to the whole way, and a turn is told to the side the way really bends; `UTURN` means it turns back. Stairs are always a step of their own with `way: stairs`, also when they have a name; flights with only a landing between them are one (under 15 m, or up to 30 m straight on, and no other street). MOTIS does not say reliably whether they lead up or down. Climbs do not count into the time.

Reasons in a 422 answer: `too_far` for a walk of more than six hours (MOTIS' upper limit, about 25 km), `no_route` where MOTIS finds no way of up to about 65 km, `outside_area` as for the other modes. MOTIS answers the first two alike, with nothing; the gateway then asks once more at a quicker pace, and a walk found that way is too far (measured 24.12.2026: up to 0.4 s for both questions, a normal walk under 0.05 s). Both questions share a hard time limit of 10 s. An answer that cannot be read, such as a step without its line or steps that do not lead from the start to the end of the way without a gap, is a failure (502), never a reason or a shortened route.

### Traffic jams on motorways

Car routes carry the jams they drive through (`traffic` in the answer of `POST /route` with `mode: car`: per jam `from`/`to` in metres along the route, `delay` in seconds, `road`, `kind`; plus `delay` as the total). The messages come from the Mobilithek subscription "Verkehrsmeldungen BAB" of Autobahn GmbH (DATEX II, a new snapshot every minute). `traffic-fetch` fetches them with the same machine certificate as `realtime-fetch` and writes them to `traffic/current.json` in the volume `traffic`, which the gateway only reads. If the file is older than five minutes or missing, `traffic` is missing from the answer, and the app says nothing about jams.

The messages name the location only as TMC location codes (ALERT-C). They are located with the BASt Location Code List 22.0 (CC BY 4.0), which is converted once on the host into a small table:

```sh
install -d -m 755 /opt/open-maps/backend/data/traffic
curl -fL -o /root/lcl-download.zip 'https://www.bast.de/DE/Themen/Digitales/HF_1/Massnahmen/LCL/lcl-download.zip?__blob=publicationFile&v=2'
cd /opt/open-maps/backend && python3 traffic.py lcl /root/lcl-download.zip data/traffic/lcl.json
```

If the table is missing, `traffic-fetch` waits for it and writes the reason to `traffic/current.json.error`. A jam applies to a route only if all its location points lie, in order of travel, at most 250 m beside it; the opposite carriageway and roads that only cross the motorway do not get it. A jam ends by disappearing from the snapshot.

### Closures, roadworks and accidents (Germany)

`traffic-fetch` also fetches the nationwide Mobilithek subscription "Verkehrsmeldungen" of the traffic information centre NRW (VIZ.NRW, offer 648516815296524288, DATEX II 2.2, same certificate) once a minute and writes to `traffic/nrw.json` (named from when the feed covered NRW only; the gateway reads that name) only what holds now: per situation either a full closure (`closures`) or a notice of roadworks, an accident, an obstruction or congestion on a B, L or K road (`notices`, without a delay), with the report's German text and its place in the direction of travel: the line the report draws along the road (`placed: line`; all 694 of its closures had one on 25.12.2026), else ALERT-C through the same location table (`codes`), else the TPEG coordinates from start to end (`ends`). `both` marks a report for both directions, `slip` says whether it names a slip road or the main carriageway. Reports that name only a point (ramps closed after accidents) count as `unplaced`. Delays on motorways still come only from the motorway feed.

The same process polls municipal DATEX II subscriptions independently every minute with the same certificate. Set `CITY_SUBSCRIPTIONS` in the traffic-fetch container to a space-separated list of subscription IDs in priority order (empty disables them). The defaults in `traffic.py` cover Leipzig, Cologne (works and events), Bremen works, Cologne city works, Kassel, Flensburg, Rüsselsheim, Karlsruhe and Heidekreis. Bremen state reports duplicated VIZ in the sample. Fetch errors and deliveries that are no XML appear in `nrw.json.<subscription>.error`; the last readable delivery is kept until it is five minutes old. The next VIZ snapshot includes deliveries less than five minutes old, rechecking validity even on HTTP 304. VIZ wins on situation ID or when both directed endpoints of active reports in the same category (closure or notice) are within approximately 100 m. The parser also reads linear elements (cut to the section between `fromPoint` and `toPoint` when both count from the element's start) and WGS84 GML lines, taking the first usable line without connecting disjoint sections. Point-only reports and complex recurring schedules remain outside route matching.

Car routes then carry `incidents` (`closures`, `notices`, `avoided`; each with `from`/`to` in metres along the route, `road`, `kind`, `text`). A report with a line counts only where the route follows it, at most 20 m beside it and in an affected direction. This is judged per edge of the road graph, from junction to junction: route and line may not part on the way along an edge, for between two junctions a route cannot leave its road, so a slip road or a fork that runs beside the route for its first metres does not count. Following part of a closure is enough. A named slip road counts for the main carriageway, and the other way round, only when the route covers 60 % of its line. Reports known by their ends count when the route passes both within 30 m on a direct way, those placed by codes like a jam. When a route runs through a closure, the gateway plans it again with one spot of 8 m by 8 m blocked on each closed edge (as near to its middle as GraphHopper sees it: an area counts only when it reaches the box around the edge's two ends), for its road class and only slip roads or only main carriageways, so side streets, the other carriageway and bridges stay open; the new route is taken when it passes fewer closures, and those it avoids are listed under `avoided`. The gateway reads files without `placed` as before, so it is deployed before `traffic-fetch`. This needs planning without contraction hierarchies, over the car graph's landmarks: new car graphs are built with them (`car-landmarks.yml`, measured 7.12.2026: 37 minutes and 1.1 GB more, 4 GiB at the peak), and a release with such a graph starts `car` with that config (`OPEN_MAPS_CAR_CONFIG`). Planning around a closure takes under 1.3 s on short trips and over 20 s across Germany; after 8 s the gateway takes the route through the closure and names it under `closures`. Older car graphs without landmarks do not plan again.

## Measuring

```sh
python3 backend/load_test.py --restart --minutes 30        # on the server: cold after restart, warm, load, memory
python3 backend/load_test.py --endpoint https://HOST       # from outside through TLS and the internet
python3 backend/load_test.py --web 10,25,50 --minutes 3   # website visitors in steps, stops at more than 5 % errors
python3 backend/quality_samples.py                         # on the server: public samples
python3 backend/privacy_check.py https://HOST              # on the server: look for traces in the proxy too
```

`load_test.py` sends only the public samples from `quality_samples.py`, random tiles in the area and transit requests between the sample places. `--web` measures website visitors (map views with parallel tiles, search, route, pauses); result in the [website load test evidence](evidence/website-load.md). Local runs (ARM laptop) only show that the script works, not the capacity of a VPS.

## Trust boundary

- **Under our control:** proxy without access log, container logs turned off, proxy volumes contain only certificates and configuration; checked with `privacy_check.py` through HTTPS. Everything else as in [operations-privacy.md](operations-privacy.md).
- **Not under our control:** the hosting provider sees connection data (IP addresses, times, data volumes), can look into hypervisor memory and disks and keeps its own operational logs. TLS protects the content only in transit, not from the provider.
- **Public:** every Let's Encrypt certificate ends up in public Certificate Transparency logs; hostname and server can be found that way. Whoever knows the address can use the service; rate limiting per sender keeps one sender from exhausting it for everyone else (see below). It is no protection against many senders at once.
- **On the server:** system logs (the operator's SSH logins, packets rejected by the firewall) contain no requests from app users.

## Rate limiting

The gateway limits requests per sender with token buckets ([`LIMITS` in server.py](../backend/server.py)):

| Kind | at once | then | Reason |
| --- | --- | --- | --- |
| Transit | 10 | 1 every 5 s | measured with OTP about 3.4 plans/s on four cores; one sender gets at most a sixteenth of that |
| Bike, car and walking (`/route`) | 30 | 3 every 4 s | one person's planning with corrections; a plan asks for all three |
| Search | 60 | 3/s | suggestions while typing: at most one request per typing pause of 0.3 s |
| Tiles | 600 | 30/s | one map view needs up to a few hundred tiles, panning and zooming keep adding more |

Whoever exceeds it gets `429` with `Retry-After`; the app names the waiting time and keeps the inputs. The sender is the address Caddy sets in `X-Forwarded-For`; Caddy replaces a value sent along with the real peer. Requests without this header come via the loopback port from the server itself (data switch, measurements, checks) and are not throttled. `/status` and `/health` are free.

A shared app key is deliberately not built in: it would sit in the APK and only keep off scanners whose requests the rate limiter catches anyway, but it would cost a second setting next to the endpoint.
