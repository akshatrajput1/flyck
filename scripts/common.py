"""Shared utilities for Flyck's resumable, content-hashed product media pipeline."""

from __future__ import annotations

import hashlib
import io
import json
import os
import re
import tempfile
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

from PIL import Image, ImageOps

REPO_ROOT = Path(__file__).resolve().parent.parent
SCRIPTS_DIR = REPO_ROOT / "scripts"
CACHE_DIR = SCRIPTS_DIR / ".cache"
RAW_CACHE_DIR = CACHE_DIR / "raw_images"
OFF_CACHE_DIR = CACHE_DIR / "off_brand_cache"
WIKI_CACHE_DIR = CACHE_DIR / "wiki_cache"
MANIFEST_PATH = SCRIPTS_DIR / "media-manifest.json"
LOCAL_MEDIA_ROOT = REPO_ROOT / "flyck-frontend" / "public" / "images" / "products"

USER_AGENT = "FlyckQuickCommerceCatalog/1.0 (https://flyck.local; media-pipeline@flyck.local)"

MAX_THUMB_SIZE = (400, 400)
MIN_SOURCE_DIM = 160
MAX_FILE_BYTES_WARN = 80 * 1024
MAX_TOTAL_BYTES_WARN = 60 * 1024 * 1024
WEBP_QUALITY = 78

# Keywords indicating synthetic/bad image matches to reject immediately
WATERMARK_OR_BAD_TOKENS = {
    "watermark",
    "shutterstock",
    "getty",
    "istock",
    "alamy",
    "dreamstime",
    "123rf",
    "depositphotos",
    "stockphoto",
    "logo",
    "icon",
    "diagram",
    "chart",
    "map",
    "coat of arms",
    "flag of",
    "stamp",
    "screenshot",
    "barcode",
    "nutrition facts",
    "ingredients label",
    "receipt",
    "advertisement",
    "banner",
    "poster",
    "flyer",
    "wiki",
    "svg",
    "vector",
    "drawing",
    "cartoon",
    "clipart",
    "silhouette",
}

ALLOWED_WIKI_LICENSES = (
    "cc0",
    "public domain",
    "cc-by",
    "cc by",
    "cc-by-sa",
    "cc by-sa",
    "pd-",
    "pdm",
    "attribution",
)


def ensure_dirs() -> None:
    for d in (CACHE_DIR, RAW_CACHE_DIR, OFF_CACHE_DIR, WIKI_CACHE_DIR, LOCAL_MEDIA_ROOT):
        d.mkdir(parents=True, exist_ok=True)


def utc_now_iso() -> str:
    return datetime.now(timezone.utc).replace(microsecond=0).isoformat()


def slugify(value: str, max_len: int = 64) -> str:
    s = (value or "").lower()
    s = s.replace("&", " and ").replace("'", "")
    s = re.sub(r"[^a-z0-9]+", "-", s).strip("-")
    s = re.sub(r"-{2,}", "-", s)
    if len(s) > max_len:
        s = s[:max_len].rstrip("-")
    return s or "item"


def normalize_base_name(name: str) -> str:
    cleaned = re.sub(r"\s+Value\s+Pack\s*$", "", (name or "").strip(), flags=re.I)
    cleaned = re.sub(r"\s+", " ", cleaned)
    return cleaned.strip()


def tokenize(text: str) -> set[str]:
    stop = {
        "the", "and", "of", "for", "in", "with", "pack", "value", "box", "tin",
        "bottle", "jar", "pouch", "sachet", "fresh", "pure", "classic", "new",
        "india", "indian", "indias", "flyck", "g", "kg", "ml", "l", "pc", "pcs",
    }
    raw = re.findall(r"[a-z0-9]+", (text or "").lower().replace("'", ""))
    return {t for t in raw if len(t) >= 2 and t not in stop}


def detect_magic_format(data: bytes) -> str | None:
    if len(data) < 12:
        return None
    if data.startswith(b"\xff\xd8\xff"):
        return "jpeg"
    if data.startswith(b"\x89PNG\r\n\x1a\n"):
        return "png"
    if data[:4] == b"RIFF" and data[8:12] == b"WEBP":
        return "webp"
    if data.startswith(b"GIF87a") or data.startswith(b"GIF89a"):
        return "gif"
    return None


def validate_and_convert_to_webp(
    raw_bytes: bytes,
    category_slug: str,
    product_slug: str,
    output_root: Path = LOCAL_MEDIA_ROOT,
    quality: int = WEBP_QUALITY,
) -> dict[str, Any]:
    """Validate magic bytes, dimensions, aspect ratio; strip EXIF/GPS; save content-hashed WebP."""
    fmt = detect_magic_format(raw_bytes)
    if fmt not in ("jpeg", "png", "webp"):
        raise ValueError(f"Unsupported or invalid image magic bytes: {fmt}")

    with Image.open(io.BytesIO(raw_bytes)) as img:
        img = ImageOps.exif_transpose(img)
        src_w, src_h = img.size
        if min(src_w, src_h) < MIN_SOURCE_DIM:
            raise ValueError(f"Source resolution too small: {src_w}x{src_h}")
        aspect = max(src_w / src_h, src_h / src_w)
        if aspect > 2.4:
            raise ValueError(f"Extreme aspect ratio rejected: {aspect:.2f} ({src_w}x{src_h})")

        # Convert to RGBA/RGB cleanly and strip all EXIF/ICC/metadata
        if img.mode in ("RGBA", "LA") or (img.mode == "P" and "transparency" in img.info):
            rgba = img.convert("RGBA")
            # Composite onto clean neutral white canvas only if image has strong transparency?
            # Keep alpha channel in WebP so packshots blend smoothly in both dark & light studio plates!
            cleaned = Image.new("RGBA", rgba.size)
            cleaned.paste(rgba)
        else:
            rgb = img.convert("RGB")
            cleaned = Image.new("RGB", rgb.size)
            cleaned.paste(rgb)

        cleaned.thumbnail(MAX_THUMB_SIZE, Image.Resampling.LANCZOS)
        out_w, out_h = cleaned.size

        # Reject flat/solid-color blank images
        extrema = cleaned.convert("RGB").getextrema()
        if all((hi - lo) < 12 for lo, hi in extrema):
            raise ValueError("Blank or nearly solid-color image rejected")

        buf = io.BytesIO()
        cleaned.save(
            buf,
            format="WEBP",
            quality=quality,
            method=6,
            exact=False,
        )
        webp_bytes = buf.getvalue()

        # Re-encode lower quality once if over 80 KB budget
        if len(webp_bytes) > MAX_FILE_BYTES_WARN:
            buf = io.BytesIO()
            cleaned.save(buf, format="WEBP", quality=64, method=6)
            webp_bytes = buf.getvalue()

    if detect_magic_format(webp_bytes) != "webp":
        raise ValueError("Encoded output failed WebP magic-byte verification")

    sha256_hex = hashlib.sha256(webp_bytes).hexdigest()
    sha8 = sha256_hex[:8]
    cat_slug = slugify(category_slug, max_len=40)
    prod_slug = slugify(product_slug, max_len=56)
    asset_key = f"{cat_slug}/{prod_slug}-{sha8}.webp"

    target_path = output_root / cat_slug / f"{prod_slug}-{sha8}.webp"
    target_path.parent.mkdir(parents=True, exist_ok=True)
    if not target_path.exists():
        # Atomic write in target dir
        fd, tmp_name = tempfile.mkstemp(dir=target_path.parent, suffix=".tmp")
        try:
            with os.fdopen(fd, "wb") as f:
                f.write(webp_bytes)
            os.replace(tmp_name, target_path)
        finally:
            if os.path.exists(tmp_name):
                os.unlink(tmp_name)

    return {
        "assetKey": asset_key,
        "sha256": sha256_hex,
        "width": out_w,
        "height": out_h,
        "srcWidth": src_w,
        "srcHeight": src_h,
        "bytes": len(webp_bytes),
        "path": str(target_path),
    }


def load_manifest(path: Path = MANIFEST_PATH) -> dict[str, Any]:
    if path.exists():
        with open(path, "r", encoding="utf-8") as f:
            return json.load(f)
    return {
        "schemaVersion": 1,
        "storageMode": "local",
        "mediaBasePath": "/images/products",
        "updatedAt": utc_now_iso(),
        "stats": {},
        "entries": {},
    }


def save_manifest(manifest: dict[str, Any], path: Path = MANIFEST_PATH) -> None:
    manifest["updatedAt"] = utc_now_iso()
    entries = manifest.get("entries", {})
    status_counts: dict[str, int] = {}
    license_counts: dict[str, int] = {}
    source_counts: dict[str, int] = {}
    for e in entries.values():
        st = e.get("status", "unknown")
        status_counts[st] = status_counts.get(st, 0) + 1
        if st in ("verified_photo", "shared_variant"):
            lic = e.get("license") or "unknown"
            license_counts[lic] = license_counts.get(lic, 0) + 1
            src = e.get("source") or "unknown"
            source_counts[src] = source_counts.get(src, 0) + 1
    manifest["stats"] = {
        "totalEntries": len(entries),
        "byStatus": status_counts,
        "bySource": source_counts,
        "byLicense": license_counts,
    }
    path.parent.mkdir(parents=True, exist_ok=True)
    fd, tmp_name = tempfile.mkstemp(dir=path.parent, suffix=".manifest.tmp")
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as f:
            json.dump(manifest, f, indent=2, ensure_ascii=False)
        os.replace(tmp_name, path)
    finally:
        if os.path.exists(tmp_name):
            os.unlink(tmp_name)


def is_text_clean_for_product(text: str) -> bool:
    low = (text or "").lower()
    for bad in WATERMARK_OR_BAD_TOKENS:
        if bad in low:
            return False
    return True


def is_allowed_wiki_license(license_str: str) -> bool:
    low = (license_str or "").lower()
    if not low:
        return False
    if "noncommercial" in low or "nc" in low.split("-") or "nd" in low.split("-"):
        return False
    return any(tok in low for tok in ALLOWED_WIKI_LICENSES)
