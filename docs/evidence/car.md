# Car routing for all of Germany

GraphHopper 11.1, profile `car` with turn restrictions and CH, configuration `backend/car.yml`, on the Quervia server (16 cores, 31 GiB RAM, no swap).

## Build (26.11.2026, next to live operation)

| Variant | Duration | Heap (anon) | Page cache | lowest MemAvailable |
|---|---|---|---|---|
| Heap (`RAM_STORE`, `-Xmx12g`) | 65 min | 10.5 GiB | – | 8.4 GiB |
| Heap (`RAM_STORE`, `-Xmx7g`, limit 9g) | 63 min | 7.3 GiB | 1.7 GiB | 11.4 GiB |
| Mapped files (`MMAP`, `-Xmx6g`, limit 10g) | 70 min | 5.4 GiB | 4.2 GiB | 13.4 GiB |

`data_release.py` builds with `MMAP`: the kernel can evict the page cache, but not the heap. The graph is 2.5 GB in every case (`shortcuts_car` 846 MB, `edges` 768 MB, `geometry` 334 MB, `nodes` 281 MB).

## Operation

Measured with the graph in the heap (`-Xmx8g`): 4.6 GiB after 100 requests. Response times (curl, 3 runs, warm): Köln Dom → München Marienplatz 553 km in 0.06–0.09 s, Flensburg → Garmisch 979 km in 0.08–0.11 s, Köln → Bonn 0.01 s; 100 random routes in Germany median 0.025 s, p95 0.051 s.

The car service reads the graph with `MMAP_RO` (heap `-Xmx1g`, limit 4g). On the graph of the Cologne region (92 MB) two services ran side by side on the same files on 27.11.2026, with 230 MiB each, and both answered Köln → Bonn. The graph folder must be mounted writable, because GraphHopper creates its read lock `gh.lock` there even with `MMAP_RO`.

## Data switch

On 26.11.2026 a check stack for a pure timetable switch (bike and MOTIS, search shared) lowered MemAvailable from 19.4 to 11.7 GiB (bike up to 7.0 GiB, MOTIS up to 5.6 GiB). A car service in the heap would add 4.6 GiB each live and in the check stack; about 2.5 GiB would remain. With `MMAP_RO` the live and check services share the pages of the same graph, and each adds only its heap.

The nightly renewal never builds the bike and car graphs in the same night, so two new graphs never start in the check stack at once; the car graph then waits for the next full renewal, about a week.

## First data release with a car graph (27.11.2026)

- Car graph `20261127T112049Z` built with `data_release.py` next to operation: 70 minutes, peak of the build container 7.1 GiB (heap and page cache), graph 2.6 GB.
- Release `20261127T124830Z` (timetable switch on the active search index, with car graph) in the check stack: all probes green, including the four car routes with signpost destinations. The car service used 648 MiB there, MemAvailable fell at most to 11.96 GiB; without a car service it was 11.7 GiB on 26.11.
- Activated with 43 s of maintenance. Afterwards: car service 0.18 GiB right after start, MemAvailable 22 GiB.
- Via `api.quervia.de`: Köln Dom → München Marienplatz 553.4 km in 0.21 s, with steps like „Rechts halten Richtung Frankfurt am Main, Siegburg, Sankt Augustin“ at the Sankt Augustin-West interchange.

Without preloading, the first routes were slow because the pages were first read from disk: 100 random routes in Germany right after activation median 0.68 s, p95 3.6 s, at most 15.2 s; the same routes afterwards median 0.047 s. That is why `car.yml` loads all files into the page cache at start (`graph.dataaccess.mmap.preload`). Measured in a separate container after clearing the page cache: ready after 44 s, then 100 new random routes median 0.029 s, p95 0.068 s, at most 0.25 s.
