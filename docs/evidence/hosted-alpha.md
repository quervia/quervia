# Hosted alpha: operations evidence

Checked on 19.11.2026 on the server ordered by the operator, guide in [hosting.md](../hosting.md). Data releases `20261119T102916Z` and `20261119T120831Z` (both OSM 18.11.2026 21:21 UTC, VRS `VERSION__20261119_0047`, timetable 02.09.–12.12.2026).

## Target system and costs

- netcup VPS Lite 3 G12.5s: 8 vCores x86_64, 16 GB RAM, 320 GB SSD, Debian 13 (trixie) minimal, IPv4 and IPv6 (today `api.quervia.de`).
- Endpoint `https://api.quervia.de`, certificate from Let's Encrypt (YE2), issued at the proxy's first start, valid until 17.02.2027, renewed by Caddy. HTTP redirects to HTTPS with 308.
- Firewall only 22/tcp, 80/tcp, 443/tcp+udp. SSH only with a key; host key compared with the fingerprint from the provisioning mail before the first login. Within the first hours the journal already showed foreign password attempts (`invalid user elasticsearch`).

| Item | Evidence | Monthly incl. 19 % VAT |
| --- | --- | --- |
| Server | operator's order, no setup fee | €16.66 |
| Domain | none, hosting provider's hostname | €0 |
| TLS | Let's Encrypt | €0 |
| Backups/snapshots | none; rebuild from public sources (see recovery) | €0 |
| Storage | 20 GB of 320 GB used with two data releases | €0 |
| Import resources | build on the same server next to operation | €0 |
| **Total** | | **€16.66**, within the €50 budget |

## Android against the target system

- **A physical phone (Android 17, API 37) on Wi-Fi, without `adb reverse`:** 29 of 29 native checks with `realBackend=true` against the HTTPS endpoint passed. They include:
  - Search with ambiguous results up to the map route, bike, transit with a transfer and time choice.
  - Favourites across a restart, location, error and maintenance flows, accessibility.
  - Area and timetable limits against the real service.
- **Not run:**
  - `OwnServicesOnlyTest`: turns off the network and expects the local endpoint.
  - The test with doubled system font: it would have changed the font size of a private device.
- **Finding and fix:** with the Espresso 3.5.0 used until then, every UI check failed on Android 17 (`InputManager.getInstance` no longer exists). Espresso 3.7.0, Runner 1.7.0 and ext-junit 1.3.0 fix that.
- **Release APK:** built with `-PopenMapsEndpoint=https://api.quervia.de`, installed on the phone and started. The complete map comes from the server (screenshot `hosted-alpha-pixel.png`, removed, see [README](README.md)).

## Load and response times

`load_test.py` sends public samples, random tiles in the area and transit requests between the sample places. Values in ms.

**On the server after restarting the services** (`--restart --minutes 30`), transit day 25.11.2026:

| Pass | Kind | Requests | Errors | Median | p95 | max |
| --- | --- | --- | --- | --- | --- | --- |
| cold | Bike | 4 | 0 | 227 | 914 | 914 |
| cold | Search | 13 | 0 | 48 | 275 | 275 |
| cold | Transit | 5 | 0 | 612 | 3230 | 3230 |
| warm | Bike | 4 | 0 | 132 | 733 | 733 |
| warm | Search | 13 | 0 | 39 | 240 | 240 |
| warm | Transit | 5 | 0 | 576 | 1389 | 1389 |
| load | Tile | 17698 | 0 | 6 | 12 | 399 |
| load | Search | 4451 | 0 | 36 | 149 | 272 |
| load | Bike | 1286 | 0 | 70 | 822 | 1230 |
| load | Transit | 6120 | 0 | 884 | 2611 | 5231 |

The load came from 4 parallel users without pauses over 30 minutes: 16.4 requests/s, 60 % tiles, 15 % random transit requests. Peaks by `docker stats` (every 10 s):

| Service | RAM | CPU |
| --- | --- | --- |
| OTP | 4.7 GiB | 414 % |
| Nominatim | 339 MiB | 67 % |
| Martin | 212 MiB | 12 % |
| Gateway | 24 MiB | 15 % |
| Caddy | 18 MiB | 0 % |
| Forwarder | 2 MiB | 10 % |

**From outside over the internet and TLS** (a laptop, `--minutes 10`, without restart):

| Pass | Kind | Requests | Errors | Median | p95 | max |
| --- | --- | --- | --- | --- | --- | --- |
| load | Tile | 5122 | 0 | 35 | 98 | 183 |
| load | Search | 1298 | 0 | 63 | 194 | 341 |
| load | Bike | 361 | 0 | 87 | 909 | 1120 |
| load | Transit | 1703 | 0 | 965 | 2779 | 5197 |

- **Load throughput:** 14.1 requests/s.
- **Single passes:** search around 50–60 ms median, transit around 0.5 s.
- **Assessment:** the bottleneck is OTP for transit requests; tiles and search are cheap. Four users without pauses equal a multiple of real use; a user count was not measured.

`quality_samples.py 2026-11-25` returns on the server the same results, routes and connections as locally on 17.11. (`private-alpha.md`, removed, see [README](README.md)), at 2–3 times the response times:

| Kind | First / repeated call |
| --- | --- |
| Search | mostly 20–100 ms, „Hauptstraße 1“ cold 597 ms |
| Bike | 43–199 ms |
| Transit | 0.5–1.5 s |
| No route (Aachen → Köln) | 0.8 s |

## Data switch, rollback, restart, recovery

| Step | Duration | For users |
| --- | --- | --- |
| `build` (download, graph, tiles, search index), first release on an empty server | 50 min | no interruption |
| `build` second release, next to running operation and device tests | 51 min | no interruption, device suite green meanwhile |
| `validate` on a separate stack | 81 s / 86 s | no interruption |
| `activate` first release | 55 s | service was not public yet |
| `activate` second release | 65 s | 52 s 503 `maintenance`, plus 2 requests with 502 (finding, fixed) |
| `rollback` to the first release | 67 s | 67 s 503 `maintenance`, then 200 |
| Server restart | 36 s to `/status`, 88 s to route and search | services come back by themselves |

Measured with one request per second from outside against `https://…/search`.

**Finding 502 during the data switch, fixed:** for about 2 seconds the gateway container is recreated. The forwarder accepts connections without anyone answering; Caddy then reports 502, and the app shows a general server error instead of "maintenance". Now Caddy sees the maintenance flag (`data/state`, mounted read-only) and answers with 503 `maintenance` itself in this gap. Checked locally:

| Gateway | Maintenance flag | Caddy's answer |
| --- | --- | --- |
| off | no | 502 |
| off | yes | 503 `maintenance` |
| on | – | gateway's answer |

On the server no 502 appeared at the following rollback.

**Maintenance limit:** the specification allows announced interruptions of up to an hour. The switch interrupts for about a minute; the app explains the maintenance and keeps the inputs. Build and check run next to operation without interruption. Memory did not run short next to the running build; the kernel log contains no OOM kill.

**Recovery:** the first setup was also the trial of a recovery from zero:

1. Empty server, install key, `server_setup.sh` (a few minutes).
2. Code via `rsync`, `build` 50 min, `validate` 81 s, `activate` 55 s.
3. Start the proxy, certificate issued at once.

Downtime after losing the server is therefore about an hour plus provisioning by the hosting provider. There is nothing private to restore. The new release is not byte-identical, because Geofabrik and VRS deliver newer data by then; the manifest records the sources.

## Logs, storage, trust boundary

- **`privacy_check.py https://api.quervia.de` on the server:** no hits after device tests, load runs and samples. It sends 8 synthetic requests through TLS and proxy and finds the markers neither in container logs (turned off) nor in changed files of forwarder, gateway, Nominatim, OTP, Martin and Caddy or in the Postgres WAL.
- **System journal** (32 MB): only SSH logins, rejected SSH attempts and Docker network events with container names, no requests.
- **No backups and dumps.**
- **Hosting provider:** sees connection data (IP addresses, times, data volumes), can look into the VPS's memory and disks and keeps its own operational logs, which cannot be controlled here. TLS protects only the transport. There is no technical barrier against access by the provider.
- **Public:** the certificate is in Certificate Transparency logs, so hostname and service can be found.

## Open findings

- **No access control or rate limiting:** whoever knows the address can use the service and saturate it with transit requests. Rate limiting followed later (`access-protection.md`, removed, see [README](README.md); limits in [hosting.md](../hosting.md#rate-limiting)).
- **After a server restart it takes about 90 s until routing and search answer.** Until then the app gets no maintenance message but a general error with retry.
- **Transit under continuous load:** p95 2.6–2.8 s, single answers up to 5.2 s. Building a data release takes 50 minutes on the VPS instead of 19 locally.
- **Not run against the target system:** `OwnServicesOnlyTest` and the test with doubled system font; the release APK was only started, the suite ran with the debug build.
- **No public release:** the service is a private alpha, not released.
