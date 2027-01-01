#!/usr/bin/env python3
"""Checks the fonts that ship in the production build (dist/fonts).

Every .woff2 must contain the rupee sign (U+20B9) and the `zero` (slashed zero) and
`tnum` (tabular numerals) GSUB features. Run after `npm run build`:

    python3 scripts/check-fonts.py            # needs: pip install fonttools brotli
"""
import sys
from pathlib import Path

from fontTools.ttLib import TTFont

REQUIRED_FEATURES = {"zero", "tnum"}
RUPEE = 0x20B9

fonts = sorted(Path("dist/fonts").glob("*.woff2"))
if not fonts:
    sys.exit("No dist/fonts/*.woff2 found. Run `npm run build` first.")

failed = False
for path in fonts:
    font = TTFont(path)
    has_rupee = RUPEE in font.getBestCmap()
    features = {r.FeatureTag for r in font["GSUB"].table.FeatureList.FeatureRecord}
    missing = REQUIRED_FEATURES - features
    ok = has_rupee and not missing
    failed |= not ok
    print(f"{'ok  ' if ok else 'FAIL'} {path.name}: rupee={has_rupee} missing_features={sorted(missing) or 'none'}")

sys.exit(1 if failed else 0)
