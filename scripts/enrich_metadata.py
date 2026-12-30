"""Deterministic, honest metadata enrichment + batched Flyway V3 migration generator.

Reads:
  - scripts/.cache/catalog_export.json
  - scripts/media-manifest.json (after cleaning visually rejected keys)

Generates:
  - flyck-backend/src/main/resources/db/migration/V3__product_media_and_metadata.sql

Rules:
  - Stores ONLY relative `image_key` (never hardcoded origins or /images/products/).
  - Parses unit_value, unit_label, pack_size_display deterministically from `unit`.
  - Sets concise, non-repetitive category-appropriate `short_highlight` & `storage_info`.
  - NEVER fabricates `ingredients`, `nutrition_info`, `allergens`, or `country_of_origin`:
    leaves them NULL on unverified DEMO_SEED rows so UI omits those rows honestly.
  - Clears misleading department-default allergens stamped on FLY-* rows by CatalogSeeder.
"""

from __future__ import annotations

import json
import re
from collections import Counter
from pathlib import Path
from typing import Any

from common import LOCAL_MEDIA_ROOT, MANIFEST_PATH, REPO_ROOT, load_manifest, save_manifest, utc_now_iso

CATALOG_EXPORT_PATH = REPO_ROOT / "scripts/.cache/catalog_export.json"
MIGRATION_OUT = REPO_ROOT / "flyck-backend/src/main/resources/db/migration/V3__product_media_and_metadata.sql"
BATCH_SIZE = 200

# Rejected after manual visual inspection of pilot/cached OFF images
VISUALLY_REJECTED_KEYS = {
    "masala-oil-and-more/tata-iodized-crystal-salt-85afddbe.webp",
    "pantry-staples/tata-salt-iodized-85afddbe.webp",
    "sauces-and-spreads/dabur-himalayan-wild-honey-0db22ff9.webp",
    "sauces-and-spreads/pintola-unsweetened-peanut-butter-4fc34704.webp",
}

CATEGORY_META: dict[str, tuple[str, str | None]] = {
    "vegetables-and-fruits": ("Fresh daily harvest", "Store cool or refrigerate"),
    "fruits-veggies": ("Fresh daily harvest", "Store cool or refrigerate"),
    "dairy-bread-and-eggs": ("Cold-chain stocked", "Keep refrigerated at 2–4°C"),
    "dairy-bread": ("Cold-chain stocked", "Keep refrigerated at 2–4°C"),
    "atta-rice-and-dal": ("Pantry grain staple", "Store airtight in a cool, dry place"),
    "pantry-staples": ("Everyday kitchen staple", "Store in a cool, dry place"),
    "masala-oil-and-more": ("Kitchen cooking essential", "Keep sealed away from heat & light"),
    "munchies-and-chips": ("Ready-to-snack pack", "Reseal tightly after opening"),
    "snacks-munchies": ("Ready-to-snack pack", "Reseal tightly after opening"),
    "cold-drinks-and-juices": ("Serve chilled", "Refrigerate after opening"),
    "cold-drinks": ("Serve chilled", "Refrigerate after opening"),
    "tea-coffee-and-health-drinks": ("Daily beverage essential", "Keep sealed away from moisture"),
    "instant-and-frozen-food": ("Quick-prep convenience", "Keep frozen or chilled as packed"),
    "bakery-and-biscuits": ("Freshly packed bake", "Store airtight at room temperature"),
    "sweet-tooth-and-chocolates": ("Ambient sweet treat", "Keep cool and dry away from sunlight"),
    "sauces-and-spreads": ("Pantry condiment", "Refrigerate after opening"),
    "chicken-meat-and-fish": ("Chilled cold-chain pack", "Keep refrigerated at 0–4°C"),
    "organic-and-healthy-living": ("Everyday wellness pantry", "Store airtight in a cool, dry place"),
    "breakfast-fitness": ("Breakfast & fitness staple", "Store in a cool, dry place"),
    "personal-care-and-grooming": ("Personal care essential", "Store below 30°C away from sunlight"),
    "cleaning-essentials": ("Household cleaning care", "Keep sealed out of reach of children"),
    "home-and-office": ("Everyday home utility", "Store in a dry place"),
    "baby-care": ("Gentle baby essential", "Store in a clean, dry place"),
    "pharma-and-wellness": ("Wellness & OTC care", "Store cool & dry; check pack label"),
    "pet-care": ("Daily pet care", "Keep sealed in a cool, dry place"),
    "pooja-festive-and-essentials": ("Festive & pooja utility", "Keep dry away from moisture"),
}


def parse_unit(unit: str) -> tuple[float | None, str | None, str]:
    raw = (unit or "").strip()
    if not raw:
        return None, None, ""
    m = re.match(r"^(\d+(?:\.\d+)?)\s*(kg|g|l|ml|pcs|pc|pack)$", raw, flags=re.I)
    if m:
        val = float(m.group(1))
        lbl = m.group(2).lower()
        if lbl == "l":
            lbl = "L"
        elif lbl == "pcs":
            lbl = "pc"
        return val, lbl, raw
    m2 = re.match(r"^pack\s+of\s+(\d+)$", raw, flags=re.I)
    if m2:
        return float(m2.group(1)), "pack", f"Pack of {m2.group(1)}"
    return None, None, raw


def infer_unambiguous_diet(row: dict[str, Any]) -> str | None:
    name_low = (row.get("name") or "").lower()
    cat = row.get("categorySlug") or ""
    if cat in {"personal-care-and-grooming", "cleaning-essentials", "home-and-office", "pooja-festive-and-essentials", "baby-care"}:
        return None
    if any(k in name_low for k in ("chicken", "mutton", "rohu", "prawns", "salmon", "keema", "kebab", "wings", "tuna", "fish")):
        return "NON_VEG"
    if "egg" in name_low and "eggless" not in name_low:
        return "EGG"
    if cat in {"vegetables-and-fruits", "fruits-veggies", "atta-rice-and-dal"}:
        return "VEG"
    if cat in {"dairy-bread-and-eggs", "dairy-bread", "bakery-and-biscuits", "sweet-tooth-and-chocolates", "munchies-and-chips", "cold-drinks-and-juices", "sauces-and-spreads"}:
        return "VEG"
    return row.get("dietaryType") or None


def sql_lit(v: Any) -> str:
    if v is None or v == "":
        return "NULL"
    if isinstance(v, (int, float)):
        return str(v)
    s = str(v).replace("'", "''")
    return f"'{s}'"


def main() -> None:
    catalog = json.loads(CATALOG_EXPORT_PATH.read_text(encoding="utf-8"))
    manifest = load_manifest(MANIFEST_PATH)

    # Prune visually rejected images from manifest cleanly
    pruned = 0
    for sku, entry in manifest["entries"].items():
        if entry.get("assetKey") in VISUALLY_REJECTED_KEYS:
            entry["status"] = "fallback_required"
            entry["assetKey"] = None
            entry["source"] = None
            entry["license"] = None
            entry["attribution"] = None
            entry["sha256"] = None
            entry["width"] = None
            entry["height"] = None
            entry["bytes"] = None
            entry["updatedAt"] = utc_now_iso()
            entry["reason"] = "rejected_manual_visual_audit"
            pruned += 1
    save_manifest(manifest, MANIFEST_PATH)

    entries = manifest["entries"]
    skus = sorted(catalog["skus"], key=lambda r: r["sku"])

    stats = Counter()
    enriched_rows: list[dict[str, Any]] = []
    for r in skus:
        sku = r["sku"]
        me = entries.get(sku, {})
        asset_key = me.get("assetKey") if me.get("status") in ("verified_photo", "shared_variant") else None
        if asset_key and not (LOCAL_MEDIA_ROOT / asset_key).exists():
            asset_key = None

        u_val, u_lbl, pack_disp = parse_unit(r.get("unit", ""))
        cat_slug = r.get("categorySlug", "")
        short_hl, storage_info = CATEGORY_META.get(cat_slug, ("Everyday essential", "Store in a cool, dry place"))
        diet = infer_unambiguous_diet(r)

        if asset_key:
            stats["with_image_key"] += 1
        else:
            stats["fallback_required"] += 1
        if u_val is not None:
            stats["parsed_unit"] += 1
        if diet:
            stats["dietary_known"] += 1
        stats["short_highlight"] += 1
        stats["storage_info"] += 1

        enriched_rows.append({
            "sku": sku,
            "image_key": asset_key,
            "image_source": me.get("source") if asset_key else None,
            "image_license": me.get("license") if asset_key else None,
            "image_attribution": (me.get("attribution") or "")[:500] if asset_key else None,
            "unit_value": u_val,
            "unit_label": u_lbl,
            "pack_size_display": pack_disp,
            "short_highlight": short_hl,
            "storage_info": storage_info,
            "dietary_type": diet or "NA",
            "is_synthetic_fly": sku.startswith("FLY-"),
        })

    print("=== Phase 3 Dry-Run Coverage Summary ===")
    print(f"Pruned visually rejected manifest entries: {pruned}")
    print(f"Total SKUs: {len(enriched_rows)}")
    for k in ("with_image_key", "fallback_required", "parsed_unit", "dietary_known", "short_highlight", "storage_info"):
        pct = (stats[k] / max(1, len(enriched_rows))) * 100
        print(f"  {k:20s}: {stats[k]:4d} ({pct:5.1f}%)")
    print("  ingredients         :    0 (  0.0%) [kept NULL — unverified DEMO_SEED]")
    print("  nutrition_info      :    0 (  0.0%) [kept NULL — unverified DEMO_SEED]")
    print("  country_of_origin   :    0 (  0.0%) [kept NULL — unverified DEMO_SEED]")
    print("  allergens (FLY-*)   : cleared to empty (removes misleading dept-default allergens)")

    # Emit idempotent batched Flyway V3 migration
    lines = [
        "-- Flyck V3: Storage-agnostic relative media keys + honest structured metadata columns",
        "-- Auto-generated from scripts/media-manifest.json and deterministic unit/category enrichment.",
        "-- Unverified packaged-label fields (ingredients, nutrition_info, country_of_origin) remain NULL.",
        "",
        "ALTER TABLE products ADD COLUMN IF NOT EXISTS image_key VARCHAR(255);",
        "ALTER TABLE products ADD COLUMN IF NOT EXISTS image_source VARCHAR(64);",
        "ALTER TABLE products ADD COLUMN IF NOT EXISTS image_license VARCHAR(128);",
        "ALTER TABLE products ADD COLUMN IF NOT EXISTS image_attribution VARCHAR(512);",
        "ALTER TABLE products ADD COLUMN IF NOT EXISTS short_highlight VARCHAR(140);",
        "ALTER TABLE products ADD COLUMN IF NOT EXISTS unit_value NUMERIC(10,3);",
        "ALTER TABLE products ADD COLUMN IF NOT EXISTS unit_label VARCHAR(16);",
        "ALTER TABLE products ADD COLUMN IF NOT EXISTS pack_size_display VARCHAR(48);",
        "ALTER TABLE products ADD COLUMN IF NOT EXISTS ingredients TEXT;",
        "ALTER TABLE products ADD COLUMN IF NOT EXISTS nutrition_info JSONB;",
        "ALTER TABLE products ADD COLUMN IF NOT EXISTS shelf_life VARCHAR(64);",
        "ALTER TABLE products ADD COLUMN IF NOT EXISTS storage_info VARCHAR(128);",
        "ALTER TABLE products ADD COLUMN IF NOT EXISTS country_of_origin VARCHAR(64);",
        "",
        "CREATE INDEX IF NOT EXISTS idx_products_image_key ON products (image_key) WHERE image_key IS NOT NULL;",
        "",
        "-- Mark provenance honestly for unlabelled demo seed rows",
        "UPDATE products SET data_source = 'DEMO_SEED' WHERE data_source IS NULL;",
        "",
        "-- Clear misleading department-default allergens on synthetic FLY-* rows",
        "UPDATE products SET allergens = '' WHERE sku LIKE 'FLY-%' AND COALESCE(data_source, 'DEMO_SEED') = 'DEMO_SEED';",
        "",
    ]

    for i in range(0, len(enriched_rows), BATCH_SIZE):
        chunk = enriched_rows[i : i + BATCH_SIZE]
        lines.append(f"-- Metadata batch {(i // BATCH_SIZE) + 1} ({len(chunk)} SKUs)")
        lines.append("UPDATE products AS p SET")
        lines.append("    image_key = v.image_key,")
        lines.append("    image_source = v.image_source,")
        lines.append("    image_license = v.image_license,")
        lines.append("    image_attribution = v.image_attribution,")
        lines.append("    unit_value = v.unit_value::numeric(10,3),")
        lines.append("    unit_label = v.unit_label,")
        lines.append("    pack_size_display = v.pack_size_display,")
        lines.append("    short_highlight = v.short_highlight,")
        lines.append("    storage_info = v.storage_info,")
        lines.append("    dietary_type = v.dietary_type")
        lines.append("FROM (VALUES")
        vals = []
        for er in chunk:
            vals.append(
                "    ("
                + ", ".join([
                    sql_lit(er["sku"]),
                    sql_lit(er["image_key"]),
                    sql_lit(er["image_source"]),
                    sql_lit(er["image_license"]),
                    sql_lit(er["image_attribution"]),
                    sql_lit(er["unit_value"]),
                    sql_lit(er["unit_label"]),
                    sql_lit(er["pack_size_display"]),
                    sql_lit(er["short_highlight"]),
                    sql_lit(er["storage_info"]),
                    sql_lit(er["dietary_type"]),
                ])
                + ")"
            )
        lines.append(",\n".join(vals))
        lines.append(") AS v(sku, image_key, image_source, image_license, image_attribution, unit_value, unit_label, pack_size_display, short_highlight, storage_info, dietary_type)")
        lines.append("WHERE p.sku = v.sku;")
        lines.append("")

    # Replace legacy broken '/products/categories/default.webp' reference cleanly
    lines.append("-- Clear broken legacy /products/categories/default.webp paths")
    lines.append("UPDATE products SET image_url = NULL WHERE image_url = '/products/categories/default.webp';")
    lines.append("")

    MIGRATION_OUT.parent.mkdir(parents=True, exist_ok=True)
    MIGRATION_OUT.write_text("\n".join(lines) + "\n", encoding="utf-8")
    print(f"Wrote idempotent Flyway migration -> {MIGRATION_OUT}")


if __name__ == "__main__":
    main()
