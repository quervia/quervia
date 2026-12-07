# Tester-APK bauen und verteilen

Stand 28.11.2026, für [#84](https://github.com/SpLinD/open-maps/issues/84). Einzelne Tester laden eine signierte Release-APK von [quervia.de/app](https://quervia.de/app); bis zur Freischaltung der Website ([#127](https://github.com/SpLinD/open-maps/issues/127)) brauchen sie dafür Benutzer und Passwort der Website. Der Nextcloud-Ordner von 0.1.0 bleibt als Ausweg. Gebaut wird auf dem Rechner mit dem Release-Schlüssel, nicht in der CI. Dasselbe Skript baut das App-Bundle für Google Play; Konsole, Formulare und Tracks beschreibt [play.md](play.md) (#85). Die Anleitung für Tester steht in [tester.md](tester.md).

Drei Dinge dürfen sich nach der ersten verteilten APK nicht mehr ändern, sonst lässt sich die nächste Version nicht über die alte installieren und Tester verlieren ihre gespeicherten Ziele:

- **Paketname** `de.quervia.app` (`applicationId` in `app/build.gradle.kts`). Debug-Builds heißen `de.quervia.app.dev` und „Quervia Dev“. Sie liegen deshalb neben der Tester-App auf demselben Gerät, und Gerätetests löschen nie die Ziele der Tester-App.
- **Release-Schlüssel**: Sein Fingerabdruck steht in `app/release-cert.sha256`. Ohne den Schlüssel gibt es kein Update mehr, nur Deinstallieren und neu installieren.
- **Endpunkt** `https://api.quervia.de`, fest in die APK gebaut. Ein Serverumzug ist damit nur eine DNS-Änderung. Tester können den Endpunkt in der App ändern, müssen es aber nicht.

## Einmalig: Release-Schlüssel anlegen

Auf dem Mac, außerhalb des Repos. Der Ordner liegt nicht in `~/Documents`, damit der Schlüssel nicht über iCloud synchronisiert wird.

```sh
mkdir -m 700 ~/.quervia-release
keytool -genkeypair -v -keystore ~/.quervia-release/quervia-release.jks -storetype PKCS12 \
  -alias quervia -keyalg RSA -keysize 4096 -validity 10000 -dname "CN=Quervia"
```

`keytool` fragt nach einem Passwort; bei PKCS12 gilt es auch für den Schlüssel. Danach `~/.quervia-release/keystore.properties` anlegen und mit `chmod 600` schützen:

```properties
storeFile=quervia-release.jks
storePassword=<Passwort>
keyAlias=quervia
keyPassword=<Passwort>
```

Den Fingerabdruck des Zertifikats ins Repo übernehmen. Er ist öffentlich (jede APK zeigt ihn) und lässt das Skript prüfen, dass wirklich mit diesem Schlüssel signiert wurde:

```sh
keytool -list -v -keystore ~/.quervia-release/quervia-release.jks -alias quervia | sed -n 's/^.*SHA256: //p' > app/release-cert.sha256
```

**Sichern, bevor die erste APK rausgeht.** `quervia-release.jks` und das Passwort an zwei Stellen außerhalb des Macs ablegen, z. B. als Anhang im Passwortmanager und auf einem USB-Stick. Nie einchecken, nie in den Nextcloud-Ordner für Tester. RSA 4096 mit gut 27 Jahren Laufzeit erfüllt auch die Vorgaben von Google Play. Dort lässt sich derselbe Schlüssel als App-Signaturschlüssel hochladen, dann laufen Nextcloud-Installationen über Play weiter (#85).

## Jede Version

1. `versionCode` um 1 und `versionName` in `app/build.gradle.kts` hochzählen und in der Versionsliste von [tester.md](tester.md) eine Zeile für die neue Version ergänzen, einchecken, mergen. Android installiert ein Update nur mit größerem `versionCode`. Die Spalte „Neu“ zeigt `quervia.de/app` als „Neu in dieser Version“, deshalb kurz und als einfacher Text, ohne Markdown.
2. Auf `main` mit sauberem Arbeitsstand bauen:
   ```sh
   scripts/release-apk.sh
   ```
   Das Skript bricht ab, wenn der Stand nicht eingecheckt ist, das Tag `v<versionName>` schon existiert, der `versionCode` nicht über dem der letzten Version liegt, `https://api.quervia.de/status` nicht antwortet, kein Schlüssel da ist oder die APK mit einem anderen Zertifikat als in `app/release-cert.sha256` signiert ist. Ergebnis: `dist/quervia-<versionName>.apk`, die Datei mit der SHA-256-Summe, `dist/latest.json` mit Version, Datum, Größe, Summe und dem „Neu“ aus tester.md sowie `dist/quervia-<versionName>.aab` für Google Play ([play.md](play.md)). Ohne Zeile in tester.md bricht es ab, ebenso wenn das App-Bundle nicht mit dem Release-Schlüssel signiert ist oder `targetSdk` unter dem Mindestwert von Google Play liegt.
3. Im Emulator prüfen (nie auf dem Pixel per Gerätetest): `adb install -r dist/quervia-<versionName>.apk`, starten, eine Fahrrad- und eine ÖPNV-Route planen. Zusätzlich `.claude/verify.sh --server fahrrad oepnv` mit `QUERVIA_ENDPOINT=https://api.quervia.de`.
4. Auf `quervia.de/app` veröffentlichen:
   ```sh
   scripts/publish-apk.sh
   ```
   Das Skript prüft Summe und `latest.json`, packt die drei Dateien und lässt sie auf dem Server von `backend/install_apk.py` nach `/opt/open-maps/web/downloads` legen (das Skript muss dafür auf dem Server liegen, es kommt mit dem Backend-Deploy). Das prüft alles noch einmal, nimmt nichts anderes aus dem Archiv an und schreibt `latest.json` zuletzt, sodass die Seite die neue Version erst zeigt, wenn die APK vollständig da ist. Die vorige APK bleibt liegen, ältere löscht es. Danach `quervia.de/app` auf dem Handy öffnen, Version prüfen, herunterladen und installieren. Tester einfach Bescheid sagen; der Link bleibt gleich.
5. Das App-Bundle in der Play Console hochladen, siehe [play.md](play.md), „Jede Version“.
6. Tag setzen, wie das Skript es zum Schluss ausgibt: `git tag -a v<versionName> -m "…" && git push origin v<versionName>`.

Andere Schlüsseldatei oder anderer Endpunkt, z. B. für einen Probebau: `QUERVIA_KEYSTORE=/pfad/keystore.properties QUERVIA_ENDPOINT=https://… scripts/release-apk.sh`.

## Nextcloud-Ordner (Ausweg)

Für Tester, die nicht über `quervia.de/app` laden können. Ein Ordner „Quervia Testversion“ mit:

- `quervia-<versionName>.apk`, nur die neueste Version, damit niemand eine alte erwischt
- `quervia-<versionName>.apk.sha256`
- `Anleitung.pdf` oder `Anleitung.md` aus [tester.md](tester.md)

Freigabe als öffentlicher Link, nur lesen, ohne Ablaufdatum, gern mit Passwort. Der Link bleibt bei jeder neuen Version gleich; Tester öffnen ihn einfach wieder.

## Grenzen

- Kein automatisches Update über quervia.de. Tester erfahren von neuen Versionen nur, wenn Niels Bescheid gibt; `quervia.de/app` zeigt immer die neueste. Automatische Updates gibt es über Google Play ([play.md](play.md)).
- Google kündigte 2025 an, dass Apps auf zertifizierten Android-Geräten außerhalb des Play Store ab 2026/2027 nur noch von verifizierten Entwicklern installiert werden können, schrittweise nach Ländern. Mit dem Play-Konto ist das abgedeckt, siehe [play.md](play.md), „Später“.
