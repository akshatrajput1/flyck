"""Export Flyck product catalog to scripts/.cache/catalog_export.json.

Supports:
  - --source auto (default): try live Postgres via docker exec psql, fall back to Java seeders
  - --source db: query Postgres via docker exec flyck-postgres psql
  - --source seeders: parse CatalogSeeder.java + DataSeeder.java (+ 2 legacy DB SKUs)
"""

from __future__ import annotations

import argparse
import csv
import io
import json
import re
import subprocess
from collections import defaultdict
from pathlib import Path
from typing import Any

from common import CACHE_DIR, REPO_ROOT, ensure_dirs, normalize_base_name, slugify

CATALOG_EXPORT_PATH = CACHE_DIR / "catalog_export.json"


def _export_from_db() -> list[dict[str, Any]]:
    sql = (
        "COPY ("
        "SELECT sku, COALESCE(slug,''), name, COALESCE(brand,''), category, "
        "COALESCE(category_slug,''), COALESCE(sub_category,''), COALESCE(sub_category_slug,''), "
        "COALESCE(variant_group_id,''), unit, mrp::text, selling_price::text, "
        "COALESCE(dietary_type,''), COALESCE(data_source,''), COALESCE(gtin_barcode,''), "
        "COALESCE(image_url,'') "
        "FROM products ORDER BY id"
        ") TO STDOUT WITH CSV HEADER"
    )
    proc = subprocess.run(
        [
            "docker", "exec", "flyck-postgres",
            "psql", "-U", "flyck_user", "-d", "flyck_db", "-c", sql,
        ],
        capture_output=True,
        text=True,
        encoding="utf-8",
        timeout=30,
    )
    if proc.returncode != 0:
        raise RuntimeError(f"DB export failed: {proc.stderr.strip()}")
    reader = csv.DictReader(io.StringIO(proc.stdout))
    rows: list[dict[str, Any]] = []
    for r in reader:
        vals = list(r.values())
        rows.append({
            "sku": vals[0],
            "slug": vals[1],
            "name": vals[2],
            "brand": vals[3],
            "category": vals[4],
            "categorySlug": vals[5] or slugify(vals[4]),
            "subCategory": vals[6] or vals[4],
            "subCategorySlug": vals[7] or slugify(vals[6] or vals[4]),
            "variantGroupId": vals[8] or None,
            "unit": vals[9],
            "mrp": float(vals[10]) if vals[10] else 0.0,
            "sellingPrice": float(vals[11]) if vals[11] else 0.0,
            "dietaryType": vals[12] or None,
            "dataSource": vals[13] or None,
            "gtinBarcode": vals[14] or None,
            "existingImageUrl": vals[15] or "",
        })
    return rows


def _parse_java_string_array(text: str) -> list[str]:
    return re.findall(r'"((?:[^"\\]|\\.)*)"', text)


def _export_from_seeders() -> list[dict[str, Any]]:
    rows: list[dict[str, Any]] = []

    # 1) Parse DataSeeder.java 14 SKUs + 2 extra legacy DB SKUs observed in Phase 1 audit
    legacy_extra = [
        {
            "sku": "BREAD-BRWN-400G",
            "slug": "harvest-gold-brown-bread-bread-brwn-400g",
            "name": "Harvest Gold Brown Bread",
            "brand": "Harvest Gold",
            "category": "Dairy & Bread",
            "categorySlug": "dairy-bread",
            "subCategory": "Dairy & Bread",
            "subCategorySlug": "dairy-bread",
            "variantGroupId": None,
            "unit": "400 g",
            "mrp": 50.0,
            "sellingPrice": 45.0,
            "dietaryType": "VEG",
            "dataSource": "DEMO_SEED",
            "gtinBarcode": None,
            "existingImageUrl": "/products/categories/default.webp",
        },
        {
            "sku": "MILK-AMUL-1L",
            "slug": "amul-taaza-toned-milk-milk-amul-1l",
            "name": "Amul Taaza Toned Milk",
            "brand": "Amul",
            "category": "Dairy & Bread",
            "categorySlug": "dairy-bread",
            "subCategory": "Dairy & Bread",
            "subCategorySlug": "dairy-bread",
            "variantGroupId": None,
            "unit": "1 L",
            "mrp": 56.0,
            "sellingPrice": 54.0,
            "dietaryType": "VEG",
            "dataSource": "DEMO_SEED",
            "gtinBarcode": None,
            "existingImageUrl": "/products/categories/default.webp",
        },
    ]
    rows.extend(legacy_extra)

    data_seeder = REPO_ROOT / "flyck-backend/src/main/java/com/flyck/common/config/DataSeeder.java"
    ds_text = data_seeder.read_text(encoding="utf-8")
    seed_pat = re.compile(
        r'new SeedSku\("([^"]+)",\s*"([^"]+)",\s*"([^"]+)",\s*"([^"]+)",\s*"([^"]+)",\s*"([^"]+)",\s*"([^"]+)"'
    )
    for m in seed_pat.finditer(ds_text):
        sku, name, brand, category, unit, mrp_s, price_s = m.groups()
        rows.append({
            "sku": sku,
            "slug": slugify(f"{name}-{sku}", max_len=80),
            "name": name,
            "brand": brand,
            "category": category,
            "categorySlug": slugify(category),
            "subCategory": category,
            "subCategorySlug": slugify(category),
            "variantGroupId": None,
            "unit": unit,
            "mrp": float(mrp_s),
            "sellingPrice": float(price_s),
            "dietaryType": None,
            "dataSource": "DEMO_SEED",
            "gtinBarcode": None,
            "existingImageUrl": "/products/categories/default.webp",
        })

    # 2) Parse CatalogSeeder.java 1,500 canonical SKUs
    cat_seeder = REPO_ROOT / "flyck-backend/src/main/java/com/flyck/common/config/CatalogSeeder.java"
    cs_text = cat_seeder.read_text(encoding="utf-8")
    dept_pat = re.compile(
        r'new DeptSpec\("([^"]+)",\s*"([^"]+)",\s*'
        r'new String\[\]\{([^}]+)\},\s*'
        r'new String\[\]\{([^}]+)\},\s*'
        r'new String\[\]\{([^}]+)\},\s*'
        r'DietaryType\.(\w+),\s*'
        r'([\d.]+),\s*([\d.]+),\s*([\d.]+),\s*([\d.]+),\s*([\d.]+),\s*(\d+),\s*"([^"]*)",\s*"([^"]+)"\)',
        re.S,
    )
    families = {
        "LIQUID": ["250 ml", "500 ml", "1 L"],
        "PACK": ["Pack of 1", "Pack of 2", "Pack of 4"],
        "GRAIN": ["500 g", "1 kg", "5 kg"],
        "WEIGHT": ["200 g", "500 g", "1 kg"],
    }
    price_factors = {
        "LIQUID": [0.55, 1.0, 1.85],
        "PACK": [1.0, 1.88, 3.55],
        "GRAIN": [0.55, 1.0, 4.6],
        "WEIGHT": [0.58, 1.0, 1.85],
    }

    global_idx = 0
    for d, m in enumerate(dept_pat.finditer(cs_text)):
        (
            dept_name, dept_slug, subs_raw, brands_raw, items_raw,
            default_diet, base_price_s, _gst_s, _p, _c, _f, _cal, _alg, pack_family,
        ) = m.groups()
        subs = _parse_java_string_array(subs_raw)
        brands = _parse_java_string_array(brands_raw)
        items = _parse_java_string_array(items_raw)
        units = families.get(pack_family, families["WEIGHT"])
        pf = price_factors.get(pack_family, price_factors["WEIGHT"])
        base_price = float(base_price_s)

        for s, sub_cat in enumerate(subs):
            sub_slug = slugify(sub_cat)
            for b in range(5):
                base_item = items[(s * 5 + b) % len(items)]
                brand = brands[(d + s + b) % len(brands)]
                vg_id = f"VG-{d+1:02d}-{s+1:02d}-{b+1:02d}"
                base_mrp = max(18.0, round(base_price * (0.85 + ((s + b) % 5) * 0.16)))
                for v, unit in enumerate(units):
                    global_idx += 1
                    sku = f"FLY-{d+1:02d}-{s+1:02d}-{b+1:02d}-{v+1}"
                    full_name = f"{brand} {base_item}" + (" Value Pack" if v == 2 else "")
                    mrp_val = max(12.0, round(base_mrp * pf[v]))
                    has_disc = (global_idx % 3 != 0)
                    disc_pct = (6 + (global_idx % 19)) if has_disc else 0
                    sell_val = max(10.0, round(mrp_val * (1.0 - disc_pct / 100.0)))
                    rows.append({
                        "sku": sku,
                        "slug": slugify(f"{full_name}-{unit}-{sku}", max_len=96),
                        "name": full_name,
                        "brand": brand,
                        "category": dept_name,
                        "categorySlug": dept_slug,
                        "subCategory": sub_cat,
                        "subCategorySlug": sub_slug,
                        "variantGroupId": vg_id,
                        "unit": unit,
                        "mrp": mrp_val,
                        "sellingPrice": sell_val,
                        "dietaryType": default_diet,
                        "dataSource": "DEMO_SEED",
                        "gtinBarcode": None,
                        "existingImageUrl": "/products/categories/default.webp",
                    })
    return rows


def build_dedup_groups(skus: list[dict[str, Any]]) -> list[dict[str, Any]]:
    groups: dict[str, list[dict[str, Any]]] = defaultdict(list)
    for row in skus:
        base_name = normalize_base_name(row["name"])
        brand = (row.get("brand") or "").strip().lower()
        key = f"{row['categorySlug']}|{brand}|{base_name.lower()}"
        groups[key].append(row)

    out: list[dict[str, Any]] = []
    for key, members in sorted(groups.items()):
        primary = members[0]
        base_name = normalize_base_name(primary["name"])
        out.append({
            "groupKey": key,
            "brand": primary.get("brand") or "",
            "baseName": base_name,
            "category": primary["category"],
            "categorySlug": primary["categorySlug"],
            "subCategory": primary["subCategory"],
            "variantGroupId": primary.get("variantGroupId"),
            "skus": [m["sku"] for m in members],
            "units": sorted({m["unit"] for m in members}),
            "primarySku": primary["sku"],
        })
    return out


def export_catalog(source: str = "auto") -> dict[str, Any]:
    ensure_dirs()
    used_source = source
    if source in ("auto", "db"):
        try:
            skus = _export_from_db()
            used_source = "postgres"
        except Exception as exc:
            if source == "db":
                raise
            print(f"[export_catalog] Postgres unavailable ({exc}); falling back to seeders.")
            skus = _export_from_seeders()
            used_source = "seeders"
    else:
        skus = _export_from_seeders()
        used_source = "seeders"

    groups = build_dedup_groups(skus)
    payload = {
        "source": used_source,
        "totalSkus": len(skus),
        "totalGroups": len(groups),
        "skus": skus,
        "groups": groups,
    }
    CATALOG_EXPORT_PATH.write_text(json.dumps(payload, indent=2, ensure_ascii=False), encoding="utf-8")
    return payload


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--source", choices=["auto", "db", "seeders"], default="auto")
    args = parser.parse_args()
    data = export_catalog(args.source)
    print(f"Exported {data['totalSkus']} SKUs into {data['totalGroups']} deduplicated groups (source={data['source']})")
    print(f"Saved -> {CATALOG_EXPORT_PATH}")


if __name__ == "__main__":
    main()
