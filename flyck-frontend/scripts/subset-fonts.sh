#!/usr/bin/env bash
# Regenerates public/fonts/*.woff2 from the inter-ui devDependency.
# Requires fonttools + brotli (pip install fonttools brotli).
# Keeps Latin, Latin-1, general punctuation, arrows, and the rupee sign, plus the
# `zero` (slashed zero) and `tnum` (tabular numerals) OpenType features.
set -euo pipefail
cd "$(dirname "$0")/.."

SRC=node_modules/inter-ui
OUT=public/fonts
UNICODES="U+0020-007E,U+00A0-00FF,U+0131,U+0152-0153,U+02C6,U+02DA,U+02DC,U+2010-2015,U+2018-201E,U+2020-2022,U+2026,U+2030,U+2039-203A,U+20AC,U+20B9,U+2122,U+2190-2193,U+2212,U+2215"
FEATURES="kern,liga,calt,ccmp,locl,mark,mkmk,case,tnum,zero"

mkdir -p "$OUT"
subset() {
  pyftsubset "$1" --output-file="$2" --flavor=woff2 \
    --unicodes="$UNICODES" --layout-features="$FEATURES" \
    --no-hinting --desubroutinize --name-IDs='*'
}

subset "$SRC/variable/InterVariable.woff2"        "$OUT/inter-variable-latin.woff2"
subset "$SRC/display/InterDisplay-SemiBold.woff2" "$OUT/inter-display-600-latin.woff2"
subset "$SRC/display/InterDisplay-Bold.woff2"     "$OUT/inter-display-700-latin.woff2"
cp "$SRC/LICENSE.txt" "$OUT/INTER-LICENSE.txt"
ls -la "$OUT"
