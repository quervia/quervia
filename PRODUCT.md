# Product

<!-- impeccable:product-schema 1 -->

Produktwissen für Gestaltungsarbeit an Quervia, angelegt mit `/impeccable init` am 01.12.2026. Hier steht, was über das Produkt feststeht, nicht wie es aussieht: Farben, Schrift und Bauteile gehören in eine `DESIGN.md`. Diese Datei gilt für die Android-App und Android Auto. Die Website hat eine eigene, kurze Datei in [web/PRODUCT.md](web/PRODUCT.md), die auf diese hier verweist.

## Platform

android

## Users

Bestätigt am 01.12.2026.

Menschen in Deutschland, die ihre Alltagswege mit Fahrrad, Bus und Bahn machen. Ganz normale Handynutzer, keine Technik-Bastler: Wer Quervia öffnet, will wissen, wie er jetzt oder zu einer bestimmten Zeit von A nach B kommt, und unterwegs geführt werden.

Typische Lage: unterwegs, eine Hand am Handy, oder das Handy am Fahrradlenker. In Bus und Bahn liegt das Handy oft in der Tasche, und die App meldet sich zum Aus- und Umsteigen.

Autofahrer und Android Auto gehören dazu, sind aber im Moment zweitrangig, weil Quervia noch keine Staudaten hat.

Daneben gibt es Tester, die frühe Versionen ausprobieren und dem Projekt direkt schreiben.

## Product Purpose

Quervia plant Routen mit dem Fahrrad, dem Auto und mit Bus und Bahn in ganz Deutschland und begleitet unterwegs mit Ansagen. Karte, Suche und Routen kommen ausschließlich vom eigenen Server.

Die Idee: so gut funktionieren wie Google Maps, aber ohne Daten abzugreifen.

Erfolg heißt: Jemand plant und fährt seine Alltagswege mit Quervia, ohne für ein besseres Ergebnis zu einer anderen App greifen zu müssen.

Quervia ist ein privates, nicht kommerzielles Projekt: kostenlos, ohne Werbung, finanziert nur über Spenden.

## Positioning

Das Alleinstellungsmerkmal ist der Datenschutz: App und Website sprechen nur mit dem eigenen Server, und der speichert nichts. Keine Zugriffsprotokolle, keine Suchbegriffe, keine Routen, kein Konto, keine Werbung, kein Tracking, keine Google-Dienste in der App, keine fremden Karten-, Such- oder Routingdienste als Rückfall.

Für die meisten Nutzer zählt im Alltag aber zuerst, dass die Planung gut ist: Fahrrad und ÖPNV zusammen gedacht (Bike & Ride, Leihrad), mit Echtzeit und Begleitung unterwegs. Datenschutz ist der Grund, warum es Quervia gibt; ob jemand dabei bleibt, entscheidet die Qualität der Routen.

Offen: wie laut die Oberfläche selbst über Datenschutz spricht. Bis das entschieden ist, bleibt es wie heute: Die Texte rund um die App nennen ihn (Store, Website, Datenschutzerklärung), die Bedienoberfläche stellt ihn nicht in den Vordergrund.

## Operating Context

- Einstieg ohne Umweg: Die App öffnet mit Karte und Suchfeld „Wohin?“, ohne Startmenü, Konto oder Einrichtung. Die Karte zeigt beim Start, wo der Nutzer ist.
- Planung: Ziel suchen oder auf der Karte antippen, Verkehrsmittel wechseln (Fahrrad, ÖPNV, Auto), bei ÖPNV Zeit wählen („Abfahrt jetzt“, „Abfahrt“, „Ankunft bis“). Ergebnisse stehen in einer Leiste, die sich über die Karte ziehen lässt.
- Unterwegs: Navigation mit Abbiegeansagen und Vibration, auch mit ausgeschaltetem Bildschirm, auf dem Sperrbildschirm und ohne Netz. ÖPNV-Begleitung mit Hinweisen zum Aus- und Umsteigen und einer neuen Verbindung, wenn ein Anschluss weg ist.
- Im Auto: Android Auto zeigt Karte, nächste Abbiegung und Ankunft auf dem Autodisplay; Ziele kommen aus Favoriten, letzten Zielen oder der Suche.
- Am Schreibtisch: Die Website plant im Browser und schickt die Route per Link oder QR-Code an die App.
- Hell und dunkel folgen dem System, im Auto dem Fahrzeug.
- Quelloffen: Der Code steht seit dem 04.12.2026 unter der AGPL-3.0 und wird seit dem 07.12.2026 direkt im öffentlichen Repository [quervia/quervia](https://github.com/quervia/quervia) entwickelt; Name und Logo sind ausgenommen ([TRADEMARK.md](TRADEMARK.md)).
- Verteilung: Google Play (Stand 30.11.2026 interner Test, als Nächstes geschlossener Test) und die APK auf quervia.de/app, beide mit demselben Schlüssel.

## Capabilities and Constraints

Was die App kann, steht mit erwartetem Verhalten und Tests in [docs/feature-map.md](docs/feature-map.md). Kurzfassung:

- Suche nach Adressen, Haltestellen und Orten in ganz Deutschland, nahe Orte zuerst; Ortsansicht mit Öffnungszeiten, Telefon, Website und Rollstuhl-Angabe, soweit OpenStreetMap sie hat.
- Fahrrad- und Autorouten in ganz Deutschland mit Navigation. Auto ohne Staudaten.
- Bus und Bahn in ganz Deutschland, Nah- und Fernverkehr, mit Echtzeit, wo verfügbar; „Früher“/„Später“, „Nur Nahverkehr“, Vorschläge mit Bike & Ride und Leihrad (nextbike, Call a Bike).
- Favoriten und letzte Ziele, nur auf dem Gerät.
- Karte der ganzen Welt vom eigenen Server.

Grenzen, die jede Gestaltung einhalten muss:

- Nur eigene Dienste: keine fremden Server, Schriften, Kartenkacheln, Analyse- oder Werbedienste, auch nicht als Rückfall. Schriften für die Karte und Ortssymbole liegen der App bei.
- Kein Konto, keine Synchronisierung. Gespeichert wird nur auf dem Gerät.
- Die Standortfreigabe wird nie beim Start erfragt, sondern erst, wenn der Nutzer den Standort antippt oder eine Navigation startet; eine Hintergrundfreigabe verlangt die App nie.
- Nichts versprechen, was die Daten nicht hergeben: Sollfahrplan nie als Echtzeit ausgeben, keine Fahrradständer an Haltestellen zusagen, keine erfundenen Zeiten, kein altes Ergebnis nach einem Fehler.
- Fehler nennen Ursache und nächsten Schritt; die Eingaben bleiben.
- Quellen und Lizenzen (OpenStreetMap, OpenMapTiles, DELFI, gtfs.de und weitere) bleiben sichtbar.
- Android ab 8 (API 26). Oberfläche nur auf Deutsch, Zeiten in Ortszeit Europe/Berlin.

Feste Begriffe der Oberfläche: „Wohin?“, Fahrrad, ÖPNV, Auto, „Los“, „Gespeichert“, Favoriten, letzte Ziele, „Nur Nahverkehr“, Bike & Ride, Leihrad, „Früher“/„Später“, „Verlauf“, „Neu berechnen“, „Zur Position“.

Noch nicht entschieden:

- Andere Sprachen und andere Länder. Der Name wurde so gewählt, dass er international taugt.
- Der Spendenweg ([#142](https://github.com/SpLinD/open-maps/issues/142)).

## Brand Commitments

Bestätigt am 01.12.2026.

- Der Name **Quervia** steht fest.
- Ansprache: schlicht und ehrlich, mit „du“, ohne Werbesprache. Über das Projekt in der „wir“-Form („unser eigener Server“). Auch Schwächen werden gesagt („Es ist noch früh: Wenn etwas nicht klappt, freuen wir uns über eine Nachricht“).
- Das Logo ist nicht bindend und darf sich ändern. Im Einsatz ist das Logo-Kit in [docs/brand/](docs/brand/LEITFADEN.md); solange es gilt, gelten seine Regeln.
- Einen Claim gibt es noch nicht. „Fahrrad und ÖPNV, ohne Umwege über Google“ im Leitfaden ist ein Platzhalter.

## Evidence on Hand

- Texte: Store-Eintrag in [docs/play.md](docs/play.md), Tester-Anleitung in [docs/tester.md](docs/tester.md), Datenschutzerklärung in `web/datenschutz.html`, Betrieb und Datenschutz in [docs/operations-privacy.md](docs/operations-privacy.md).
- Messwerte vom eigenen Server in [docs/evidence/](docs/evidence/README.md): Abdeckung Deutschland, Auto, ÖPNV, Echtzeit, Weltkarte, Lasttest der Website.
- Bildschirmfotos aus Emulator und Android Auto liegen im Projektordner (nicht im Repository), ebenso Play-Symbol und Vorstellungsgrafik. Nie Fotos mit echtem Standort verwenden.
- Logo-Dateien in `docs/brand/svg/`.

Nicht vorhanden, also nicht erfinden: Nutzerzahlen, Bewertungen, Zitate von Nutzern, Presse, Auszeichnungen, Vergleichstests mit anderen Apps.

## Product Principles

1. **So gut wie die Großen, ohne Daten abzugreifen.** Der Maßstab für jede Funktion ist die beste bekannte Karten-App. Datenschutz ist der Unterschied, nie die Ausrede für ein schlechteres Ergebnis.
2. **Fahrrad, Bus und Bahn zuerst.** Alltagswege ohne Auto sind der Kern, auch in der Kombination. Das Auto zieht nach, sobald die Daten dafür da sind.
3. **Nur zeigen, was stimmt.** Lieber eine Lücke benennen als etwas schätzen oder beschönigen: Fahrplan und Echtzeit unterscheiden, Fehler erklären, nichts versprechen, was die Daten nicht wissen.
4. **Unterwegs bedienbar.** Eine Hand, ein kurzer Blick, Ansagen statt Lesen. Die wichtigste Auskunft muss auch am Lenker, auf dem Sperrbildschirm und mit dem Handy in der Tasche ankommen.
5. **Sofort nutzbar.** Karte und „Wohin?“ zuerst, kein Konto, keine Einrichtung; Berechtigungen erst in dem Moment, in dem sie etwas bringen.

## Accessibility & Inclusion

Die Geräteprüfung `barrierefreiheit` hält fest, was heute gilt: Jedes antippbare Element hat eine vorlesbare Bezeichnung, Auswahl- und Aufklappzustände werden angesagt, die Ergebnisleiste lässt sich auch ohne Ziehgeste bedienen, und bei doppelter Systemschrift bleiben alle Schritte erreichbar. Helle und dunkle Darstellung sind gleichwertig. Neue Oberflächen halten das ein.
