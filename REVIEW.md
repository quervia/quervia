# Review-Regeln

Worauf ein Review in Quervia achtet. Reviews lesen diese Datei immer aus `main`, nie aus dem geprüften Branch. Findings einstufen als **Important** (Fehler, den der Change einführt oder verschlimmert), **Nit** (klein) oder **Pre-existing** (war schon da).

## Datenschutz

- Die App spricht nur den konfigurierten eigenen Endpunkt an: keine fremden Karten-, Such-, Routing-, Schrift- oder Analysedienste, auch nicht als Fallback oder über eine neue Abhängigkeit.
- Keine Suchtexte, Treffer, Koordinaten oder Favoriten in Logs (`Log.*`, `println`, Exceptions mit Nutzerdaten), in App und Gateway.
- Suchtexte per POST-Body, nicht in der URL. Koordinaten, die der Gateway weitergibt, vorher runden.
- Gateway: keine Request-Logs, keine Tracebacks nach außen, Docker-Logging aus; Laufzeitdienste im internen Netz ohne Route nach außen (Ausnahme: Abrufdienst `realtime`).
- Neue lokal gespeicherte Daten: app-privat, nicht im Backup (`allowBackup=false`, `data_extraction_rules.xml`).

## Standort

- Freigabe nur nach einer Nutzeraktion erfragen, nie beim Appstart.
- Ortung nur im Vordergrund, im Hintergrund nur während einer gestarteten Navigation.
- Nur Android-`LocationManager`, keine Play-Dienste.
- Der Standort verlässt das Gerät nur als Startpunkt einer Planung.

## Zustand und Nebenläufigkeit

- Jede neue asynchrone Anfrage (Suche, Modus, Zeitwahl, Standort, Route) verwirft späte Antworten der vorigen; ein Test belegt das.
- Zustand liegt im ViewModel und überlebt eine Activity-Neuerstellung (Drehen); die Kameraposition bleibt.
- Was in einem offenen Dialog gewählt oder getippt ist, hält `rememberSaveable`, nicht `remember`: auch hell/dunkel baut die Activity neu (#212).
- Fehler nennen Ursache und nächsten Schritt; Eingaben bleiben; ein allgemeiner Server- oder Netzfehler wird nie als fehlende Abdeckung ausgegeben; nie ein altes Ergebnis als neues.

## Zeit

- Alle Zeiten in Europe/Berlin; Zeitumstellung (fehlende und doppelte Uhrzeiten) und Mitternacht beachten.
- Logik bekommt die Uhr injiziert; kein `System.currentTimeMillis()` oder `LocalDateTime.now()` direkt in testbarer Logik.

## Compose und Bedienung

- Jedes antippbare Element hat eine vorlesbare Bezeichnung; Auswahl- und Aufklappzustände werden angesagt.
- Bei doppelter Systemschrift bleiben alle Schritte erreichbar.
- Neue Texte deutsch, in derselben Wortwahl wie die bestehende App.

## Backend und Betrieb

- Eingaben am Gateway validieren; fehlerhafte Upstream-Antworten werden klare Fehler, keine erfundenen Daten.
- Typangaben, die beim Import laufen (Aliase, Klassenattribute, Signaturen), laufen auch unter Python 3.11 (Ziel der Host-Skripte; `array.array` z. B. erst ab 3.12 subskribierbar, also in Anführungszeichen). mypy findet das nicht.
- Live-Daten (Verspätung, Ausfall) nur weitergeben, wenn MOTIS sie aus dem frischen Echtzeit-Feed hat; nie raten.
- `data_release.py` und `backend/pipeline/`: nur validierte Stände aktivieren; ein Fehlschlag nach dem Umschalten führt zurück; Downloads gegen Prüfsummen prüfen.
- Kein fester Kalendertag und keine feed-eigene ID (Halt- oder Fahrt-ID aus gtfs.de oder DELFI) als Konstante in Code, Werkzeugen oder Fixture-Erzeugern: der Fahrplan beginnt täglich neu, die Feeds vergeben IDs neu. Tage relativ zum Lauf wählen; greift ein Bezug auf Feed-Daten nicht mehr, scheitert die Validierung, statt nur eine Manifest-Zeile zu schreiben (#390, #397).
- Neue Quellen oder Komponenten: Lizenz im README nachtragen.

## Lösungsqualität

- Löst der Change das Problem oder bringt er nur den Check zum Bestehen? Warnsignale: hartkodierte erwartete Werte, Sonderfälle für Testdaten oder feste Testkoordinaten, eine Ersatzquelle (Fake, `testLocation`, Stub-Gateway) genau an der geprüften Stelle, kopierte Antworten statt echter Aufrufe, längere Timeouts statt Ursache. Grüne Checks ersetzen nicht den Blick auf die Lösung.

## Lesbarkeit

- Kommentare nur, wo der Code das Wie oder Warum nicht zeigt (Grund, Zwang von außen, Falle). Nacherzählende Kommentare, Geschichte („vorher …“, „seit …“) oder Ticketverweise (`#123`) im Code sind ein **Nit**.
- Neuer Code hält die Grenzen von detekt, Biome und ruff ein; nichts kommt neu in `config/detekt-baseline.xml`.

## Tests und Nachweise

- Neue Logik hat Tests, die Verhalten prüfen (was angezeigt, gespeichert oder an den Server geschickt wird), nicht die Implementierung (welche Methode wie oft). Ersetzt wird nur die Grenze nach außen (Planungsgrenze, Standortquelle, Docker), nicht die geprüfte Logik. UI-Wege haben einen Bedientest mit echten Touch-Ereignissen.
- Neue Testklassen sind in `.claude/verify.sh` einem Flow zugeordnet.
- Gerätetests prüfen Sichtbares mit `assertIsDisplayed`, nicht nur Knoten im Baum (`assertExists`, `fetchSemanticsNodes`): ein unter den Bildschirm geschobenes Blatt behält alle Knoten (#154).
- Keine neuen `@Ignore`, `assumeTrue`, `Thread.sleep` oder Wiederholungen, um einen Test grün zu bekommen.
- Test-Änderungen sind **Important**, außer der PR begründet sie: entfernte oder gelockerte Assertions (Wert → `assertNotNull`, `assertIsDisplayed` → `assertExists`, `assertEquals` → `contains`), übersprungene Tests (`@Ignore`, `assumeTrue`, `skipTest`, `test.skip`, `test.fixme`, `.only`), Platzhalter (`assertTrue(true)`, `toBeDefined()`, `toBeTruthy()`).
- Jede Aussage im Nachweis (PR-Beschreibung oder `docs/evidence/*.md`) ist durch Test, Foto oder Messung belegt; Fotos zeigen nie einen echten Standort. README und Nachweis passen zum Code.
- Testskripte, die Docker-Container, -Netze oder Host-Ports belegen, laufen parallel zu anderen Checkouts auf demselben Docker (mehrere Checkouts auf einem Rechner): Namen und Ports je Lauf eindeutig (Compose-Projekt mit `$$`, Host-Port `0`), aufgeräumt wird nur der eigene Lauf, unabhängig vom aktuellen Verzeichnis (#141).
