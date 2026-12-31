-- Flyck V12: Performance indexes for verified hot query paths (idempotent, additive only).
-- Preserves all V1-V11 migrations.

-- Order lookups & dispatch sweeps
CREATE INDEX IF NOT EXISTS idx_order_items_order_id ON order_items (order_id);
CREATE INDEX IF NOT EXISTS idx_orders_status_rider_created ON orders (status, rider_id, created_at);
CREATE INDEX IF NOT EXISTS idx_orders_store_status_created ON orders (store_id, status, created_at);
CREATE INDEX IF NOT EXISTS idx_orders_picker_id ON orders (picker_id);

-- Payment transaction & refund lookups by internal order/txn ids
CREATE INDEX IF NOT EXISTS idx_payment_transactions_order_id ON payment_transactions (order_id);
CREATE INDEX IF NOT EXISTS idx_payment_refunds_order_id ON payment_refunds (order_id);
CREATE INDEX IF NOT EXISTS idx_payment_refunds_payment_transaction_id ON payment_refunds (payment_transaction_id);

-- Inventory ledger, cross-store inventory, support ticket lookups
CREATE INDEX IF NOT EXISTS idx_inventory_ledger_store_sku_created ON inventory_ledger (store_id, sku, created_at);
CREATE INDEX IF NOT EXISTS idx_store_inventory_sku ON store_inventory (sku);
CREATE INDEX IF NOT EXISTS idx_support_tickets_customer_id ON support_tickets (customer_id);
CREATE INDEX IF NOT EXISTS idx_support_tickets_order_reference ON support_tickets (order_reference);
CREATE INDEX IF NOT EXISTS idx_support_tickets_status ON support_tickets (status);

-- Vector similarity index for semantic product search (HNSW; falls back gracefully if pgvector build lacks support)
DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_indexes
        WHERE schemaname = current_schema()
          AND indexname = 'idx_product_embeddings_embedding_hnsw'
    ) THEN
        BEGIN
            EXECUTE 'CREATE INDEX IF NOT EXISTS idx_product_embeddings_embedding_hnsw ON product_embeddings USING hnsw (embedding vector_cosine_ops)';
        EXCEPTION WHEN OTHERS THEN
            RAISE NOTICE 'V12 could not create HNSW index on product_embeddings (%), falling back to exact scan', SQLERRM;
        END;
    END IF;
END $$;
