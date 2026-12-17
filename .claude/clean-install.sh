#!/usr/bin/env bash
# Gradle replaces existing APKs in place, keeping manual grants and saved destinations.
# Called by verify.sh inside emulator-lock.sh for each instrumented run.
set -euo pipefail

adb=$1
shift
case "${ANDROID_SERIAL:-}" in
  emulator-*) ;;
  *) echo "clean-install: expected a locked emulator" >&2; exit 2 ;;
esac

packages=$("$adb" -s "$ANDROID_SERIAL" shell pm list packages de.quervia.app.dev)
for package in de.quervia.app.dev.test de.quervia.app.dev; do
  if grep -Fxq "package:$package" <<<"$packages"; then
    "$adb" -s "$ANDROID_SERIAL" uninstall "$package"
  fi
done
exec "$@"
