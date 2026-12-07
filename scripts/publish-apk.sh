#!/usr/bin/env bash
# Quervia: die mit scripts/release-apk.sh gebaute Tester-APK auf quervia.de/app veröffentlichen (docs/release.md).
#
#   scripts/publish-apk.sh            lädt dist/quervia-<versionName>.apk, die .sha256 und dist/latest.json hoch
#
# Umgebung (optional):
#   QUERVIA_SERVER   ssh-Ziel (Standard root@api.quervia.de)
#
# Prüft hier Summe und latest.json, packt die drei Dateien und lässt sie auf dem Server von backend/install_apk.py
# nach /opt/open-maps/web/downloads legen (neben web/dist, damit ein Website-Deploy sie nicht löscht). Der Proxy
# liefert sie unter /downloads/ aus (backend/Caddyfile), quervia.de/app zeigt die Version aus latest.json.
# Written for macOS bash 3.2 and Linux.

set -euo pipefail
cd "$(dirname "$0")/.."

SERVER="${QUERVIA_SERVER:-root@api.quervia.de}"
OUT_DIR="dist"

fail() { echo "FEHLER: $*" >&2; exit 1; }
sha256() { if command -v shasum >/dev/null; then shasum -a 256 "$1"; else sha256sum "$1"; fi | awk '{print $1}'; }

VERSION_NAME=$(sed -n 's/^ *versionName *= *"\([^"]*\)".*/\1/p' app/build.gradle.kts | head -n 1)
case "$VERSION_NAME" in ''|*[!0-9A-Za-z.+-]*) fail "versionName \"$VERSION_NAME\" aus app/build.gradle.kts taugt nicht als Dateiname";; esac
FILE="quervia-$VERSION_NAME.apk"

for f in "$FILE" "$FILE.sha256" latest.json; do
  [ -f "$OUT_DIR/$f" ] || fail "$OUT_DIR/$f fehlt. Zuerst scripts/release-apk.sh laufen lassen."
done
grep -q "\"file\": \"$FILE\"" "$OUT_DIR/latest.json" || fail "$OUT_DIR/latest.json gehört nicht zu $FILE. scripts/release-apk.sh neu laufen lassen."
HASH=$(sha256 "$OUT_DIR/$FILE")
grep -q "^$HASH  $FILE\$" "$OUT_DIR/$FILE.sha256" || fail "$OUT_DIR/$FILE passt nicht zu $FILE.sha256"
grep -q "\"sha256\": \"$HASH\"" "$OUT_DIR/latest.json" || fail "$OUT_DIR/latest.json nennt eine andere SHA-256 als $FILE"

echo "==> Lade $FILE ($HASH) nach $SERVER"
# Das Archiv als eigene Datei: ssh liest es dann als einfache Eingabe, in der Form aus docs/agents/server.md.
# COPYFILE_DISABLE: macOS-tar legt sonst ._-Dateien mit Metadaten dazu (install_apk.py würde sie ablehnen).
ARCHIVE=$(mktemp "${TMPDIR:-/tmp}/quervia-apk.XXXXXX")
trap 'rm -f "$ARCHIVE"' EXIT
COPYFILE_DISABLE=1 tar -C "$OUT_DIR" -cf "$ARCHIVE" "$FILE" "$FILE.sha256" latest.json
ssh "$SERVER" 'python3 /opt/open-maps/backend/install_apk.py' < "$ARCHIVE"

cat <<EOF

Veröffentlicht: https://quervia.de/app zeigt jetzt $VERSION_NAME.
  Prüfen: Seite auf dem Handy öffnen, Version und Größe ansehen, APK herunterladen und installieren.
EOF
