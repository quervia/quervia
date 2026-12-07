# Lasttest der Website (#127)

27.11.2026, 22:44–22:58 UTC (nachts, kaum echte Nutzer), Release `20261127T124830Z` (Deutschland, MOTIS mit Echtzeit), netcup VPS Lite 4 (32 GB RAM). Gemessen mit `load_test.py --web` (Commit `9e271de`) auf dem Server über den Loopback-Port, also ohne Anfragebremse, wie viele Besucher mit je eigener Adresse. Die Website nutzt dieselben Dienste wie die App unter `/api/`; HTML, Skripte und Glyphen liefert Caddy als statische Dateien und sind hier nicht gemessen.

Ein Besucher: Kartenansicht (12 Kacheln über 6 parallele Verbindungen wie ein Browser) auf Zoom 11, 12, 13, einmal verschieben, Suche beim Tippen (3 Anfragen), eine Fahrrad- (60 %) oder ÖPNV-Route (40 %), Ansicht am Ziel; zwischen den Schritten 2–6 s Pause. 60 % der Ansichten im Raum Köln–Bonn, der Rest irgendwo in Deutschland. Werte in ms.

## 10 gleichzeitige Besucher (3,4 min, 22,2 Anfragen/s, 70 Besuche)

| Art | Anfragen | Fehler | Gebremst | Median | p95 | max |
| --- | --- | --- | --- | --- | --- | --- |
| Kartenansicht (bis zur letzten Kachel) | 350 | 0 | 0 | 26 | 425 | 1280 |
| Kachel | 4200 | 0 | 0 | 11 | 113 | 1245 |
| Suche | 210 | 0 | 0 | 16 | 1264 | 2299 |
| Fahrrad | 42 | 0 | 0 | 16 | 59 | 98 |
| ÖPNV | 28 | 0 | 0 | 1105 | 7351 | 7835 |

Die langsamen ÖPNV- und Suchanfragen fallen in die ersten Minuten (kalte Caches seit dem Datenwechsel am Mittag); in den späteren Stufen sind beide schneller.

## 25 gleichzeitige Besucher (3,4 min, 55,6 Anfragen/s, 178 Besuche)

| Art | Anfragen | Fehler | Gebremst | Median | p95 | max |
| --- | --- | --- | --- | --- | --- | --- |
| Kartenansicht (bis zur letzten Kachel) | 890 | 0 | 0 | 25 | 1037 | 1471 |
| Kachel | 10680 | 0 | 0 | 10 | 97 | 1470 |
| Suche | 534 | 0 | 0 | 14 | 36 | 1075 |
| Fahrrad | 108 | 0 | 0 | 15 | 49 | 60 |
| ÖPNV | 70 | 0 | 0 | 336 | 1230 | 2136 |

## 50 gleichzeitige Besucher (3,5 min, 107,2 Anfragen/s, 353 Besuche)

| Art | Anfragen | Fehler | Gebremst | Median | p95 | max |
| --- | --- | --- | --- | --- | --- | --- |
| Kartenansicht (bis zur letzten Kachel) | 1765 | 0 | 0 | 28 | 1056 | 2085 |
| Kachel | 21180 | 0 | 0 | 11 | 120 | 2071 |
| Suche | 1059 | 0 | 0 | 15 | 45 | 1058 |
| Fahrrad | 198 | 0 | 0 | 15 | 49 | 1044 |
| ÖPNV | 155 | 0 | 0 | 372 | 857 | 1449 |

Spitzen bei 50 Besuchern (`docker stats` alle 10 s): transit 4,2 GiB / 286 % CPU, bicycle 4,3 GiB / 8 %, search 1,9 GiB / 56 %, gateway 48 MiB / 41 %, tiles 332 MiB / 18 %, edge 8 MiB / 28 %. Der Server blieb bei 10 GiB belegt und 20 GiB frei, ohne Swap; kein Container wurde neu gestartet, `/health` antwortete zwischen den Stufen in 2 ms. `realtime-fetch` lag zeitweise bei 100 % CPU, unabhängig von der Stufe (eigener Abrufzyklus).

**Ergebnis:** 50 gleichzeitige Besucher (etwa 350 Besuche in 3,5 Minuten, hochgerechnet 6000 je Stunde) ohne Fehler; eine Kartenansicht steht im Median nach 28 ms, in 95 % der Fälle nach gut einer Sekunde. Mehr als 50 gleichzeitige Besucher sind nicht gemessen.

**Offen:** Ab 25 Besuchern liegen p95 der Kartenansicht und die Maxima von Suche und Fahrrad bei ziemlich genau einer Sekunde, obwohl einzelne Kacheln in p95 unter 120 ms bleiben. Das passt zu einer Wiederholung beim Verbindungsaufbau (TCP-SYN nach 1 s, z. B. bei voller Listen-Warteschlange); nicht untersucht. Im Messaufbau öffnet jede Ansicht bis zu sechs neue Verbindungen, ein Browser hält sie über HTTP/2 offen.

## Von außen

Ein Besucher vom Mac über Internet und TLS gegen `https://api.quervia.de` (`--web 1 --minutes 2`, 5 Besuche): Kartenansicht Median 154, p95 511, max 1055; Kachel Median 62, p95 202; Suche Median 40; Fahrrad Median 38; kein `429`, die Anfragebremse lässt einen Website-Besucher also ungebremst.
