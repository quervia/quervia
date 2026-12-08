# Suche und Fahrrad für ganz Deutschland – Nachweis

Geprüft am 25.11.2026 für [#36](https://github.com/SpLinD/open-maps/issues/36) auf dem gehosteten System aus [hosted-alpha.md](hosted-alpha.md) (`https://api.quervia.de`). Der Server ist ein netcup VPS Lite 4 mit 16 vCores, 31 GiB RAM und 629 GB Platte. Live ist der Datenstand `20261125T193153Z` mit OSM-Stand 24.11.2026 und Fahrplan 21.11. bis 21.12.2026. Suche und Fahrrad decken ganz Deutschland ab, ÖPNV bleibt Köln–Bonn. Code-Stand ist Commit `1a7655b` auf dem Branch von PR #77.

## Router-Wahl: zuerst gemessen

Vor dem Bau lief GraphHopper 11.1 in eigenen Containern mit fester Speichergrenze neben dem Betrieb. Gemessen wurden Bau und Betrieb für Deutschland, außerdem der Photon-Import Deutschland:

| Messung | Ergebnis |
| --- | --- |
| GraphHopper-Bau Deutschland (Profil `bike`, CH) | 22 min, Spitze 11,6 GiB, Graph 2,7 GB |
| GraphHopper-Betrieb | 4,1 GiB; Köln–München 0,06–0,08 s, Flensburg–Garmisch 0,13 s |
| Photon-Import Deutschland | 53 min für 27,6 Mio. Orte, Spitze 5,5 GiB, im Betrieb 754 MiB |

Ein OTP-Straßengraph für Deutschland hätte beim Bau 24 GB und mehr gebraucht. Deshalb rechnet nun ein eigener GraphHopper-Dienst die Fahrradrouten. OTP plant nur noch ÖPNV und behält dafür das Straßennetz des Regierungsbezirks Köln.

## Bau, Prüfen, Umschalten

| Vorgang | Dauer | Speicherspitze (alle 30 s) |
| --- | --- | --- |
| `build --new-bicycle-graph`: Fahrradgraph, Suchindex, OTP-ÖPNV-Graph | 2 h 10 min | Fahrradgraph 10,7 GiB, Photon 4,9 GiB, OTP 4,5 GiB; immer mindestens 16 GiB frei |
| `validate` mit Stichproben aus mehreren Bundesländern | 53 s | Fahrrad 3,8 GiB, OTP 2,2 GiB, Suche 0,7 GiB; mindestens 20 GiB frei |
| `activate` | 49 s Wartung, kein Rückschalten | Fahrrad 4,2 GiB, OTP 2,4 GiB; mindestens 23 GiB frei |

Den stündlichen Fahrplan-Timer haben wir für die Dauer angehalten. Danach lief er sofort einmal und meldete keinen neuen Fahrplan. Der vorige Stand `20261124T184608Z` bleibt für einen `rollback` erhalten. Die Platte stieg von 116 auf 209 GB, frei bleiben 395 GB.

`/status` nach dem Umschalten:

```json
"planningAreas": {"search": "Deutschland", "bicycle": "Deutschland", "transit": "Köln–Bonn"}
```

## Speicher je Dienst im Betrieb

| Dienst | nach den Stichproben | Spitze im Lasttest | Grenze |
| --- | --- | --- | --- |
| bicycle (GraphHopper) | 4,2 GiB | 5,4 GiB | 8 GiB |
| otp (nur ÖPNV) | 2,5 GiB | 3,5 GiB | 8 GiB |
| search (Photon) | 909 MiB | 1,0 GiB | 4 GiB |
| tiles | 44 MiB | 407 MiB | 512 MiB |
| gateway, edge, realtime, realtime-fetch, proxy | je unter 70 MiB | je unter 70 MiB | – |

Im Betrieb waren 23 GiB frei.

## Qualitätsstichproben

`quality_samples.py` auf dem Server, Exit 0:

- **Suche:** Köln Hbf, Bonn Hbf, Messe/Deutz, Aachen Dom, Gummersbach, Bad Honnef, Leverkusen Mitte, Euskirchen, Berlin Hbf, Hamburg Hbf, München Marienplatz, Freiburg Münster, Unter den Linden, Düsseldorf Hbf und Koblenz Hbf kommen jeweils als erster Treffer, in 21 bis 202 ms. „Bahnhofstraße 10, Siegburg“ passt. Wien und Amsterdam liefern wie gewollt keinen Treffer.
- **Fahrrad:** 9 von 9 Routen in 12 bis 65 ms, darunter Mainz → Wiesbaden über die Landesgrenze und Köln → Frankfurt mit 189,7 km.
- **ÖPNV Köln–Bonn:** 5 von 5 Verbindungen mit Umstiegen, in 271 bis 513 ms.

Offene Schwächen der Suche:
- „Dresden Frauenkirche“ liefert zuerst ein OSM-Objekt an der Kirche (Brandmeldeanlage), nicht die Kirche selbst.
- Mehrdeutige Adressen ohne Ort wie „Hauptstraße 1“ oder „Am Hof 1“ landen irgendwo in Deutschland, beim ersten Aufruf in 616 bzw. 323 ms. Die App schickt den Kartenausschnitt mit, damit kommen nahe Treffer zuerst.

## Last

`load_test.py --minutes 5` auf dem Server über den Loopback-Port, ohne Neustart, Werte in ms:

| Art | Anfragen | Fehler | Median | p95 | max |
| --- | --- | --- | --- | --- | --- |
| Fahrrad | 1195 | 0 | 13 | 43 | 75 |
| Kachel | 10884 | 0 | 5 | 11 | 268 |
| Suche | 2763 | 0 | 17 | 46 | 81 |
| ÖPNV | 3288 | 0 | 297 | 491 | 821 |

Das sind 4 parallele Nutzer mit 60,4 Anfragen/s. Warm ohne Last lag der Median bei 13 ms für Fahrrad, 23 ms für Suche und 288 ms für ÖPNV.

`load_test.py --endpoint https://… --minutes 2` vom Mac durch Internet und TLS lief warm mit einem Median von 29 ms für Fahrrad, 30 ms für Suche und 270 ms für ÖPNV. Unter Last (152 Anfragen/s von einem Absender) griff die Anfragebremse: 1133 von 1197 Fahrrad- und 3276 von 3300 ÖPNV-Anfragen bekamen `429`, kein Fehler.

Die kalte Messung nach einem Neustart (`--restart`) steht noch aus, weil sie den Live-Dienst kurz unterbricht.

### Anfragebremse

Die Grenzwerte in [hosting.md](../hosting.md#rate-limiting) bleiben unverändert. Eine Fahrradroute kostet mit GraphHopper 13 ms statt vorher über OTP, auch über ganz Deutschland. Die Grenze von 20 sofort und danach einer Route alle 2 s lässt dem Dienst also mehr Reserve als vorher. Suche und ÖPNV kosten so viel wie vorher. Die Bremse wirkte im Test wie vorgesehen.

## Datenschutz

`privacy_check.py https://api.quervia.de` auf dem Server, Exit 0: keine synthetischen Suchtexte, Koordinaten oder Absenderadressen in Logs, geänderten Container-Dateien oder im Suchindex. Geprüft sind alle Dienste einschließlich `bicycle`, dort `/tmp` und der Graph-Ordner. Unter den 16 Anfragen ist eine Fahrradroute mit Ziel in Wien, die den Fehlerweg von GraphHopper abdeckt (422 `outside_area`). Die Route nach München liefert jetzt 200, weil Fahrrad ganz Deutschland abdeckt.

## Android im Emulator

Debug-App aus `1a7655b` gegen den gehosteten Server, Emulator `Medium_Phone_API_35` auf dem Mac. Die Standorte sind erfundene Punkte: Berlin 52.5219, 13.4132 und München Hbf 48.1402, 11.5600. Die Screenshots liegen nur lokal beim Betreiber.

- **Planungsgebiet:** Die Routenleiste zeigt „Karte: ganze Welt. Suche und Fahrrad: Deutschland. ÖPNV bisher nur Köln–Bonn.“
- **Suche:** „Hamburg Hauptbahnhof“ liefert „Hamburg Hauptbahnhof – Historischer Ort · Altstadt, Hamburg“. Die Radroute dorthin vom Berliner Punkt ist 308,4 km lang.
- **Fahrrad Berlin:** Alexanderplatz → Brandenburger Tor, 3,0 km, 11 Min. Die Navigation zeigt „50 m Links abbiegen“.
- **Fahrrad München:** Hbf → Marienplatz, 2,1 km, 9 Min. Die Navigation zeigt „50 m Rechts abbiegen“ und danach rechts auf die Bayerstraße.
- **ÖPNV in Berlin:** Die App sagt klar, dass Start und Ziel außerhalb des Gebiets Köln–Bonn liegen, in dem ÖPNV geplant werden kann.

Geräte-Tests (`connectedDebugAndroidTest` mit `realBackend=true`) liefen 38 min: 57 Tests, 54 bestanden, 2 übersprungen, 1 fehlgeschlagen. Der fehlgeschlagene Test erwartete, dass eine Fahrradroute Köln → München außerhalb des Gebiets liegt. Er prüft die Gebietsgrenze jetzt mit einem Ziel in Wien und ist danach im Emulator grün (Commit `a185d47`). `GatewayAnswersTest` ist grün.
