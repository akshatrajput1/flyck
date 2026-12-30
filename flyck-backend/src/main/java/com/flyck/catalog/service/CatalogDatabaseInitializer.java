package com.flyck.catalog.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Service
@RequiredArgsConstructor
@Slf4j
public class CatalogDatabaseInitializer {

    private final JdbcTemplate jdbcTemplate;

    private volatile boolean pgTrgmEnabled = false;

    @PostConstruct
    void initIndexes() {
        try {
            Boolean exists = jdbcTemplate.queryForObject(
                    "SELECT EXISTS (SELECT 1 FROM pg_extension WHERE extname = 'pg_trgm')",
                    Boolean.class
            );
            pgTrgmEnabled = Boolean.TRUE.equals(exists);
        } catch (Exception ex) {
            pgTrgmEnabled = false;
        }

        if (!pgTrgmEnabled) {
            try {
                jdbcTemplate.execute("CREATE EXTENSION IF NOT EXISTS pg_trgm");
                pgTrgmEnabled = true;
            } catch (Exception ex) {
                pgTrgmEnabled = false;
                log.warn("pg_trgm extension unavailable ({}); falling back to ILIKE search.", ex.getMessage());
            }
        }

        // Flyway owns schema & index DDL; only apply fallback statements if key index is absent.
        try {
            Boolean idxExists = jdbcTemplate.queryForObject(
                    "SELECT EXISTS (SELECT 1 FROM pg_indexes WHERE schemaname = 'public' AND indexname = 'idx_products_cat_slug')",
                    Boolean.class
            );
            if (Boolean.TRUE.equals(idxExists)) {
                log.info("Catalog indexes already managed (Flyway/DB); pg_trgm={}.", pgTrgmEnabled);
                return;
            }
        } catch (Exception ignored) {
            // fall through to idempotent DDL
        }

        ListStatements.apply(jdbcTemplate, pgTrgmEnabled);
    }

    public boolean isPgTrgmEnabled() {
        return pgTrgmEnabled;
    }

    private static final class ListStatements {
        private static void apply(JdbcTemplate jdbc, boolean trgm) {
            String[] ddl = {
                "ALTER TABLE products DROP CONSTRAINT IF EXISTS products_dietary_type_check",
                "ALTER TABLE products ADD CONSTRAINT products_dietary_type_check CHECK (dietary_type IN ('VEG', 'NON_VEG', 'EGG', 'VEGAN', 'NA'))",
                "CREATE INDEX IF NOT EXISTS idx_products_cat_slug ON products (category_slug)",
                "CREATE INDEX IF NOT EXISTS idx_products_subcat_slug ON products (sub_category_slug)",
                "CREATE INDEX IF NOT EXISTS idx_products_brand ON products (brand)",
                "CREATE INDEX IF NOT EXISTS idx_products_variant_group ON products (variant_group_id)",
                "CREATE INDEX IF NOT EXISTS idx_products_slug ON products (slug)",
                "CREATE INDEX IF NOT EXISTS idx_store_inv_store_sku ON store_inventory (store_id, sku)",
                "CREATE INDEX IF NOT EXISTS idx_batches_store_sku_exp ON inventory_batches (store_id, sku, expiry_date)"
            };
            for (String sql : ddl) {
                try {
                    jdbc.execute(sql);
                } catch (Exception ex) {
                    log.debug("Index creation deferred ({}): {}", sql, ex.getMessage());
                }
            }
            if (trgm) {
                try {
                    jdbc.execute("CREATE INDEX IF NOT EXISTS idx_products_name_trgm ON products USING gin (name gin_trgm_ops)");
                    jdbc.execute("CREATE INDEX IF NOT EXISTS idx_products_brand_trgm ON products USING gin (brand gin_trgm_ops)");
                    log.info("pg_trgm GIN trigram indexes active on products(name, brand).");
                } catch (Exception ex) {
                    log.warn("GIN trigram index creation skipped: {}", ex.getMessage());
                }
            }
        }
    }
}
