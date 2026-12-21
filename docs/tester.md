# Quervia ausprobieren

Quervia plant Fahrrad- und ÖPNV-Routen. Suche, Fahrrad sowie Bus und Bahn gehen in ganz Deutschland. Die App spricht nur mit unserem eigenen Server, ohne Google-Dienste, ohne Werbung, ohne Konto.

Das hier ist eine frühe Testversion. Es kann etwas nicht klappen, und genau das wollen wir wissen.

## Installieren

Du brauchst ein Android-Handy ab Android 8.

1. [quervia.de/app](https://quervia.de/app) auf dem Handy öffnen (in der Testphase mit dem Benutzernamen und Passwort, die du von Niels bekommst) und **APK herunterladen** antippen. Wer einen Nextcloud-Link bekommen hat, lädt `quervia-….apk` dort herunter.
2. Die heruntergeladene Datei antippen. Android fragt beim ersten Mal, ob der Browser (oder die Dateien-App) Apps installieren darf: **Einstellungen** → **Dieser Quelle vertrauen** einschalten, zurück, **Installieren**.
3. Warnt Google Play Protect vor einer unbekannten App, **Weitere Details** → **Trotzdem installieren** wählen. Die Warnung kommt, weil die App nicht aus dem Play Store stammt.

Danach kannst du die Erlaubnis für den Browser wieder ausschalten (Einstellungen → Apps → Browser → Unbekannte Apps installieren).

## Im Auto mit Android Auto

Eine Autonavigation, die du am Handy mit **Los** startest, erscheint auch auf dem Autodisplay: Karte, nächste Abbiegung, Ankunftszeit, Ansagen über die Autolautsprecher, dazu **Beenden** und Ton aus. Im Auto kannst du auch selbst ein Ziel wählen: **Ziel** zeigt deine Favoriten und letzten Ziele vom Handy, **Suchen** findet Orte (die Tastatur gibt es nur im Stand). Start ist immer dein Standort, den du der App dafür einmal am Handy freigegeben haben musst. Bis Quervia im Play Store ist, zeigt Android Auto die App nur, wenn du das einmal freischaltest:

1. In den Android-Auto-Einstellungen am Handy ganz unten zehnmal auf **Version** tippen und die Entwickleroptionen erlauben.
2. Oben rechts im Menü **Entwicklereinstellungen** → **Unbekannte Quellen** einschalten.

Android Auto ist Googles App: Sie bekommt, was Quervia im Auto anzeigt (Abbiegehinweise, Straßennamen, das Kartenbild), um es ans Auto weiterzureichen. Was Google davon speichert, regelt Googles Datenschutzerklärung. Quervia selbst schickt nichts an Google.

## Neue Versionen

Die App aktualisiert sich nicht selbst. Wenn es eine neue Version gibt, sagen wir Bescheid. Dann die neue Datei von derselben Seite herunterladen und genauso installieren. Sie ersetzt die alte, deine gespeicherten Ziele bleiben.

**Nicht vorher deinstallieren.** Beim Deinstallieren löscht Android alle gespeicherten Ziele.

## Was die App an unseren Server schickt

- Was du ins Suchfeld tippst, dazu den Start oder die Kartenmitte, damit Treffer in der Nähe zuerst kommen. Der Server rundet diesen Punkt auf etwa einen Kilometer, bevor er sucht.
- Start und Ziel einer Route, bei ÖPNV dazu Datum und Uhrzeit.
- Welche Kartenausschnitte du ansiehst, weil die Karte von unserem Server kommt.
- Wie bei jeder Internetverbindung deine IP-Adresse.

Der Server speichert davon nichts: keine Zugriffsprotokolle, keine Suchbegriffe, keine Routen. Gegen zu viele Anfragen hält er nur kurz im Arbeitsspeicher fest, wie oft eine unkenntlich gemachte Adresse gefragt hat; das verfällt nach fünf Minuten. Deinen Standort fragt die App nur ab, wenn du ihn antippst oder eine Navigation startest, und er geht nur als Start einer Route an den Server. Gespeicherte Ziele bleiben auf dem Handy und werden auch nicht in Googles Sicherung übertragen. Der Server ist bei netcup gemietet; was ein Hoster an Verbindungsdaten sieht, können wir nicht selbst kontrollieren. Bei Fragen dazu einfach melden.

## Rückmeldung

Schreib Niels einfach direkt, so wie du ihn sonst auch erreichst.

Am meisten hilft: was du gesucht oder geplant hast, was du erwartet hast und was passiert ist. Ein Bildschirmfoto ist gut, aber achte darauf, dass darauf nicht dein Zuhause oder dein Standort zu sehen ist, wenn du das nicht teilen möchtest.

## Versionen

| Version | Datum | Neu |
| --- | --- | --- |
| 0.1.0 | 26.11.2026 | Erste Testversion |
| 0.1.1 | 28.11.2026 | Auto-Routen mit Navigation; bei ÖPNV frühere und spätere Verbindungen, Option „Nur Nahverkehr“ sowie Vorschläge mit Bike & Ride und Leihrad (nextbike); Routen von quervia.de an die App senden; Start und Ziel auf der Karte wie in den Eingabefeldern |
| 0.2.0 | 30.11.2026 | Android Auto; ÖPNV-Begleitung mit Aus- und Umstiegsansagen, Verlauf der Verbindung und neuer Verbindung bei verpasstem Anschluss; Navigation auf dem Sperrbildschirm; Ortsansicht mit Öffnungszeiten, Telefon und Website; Knopf „Zur Position“; erste Version für Google Play |
| 0.2.1 | 30.11.2026 | Neues App-Symbol |
| 0.3.0 | 4.12.2026 | Neue Gestaltung: Suche oben und Ziele am Daumen, Planung mit Umschalter unten, Verbindungen mit Linienband in echten Linienfarben, Ortsansicht als Tafel, neue Begleitung für Rad, Bus und Bahn (auch in Android Auto); Haltestellen in Gehweite auf der Startkarte; Bus und Bahn auf ihren echten Strecken statt gerader Linien; Leihräder auch von Call a Bike; die Karte startet an deinem Ort |
| 0.4.0 | 9.12.2026 | Überarbeitete Gestaltung von Verbindungen, Fahrt und Begleitung (auch quer und mit großer Schrift); Verspätungen als „N Min. später“; Ersatz nach Ausfällen bis zur Übernahme angeboten; Fahrpläne von DELFI; Android Auto reagiert auf „Navigiere zu …“ per Sprache |
| 0.5.0 | 21.12.2026 | Android Auto: Ziele per „Navigiere zu …“ und Navigations-Link nachgebessert; Verkehrsmeldungen für Autorouten aus ganz Deutschland; Nachfrage vor dem Beenden einer Begleitung; entfernte Favoriten zurückholen; Suche mit × leeren; Rad- und Autobegleitung zeigen Gefahrenes grau und die nächste Abbiegung; Straßen auf der Nachtkarte besser sichtbar; bessere Anzeige quer und mit großer Schrift |
