# Gehosteter Betrieb

Stand 25.11.2026, erprobt auf netcup VPS Lite 3 mit Debian 13 für [#20](https://github.com/SpLinD/open-maps/issues/20), seit 25.11.2026 für Suche und Fahrrad in ganz Deutschland ([#36](https://github.com/SpLinD/open-maps/issues/36)) auf VPS Lite 4 hochgestuft (gleicher Host und Hostname). Messwerte, Kosten und offene Befunde stehen im [Betriebsnachweis](evidence/hosted-alpha.md), die für die Weltkarte im [Weltkarten-Nachweis](evidence/world-map.md) und die für Suche und Fahrrad in ganz Deutschland im [Deutschland-Nachweis](evidence/germany.md).

## Zielsystem

- Debian 12/13 oder Ubuntu 24.04, amd64 oder arm64. Alle festgelegten Images (Gateway-Basis, socat, Eclipse Temurin für Photon und GraphHopper, MOTIS, Martin, go-pmtiles, Caddy) gibt es für beide Architekturen, geprüft am 18., 19. und 24.11.2026 anhand der Manifeste. Auf dem Host braucht `update` außer Python auch `zstd` zum Entpacken des Photon-Exports.
- 32 GB RAM, damit Bau und Prüfung eines neuen Datenstands neben dem Betrieb laufen. Gemessen auf dem VPS: Fahrraddienst Deutschland 4,1 GiB, MOTIS (ÖPNV Deutschland) etwa 3 GiB, übrige Dienste unter 1 GiB; der Bau des Fahrradgraphen braucht bis 11,6 GiB zusätzlich (Grenze 16 GB), dabei blieben mindestens 15 GiB frei. Suche Deutschland: Import 53 Minuten für 27,6 Mio. Orte mit Spitze 5,5 GiB (Grenze 8 GB), im Betrieb 754 MiB.
- Etwa 250 GB freie SSD: Weltkacheln rund 87 GB je wöchentlichem Lauf, während eines Downloads zwei Läufe nebeneinander, dazu je Datenstand Suchindex und Graph (ein reiner Fahrplanwechsel teilt den Suchindex des aktiven Stands und braucht nur den Graph), je Suchindex Deutschland 8,9 GB (beim Import zusätzlich 2,4 GB Export) und je Fahrradgraph 2,7 GB, beim Bau zusätzlich 4,6 GB für den Deutschland-Auszug. Gemessen mit Köln–Bonn-Suche: 101 GiB belegt mit einem Lauf und zwei Datenständen, beim Bau eines weiteren Stands rund 7 GiB mehr.
- SSH-Zugang mit Schlüssel. Bestellt wird nur durch den Betreiber.

| Posten | Annahme | Monatlich inkl. 19 % MwSt. |
| --- | --- | --- |
| Server | netcup VPS Lite 4 G12.5s (16 vCores, 32 GB, 640 GB SSD), [Angebotsseite](https://www.netcup.com/en/server/vps/vps-lite-4-g12.5s-iv-1m) | 30,86 € |
| Domain | `quervia.de` bei netcup, `api.quervia.de` für den Dienst | nicht erfasst |
| TLS-Zertifikat | Let's Encrypt über Caddy | 0 € |
| Backups/Snapshots | keine, Neuaufbau aus öffentlichen Quellen | 0 € |
| Importressourcen | Bau auf demselben Server | 0 € |
| **Summe** | | **30,86 €** |

Der Serverpreis ist der tatsächlich bestellte Betrag ohne Einrichtungsgebühr.

## Einrichten

Vom Projektstamm auf dem eigenen Rechner aus; `HOST` ist der Hostname des Servers. Zuerst den eigenen Schlüssel hinterlegen (einmalig mit dem Passwort des Hosters) und den Host-Schlüssel mit dem Fingerprint aus der Bereitstellungsmail vergleichen. Minimale Images haben kein `rsync`, deshalb kommt das Einrichtungsskript per `scp`. Das Repository ist privat, deshalb kommt der Code danach per `rsync` statt `git clone`. Die Ausschlüsse schützen Datenstände und Einstellungen auf dem Server.

```sh
ssh-copy-id root@HOST
scp backend/server_setup.sh root@HOST:/root/ && ssh root@HOST sh /root/server_setup.sh
rsync -a --delete --exclude data/ --exclude .env --exclude proxy.env --exclude 'proxy.env.bak*' --exclude __pycache__ backend/ root@HOST:/opt/open-maps/backend/
```

`server_setup.sh` installiert Docker aus dem offiziellen Docker-Repository, Python, `tmux` und automatische Sicherheitsupdates. Liegt für root ein Schlüssel vor, schaltet es die SSH-Anmeldung per Passwort ab; die Konsole des Hosters nimmt das Passwort weiterhin. Docker speichert standardmäßig keine Containerlogs, auch nicht für von Hand gestartete Container. Die Firewall lässt nur SSH, HTTP und HTTPS zu. Docker veröffentlicht Ports an `ufw` vorbei; der Stack veröffentlicht öffentlich nur 80/443 (Proxy) und 18750 nur auf Loopback.

Ersten Datenstand auf dem Server bauen, in `tmux`, weil ein SSH-Abbruch den Bau sonst beendet:

```sh
cd /opt/open-maps
python3 backend/data_release.py build
python3 backend/data_release.py validate <ID>
python3 backend/data_release.py activate <ID>
```

HTTPS davorschalten, sobald der Stack läuft (der Proxy hängt sich an dessen Netz `open-maps-app_edge`):

```sh
echo OPEN_MAPS_HOST=HOST > backend/proxy.env   # dazu die drei Website-Zeilen, siehe „Website“ unten
docker compose -f backend/compose.proxy.yaml --env-file backend/proxy.env up -d
curl https://HOST/status
```

Caddy holt das Zertifikat selbst über Port 80/443 und erneuert es. Ohne eigene Domain dient der Hostname, den der Hoster vergibt. Ob Let's Encrypt für die Hosterdomain gerade Zertifikate ausstellt (Ratenbegrenzung pro Domain), zeigt sich erst beim Einrichten. Ein Zertifikat direkt auf die IP-Adresse ist ungeprüft. Eine eigene (Sub-)Domain lässt sich später nachziehen; die App braucht dann einen neuen Build:

```sh
./gradlew assembleRelease -PquerviaEndpoint=https://HOST
```

### Eigene Domain

Seit 26.11.2026 erreicht die App den Dienst unter `api.quervia.de` ([#84](https://github.com/SpLinD/open-maps/issues/84)); Tester-APKs haben diesen Namen fest eingebaut, ein Serverumzug ist damit nur eine DNS-Änderung. Bei netcup (CCP → Domains → `quervia.de` → DNS) zeigt ein A-Eintrag `api` auf die IPv4 des Servers. Caddy bedient beide Namen, damit ältere Builds mit dem Hosternamen weiterlaufen; mehrere Namen stehen durch Komma und Leerzeichen getrennt in einer Variable, weil Caddy Umgebungsvariablen vor dem Lesen des Caddyfiles einsetzt:

```sh
echo 'OPEN_MAPS_HOST="api.quervia.de, HOST"' > backend/proxy.env
docker compose -f backend/compose.proxy.yaml --env-file backend/proxy.env up -d
curl https://api.quervia.de/status
```

`up -d` erzeugt nur den Proxy neu, der Stack läuft weiter; die App sieht dabei wenige Sekunden lang keinen Dienst. Das Zertifikat für den neuen Namen holt Caddy selbst, sobald der DNS-Eintrag stimmt.

### Website

Seit [#117](https://github.com/SpLinD/open-maps/issues/117) liefert derselbe Caddy die Website unter `quervia.de` aus; `www.quervia.de` leitet dorthin um. Die gebauten Dateien liegen auf dem Server unter `/opt/open-maps/web/dist` (neben `backend/`, damit der `rsync` des Backends sie nicht löscht), der Gateway ist für die Website unter `/api/` auf demselben Ursprung erreichbar, also ohne CORS. `api.quervia.de` bleibt für die App unverändert. DNS: A-Einträge `@` und `www` auf die IPv4 des Servers.

Seit Phase 5 ([#127](https://github.com/SpLinD/open-maps/issues/127), 04.12.2026) ist die Website öffentlich und für Suchmaschinen offen. Nur die Tester-Seite `/app` und `/downloads/` stehen noch hinter einem Passwort und sagen Suchmaschinen per `X-Robots-Tag` und `robots.txt` ab (Niels: die Tester-APK ist noch nicht für alle); solange blendet die Karte den Hinweis auf die App aus (`APP_PAGE_PUBLIC` in `web/src/main.ts`). Der Passwort-Hash steht nur in `proxy.env` auf dem Server, in einfachen Anführungszeichen, weil Docker Compose `$` sonst als Variable liest. `compose.proxy.yaml` verlangt alle drei Werte; fehlt einer, bricht `up -d` ab, bevor es den laufenden Proxy anfasst.

```sh
docker run --rm caddy:2.11.9-alpine caddy hash-password --plaintext 'PASSWORT'
cat >> backend/proxy.env <<'EOF'
OPEN_MAPS_WEB_HOST=quervia.de
OPEN_MAPS_WEB_USER=quervia
OPEN_MAPS_WEB_PASSWORD_HASH='$2a$14$…'
EOF
docker compose -f backend/compose.proxy.yaml --env-file backend/proxy.env up -d
```

Impressum und Datenschutzerklärung nennen den Betreiber aus `web/operator.json` (Name, Straße, Ort, E-Mail; Vorlage `web/operator.example.json`). Die echte Datei steht nie im Repository (`.gitignore`); für den Deploy liegt sie außerhalb des Repos unter `~/.quervia-release/operator.json` und wird mit `QUERVIA_OPERATOR=~/.quervia-release/operator.json npm --prefix web run build` eingebunden. Ohne Betreiberdatei bricht `npm run build` ab, damit nie Platzhalter online gehen; nur Prüfläufe setzen `QUERVIA_EXAMPLE_OPERATOR=1` (`verify.sh` tut das selbst, wenn keine Datei da ist).

Website bauen und ausliefern, vom Projektstamm auf dem eigenen Rechner (Node.js 22). Neue Dateien gelten sofort. Nach einer Änderung an `compose.proxy.yaml` erzeugt `up -d` den Proxy neu; nach einer Änderung nur am `Caddyfile` meldet `up -d` bloß „Running“, weil Docker die eingebundene Datei nicht vergleicht, und `caddy reload` geht wegen `admin off` nicht. Dann `docker compose -f backend/compose.proxy.yaml --env-file backend/proxy.env restart proxy` (vorher `docker compose … exec proxy caddy validate --config /etc/caddy/Caddyfile`). Beides unterbricht auch `api.quervia.de` für wenige Sekunden:

```sh
npm --prefix web ci && QUERVIA_OPERATOR=~/.quervia-release/operator.json npm --prefix web run build
ssh root@HOST mkdir -p /opt/open-maps/web/dist
rsync -a --delete web/dist/ root@HOST:/opt/open-maps/web/dist/
curl https://quervia.de/api/status
```

Die Tester-APK liegt nicht in `web/dist`, sondern in `/opt/open-maps/web/downloads` (`OPEN_MAPS_DOWNLOADS` in `compose.proxy.yaml`, Standard `../web/downloads`), damit der `rsync --delete` der Website sie nicht löscht und eine neue Version keinen Website-Deploy braucht. Der Proxy liefert den Ordner unter `quervia.de/downloads/` aus (APK als `application/vnd.android.package-archive` zum Speichern, alles mit `no-cache`, kein Verzeichnislisting, versteckte Dateien und Ordner nie), die Seite `quervia.de/app` liest daraus `latest.json`. Hochladen nur mit `scripts/publish-apk.sh` ([release.md](release.md)). Den Ordner legt Docker beim ersten `up -d` selbst an; bis die erste APK hochgeladen ist, sagt die Seite, dass es gerade keine Testversion gibt.

Kacheln unter `quervia.de/api/tiles/…` dürfen im Browser einen Tag bleiben (`Cache-Control: public, max-age=86400`, nur bei 200); die App bekommt sie unter `api.quervia.de` unverändert mit `no-store`. Die Weltkarte der Website nimmt Stil und Ortssymbole aus `web/src/generated/map-style.json`; nach Änderungen an `WorldStyle.kt` oder `PoiSymbols.kt` die Datei mit `UPDATE_SHARED_MAP_DATA=1 ./gradlew testDebugUnitTest --tests '*SharedMapDataTest'` neu erzeugen, sonst schlägt der Test fehl.

`web/tests/e2e.sh` (läuft in `verify.sh` und der CI) startet genau diese Proxy-Konfiguration in Docker mit einem Stellvertreter für den Gateway und prüft Website, Passwort der Tester-Seite, Kopfzeilen, `/api/`, die Download-Seite mit einer Beispiel-APK und dass `api.quervia.de` sich nicht verändert hat.

Lokal lässt sich der Proxy mit `OPEN_MAPS_HOST=localhost OPEN_MAPS_HTTP_PORT=18080 OPEN_MAPS_HTTPS_PORT=18443` erproben. Caddy nimmt dann seine eigene lokale Zertifizierungsstelle (`/data/caddy/pki/authorities/local/root.crt` im Container).

## Betrieb

- **Datenwechsel, Wartung, Rollback** wie im README: `build`, `validate` und `activate` laufen auf dem Server, `rollback` schaltet zurück. Der Proxy ist ein eigenes Compose-Projekt und läuft beim Umschalten weiter; während der Wartung reicht er den 503 des Gateways an die App durch. In den Sekunden, in denen der Gateway selbst neu erzeugt wird, sieht Caddy das Wartungskennzeichen in `data/state` und antwortet selbst mit 503 `maintenance` statt 502. Auf dem VPS dauert ein Wechsel etwa eine Minute.
- **Neuer Fahrradgraph:** `python3 backend/data_release.py build --new-bicycle-graph` in `tmux`, dann `validate` und `activate` wie oben. Jeder Stand braucht den deutschlandweiten Fahrradgraphen; ohne ihn lehnt `build` ab. Jeder neue Stand übernimmt den Graphen des aktiven Stands, und die nächtliche Erneuerung baut ihn alle 27 Tage neu. Ältere Stände ohne MOTIS oder ohne Fahrradgraph (aus der Zeit mit OTP, vor #325) schalten `activate` und `rollback` nicht mehr ein.
- **Auto für ganz Deutschland einschalten:** einmalig in `tmux` `python3 backend/data_release.py build --new-car-graph --keep-active-base`, dann `validate` und `activate`. Der Autograph wird in gemappte Dateien gebaut (gemessen 70 Minuten, 5,4 GiB Heap), der Autodienst liest ihn mit `MMAP_RO` statt ihn in den Heap zu laden: Der Prüfstack teilt sich die Seiten mit dem Live-Dienst, und beim Bau kann der Kernel sie verdrängen. Messwerte in [evidence/car.md](evidence/car.md). Jeder neue Stand übernimmt den Graph; die nächtliche Erneuerung baut ihn alle 27 Tage neu, aber nie in derselben Nacht wie den Fahrradgraphen; ist der Fahrradgraph dran, wartet der Autograph bis zur nächsten vollständigen Erneuerung, etwa eine Woche. Ein `rollback` auf einen Stand ohne Autograph stoppt den Autodienst, und `/status` nennt dann kein Autogebiet.
- **Fahrplan von DELFI (#359):** `python3 backend/data_release.py build --keep-active-base --timetable delfi` baut einen Stand aus DELFIs deutschlandweitem GTFS (Freigabe-Link auf opendata-oepnv.de, wöchentlich, CC BY 4.0) für Regional- und Nahverkehr und aus dem Fernverkehrsfeed von gtfs.de für DB Fernverkehr, dessen Echtzeit DELFI fehlt. Die Fahrten von „DB Fernverkehr AG“ und „DB Fernverkehr (Codesharing)“ nimmt der Bau aus DELFI heraus, samt Halten, Umstiegen und Takten; das Manifest zählt sie unter `timetable.feeds.delfi.leftOut`. Findet er keine, lehnt er ab, sonst führe jeder ICE doppelt. Ohne `--timetable` nimmt `build` den Fahrplan des aktiven Stands, und `update` folgt ihm: bei einem DELFI-Stand den Veröffentlichungen von DELFI und von gtfs.de-Fernverkehr. Der MOTIS-Import darf dafür 20 GB belegen (Probe: Spitze 15,2 GiB). DELFIs `shapes.txt` führt die meisten Fahrten gerade von Halt zu Halt (nur die Bahnhofspunkte, jeder innere doppelt); solche Verläufe lässt der Bau weg (Manifest: `straightShapes`), damit MOTIS die Strecke selbst aus OSM berechnet. Die Prüfung lehnt einen Stand ab, in dem mehr als die Hälfte der Zuglinien in den Probefahrten gerade von Halt zu Halt läuft.
- **Ungefährer Ort beim Start (#186):** Der Gateway beantwortet `GET /locate` aus `backend/data/geoip/de.bin` (DB-IP „IP to City Lite“, nur Deutschland, CC BY 4.0). Die Tabelle baut `python3 backend/geoip.py build` (lädt etwa 130 MB, behält einige MB); danach erneuert sie `data_release.py update` von selbst, sobald DB-IP einen neuen Monat veröffentlicht. Der Gateway liest eine neue Datei beim nächsten Aufruf, ohne Neustart. Fehlt die Tabelle, antwortet `/locate` mit `{"place": null}`, und die Karte startet wie früher. `python3 backend/geoip.py lookup <Adresse>` zeigt, was der Gateway für eine Adresse antworten würde.
- **Stack ganz herunterfahren:** zuerst den Proxy (`docker compose -f backend/compose.proxy.yaml --env-file backend/proxy.env down`), sonst kann Docker das gemeinsame Netz nicht entfernen.
- **Neustart des Servers:** Alle Dienste haben `restart: unless-stopped` und kommen nach einem Reboot von selbst wieder; gemessen 36 s bis `/status`, etwa 90 s bis Routing und Suche antworten.
- **Wiederherstellung nach Serververlust:** Neuen Server wie oben einrichten und einen neuen Datenstand bauen. Es gibt nichts Privates zurückzuspielen; Caddy holt ein neues Zertifikat. Der neue Stand ist nicht bytegleich zum verlorenen, weil Geofabrik und gtfs.de inzwischen neuere Daten liefern; das Manifest hält fest, welche. Ausfallzeit ungefähr Einrichtung plus Bau, auf dem VPS gemessen rund eine Stunde.

## Live-Daten

Fahrpläne und Echtzeitdaten kommen von gtfs.de. Die Echtzeitmeldungen passen nur zum jeweils neuesten Fahrplanstand, und jeder Stand reicht 30 Tage. Außerdem vergibt gtfs.de mit jedem Fahrplan alle Fahrt-IDs neu; bis der neue Stand aktiv ist, passt keine Meldung. Deshalb läuft `data_release.py update` per Timer stündlich, samstags von 00:00 bis 07:45 UTC alle 15 Minuten und von 08:00 bis 12:55 UTC alle fünf Minuten:

- **Neuer Fahrplan:** Der Stand übernimmt OSM-Auszug, Suchindex und Weltkacheln des aktiven Stands und baut nur Fahrplanzuschnitt und Routinggraph neu. Die Prüfung läuft dann ohne eigene Suche, weil der Suchindex des Live-Stacks nicht von einem zweiten Photon geöffnet werden darf; die Suche prüfen die Proben beim Umschalten, die bei einem Fehler wie immer zurückschalten.
- **OSM und Suche:** Nachts zwischen 01:00 und 04:59 UTC baut `update` einen vollständigen Stand (neuer OSM-Auszug, neuer Suchindex, Weltkacheln übernommen), sobald der OSM-Auszug des aktiven Stands sechs Tage alt ist, also spätestens alle sieben Tage.

Jede Veröffentlichung und jede Nacht wird nur einmal versucht; scheitert der Bau, bleibt der aktive Stand, und `journalctl -u open-maps-update` zeigt den Grund. Nach dem ersten aktiven Datenstand einschalten:

```sh
systemctl enable --now open-maps-update.timer
systemctl list-timers open-maps-update.timer
```

Auf einem bereits eingerichteten Server die Timerdatei aus `server_setup.sh` nach `/etc/systemd/system/open-maps-update.timer` übernehmen und mit `systemctl daemon-reload` und `systemctl restart open-maps-update.timer` laden; `server_setup.sh` als Ganzes startet Docker neu.

Bei einem Stand aus DELFI (#359) kommen die Echtzeitdaten für den DELFI-Fahrplan aus dem Mobilithek-Abo „DELFI-Realtime GTFS-RT Trip Updates“ (CC BY-SA 4.0), für DB Fernverkehr weiter von gtfs.de (#361). Die Mobilithek antwortet nur dem Maschinenzertifikat des Abos. Das Original liegt nur für root in `/root/mobilithek/` und kommt nie ins Repo, in ein Log oder einen Chat. `realtime-fetch` liest eine Kopie als `backend/data/secrets/mobilithek.pem` (Ordner `root:root 711`, Datei `65534:65534 400`, nur in diesen Dienst und in `traffic-fetch` eingebunden). Einmalig einrichten, ohne den Inhalt anzuzeigen: `install -d -m 711 /opt/open-maps/backend/data/secrets && install -m 400 -o 65534 -g 65534 /root/mobilithek/client.pem /opt/open-maps/backend/data/secrets/mobilithek.pem`. Das Zertifikat gilt bis 4.12.2028. Fehlt es, plant MOTIS die DELFI-Fahrten nach Fahrplan. Dem Server der Mobilithek vertraut der Abruf nur über die Wurzel „Telekom Security TLS RSA Root 2023“ (`backend/certificates/`, gültig bis 2048), die im CA-Bündel des Images fehlt. Warum eine Quelle gerade nichts liefert, steht in `/status` unter `sources.<Quelle>.lastError` (nur Art und Text des Fehlers). `/status` von `realtime` zeigt unter `sources` je Quelle, wie frisch sie ist und wie viele Meldungen keine Fahrt des Stands treffen (`unmatchedTripUpdates`). Frisch insgesamt heißt: alle Quellen des Stands sind frisch. Die Planzeiten des DELFI-Fahrplans brauchen in `realtime-fetch` etwa 734 MiB und gut drei Minuten zum Laden. Züge, die der GTFS-RT-Strom auslässt, ergänzt `realtime-fetch` alle fünf Minuten aus dem Abo „DELFI-Realtime SIRI ET Bahndaten“ (CC BY-SA 4.0, gleiches Zertifikat; `backend/siri.py`). SIRI nennt weder DELFIs Fahrt- noch Halte-IDs: eine Fahrt wird über Liniennamen und Planminuten am Betriebstag gefunden, ihre Halte über die Planminuten in Fahrtfolge; hat der Strom die Fahrt auch, gilt der Strom. Passen mehrere Fahrten gleich gut, entscheiden die Halte: IFOPT-IDs direkt, EVA-Nummern über die Bahnhöfe, auf denen sie in eindeutig zugeordneten Fahrten lagen (gelernt im laufenden Dienst, nach einem Neustart neu). Fahrten, die DELFI mit gleichen Minuten und Bahnhöfen doppelt führt, bekommen alle die Meldung. Ebenso ergänzt er alle fünf Minuten die regionalen SIRI-ET-Abos VBB, VRR, Nord, Bayern, VRS, RMV, VRN, VVO, NASA, VMT, Saarland, NAH.SH, VMV und Baden-Württemberg (NVBW) (#363, gleiches Zertifikat; die Nord-Lieferung nennt Fahrten der nächsten zehn Tage, die Zuordnung prüft für jeden Betriebstag, ob die Fahrt an ihm fährt): Sie melden alle Verkehrsmittel, auch U-Bahnen, Straßenbahnen und Busse, die der GTFS-RT-Strom nicht oder nur teilweise hat (die Berliner U-Bahn gar nicht). Ihre Fahrten werden allen Fahrten des Fahrplans zugeordnet, die Bahndaten nur Schienenfahrten. Kandidaten sind die Fahrten der Linie in den Stunden der Planzeiten, zuerst nur die, die an einem der gemeldeten Bahnhöfe halten; hält die Linie an keinem der gemeldeten Bahnhöfe, sucht ein regionales Abo nicht weiter, denn Liniennamen wie „1“ oder „U2“ gibt es in vielen Städten. Bei Gleichstand gewinnt die Fahrt, bei der die meisten Halte nach ihren Planminuten am gemeldeten Bahnhof liegen: kurze VBB-Fahrten nennen oft nur zwei, drei Halte, an denen beide Richtungen einer Linie zu denselben Minuten halten; hat ein früheres Abo (Bahndaten vor den Regionen in obiger Reihenfolge) dieselbe Fahrt, gilt das frühere. Ein Abruf darf zwei Minuten dauern, die Mobilithek brauchte schon 23 s bis zum ersten Byte. Die Bahnhöfe aller Fahrten liest `realtime-fetch` nach dem ersten Echtzeitstand aus `stop_times.txt` (einige Minuten). Abruf und Zuordnung der SIRI-Abos laufen in einem eigenen Faden, damit der minütliche GTFS-RT-Abruf nicht wartet; nach jeder Lieferung, die neue Meldungen oder einen anderen Fehler bringt, wird der Echtzeitstand neu geschrieben, und das Alter einer Lieferung zählt ab ihrer Ankunft. `/status` zeigt unter `sources.delfi.siri` die Summe der ergänzten Fahrten (`added`) und unter `feeds.<Abo>` (`bahn`, `vbb`, `vrr`, `nord`, `bayern`, `vrs`, `rmv`, `vrn`, `vvo`, `nasa`, `vmt`, `saar`, `sh`, `mv`, `bw`) je Abo, wie viele SIRI-Fahrten zugeordnet wurden (`journeys`, `matched`, `unknownLine`, `timesDoNotFit`, `ambiguous`; `domesticJourneys`/`matchedDomestic` nur Fahrten mit deutschem Halt, denn die Bahndaten enthalten auch Züge der Nachbarländer, die DELFI nicht hat), wie viele regionale Fahrten nur ihren Plan meldeten und deshalb nicht gesucht wurden (`planOnly`), wie viele davon neu hinzukamen (`added`), wann es zuletzt lieferte (`fetched`) und warum der letzte Abruf scheiterte (`lastError`). Ohne neuen SIRI-Stand bleiben dessen Meldungen 15 Minuten gültig; meldet die Mobilithek die Lieferung als unverändert, gilt sie als neu abgerufen. Scheitert eine ganze Runde, steht der Grund bei jedem Abo unter `lastError`, und die nächste Runde läuft trotzdem.

Ist gtfs.de nicht erreichbar oder der letzte Stand älter als fünf Minuten, plant MOTIS nach Fahrplan, und die App sagt, dass gerade keine Live-Daten vorliegen. Das Alter prüft `realtime`, der den Stand nur aus dem gemeinsamen Volume liest; deshalb gilt das auch, wenn der Abrufdienst `realtime-fetch` selbst ausfällt oder hängt. Messwerte stehen im [Nachweis zu den Live-Daten](evidence/realtime.md).

Fahrten mit unmöglichen Echtzeitwerten lässt `realtime-fetch` weg; sie laufen nach Fahrplan (#116). Unmöglich heißt: mehr als zehn Minuten vor dem Fahrplan abfahren (an der Endhaltestelle: ankommen), was fast immer ein falsch zugeordnetes Fahrzeug oder ein um einen Tag verschobenes Datum ist; oder, gemessen an den Planzeiten aus `stop_times.txt`, an zwei Halten hintereinander zehn Minuten Fahrzeit oder mehr (Fahrplan ohne geplante Standzeiten) in weniger als einem Viertel der Zeit schaffen, bis hin zu rückwärts. Dafür hält `realtime-fetch` die Planzeiten aller Fahrten im Speicher (Deutschland: etwa 400 MiB, Laden beim Start etwa 2,5 Minuten; so lange gibt es nach einem Neustart keine Live-Daten). Wie viele es gerade sind, zeigt `implausibleTrips` in `/status` von `realtime`.

### Staus auf Autobahnen

Autorouten tragen die Staus, durch die sie fahren (`traffic` in der Antwort von `POST /route` mit `mode: car`: je Stau `from`/`to` in Metern entlang der Route, `delay` in Sekunden, `road`, `kind`; dazu `delay` als Summe). Die Meldungen kommen aus dem Mobilithek-Abo „Verkehrsmeldungen BAB“ der Autobahn GmbH (DATEX II, ein neuer Stand pro Minute). `traffic-fetch` holt sie mit demselben Maschinenzertifikat wie `realtime-fetch` und schreibt sie nach `traffic/current.json` im Volume `traffic`, das das Gateway nur liest. Ist die Datei älter als fünf Minuten oder fehlt sie, fehlt `traffic` in der Antwort, und die App sagt nichts über Staus.

Die Meldungen nennen den Ort nur als TMC-Ortscodes (ALERT-C). Verortet werden sie mit der Location Code List 22.0 der BASt (CC BY 4.0), die einmal auf dem Host in eine kleine Tabelle umgewandelt wird:

```sh
install -d -m 755 /opt/open-maps/backend/data/traffic
curl -fL -o /root/lcl-download.zip 'https://www.bast.de/DE/Themen/Digitales/HF_1/Massnahmen/LCL/lcl-download.zip?__blob=publicationFile&v=2'
cd /opt/open-maps/backend && python3 traffic.py lcl /root/lcl-download.zip data/traffic/lcl.json
```

Fehlt die Tabelle, wartet `traffic-fetch` auf sie und schreibt den Grund nach `traffic/current.json.error`. Ein Stau gilt für eine Route nur, wenn alle seine Ortspunkte in Fahrtrichtung der Reihe nach höchstens 250 m neben ihr liegen; die Gegenfahrbahn und Straßen, die die Autobahn nur kreuzen, bekommen ihn nicht. Ein Stau endet, indem er aus dem Stand verschwindet.

### Closures, roadworks and accidents (NRW)

`traffic-fetch` also fetches the Mobilithek subscription "Verkehrsmeldungen" of the traffic information centre NRW (VIZ.NRW, DATEX II 2.2, same certificate) once a minute and writes to `traffic/nrw.json` only what holds now: per situation either a full closure (`closures`) or a notice of roadworks, an accident or an obstruction (`notices`), with the report's German text and its place in the direction of travel (ALERT-C through the same location table, else the TPEG coordinates from start to end). Reports that name only a point (ramps closed after accidents) count as `unplaced`. Jams still come only from the motorway feed, which knows their delay.

Car routes then carry `incidents` (`closures`, `notices`, `avoided`; each with `from`/`to` in metres along the route, `road`, `kind`, `text`), matched like jams. When a route runs through a closure, the gateway plans it again with narrow areas blocked on the closed carriageway only (4 m either side of the route, without the first and last 60 m, for the road class of the closed stretch alone, so bridges over it stay open); the new route is taken when it passes fewer closures, and those it avoids are listed under `avoided`. This needs planning without contraction hierarchies, over the car graph's landmarks: new car graphs are built with them (`car-landmarks.yml`, measured 7.12.2026: 37 minutes and 1.1 GB more, 4 GiB at the peak), and a release with such a graph starts `car` with that config (`OPEN_MAPS_CAR_CONFIG`). Planning around a closure takes under 1.3 s on short trips and over 20 s across Germany; after 8 s the gateway takes the route through the closure and names it under `closures`. Older car graphs without landmarks do not plan again.

## Messen

```sh
python3 backend/load_test.py --restart --minutes 30        # auf dem Server: kalt nach Neustart, warm, Last, Speicher
python3 backend/load_test.py --endpoint https://HOST       # von außen durch TLS und Internet
python3 backend/load_test.py --web 10,25,50 --minutes 3   # Website-Besucher stufenweise, bricht bei mehr als 5 % Fehlern ab
python3 backend/quality_samples.py                         # auf dem Server: öffentliche Stichproben
python3 backend/privacy_check.py https://HOST              # auf dem Server: Spuren auch im Proxy suchen
```

`load_test.py` schickt nur die öffentlichen Stichproben aus `quality_samples.py`, zufällige Kacheln im Gebiet und ÖPNV-Anfragen zwischen den Stichprobenorten. `--web` misst Besucher der Website (Kartenansichten mit parallelen Kacheln, Suche, Route, Pausen); Ergebnis im [Nachweis zum Lasttest der Website](evidence/website-load.md). Lokale Läufe (ARM-Mac) belegen nur, dass das Skript funktioniert, nicht die Kapazität eines VPS.

## Vertrauensgrenze

- **Selbst kontrolliert:** Proxy ohne Access-Log, Containerlogs abgeschaltet, Proxy-Volumes enthalten nur Zertifikate und Konfiguration; geprüft mit `privacy_check.py` durch HTTPS. Alles Weitere wie in [operations-privacy.md](operations-privacy.md).
- **Nicht selbst kontrolliert:** Der Hoster sieht Verbindungsdaten (IP-Adressen, Zeitpunkte, Datenmengen), kann Hypervisor-Speicher und Platten einsehen und führt eigene Betriebslogs. TLS schützt die Inhalte nur auf dem Weg, nicht vor dem Hoster.
- **Öffentlich:** Jedes Let's-Encrypt-Zertifikat landet in öffentlichen Certificate-Transparency-Logs; Hostname und Server sind damit auffindbar. Wer die Adresse kennt, kann den Dienst nutzen; eine Anfragebremse pro Absender verhindert, dass einer ihn für alle anderen auslastet (siehe unten). Ein Schutz gegen viele Absender zugleich ist das nicht.
- **Auf dem Server:** Systemlogs (SSH-Anmeldungen des Betreibers, von der Firewall abgewiesene Pakete) enthalten keine Anfragen von App-Nutzern.

## Anfragebremse

Der Gateway begrenzt Anfragen pro Absender mit Token-Buckets ([`LIMITS` in server.py](../backend/server.py)):

| Art | sofort | danach | Grund |
| --- | --- | --- | --- |
| ÖPNV | 10 | 1 alle 5 s | gemessen mit OTP (bis #325) etwa 3,4 Planungen/s auf vier Kernen; ein Absender bekommt höchstens ein Sechzehntel davon |
| Fahrrad | 20 | 1 alle 2 s | Planung einer Person mit Korrekturen |
| Suche | 60 | 3/s | Vorschläge beim Tippen: höchstens eine Anfrage je Tipp-Pause von 0,3 s |
| Kacheln | 600 | 30/s | ein Kartenbild braucht bis zu einigen hundert Kacheln, Verschieben und Zoomen laufend weitere |

Wer darüber liegt, bekommt `429` mit `Retry-After`; die App nennt die Wartezeit und behält die Eingaben. Absender ist die Adresse, die Caddy in `X-Forwarded-For` setzt; Caddy ersetzt einen mitgeschickten Wert durch die echte Gegenstelle. Anfragen ohne diesen Kopf kommen über den Loopback-Port vom Server selbst (Datenwechsel, Messungen, Prüfungen) und werden nicht gebremst. `/status` und `/health` sind frei.

Ein gemeinsamer App-Schlüssel ist bewusst nicht eingebaut: Er stünde im APK und hielte nur Scanner ab, deren Anfragen die Bremse ohnehin abfängt, kostete aber eine zweite Einstellung neben dem Endpunkt.
