# Live-Verspätungen im ÖPNV – Nachweis

Für [#39](https://github.com/SpLinD/open-maps/issues/39). Quellen: Fahrpläne `fv_free`, `rv_free`, `nv_free` und der GTFS-RT-Stream von [gtfs.de](https://gtfs.de/de/realtime/). Messungen vom 20.11.2026.

## Quelle

| | Fahrpläne | Echtzeit |
| --- | --- | --- |
| Lizenz | Creative Commons 4.0, Daten von DELFI e.V. | CC BY-SA 4.0; für den VRS-Raum über SIRI Rhein/Sieg (CC BY-SA) und eine gesonderte Vereinbarung gtfs.de–VRS |
| Gewähr | keine | keine, auch nicht für Verfügbarkeit |
| Aktualisierung | wöchentlich, zuletzt Sa 14.11.2026 09:28 UTC; Zeitraum 30 Tage (hier 14.11.–12.12.2026) | alle 10 s |
| Größe | 266 MB + 11 MB + 0,3 MB gepackt, Nahverkehr 2,0 GB `stop_times.txt` | 29 MB je Stand ungepackt, 5 MB mit gzip (Freitagabend), ETag und Last-Modified |
| Inhalt | keine Linienverläufe (`shapes.txt`), keine Umstiegsregeln (`transfers.txt`) | TripUpdates und ServiceAlerts für ganz Deutschland, `FULL_DATASET` |

Die drei Fahrpläne nutzen dieselben Betreiber-, Linien-, Verkehrstage- und Halte-IDs für verschiedene Dinge (Betreiber `3` ist je nach Datei Dänische Staatsbahnen, Kasbachtalbahn oder Tarifverbund Ortenau); nur die Fahrt-IDs sind über alle drei eindeutig. Deshalb bleiben sie drei getrennte OTP-Feeds (`fv`, `rv`, `nv`), und der Abrufdienst ordnet jede Meldung über die Fahrt-ID ihrem Feed zu.

**Zuordnung:** Alle 40.027 Fahrtmeldungen eines Stands von Freitag 22:22 passten zu einer Fahrt der Fahrpläne vom 14.11. (fv 168, rv 6.001, nv 33.858). Ausfälle kommen als Fahrten, deren Halte alle ausgelassen sind (`SKIPPED`), im Gebiet 11 Regional- und 88 Nahverkehrsfahrten; Zugausfälle im Ganzen (`CANCELED`) kamen nicht vor.

## Zuschnitt auf Köln–Bonn

Rahmen des OSM-Auszugs (5,52–7,79° O, 50,23–51,25° N). Jede Fahrt mit mindestens einem Halt darin bleibt mit allen Halten erhalten, weil Echtzeitmeldungen Halte nach ihrer Position in der ganzen Fahrt benennen.

| Feed | Fahrten | Halte | gepackt | Dauer (Mac) |
| --- | --- | --- | --- | --- |
| Fernverkehr | 1.411 | 329 | 0,1 MB | < 1 s |
| Regionalverkehr | 9.662 | 1.710 | 1,2 MB | 2 s |
| Nahverkehr | 152.788 | 56.849 | 27,9 MB | 56 s |

Zum Vergleich: der bisherige VRS-Fahrplan hatte 37,7 MB gepackt. Routinggraph lokal in 1:45 min, 278 MB, 38.094 Halte.

## Echtzeit in OTP (lokal)

Stand Freitag 22:22, nur Fahrten im Gebiet: fv 69, rv 431, nv 3.623 Meldungen, Zuschnitt in 0,1 s. Davon übernahm OTP beim Nahverkehr 3.373 von 3.552 (95 %). Abgelehnt wurden 171 Meldungen mit Ist-Zeiten, die rückwärts laufen (`NEGATIVE_HOP_TIME`), und 8 ohne Zeiten. Diese Fahrten bleiben beim Fahrplan.

Beispiele:
- IC 55 ab Bonn Hbf 22:44 mit +2 Min.
- RB 48 und RE 5 pünktlich.
- KVB-Linien 5 und 16 mit Live-Daten.
- Eine ausgefallene S6 Köln-Dellbrück 00:08 bietet OTP nicht an, stattdessen die S11 um 00:28.
- Fahrten ohne Meldung (z. B. die S6 um 00:38) erscheinen nach Fahrplan, die App schreibt dort „ohne Live-Daten“.

## Gehostetes System

Datenstand `20261120T214636Z` auf dem Server aus [hosted-alpha.md](hosted-alpha.md), aktiviert am 20.11.2026 um 23:34 per `data_release.py update`. OSM vom 19.11., Fahrpläne gtfs.de vom 14.11., Weltkacheln vom aktiven Stand übernommen.

| Schritt | Wert |
| --- | --- |
| Download (OSM 225 MB, drei Fahrpläne) | 10 s |
| Zuschnitt der Fahrpläne | 127 s |
| Routinggraph | 301 s, Spitze 5,8 GB |
| Suchindex | 2.319 s, Spitze 4,3 GB |
| Validierung | 58 s |
| Wartung beim Umschalten | 64 s |
| Platte | 102 GiB belegt wie vorher; Release-Ordner 0,53 GB plus 6,7 GB Suchvolume |

Der erste Versuch scheiterte am Download, weil Geofabrik den Auszug unter einen neuen Pfad verschoben hat und die alte Adresse auf eine 404-Seite umleitet. Der aktive Stand blieb unverändert. `update` versucht eine Veröffentlichung jetzt erneut, wenn schon der Bau scheitert; nur ein gebauter Stand, der die Prüfung nicht besteht, wird nicht stündlich wiederholt.

- **Live-Daten:** `/status` meldet `"realtime": true`; der Abrufdienst hielt kurz nach dem Start 3.152 Meldungen im Gebiet (fv 54, rv 332, nv 2.766).
- **Timer:** `open-maps-update.timer` ist eingeschaltet und sieht stündlich nach.
- **Datenschutz:** `privacy_check.py https://api.quervia.de` findet keine Kennzeichen, auch nicht im neuen Abrufdienst.

**Lasttest** mit `load_test.py --minutes 5` (4 pausenlose Nutzer, 35,5 Anfragen/s):

| Art | Anfragen | Fehler | Median ms | p95 ms | max ms |
| --- | --- | --- | --- | --- | --- |
| Kachel | 6.426 | 0 | 7 | 27 | 523 |
| Suche | 1.577 | 0 | 38 | 160 | 241 |
| Fahrrad | 445 | 0 | 135 | 750 | 1.040 |
| ÖPNV | 2.215 | 0 | 386 | 670 | 1.196 |

Spitzen: OTP 3,2 GiB (vorher mit VRS 2,3–3,4 GiB), Abrufdienst 80 MiB. ÖPNV ist unter Last schneller als mit dem VRS-Fahrplan (p95 vorher 2,6 s); die Ursache ist nicht untersucht.

**Stichproben** (`quality_samples.py 2026-11-25`) liefern dieselben Verbindungen wie mit VRS ([private-alpha.md](private-alpha.md)). Bonn UN Campus → Köln Zoo bietet jetzt zusätzlich den IC 55 an, weil der Fernverkehr dazugekommen ist, und Aachen → Köln nennt den RE1 statt einer unbenannten Fahrt.

**App:** Emulator gegen den HTTPS-Endpunkt, 39 Tests grün. `connectionsDepartingNowCarryLiveDataFromTheOwnService` verlangt frische Live-Daten und mindestens eine Fahrt mit Live-Zeit; am Abend des 20.11. waren das die RB24 mit +1 Min. bei Ankunft und die Linie 16 pünktlich. Von Hand: Bonn Hbf → Köln Neumarkt um 23:41, die RB26 mit +15 Min., Umstieg in Köln West auf die Linie 4.

Bildschirmfoto: `realtime-app.png` (siehe [README](README.md)).

## Offene Befunde

- **Fahrplanwechsel samstags:** gtfs.de vergibt die Fahrt-IDs mit jedem Fahrplan neu. Zwischen den Ständen vom 14.11. und 21.11. blieben im Gebiet 0 von 1.411 Fern-, 0 von 9.662 Regional- und 125 von 152.788 Nahverkehrs-IDs gleich. Bis zum Neubau passen die Live-Meldungen deshalb nicht mehr, und OTP plant nach Fahrplan. Am 21.11. erschien der Fahrplan um 10:42 Uhr. Der Timer bemerkte ihn um 11:03 Uhr, um 11:46 Uhr war der Stand `20261121T100347Z` aktiv. Danach passten wieder 12.030 Meldungen zu Fahrten im Gebiet. Die Lücke dauerte 64 Minuten, schlimmstenfalls rund 100 (bis zu 60 Minuten, bis der Timer den Fahrplan bemerkt, plus etwa 42 Minuten Bau). Seit #42 fragt der Timer samstags alle fünf Minuten, und ein reiner Fahrplanwechsel übernimmt Suchindex und Weltkacheln, statt den Suchindex neu zu importieren. Gemessen auf dem Server am 28.11.2026: Ziel verfehlt, die Lücke betrug 39 Minuten statt unter 20 (Details unten).

  **Messung 28.11.2026** (nur lesend, Zeiten UTC): gtfs.de veröffentlichte schon nachts, `Last-Modified` fv 02:37:41, nv 02:37:55, rv 02:38:13, und nicht wie angenommen gegen 09:30–10:00. Das Fünf-Minuten-Fenster (samstags 08–12 UTC) griff deshalb nicht. Die stündliche Prüfung um 02:00:22 lag vor der Veröffentlichung, die um 03:00:35 bemerkte sie, führte zuerst `prune` aus und baute dann. Gebaut 03:15:05, validiert 03:16:40, Stand `20261128T030035Z` aktiv um 03:17:15. Die Lücke ab nv betrug also 39 min 20 s: 22 min 40 s bis zur Erkennung, 16 min 40 s für Bau, Prüfung und Umschalten. Ab 08:00 lief der Timer wie geplant alle fünf Minuten, fragte gtfs.de aber nicht mehr, weil die Veröffentlichung dieser Woche schon da war.

  | Schritt | Wert |
  | --- | --- |
  | Download | 6 s |
  | Fahrplanzuschnitt | 10 s |
  | Routinggraph (MOTIS-Import) | 853 s, Spitze Transit 13,7 GB |
  | Kacheln | 0 s (übernommen) |
  | Validierung | 95 s, bestanden, `searchProbed: false` |
  | Wartung beim Umschalten | 35 s |

  `reusedFrom` ist `20261127T234054Z`; Suchindex, Weltkacheln, Fahrrad- und Autograph wurden übernommen. Fahrplanzeitraum 28.11.–28.12.2026. `/status` um 12:31: `"realtime": true`, keine Wartung. Der interne Status von `realtime` um 12:32 zählte 72.584 Fahrtmeldungen (fv 265, rv 8.504, nv 63.814) und 0 ohne passende Fahrt. Das Gebiet ist inzwischen ganz Deutschland, die Zahl ist deshalb nicht mit den 12.030 vom 21.11. vergleichbar. Wie viele Meldungen direkt nach 03:17 passten, ist nicht gemessen, weil die Dienste nicht loggen.
  Der nächtliche Vollbau stand noch nicht an: Der OSM-Auszug ist vom 26.11., nach sechs Tagen ist er in der Nacht zum 02.12. zwischen 01 und 04 UTC fällig. Kein Fehler im Journal.
  Folgerung: Das Prüffenster muss den frühen Samstagmorgen abdecken (diese Woche 02:38) oder den ganzen Samstag. Auch bei sofortiger Erkennung blieben rund 17 Minuten, fast alles MOTIS-Import. Unter 20 Minuten geht es also nur, wenn die Veröffentlichung binnen etwa 3 Minuten bemerkt wird. Seitdem fragt der Timer samstags zusätzlich von 00:00 bis 07:45 UTC alle 15 Minuten. Eine nächtliche Veröffentlichung wie diese ist damit nach höchstens etwa 32 Minuten aktiv; das Ziel von 20 Minuten bleibt nachts bewusst verfehlt, um gtfs.de nicht öfter abzufragen.
- **Linienverläufe:** gtfs.de liefert keine `shapes.txt`. Bus- und Bahnfahrten erscheinen auf der Karte als gerade Linien von Halt zu Halt, Fußwege weiter entlang der Straßen.
- **Ausfälle** ([#43](https://github.com/SpLinD/open-maps/issues/43)): gtfs.de meldet einen Ausfall als Fahrt, deren Halte alle `SKIPPED` sind. OTP ließ solche Fahrten weg, nannte sie aber nicht ausgefallen. Der Abrufdienst schreibt eine Fahrt deshalb nur dann als ganze Fahrt `CANCELED` um, wenn die Meldung jeden ihrer Halte auslässt. In einem Stand vom 23.11. nachmittags betraf das 227 Fahrten im Gebiet (fv 2, rv 14, nv 211); 50 weitere Meldungen ließen alle genannten Halte aus, nannten aber nicht alle Halte der Fahrt. Diese blieben unverändert. Hier markiert OTP die Fahrt mit `realTimeTripState.canceled`, etwa den ausgefallenen Bus 420 ab Overath Bf um 20:05.
  Der Gateway plant mit Live-Daten zuerst einschließlich ausgefallener Fahrten. Ist eine darunter, sucht er ein zweites Mal ohne sie, damit sie keine fahrende Verbindung verdrängt, und setzt die ausgefallenen Verbindungen zwischen die fahrenden. Ohne Ausfall bleibt es bei einer Suche. Die App zeigt „Fällt aus“ und streicht die Zeiten durch. Einzeln ausgelassene Halte zeigt sie nicht, weil OTP sie in der Verbindung nicht ausweist; an solchen Halten steigt niemand ein oder aus.
  Auf dem Server am 23.11. um 16:45: Der Abrufdienst meldete 224 ausgefallene Fahrten im Gebiet (fv 2, rv 17, nv 205). Köln Zollstock Südfriedhof → Gottesweg „jetzt“ zeigt auf dem Pixel 7a die Stadtbahn 12 um 16:52 als ausgefallen, dahinter die fahrenden Bahnen um 17:01 und 17:11. Bonn Hbf → Stadthaus ab 17:38 liefert die ausgefallene 62 um 17:43 zwischen der 62 um 17:41 und der 61 um 17:46. Wo eine fahrende Verbindung früher ankommt, bietet OTP die ausgefallene nicht an, zum Beispiel Bonn Hbf → Beuel.

  Bildschirmfoto: `cancelled-app.png` (siehe [README](README.md)).
- **Abrufdienst fällt aus** ([#44](https://github.com/SpLinD/open-maps/issues/44)): OTP behält Verspätungen, solange sein Updater keine Antwort bekommt. Deshalb holt `realtime-fetch` nur noch ab und schreibt den Stand in ein Volume, und der interne Dienst `realtime` liefert ihn aus und prüft das Alter selbst. Läuft der Abrufdienst nicht oder hängt er, ist der Stand nach fünf Minuten veraltet: `realtime` liefert OTP einen leeren Stand, OTP plant spätestens 30 s später nach Fahrplan, und `/status` meldet `"realtime": false`. Der Abrufdienst hängt dabei nur noch am äußeren Netz. Fällt `realtime` selbst aus, bleibt die alte Lücke; er liest aber nur eine lokale Datei. Auf dem Server am 23.11. geprüft: Abrufdienst um 16:30:47 gestoppt. Der letzte Stand war von 16:29:44, und um 16:34:45 meldete `/status` `"realtime": false`. Um 16:35:27 hatte OTP bei keiner von 40 vorher live versorgten Stichprobenfahrten mehr Live-Zeiten (vorher 36). Nach dem Neustart um 16:35:33 war der Stand um 16:35:54 wieder frisch, und um 16:36:30 hatten wieder 36 der 40 Fahrten Live-Zeiten.
- **Pixel:** Am 23.11. liefen auf dem Pixel 7a gegen den Server 35 von 36 Gerätetests grün; der Ausreißer im Weltkarten-Test ist mit [#45](https://github.com/SpLinD/open-maps/issues/45) behoben.
