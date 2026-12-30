-- Flyck V5: Catalog cleanup, orphan removal, non-liquid unit fixes & legacy department consolidation (E2E-05).
-- Preserves all existing image_key paths so zero local WebP links break.

-- 1. Remove leaked test & orphan inventory/batch rows (no matching product master row)
DELETE FROM inventory_reservations
WHERE sku LIKE 'LOCK-TEST-%' OR sku = 'MILK-AMUL-500ML';

DELETE FROM inventory_ledger
WHERE sku LIKE 'LOCK-TEST-%' OR sku = 'MILK-AMUL-500ML';

DELETE FROM inventory_batches ib
WHERE NOT EXISTS (SELECT 1 FROM products p WHERE p.sku = ib.sku);

DELETE FROM store_inventory si
WHERE NOT EXISTS (SELECT 1 FROM products p WHERE p.sku = si.sku);

-- 2. Fix duplicate-word product titles (e.g., "Flyck Fresh Fresh Coriander")
UPDATE products
SET name = REGEXP_REPLACE(name, '\y(\w+)\s+\1\y', '\1', 'gi')
WHERE name ~* '\y(\w+)\s+\1\y';

-- 3. Fix non-liquid items erroneously labeled in ml (Bread, Loaf, Paneer, Cheese, Eggs)
UPDATE products
SET unit = CASE
        WHEN unit = '250 ml' THEN '200 g'
        WHEN unit = '500 ml' THEN '400 g'
        WHEN unit = '1 L' THEN '800 g'
        ELSE unit
    END,
    pack_size_display = CASE
        WHEN unit = '250 ml' THEN '200 g'
        WHEN unit = '500 ml' THEN '400 g'
        WHEN unit = '1 L' THEN '800 g'
        ELSE pack_size_display
    END,
    unit_value = CASE
        WHEN unit = '250 ml' THEN 200.000
        WHEN unit = '500 ml' THEN 400.000
        WHEN unit = '1 L' THEN 800.000
        ELSE unit_value
    END,
    unit_label = CASE
        WHEN unit IN ('250 ml', '500 ml', '1 L') THEN 'g'
        ELSE unit_label
    END
WHERE unit ~* '\yml\y|\yL\y'
  AND name ~* '(bread|loaf|paneer|cheese|butter|tissue|foil|scrub|trash bag|pad)';

UPDATE products
SET unit = CASE
        WHEN unit = '250 ml' THEN '6 pcs'
        WHEN unit = '500 ml' THEN '12 pcs'
        WHEN unit = '1 L' THEN '24 pcs'
        ELSE unit
    END,
    pack_size_display = CASE
        WHEN unit = '250 ml' THEN '6 pcs'
        WHEN unit = '500 ml' THEN '12 pcs'
        WHEN unit = '1 L' THEN '24 pcs'
        ELSE pack_size_display
    END,
    unit_value = CASE
        WHEN unit = '250 ml' THEN 6.000
        WHEN unit = '500 ml' THEN 12.000
        WHEN unit = '1 L' THEN 24.000
        ELSE unit_value
    END,
    unit_label = CASE
        WHEN unit IN ('250 ml', '500 ml', '1 L') THEN 'pc'
        ELSE unit_label
    END
WHERE unit ~* '\yml\y|\yL\y'
  AND name ~* '\yeggs?\y';

-- 4. Consolidate the 6 legacy duplicate departments into the 20 canonical departments.
-- Existing image_key values are NOT overwritten so all verified WebPs remain valid.
UPDATE products SET category = 'Dairy, Bread & Eggs', category_slug = 'dairy-bread-and-eggs',
    sub_category = COALESCE(NULLIF(sub_category, 'Dairy & Bread'), 'Milk & Bread'),
    sub_category_slug = COALESCE(NULLIF(sub_category_slug, 'dairy-bread'), 'milk-and-bread')
WHERE category_slug = 'dairy-bread';

UPDATE products SET category = 'Cold Drinks & Juices', category_slug = 'cold-drinks-and-juices',
    sub_category = COALESCE(NULLIF(sub_category, 'Cold Drinks'), 'Soft Drinks'),
    sub_category_slug = COALESCE(NULLIF(sub_category_slug, 'cold-drinks'), 'soft-drinks')
WHERE category_slug = 'cold-drinks';

UPDATE products SET category = 'Munchies & Chips', category_slug = 'munchies-and-chips',
    sub_category = COALESCE(NULLIF(sub_category, 'Snacks & Munchies'), 'Potato Chips'),
    sub_category_slug = COALESCE(NULLIF(sub_category_slug, 'snacks-munchies'), 'potato-chips')
WHERE category_slug = 'snacks-munchies';

UPDATE products SET category = 'Vegetables & Fruits', category_slug = 'vegetables-and-fruits',
    sub_category = COALESCE(NULLIF(sub_category, 'Fruits & Veggies'), 'Fresh Daily'),
    sub_category_slug = COALESCE(NULLIF(sub_category_slug, 'fruits-veggies'), 'fresh-daily')
WHERE category_slug = 'fruits-veggies';

UPDATE products SET category = 'Organic & Healthy Living', category_slug = 'organic-and-healthy-living',
    sub_category = COALESCE(NULLIF(sub_category, 'Breakfast & Fitness'), 'High-Protein Foods'),
    sub_category_slug = COALESCE(NULLIF(sub_category_slug, 'breakfast-fitness'), 'high-protein-foods')
WHERE category_slug = 'breakfast-fitness';

UPDATE products SET category = 'Atta, Rice & Dal', category_slug = 'atta-rice-and-dal',
    sub_category = COALESCE(NULLIF(sub_category, 'Pantry Staples'), 'Dals & Pulses'),
    sub_category_slug = COALESCE(NULLIF(sub_category_slug, 'pantry-staples'), 'dals-and-pulses')
WHERE category_slug = 'pantry-staples';

-- 5. Remove misleading hardcoded marketing sponsor tags
UPDATE products
SET sponsor_tag = 'Sponsored'
WHERE is_sponsored = true AND sponsor_tag IS NOT NULL AND sponsor_tag <> 'Sponsored';
