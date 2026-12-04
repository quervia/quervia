#!/usr/bin/env bash
# Makes the website's Barlow files (src/fonts/*.woff2) from the app's (app/src/main/res/font), Latin only.
# Needs fontTools with brotli: python3 -m venv <dir> && <dir>/bin/pip install fonttools brotli; then PYFTSUBSET=<dir>/bin/pyftsubset.
set -euo pipefail
cd "$(dirname "$0")"
SUBSET=${PYFTSUBSET:-pyftsubset}
for name in barlow_regular barlow_medium barlow_semibold barlow_bold barlow_semicondensed_bold; do
  "$SUBSET" "../app/src/main/res/font/$name.ttf" \
    --unicodes="U+0020-007E,U+00A0-00FF,U+0100-017F,U+2010-2027,U+2030-203A,U+20AC,U+2122,U+2190-2193,U+2212" \
    --layout-features='*' --flavor=woff2 --output-file="src/fonts/${name//_/-}.woff2"
done
cp ../app/src/main/assets/fonts/Barlow-OFL.txt public/fonts/Barlow-OFL.txt
