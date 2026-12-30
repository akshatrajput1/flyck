"""Generate an idempotent, batched Flyway migration from scripts/media-manifest.json.

Stores ONLY storage-agnostic relative `image_key` (never hardcoded localhost/CDN origins)
plus provenance columns (`image_source`, `image_license`, `image_attribution`).
"""

from __future__ import annotations

import argparse
from pathlib import Path

from common import MANIFEST_PATH, REPO_ROOT, load_manifest

DEFAULT_OUT = REPO_ROOT / "flyck-backend/src/main/resources/db/migration/V3__product_media_keys.sql"
BATCH_SIZE = 200


def sql_literal(value: str | None) -> str:
    if value is None or value == "":
        return "NULL"
    escaped = value.replace("'", "''")
    return f"'{escaped}'"


def generate_sql(manifest_path: Path = MANIFEST_PATH, out_path: Path = DEFAULT_OUT) -> tuple[int, int]:
    manifest = load_manifest(manifest_path)
    entries = sorted(manifest.get("entries", {}).values(), key=lambda e: e["sku"])

    lines: list[str] = [
        "-- Auto-generated idempotent Flyway migration from scripts/media-manifest.json",
        "-- Stores storage-agnostic relative asset keys (never hardcoded origins).",
        "",
        "ALTER TABLE products ADD COLUMN IF NOT EXISTS image_key VARCHAR(255);",
        "ALTER TABLE products ADD COLUMN IF NOT EXISTS image_source VARCHAR(64);",
        "ALTER TABLE products ADD COLUMN IF NOT EXISTS image_license VARCHAR(128);",
        "ALTER TABLE products ADD COLUMN IF NOT EXISTS image_attribution VARCHAR(512);",
        "CREATE INDEX IF NOT EXISTS idx_products_image_key ON products (image_key) WHERE image_key IS NOT NULL;",
        "",
    ]

    with_asset = [e for e in entries if e.get("assetKey") and e.get("status") in ("verified_photo", "shared_variant")]
    without_asset = [e for e in entries if not e.get("assetKey")]

    for i in range(0, len(with_asset), BATCH_SIZE):
        chunk = with_asset[i : i + BATCH_SIZE]
        lines.append(f"-- Batch {(i // BATCH_SIZE) + 1} ({len(chunk)} verified/shared SKUs)")
        lines.append("UPDATE products AS p SET")
        lines.append("    image_key = v.image_key,")
        lines.append("    image_source = v.image_source,")
        lines.append("    image_license = v.image_license,")
        lines.append("    image_attribution = v.image_attribution")
        lines.append("FROM (VALUES")
        val_rows = []
        for e in chunk:
            val_rows.append(
                "    ("
                + ", ".join([
                    sql_literal(e["sku"]),
                    sql_literal(e["assetKey"]),
                    sql_literal(e.get("source")),
                    sql_literal(e.get("license")),
                    sql_literal((e.get("attribution") or "")[:500]),
                ])
                + ")"
            )
        lines.append(",\n".join(val_rows))
        lines.append(") AS v(sku, image_key, image_source, image_license, image_attribution)")
        lines.append("WHERE p.sku = v.sku;")
        lines.append("")

    if without_asset:
        for i in range(0, len(without_asset), BATCH_SIZE):
            chunk = without_asset[i : i + BATCH_SIZE]
            skus_sql = ", ".join(sql_literal(e["sku"]) for e in chunk)
            lines.append(f"-- Fallback batch {(i // BATCH_SIZE) + 1} ({len(chunk)} SKUs)")
            lines.append(
                f"UPDATE products SET image_key = NULL, image_source = NULL, image_license = NULL, image_attribution = NULL "
                f"WHERE sku IN ({skus_sql}) AND image_key IS NOT NULL;"
            )
        lines.append("")

    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_text("\n".join(lines) + "\n", encoding="utf-8")
    return len(with_asset), len(without_asset)


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--manifest", type=Path, default=MANIFEST_PATH)
    parser.add_argument("--out", type=Path, default=DEFAULT_OUT)
    args = parser.parse_args()
    ok, fb = generate_sql(args.manifest, args.out)
    print(f"Generated {args.out}: {ok} SKUs with verified/shared image_key, {fb} fallback_required SKUs.")


if __name__ == "__main__":
    main()
