# Gehostete Alpha – Betriebsnachweis

Geprüft am 19.11.2026 auf dem vom Betreiber bestellten Server, Anleitung in [hosting.md](../hosting.md). Datenstände `20261119T102916Z` und `20261119T120831Z` (beide OSM 18.11.2026 21:21 UTC, VRS `VERSION__20261119_0047`, Fahrplan 02.09.–12.12.2026).

## Zielsystem und Kosten

- netcup VPS Lite 3 G12.5s: 8 vCores x86_64, 16 GB RAM, 320 GB SSD, Debian 13 (trixie) minimal, IPv4 und IPv6 (heute `api.quervia.de`).
- Endpunkt `https://api.quervia.de`, Zertifikat von Let's Encrypt (YE2), ausgestellt beim ersten Start des Proxys, gültig bis 17.02.2027, Erneuerung durch Caddy. HTTP leitet mit 308 auf HTTPS um.
- Firewall nur 22/tcp, 80/tcp, 443/tcp+udp. SSH nur mit Schlüssel; Host-Schlüssel vor der ersten Anmeldung mit dem Fingerprint aus der Bereitstellungsmail verglichen. Schon in den ersten Stunden standen fremde Passwortversuche (`invalid user elasticsearch`) im Journal.

| Posten | Beleg | Monatlich inkl. 19 % MwSt. |
| --- | --- | --- |
| Server | Bestellung des Betreibers, keine Einrichtungsgebühr | 16,66 € |
| Domain | keine, Hostname des Hosters | 0 € |
| TLS | Let's Encrypt | 0 € |
| Backups/Snapshots | keine; Neuaufbau aus öffentlichen Quellen (siehe Wiederherstellung) | 0 € |
| Speicher | 20 GB von 320 GB belegt mit zwei Datenständen | 0 € |
| Importressourcen | Bau auf demselben Server neben dem Betrieb | 0 € |
| **Summe** | | **16,66 €**, innerhalb des Rahmens von 50 € |

## Android gegen das Zielsystem

- **Physisches Pixel 7a (Android 17, API 37) im WLAN, ohne `adb reverse`:** 29 von 29 nativen Prüfungen mit `realBackend=true` gegen den HTTPS-Endpunkt bestanden. Dazu gehören:
  - Suche mit mehrdeutigen Treffern bis zur Kartenroute, Fahrrad, ÖPNV mit Umstieg und Zeitwahl.
  - Favoriten über Neustart, Standort, Fehler- und Wartungsabläufe, Barrierefreiheit.
  - Gebiets- und Fahrplangrenzen gegen den echten Dienst.
- **Nicht gelaufen:**
  - `OwnServicesOnlyTest`: schaltet das Netz ab und erwartet den lokalen Endpunkt.
  - Der Test mit doppelter Systemschrift: hätte die Schriftgröße des privaten Geräts verstellt.
- **Befund und Behebung:** Mit dem bisher eingebundenen Espresso 3.5.0 scheiterten alle Bedienprüfungen auf Android 17 (`InputManager.getInstance` gibt es nicht mehr). Espresso 3.7.0, Runner 1.7.0 und ext-junit 1.3.0 beheben das.
- **Release-APK:** mit `-PopenMapsEndpoint=https://api.quervia.de` gebaut, auf dem Pixel installiert und gestartet. Die vollständige Karte kommt vom Server (Bildschirmfoto `hosted-alpha-pixel.png`, siehe [README](README.md)).

## Last und Antwortzeiten

`load_test.py` schickt öffentliche Stichproben, zufällige Kacheln im Gebiet und ÖPNV-Anfragen zwischen den Stichprobenorten. Werte in ms.

**Auf dem Server nach Neustart der Dienste** (`--restart --minutes 30`), ÖPNV-Tag 25.11.2026:

| Durchlauf | Art | Anfragen | Fehler | Median | p95 | max |
| --- | --- | --- | --- | --- | --- | --- |
| kalt | Fahrrad | 4 | 0 | 227 | 914 | 914 |
| kalt | Suche | 13 | 0 | 48 | 275 | 275 |
| kalt | ÖPNV | 5 | 0 | 612 | 3230 | 3230 |
| warm | Fahrrad | 4 | 0 | 132 | 733 | 733 |
| warm | Suche | 13 | 0 | 39 | 240 | 240 |
| warm | ÖPNV | 5 | 0 | 576 | 1389 | 1389 |
| Last | Kachel | 17698 | 0 | 6 | 12 | 399 |
| Last | Suche | 4451 | 0 | 36 | 149 | 272 |
| Last | Fahrrad | 1286 | 0 | 70 | 822 | 1230 |
| Last | ÖPNV | 6120 | 0 | 884 | 2611 | 5231 |

Die Last kam von 4 parallelen, pausenlosen Nutzern über 30 Minuten: 16,4 Anfragen/s, 60 % Kacheln, 15 % zufällige ÖPNV-Anfragen. Spitzen nach `docker stats` (alle 10 s):

| Dienst | RAM | CPU |
| --- | --- | --- |
| OTP | 4,7 GiB | 414 % |
| Nominatim | 339 MiB | 67 % |
| Martin | 212 MiB | 12 % |
| Gateway | 24 MiB | 15 % |
| Caddy | 18 MiB | 0 % |
| Weiterleiter | 2 MiB | 10 % |

**Von außen über Internet und TLS** (Mac im Heimnetz, `--minutes 10`, ohne Neustart):

| Durchlauf | Art | Anfragen | Fehler | Median | p95 | max |
| --- | --- | --- | --- | --- | --- | --- |
| Last | Kachel | 5122 | 0 | 35 | 98 | 183 |
| Last | Suche | 1298 | 0 | 63 | 194 | 341 |
| Last | Fahrrad | 361 | 0 | 87 | 909 | 1120 |
| Last | ÖPNV | 1703 | 0 | 965 | 2779 | 5197 |

- **Lastdurchsatz:** 14,1 Anfragen/s.
- **Einzeldurchläufe:** Suche um 50–60 ms im Median, ÖPNV um 0,5 s.
- **Einordnung:** Engpass ist OTP bei ÖPNV-Anfragen; Kacheln und Suche sind billig. Vier pausenlose Nutzer entsprechen ein Vielfaches echter Nutzung, eine Nutzerzahl wurde nicht gemessen.

`quality_samples.py 2026-11-25` liefert auf dem Server dieselben Treffer, Routen und Verbindungen wie lokal am 17.11. ([private-alpha.md](private-alpha.md)), bei 2–3-fachen Antwortzeiten:

| Art | Erster / wiederholter Aufruf |
| --- | --- |
| Suche | meist 20–100 ms, „Hauptstraße 1“ kalt 597 ms |
| Fahrrad | 43–199 ms |
| ÖPNV | 0,5–1,5 s |
| Keine Route (Aachen → Köln) | 0,8 s |

## Datenwechsel, Rollback, Neustart, Wiederherstellung

| Vorgang | Dauer | Für Nutzer |
| --- | --- | --- |
| `build` (Download, Graph, Kacheln, Suchindex), erster Stand auf leerem Server | 50 min | keine Unterbrechung |
| `build` zweiter Stand, neben laufendem Betrieb und Gerätetests | 51 min | keine Unterbrechung, Pixel-Suite in der Zeit grün |
| `validate` auf separatem Stack | 81 s / 86 s | keine Unterbrechung |
| `activate` erster Stand | 55 s | Dienst war noch nicht öffentlich |
| `activate` zweiter Stand | 65 s | 52 s 503 `maintenance`, dazu 2 Anfragen mit 502 (Befund, behoben) |
| `rollback` auf den ersten Stand | 67 s | 67 s 503 `maintenance`, danach 200 |
| Neustart des Servers | 36 s bis `/status`, 88 s bis Route und Suche | Dienste kommen von selbst wieder |

Gemessen mit einer Anfrage pro Sekunde von außen gegen `https://…/search`.

**Befund 502 beim Datenwechsel, behoben:** Für etwa 2 Sekunden wird der Gateway-Container neu erzeugt. Der Weiterleiter nimmt Verbindungen an, ohne dass jemand antwortet; Caddy meldet dann 502, und die App zeigt einen allgemeinen Serverfehler statt „Wartung“. Jetzt sieht Caddy das Wartungskennzeichen (`data/state`, schreibgeschützt eingebunden) und antwortet in dieser Lücke selbst mit 503 `maintenance`. Lokal geprüft:

| Gateway | Wartungskennzeichen | Antwort von Caddy |
| --- | --- | --- |
| aus | nein | 502 |
| aus | ja | 503 `maintenance` |
| an | – | Antwort des Gateways |

Auf dem Server war beim folgenden Rollback kein 502 mehr zu sehen.

**Wartungsgrenze:** Die Spezifikation erlaubt angekündigte Unterbrechungen bis eine Stunde. Der Wechsel unterbricht etwa eine Minute; die App erklärt die Wartung und behält die Eingaben. Bau und Prüfung laufen ohne Unterbrechung neben dem Betrieb. Neben dem laufenden Bau wurde der Arbeitsspeicher nicht knapp, das Kernel-Log enthält keinen OOM-Kill.

**Wiederherstellung:** Der erste Aufbau war zugleich die Probe einer Wiederherstellung von null:

1. Leerer Server, Schlüssel hinterlegen, `server_setup.sh` (wenige Minuten).
2. Code per `rsync`, `build` 50 min, `validate` 81 s, `activate` 55 s.
3. Proxy starten, Zertifikat sofort ausgestellt.

Ausfallzeit nach Serververlust also rund eine Stunde plus Bereitstellung durch den Hoster. Es gibt nichts Privates zurückzuspielen. Der neue Stand ist nicht bytegleich, weil Geofabrik und VRS inzwischen neuere Daten liefern; das Manifest hält die Quellen fest.

## Logs, Speicher, Vertrauensgrenze

- **`privacy_check.py https://api.quervia.de` auf dem Server:** nach Gerätetests, Lastläufen und Stichproben ohne Treffer. Es schickt 8 synthetische Anfragen durch TLS und Proxy und findet die Kennzeichen weder in Container-Logs (abgeschaltet) noch in geänderten Dateien von Weiterleiter, Gateway, Nominatim, OTP, Martin und Caddy oder im Postgres-WAL.
- **Systemjournal** (32 MB): nur SSH-Anmeldungen, abgewiesene SSH-Versuche und Docker-Netzereignisse mit Containernamen, keine Anfragen.
- **Keine Backups und Dumps.**
- **Hoster:** sieht Verbindungsdaten (IP-Adressen, Zeitpunkte, Datenmengen), kann Speicher und Platten des VPS einsehen und führt eigene Betriebslogs, die hier nicht kontrollierbar sind. TLS schützt nur den Weg. Eine technische Sperre gegen Zugriffe des Hosters gibt es nicht.
- **Öffentlich:** Das Zertifikat steht in Certificate-Transparency-Logs, Hostname und Dienst sind damit auffindbar.

## Offene Befunde

- **Keine Zugangskontrolle oder Anfragebremse:** Jeder, der die Adresse kennt, kann den Dienst nutzen und mit ÖPNV-Anfragen auslasten → [#32](https://github.com/SpLinD/open-maps/issues/32), Anfragebremse nachgewiesen in [access-protection.md](access-protection.md).
- **Nach einem Neustart des Servers dauert es etwa 90 s, bis Routing und Suche antworten.** Bis dahin bekommt die App keine Wartungsmeldung, sondern einen allgemeinen Fehler mit Wiederholen.
- **ÖPNV unter Dauerlast:** p95 2,6–2,8 s, einzelne Antworten bis 5,2 s. Der Bau eines Datenstands dauert auf dem VPS 50 statt lokal 19 Minuten.
- **Nicht gegen das Zielsystem gelaufen:** `OwnServicesOnlyTest` und der Test mit doppelter Systemschrift; die Release-APK wurde nur gestartet, die Suite lief mit dem Debug-Build.
- **Keine öffentliche Veröffentlichung:** Der Dienst ist eine private Alpha, nicht freigegeben.
