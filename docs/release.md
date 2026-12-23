# Building and distributing the tester APK

As of 28.11.2026. Individual testers download a signed release APK from [quervia.de/app](https://quervia.de/app); for now they need the website's user name and password for it. The Nextcloud folder from 0.1.0 remains as a fallback. The build runs on the machine that holds the release key, not in CI. The same script builds the app bundle for Google Play; console, forms and tracks are described in [play.md](play.md). The guide for testers is in [tester.md](tester.md) (German, for testers).

Three things must not change after the first distributed APK, otherwise the next version cannot be installed over the old one and testers lose their saved places:

- **Package name** `de.quervia.app` (`applicationId` in `app/build.gradle.kts`). Debug builds are called `de.quervia.app.dev` and „Quervia Dev“. That is why they sit next to the tester app on the same device, and device tests never delete the tester app's places.
- **Release key**: its fingerprint is in `app/release-cert.sha256`. Without the key there are no more updates, only uninstalling and reinstalling.
- **Endpoint** `https://api.quervia.de`, built into the APK. Moving the server is then only a DNS change. Testers can change the endpoint in the app but do not have to.

## Once: create the release key

On the release machine, outside the repository. The folder is not in `~/Documents`, so the key is not synced to a cloud drive.

```sh
mkdir -m 700 ~/.quervia-release
keytool -genkeypair -v -keystore ~/.quervia-release/quervia-release.jks -storetype PKCS12 \
  -alias quervia -keyalg RSA -keysize 4096 -validity 10000 -dname "CN=Quervia"
```

`keytool` asks for a password; with PKCS12 it also applies to the key. Then create `~/.quervia-release/keystore.properties` and protect it with `chmod 600`:

```properties
storeFile=quervia-release.jks
storePassword=<password>
keyAlias=quervia
keyPassword=<password>
```

Copy the certificate fingerprint into the repository. It is public (every APK shows it) and lets the script check that the key really signed the build:

```sh
keytool -list -v -keystore ~/.quervia-release/quervia-release.jks -alias quervia | sed -n 's/^.*SHA256: //p' > app/release-cert.sha256
```

**Back it up before the first APK goes out.** Keep `quervia-release.jks` and the password in two places off the release machine, e.g. as an attachment in the password manager and on a USB stick. Never commit it, never put it in the testers' Nextcloud folder. RSA 4096 with a good 27 years of validity also meets Google Play's requirements. The same key can be uploaded there as the app signing key, so Nextcloud installs keep updating through Play.

## Every version

1. Increase `versionCode` by 1 and bump `versionName` in `app/build.gradle.kts`, add a line for the new version to the version list in [tester.md](tester.md), commit, merge. Android installs an update only with a larger `versionCode`. `quervia.de/app` shows the „Neu“ column as „Neu in dieser Version“, so keep it short, German and plain text, without Markdown.
2. Build on `main` with a clean working tree:
   ```sh
   scripts/release-apk.sh
   ```
   The script stops if the tree is not committed, the tag `v<versionName>` already exists, the `versionCode` is not above the last version's, `https://api.quervia.de/status` does not answer, there is no key, or the APK is signed with a certificate other than the one in `app/release-cert.sha256`. Result: `dist/quervia-<versionName>.apk`, the file with its SHA-256 sum, `dist/latest.json` with version, date, size, sum and the „Neu“ text from tester.md, and `dist/quervia-<versionName>.aab` for Google Play ([play.md](play.md)). Without a line in tester.md it stops, as it does when the app bundle is not signed with the release key or `targetSdk` is below Google Play's minimum.
3. Check in the emulator (never on a real phone): `adb install -r dist/quervia-<versionName>.apk`, start it, plan a bike and a public-transport route. Also `.claude/verify.sh --server bicycle transit` with `QUERVIA_ENDPOINT=https://api.quervia.de`.
4. Publish on `quervia.de/app`:
   ```sh
   scripts/publish-apk.sh
   ```
   The script checks the sum and `latest.json`, packs the three files and has `backend/install_apk.py` on the server put them into `/opt/open-maps/web/downloads` (the script must be on the server for this; it arrives with the backend deploy). That checks everything again, accepts nothing else from the archive and writes `latest.json` last, so the page shows the new version only once the APK is completely there. The previous APK stays, older ones are deleted. Then open `quervia.de/app` on a phone, check the version, download and install. Just tell the testers; the link stays the same.
5. Upload the app bundle in the Play Console, see [play.md](play.md), "Every version".
6. Tag as the script prints at the end: `git tag -a v<versionName> -m "…" && git push origin v<versionName>`.

Another key file or another endpoint, e.g. for a trial build: `QUERVIA_KEYSTORE=/path/keystore.properties QUERVIA_ENDPOINT=https://… scripts/release-apk.sh`.

## Nextcloud folder (fallback)

For testers who cannot download from `quervia.de/app`. A folder „Quervia Testversion“ with:

- `quervia-<versionName>.apk`, only the newest version, so nobody picks up an old one
- `quervia-<versionName>.apk.sha256`
- `Anleitung.pdf` or `Anleitung.md` from [tester.md](tester.md)

Share it as a public link, read only, without expiry date, preferably with a password. The link stays the same for every new version; testers simply open it again.

## Limits

- No automatic update via quervia.de. Testers learn about new versions only when the maintainer tells them; `quervia.de/app` always shows the newest. Automatic updates come through Google Play ([play.md](play.md)).
- In 2025 Google announced that from 2026/2027 apps on certified Android devices outside the Play Store can only be installed from verified developers, rolled out country by country. The Play account covers this, see [play.md](play.md), "Later".
