#!/usr/bin/env bash
# Quervia: builds a version as described in docs/release.md. Runs on the machine with the release key, never in CI.
#
#   scripts/release-apk.sh            baut aus dem sauberen Stand dist/quervia-<versionName>.apk mit
#                                     dist/latest.json für quervia.de/app (scripts/publish-apk.sh) und
#                                     dist/quervia-<versionName>.aab für Google Play (docs/play.md)
#
# Umgebung (optional):
#   QUERVIA_KEYSTORE   keystore.properties des Release-Schlüssels (Standard ~/.quervia-release/keystore.properties)
#   QUERVIA_ENDPOINT   eingebauter Dienst-Endpunkt (Standard https://api.quervia.de)
#
# Bricht ab, wenn der Arbeitsstand nicht sauber ist, die Version schon veröffentlicht wurde, der Endpunkt
# nicht antwortet oder APK bzw. App-Bundle nicht mit dem Schlüssel aus app/release-cert.sha256 signiert sind.
# Derselbe Schlüssel ist bei Google Play App-Signaturschlüssel und Upload-Schlüssel, deshalb tragen APK und
# App-Bundle dieselbe Signatur, und Play-Installationen und APKs von quervia.de lassen sich gegenseitig aktualisieren.
# Written for macOS bash 3.2 and Linux.

set -euo pipefail
cd "$(dirname "$0")/.."

KEYSTORE="${QUERVIA_KEYSTORE:-$HOME/.quervia-release/keystore.properties}"
ENDPOINT="${QUERVIA_ENDPOINT:-https://api.quervia.de}"
EXPECTED_CERT_FILE="app/release-cert.sha256"
OUT_DIR="dist"

fail() { echo "FEHLER: $*" >&2; exit 1; }

# --- Werkzeuge -------------------------------------------------------------------------------
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [ -z "$SDK" ] && [ -f local.properties ]; then SDK=$(sed -n 's/^sdk\.dir=//p' local.properties | tail -n 1); fi
[ -n "$SDK" ] && [ -d "$SDK" ] || fail "kein Android-SDK (ANDROID_HOME oder local.properties)"
# Neueste stabile Build-Tools (ohne -rc), numerisch sortiert; macOS-sort kennt nicht überall -V.
BUILD_TOOLS=$(find "$SDK/build-tools" -mindepth 1 -maxdepth 1 ! -name '*-rc*' 2>/dev/null | awk -F/ '{print $NF "\t" $0 "/"}' \
  | sort -t. -k1,1n -k2,2n -k3,3n | tail -n 1 | cut -f2)
[ -n "$BUILD_TOOLS" ] || fail "keine Android Build-Tools unter $SDK/build-tools"
APKSIGNER="${BUILD_TOOLS}apksigner"
AAPT2="${BUILD_TOOLS}aapt2"
KEYTOOL="keytool"; [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/keytool" ] && KEYTOOL="$JAVA_HOME/bin/keytool"
command -v "$KEYTOOL" >/dev/null || fail "kein keytool (JDK); JAVA_HOME setzen"
sha256() { if command -v shasum >/dev/null; then shasum -a 256 "$1"; else sha256sum "$1"; fi | awk '{print $1}'; }

# --- Vorbedingungen --------------------------------------------------------------------------
[ -f "$KEYSTORE" ] || fail "$KEYSTORE fehlt. Schlüssel einmalig anlegen, siehe docs/release.md"
[ -f "$EXPECTED_CERT_FILE" ] || fail "$EXPECTED_CERT_FILE fehlt. Fingerabdruck des Release-Zertifikats eintragen, siehe docs/release.md"
EXPECTED_CERT=$(tr -d ' :\n' < "$EXPECTED_CERT_FILE" | tr 'A-F' 'a-f')

if ! git diff --quiet HEAD || [ -n "$(git ls-files --others --exclude-standard)" ]; then
  fail "Arbeitsstand nicht sauber. Eine Tester-APK wird nur aus einem eingecheckten Stand gebaut."
fi
COMMIT=$(git rev-parse --short HEAD)

VERSION_CODE=$(sed -n 's/^ *versionCode *= *\([0-9]*\).*/\1/p' app/build.gradle.kts | head -n 1)
VERSION_NAME=$(sed -n 's/^ *versionName *= *"\([^"]*\)".*/\1/p' app/build.gradle.kts | head -n 1)
[ -n "$VERSION_CODE" ] && [ -n "$VERSION_NAME" ] || fail "versionCode/versionName nicht in app/build.gradle.kts gefunden"
TAG="v$VERSION_NAME"
case "$VERSION_NAME" in *[!0-9A-Za-z.+-]*) fail "versionName \"$VERSION_NAME\" darf nur Ziffern, Buchstaben und . + - enthalten (Dateiname auf quervia.de/app)";; esac

# Was neu ist, zeigt quervia.de/app; es kommt aus der Versionsliste der Tester-Anleitung.
CHANGES=$(awk -F'|' -v v="$VERSION_NAME" '{ gsub(/^ +| +$/, "", $2) } $2 == v { gsub(/^ +| +$/, "", $4); print $4; exit }' docs/tester.md)
[ -n "$CHANGES" ] || fail "Keine Zeile für $VERSION_NAME in der Versionsliste von docs/tester.md. Zeile ergänzen und einchecken (docs/release.md, Schritt 1)."

git fetch -q --tags origin 2>/dev/null || echo "Hinweis: Tags von origin nicht abrufbar, prüfe nur lokale Tags"
if git rev-parse -q --verify "refs/tags/$TAG" >/dev/null; then
  fail "$TAG gibt es schon. versionCode und versionName in app/build.gradle.kts hochzählen und einchecken."
fi
LAST_TAG=$(git tag --list 'v*' --sort=-creatordate | head -n 1)
if [ -n "$LAST_TAG" ]; then
  LAST_CODE=$(git show "$LAST_TAG:app/build.gradle.kts" | sed -n 's/^ *versionCode *= *\([0-9]*\).*/\1/p' | head -n 1)
  [ "$VERSION_CODE" -gt "${LAST_CODE:-0}" ] || fail "versionCode $VERSION_CODE ist nicht größer als $LAST_CODE ($LAST_TAG); Android würde das Update ablehnen."
fi

echo "==> Endpunkt $ENDPOINT/status"
curl -fsS -m 15 "$ENDPOINT/status" >/dev/null || fail "$ENDPOINT antwortet nicht. Mit diesem Endpunkt würde die APK nicht funktionieren."

# --- Bauen -----------------------------------------------------------------------------------
echo "==> Baue $VERSION_NAME (versionCode $VERSION_CODE) aus $COMMIT"
./gradlew --console=plain clean assembleRelease bundleRelease \
  "-PquerviaEndpoint=$ENDPOINT" "-PquerviaKeystore=$KEYSTORE" -PquerviaRequireReleaseKey=true

APK="app/build/outputs/apk/release/app-release.apk"
AAB="app/build/outputs/bundle/release/app-release.aab"
[ -f "$APK" ] || fail "$APK nicht gebaut"
[ -f "$AAB" ] || fail "$AAB nicht gebaut"

# --- Prüfen ----------------------------------------------------------------------------------
"$APKSIGNER" verify "$APK" || fail "Signatur ungültig"
CERT=$("$APKSIGNER" verify --print-certs "$APK" | sed -n 's/^Signer #1 certificate SHA-256 digest: //p' | tr -d ' :' | tr 'A-F' 'a-f')
[ "$CERT" = "$EXPECTED_CERT" ] || fail "APK ist mit $CERT signiert, erwartet $EXPECTED_CERT ($EXPECTED_CERT_FILE)"
BADGING=$("$AAPT2" dump badging "$APK")
grep -q "versionCode='$VERSION_CODE'" <<<"$BADGING" || fail "versionCode in der APK passt nicht"
if grep -q "application-debuggable" <<<"$BADGING"; then fail "APK ist debugbar"; fi
PACKAGE=$(sed -n "s/^package: name='\([^']*\)'.*/\1/p" <<<"$BADGING")
grep -q "targetSdkVersion:'" <<<"$BADGING" || fail "targetSdkVersion nicht in der APK gefunden"
TARGET_SDK=$(sed -n "s/^targetSdkVersion:'\([0-9]*\)'.*/\1/p" <<<"$BADGING")
# Google Play nimmt seit 31.08.2026 nur targetSdk 36 oder höher an; die Grenze steigt jedes Jahr (docs/play.md).
PLAY_MIN_TARGET_SDK=36
[ "$TARGET_SDK" -ge "$PLAY_MIN_TARGET_SDK" ] || fail "targetSdk $TARGET_SDK; Google Play verlangt mindestens $PLAY_MIN_TARGET_SDK"

# Das App-Bundle ist JAR-signiert; Play prüft beim Hochladen, dass es mit dem Upload-Schlüssel signiert ist.
AAB_CERT=$("$KEYTOOL" -printcert -jarfile "$AAB" | sed -n 's/^[[:space:]]*SHA256: //p' | head -n 1 | tr -d ' :' | tr 'A-F' 'a-f')
[ -n "$AAB_CERT" ] || fail "App-Bundle ist nicht signiert"
[ "$AAB_CERT" = "$EXPECTED_CERT" ] || fail "App-Bundle ist mit $AAB_CERT signiert, erwartet $EXPECTED_CERT ($EXPECTED_CERT_FILE)"

mkdir -p "$OUT_DIR"
TARGET="$OUT_DIR/quervia-$VERSION_NAME.apk"
cp "$APK" "$TARGET"
HASH=$(sha256 "$TARGET")
echo "$HASH  quervia-$VERSION_NAME.apk" > "$TARGET.sha256"
BUNDLE="$OUT_DIR/quervia-$VERSION_NAME.aab"
cp "$AAB" "$BUNDLE"
BUNDLE_HASH=$(sha256 "$BUNDLE")
echo "$BUNDLE_HASH  quervia-$VERSION_NAME.aab" > "$BUNDLE.sha256"
BYTES=$(wc -c < "$TARGET" | tr -d ' ')
json_text() { printf '%s' "$1" | sed -e 's/\\/\\\\/g' -e 's/"/\\"/g' | tr -d '\000-\037'; }
# Für scripts/publish-apk.sh: die Angaben, die quervia.de/app zeigt (web/src/download.ts).
cat > "$OUT_DIR/latest.json" <<EOF
{"version": "$VERSION_NAME", "versionCode": $VERSION_CODE, "date": "$(date +%Y-%m-%d)", "file": "quervia-$VERSION_NAME.apk", "bytes": $BYTES, "sha256": "$HASH", "commit": "$COMMIT", "changes": "$(json_text "$CHANGES")"}
EOF

cat <<EOF

Fertig: $TARGET
        $BUNDLE
  Paket        $PACKAGE
  Version      $VERSION_NAME (versionCode $VERSION_CODE, targetSdk $TARGET_SDK), Commit $COMMIT
  Endpunkt     $ENDPOINT
  Zertifikat   $CERT
  SHA-256      $HASH (APK)
               $BUNDLE_HASH (App-Bundle)

Nächste Schritte (docs/release.md):
  1. Im Emulator prüfen: adb install -r $TARGET, Fahrrad- und ÖPNV-Route planen.
  2. Auf quervia.de/app veröffentlichen: scripts/publish-apk.sh
  3. $BUNDLE in der Play Console hochladen (docs/play.md, "Every version").
  4. git tag -a $TAG -m "Version $VERSION_NAME, APK SHA-256 $HASH" && git push origin $TAG
EOF
