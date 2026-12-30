-- Flyck V6: Normalize Amul Taaza Toned Milk image_key & keep all product media paths consistent.
-- Note: MLK-AMUL-500 (500 ml) is the legacy DataSeeder SKU; MILK-AMUL-1L (1 L) is also normalized
-- to the canonical dairy-bread-and-eggs/ asset folder. dairy-bread/ is kept for Harvest Gold Brown Bread.

UPDATE products
SET image_key = 'dairy-bread-and-eggs/amul-taaza-toned-milk-433b828c.webp',
    image_source = COALESCE(image_source, 'open_food_facts'),
    image_license = COALESCE(image_license, 'CC BY-SA 3.0 (image) / ODbL (db)')
WHERE sku IN ('MLK-AMUL-500', 'MILK-AMUL-1L');
