# Quervia

Maps and routes for Germany without tracking: search, bicycle, car and public transport with live delays, as an
Android app (with Android Auto), as a website at [quervia.de](https://quervia.de), and as a backend anyone can run on
their own server.

- **Own services only.** The app and the website talk to one gateway, which answers from its own map tiles, search
  index and routers. No Google services, no analytics, no accounts, no third-party fallbacks.
- **Nothing kept.** The server writes no access logs and stores no searches or routes; favourites and recent places stay
  on the device. Details: [docs/operations-privacy.md](docs/operations-privacy.md).
- **Open data.** OpenStreetMap, the national timetable data of DELFI e.V., realtime feeds and bike sharing data, see
  [Data](#data).

Quervia is a non-commercial project, free of charge and without ads. All user-facing text is German; code, comments
and documentation are English (some older measurement records are still being translated).

## Repository

| Folder | What | Stack |
| --- | --- | --- |
| [`app/`](app) | Android app `de.quervia.app` (min. Android 8, target 16), Android Auto | Kotlin, Jetpack Compose, MapLibre Native |
| [`backend/`](backend) | Gateway, data builds and the Docker Compose stack: tiles, search, bicycle, car and transit routing, realtime, bike sharing | Python, Docker, Caddy, Martin, Photon, GraphHopper, MOTIS |
| [`web/`](web) | Website: map, search, routes, imprint and privacy page | TypeScript, Vite, MapLibre GL JS |
| [`tools/`](tools) | Scripts that record MOTIS answers for the backend tests and measure bike sharing | Python |
| [`docs/`](docs) | Hosting, privacy in operation, critical flows and their tests, brand | Markdown |

App, website and gateway share one API and usually change together, which is why they live in one repository. The
backend runs on its own; see [backend/README.md](backend/README.md).

## Getting started

**Backend.** Needs Docker Compose and, for all of Germany, a server with 32 GB RAM and about 250 GB SSD.
[backend/README.md](backend/README.md) walks through the first data build.

**App.** JDK 17 and the Android SDK (platform 36). Point the app at your backend when building:

```sh
./gradlew assembleDebug                                   # talks to http://127.0.0.1:18750
adb reverse tcp:18750 tcp:18750                           # a backend on your machine, reached from a device or emulator
./gradlew assembleRelease -PquerviaEndpoint=https://api.example.org
```

The endpoint can also be changed in the app. Release builds are signed with the key named in a `keystore.properties`
you keep outside the repository (`app/build.gradle.kts`), otherwise with the debug key.

**Website.** Node.js 22. The imprint and the privacy page name the operator from `web/operator.json`; copy
`web/operator.example.json` and fill in your own details.

```sh
cp web/operator.example.json web/operator.json            # then edit it
npm --prefix web ci && npm --prefix web run dev            # http://localhost:5173, /api goes to 127.0.0.1:18750
npm --prefix web run build                                 # web/dist, served by backend/Caddyfile
```

## Checks

```sh
ruff check . && ruff format --check .                      # Python code style (pip install -r requirements-dev.txt)
mypy                                                       # Types of the gateway modules (mypy.ini)
./gradlew :app:ktlintCheck :app:detekt                     # Kotlin code style; ./gradlew :app:ktlintFormat fixes the layout
npm --prefix web run lint                                  # website code style (Biome); npm --prefix web run format fixes it
python3 backend/tests/parallel.py
./gradlew testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest
./gradlew connectedDebugAndroidTest                        # with an emulator; the tests clear the app's saved places
npm --prefix web run test                                  # website modules in Node, no browser (web/tests/*.test.ts)
QUERVIA_EXAMPLE_OPERATOR=1 npm --prefix web run build && web/tests/e2e.sh   # website and proxy, needs Docker
```

CI runs all of them except the emulator tests for every pull request. The critical flows and the tests that guard them
are listed in [docs/feature-map.md](docs/feature-map.md).

## Data

The repository contains no map, timetable or search data. A backend downloads and builds its own from public sources:
OpenStreetMap (ODbL), OpenMapTiles tiles from OpenFreeMap, timetables of DELFI e.V. via gtfs.de (CC BY 4.0) with
gtfs.de realtime (CC BY-SA 4.0); releases built from DELFI's own timetable take it from opendata-oepnv.de (CC BY 4.0) with
DELFI realtime from the Mobilithek (CC BY-SA), keep gtfs.de for DB long-distance trains and take single days of Bonn and Cologne from the VRS (DL-DE-Zero 2.0); DB-IP Lite (CC BY 4.0) for a rough start position, bike sharing from nextbike and
Call a Bike via MobiData BW, motorway jams of Die Autobahn GmbH and closures, roadworks and accidents of the traffic information centre NRW (VIZ.NRW) via the Mobilithek (DL-DE-Zero 2.0), roadworks and closures off the motorways in NRW of Straßenbau NRW (DL-DE-Zero 2.0), roadworks and closures in Bavaria of the Bayerische Straßenbauverwaltung, Zentralstelle für Verkehrsmanagement (GeoNutzV, data changed), roadworks and closures in Saxony of the Landesamt für Straßenbau und Verkehr des Freistaates Sachsen ([CC BY 4.0](https://creativecommons.org/licenses/by/4.0/), data changed), roadworks and closures in Mecklenburg-Vorpommern of the Landesamt für Straßenbau und Verkehr Mecklenburg-Vorpommern (GeoNutzV, data changed), roadworks and closures of
the cities of Bremen (DL-DE-BY 2.0), Kassel (DL-DE-BY 2.0), Cologne (DL-DE-Zero 2.0), Leipzig, Karlsruhe, Rüsselsheim (GeoNutzV), Flensburg and of the
Heidekreis district via the Mobilithek (licences in NOTICE), placed with the BASt's TMC location list (CC BY 4.0), and heights for bicycle routes from the Terrain Tiles of the AWS open data registry (EU-DEM, Copernicus; SRTM, USGS). Who runs an instance has to credit them where their data is shown; the app and the website
do. Details: [NOTICE](NOTICE).

## Contributing

Issues and pull requests are welcome; please read [CONTRIBUTING.md](CONTRIBUTING.md) first. Security problems go to
the address in [SECURITY.md](SECURITY.md), not to a public issue.

Issue and pull request numbers (`#238`) and links to `SpLinD/open-maps` in the code and docs of the first commit refer
to the project's earlier, private tracker, not to this repository.

## License

The code is licensed under the [GNU Affero General Public License 3.0](LICENSE). If you run a modified version as a
service, its users are entitled to its source. The name Quervia and its logo are not part of that licence; forks use
their own ([TRADEMARK.md](TRADEMARK.md)).

## Auf Deutsch

Quervia ist eine Karten- und Routen-App für Deutschland ohne Tracking: Suche, Fahrrad, Auto und ÖPNV mit Echtzeit, als
Android-App, als Website [quervia.de](https://quervia.de) und als Backend zum Selbstbetreiben. Der Code steht unter der
AGPL-3.0. Fehler und Wünsche gern als Issue, auf Deutsch oder Englisch.
