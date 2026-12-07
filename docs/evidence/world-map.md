# Weltkarte vom eigenen Server – Nachweis

Geprüft am 19.11.2026 auf dem gehosteten System aus [hosted-alpha.md](hosted-alpha.md) (`https://api.quervia.de`, netcup VPS Lite 3, 8 vCores, 16 GB RAM, 320 GB SSD). Weltkacheln aus dem OpenFreeMap-Planet-Lauf `20261115_080022_pt` (`osm_date` 2026-11-09, 87,5 GB, 276 Mio. adressierte Kacheln, z0–14). Suche und Routing bleiben Köln–Bonn.

Bildschirmfotos von Welt, Tokio, New York, Kairo und Moskau: `world-map-*.png` (siehe [README](README.md)).

## Bau und Platte

| Vorgang | Dauer | Platte (`df`, GiB) |
| --- | --- | --- |
| Vorher: zwei regionale Datenstände | – | 20 |
| Erster Welt-Stand: Planet laden 44 min (≈ 33 MB/s), SHA-256 prüfen 12 min, Graph 4 min, Suchindex 37 min | 93 min | 108 |
| Zweiter Welt-Stand neben aktivem und zwei weiteren Ständen: Planet nicht erneut geladen, Hardlink | 44 min | Spitze 114,7, danach 115 |
| `prune` der beiden regionalen Stände | – | 101 (200 frei) |

Die Plattenspitze wurde alle 15 s gemessen. Planetdatei, beide Welt-Stände: dieselbe Datei mit 3 Hardlinks; ein Stand belegt sonst 527 MB plus 6,7 GB Suchindex-Volume.

Der erste Download-Versuch brach unbemerkt vor dem Ende ab und wurde von der Prüfsumme abgelehnt; der aktive Stand blieb unverändert. Seitdem setzt `build` abgebrochene Downloads per Range-Abruf fort, bis die angekündigte Größe erreicht ist.

## Prüfen, Wechsel, Rollback

| Vorgang | Dauer | Für Nutzer |
| --- | --- | --- |
| `validate` (inkl. Kacheln z0 ganze Welt, z8 auf sechs Kontinenten, Köln, Aachen, Gummersbach) | 91 s / 85 s | keine Unterbrechung |
| `activate` regional → Welt | 67 s | 68 s 503 `maintenance`, kein 502, kein 429 |
| `activate` Welt → zweiter Welt-Stand | 71 s | 70 s 503 `maintenance` |
| `rollback` auf den ersten Welt-Stand | 69 s | 68 s 503 `maintenance`, danach 200 |

Gemessen mit einer Suche alle 2 s von außen (beim ersten Wechsel vom Mac, danach vom Server über seine öffentliche Adresse). Alte regionale Stände passen nicht zum neuen Kartenstil der App und wurden danach gelöscht.

## Last und Speicher

Auf dem Server über den Loopback-Port, Seiten-Cache vorher geleert, 8 pausenlose Nutzer, 5 Minuten, 18,1 Anfragen/s. 60 % Kacheln, davon die Hälfte zufällig um zwölf Städte auf allen Kontinenten (z2–14), die andere Hälfte Köln–Bonn (z10–14):

| Art | Anfragen | Fehler | Median ms | p95 ms | max ms |
| --- | --- | --- | --- | --- | --- |
| Kachel | 3265 | 0 | 7 | 82 | 493 |
| Suche | 826 | 0 | 38 | 147 | 236 |
| Fahrrad | 228 | 0 | 751 | 1739 | 2382 |
| ÖPNV | 1135 | 0 | 1653 | 3817 | 6157 |

- **Martin:** 187 MiB im Leerlauf, Spitze 262 MiB unter Last (Grenze 512 MiB). Die Planetdatei wird nicht in den Speicher geladen, nur angefragte Bereiche liegen im Seiten-Cache.
- **Kacheln von außen über HTTPS (gzip):** z0 Welt 49 KB in 107 ms, z8 Tokio, New York, Sydney, Rio und Moskau 11–177 KB in 92–145 ms, z14 Köln 332 KB in 149 ms.
- **Vergleich:** Gegenüber der regionalen Messung (Kachel-p95 12 ms) ist p95 höher, weil weltweite Kacheln anfangs von der SSD kommen. Fahrrad und ÖPNV sind langsamer, weil doppelt so viele Nutzer gleichzeitig planten.

## App

Emulator (Android 15, API 35) mit App gegen den HTTPS-Endpunkt:

- **`WorldMapTest`:** fährt Köln, Tokio, New York, Rio, Kairo, Moskau (z14) und die ganze Welt an, wartet, bis MapLibre alle Kacheln geladen hat, und verlangt Beschriftungen. Jede Beschriftung muss einen deutschen oder lateinischen Namen aus mitgelieferten Glyphen haben. Alle Anfragen gingen an den eigenen Endpunkt: 42 Kachelanfragen, alle 200, keine von der Anfragebremse gebremst.
- **Gesamte Suite:** 35 von 36 Tests grün gegen den gehosteten Dienst. `OwnServicesOnlyTest` mit abgeschaltetem Netz übersprungen, weil er nur mit lokalem Endpunkt über `adb reverse` geht; lokal lief er grün.

**Befund, behoben:** In Moskau zeigte ein Fußweg „1-“, weil er nur einen kyrillischen Namen hat und der Stil auf `name_int` zurückfiel, für den keine Glyphen mitgeliefert werden. Jetzt bleiben Objekte ohne deutschen oder lateinischen Namen unbeschriftet. Der Test schlug vorher genau an dieser Stelle fehl.

## Datenschutz

`privacy_check.py https://api.quervia.de` auf dem Server: keine synthetischen Suchtexte, Koordinaten oder Absenderadressen in Logs, geänderten Container-Dateien oder dem WAL. Schreibgeschützte Einbindungen überspringt die Prüfung jetzt; vorher durchsuchte sie die 87 GB Weltkacheln über eine Stunde lang. Dass eine absichtlich abgelegte Markierung weiterhin gefunden wird, ist auf dem Server geprüft.

## Offene Befunde

- **Pixel:** Die Gerätetests liefen im Emulator. Auf dem Pixel stehen sie noch aus, weil es nicht angeschlossen war.
- **Kalte Suche:** Direkt nach dem Leeren des Seiten-Caches lief je eine Stichprobensuche im ersten und zweiten Durchlauf in das 10-s-Zeitlimit des Gateways. In drei weiteren Läufen, einer davon wieder mit geleertem Cache, trat das nicht mehr auf. Da die Weltkacheln mit Suche und Routing um den Seiten-Cache konkurrieren, bleibt das zu beobachten.
- **Fremde Schriften:** Orte ohne deutschen oder lateinischen Namen bleiben unbeschriftet, bis die App weitere Glyphen mitliefert.
