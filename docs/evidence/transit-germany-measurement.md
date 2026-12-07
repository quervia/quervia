# ÖPNV für ganz Deutschland – Router-Messung

Gemessen am 26.11.2026 von 08:00 bis 09:30 UTC für [#37](https://github.com/SpLinD/open-maps/issues/37). Der Server ist das gehostete System aus [germany.md](germany.md): netcup VPS Lite 4 mit 16 vCores, 31 GiB RAM und 629 GB Platte. Gemessen wurde neben dem Live-Betrieb, mit dem Skript [`tools/measure_transit.py`](https://github.com/SpLinD/open-maps/blob/cf25970dc879be1249790303212994f88d24c328/tools/measure_transit.py) (seit der Entscheidung für MOTIS entfernt). Jeder Kandidat lief nacheinander in einem eigenen Container mit fester Speichergrenze und 6 CPUs. Ein Wächter hätte den Messcontainer beendet, wenn weniger als 3 GiB RAM oder 60 GB Platte frei gewesen wären. Er musste nie eingreifen.

Nichts am Live-Dienst wurde verändert. `/health` antwortete in allen 169 Prüfungen (alle 30 s) mit 200. Am wenigsten RAM war mit 5,6 GiB beim GraphHopper-Bau für Deutschland frei.

## Quelle

| Feed | Größe gepackt | Halte-Zeiten | Stand |
| --- | --- | --- | --- |
| gtfs.de Fernverkehr `fv_free` | 0,4 MB | 65.329 | 21.11.2026 |
| gtfs.de Regionalverkehr `rv_free` | 15 MB | 2,0 Mio. | 21.11.2026 |
| gtfs.de Nahverkehr `nv_free` | 282 MB (2 GB entpackt) | 38,8 Mio. | 21.11.2026 |
| OSM Deutschland (Geofabrik) | 4,9 GB, MD5 geprüft | – | 25.11.2026 |

Die gtfs.de-Feeds nutzen wir heute schon für Köln–Bonn: Daten von DELFI e.V., CC BY 4.0, öffentlicher Bulk-Abruf ohne Anmeldung, neu jeden Samstag, ein Monat Fahrplan (hier 21.11. bis 21.12.2026). Den offiziellen DELFI-Gesamtfeed gibt es nur nach Registrierung, also nicht als öffentlichen Abruf.

## Ergebnis

Grenzen: Köln–Bonn 8 GiB je Container, Deutschland 16 GiB beim Bau und 12 GiB im Betrieb. Java bekam jeweils 2 GiB weniger als Heap. Stichproben am Mittwoch 02.12.2026 um 08:00, jede zweimal gestellt (erster / zweiter Aufruf).

| Kandidat | Gebiet | Bau | Spitze Bau | Daten | bereit nach | Betrieb | Antwortzeiten |
| --- | --- | --- | --- | --- | --- | --- | --- |
| OTP 2.10 | Köln–Bonn | 234 s | 3,8 GiB | 0,3 GB | 39 s | 2,1 GiB | 246–536 ms |
| MOTIS 2.11.4 | Köln–Bonn | 30 s | 2,2 GiB | 0,5 GB | 10 s | 0,2–0,4 GiB | 42–74 ms |
| GraphHopper 11.1 PT | Köln–Bonn | 131 s | 6,4 GiB | 1,7 GB | 21 s | 4,5–5,7 GiB | 48–2781 ms |
| **MOTIS 2.11.4** | **Deutschland** | **451 s** | **13,2 GiB** | **8,3 GB** | **11 s** | **2,9–3,2 GiB** | **132–744 ms** |
| OTP 2.10 | Deutschland | Abbruch nach 528 s | 14,4 GiB, Heap-OOM bei 14 GiB | – | – | – | – |
| GraphHopper 11.1 PT | Deutschland | Abbruch nach 2833 s | 16,0 GiB, Heap-OOM bei 14 GiB | – | – | – | – |

OTP scheitert schon beim Einlesen der OSM-Knoten (10 % des Deutschland-Auszugs). GraphHopper PT scheitert nach 47 Minuten. Das passt zu Berichten im GraphHopper-Forum, wo GTFS für Deutschland 21 bis 50 GB Heap brauchte. Beide passen mit der 16-GiB-Grenze nicht neben den Betrieb.

## Stichproben

### Köln–Bonn

| Strecke | OTP 2.10 | MOTIS | GraphHopper PT |
| --- | --- | --- | --- |
| Bonn UN Campus → Köln Zoo | 51 min, 2 Umst. (16 → IC 55 → 18); 66 min, 1 Umst. | 87 min, 0 Umst. (16); 67 min, 1 Umst. (RB26 → 18) | 78 min, 2 Umst.; 81 min, 0 Umst. |
| Bonn-Beuel Bf → Bonn Hbf | 18 min (62) | 19 min (62) | 18 min |
| Euskirchen Bf → Köln Dom | 45 min (RE22), 51 min (RB24) | 45 min (RE22), 51 min (RB24) | 42 min; 423 min Fußweg |
| Gummersbach Bf → Siegburg Bf | 103 min, 1 Umst. (RB25 → 557) | 104 min, 1 Umst. (RB25 → 557) | 120 min, 1 Umst.; 495 min Fußweg |
| Aachen Hbf → Köln Dom | 57 min (RE1), 58 min (RE9) | 58 min (RE1), 59 min (RE9) | 75 min; 859 min Fußweg |

MOTIS findet fast überall dieselben Verbindungen wie OTP. Von Bonn UN Campus zum Kölner Zoo zeigt OTP eine Fahrt von 51 Minuten, MOTIS nicht. Beide kommen aber gleich früh an, um 09:21 (siehe Qualitätsvergleich unten). GraphHopper PT schlägt stundenlange reine Fußwege vor und gibt als Linie nur interne GTFS-IDs aus.

### Deutschland (MOTIS)

| Strecke | Verbindungen | ms |
| --- | --- | --- |
| Köln Dom → München Hbf | 268 min, 1 Umst. (ICE 43 → ICE 11); 260 min, 1 Umst. (S11 → ICE 47) | 314 / 363 |
| Hamburg Hbf → Freiburg Hbf | 369 min, direkt (ECE 20); 401 min, 1 Umst. (ICE 22 → ICE 43) | 419 / 377 |
| Berlin Alexanderplatz → Dresden Hbf | 147 min, 1 Umst. (S3 → 27); 182 min, direkt (070) | 302 / 347 |
| Aachen Hbf → Koblenz Hbf | 118 min, 1 Umst. (RE1 → ICE 91); 147 min, 1 Umst. (RE9 → RE5) | 265 / 253 |
| Mainz Hbf → Frankfurt Hbf | 45 min, direkt (S8, RE3) | 215 / 257 |
| Gummersbach Bf → Siegen Hbf | 149 min, 1 Umst. (301 → SB1); 145 min, 3 Umst. (RB25 → R52 → R52 → SB1) | 177 / 137 |
| Flensburg Bf → Garmisch-Partenkirchen Bf | 614 min, 2 Umst. (RE7 → ICE 25 → RB60) | 744 / 697 |
| Bonn UN Campus → Köln Zoo | wie Köln–Bonn | 155 / 236 |
| Aachen Hbf → Köln Dom | wie Köln–Bonn | 156 / 132 |

Alle 9 Stichproben finden Verbindungen: Fernverkehr mit Umstieg, Regionalverkehr über mehrere Verbünde (AVV, VRS, VRM, RMV, VBB, VVO) und eine Strecke quer durch Deutschland.

## Bewertung

Auf diesem Server kann nur MOTIS ganz Deutschland. Der Bau braucht 7,5 Minuten und höchstens 13,2 GiB, im Betrieb liegen 3 GiB. Daneben blieben immer mindestens 14 GiB frei. Auch für Köln–Bonn ist MOTIS sparsamer und etwa fünfmal schneller als OTP.

Ein Wechsel kostet Arbeit:
- Das Gateway (`backend/server.py`) spricht mit der GraphQL-Schnittstelle von OTP: Verbindungen, Fahrtverlauf für die Begleitung, Fahrplanzeitraum und Echtzeit. Diese Teile müssten auf die MOTIS-API (`/api/v5/plan` und Fahrtabfragen) umgestellt werden, mit denselben Antworten an die App.
- Echtzeit: MOTIS liest GTFS-Realtime je Datensatz. Der eigene Abholer (`realtime.py`) könnte bleiben.
- `data_release.py` müsste MOTIS statt OTP bauen, prüfen und umschalten.
- Rad und ÖPNV kombiniert (#78) kann MOTIS als Zu- und Abgang mit dem Rad. Das ist noch nicht gemessen.

## Qualitätsvergleich Köln–Bonn

Am selben Tag von 09:37 bis 10:00 UTC lief [`tools/compare_transit.py`](https://github.com/SpLinD/open-maps/blob/cf25970dc879be1249790303212994f88d24c328/tools/compare_transit.py) (ebenfalls entfernt). Es stellt 32 Strecken im Regierungsbezirk Köln zu 6 Zeitpunkten: Mittwoch 02.12. um 08:00, 13:00, 18:00 und 22:30, Samstag 05.12. um 10:00 und Sonntag 06.12. um 07:00. Gefragt wurden der Live-Gateway mit OTP und ein MOTIS-Messcontainer mit denselben Fahrplänen des Datenstands `20261125T193153Z`. Verglichen wird die früheste Ankunft unter den Vorschlägen, die nicht vor der gewünschten Zeit abfahren.

| 192 Anfragen | Anzahl |
| --- | --- |
| Beide finden eine Verbindung | 190 |
| Nur MOTIS findet eine (Nachtfahrten ab 22:30 aus Gummersbach und Waldbröl) | 2 |
| Nur OTP findet eine | 0 |
| Gleiche Ankunft (±2 min) | 127 |
| MOTIS kommt früher an | 59, im Median 8 min, höchstens 34 min |
| MOTIS kommt später an | 4, im Median 5,5 min, höchstens 30 min |

Antwortzeit im Median: OTP über den Gateway 272 ms, MOTIS direkt 45 ms.

Was dabei auffällt:
- Wo MOTIS früher ankommt, nimmt es meist einen Umstieg mehr in Kauf, zum Beispiel von Köln Neumarkt nach Chorweiler: 18 → S11 bis 08:30 statt S6 direkt bis 08:38.
- Der größte Nachteil von MOTIS: Leverkusen Mitte → Köln Hbf am Sonntag um 07:00. MOTIS fährt mit Bus 152 und S6 bis 08:25, OTP fährt mit der S6 direkt bis 07:54. Auch ein Suchfenster von 60 Minuten ändert daran nichts. Die anderen drei späteren Fälle liegen ebenfalls am Sonntagmorgen und sind 3 bis 7 Minuten später.
- Bonn UN Campus → Köln Zoo um 08:00: Beide finden die früheste Ankunft um 09:21. OTP zeigt drei Verbindungen, die alle um 09:21 ankommen. MOTIS sortiert nach Abfahrt und zeigt vorne zwei langsamere Direktfahrten der Linie 16 (08:00–09:27 und 08:10–09:37), danach RB26 → 18 bis 09:21. Für die App müsste der Gateway mehr Vorschläge holen und die langsamen Direktfahrten aussortieren, wenn eine spätere Abfahrt früher ankommt.

## Last mit MOTIS

4 parallele Nutzer je 5 Minuten, zufällige Strecken und Zeitpunkte, direkt an den MOTIS-Messcontainer (ohne Gateway):

| Gebiet | Anfragen | Fehler | pro Sekunde | Median | p95 | max | Speicher-Spitze |
| --- | --- | --- | --- | --- | --- | --- | --- |
| Köln–Bonn | 21.781 | 0 | 72,6 | 51 ms | 97 ms | 206 ms | 0,7 GiB |
| Deutschland | 3.080 | 0 | 10,3 | 328 ms | 900 ms | 1398 ms | 3,8 GiB |

Zum Vergleich OTP Köln–Bonn über den Gateway in [germany.md](germany.md#last): Median 297 ms, p95 491 ms. Der MOTIS-Bau für Deutschland lief ein zweites Mal in 444 s mit einer Spitze von 13,2 GiB. `/health` des Live-Dienstes antwortete in allen 42 Prüfungen mit 200, frei blieben immer mindestens 14,8 GiB.

Der Sonntagsfall Leverkusen ist geklärt (#90): Der Testpunkt liegt 880 m Luftlinie von Chempark S-Bahn, und MOTIS erlaubt ohne Angabe nur 15 Minuten Zugang. Mit `maxPreTransitTime`/`maxPostTransitTime` 1800 s nimmt MOTIS dieselbe S6 wie OTP; über alle 192 Anfragen kommt damit keine später an als vorher (Median 41 → 55 ms). Der Gateway schickt diese Werte. Die aufgezeichneten Antworten liegen unter `backend/tests/fixtures/motis/`, die Untersuchung in `leverkusen.md` dort.

## Datenstand Deutschland mit MOTIS (#93)

Am 26.11.2026 mit `data_release.py build --router motis --keep-active-base` (Stand 0cd7e33) auf dem Server gebaut und mit `validate` geprüft, nicht aktiviert. Gebaut wurde aus einer Codekopie, deren `data` auf den echten Datenordner zeigt; der Live-Code blieb unverändert, der Update-Timer lief weiter.

| | Wert |
| --- | --- |
| Release | 20261126T105423Z, Suche und Weltkacheln von 20261125T193153Z übernommen |
| Quellen | Geofabrik Deutschland vom 24.11. (4,9 GB, MD5 geprüft), gtfs.de vom 21.11. ungeschnitten |
| Fahrplan | 21.11. bis 21.12.2026, 6.402 + 133.865 + 1.835.946 Fahrten (fv/rv/nv) |
| Bau | Download 61 s, `motis import` 393 s ohne Netz, Spitze 13,1 GiB (Grenze 16g) |
| Größe | Stand 13,5 GB, davon `motis/data` 7,8 GB |
| `validate` | bestanden in 57 s, inklusive Köln–München, Aachen–Koblenz, Mainz–Frankfurt, Berlin–Dresden |
| Speicher in der Prüfung | transit 3,3 GiB, bicycle 3,3 GiB, realtime-fetch 47 MiB; kein Neustart, kein OOM |
| Live-Betrieb | `/health` 67 von 67 Prüfungen 200, frei nie unter 14,4 GiB RAM, aktiver Stand unverändert |

MOTIS lief schreibgeschützt (`read_only`, Stand als `/release:ro`, nur `/tmp` als tmpfs). Das Einlesen der Fahrt-IDs für die Echtzeit braucht deutschlandweit 109 s und 188 MiB (`release_trips()` auf dem Host gemessen); `realtime-fetch` hat deshalb jetzt 1 GiB statt 256 MiB. Nicht gemessen ist der Speicher beim minütlichen Zerlegen des deutschlandweiten Echtzeitfeeds; das zeigt erst der Betrieb.

## Umschaltung und Betrieb (#94)

Am 26.11.2026 gegen 11:35 UTC mit `data_release.py activate 20261126T105423Z` umgeschaltet; vorheriger Stand 20261125T193153Z (OTP) bleibt für `rollback`. `privacy_check.py` bestand lokal und über den öffentlichen Endpunkt.

Lasttest direkt danach, 4 Nutzer, 5 Minuten, 57,8 Anfragen/s, 0 Fehler:

| Art | Median | p95 | max |
| --- | --- | --- | --- |
| ÖPNV | 286 ms | 621 ms | 1333 ms |
| Fahrrad | 13 ms | 46 ms | 175 ms |
| Kacheln | 6 ms | 19 ms | 309 ms |
| Suche | 21 ms | 56 ms | 184 ms |

Speicherspitzen: transit 4,07 GiB, bicycle 6,2 GiB, realtime-fetch 304 MiB. OTP Köln–Bonn lag vorher bei Median 297 ms, p95 491 ms, max 821 ms.

**Echtzeit fehlte zuerst.** Der Dienst `realtime` (Grenze 128 MiB) wurde mit dem deutschlandweiten Feed etwa jede Minute wegen Speicher beendet; MOTIS bekam dadurch in vielen Zyklen keine Daten (`nigiri_gtfsrt_feed_timestamp_seconds` 0). Seit #102 hat er 512 MiB. Beobachtung 10 Minuten nach dem Neustart (12:08–12:18 UTC): kein oom/die, Speicherspitze 177 MiB (128 MiB wären zweimal überschritten worden), `updates_error_total` je Feed konstant, `updates_successful_total` 37 → 48, Feed-Zeitstempel steigen stetig, 126.745 bis 128.378 Fahrten mit Echtzeit, `/health` 20 von 20 mit 200. Daraus der Eintrag in `.claude/reliability.md`.

**Kopfzeiten nach Soll.** Mit `realtimeMode=REALTIME_ANNOTATION_ONLY` plant MOTIS nach Soll: Kopf und Fußwege einer Verbindung behalten die Sollzeiten, nur die Fahrten tragen Echtzeit. Live gemessen: ein IC 55 mit +26 min stand mit 14:40–15:08 im Kopf, kam aber 15:31 an. Seit #104 kommen die fahrenden Verbindungen aus `REALTIME`; die Annotationsabfrage läuft parallel und liefert nur Ausfälle. Die Antworten beider Modi (Bonn–Köln mit Verspätungen, Leipzig–Dresden mit Ausfall) liegen als `rt_*.json` unter `backend/tests/fixtures/motis/`.

Nach dem Ausrollen von #104 (Gateway neu gestartet 12:32 UTC, 5 Minuten ohne oom/die): In 9 von 9 Live-Verbindungen (Bonn–Köln, Köln–München, Leipzig–Dresden) passen Kopf und Fahrten zusammen, z. B. ICE 50 +28 min mit Kopf 14:55–16:12. Die zweite, parallele MOTIS-Abfrage kostet für einen einzelnen Nutzer wenig (Median über je 5 Anfragen: Bonn–Köln 473 ms, Köln–München 863 ms, Leipzig–Dresden 514 ms; vorher 553, 556–743 und 450 ms). Unter Last verdoppelt sie die Zeit: 4 Nutzer, 2 Minuten, 32 Anfragen/s, ÖPNV Median 548 ms, p95 1372 ms, max 2414 ms, 0 Fehler (vorher 286/621/1333 ms).

Offen: Bonn Hbf als Start oder Ziel bindet die Züge nicht an (#106).

Live-Stichprobe 13:50 MEZ (vor #104), alle 200 mit `schedule: realtime`: Bonn Hbf → Köln Hbf 553 ms, Köln Dom → München 596 ms mit ICE 43 +10 min, `/trips` mit `live: true` in 76 ms. Haltestellen ohne Gleis zeigen kein „Gl. -“ mehr. Emulator gegen den Server (`verify.sh --server oepnv oepnv-begleiten fehler`, main e5cc341): TransitFlowTest 8/8, TransitGuidanceFlowTest 2/2, FailureFlowTest 8/8, GatewayAnswersTest 6/6; RealBackendTest erwartete noch München außerhalb des Gebiets und ist mit #104 grün.

## Aufräumen

Die Graphen und alle Messcontainer (`om-measure-*`) sind gelöscht. Auf dem Server liegen noch 5,6 GB in `/root/measure-transit`: die Quellen (5,1 GB), das MOTIS-Programm und die Logs. Die Codekopie `/root/motis93` des #93-Baus ist gelöscht, ihre Logs bleiben. Nach der Messung waren 20 GiB RAM und 408 GB Platte frei.
