-- Flyck V4: Operational indexes on hot lookup columns (E2E-07).
-- Note: orders uses customer_id and store_id column names in the live schema.
-- Note: PostGIS is not installed in pgvector/pgvector:pg16; GeofencingService uses JTS in-memory
-- polygons from dark_stores.service_polygon_wkt, so no GiST geometry index is applicable here.

CREATE INDEX IF NOT EXISTS idx_orders_status ON orders (status);
CREATE INDEX IF NOT EXISTS idx_orders_customer_id ON orders (customer_id);
CREATE INDEX IF NOT EXISTS idx_orders_store_id ON orders (store_id);
CREATE INDEX IF NOT EXISTS idx_customer_addresses_user_id ON customer_addresses (user_id);
CREATE INDEX IF NOT EXISTS idx_cart_items_user_id ON cart_items (user_id);
CREATE INDEX IF NOT EXISTS idx_wishlist_items_user_id ON wishlist_items (user_id);
CREATE INDEX IF NOT EXISTS idx_res_status_exp ON inventory_reservations (status, expires_at);
