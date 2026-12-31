# Google Play

As of 30.11.2026. Quervia reaches testers through Google Play, and later everyone. The APK on [quervia.de/app](https://quervia.de/app) stays alongside ([release.md](release.md)). Both are signed with the same key, so Play updates an APK from quervia.de and vice versa without uninstalling.

**Who does what:** The maintainer holds the developer account (personal) and does everything in the Play Console: forms, uploads, testers, publishing. Agents prepare in the repository: app bundle, privacy policy, texts, images, answers for the forms. Account settings, payments and every publication are the maintainer's own.

Field names below are the Play Console's German labels.

## Process

1. **Internal test** (up to 100 testers, no review by Google, available at once): create the app, upload the first bundle with our signing key, install it via Play on one of our own phones and check that it replaces the APK from quervia.de without losing the saved places.
2. **Closed test**: for new personal accounts Google requires, before production access, a closed test with **at least 12 testers who stay opted in for 14 days in a row** ([Play help](https://support.google.com/googleplay/android-developer/answer/14151465)). Each tester needs a Google account whose e-mail address goes on the tester list. The tester list is the Google Group `https://groups.google.com/g/quervia` (anyone may join); [quervia.de/testen](https://quervia.de/testen) (`web/testen.html`, public) walks testers through joining it, the opt-in page `https://play.google.com/apps/testing/de.quervia.app` and the install. Never pay for testers: that breaks Play's policies. Google reviews the closed test, so the store listing and every form under „App-Inhalte“ must be complete.
3. **Production**: after the 14 days, apply for production access in the console (answer the questions about the test), then publish.

**As of 2.12.2026:** app created, signing key switched to ours, 0.2.1 in internal test. Google rejected the first review for the closed test because the description lacked official data sources; new description below, then resubmit.

## Create the app

„App erstellen“:

| Field | Answer |
| --- | --- |
| App-Name | `Quervia` |
| Standardsprache | Deutsch (Deutschland) – de-DE |
| App oder Spiel | App |
| Kostenlos oder kostenpflichtig | Kostenlos (cannot be changed later; Quervia is free, donations only) |
| Erklärungen | confirm both |

## App content (dashboard „App einrichten“)

| Form | Answer |
| --- | --- |
| Datenschutzerklärung | `https://quervia.de/datenschutz` (reachable without the website password, `web/datenschutz.html`) |
| App-Zugriff | All features are available without special access (no account, no login) |
| Anzeigen | No, the app contains no ads |
| Inhaltseinstufung | Give the e-mail address, category „Alle anderen App-Typen“, every question No: no violence, no sexual content, no drugs, no gambling, no communication or content between users, no sharing of location with other users, no digital purchases, no unrestricted internet access in the app (places' websites open in the browser). Result: USK 0 / PEGI 3 |
| Zielgruppe | 13–15, 16–17, 18 and older. „Könnte die App Kinder ansprechen?“ No. Do not choose under 13, otherwise the Families programme applies |
| Nachrichten-App | No |
| Behörden-App | No |
| Finanzfunktionen | None |
| Gesundheit | No health features |
| Werbe-ID | No, the app uses no advertising ID (no Google services in the app) |
| Berechtigungen für Dienste im Vordergrund | see below |
| Datensicherheit | see below |

### Foreground service permissions

The app has a foreground service of type `location` (`NavigationService`, `FOREGROUND_SERVICE_LOCATION`). Play asks for purpose and a video.

- **Type:** location
- **Use case:** navigation
- **Description** (entered in German): „Während einer vom Nutzer gestarteten Navigation (Fahrrad, Auto oder Begleitung einer ÖPNV-Verbindung) läuft ein Vordergrunddienst mit dauerhafter Benachrichtigung. Er liest die Position, damit Abbiegeansagen und Hinweise zum Aussteigen auch bei ausgeschaltetem Bildschirm oder in einer anderen App kommen. Er endet, wenn der Nutzer die Navigation beendet oder das Ziel erreicht. Die App fordert keine Standortberechtigung für den Hintergrund an.“
- **Video:** a short recording from the emulator (plan a bike route, „Los“, notification in the shade, home screen, navigation keeps running as a Live Update), as "unlisted" on YouTube or as a shared link. Kept in the project folder as `google-play/fgs-navigation.mp4`.

The app never requests background location (`ACCESS_BACKGROUND_LOCATION` is removed from the manifest), so there is no form for it.

### Data safety

Basis: [operations-privacy.md](operations-privacy.md) and the privacy policy. Play counts everything that leaves the device as "collected", even if the server does not store it; for that there is the option "processed ephemerally".

| Question | Answer |
| --- | --- |
| Does the app collect or share user data of the required types? | Yes |
| Is all user data encrypted in transit? | Yes (HTTPS only, `usesCleartextTraffic=false`) |
| Account creation | The app does not allow accounts |
| Can users request that their data be deleted? | No; the server stores nothing, on the device users delete it themselves (explained in the privacy policy) |

Data types, each **collected: yes, shared: no, processed ephemerally: yes, optional** (the app is usable without), **purpose: app functionality**:

| Category | Data type | What for |
| --- | --- | --- |
| Location | Precise location | Start of a route, recalculation on the way |
| Location | Approximate location | the same, when only approximate location is granted |
| App activity | In-app search history | Search text to our own server, reference point rounded to about 1 km |

Do not declare: crash logs and diagnostics (the app sends none), device IDs, personal info, contacts, photos. What Android Auto or Google Play collect themselves does not belong in Quervia's form.

## Store listing

| Field | Text |
| --- | --- |
| App-Name (max. 30) | Quervia |
| Kurzbeschreibung (max. 80) | Fahrrad-, Auto- und ÖPNV-Routen für ganz Deutschland. Ohne Werbung, ohne Konto. |
| Kategorie | Karten & Navigation |
| E-Mail-Adresse | contact address from the privacy policy (publicly visible) |
| Website | leave empty until quervia.de is reachable without a password |
| Datenschutzerklärung | `https://quervia.de/datenschutz` |

**Full description** (max. 4000 characters, German):

Mention Android Auto only once it is enabled in the console and reviewed by Google (see "Later"); before that Android Auto does not show the app from Play.

The notice and the section „Quellen der Daten“ stay in (notice at the top; the maintainer would prefer it at the bottom because users do not care, and may move it after approval. Google reviews every change of the description again): on 2.12.2026 Google rejected the app under the "Misleading Claims" policy ("Source Link is Not from Official Entity"). For Google, timetables count as government information; the description must therefore name the official sources with working links and say clearly that Quervia does not represent a government body. Just "timetable data from gtfs.de" was not enough. Since 5.12.2026 regional and local transport come directly from DELFI e.V.: the timetable as GTFS from opendata-oepnv.de (CC BY 4.0), real time via Mobilithek subscriptions (GTFS-RT and SIRI ET, CC BY-SA). DB long-distance trains still come from gtfs.de (CC BY 4.0, real time CC BY-SA 4.0), because DELFI has no real time for them. `rental-fetch` gets Call a Bike from MobiData BW (NVBW) and nextbike directly from nextbike ([operations-privacy.md](operations-privacy.md)). When a new data source is added, it belongs in this list.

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
• Fahrpläne (Soll-Fahrplandaten für ganz Deutschland): DELFI e.V. (https://www.delfi.de), veröffentlicht auf https://www.opendata-oepnv.de und über den Nationalen Zugangspunkt für Mobilitätsdaten (https://mobilithek.info), Lizenz CC BY 4.0. Fernverkehr der Deutschen Bahn: gtfs.de (https://gtfs.de), Lizenz CC BY 4.0. Einzelne Tage in Bonn, Köln und im Rhein-Sieg-Kreis: Verkehrsverbund Rhein-Sieg (https://www.vrs.de), Datenlizenz Deutschland Zero 2.0.
• Echtzeitdaten (Verspätungen, Ausfälle): Echtzeitdaten der Verkehrsunternehmen und Verkehrsverbünde von DELFI e.V. über den Nationalen Zugangspunkt (https://mobilithek.info), Lizenz CC BY-SA. Fernverkehr der Deutschen Bahn: gtfs.de (https://gtfs.de/de/realtime/), Lizenz CC BY-SA 4.0.
• Leihräder: nextbike GmbH (https://www.nextbike.de) und Call a Bike über MobiData BW, die Mobilitätsdatenplattform der Nahverkehrsgesellschaft Baden-Württemberg (NVBW) im Auftrag des Verkehrsministeriums Baden-Württemberg (https://www.mobidata-bw.de).
• Karte, Adressen und Orte: © OpenStreetMap-Mitwirkende (https://www.openstreetmap.org/copyright), © OpenMapTiles.
• Baustellen und Sperrungen in Bayern: Bayerische Straßenbauverwaltung, Zentralstelle für Verkehrsmanagement, https://mobilithek.info/offers/110000000002507001, GeoNutzV (https://www.gesetze-im-internet.de/geonutzv/), Daten verändert.
• Baustellen und Sperrungen in Sachsen: Landesamt für Straßenbau und Verkehr des Freistaates Sachsen, „Arbeitsstellen längerer Dauer auf Bundes-, Staats-, Kreis- und Gemeindestraßen in Sachsen“, https://mobilithek.info/offers/608439575154401280, CC BY 4.0 (https://creativecommons.org/licenses/by/4.0/deed.de), Daten verändert.
• Baustellen und Sperrungen in Mecklenburg-Vorpommern: Landesamt für Straßenbau und Verkehr Mecklenburg-Vorpommern, „Arbeitsstellen auf klassifizierten Straßen in Mecklenburg-Vorpommern“, https://mobilithek.info/offers/110000000002802000, GeoNutzV (https://www.gesetze-im-internet.de/geonutzv/), Daten verändert.

Quervia ist kostenlos und werbefrei. Es ist noch früh: Wenn etwas nicht klappt, freuen wir uns über eine Nachricht.
```

**Graphics** (files in the project folder under `google-play/`, not in the repository):

| Graphic | Requirement | File |
| --- | --- | --- |
| App icon | 512 × 512 PNG, 32 bit, max. 1 MB | `icon-512.png` (logo from [brand/GUIDELINES.md](brand/GUIDELINES.md), without own rounding; Play rounds itself) |
| Feature graphic | 1024 × 500 PNG or JPEG, no transparency | `feature-1024x500.png` (white horizontal logo on Quervia green `#1F6B4A`, the short description below) |
| Phone screenshots | 2 to 8, aspect ratio up to 2:1, 320 to 3840 px per side | `screenshot-*.png` from the emulator, without a real location |

## App signing (once)

**Irreversible once the app is in open testing or production.** New apps automatically get an app signing key generated by Google when created ([Play help](https://support.google.com/googleplay/android-developer/answer/9842756)). We replace it with our release key, otherwise Play updates would not fit the APKs from quervia.de, and the app links (`web/public/.well-known/assetlinks.json`) would need a second fingerprint. Done on 30.11.2026.

1. **Mit Play geschützt → Play Store-Schutz → Play App-Signatur verwalten → Schlüssel ändern** → provide a copy of our own app signing key. Download the **PEPK tool** (`pepk.jar`) and the **encryption key** (`encryption_public_key.pem`) there into `~/Downloads`.
2. In a terminal on the release machine. PEPK asks twice for a password; with our PKCS12 keystore both are the `storePassword` from `~/.quervia-release/keystore.properties`:
   ```sh
   java -jar ~/Downloads/pepk.jar --keystore="$HOME/.quervia-release/quervia-release.jks" --alias=quervia \
     --output="$HOME/.quervia-release/play-signing-key.zip" --include-cert --rsa-aes-encryption \
     --encryption-key-path="$HOME/Downloads/encryption_public_key.pem"
   ```
3. Upload `play-signing-key.zip`. We do not upload a separate upload key: the same key is then also the upload key. A separate upload key would add no security here, because the signing key for the APKs from quervia.de is on the release machine anyway.
4. Then delete the ZIP file (`rm ~/.quervia-release/play-signing-key.zip`).
5. Check: on the same page the SHA-256 fingerprint of the **app signing key** must equal `app/release-cert.sha256`.

Best done before the first upload. Google signs a bundle uploaded before that with its own key; version 0.2.0 ended up in internal test that way, which is why 0.2.1 followed.

## Every version

1. Bump the version as in [release.md](release.md) and build: `scripts/release-apk.sh` builds from the same tree the APK for quervia.de and `dist/quervia-<versionName>.aab` for Play, both with the release key, and stops if `targetSdk` is below Play's minimum. One version, one `versionCode`, one tag for both paths.
2. In the console choose the track (internal, closed, production) → **Neuen Release erstellen** → upload `quervia-<versionName>.aab`. Release notes: the „Neu“ column from the version list in [tester.md](tester.md), wrapped in `<de-DE>…</de-DE>`.
   Two warnings on publishing are expected and harmless: no deobfuscation file (we do not obfuscate, `isMinifyEnabled = false`) and no native debug symbols (the native code comes from MapLibre, not from us).
3. From internal test to closed and production, promote the bundle already uploaded (**Release übernehmen**), do not rebuild.
4. After approval, update via Play on one of our own phones and plan a route.

`targetSdk`: every year by 31 August Play requires the API level of the previous year's Android release ([Play help](https://support.google.com/googleplay/android-developer/answer/11926878)). Since 31.08.2026 that is 36 (Android 16); by 31.08.2027 probably 37. Then raise the value in `app/build.gradle.kts` and `PLAY_MIN_TARGET_SDK` in `scripts/release-apk.sh` together and check the behaviour changes of the new Android version in the emulator.

## Later

- **Android Auto**: for Android Auto to show the app from Play without "unknown sources", add Android Auto under **Testen und veröffentlichen → Erweiterte Einstellungen → Formfaktoren**. Google then reviews against the quality guidelines for car apps. Only after the closed test; afterwards adjust the section in [tester.md](tester.md).
- **Tester guide**: once the closed test runs, [tester.md](tester.md) gets the Play path (invitation link, confirm participation, install from Play). Whoever has the APK from quervia.de simply installs from Play over it.
- **Developer verification**: Google gradually requires a verified developer account and a registration of the package name for apps outside Play ([developer.android.com](https://developer.android.com/developer-verification)). Apps from Play are covered by the Play account. Check in the console whether `de.quervia.app` counts as registered with our key; then the APK from quervia.de is covered too, because it has the same package name and key.
