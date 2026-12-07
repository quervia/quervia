# Autorouting für ganz Deutschland

GraphHopper 11.1, Profil `car` mit Abbiegeverboten und CH, Konfiguration `backend/car.yml`, auf dem Quervia-Server (16 Kerne, 31 GiB RAM, kein Swap).

## Bau (26.11.2026, neben dem laufenden Betrieb)

| Variante | Dauer | Heap (anon) | Seitencache | kleinstes MemAvailable |
|---|---|---|---|---|
| Heap (`RAM_STORE`, `-Xmx12g`) | 65 min | 10,5 GiB | – | 8,4 GiB |
| Heap (`RAM_STORE`, `-Xmx7g`, Grenze 9g) | 63 min | 7,3 GiB | 1,7 GiB | 11,4 GiB |
| gemappte Dateien (`MMAP`, `-Xmx6g`, Grenze 10g) | 70 min | 5,4 GiB | 4,2 GiB | 13,4 GiB |

`data_release.py` baut mit `MMAP`: Der Seitencache lässt sich vom Kernel verdrängen, der Heap nicht. Der Graph ist in allen Fällen 2,5 GB groß (`shortcuts_car` 846 MB, `edges` 768 MB, `geometry` 334 MB, `nodes` 281 MB).

## Betrieb

Gemessen mit dem Graph im Heap (`-Xmx8g`): 4,6 GiB nach 100 Anfragen. Antwortzeiten (curl, 3 Läufe, warm): Köln Dom → München Marienplatz 553 km in 0,06–0,09 s, Flensburg → Garmisch 979 km in 0,08–0,11 s, Köln → Bonn 0,01 s; 100 zufällige Strecken in Deutschland Median 0,025 s, p95 0,051 s.

Der Autodienst liest den Graph mit `MMAP_RO` (Heap `-Xmx1g`, Grenze 4g). Auf dem Graph des Regierungsbezirks Köln (92 MB) liefen am 27.11.2026 zwei Dienste auf denselben Dateien nebeneinander, mit je 230 MiB, und beantworteten beide Köln → Bonn. Der Graphordner muss beschreibbar eingebunden sein, weil GraphHopper dort auch mit `MMAP_RO` seine Lesesperre `gh.lock` anlegt.

## Datenwechsel

Ein Prüfstack eines reinen Fahrplanwechsels (Fahrrad und MOTIS, Suche geteilt) senkte MemAvailable am 26.11.2026 von 19,4 auf 11,7 GiB (Fahrrad bis 7,0 GiB, MOTIS bis 5,6 GiB). Ein Autodienst im Heap käme live und im Prüfstack je mit 4,6 GiB dazu; es blieben etwa 2,5 GiB. Mit `MMAP_RO` teilen sich Live- und Prüfdienst die Seiten desselben Graphen, dazu kommt je nur der Heap.

Die nächtliche Erneuerung baut Fahrrad- und Autograph nie in derselben Nacht, damit nie zwei neue Graphen gleichzeitig im Prüfstack starten; der Autograph wartet dann bis zur nächsten vollständigen Erneuerung, etwa eine Woche.

## Erster Datenstand mit Autograph (27.11.2026)

- Autograph `20261127T112049Z` über `data_release.py` gebaut, neben dem Betrieb: 70 Minuten, Spitze des Bau-Containers 7,1 GiB (Heap und Seitencache), Graph 2,6 GB.
- Stand `20261127T124830Z` (Fahrplanwechsel auf dem aktiven Suchindex, mit Autograph) im Prüfstack: alle Proben grün, auch die vier Autorouten mit Wegweiserzielen. Der Autodienst belegte dort 648 MiB, MemAvailable fiel höchstens auf 11,96 GiB; ohne Autodienst waren es am 26.11. 11,7 GiB.
- Aktiviert mit 43 s Wartung. Danach: Autodienst 0,18 GiB direkt nach dem Start, MemAvailable 22 GiB.
- Über `api.quervia.de`: Köln Dom → München Marienplatz 553,4 km in 0,21 s, mit Schritten wie „Rechts halten Richtung Frankfurt am Main, Siegburg, Sankt Augustin“ am Dreieck Sankt Augustin-West.

Ohne Vorladen kamen die ersten Routen langsam, weil die Seiten erst von der Platte gelesen wurden: 100 zufällige Strecken in Deutschland direkt nach dem Aktivieren Median 0,68 s, p95 3,6 s, höchstens 15,2 s; dieselben Strecken danach Median 0,047 s. Deshalb lädt `car.yml` alle Dateien beim Start in den Seitencache (`graph.dataaccess.mmap.preload`). Gemessen in einem eigenen Container nach geleertem Seitencache: bereit nach 44 s, dann 100 neue zufällige Strecken Median 0,029 s, p95 0,068 s, höchstens 0,25 s.
