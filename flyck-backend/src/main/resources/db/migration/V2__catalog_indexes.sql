-- Idempotent Blinkit-scale catalog indexes for PostgreSQL
CREATE EXTENSION IF NOT EXISTS pg_trgm;

CREATE INDEX IF NOT EXISTS idx_products_cat_slug ON products (category_slug);
CREATE INDEX IF NOT EXISTS idx_products_subcat_slug ON products (sub_category_slug);
CREATE INDEX IF NOT EXISTS idx_products_brand ON products (brand);
CREATE INDEX IF NOT EXISTS idx_products_variant_group ON products (variant_group_id);
CREATE INDEX IF NOT EXISTS idx_products_slug ON products (slug);
CREATE INDEX IF NOT EXISTS idx_products_name_trgm ON products USING gin (name gin_trgm_ops);
CREATE INDEX IF NOT EXISTS idx_products_brand_trgm ON products USING gin (brand gin_trgm_ops);
CREATE INDEX IF NOT EXISTS idx_store_inv_store_sku ON store_inventory (store_id, sku);
CREATE INDEX IF NOT EXISTS idx_batches_store_sku_exp ON inventory_batches (store_id, sku, expiry_date);
