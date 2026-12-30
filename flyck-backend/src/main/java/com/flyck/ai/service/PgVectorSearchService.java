package com.flyck.ai.service;

import java.util.List;
import java.util.Objects;
import java.util.Set;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.flyck.ai.dto.AiCommerceDtos.ProductMatchDto;
import com.flyck.catalog.entity.Product;
import com.flyck.catalog.repository.ProductRepository;

import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Service
@RequiredArgsConstructor
@Slf4j
public class PgVectorSearchService {

    public static final double SPONSORED_COSINE_BOOST = 0.08;

    private static final Set<String> NON_FOOD_CATEGORY_SLUGS = Set.of(
            "pet-care", "cleaning-essentials", "personal-care-and-grooming",
            "home-and-office", "baby-care", "pharma-and-wellness",
            "pooja-festive-and-essentials");

    private final JdbcTemplate jdbcTemplate;
    private final ProductRepository productRepo;
    private final EmbeddingService embeddingService;

    private volatile boolean pgVectorActive = false;

    @PostConstruct
    void initPgVector() {
        try {
            jdbcTemplate.execute("CREATE EXTENSION IF NOT EXISTS vector");
            jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS product_embeddings (
                    sku VARCHAR(128) PRIMARY KEY,
                    embedding vector(384) NOT NULL
                )
                """);
            pgVectorActive = true;
            syncAllProductEmbeddings();
            log.info("pgvector semantic search initialized (384-dim cosine similarity + {} sponsored boost).",
                    SPONSORED_COSINE_BOOST);
        } catch (Exception ex) {
            pgVectorActive = false;
            log.warn("pgvector initialization deferred ({}): will use in-memory cosine fallback.", ex.getMessage());
        }
    }

    public void syncAllProductEmbeddings() {
        if (!pgVectorActive) {
            return;
        }
        List<Product> allProducts = productRepo.findAll();
        if (allProducts.isEmpty()) {
            return;
        }
        String sql = """
                INSERT INTO product_embeddings (sku, embedding)
                VALUES (?, CAST(? AS vector))
                ON CONFLICT (sku) DO UPDATE SET embedding = EXCLUDED.embedding
                """;
        jdbcTemplate.batchUpdate(sql, allProducts, 200, (ps, p) -> {
            String vecLiteral = embeddingService.toPgVectorLiteral(embeddingService.embed(buildEmbeddingText(p)));
            ps.setString(1, p.getSku());
            ps.setString(2, vecLiteral);
        });
    }

    public void upsertProductEmbedding(Product p) {
        if (!pgVectorActive) {
            return;
        }
        String vecLiteral = embeddingService.toPgVectorLiteral(embeddingService.embed(buildEmbeddingText(p)));
        jdbcTemplate.update(
                """
                INSERT INTO product_embeddings (sku, embedding)
                VALUES (?, CAST(? AS vector))
                ON CONFLICT (sku) DO UPDATE SET embedding = EXCLUDED.embedding
                """,
                p.getSku(), vecLiteral);
    }

    /**
     * Hard SQL filters (store stock, dietary preference, allergen exclusion)
     * execute BEFORE pgvector cosine ranking. Sponsored items receive a bounded
     * +0.08 boost strictly after hard filters pass.
     */
    public List<ProductMatchDto> searchStoreProducts(
            Long storeId,
            String queryText,
            String dietaryPreference,
            String excludeAllergen,
            int limit) {
        return searchStoreProductsInternal(storeId, queryText, dietaryPreference, excludeAllergen, limit, false);
    }

    /**
     * Culinary-only vector search for Dish-to-Cart: excludes non-food departments
     * (pet care, cleaning, personal care, home & office, baby care, pharma, pooja)
     * strictly BEFORE similarity ranking and sponsored tie-breaking.
     */
    public List<ProductMatchDto> searchFoodProducts(
            Long storeId,
            String queryText,
            String dietaryPreference,
            String excludeAllergen,
            int limit) {
        return searchStoreProductsInternal(storeId, queryText, dietaryPreference, excludeAllergen, limit, true);
    }

    private List<ProductMatchDto> searchStoreProductsInternal(
            Long storeId,
            String queryText,
            String dietaryPreference,
            String excludeAllergen,
            int limit,
            boolean foodOnly) {
        String dietFilter = (dietaryPreference != null && !dietaryPreference.isBlank()
                && !"ALL".equalsIgnoreCase(dietaryPreference))
                ? dietaryPreference.trim().toUpperCase()
                : null;
        String allergenFilter = (excludeAllergen != null && !excludeAllergen.isBlank())
                ? escapeLike(excludeAllergen.trim())
                : null;
        int safeLimit = Math.max(1, Math.min(50, limit));

        if (!pgVectorActive) {
            return fallbackSearch(storeId, queryText, dietFilter, allergenFilter, safeLimit, foodOnly);
        }

        String vecLiteral = embeddingService.toPgVectorLiteral(embeddingService.embed(safe(queryText)));
        return jdbcTemplate.query(
                """
                SELECT p.sku, p.name, p.brand, p.category, p.unit, p.mrp, p.selling_price,
                       COALESCE(p.protein_grams, 0.0) AS protein_grams,
                       COALESCE(p.dietary_type, 'NA') AS dietary_type,
                       si.available_stock,
                       p.image_url,
                       COALESCE(p.is_sponsored, false) AS is_sponsored,
                       p.sponsor_tag,
                       (1.0 - (pe.embedding <=> CAST(? AS vector))) AS base_sim,
                       ((1.0 - (pe.embedding <=> CAST(? AS vector)))
                           + CASE WHEN COALESCE(p.is_sponsored, false)
                                  THEN CAST(? AS double precision)
                                  ELSE CAST(0.0 AS double precision)
                             END) AS final_score
                FROM products p
                JOIN store_inventory si ON si.sku = p.sku
                JOIN product_embeddings pe ON pe.sku = p.sku
                WHERE si.store_id = ?
                  AND si.available_stock > 0
                  AND (
                       CAST(? AS text) IS NULL
                       OR p.dietary_type = ?
                       OR p.dietary_type = 'NA'
                       OR (CAST(? AS text) = 'VEG' AND p.dietary_type = 'VEGAN')
                       OR (CAST(? AS text) = 'EGG' AND p.dietary_type IN ('VEG', 'VEGAN', 'EGG'))
                  )
                  AND (
                       CAST(? AS boolean) = false
                       OR COALESCE(p.category_slug, '') NOT IN (
                           'pet-care', 'cleaning-essentials', 'personal-care-and-grooming',
                           'home-and-office', 'baby-care', 'pharma-and-wellness',
                           'pooja-festive-and-essentials'
                       )
                  )
                  AND (CAST(? AS text) IS NULL OR COALESCE(p.allergens, '') NOT ILIKE ('%' || CAST(? AS text) || '%') ESCAPE '\\')
                ORDER BY final_score DESC, p.bestseller DESC
                LIMIT ?
                """,
                (rs, rowNum) -> new ProductMatchDto(
                        rs.getString("sku"),
                        rs.getString("name"),
                        rs.getString("brand"),
                        rs.getString("category"),
                        rs.getString("unit"),
                        rs.getBigDecimal("mrp"),
                        rs.getBigDecimal("selling_price"),
                        rs.getDouble("protein_grams"),
                        rs.getString("dietary_type"),
                        rs.getInt("available_stock"),
                        rs.getString("image_url"),
                        rs.getBoolean("is_sponsored"),
                        rs.getString("sponsor_tag"),
                        rs.getDouble("base_sim"),
                        rs.getDouble("final_score")
                ),
                vecLiteral, vecLiteral, SPONSORED_COSINE_BOOST, storeId,
                dietFilter, dietFilter, dietFilter, dietFilter,
                foodOnly,
                allergenFilter, allergenFilter,
                safeLimit
        );
    }

    private List<ProductMatchDto> fallbackSearch(
            Long storeId, String queryText, String dietFilter, String allergenFilter, int limit, boolean foodOnly) {
        float[] qVec = embeddingService.embed(safe(queryText));
        return jdbcTemplate.query(
                """
                SELECT p.sku, p.name, p.brand, p.category, p.category_slug, p.unit, p.mrp, p.selling_price,
                       COALESCE(p.protein_grams, 0.0) AS protein_grams,
                       COALESCE(p.dietary_type, 'NA') AS dietary_type,
                       si.available_stock,
                       p.image_url,
                       COALESCE(p.is_sponsored, false) AS is_sponsored,
                       p.sponsor_tag,
                       p.description
                FROM products p
                JOIN store_inventory si ON si.sku = p.sku
                WHERE si.store_id = ?
                  AND si.available_stock > 0
                  AND (
                       CAST(? AS text) IS NULL
                       OR p.dietary_type = ?
                       OR p.dietary_type = 'NA'
                       OR (CAST(? AS text) = 'VEG' AND p.dietary_type = 'VEGAN')
                       OR (CAST(? AS text) = 'EGG' AND p.dietary_type IN ('VEG', 'VEGAN', 'EGG'))
                  )
                  AND (
                       CAST(? AS boolean) = false
                       OR COALESCE(p.category_slug, '') NOT IN (
                           'pet-care', 'cleaning-essentials', 'personal-care-and-grooming',
                           'home-and-office', 'baby-care', 'pharma-and-wellness',
                           'pooja-festive-and-essentials'
                       )
                  )
                  AND (CAST(? AS text) IS NULL OR COALESCE(p.allergens, '') NOT ILIKE ('%' || CAST(? AS text) || '%') ESCAPE '\\')
                """,
                (rs, rowNum) -> {
                    String categorySlug = safe(rs.getString("category_slug"));
                    if (foodOnly && NON_FOOD_CATEGORY_SLUGS.contains(categorySlug)) {
                        return null;
                    }
                    String text = String.join(" ",
                            safe(rs.getString("name")),
                            safe(rs.getString("brand")),
                            safe(rs.getString("category")),
                            safe(rs.getString("description")));
                    double sim = cosine(qVec, embeddingService.embed(text));
                    boolean sponsored = rs.getBoolean("is_sponsored");
                    ProductMatchDto candidate = new ProductMatchDto(
                            rs.getString("sku"),
                            rs.getString("name"),
                            rs.getString("brand"),
                            rs.getString("category"),
                            rs.getString("unit"),
                            rs.getBigDecimal("mrp"),
                            rs.getBigDecimal("selling_price"),
                            rs.getDouble("protein_grams"),
                            rs.getString("dietary_type"),
                            rs.getInt("available_stock"),
                            rs.getString("image_url"),
                            sponsored,
                            rs.getString("sponsor_tag"),
                            sim,
                            sim
                    );
                    // Culinary (foodOnly) searches must pass the same lexical relevance gate
                    // used by Dish-to-Cart BEFORE any sponsored boost is applied.
                    if (foodOnly && !AiCommerceService.isIngredientRelevant(queryText, candidate)) {
                        return null;
                    }
                    return candidate;
                },
                storeId, dietFilter, dietFilter, dietFilter, dietFilter, foodOnly, allergenFilter, allergenFilter
        ).stream()
                .filter(Objects::nonNull)
                .map(candidate -> {
                    double boosted = candidate.baseSimilarity()
                            + (candidate.sponsored() ? SPONSORED_COSINE_BOOST : 0.0);
                    return new ProductMatchDto(
                            candidate.sku(), candidate.name(), candidate.brand(), candidate.category(),
                            candidate.unit(), candidate.mrp(), candidate.sellingPrice(),
                            candidate.proteinGrams(), candidate.dietaryType(), candidate.availableStock(),
                            candidate.imageUrl(), candidate.sponsored(), candidate.sponsorTag(),
                            candidate.baseSimilarity(), boosted);
                })
                .sorted((a, b) -> Double.compare(b.finalScore(), a.finalScore()))
                .limit(Math.max(1, limit))
                .toList();
    }

    private String buildEmbeddingText(Product p) {
        return String.join(" ",
                safe(p.getName()),
                safe(p.getBrand()),
                safe(p.getCategory()),
                safe(p.getSubCategory()),
                safe(p.getDescription()),
                safe(p.getUnit()),
                p.getDietaryType() != null ? p.getDietaryType().name() : "");
    }

    private double cosine(float[] a, float[] b) {
        double dot = 0.0;
        double normA = 0.0;
        double normB = 0.0;
        int len = Math.min(a.length, b.length);
        for (int i = 0; i < len; i++) {
            dot += a[i] * b[i];
            normA += a[i] * a[i];
            normB += b[i] * b[i];
        }
        double denom = Math.sqrt(normA) * Math.sqrt(normB);
        return denom == 0.0 ? 0.0 : dot / denom;
    }

    private String escapeLike(String raw) {
        return raw.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private String safe(String s) {
        return s == null ? "" : s;
    }
}
