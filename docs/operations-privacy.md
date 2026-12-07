# Betrieb: Egress, Logs, Sicherungen und Löschregeln

Stand 17.11.2026, lokaler Stack aus `backend/compose.yaml`. Gilt für den eigenen Betrieb; was ein Hoster zusätzlich protokolliert, steht unter „Nicht selbst kontrollierbar“.

## Laufzeit-Egress

| Dienst | Netz | Ausgehend | Zweck |
| --- | --- | --- | --- |
| `edge` (socat) | `edge` + `internal` | technisch möglich, Code leitet nur an `gateway:8080` weiter | einziger veröffentlichter Port `127.0.0.1:18750` |
| `proxy` (Caddy, nur gehostet, [hosting.md](hosting.md)) | `edge` | Let's Encrypt für das Zertifikat, sonst nur an `edge:8080` | öffentlich 80/443 mit TLS |
| `gateway` | nur `internal` | keine Route, keine DNS-Auflösung | Suche/Route/ÖPNV/Kacheln an feste interne Dienste |
| `realtime-fetch` | nur `outside` | nur `https://realtime.gtfs.de/realtime-free.pb` und bei DELFI-Ständen die Abos „DELFI-Realtime GTFS-RT“, „DELFI-Realtime SIRI ET Bahndaten“ und die 14 regionalen SIRI-ET-Abos (VBB, VRR, Nord, Bayern, VRS, RMV, VRN, VVO, NASA, VMT, Saarland, NAH.SH, VMV, Baden-Württemberg) auf `mobilithek.info:8443` (mit dem Maschinenzertifikat des Projekts), je einmal pro Minute, SIRI alle fünf Minuten, fester Zeitgeber, ohne Nutzerbezug | schreibt die Echtzeitmeldungen zu den Fahrten des aktiven Stands in das Volume `realtime-snapshot`; kein Weg ins interne Netz, keine eingehenden Anfragen |
| `rental-fetch` (nur Stände mit `rental`, #78) | nur `outside` | nur `https://api.nextbike.net` (Liste der deutschen Systeme, einmal am Tag), `https://gbfs.nextbike.net` und für Call a Bike `https://api.mobidata-bw.de/sharing/gbfs/v2/callabike/…` (GBFS-Feeds, Belegung einmal pro Minute, Stationen und Zonen stündlich), fester Zeitgeber, ohne Nutzerbezug | schreibt die Leihräder in das Volume `rental`, das MOTIS nur liest; ein System, dessen Belegung älter als fünf Minuten ist, fällt aus der Liste; ohne ein einziges System listet eine Gruppe den Platzhalter `keine` ohne Stationen und Räder, weil MOTIS 2.11.4 an einer leeren Liste die Leihrad-Updates für immer einstellt (#354); kein Weg ins interne Netz, keine eingehenden Anfragen |
| `traffic-fetch` | nur `outside` | nur das Abo „Verkehrsmeldungen BAB“ der Autobahn GmbH auf `mobilithek.info:8443` (mit dem Maschinenzertifikat des Projekts), einmal pro Minute, fester Zeitgeber, ohne Nutzerbezug | schreibt die Staus auf Autobahnen, verortet mit der TMC-Ortstabelle der BASt, in das Volume `traffic`, das das Gateway nur liest; kein Weg ins interne Netz, keine eingehenden Anfragen |
| `realtime` | nur `internal` | keine Route, keine DNS-Auflösung | liest das Volume nur und stellt MOTIS und Gateway den Stand bereit; ist er älter als fünf Minuten, einen leeren |
| `search` (Photon), `bicycle`/`car` (GraphHopper), `transit` (MOTIS), `tiles` (Martin) | nur `internal` | keine Route, keine DNS-Auflösung | Suche, Routing, Kacheln |

Docker kann einen Port nicht aus einem `internal`-Netz veröffentlichen (lokal geprüft); deshalb hängt nur der TCP-Weiterleiter `edge` am äußeren Netz. Öffentliche Bulk-Abrufe laufen ausschließlich in `backend/data_release.py build` und `app/prepare_glyphs.py`, getrennt vom Betrieb und nie mit Nutzerparametern; Routinggraph und Suchindex werden mit `--network none` gebaut. Der Abrufdienst `realtime-fetch` ist der einzige Laufzeitdienst außer dem Proxy, der ins Internet darf. Er fragt immer dieselben Dateien ab, auch wenn niemand plant, und nimmt keine Anfragen an; gtfs.de und die Mobilithek sehen deshalb nur die IP des Servers im Minutentakt, die Mobilithek dazu das Maschinenzertifikat des Abos (#361; GTFS-RT minütlich, SIRI ET Bahndaten und die 14 regionalen SIRI-ET-Abos alle fünf Minuten), das nur diesem Dienst lesbar eingebunden ist. Mit den übrigen Diensten teilt er nur das Volume `realtime-snapshot`; MOTIS und Gateway holen über das interne Netz bei `realtime` ab, der das Volume nur liest. Ob gtfs.de neue Fahrpläne veröffentlicht hat, fragt `update` per bedingter HEAD-Anfrage (`If-Modified-Since`) an die Datei der Nahverkehrsfahrpläne: stündlich, samstags von 00:00 bis 07:45 UTC alle 15 Minuten und von 08:00 bis 12:55 UTC alle fünf Minuten, aber nur bis die Veröffentlichung dieses Samstags da ist. Die Nachtabfrage gibt es, weil gtfs.de am 28.11.2026 schon um 02:38 UTC veröffentlichte. Grund ist, dass gtfs.de mit jedem Fahrplan die Fahrt-IDs neu vergibt und die Live-Daten erst nach dem Neubau wieder passen; gtfs.de sieht dabei nur die IP des Servers, samstags höchstens 92 dieser Anfragen. Die Weltkacheln lädt `build` als Ganzes von OpenFreeMap (oder schneidet mit `--world-extract` einen festen Ausschnitt per Range-Abruf); OpenFreeMap sieht dabei nur die IP des Servers, nie, welche Kacheln Nutzer ansehen.

Die GeoIP-Tabelle für den ersten Kartenausschnitt (#186) baut `backend/geoip.py` auf dem Host, nicht in einem Container: `data_release.py update` lädt dafür einmal im Monat, sobald DB-IP den neuen Monat veröffentlicht hat (bis dahin höchstens einmal am Tag ein Versuch), die freie Datei `https://download.db-ip.com/free/dbip-city-lite-<JJJJ-MM>.csv.gz` (CC BY 4.0) und behält daraus nur die Adressbereiche in Deutschland mit der Stadtmitte, auf zwei Nachkommastellen gerundet, in `backend/data/geoip/de.bin`. DB-IP sieht dabei nur die IP des Servers, nie eine Nutzeradresse. Der Gateway liest die Tabelle schreibgeschützt (`/geoip`) und hat weiter keinen Weg ins Internet.

Die App lädt Kacheln, Suche und Routing nur vom eingestellten Endpunkt. Kartenstil und Glyphen (Noto Sans, SIL OFL 1.1, Lizenz unter `assets/glyphs/OFL.txt`) sind Teil der App; die Symbole für Orte wie Restaurants oder Geschäfte zeichnet die App selbst, der Stil lädt kein Sprite. MapLibre sendet keine Telemetrie; fehlgeschlagene Kachel-URLs werden nicht ins Systemlog geschrieben, weil z/x/y den angesehenen Ausschnitt verraten.

## Logs

| Quelle | Was entsteht | Aufbewahrung / Löschung |
| --- | --- | --- |
| Alle Container | stdout/stderr | `logging: driver none` – wird nicht gespeichert, `docker logs` hat nichts zu lesen |
| Proxy (Caddy) | kein Access-Log; Volumes enthalten nur Zertifikate, Schlüssel und automatisch gespeicherte Konfiguration; `data/state` nur lesend für das Wartungskennzeichen | Dateisystem sonst schreibgeschützt |
| Gateway | kein Access-Log, keine Tracebacks (`Server.handle_error`); `/locate` schlägt die Absenderadresse nur nach, ohne sie festzuhalten; die Anfragebremse hält Absender nur im Arbeitsspeicher, als HMAC mit einem bei jedem Start neu gewürfelten Schlüssel (IPv6 je /64), ohne Adressen im Klartext | Zähler verfallen 5 Minuten nach der letzten Anfrage, alles verschwindet beim Neustart; Dateisystem schreibgeschützt |
| Photon | schreibt Meldungen nur auf die Konsole, die Docker verwirft; Suchanfragen landen weder in Dateien noch im Index, das Container-Dateisystem ist schreibgeschützt bis auf `/tmp` (tmpfs) und das Index-Volume | – |
| MOTIS (`transit`) | Meldungen nur auf stdout; liest den Stand schreibgeschützt (`/release:ro`, Container schreibgeschützt bis auf `/tmp`); Importprotokolle unter `motis/data/logs` entstehen nur beim Bau, ohne Nutzerbezug | stdout nicht gespeichert; Importprotokolle mit dem Stand gelöscht |
| Martin | stdout | nicht gespeichert |
| Abrufdienst `rental-fetch` | kein Access-Log, keine Tracebacks; nur die letzten öffentlichen GBFS-Dateien von nextbike und Call a Bike im Volume `rental`, ohne Nutzerbezug | jede Datei wird beim nächsten Abruf in einem Schritt ersetzt; Dateisystem sonst schreibgeschützt |
| Abrufdienst `traffic-fetch` | kein Access-Log, keine Tracebacks; nur die letzten öffentlichen Staumeldungen im Volume `traffic`, ohne Nutzerbezug | wird bei jedem Abruf in einem Schritt ersetzt; Dateisystem sonst schreibgeschützt |
| Abrufdienst `realtime-fetch` und `realtime` | kein Access-Log, keine Tracebacks; nur der letzte öffentliche Echtzeitstand im Volume `realtime-snapshot`, ohne Nutzerbezug | wird bei jedem Abruf ersetzt und beim Start des Abrufdienstes gelöscht; Dateisystem sonst schreibgeschützt |
| Android-App | keine eigenen Logs mit Inhalten; Systemabsturzberichte enthalten Stacktraces, die Fehlermeldungen der App enthalten keine Such- oder Ortsdaten | auf dem Gerät, vom System verwaltet |

Suchanfragen sind reine Lesezugriffe; das Write-Ahead-Log des Suchdienstes enthält deshalb keine Suchtexte (geprüft, siehe unten).

Beim Start fragen App, Website (über `/api/locate`) und Android Auto `GET /locate` (#186), solange sie keinen Standort kennen: ohne Standortfreigabe, oder mit Freigabe, wenn das Gerät keine höchstens 24 Stunden alte Position hat. Die Anfrage hat keinen Inhalt. Der Gateway schlägt nur die Adresse nach, die der TLS-Proxy als letzte in `X-Forwarded-For` eingetragen hat, nie eine vom Client genannte; private, Dokumentations- und ausländische Adressen finden nichts. Die Antwort ist die Stadtmitte oder `null`, mit `Cache-Control: no-store`. Weder Adresse noch Antwort werden gespeichert; die Anfragebremse (10 Anfragen, dann eine alle 10 s) zählt wie bei allen anderen Wegen nur den HMAC. Mit Standortfreigabe öffnet die App die Karte stattdessen an der letzten Position des Geräts und danach am ersten Standort, Android Auto ebenso; die Website nur, wenn der Browser die Freigabe schon hat (`getCurrentPosition`, höchstens einen Tag alt). Das alles bleibt auf dem Gerät bzw. im Browser. `privacy_check.py` schickt auch `/locate` mit den synthetischen Absenderadressen.

Tippt man in der App auf ein Ortssymbol der Karte (#170), schickt sie dessen Namen und die Position des Symbols an `/place`; der Gateway sucht damit nur in einem Kasten von rund 100 m um diesen öffentlichen Ort und gibt Photon die Mitte auf rund 100 m gerundet. Der eigene Standort ist dabei nicht beteiligt. `privacy_check.py` schickt auch diese Anfrage mit Markern. Telefon und Website eines Ortes öffnet die App nur auf Antippen, in der Telefon- bzw. Browser-App.

## Sicherungen

Serverseitig gibt es nichts Privates zu sichern: Routinggraph und Suchindex entstehen vollständig aus öffentlichen Daten, die Weltkacheln sind ein öffentlicher Planet-Lauf; alles mit festgehaltenen Prüfsummen (Manifest je Datenstand unter `backend/data/releases/<ID>/manifest.json`). Empfehlung: keine Backups der Volumes, stattdessen Neuaufbau. Werden Hoster-Snapshots trotzdem genutzt, enthalten sie nur diese öffentlichen Daten; nach einem Datenwechsel alte Snapshots löschen.

In der App sind Cloud-Backup und Geräteübertragung für alle Daten ausgeschlossen (`allowBackup=false`, `data_extraction_rules.xml`). Auf dem Gerät liegen: Endpunkt, Favoriten, letzte Ziele und der MapLibre-Kachelcache (`files/mbgl-offline.db`, zeigt angesehene Kartenbereiche). Löschen über „Letzte Ziele löschen“, Favoriten entfernen, „App-Daten löschen“ oder Deinstallation.

## Nicht selbst kontrollierbar

Ein Hoster kann Verbindungs- und Flow-Daten, Hypervisor- und Snapshot-Daten sowie eigene Betriebslogs führen; das ist eine Vertrauensgrenze, keine technisch ausgeschlossene Einsicht. Ebenso verwalten Docker-Laufzeit und Android eigene Systemlogs (Container-Ereignisse, Absturzberichte) ohne App-Inhalte. Diese Logs sind nicht Teil dieses Dokuments und werden nicht als selbst kontrolliert dargestellt.

## Prüfen

```sh
python3 backend/privacy_check.py
./gradlew connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.realBackend=true
```

`privacy_check.py` (optional mit `https://HOST`, um durch den Proxy zu senden; läuft der Proxy, werden seine Volumes mitgeprüft) schickt Such-, Fahrrad- und ÖPNV-Anfragen, einige davon mit synthetischen Absenderadressen aus Dokumentationsbereichen direkt an den Gateway, mit frischen synthetischen Kennzeichen (Text, Koordinate und Absenderadresse), auch fehlschlagende und kaputte, und sucht die Kennzeichen danach in Container-Logs, allen im Container-Layer geänderten Dateien, Log- und Temp-Verzeichnissen sowie im Postgres-WAL. Schreibgeschützte Einbindungen (Datenstand mit Weltkacheln, Konfiguration) werden übersprungen, weil zur Laufzeit nichts hineingeschrieben werden kann. `OwnServicesOnlyTest` schaltet WLAN und Mobilfunk des Geräts ab, leert den Kachelcache und plant mit beschrifteter Karte und echter Suche eine Route; jede Kartenanfrage muss an den eigenen Endpunkt gehen. Ein zweiter Test sucht einen synthetischen Text und prüft Systemlog und App-Dateien.
