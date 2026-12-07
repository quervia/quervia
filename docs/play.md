# Google Play

Stand 30.11.2026, für [#85](https://github.com/SpLinD/open-maps/issues/85). Quervia kommt über Google Play an Tester und später an alle. Die APK auf [quervia.de/app](https://quervia.de/app) bleibt daneben bestehen ([release.md](release.md)). Beide sind mit demselben Schlüssel signiert, deshalb aktualisiert Play eine APK von quervia.de und umgekehrt, ohne Deinstallieren.

**Zuständig:** Niels hat das Entwicklerkonto (privat) und macht alles in der Play Console: Formulare, Hochladen, Tester, Veröffentlichen. Agenten bereiten im Repo vor: App-Bundle, Datenschutzerklärung, Texte, Bilder, Antworten für die Formulare. Kontoeinstellungen, Zahlungen und jede Veröffentlichung macht Niels selbst.

## Ablauf

1. **Interner Test** (bis 100 Tester, ohne Prüfung durch Google, sofort verfügbar): App anlegen, erstes Bundle mit unserem Signaturschlüssel hochladen, auf einem eigenen Handy über Play installieren und prüfen, dass sie die APK von quervia.de ersetzt, ohne die gespeicherten Ziele zu verlieren.
2. **Geschlossener Test**: Für neue private Konten verlangt Google vor dem Produktionszugang einen geschlossenen Test mit **mindestens 12 Testern, die 14 Tage am Stück** angemeldet bleiben ([Play-Hilfe](https://support.google.com/googleplay/android-developer/answer/14151465)). Dafür braucht jeder Tester ein Google-Konto, dessen E-Mail-Adresse in die Testerliste kommt. Der geschlossene Test wird von Google geprüft, dafür müssen Store-Eintrag und alle Formulare unter „App-Inhalte“ fertig sein.
3. **Produktion**: Nach den 14 Tagen in der Console den Produktionszugang beantragen (Fragen zum Test beantworten), dann veröffentlichen.

**Stand 2.12.2026:** App angelegt, Signaturschlüssel auf unseren gewechselt, 0.2.1 im internen Test. Die erste Prüfung für den geschlossenen Test lehnte Google wegen fehlender offizieller Datenquellen in der Beschreibung ab; neue Beschreibung unten, danach erneut einreichen.

## App anlegen

„App erstellen“:

| Feld | Antwort |
| --- | --- |
| App-Name | `Quervia` |
| Standardsprache | Deutsch (Deutschland) – de-DE |
| App oder Spiel | App |
| Kostenlos oder kostenpflichtig | Kostenlos (lässt sich später nicht mehr ändern; Quervia ist kostenlos, nur Spenden) |
| Erklärungen | beide bestätigen |

## App-Inhalte (Dashboard „App einrichten“)

| Formular | Antwort |
| --- | --- |
| Datenschutzerklärung | `https://quervia.de/datenschutz` (ohne Website-Passwort erreichbar, `web/datenschutz.html`) |
| App-Zugriff | Alle Funktionen sind ohne besonderen Zugang verfügbar (kein Konto, kein Login) |
| Anzeigen | Nein, die App enthält keine Werbung |
| Inhaltseinstufung | E-Mail-Adresse angeben, Kategorie „Alle anderen App-Typen“, alle Fragen Nein: keine Gewalt, keine sexuellen Inhalte, keine Drogen, kein Glücksspiel, keine Kommunikation oder Inhalte zwischen Nutzern, kein Teilen des Standorts mit anderen Nutzern, keine digitalen Käufe, kein uneingeschränkter Internetzugang in der App (Websites von Orten öffnen im Browser). Ergebnis: USK ab 0 / PEGI 3 |
| Zielgruppe | 13–15, 16–17, 18 und älter. „Könnte die App Kinder ansprechen?“ Nein. Unter 13 nicht wählen, sonst gilt das Familienprogramm |
| Nachrichten-App | Nein |
| Behörden-App | Nein |
| Finanzfunktionen | Keine |
| Gesundheit | Keine Gesundheitsfunktionen |
| Werbe-ID | Nein, die App nutzt keine Werbe-ID (keine Google-Dienste in der App) |
| Berechtigungen für Dienste im Vordergrund | siehe unten |
| Datensicherheit | siehe unten |

### Berechtigungen für Dienste im Vordergrund

Die App hat einen Vordergrunddienst vom Typ `location` (`NavigationService`, `FOREGROUND_SERVICE_LOCATION`). Play fragt dafür nach Zweck und Video.

- **Typ:** Standort
- **Anwendungsfall:** Navigation
- **Beschreibung:** „Während einer vom Nutzer gestarteten Navigation (Fahrrad, Auto oder Begleitung einer ÖPNV-Verbindung) läuft ein Vordergrunddienst mit dauerhafter Benachrichtigung. Er liest die Position, damit Abbiegeansagen und Hinweise zum Aussteigen auch bei ausgeschaltetem Bildschirm oder in einer anderen App kommen. Er endet, wenn der Nutzer die Navigation beendet oder das Ziel erreicht. Die App fordert keine Standortberechtigung für den Hintergrund an.“
- **Video:** kurze Aufnahme aus dem Emulator (Fahrradroute planen, Los, Benachrichtigung in der Leiste, Startbildschirm, die Navigation läuft als Live Update weiter), als „nicht gelistet“ auf YouTube oder als freigegebener Link. Liegt im Projektordner unter `google-play/fgs-navigation.mp4`.

Die Standortberechtigung im Hintergrund fordert die App nie an (`ACCESS_BACKGROUND_LOCATION` ist im Manifest entfernt), deshalb gibt es kein Formular dafür.

### Datensicherheit

Grundlage: [operations-privacy.md](operations-privacy.md) und die Datenschutzerklärung. Play zählt alles als „erhoben“, was das Gerät verlässt, auch wenn der Server es nicht speichert; dafür gibt es die Angabe „wird nur kurzzeitig verarbeitet“.

| Frage | Antwort |
| --- | --- |
| Erhebt oder teilt die App Nutzerdaten der geforderten Typen? | Ja |
| Werden alle Nutzerdaten bei der Übertragung verschlüsselt? | Ja (nur HTTPS, `usesCleartextTraffic=false`) |
| Kontoerstellung | Die App erlaubt keine Konten |
| Können Nutzer das Löschen ihrer Daten beantragen? | Nein; der Server speichert nichts, auf dem Gerät löscht man selbst (Erklärung steht in der Datenschutzerklärung) |

Datentypen, jeweils **erhoben: ja, geteilt: nein, nur kurzzeitig verarbeitet: ja, optional** (die App ist ohne nutzbar), **Zweck: App-Funktionen**:

| Kategorie | Datentyp | Wofür |
| --- | --- | --- |
| Standort | Genauer Standort | Start einer Route, Neuberechnung unterwegs |
| Standort | Ungefährer Standort | dasselbe, wenn nur der ungefähre Standort freigegeben ist |
| App-Aktivitäten | Suchverlauf in der App | Suchtext an den eigenen Server, Bezugspunkt auf etwa 1 km gerundet |

Nicht angeben: Absturzberichte und Diagnosedaten (die App sendet keine), Geräte-IDs, persönliche Angaben, Kontakte, Fotos. Was Android Auto oder Google Play selbst erheben, gehört nicht in Quervias Formular.

## Store-Eintrag

| Feld | Text |
| --- | --- |
| App-Name (max. 30) | Quervia |
| Kurzbeschreibung (max. 80) | Fahrrad-, Auto- und ÖPNV-Routen für ganz Deutschland. Ohne Werbung, ohne Konto. |
| Kategorie | Karten & Navigation |
| E-Mail-Adresse | Kontaktadresse aus der Datenschutzerklärung (öffentlich sichtbar) |
| Website | leer lassen, bis quervia.de ohne Passwort erreichbar ist (#127) |
| Datenschutzerklärung | `https://quervia.de/datenschutz` |

**Vollständige Beschreibung** (max. 4000 Zeichen):

Android Auto erst erwähnen, wenn es in der Console freigeschaltet und von Google geprüft ist (siehe „Später“); vorher zeigt Android Auto die App aus Play nicht.

Der Hinweis und der Abschnitt „Quellen der Daten“ bleiben drin (Hinweis oben; Niels hätte ihn lieber unten, weil er Nutzer nicht interessiert, und will ihn nach der Freigabe evtl. verschieben. Jede Änderung der Beschreibung prüft Google erneut): Am 2.12.2026 lehnte Google die App nach der Richtlinie „Irreführende Behauptungen“ ab („Source Link is Not from Official Entity“). Fahrpläne zählen für Google als Behördeninformationen; die Beschreibung muss deshalb die offiziellen Quellen mit funktionierenden Links nennen und gut sichtbar sagen, dass Quervia keine staatliche Stelle vertritt. Die bloße Angabe „Fahrplandaten von gtfs.de“ reichte nicht. Seit dem 5.12.2026 kommen Regional- und Nahverkehr direkt von DELFI e.V.: der Fahrplan als GTFS von opendata-oepnv.de (CC BY 4.0), die Echtzeit über Abos der Mobilithek (GTFS-RT und SIRI ET, CC BY-SA). Der Fernverkehr der DB kommt weiter von gtfs.de (CC BY 4.0, Echtzeit CC BY-SA 4.0), weil DELFI dafür keine Echtzeit hat. Call a Bike holt `rental-fetch` von MobiData BW (NVBW), nextbike direkt von nextbike ([operations-privacy.md](operations-privacy.md)). Kommt eine neue Datenquelle dazu, gehört sie in diese Liste.

```text
Quervia plant Routen mit dem Fahrrad, dem Auto und mit Bus und Bahn in ganz Deutschland und begleitet dich unterwegs mit Ansagen. Die App spricht nur mit unserem eigenen Server: ohne Werbung, ohne Konto, ohne Tracking und ohne Google-Dienste.

Hinweis: Quervia ist ein privates Projekt, keine Behörde und kein Verkehrsunternehmen, und vertritt weder staatliche Stellen noch Verkehrsunternehmen oder Verkehrsverbünde. Verbindlich sind die Angaben der Verkehrsunternehmen.

Fahrrad und Auto
• Routen in ganz Deutschland, auch auf Radwegen und ruhigen Nebenstraßen
• Navigation mit Abbiegeansagen, auch bei ausgeschaltetem Bildschirm und auf dem Sperrbildschirm
• Kommst du von der Route ab, rechnet Quervia neu

Bus und Bahn
• Verbindungen für den ganzen Nah- und Fernverkehr in Deutschland, mit Echtzeit, wo verfügbar
• Frühere und spätere Verbindungen, auf Wunsch nur Nahverkehr
• Vorschläge mit Bike & Ride und Leihrädern (nextbike, Call a Bike)
• Begleitung unterwegs: Hinweise zum Umsteigen und „Gleich aussteigen“, der Verlauf deiner Verbindung mit „Du bist hier“ und eine neue Verbindung, wenn du einen Anschluss verpasst

Suche und Orte
• Adressen, Haltestellen und Orte in ganz Deutschland
• Öffnungszeiten, Telefon, Website und Rollstuhl-Angaben zu Orten aus OpenStreetMap
• Favoriten und letzte Ziele, nur auf deinem Handy

Datenschutz
Quervia schickt nur das an unseren Server, was für Suche, Route und Karte nötig ist, und der Server speichert davon nichts: keine Zugriffsprotokolle, keine Suchbegriffe, keine Routen. Deinen Standort fragt die App nur ab, wenn du ihn antippst oder eine Navigation startest. Gespeicherte Ziele bleiben auf deinem Handy.

Quellen der Daten
• Fahrpläne (Soll-Fahrplandaten für ganz Deutschland): DELFI e.V. (https://www.delfi.de), veröffentlicht auf https://www.opendata-oepnv.de und über den Nationalen Zugangspunkt für Mobilitätsdaten (https://mobilithek.info), Lizenz CC BY 4.0. Fernverkehr der Deutschen Bahn: gtfs.de (https://gtfs.de), Lizenz CC BY 4.0.
• Echtzeitdaten (Verspätungen, Ausfälle): Echtzeitdaten der Verkehrsunternehmen und Verkehrsverbünde von DELFI e.V. über den Nationalen Zugangspunkt (https://mobilithek.info), Lizenz CC BY-SA. Fernverkehr der Deutschen Bahn: gtfs.de (https://gtfs.de/de/realtime/), Lizenz CC BY-SA 4.0.
• Leihräder: nextbike GmbH (https://www.nextbike.de) und Call a Bike über MobiData BW, die Mobilitätsdatenplattform der Nahverkehrsgesellschaft Baden-Württemberg (NVBW) im Auftrag des Verkehrsministeriums Baden-Württemberg (https://www.mobidata-bw.de).
• Karte, Adressen und Orte: © OpenStreetMap-Mitwirkende (https://www.openstreetmap.org/copyright), © OpenMapTiles.

Quervia ist kostenlos und werbefrei. Es ist noch früh: Wenn etwas nicht klappt, freuen wir uns über eine Nachricht.
```

**Grafiken** (Dateien im Projektordner unter `google-play/`, nicht im Repo):

| Grafik | Vorgabe | Datei |
| --- | --- | --- |
| App-Symbol | 512 × 512 PNG, 32 Bit, max. 1 MB | `icon-512.png` (Logo aus [brand/LEITFADEN.md](brand/LEITFADEN.md), ohne eigene Rundung; Play rundet selbst) |
| Vorstellungsgrafik | 1024 × 500 PNG oder JPEG, ohne Transparenz | `feature-1024x500.png` (weißes Logo quer auf Quervia-Grün `#1F6B4A`, darunter die Kurzbeschreibung) |
| Screenshots Smartphone | 2 bis 8, Seitenverhältnis bis 2:1, je Seite 320 bis 3840 px | `screenshot-*.png` aus dem Emulator, ohne echten Standort |

## App-Signatur (einmalig)

**Nicht umkehrbar, sobald die App im offenen Test oder in Produktion ist.** Neue Apps bekommen beim Anlegen automatisch einen von Google erzeugten App-Signaturschlüssel ([Play-Hilfe](https://support.google.com/googleplay/android-developer/answer/9842756)). Wir ersetzen ihn durch unseren Release-Schlüssel, sonst passen Play-Updates nicht auf die APKs von quervia.de, und die App-Links (`web/public/.well-known/assetlinks.json`) bräuchten einen zweiten Fingerabdruck. Erledigt am 30.11.2026.

1. **Mit Play geschützt → Play Store-Schutz → Play App-Signatur verwalten → Schlüssel ändern** → eine Kopie des eigenen App-Signaturschlüssels bereitstellen. Dort das **PEPK-Tool** (`pepk.jar`) und den **Verschlüsselungsschlüssel** (`encryption_public_key.pem`) nach `~/Downloads` laden.
2. Im Terminal auf dem Mac. PEPK fragt zweimal nach einem Passwort; bei unserem PKCS12-Keystore ist beides das `storePassword` aus `~/.quervia-release/keystore.properties`:
   ```sh
   java -jar ~/Downloads/pepk.jar --keystore="$HOME/.quervia-release/quervia-release.jks" --alias=quervia \
     --output="$HOME/.quervia-release/play-signing-key.zip" --include-cert --rsa-aes-encryption \
     --encryption-key-path="$HOME/Downloads/encryption_public_key.pem"
   ```
3. `play-signing-key.zip` hochladen. Einen eigenen Upload-Schlüssel laden wir nicht hoch: Derselbe Schlüssel ist dann auch Upload-Schlüssel. Ein getrennter Upload-Schlüssel brächte hier keine Sicherheit, weil der Signaturschlüssel für die APKs von quervia.de ohnehin auf dem Mac liegt.
4. Danach die ZIP-Datei löschen (`rm ~/.quervia-release/play-signing-key.zip`).
5. Prüfen: Auf derselben Seite muss der SHA-256-Fingerabdruck des **App-Signaturschlüssels** gleich `app/release-cert.sha256` sein.

Am besten vor dem ersten Upload. Ein Bundle, das vorher hochgeladen wurde, signiert Google mit seinem eigenen Schlüssel; Version 0.2.0 ist so im internen Test gelandet, deshalb kam 0.2.1 hinterher.

## Jede Version

1. Version wie in [release.md](release.md) hochzählen und bauen: `scripts/release-apk.sh` baut aus demselben Stand die APK für quervia.de und `dist/quervia-<versionName>.aab` für Play, beide mit dem Release-Schlüssel, und bricht ab, wenn `targetSdk` unter Plays Mindestwert liegt. Eine Version, ein `versionCode`, ein Tag für beide Wege.
2. In der Console den Track wählen (intern, geschlossen, Produktion) → **Neuen Release erstellen** → `quervia-<versionName>.aab` hochladen. Versionshinweise: die Spalte „Neu“ aus der Versionsliste in [tester.md](tester.md), mit `<de-DE>…</de-DE>`.
   Zwei Warnungen beim Veröffentlichen sind erwartet und harmlos: keine Offenlegungsdatei (wir verschleiern den Code nicht, `isMinifyEnabled = false`) und keine nativen Debug-Symbole (der native Code kommt von MapLibre, nicht von uns).
3. Vom internen Test zu „geschlossen“ und „Produktion“ das schon hochgeladene Bundle übernehmen (**Release übernehmen**), nicht neu bauen.
4. Nach der Freigabe auf einem eigenen Handy über Play aktualisieren und eine Route planen.

`targetSdk`: Play verlangt jedes Jahr zum 31. August das API-Level des Android-Releases aus dem Vorjahr ([Play-Hilfe](https://support.google.com/googleplay/android-developer/answer/11926878)). Seit 31.08.2026 ist das 36 (Android 16); zum 31.08.2027 voraussichtlich 37. Den Wert in `app/build.gradle.kts` und `PLAY_MIN_TARGET_SDK` in `scripts/release-apk.sh` dann gemeinsam anheben und die Verhaltensänderungen der neuen Android-Version im Emulator prüfen.

## Später

- **Android Auto**: Damit Android Auto die App aus Play ohne „Unbekannte Quellen“ zeigt, unter **Testen und veröffentlichen → Erweiterte Einstellungen → Formfaktoren** Android Auto hinzufügen. Google prüft dann gegen die Qualitätsrichtlinien für Auto-Apps. Erst nach dem geschlossenen Test angehen; danach den Abschnitt in [tester.md](tester.md) anpassen.
- **Tester-Anleitung**: Sobald der geschlossene Test läuft, bekommt [tester.md](tester.md) den Weg über Play (Einladungslink, Teilnahme bestätigen, aus Play installieren). Wer die APK von quervia.de hat, installiert einfach aus Play darüber.
- **Bestätigung als Entwickler**: Google verlangt für Apps außerhalb von Play schrittweise ein bestätigtes Entwicklerkonto und eine Registrierung des Paketnamens ([developer.android.com](https://developer.android.com/developer-verification)). Apps aus Play sind dabei über das Play-Konto abgedeckt. In der Console prüfen, ob `de.quervia.app` mit unserem Schlüssel als registriert gilt; dann ist auch die APK von quervia.de abgedeckt, weil sie denselben Paketnamen und Schlüssel hat.
