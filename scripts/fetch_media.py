"""Resumable, idempotent, pilot-first product media pipeline for Flyck.

Sources prioritized cleanly (zero scraping of proprietary storefronts):
  1. Existing verified entries in scripts/media-manifest.json (always skipped on rerun)
  2. Optional offline Open Food Facts bulk export (--off-csv / --off-jsonl)
  3. Batched, strictly rate-limited Open Food Facts v2 brand index (<= 7.5 search req/min,
     custom User-Agent, Retry-After backoff, cached in scripts/.cache/off_brand_cache/)
     + direct image downloads from public images.openfoodfacts.org CDN/S3
  4. Wikimedia Commons API (CC0 / Public Domain / CC BY / CC BY-SA only) for fresh
     produce, eggs, staples, spices, bakery items, and generic household goods

Unmatched or nonsensical synthetic combos (e.g. "Eggoz Milk", "Britannia Paneer")
are explicitly marked `fallback_required` rather than attaching a wrong photo.
"""

from __future__ import annotations

import argparse
import csv
import gzip
import hashlib
import json
import os
import re
import time
from collections import defaultdict
from pathlib import Path
from typing import Any
from urllib.parse import urlparse

import requests

from common import (
    CACHE_DIR,
    LOCAL_MEDIA_ROOT,
    MANIFEST_PATH,
    MAX_FILE_BYTES_WARN,
    MAX_TOTAL_BYTES_WARN,
    OFF_CACHE_DIR,
    RAW_CACHE_DIR,
    USER_AGENT,
    WIKI_CACHE_DIR,
    ensure_dirs,
    is_allowed_wiki_license,
    is_text_clean_for_product,
    load_manifest,
    save_manifest,
    slugify,
    tokenize,
    utc_now_iso,
    validate_and_convert_to_webp,
)

CATALOG_EXPORT_PATH = CACHE_DIR / "catalog_export.json"

# Rate-limiting guards (OFF search API strictly enforces ~10 search req/min)
OFF_MIN_SEARCH_INTERVAL_SEC = 8.2
_last_off_search_ts = 0.0

WIKI_MIN_INTERVAL_SEC = 0.6
_last_wiki_ts = 0.0

SESSION = requests.Session()
SESSION.headers.update({"User-Agent": USER_AGENT, "Accept": "application/json"})

# Known brand-to-product-category sanity rules to prevent attaching real brand
# photos to synthetic cross-product names produced by CatalogSeeder.
BRAND_DOMAIN_ALLOW: dict[str, set[str]] = {
    "eggoz": {"egg", "eggs", "white"},
    "amul": {"milk", "paneer", "butter", "cheese", "curd", "ghee", "lassi", "chaas", "kulfi", "ice", "cream", "chocolate", "dark", "cocoa", "spread"},
    "mother dairy": {"milk", "paneer", "butter", "cheese", "curd", "ghee", "lassi", "chaas", "ice", "kulfi"},
    "epigamia": {"yogurt", "curd", "milk", "lassi", "protein", "shake", "smoothie"},
    "britannia": {"bread", "loaf", "biscuit", "biscuits", "cookie", "cookies", "rusk", "cake", "muffin", "croissant", "khari", "bourbon", "marie", "cheese", "butter", "good", "day"},
    "harvest gold": {"bread", "loaf", "bun", "buns", "pav"},
    "parle": {"biscuit", "biscuits", "cookie", "cookies", "rusk", "cake", "candy", "muffin", "marie", "khari", "bourbon"},
    "sunfeast": {"biscuit", "biscuits", "cookie", "cookies", "cake", "noodle", "pasta", "dark", "fantasy", "muffin"},
    "unibic": {"cookie", "cookies", "biscuit", "biscuits", "rusk"},
    "theobroma": {"cake", "muffin", "croissant", "brownie", "cookie", "cookies", "bread", "biscotti"},
    "cadbury": {"chocolate", "dairy", "milk", "silk", "cocoa", "brownie", "caramel", "fudge", "candy", "drops"},
    "ferrero": {"chocolate", "hazelnut", "spread", "cocoa", "candy"},
    "hershey's": {"chocolate", "cocoa", "spread", "syrup", "baking", "brownie"},
    "coca-cola": {"cola", "soda", "sparkling", "ginger", "drink", "juice"},
    "red bull": {"energy", "sugar", "drink"},
    "paper boat": {"aamras", "mango", "juice", "lassi", "chaas", "coconut", "guava", "nectar", "drink"},
    "real": {"juice", "nectar", "mango", "guava", "mixed", "fruit", "coconut"},
    "tropicana": {"juice", "nectar", "mango", "guava", "mixed", "fruit"},
    "tata tea": {"tea", "chai", "green", "infusion", "chamomile"},
    "lipton": {"tea", "green", "chai", "infusion", "chamomile"},
    "nescafé": {"coffee", "brew", "roast", "cappuccino", "espresso"},
    "bru": {"coffee", "brew", "roast"},
    "bournvita": {"malt", "chocolate", "whey", "drink"},
    "maggi": {"noodle", "noodles", "pasta", "masala", "soup", "ketchup"},
    "id fresh": {"idli", "dosa", "batter", "wrap", "paneer", "parota"},
    "mtr": {"dal", "upma", "bowl", "ready", "batter", "masala", "gulab", "jamun"},
    "mccain": {"fries", "smiles", "potato", "frozen", "nuggets", "tikki"},
    "kwality wall's": {"ice", "cream", "kulfi", "vanilla", "tub", "cone"},
    "pintola": {"peanut", "almond", "butter", "oats", "protein", "spread"},
    "quaker": {"oats", "muesli", "porridge", "grain"},
    "yoga bar": {"oats", "muesli", "bar", "protein", "whey"},
    "true elements": {"oats", "muesli", "seeds", "chia", "flax", "quinoa", "pumpkin"},
    "so good": {"almond", "soy", "milk", "oat", "plant"},
    "kissan": {"ketchup", "jam", "tomato", "sauce", "squash"},
    "dabur": {"honey", "chutney", "syrup", "cough", "herbal", "oil", "paste", "juice"},
    "veeba": {"sauce", "mayonnaise", "dressing", "ketchup", "dip", "chipotle", "schezwan", "soy"},
    "funfoods": {"mayonnaise", "dressing", "sauce", "dip", "peanut", "spread", "chipotle"},
    "lay's": {"chips", "potato", "masala", "nachos"},
    "kurkure": {"munch", "chips", "puffs", "namkeen"},
    "doritos": {"nachos", "chips", "dip", "salsa", "cheese"},
    "haldiram's": {"bhujia", "namkeen", "mix", "khatta", "meetha", "peanuts", "gulab", "jamun", "soan", "papdi", "kaju", "katli", "makhana"},
    "bikaji": {"bhujia", "namkeen", "mix", "peanuts", "makhana", "papdi", "katli"},
    "tata": {"salt", "dal", "poha", "sooji", "rice", "besan", "tea", "atta", "jaggery"},
    "tata sampann": {"dal", "toor", "moong", "chana", "rajma", "poha", "sooji", "besan", "masala", "turmeric", "spice"},
    "aashirvaad": {"atta", "wheat", "flour", "sooji", "salt", "multigrain", "millet", "ragi"},
    "india gate": {"rice", "basmati", "kolam", "poha", "quinoa"},
    "fortune": {"oil", "sunflower", "mustard", "atta", "rice", "basmati", "soya", "besan", "poha", "sooji"},
    "everest": {"masala", "mirch", "turmeric", "haldi", "garam", "spice", "powder"},
    "mdh": {"masala", "mirch", "turmeric", "haldi", "garam", "spice", "powder"},
    "happilo": {"almonds", "cashews", "nuts", "dry", "seeds", "chia", "pumpkin", "peanuts", "box"},
    "24 mantra": {"atta", "rice", "dal", "toor", "moong", "chana", "ragi", "jaggery", "poha", "sooji", "rajma", "organic"},
    "licious": {"chicken", "mutton", "fish", "rohu", "prawns", "salmon", "egg", "eggs", "keema", "kebab", "wings"},
    "fresho": {"chicken", "mutton", "fish", "rohu", "prawns", "salmon", "egg", "eggs", "keema", "kebab", "wings"},
    "zorabian": {"chicken", "mutton", "fish", "egg", "eggs", "keema", "kebab", "wings"},
    "godrej real good": {"chicken", "mutton", "fish", "egg", "eggs", "keema", "kebab", "wings"},
    "dove": {"wash", "shampoo", "lotion", "soap", "cleanser", "body", "hair", "serum"},
    "nivea": {"lotion", "wash", "deodorant", "cream", "cleanser", "sunscreen", "body", "roll"},
    "minimalist": {"serum", "sunscreen", "cleanser", "niacinamide", "spf", "lotion"},
    "colgate": {"toothpaste", "oral", "toothbrush", "sensitive"},
    "surf excel": {"detergent", "laundry", "matic", "liquid", "conditioner", "wash"},
    "vim": {"dishwash", "gel", "scrub", "bar", "liquid"},
    "dettol": {"antiseptic", "hygiene", "sanitizer", "wash", "soap", "liquid", "disinfectant", "bandages"},
    "lizol": {"floor", "disinfectant", "surface", "cleaner", "citrus", "spray"},
    "origami": {"tissues", "foil", "trash", "bags", "paper"},
    "pampers": {"diapers", "pants", "wipes"},
    "huggies": {"diapers", "pants", "wipes"},
    "nestlé cerelac": {"cereal", "infant", "baby", "food", "puffs"},
    "cetaphil baby": {"baby", "wash", "lotion", "cream", "powder"},
    "sebamed": {"baby", "wash", "lotion", "cream", "powder", "rash"},
    "electral": {"ors", "hydration", "electrolyte"},
    "cipla": {"ors", "cough", "syrup", "pain", "gel", "antacid", "sanitizer", "thermometer", "bandages", "bandage"},
    "fast&up": {"vitamin", "zinc", "effervescent", "electrolyte", "ors", "gummies", "sleep"},
    "pedigree": {"dog", "puppy", "kibble", "treats", "bone", "dental", "chew"},
    "whiskas": {"cat", "tuna", "salmon", "gravy", "fish", "treats"},
    "drools": {"dog", "cat", "puppy", "kibble", "treats", "gravy", "bone", "chew"},
    "royal canin": {"dog", "cat", "puppy", "kibble", "gravy"},
    "duracell": {"batteries", "alkaline", "aa", "power"},
    "philips": {"led", "bulb", "cable", "power", "strip"},
    "cello": {"lunch", "box", "pens", "borosilicate", "cups"},
    "classmate": {"notebook", "pens", "sticky", "notes"},
    "mangaldeep": {"incense", "agarbatti", "dhoop", "camphor", "sandalwood"},
    "cycle pure": {"incense", "agarbatti", "dhoop", "camphor", "sandalwood", "rosewater", "havan"},
    "patanjali": {"camphor", "incense", "dhoop", "havan", "diya", "wicks", "rosewater", "ghee"},
    "phool": {"incense", "agarbatti", "dhoop", "camphor", "diya", "wicks", "havan", "festive", "box"},
}

FOOD_CATEGORIES_FOR_OFF = {
    "dairy-bread-and-eggs",
    "dairy-bread",
    "atta-rice-and-dal",
    "pantry-staples",
    "masala-oil-and-more",
    "munchies-and-chips",
    "snacks-munchies",
    "cold-drinks-and-juices",
    "cold-drinks",
    "tea-coffee-and-health-drinks",
    "instant-and-frozen-food",
    "bakery-and-biscuits",
    "sweet-tooth-and-chocolates",
    "sauces-and-spreads",
    "organic-and-healthy-living",
    "breakfast-fitness",
}

GENERIC_PRODUCE_OR_ITEM_CATEGORIES = {
    "vegetables-and-fruits",
    "fruits-veggies",
    "chicken-meat-and-fish",
    "pooja-festive-and-essentials",
    "home-and-office",
    "atta-rice-and-dal",
    "masala-oil-and-more",
}


def is_sensible_brand_product(brand: str, base_name: str) -> tuple[bool, str]:
    b_low = (brand or "").strip().lower()
    if not b_low or b_low not in BRAND_DOMAIN_ALLOW:
        return True, "ok"
    # Remove brand prefix from baseName before checking item tokens
    name_no_brand = re.sub(re.escape(brand), " ", base_name, flags=re.I)
    item_tokens = set(re.findall(r"[a-z]+", name_no_brand.lower()))
    allowed = BRAND_DOMAIN_ALLOW[b_low]
    if item_tokens & allowed:
        return True, "ok"
    return False, f"synthetic_brand_product_mismatch:{brand}!={name_no_brand.strip()}"


def http_get_with_retry(url: str, params: dict[str, Any] | None = None, timeout: int = 20, max_retries: int = 3) -> requests.Response:
    for attempt in range(1, max_retries + 1):
        resp = SESSION.get(url, params=params, timeout=timeout)
        if resp.status_code in (429, 503):
            ra = resp.headers.get("Retry-After")
            wait = float(ra) if ra and ra.isdigit() else min(30.0, 5.0 * (2 ** attempt))
            print(f"  [rate-limit] HTTP {resp.status_code} on {urlparse(url).netloc}, sleeping {wait:.1f}s (attempt {attempt}/{max_retries})")
            time.sleep(wait)
            continue
        resp.raise_for_status()
        return resp
    raise RuntimeError(f"Exhausted retries for {url}")


def off_fetch_brand_products(brand: str, allow_network: bool = True) -> list[dict[str, Any]]:
    """Load cached Indian brand products first; fetch one rate-limited OFF v2 page if allowed."""
    global _last_off_search_ts
    brand_slug = slugify(brand, max_len=48)
    cache_file = OFF_CACHE_DIR / f"{brand_slug}.json"
    if cache_file.exists():
        return json.loads(cache_file.read_text(encoding="utf-8"))
    if not allow_network:
        return []

    # Strict rate limit spacing
    elapsed = time.time() - _last_off_search_ts
    if elapsed < OFF_MIN_SEARCH_INTERVAL_SEC:
        time.sleep(OFF_MIN_SEARCH_INTERVAL_SEC - elapsed)

    # OFF v2 brands_tags expects hyphenated lowercase brand tag
    params = {
        "brands_tags": brand_slug,
        "countries_tags_en": "india",
        "fields": "code,product_name,brands,quantity,image_front_url,image_front_small_url,image_url,categories_tags,nutrition_grades,allergens_tags,ingredients_text",
        "page_size": 100,
    }
    _last_off_search_ts = time.time()
    try:
        resp = http_get_with_retry("https://world.openfoodfacts.org/api/v2/search", params=params, timeout=25)
        data = resp.json()
        products = data.get("products") or []
    except Exception as exc:
        print(f"  [OFF] brand={brand!r} failed: {exc}")
        return []

    # If India filter yields < 3 products, do NOT spam extra calls unless empty
    compact = []
    for p in products:
        img = p.get("image_front_url") or p.get("image_front_small_url") or p.get("image_url")
        name = (p.get("product_name") or "").strip()
        if not img or not name:
            continue
        compact.append({
            "code": str(p.get("code") or ""),
            "product_name": name,
            "brands": (p.get("brands") or "").strip(),
            "quantity": (p.get("quantity") or "").strip(),
            "image_url": img,
            "categories_tags": p.get("categories_tags") or [],
            "allergens_tags": p.get("allergens_tags") or [],
        })
    cache_file.write_text(json.dumps(compact, indent=2, ensure_ascii=False), encoding="utf-8")
    print(f"  [OFF] cached brand={brand!r}: {len(compact)} products with images")
    return compact


def load_offline_off_index(off_csv: Path | None, off_jsonl: Path | None) -> dict[str, list[dict[str, Any]]]:
    """Build brand -> products lookup from local OFF bulk export (zero API calls)."""
    by_brand: dict[str, list[dict[str, Any]]] = defaultdict(list)
    if off_csv and off_csv.exists():
        print(f"[OFF offline] Reading {off_csv} ...")
        opener = gzip.open if off_csv.suffix == ".gz" else open
        with opener(off_csv, "rt", encoding="utf-8", errors="replace") as f:
            reader = csv.DictReader(f, delimiter="\t")
            for row in reader:
                countries = (row.get("countries_en") or "").lower()
                if "india" not in countries:
                    continue
                img = row.get("image_url") or row.get("image_small_url")
                name = (row.get("product_name") or "").strip()
                brands = (row.get("brands") or "").strip()
                if not img or not name or not brands:
                    continue
                for b in brands.split(","):
                    bs = slugify(b.strip(), max_len=48)
                    if bs:
                        by_brand[bs].append({
                            "code": row.get("code") or "",
                            "product_name": name,
                            "brands": brands,
                            "quantity": row.get("quantity") or "",
                            "image_url": img,
                        })
    elif off_jsonl and off_jsonl.exists():
        print(f"[OFF offline] Reading {off_jsonl} ...")
        opener = gzip.open if off_jsonl.suffix == ".gz" else open
        with opener(off_jsonl, "rt", encoding="utf-8", errors="replace") as f:
            for line in f:
                try:
                    row = json.loads(line)
                except json.JSONDecodeError:
                    continue
                if "en:india" not in (row.get("countries_tags") or []):
                    continue
                img = row.get("image_front_url") or row.get("image_url")
                name = (row.get("product_name") or "").strip()
                brands = (row.get("brands") or "").strip()
                if not img or not name or not brands:
                    continue
                for b in brands.split(","):
                    bs = slugify(b.strip(), max_len=48)
                    if bs:
                        by_brand[bs].append({
                            "code": str(row.get("code") or ""),
                            "product_name": name,
                            "brands": brands,
                            "quantity": row.get("quantity") or "",
                            "image_url": img,
                        })
    return by_brand


def strip_brand_prefix(brand: str, base_name: str) -> str:
    b = (brand or "").strip()
    n = (base_name or "").strip()
    if b and n.lower().startswith(b.lower() + " "):
        return n[len(b):].strip()
    return n


CONFLICT_GROUPS: list[set[str]] = [
    {"mozzarella", "gouda", "cheddar", "parmesan", "paneer", "feta"},
    {"aamras", "maaza", "frooti", "slice"},
    {"toned", "skimmed"},
    {"brown", "white", "multigrain"},
    {"dark", "white"},
    {"unsweetened", "chocolate", "honey", "jaggery"},
    {"tomato", "mango", "guava", "orange", "apple"},
    {"toor", "moong", "chana", "urad", "masoor", "rajma"},
    {"sunflower", "mustard", "soyabean", "ricebran", "groundnut", "olive", "coconut"},
    {"wheat", "ragi", "rice", "besan", "sooji", "poha"},
]


def has_conflicting_variety(target_tokens: set[str], cand_tokens: set[str]) -> bool:
    for group in CONFLICT_GROUPS:
        t_in = target_tokens & group
        c_in = cand_tokens & group
        if t_in and c_in and not (t_in & c_in):
            return True
    # Also reject if target names a very specific variety missing from candidate
    specific_required = {"mozzarella", "gouda", "cheddar", "aamras", "kolam", "basmati", "kasuri", "kashmiri", "cashew", "almond"}
    for tok in (target_tokens & specific_required):
        if tok not in cand_tokens:
            return True
    return False


MARKETING_STOP_TOKENS = {
    "soft", "drink", "sparkling", "himalayan", "wild", "iodized", "crystal",
    "refined", "sunlite", "pasteurized", "table", "farm", "uv", "sanitized",
    "wholegrain", "unpolished", "royal", "sharbati", "bombay", "gold",
}


def normalize_for_match(text: str) -> str:
    s = (text or "").lower()
    s = s.replace("sunlite", "sun lite").replace("coca-cola", "coca cola")
    s = s.replace("2-minute", "2 minute").replace("minute", "min")
    s = s.replace("maggie", "maggi")
    return s


def match_off_candidate(brand: str, base_name: str, candidates: list[dict[str, Any]]) -> tuple[dict[str, Any] | None, float]:
    """Strict relevance scorer requiring real product-word overlap and zero variety conflict."""
    name_no_brand = strip_brand_prefix(brand, base_name)
    name_no_brand = re.sub(re.escape(brand), " ", name_no_brand, flags=re.I) if brand else name_no_brand
    raw_target = tokenize(normalize_for_match(name_no_brand))
    target_tokens = {t for t in raw_target if t not in MARKETING_STOP_TOKENS} or raw_target
    brand_tokens = tokenize(normalize_for_match(brand))
    if not target_tokens:
        return None, 0.0

    best: dict[str, Any] | None = None
    best_score = 0.0
    for c in candidates:
        c_name = normalize_for_match(c.get("product_name") or "")
        c_brand = normalize_for_match(c.get("brands") or "")
        c_tokens = tokenize(c_name) | tokenize(c_brand)
        c_name_tokens = tokenize(c_name)
        if not c_name_tokens:
            continue
        if has_conflicting_variety(target_tokens, c_name_tokens):
            continue
        overlap = target_tokens & c_name_tokens
        if not overlap:
            continue
        recall = len(overlap) / len(target_tokens)
        if recall < 0.60:
            continue
        if len(target_tokens) >= 3 and len(overlap) < 2:
            continue
        precision = len(overlap) / len(c_name_tokens)
        brand_hit = 1.0 if (not brand_tokens or (brand_tokens & c_tokens)) else 0.0
        if brand_tokens and not brand_hit:
            continue
        score = 0.55 * recall + 0.30 * precision + 0.15 * brand_hit
        if score >= 0.62 and score > best_score:
            best_score = score
            best = c
    return best, best_score


def wiki_search_image(query: str, target_tokens: set[str]) -> dict[str, Any] | None:
    """Search Wikimedia Commons for a clean, open-licensed bitmap photo."""
    global _last_wiki_ts
    q_key = hashlib.sha1(query.encode("utf-8")).hexdigest()[:12]
    cache_file = WIKI_CACHE_DIR / f"{q_key}.json"
    pages: list[dict[str, Any]]
    if cache_file.exists():
        pages = json.loads(cache_file.read_text(encoding="utf-8"))
    else:
        elapsed = time.time() - _last_wiki_ts
        if elapsed < WIKI_MIN_INTERVAL_SEC:
            time.sleep(WIKI_MIN_INTERVAL_SEC - elapsed)
        _last_wiki_ts = time.time()
        params = {
            "action": "query",
            "generator": "search",
            "gsrsearch": f"{query} filetype:bitmap",
            "gsrnamespace": "6",
            "gsrlimit": "8",
            "prop": "imageinfo",
            "iiprop": "url|size|mime|extmetadata",
            "iiurlwidth": "640",
            "format": "json",
        }
        try:
            resp = http_get_with_retry("https://commons.wikimedia.org/w/api.php", params=params, timeout=20)
            raw_pages = (resp.json().get("query") or {}).get("pages") or {}
            pages = list(raw_pages.values())
            cache_file.write_text(json.dumps(pages, indent=2, ensure_ascii=False), encoding="utf-8")
        except Exception as exc:
            print(f"  [Wiki] query={query!r} failed: {exc}")
            return None

    best: dict[str, Any] | None = None
    best_score = 0.0
    for p in pages:
        title = p.get("title") or ""
        info_list = p.get("imageinfo") or []
        if not info_list:
            continue
        info = info_list[0]
        mime = (info.get("mime") or "").lower()
        if mime not in ("image/jpeg", "image/png", "image/webp"):
            continue
        w = int(info.get("width") or 0)
        h = int(info.get("height") or 0)
        if min(w, h) < 200:
            continue
        aspect = max(w / h, h / w)
        if aspect > 2.2:
            continue
        meta = info.get("extmetadata") or {}
        lic = (meta.get("LicenseShortName") or {}).get("value") or ""
        if not is_allowed_wiki_license(lic):
            continue
        desc = (meta.get("ImageDescription") or {}).get("value") or ""
        clean_title = re.sub(r"^File:", "", title, flags=re.I)
        if not is_text_clean_for_product(clean_title + " " + re.sub(r"<[^>]+>", " ", desc)[:160]):
            continue

        title_tokens = tokenize(clean_title)
        overlap = target_tokens & title_tokens
        if not overlap:
            continue
        recall = len(overlap) / max(1, len(target_tokens))
        if len(target_tokens) >= 2 and len(overlap) < 1:
            continue
        if recall < 0.5:
            continue
        # Prefer thumbnail URL <= 640px for fast polite download
        dl_url = info.get("thumburl") or info.get("url")
        if not dl_url:
            continue
        artist = re.sub(r"<[^>]+>", "", (meta.get("Artist") or {}).get("value") or "").strip()[:120]
        lic_url = (meta.get("LicenseUrl") or {}).get("value") or ""
        score = recall * 0.75 + (0.15 if "cc0" in lic.lower() or "public domain" in lic.lower() else 0.08) + (0.10 if aspect < 1.5 else 0.0)
        if score > best_score:
            best_score = score
            best = {
                "url": dl_url,
                "title": clean_title,
                "license": lic,
                "licenseUrl": lic_url,
                "artist": artist,
                "sourceUrl": info.get("descriptionurl") or f"https://commons.wikimedia.org/wiki/{clean_title.replace(' ', '_')}",
                "score": round(score, 3),
            }
    return best


def download_image_cached(url: str) -> bytes:
    key = hashlib.sha256(url.encode("utf-8")).hexdigest()[:24]
    cached = RAW_CACHE_DIR / f"{key}.bin"
    if cached.exists() and cached.stat().st_size > 0:
        return cached.read_bytes()
    resp = http_get_with_retry(url, timeout=25)
    ct = (resp.headers.get("Content-Type") or "").lower()
    if "html" in ct or "xml" in ct or "json" in ct:
        raise ValueError(f"Non-image Content-Type: {ct}")
    data = resp.content
    if len(data) > 12 * 1024 * 1024:
        raise ValueError(f"Raw image too large: {len(data)} bytes")
    cached.write_bytes(data)
    return data


def select_pilot_groups(groups: list[dict[str, Any]], target_n: int = 42) -> list[dict[str, Any]]:
    """Select a diverse stratified pilot covering legacy real SKUs + all major departments."""
    # Prefer legacy real SKUs first (exact real brand+product pairs!)
    legacy = [g for g in groups if not g["primarySku"].startswith("FLY-")]
    by_cat: dict[str, list[dict[str, Any]]] = defaultdict(list)
    for g in groups:
        if g["primarySku"].startswith("FLY-"):
            by_cat[g["categorySlug"]].append(g)

    selected: list[dict[str, Any]] = []
    seen: set[str] = set()
    for g in legacy:
        if len(selected) >= min(14, target_n):
            break
        selected.append(g)
        seen.add(g["groupKey"])

    # Pick sensible items first, plus up to 2 per department to thoroughly test matching & rejections
    cat_order = [
        "vegetables-and-fruits",
        "dairy-bread-and-eggs",
        "atta-rice-and-dal",
        "masala-oil-and-more",
        "munchies-and-chips",
        "cold-drinks-and-juices",
        "tea-coffee-and-health-drinks",
        "instant-and-frozen-food",
        "bakery-and-biscuits",
        "sweet-tooth-and-chocolates",
        "sauces-and-spreads",
        "chicken-meat-and-fish",
        "organic-and-healthy-living",
        "personal-care-and-grooming",
        "cleaning-essentials",
        "home-and-office",
        "baby-care",
        "pharma-and-wellness",
        "pet-care",
        "pooja-festive-and-essentials",
    ]
    # Round 1: pick 1 sensible item per dept if available
    for cat in cat_order:
        if len(selected) >= target_n:
            break
        cands = [g for g in by_cat.get(cat, []) if g["groupKey"] not in seen]
        sensible = [g for g in cands if is_sensible_brand_product(g["brand"], g["baseName"])[0]]
        pick = sensible[0] if sensible else (cands[0] if cands else None)
        if pick:
            selected.append(pick)
            seen.add(pick["groupKey"])

    # Round 2: top up from diverse categories (including mismatches so rejection gate is proved!)
    for cat in cat_order:
        if len(selected) >= target_n:
            break
        cands = [g for g in by_cat.get(cat, []) if g["groupKey"] not in seen]
        if cands:
            selected.append(cands[0])
            seen.add(cands[0]["groupKey"])

    return selected


def clean_generic_search_name(brand: str, base_name: str) -> str:
    """Strip brand name to look up generic produce / raw ingredient / everyday items on Wikimedia."""
    if brand:
        out = re.sub(re.escape(brand), " ", base_name, flags=re.I)
    else:
        out = base_name
    out = re.sub(r"\s+", " ", out).strip()
    return out


def process_group(
    group: dict[str, Any],
    manifest: dict[str, Any],
    off_offline_index: dict[str, list[dict[str, Any]]] | None,
    use_off_api: bool,
    allow_wiki_search: bool = False,
    force: bool = False,
) -> dict[str, Any]:
    entries = manifest["entries"]
    primary_sku = group["primarySku"]
    existing = entries.get(primary_sku)
    if existing and not force and existing.get("status") in ("verified_photo", "fallback_required"):
        # Make sure variant siblings stay linked
        if existing.get("status") == "verified_photo":
            for s in group["skus"][1:]:
                if s not in entries:
                    entries[s] = {
                        **existing,
                        "sku": s,
                        "status": "shared_variant",
                        "reason": f"shared_from:{primary_sku}",
                        "updatedAt": utc_now_iso(),
                    }
        return {"skipped": True, "status": existing["status"]}

    brand = group.get("brand") or ""
    base_name = group["baseName"]
    display_no_brand = strip_brand_prefix(brand, base_name)
    full_display = f"{brand} {display_no_brand}".strip() if brand else display_no_brand
    cat_slug = group["categorySlug"]
    vg_id = group.get("variantGroupId") or primary_sku
    prod_slug = slugify(full_display, max_len=56)

    # 1. Sanity guard against nonsensical synthetic CatalogSeeder combinations
    sensible, sanity_reason = is_sensible_brand_product(brand, base_name)
    if not sensible:
        rec = {
            "sku": primary_sku,
            "variantGroup": vg_id,
            "status": "fallback_required",
            "assetKey": None,
            "source": None,
            "license": None,
            "attribution": None,
            "sha256": None,
            "width": None,
            "height": None,
            "bytes": None,
            "updatedAt": utc_now_iso(),
            "reason": sanity_reason,
        }
        for s in group["skus"]:
            entries[s] = {**rec, "sku": s}
        return rec

    chosen_meta: dict[str, Any] | None = None
    reject_reasons: list[str] = []

    # 2. Try Open Food Facts (offline bulk export first, else batched rate-limited brand cache)
    if cat_slug in FOOD_CATEGORIES_FOR_OFF and brand:
        brand_slug = slugify(brand, max_len=48)
        candidates: list[dict[str, Any]] = []
        if off_offline_index is not None:
            candidates = off_offline_index.get(brand_slug, [])
        else:
            candidates = off_fetch_brand_products(brand, allow_network=use_off_api)

        if candidates:
            match, score = match_off_candidate(brand, base_name, candidates)
            if match:
                try:
                    raw = download_image_cached(match["image_url"])
                    converted = validate_and_convert_to_webp(raw, cat_slug, prod_slug)
                    chosen_meta = {
                        **converted,
                        "source": "open_food_facts",
                        "license": "CC BY-SA 3.0 (image) / ODbL (db)",
                        "attribution": f"Open Food Facts barcode {match.get('code')} ({match.get('product_name')})",
                        "reason": f"off_match_score={score:.2f}",
                    }
                except Exception as exc:
                    reject_reasons.append(f"off_img_err:{exc}")
            else:
                reject_reasons.append("off_no_high_confidence_match")

    # 3. Wikimedia Commons free-text search is disabled by default after pilot gate
    # showed 17% precision (vintage book covers, restaurant storefronts, cooked dishes).
    # Pass --allow-wiki-search only for manual review, or use verified exact File: titles.
    if chosen_meta is None and allow_wiki_search:
        generic_name = clean_generic_search_name(brand, base_name)
        is_produce_or_generic = cat_slug in GENERIC_PRODUCE_OR_ITEM_CATEGORIES or not brand
        # Avoid slapping random unbranded food photo onto branded packaged snacks unless produce/staple
        wiki_query = generic_name if is_produce_or_generic else f"{brand} {generic_name}".strip()
        # Require clean core tokens
        target_tokens = tokenize(generic_name if is_produce_or_generic else f"{brand} {generic_name}")
        if target_tokens:
            wm = wiki_search_image(wiki_query, target_tokens)
            # For staples/produce retry shorter last-2-word phrase if needed
            if not wm and is_produce_or_generic and len(generic_name.split()) > 2:
                short_q = " ".join(generic_name.split()[-2:])
                wm = wiki_search_image(short_q, tokenize(short_q))
            if wm:
                try:
                    raw = download_image_cached(wm["url"])
                    converted = validate_and_convert_to_webp(raw, cat_slug, prod_slug)
                    artist_part = f" by {wm['artist']}" if wm.get("artist") else ""
                    chosen_meta = {
                        **converted,
                        "source": "wikimedia_commons",
                        "license": wm["license"],
                        "attribution": f"Wikimedia Commons: {wm['title']}{artist_part} ({wm['sourceUrl']})",
                        "reason": f"wiki_score={wm['score']:.2f}",
                    }
                except Exception as exc:
                    reject_reasons.append(f"wiki_img_err:{exc}")
            else:
                reject_reasons.append("wiki_no_matching_open_photo")

    if chosen_meta:
        primary_rec = {
            "sku": primary_sku,
            "variantGroup": vg_id,
            "status": "verified_photo",
            "assetKey": chosen_meta["assetKey"],
            "source": chosen_meta["source"],
            "license": chosen_meta["license"],
            "attribution": chosen_meta["attribution"],
            "sha256": chosen_meta["sha256"],
            "width": chosen_meta["width"],
            "height": chosen_meta["height"],
            "bytes": chosen_meta["bytes"],
            "updatedAt": utc_now_iso(),
            "reason": chosen_meta["reason"],
        }
        entries[primary_sku] = primary_rec
        for s in group["skus"][1:]:
            entries[s] = {
                **primary_rec,
                "sku": s,
                "status": "shared_variant",
                "reason": f"shared_from:{primary_sku}",
            }
        return primary_rec

    fallback_rec = {
        "sku": primary_sku,
        "variantGroup": vg_id,
        "status": "fallback_required",
        "assetKey": None,
        "source": None,
        "license": None,
        "attribution": None,
        "sha256": None,
        "width": None,
        "height": None,
        "bytes": None,
        "updatedAt": utc_now_iso(),
        "reason": "; ".join(reject_reasons) or "no_verified_match",
    }
    for s in group["skus"]:
        entries[s] = {**fallback_rec, "sku": s}
    return fallback_rec


def upload_directory_to_s3(manifest: dict[str, Any]) -> None:
    """Optional Cloudflare R2 / S3 upload using env credentials (never hardcoded)."""
    import boto3

    endpoint = os.environ.get("S3_ENDPOINT_URL")
    bucket = os.environ.get("S3_BUCKET")
    access_key = os.environ.get("S3_ACCESS_KEY_ID")
    secret_key = os.environ.get("S3_SECRET_ACCESS_KEY")
    region = os.environ.get("S3_REGION", "auto")
    public_base = os.environ.get("PUBLIC_MEDIA_BASE_URL", "").rstrip("/")

    if not all([bucket, access_key, secret_key]):
        raise RuntimeError(
            "Missing S3/R2 env vars. Set S3_BUCKET, S3_ACCESS_KEY_ID, S3_SECRET_ACCESS_KEY "
            "(plus S3_ENDPOINT_URL for Cloudflare R2 and PUBLIC_MEDIA_BASE_URL)."
        )

    s3 = boto3.client(
        "s3",
        endpoint_url=endpoint,
        aws_access_key_id=access_key,
        aws_secret_access_key=secret_key,
        region_name=region,
    )

    unique_keys = sorted({
        e["assetKey"]
        for e in manifest["entries"].values()
        if e.get("assetKey") and e.get("status") in ("verified_photo", "shared_variant")
    })
    uploaded = 0
    for key in unique_keys:
        local_file = LOCAL_MEDIA_ROOT / key
        if not local_file.exists():
            continue
        try:
            s3.head_object(Bucket=bucket, Key=key)
            continue
        except Exception:
            pass
        s3.upload_file(
            str(local_file),
            bucket,
            key,
            ExtraArgs={
                "ContentType": "image/webp",
                "CacheControl": "public, max-age=31536000, immutable",
            },
        )
        uploaded += 1
    manifest["storageMode"] = "s3"
    save_manifest(manifest)
    print(f"[S3/R2] Uploaded {uploaded} new hashed WebP assets ({len(unique_keys)} total tracked).")
    if public_base:
        origin = f"{urlparse(public_base).scheme}://{urlparse(public_base).netloc}"
        print(f"Configure VITE_MEDIA_BASE_URL={public_base}")
        print(f"Configure CSP img-src addition: {origin}")


def print_summary(manifest: dict[str, Any], label: str) -> None:
    entries = list(manifest["entries"].values())
    by_status: dict[str, int] = defaultdict(int)
    by_source: dict[str, int] = defaultdict(int)
    by_license: dict[str, int] = defaultdict(int)
    sizes: list[int] = []
    seen_keys: set[str] = set()
    oversized: list[tuple[str, int]] = []

    for e in entries:
        by_status[e.get("status", "unknown")] += 1
        key = e.get("assetKey")
        if key and key not in seen_keys:
            seen_keys.add(key)
            b = int(e.get("bytes") or 0)
            sizes.append(b)
            if b > MAX_FILE_BYTES_WARN:
                oversized.append((key, b))
            by_source[e.get("source") or "unknown"] += 1
            by_license[e.get("license") or "unknown"] += 1

    total_bytes = sum(sizes)
    avg_kb = (total_bytes / len(sizes) / 1024) if sizes else 0.0
    max_kb = (max(sizes) / 1024) if sizes else 0.0

    print(f"\n=== {label} Summary ===")
    print(f"Manifest entries (SKUs processed): {len(entries)}")
    print(f"By status: {dict(sorted(by_status.items()))}")
    print(f"Unique WebP files: {len(sizes)} | Total: {total_bytes / 1024:.1f} KB | Avg: {avg_kb:.1f} KB | Max: {max_kb:.1f} KB")
    if oversized:
        print(f"WARNING >80KB files: {oversized}")
    if total_bytes > MAX_TOTAL_BYTES_WARN:
        print(f"WARNING total media size exceeds 60 MB budget: {total_bytes / 1e6:.1f} MB")
    print(f"By source: {dict(sorted(by_source.items()))}")
    print(f"By license: {dict(sorted(by_license.items()))}")


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--pilot", type=int, default=0, help="Run stratified pilot of N deduplicated groups")
    parser.add_argument("--all", action="store_true", help="Process all deduplicated groups")
    parser.add_argument("--off-csv", type=Path, default=None, help="Path to offline OFF CSV(.gz)")
    parser.add_argument("--off-jsonl", type=Path, default=None, help="Path to offline OFF JSONL(.gz)")
    parser.add_argument("--no-off-api", action="store_true", help="Disable rate-limited OFF v2 brand index calls")
    parser.add_argument("--allow-wiki-search", action="store_true", help="Enable experimental Wikimedia free-text search (manual review required)")
    parser.add_argument("--force", action="store_true", help="Re-process entries already in manifest")
    parser.add_argument("--upload-s3", action="store_true", help="Upload hashed WebP files to S3/R2 from env vars")
    args = parser.parse_args()

    ensure_dirs()
    if not CATALOG_EXPORT_PATH.exists():
        raise FileNotFoundError(f"Run export_catalog.py first: missing {CATALOG_EXPORT_PATH}")

    catalog = json.loads(CATALOG_EXPORT_PATH.read_text(encoding="utf-8"))
    groups = catalog["groups"]
    manifest = load_manifest()

    if args.pilot > 0:
        selected = select_pilot_groups(groups, args.pilot)
        label = f"Pilot ({len(selected)} groups)"
    elif args.all:
        selected = groups
        label = f"Full Catalog ({len(selected)} groups)"
    else:
        selected = []
        label = "Status Check"

    off_offline_index = None
    if args.off_csv or args.off_jsonl:
        off_offline_index = load_offline_off_index(args.off_csv, args.off_jsonl)

    if selected:
        print(f"Starting {label} | OFF offline={'yes' if off_offline_index is not None else 'no'} | OFF rate-limited brand API={not args.no_off_api}")
        for idx, g in enumerate(selected, start=1):
            rec = process_group(
                g, manifest,
                off_offline_index=off_offline_index,
                use_off_api=not args.no_off_api,
                allow_wiki_search=args.allow_wiki_search,
                force=args.force,
            )
            st = rec.get("status", "?")
            detail = rec.get("assetKey") or rec.get("reason") or ""
            skip_tag = " (cached)" if rec.get("skipped") else ""
            disp = strip_brand_prefix(g["brand"], g["baseName"])
            label_name = f"{g['brand']} {disp}".strip() if g["brand"] else disp
            print(f"[{idx:03d}/{len(selected):03d}] {g['categorySlug']} | {label_name} -> {st}{skip_tag} {detail}")
            if idx % 5 == 0:
                save_manifest(manifest)
        save_manifest(manifest)

    if args.upload_s3:
        upload_directory_to_s3(manifest)

    print_summary(manifest, label)


if __name__ == "__main__":
    main()
