# Product

<!-- impeccable:product-schema 1 -->

Produktwissen für Gestaltungsarbeit an der Website quervia.de, angelegt mit `/impeccable init` am 01.12.2026. Diese Datei ersetzt für alles unter `web/` die Datei im Stamm, weil eine Datei nur eine Plattform nennen kann. Sie hält nur fest, was für die Website anders ist. **Nutzer, Zweck, Positionierung, Marke und Grundsätze stehen in [../PRODUCT.md](../PRODUCT.md) und gelten hier genauso: zuerst dort lesen.**

## Platform

web

## Users

Dieselben Menschen wie in der App ([../PRODUCT.md](../PRODUCT.md)), in zwei anderen Lagen:

- am Computer oder Tablet, wenn sie einen Weg in Ruhe planen und ihn danach auf dem Handy fahren wollen;
- auf dem Handy ohne installierte App, etwa über einen geteilten Routenlink oder auf dem Weg zum Download.

## Product Purpose

quervia.de ist Quervia im Browser: dieselbe Karte, Suche und Planung für Fahrrad, ÖPNV und Auto wie in der App, vom selben Server. Die Website führt nicht unterwegs; dafür gibt sie die Route an die App weiter und bietet die App zum Herunterladen an.

## Operating Context

- `/`: Die Startseite ist direkt die Karte mit Suchfeld, keine Werbeseite; ein dezenter Hinweis führt zur App.
- „An die App senden“: Link, QR-Code oder auf Android „In der App öffnen“. Die Route steht hinter dem `#` und erreicht den Server nie.
- `/app`: Testversion der Android-App herunterladen, mit Version, Datum, „Neu“ und Prüfsumme.
- `/datenschutz`: Datenschutzerklärung für App und Website, ohne Passwort erreichbar.
- Testphase: Seit 04.12.2026 ist die Website öffentlich; nur `/app` und `/downloads` stehen noch hinter dem Tester-Passwort und sind für Suchmaschinen gesperrt ([#127](https://github.com/SpLinD/open-maps/issues/127)).

## Capabilities and Constraints

Erwartetes Verhalten und Tests stehen im Abschnitt „Website“ von [../docs/feature-map.md](../docs/feature-map.md).

- Keine Live-Navigation im Browser, nur Abbiegeliste und Verlauf.
- Texte, Begriffe, Fehlermeldungen und Kartenstil sind dieselben wie in der App. Der Kartenstil wird aus der App erzeugt (`src/generated/map-style.json`) und nicht von Hand geändert.
- Alles kommt vom eigenen Ursprung: keine fremden Skripte, Schriften, Bilder oder Analysedienste. Die Content-Security-Policy in `backend/Caddyfile` erlaubt nur eigene Dateien, also auch keine Inline-Skripte und keine Inline-Styles.
- Favoriten und letzte Ziele liegen nur im `localStorage` des Browsers, nie auf dem Server.
- Die Standortfreigabe wird erst nach einem Klick erfragt, nie beim Öffnen der Seite.

## Accessibility & Inclusion

Die Seiten bestehen axe-core (WCAG 2.1 A und AA) hell und dunkel, sind ganz per Tastatur bedienbar mit sichtbarem Fokus und halten doppelte Schriftgröße auf Handy und Desktop ohne Abschneiden aus (`tests/a11y.spec.ts`). Neue Oberflächen halten das ein.
