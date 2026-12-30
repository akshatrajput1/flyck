-- V11: optional clearance discount (%) for expiring-soon inventory batches
-- Idempotent on both fresh V1 -> V11 databases and existing dev databases.

ALTER TABLE inventory_batches
    ADD COLUMN IF NOT EXISTS clearance_discount_pct INTEGER;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint WHERE conname = 'chk_inventory_batches_clearance_pct'
    ) THEN
        ALTER TABLE inventory_batches
            ADD CONSTRAINT chk_inventory_batches_clearance_pct
            CHECK (clearance_discount_pct IS NULL OR (clearance_discount_pct BETWEEN 5 AND 50));
    END IF;
END $$;
