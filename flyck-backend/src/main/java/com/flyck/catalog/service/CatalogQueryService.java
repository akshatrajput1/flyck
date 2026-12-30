package com.flyck.catalog.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.flyck.catalog.dto.CatalogDtos.CatalogProductCardDto;
import com.flyck.catalog.dto.CatalogDtos.CatalogSuggestResponse;
import com.flyck.catalog.dto.CatalogDtos.CategoryDepartmentDto;
import com.flyck.catalog.dto.CatalogDtos.PagedCatalogResponse;
import com.flyck.catalog.dto.CatalogDtos.ProductDetailResponse;
import com.flyck.catalog.dto.CatalogDtos.SubCategoryDto;
import com.flyck.catalog.dto.CatalogDtos.SuggestCategoryDto;
import com.flyck.catalog.dto.CatalogDtos.SuggestSkuDto;
import com.flyck.catalog.dto.CatalogDtos.VariantOptionDto;
import com.flyck.inventory.entity.InventoryBatch;
import com.flyck.inventory.entity.PurchaseOrder;
import com.flyck.inventory.entity.RestockSubscription;
import com.flyck.inventory.repository.InventoryBatchRepository;
import com.flyck.inventory.repository.PurchaseOrderRepository;
import com.flyck.inventory.repository.RestockSubscriptionRepository;
import com.flyck.store.dto.StoreCatalogItemDto.BatchOptionDto;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class CatalogQueryService {

    private static final int MAX_PAGE_SIZE = 48;
    private static final Duration CATEGORY_CACHE_TTL = Duration.ofMinutes(5);

    private final JdbcTemplate jdbcTemplate;
    private final InventoryBatchRepository batchRepo;
    private final PurchaseOrderRepository poRepo;
    private final RestockSubscriptionRepository restockSubRepo;
    private final CatalogDatabaseInitializer dbInit;
    private final StringRedisTemplate redisTemplate;
    private final Gson gson = new Gson();

    public List<CategoryDepartmentDto> getCategoryTree(Long storeId) {
        long sid = storeId != null ? storeId : 1L;
        String cacheKey = "catalog:categories:" + sid;
        try {
            String cached = redisTemplate.opsForValue().get(cacheKey);
            if (cached != null && !cached.isBlank()) {
                List<CategoryDepartmentDto> parsed = gson.fromJson(
                        cached, new TypeToken<List<CategoryDepartmentDto>>() {}.getType());
                if (parsed != null && !parsed.isEmpty()) {
                    return parsed;
                }
            }
        } catch (Exception ignored) {
            // cache optional
        }

        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                """
                SELECT p.category,
                       COALESCE(p.category_slug, LOWER(REGEXP_REPLACE(p.category, '[^a-zA-Z0-9]+', '-', 'g'))) AS category_slug,
                       COALESCE(p.sub_category, p.category) AS sub_category,
                       COALESCE(p.sub_category_slug, COALESCE(p.category_slug, LOWER(REGEXP_REPLACE(p.category, '[^a-zA-Z0-9]+', '-', 'g')))) AS sub_category_slug,
                       MIN(p.image_url) AS image_url,
                       COUNT(*) AS sku_count
                FROM products p
                JOIN store_inventory si ON si.sku = p.sku
                WHERE si.store_id = ? AND COALESCE(p.active, true) = true
                GROUP BY p.category, p.category_slug, p.sub_category, p.sub_category_slug
                ORDER BY p.category ASC, sub_category ASC
                """,
                sid);

        Map<String, DeptBuilder> deptMap = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            String catName = String.valueOf(r.get("category"));
            String catSlug = String.valueOf(r.get("category_slug"));
            String subName = String.valueOf(r.get("sub_category"));
            String subSlug = String.valueOf(r.get("sub_category_slug"));
            String rawImg = r.get("image_url") != null ? String.valueOf(r.get("image_url")) : null;
            String imageUrl = (rawImg != null && !rawImg.isBlank() && !"/products/categories/default.webp".equals(rawImg.trim()))
                    ? rawImg.trim()
                    : "/catalog/dept-" + catSlug + ".svg";
            long count = ((Number) r.get("sku_count")).longValue();

            DeptBuilder builder = deptMap.computeIfAbsent(catSlug, k -> new DeptBuilder(catName, catSlug, imageUrl));
            builder.total += count;
            builder.subs.add(new SubCategoryDto(subName, subSlug, count));
        }

        List<CategoryDepartmentDto> result = deptMap.values().stream()
                .map(b -> new CategoryDepartmentDto(b.name, b.slug, b.imageUrl, b.total, b.subs))
                .toList();

        try {
            if (!result.isEmpty()) {
                redisTemplate.opsForValue().set(cacheKey, gson.toJson(result), CATEGORY_CACHE_TTL);
            }
        } catch (Exception ignored) {
            // cache optional
        }
        return result;
    }

    public PagedCatalogResponse queryProducts(
            Long storeId,
            int page,
            int size,
            String category,
            String subCategory,
            String brand,
            String dietary,
            Boolean inStock,
            Boolean hasDiscount,
            Boolean highProtein,
            BigDecimal priceMin,
            BigDecimal priceMax,
            String sort,
            String q) {
        long sid = storeId != null ? storeId : 1L;
        int safePage = Math.max(0, Math.min(10_000, page));
        int safeSize = Math.min(MAX_PAGE_SIZE, Math.max(1, size));

        StringBuilder where = new StringBuilder(" WHERE si.store_id = ? AND COALESCE(p.active, true) = true ");
        List<Object> params = new ArrayList<>();
        params.add(sid);

        if (category != null && !category.isBlank() && !"ALL".equalsIgnoreCase(category.trim())) {
            String c = category.trim();
            where.append(" AND (LOWER(p.category_slug) = LOWER(?) OR LOWER(p.category) = LOWER(?)) ");
            params.add(c);
            params.add(c);
        }
        if (subCategory != null && !subCategory.isBlank() && !"ALL".equalsIgnoreCase(subCategory.trim())) {
            String sc = subCategory.trim();
            where.append(" AND (LOWER(p.sub_category_slug) = LOWER(?) OR LOWER(p.sub_category) = LOWER(?)) ");
            params.add(sc);
            params.add(sc);
        }
        if (brand != null && !brand.isBlank() && !"ALL".equalsIgnoreCase(brand.trim())) {
            where.append(" AND LOWER(p.brand) = LOWER(?) ");
            params.add(brand.trim());
        }
        if (dietary != null && !dietary.isBlank() && !"ALL".equalsIgnoreCase(dietary.trim())) {
            String d = dietary.trim().toUpperCase(Locale.ROOT);
            if ("VEG".equals(d)) {
                where.append(" AND p.dietary_type IN ('VEG', 'VEGAN') ");
            } else {
                where.append(" AND p.dietary_type = ? ");
                params.add(d);
            }
        }
        if (Boolean.TRUE.equals(inStock)) {
            where.append(" AND si.available_stock > 0 ");
        }
        if (Boolean.TRUE.equals(hasDiscount)) {
            where.append(" AND p.mrp > p.selling_price ");
        }
        if (Boolean.TRUE.equals(highProtein)) {
            where.append(" AND COALESCE(p.protein_grams, 0) >= 15.0 ");
        }
        if (priceMin != null) {
            where.append(" AND p.selling_price >= ? ");
            params.add(priceMin);
        }
        if (priceMax != null) {
            where.append(" AND p.selling_price <= ? ");
            params.add(priceMax);
        }
        PackSizeQueryParser.ParsedQuery parsedQuery = PackSizeQueryParser.parse(q);
        if (q != null && !q.isBlank()) {
            if (parsedQuery.hasPackHint()) {
                String cleaned = parsedQuery.cleanedQuery();
                if (cleaned != null && !cleaned.isBlank()) {
                    String like = "%" + escapeLike(cleaned) + "%";
                    where.append(" AND (p.name ILIKE ? ESCAPE '\\' OR COALESCE(p.brand,'') ILIKE ? ESCAPE '\\' OR p.category ILIKE ? ESCAPE '\\' OR COALESCE(p.sub_category,'') ILIKE ? ESCAPE '\\' OR p.sku ILIKE ? ESCAPE '\\') ");
                    params.add(like);
                    params.add(like);
                    params.add(like);
                    params.add(like);
                    params.add(like);
                } else {
                    String rawLike = "%" + escapeLike(q.trim()) + "%";
                    where.append(" AND (COALESCE(p.pack_size_display,'') ILIKE ? ESCAPE '\\' OR COALESCE(p.unit,'') ILIKE ? ESCAPE '\\' OR p.name ILIKE ? ESCAPE '\\' OR p.sku ILIKE ? ESCAPE '\\') ");
                    params.add(rawLike);
                    params.add(rawLike);
                    params.add(rawLike);
                    params.add(rawLike);
                }
            } else {
                String like = "%" + escapeLike(q.trim()) + "%";
                where.append(" AND (p.name ILIKE ? ESCAPE '\\' OR COALESCE(p.brand,'') ILIKE ? ESCAPE '\\' OR p.category ILIKE ? ESCAPE '\\' OR COALESCE(p.sub_category,'') ILIKE ? ESCAPE '\\' OR p.sku ILIKE ? ESCAPE '\\') ");
                params.add(like);
                params.add(like);
                params.add(like);
                params.add(like);
                params.add(like);
            }
        }

        String fromSql = " FROM products p JOIN store_inventory si ON si.sku = p.sku " + where;

        // Deduplicate by variant_group_id so pack-size siblings never render as duplicate cards
        // in browse/search grids; each card exposes all sibling variants inside its selector dropdown.
        String rankOrder = switch (sort != null ? sort.toLowerCase(Locale.ROOT) : "relevance") {
            case "price_asc" -> " p.selling_price ASC, p.id ASC ";
            case "price_desc" -> " p.selling_price DESC, p.id ASC ";
            case "discount_desc" -> " CASE WHEN p.mrp > 0 THEN ((p.mrp - p.selling_price) / p.mrp) ELSE 0 END DESC, p.bestseller DESC, p.id ASC ";
            case "protein_per_rupee" -> " (COALESCE(p.protein_grams, 0) / GREATEST(p.selling_price, 1)) DESC, p.selling_price ASC, p.id ASC ";
            default -> (parsedQuery.hasPackHint()
                    ? PackSizeQueryParser.sqlPackMatchExpression(parsedQuery) + " ASC, "
                    : "")
                    + " (si.available_stock > 0) DESC, p.bestseller DESC, p.is_sponsored DESC, p.id ASC ";
        };

        Long totalCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(DISTINCT COALESCE(NULLIF(p.variant_group_id, ''), p.sku)) " + fromSql,
                Long.class,
                params.toArray()
        );
        long totalElements = totalCount != null ? totalCount : 0L;
        int totalPages = (int) Math.ceil((double) totalElements / safeSize);

        String outerOrderBy = switch (sort != null ? sort.toLowerCase(Locale.ROOT) : "relevance") {
            case "price_asc" -> " ORDER BY r.selling_price ASC, r.id ASC ";
            case "price_desc" -> " ORDER BY r.selling_price DESC, r.id ASC ";
            case "discount_desc" -> " ORDER BY CASE WHEN r.mrp > 0 THEN ((r.mrp - r.selling_price) / r.mrp) ELSE 0 END DESC, r.bestseller DESC, r.id ASC ";
            case "protein_per_rupee" -> " ORDER BY (r.protein_grams / GREATEST(r.selling_price, 1)) DESC, r.selling_price ASC, r.id ASC ";
            default -> " ORDER BY (r.available_stock > 0) DESC, r.bestseller DESC, r.is_sponsored DESC, r.id ASC ";
        };

        List<Object> pageParams = new ArrayList<>(params);
        pageParams.add(safeSize);
        pageParams.add(safePage * safeSize);

        List<RawProductRow> rawRows = jdbcTemplate.query(
                """
                WITH ranked AS (
                    SELECT p.id, p.sku, p.slug, p.name, p.brand, p.category, p.category_slug,
                           p.sub_category, p.sub_category_slug, p.variant_group_id, p.unit,
                           p.pack_size_display, p.unit_value, p.unit_label, p.unit_price_label,
                           p.short_highlight, p.mrp, p.selling_price, p.dietary_type,
                           COALESCE(p.protein_grams, 0.0) AS protein_grams,
                           COALESCE(p.calories, 0) AS calories,
                           COALESCE(p.allergens, '') AS allergens,
                           COALESCE(p.is_sponsored, false) AS is_sponsored,
                           p.sponsor_tag,
                           COALESCE(p.bestseller, false) AS bestseller,
                           si.available_stock,
                           p.image_key, p.image_url, p.image_source, p.image_license, p.image_attribution,
                           ROW_NUMBER() OVER (
                               PARTITION BY COALESCE(NULLIF(p.variant_group_id, ''), p.sku)
                               ORDER BY
                """ + rankOrder + """
                           ) AS rn
                """ + fromSql + """
                )
                SELECT r.* FROM ranked r
                WHERE r.rn = 1
                """ + outerOrderBy + " LIMIT ? OFFSET ? ",
                (rs, rowNum) -> mapRawRow(rs),
                pageParams.toArray()
        );

        List<CatalogProductCardDto> cards = hydrateCards(sid, rawRows, parsedQuery);

        List<String> brands = jdbcTemplate.queryForList(
                "SELECT DISTINCT p.brand " + fromSql + " AND p.brand IS NOT NULL ORDER BY p.brand ASC LIMIT 30",
                String.class,
                params.toArray()
        );

        return new PagedCatalogResponse(
                cards,
                safePage,
                safeSize,
                totalElements,
                totalPages,
                (safePage + 1) < totalPages,
                brands
        );
    }

    public CatalogSuggestResponse suggest(Long storeId, String q) {
        long sid = storeId != null ? storeId : 1L;
        String query = q == null ? "" : q.trim();
        if (query.isEmpty()) {
            return new CatalogSuggestResponse("", List.of(), List.of(), List.of());
        }
        String like = "%" + escapeLike(query) + "%";

        List<SuggestCategoryDto> cats = jdbcTemplate.query(
                """
                SELECT DISTINCT COALESCE(p.sub_category, p.category) AS name,
                       COALESCE(p.sub_category_slug, p.category_slug) AS slug,
                       p.category AS parent_category,
                       p.category_slug AS parent_slug
                FROM products p
                WHERE COALESCE(p.active, true) = true
                  AND (p.category ILIKE ? ESCAPE '\\' OR COALESCE(p.sub_category, '') ILIKE ? ESCAPE '\\')
                LIMIT 6
                """,
                (rs, rowNum) -> new SuggestCategoryDto(
                        rs.getString("name"),
                        rs.getString("slug"),
                        rs.getString("parent_category"),
                        rs.getString("parent_slug")
                ),
                like, like
        );

        List<String> brands = jdbcTemplate.queryForList(
                """
                SELECT DISTINCT p.brand
                FROM products p
                WHERE COALESCE(p.active, true) = true AND p.brand ILIKE ? ESCAPE '\\'
                ORDER BY p.brand ASC
                LIMIT 6
                """,
                String.class,
                like
        );

        String skuSql = dbInit.isPgTrgmEnabled()
                ? """
                  SELECT p.id, p.sku, p.slug, p.name, p.brand, p.category, p.category_slug,
                         p.unit, p.pack_size_display, p.mrp, p.selling_price, si.available_stock,
                         p.image_key, p.image_url
                  FROM products p
                  JOIN store_inventory si ON si.sku = p.sku
                  WHERE si.store_id = ? AND COALESCE(p.active, true) = true
                    AND (p.name ILIKE ? ESCAPE '\\' OR COALESCE(p.brand,'') ILIKE ? ESCAPE '\\' OR p.name % ?)
                  ORDER BY GREATEST(similarity(p.name, ?), similarity(COALESCE(p.brand,''), ?)) DESC,
                           (si.available_stock > 0) DESC, p.bestseller DESC
                  LIMIT 8
                  """
                : """
                  SELECT p.id, p.sku, p.slug, p.name, p.brand, p.category, p.category_slug,
                         p.unit, p.pack_size_display, p.mrp, p.selling_price, si.available_stock,
                         p.image_key, p.image_url
                  FROM products p
                  JOIN store_inventory si ON si.sku = p.sku
                  WHERE si.store_id = ? AND COALESCE(p.active, true) = true
                    AND (p.name ILIKE ? ESCAPE '\\' OR COALESCE(p.brand,'') ILIKE ? ESCAPE '\\')
                  ORDER BY (si.available_stock > 0) DESC, p.bestseller DESC
                  LIMIT 8
                  """;

        Object[] skuParams = dbInit.isPgTrgmEnabled()
                ? new Object[]{sid, like, like, query, query, query}
                : new Object[]{sid, like, like};

        List<SuggestSkuDto> skus = jdbcTemplate.query(
                skuSql,
                (rs, rowNum) -> new SuggestSkuDto(
                        rs.getLong("id"),
                        rs.getString("sku"),
                        rs.getString("slug"),
                        rs.getString("name"),
                        rs.getString("brand"),
                        rs.getString("category"),
                        rs.getString("category_slug"),
                        rs.getString("unit"),
                        rs.getString("pack_size_display"),
                        rs.getBigDecimal("mrp"),
                        rs.getBigDecimal("selling_price"),
                        rs.getInt("available_stock"),
                        rs.getString("image_key"),
                        sanitizeImageUrl(rs.getString("image_url"))
                ),
                skuParams
        );

        return new CatalogSuggestResponse(query, cats, brands, skus);
    }

    public ProductDetailResponse getProductDetail(Long storeId, String slugOrId) {
        long sid = storeId != null ? storeId : 1L;
        Long numericId = null;
        try {
            numericId = Long.parseLong(slugOrId);
        } catch (NumberFormatException ignored) {
            // slug or sku lookup
        }

        List<Map<String, Object>> found = jdbcTemplate.queryForList(
                """
                SELECT p.id, p.sku, p.slug, p.name, p.brand, p.description, p.category, p.category_slug,
                       p.sub_category, p.sub_category_slug, p.variant_group_id, p.unit,
                       p.pack_size_display, p.unit_value, p.unit_label, p.unit_price_label,
                       p.short_highlight, p.mrp, p.selling_price, p.gst_rate, p.dietary_type,
                       COALESCE(p.protein_grams, 0.0) AS protein_grams,
                       COALESCE(p.carbs_grams, 0.0) AS carbs_grams,
                       COALESCE(p.fat_grams, 0.0) AS fat_grams,
                       COALESCE(p.calories, 0) AS calories,
                       COALESCE(p.allergens, '') AS allergens,
                       COALESCE(p.is_sponsored, false) AS is_sponsored,
                       p.sponsor_tag,
                       COALESCE(p.bestseller, false) AS bestseller,
                       si.available_stock,
                       p.image_key, p.image_url, p.image_source, p.image_license, p.image_attribution,
                       p.ingredients, p.nutrition_info::text AS nutrition_info,
                       p.shelf_life, p.storage_info, p.country_of_origin, p.data_source
                FROM products p
                JOIN store_inventory si ON si.sku = p.sku
                WHERE si.store_id = ? AND (p.slug = ? OR p.sku = ? OR p.id = COALESCE(?, -1))
                LIMIT 1
                """,
                sid, slugOrId, slugOrId, numericId
        );

        if (found.isEmpty()) {
            throw new IllegalArgumentException("Product not found: " + slugOrId);
        }
        Map<String, Object> m = found.get(0);
        RawProductRow raw = new RawProductRow(
                ((Number) m.get("id")).longValue(),
                (String) m.get("sku"),
                (String) m.get("slug"),
                (String) m.get("name"),
                (String) m.get("brand"),
                (String) m.get("category"),
                (String) m.get("category_slug"),
                (String) m.get("sub_category"),
                (String) m.get("sub_category_slug"),
                (String) m.get("variant_group_id"),
                (String) m.get("unit"),
                (String) m.get("pack_size_display"),
                (BigDecimal) m.get("unit_value"),
                (String) m.get("unit_label"),
                (String) m.get("unit_price_label"),
                (String) m.get("short_highlight"),
                (BigDecimal) m.get("mrp"),
                (BigDecimal) m.get("selling_price"),
                (String) m.get("dietary_type"),
                ((Number) m.get("protein_grams")).doubleValue(),
                ((Number) m.get("calories")).intValue(),
                (String) m.get("allergens"),
                Boolean.TRUE.equals(m.get("is_sponsored")),
                (String) m.get("sponsor_tag"),
                Boolean.TRUE.equals(m.get("bestseller")),
                ((Number) m.get("available_stock")).intValue(),
                (String) m.get("image_key"),
                sanitizeImageUrl((String) m.get("image_url")),
                (String) m.get("image_source"),
                (String) m.get("image_license"),
                (String) m.get("image_attribution")
        );
        CatalogProductCardDto card = hydrateCards(sid, List.of(raw)).get(0);

        List<RawProductRow> subRows = jdbcTemplate.query(
                """
                SELECT p.id, p.sku, p.slug, p.name, p.brand, p.category, p.category_slug,
                       p.sub_category, p.sub_category_slug, p.variant_group_id, p.unit,
                       p.pack_size_display, p.unit_value, p.unit_label, p.unit_price_label,
                       p.short_highlight, p.mrp, p.selling_price, p.dietary_type,
                       COALESCE(p.protein_grams, 0.0) AS protein_grams,
                       COALESCE(p.calories, 0) AS calories,
                       COALESCE(p.allergens, '') AS allergens,
                       COALESCE(p.is_sponsored, false) AS is_sponsored,
                       p.sponsor_tag,
                       COALESCE(p.bestseller, false) AS bestseller,
                       si.available_stock,
                       p.image_key, p.image_url, p.image_source, p.image_license, p.image_attribution
                FROM products p
                JOIN store_inventory si ON si.sku = p.sku
                WHERE si.store_id = ? AND si.available_stock > 0
                  AND p.category_slug = ? AND p.sku <> ?
                ORDER BY (p.sub_category_slug = ?) DESC, p.bestseller DESC
                LIMIT 6
                """,
                (rs, rn) -> mapRawRow(rs),
                sid, raw.categorySlug(), raw.sku(), raw.subCategorySlug()
        );

        return new ProductDetailResponse(
                card,
                m.get("description") != null ? String.valueOf(m.get("description")) : "",
                m.get("gst_rate") != null ? (BigDecimal) m.get("gst_rate") : new BigDecimal("5.00"),
                ((Number) m.get("carbs_grams")).doubleValue(),
                ((Number) m.get("fat_grams")).doubleValue(),
                (String) m.get("ingredients"),
                (String) m.get("nutrition_info"),
                (String) m.get("shelf_life"),
                (String) m.get("storage_info"),
                (String) m.get("country_of_origin"),
                (String) m.get("data_source"),
                hydrateCards(sid, subRows)
        );
    }

    private List<CatalogProductCardDto> hydrateCards(long storeId, List<RawProductRow> rawRows) {
        return hydrateCards(storeId, rawRows, null);
    }

    private List<CatalogProductCardDto> hydrateCards(
            long storeId,
            List<RawProductRow> rawRows,
            PackSizeQueryParser.ParsedQuery packHint) {
        if (rawRows.isEmpty()) {
            return List.of();
        }
        Set<String> skus = rawRows.stream().map(RawProductRow::sku).collect(Collectors.toSet());
        Set<String> variantGroupIds = rawRows.stream()
                .map(RawProductRow::variantGroupId)
                .filter(Objects::nonNull)
                .filter(s -> !s.isBlank())
                .collect(Collectors.toSet());

        Map<String, List<VariantRow>> variantRowsByGroup = new LinkedHashMap<>();
        if (!variantGroupIds.isEmpty()) {
            String placeholders = variantGroupIds.stream().map(g -> "?").collect(Collectors.joining(","));
            List<Object> vParams = new ArrayList<>();
            vParams.add(storeId);
            vParams.addAll(variantGroupIds);

            jdbcTemplate.query(
                    """
                    SELECT p.id, p.sku, p.slug, p.variant_group_id, p.unit, p.unit_price_label,
                           p.mrp, p.selling_price, si.available_stock,
                           p.unit_value, p.unit_label, p.pack_size_display
                    FROM products p
                    JOIN store_inventory si ON si.sku = p.sku
                    WHERE si.store_id = ? AND p.variant_group_id IN (""" + placeholders + ") ORDER BY p.selling_price ASC",
                    rs -> {
                        String vg = rs.getString("variant_group_id");
                        variantRowsByGroup.computeIfAbsent(vg, k -> new ArrayList<>())
                                .add(new VariantRow(
                                        rs.getLong("id"),
                                        rs.getString("sku"),
                                        rs.getString("slug"),
                                        vg,
                                        rs.getString("unit"),
                                        rs.getString("unit_price_label"),
                                        rs.getBigDecimal("mrp"),
                                        rs.getBigDecimal("selling_price"),
                                        rs.getInt("available_stock"),
                                        rs.getBigDecimal("unit_value"),
                                        rs.getString("unit_label"),
                                        rs.getString("pack_size_display")
                                ));
                    },
                    vParams.toArray()
            );
        }

        Set<String> allSkus = new java.util.HashSet<>(skus);
        variantRowsByGroup.values().forEach(list -> list.forEach(v -> allSkus.add(v.sku())));

        Map<String, List<InventoryBatch>> batchEntitiesBySku = batchRepo
                .findByStoreIdAndSkuInAndAvailableQuantityGreaterThanAndExpiryDateGreaterThanEqualOrderByExpiryDateAsc(
                        storeId, allSkus, 0, java.time.LocalDate.now())
                .stream()
                .collect(Collectors.groupingBy(InventoryBatch::getSku));

        Map<String, BigDecimal> priceBySku = new HashMap<>();
        for (RawProductRow r : rawRows) {
            if (r.sellingPrice() != null) {
                priceBySku.putIfAbsent(r.sku(), r.sellingPrice());
            }
        }
        variantRowsByGroup.values().forEach(list -> list.forEach(v -> {
            if (v.sell() != null) {
                priceBySku.putIfAbsent(v.sku(), v.sell());
            }
        }));

        Map<String, List<BatchOptionDto>> batchesBySku = new HashMap<>();
        for (Map.Entry<String, List<InventoryBatch>> e : batchEntitiesBySku.entrySet()) {
            BigDecimal basePrice = priceBySku.get(e.getKey());
            batchesBySku.put(e.getKey(), e.getValue().stream()
                    .map(b -> toBatchOption(b, basePrice))
                    .toList());
        }

        Map<String, List<VariantOptionDto>> variantsByGroup = new HashMap<>();
        Map<String, String> preferredVariantByGroup = new HashMap<>();
        for (Map.Entry<String, List<VariantRow>> e : variantRowsByGroup.entrySet()) {
            List<VariantOptionDto> dtos = new ArrayList<>();
            String preferredSku = null;
            for (VariantRow v : e.getValue()) {
                InventoryBatch earliestBatch = batchEntitiesBySku.getOrDefault(v.sku(), List.of()).stream()
                        .filter(b -> b.getExpiryDate() == null || !b.getExpiryDate().isBefore(java.time.LocalDate.now()))
                        .filter(b -> b.getAvailableQuantity() != null && b.getAvailableQuantity() > 0)
                        .findFirst()
                        .orElse(null);
                Integer pct = earliestBatch != null ? earliestBatch.effectiveClearancePct() : null;
                BigDecimal clearancePrice = (pct != null && v.sell() != null)
                        ? InventoryBatch.applyClearance(v.sell(), pct) : null;
                dtos.add(new VariantOptionDto(
                        v.id(), v.sku(), v.slug(), v.unit(), v.unitPriceLabel(),
                        v.mrp(), v.sell(), calcDiscount(v.mrp(), v.sell()), v.availableStock(),
                        pct, clearancePrice
                ));
                if (preferredSku == null && packHint != null && packHint.hasPackHint()
                        && PackSizeQueryParser.matchesPack(
                                v.unitValue(), v.unitLabel(), v.packSizeDisplay(),
                                packHint.packQuantity(), packHint.packUnit())) {
                    preferredSku = v.sku();
                }
            }
            variantsByGroup.put(e.getKey(), dtos);
            if (preferredSku != null) {
                preferredVariantByGroup.put(e.getKey(), preferredSku);
            }
        }

        Map<String, PurchaseOrder> openPoBySku = new HashMap<>();
        try {
            for (PurchaseOrder po : poRepo.findByStoreIdAndSkuInAndStatusIn(storeId, skus, PurchaseOrder.OPEN_STATUSES)) {
                openPoBySku.putIfAbsent(po.getSku(), po);
            }
        } catch (Exception ignored) {
            // enrichment optional
        }

        Set<String> subscribedSkus = new java.util.HashSet<>();
        Long currentUserId = resolveAuthenticatedUserId();
        if (currentUserId != null) {
            try {
                for (RestockSubscription sub : restockSubRepo
                        .findByUserIdAndStoreIdAndSkuInAndNotifiedFalse(currentUserId, storeId, skus)) {
                    subscribedSkus.add(sub.getSku());
                }
            } catch (Exception ignored) {
                // enrichment optional
            }
        }

        return rawRows.stream().map(r -> {
            PurchaseOrder openPo = openPoBySku.get(r.sku());
            String restockStatus = openPo != null ? openPo.getStatus().name() : null;
            LocalDateTime expectedEta = openPo != null ? openPo.getExpectedEta() : null;
            List<BatchOptionDto> cardBatches = batchesBySku.getOrDefault(r.sku(), List.of());
            Integer clearancePct = null;
            BigDecimal clearancePrice = null;
            for (BatchOptionDto bo : cardBatches) {
                if (bo.clearanceDiscountPct() != null) {
                    clearancePct = bo.clearanceDiscountPct();
                    clearancePrice = bo.clearancePrice();
                    break;
                }
            }
            String preferredVariantSku = r.variantGroupId() != null
                    ? preferredVariantByGroup.get(r.variantGroupId()) : null;
            return new CatalogProductCardDto(
                    r.id(),
                    storeId,
                    r.sku(),
                    r.slug(),
                    r.name(),
                    r.brand(),
                    r.category(),
                    r.categorySlug(),
                    r.subCategory(),
                    r.subCategorySlug(),
                    r.variantGroupId(),
                    r.unit(),
                    r.packSizeDisplay() != null && !r.packSizeDisplay().isBlank() ? r.packSizeDisplay() : r.unit(),
                    r.unitValue(),
                    r.unitLabel(),
                    r.unitPriceLabel(),
                    r.shortHighlight(),
                    r.mrp(),
                    r.sellingPrice(),
                    calcDiscount(r.mrp(), r.sellingPrice()),
                    r.dietaryType(),
                    r.proteinG(),
                    r.calories(),
                    r.allergens(),
                    r.sponsored(),
                    r.sponsorTag(),
                    r.bestseller(),
                    r.availableStock(),
                    r.availableStock() > 0,
                    r.imageKey(),
                    r.imageUrl(),
                    r.imageSource(),
                    r.imageLicense(),
                    r.imageAttribution(),
                    restockStatus,
                    expectedEta,
                    subscribedSkus.contains(r.sku()),
                    r.variantGroupId() != null ? variantsByGroup.getOrDefault(r.variantGroupId(), List.of()) : List.of(),
                    cardBatches,
                    clearancePct,
                    clearancePrice,
                    preferredVariantSku
            );
        }).toList();
    }

    private BatchOptionDto toBatchOption(InventoryBatch b, BigDecimal basePrice) {
        Integer pct = b.effectiveClearancePct();
        BigDecimal clearancePrice = (pct != null && basePrice != null)
                ? InventoryBatch.applyClearance(basePrice, pct) : null;
        return new BatchOptionDto(
                b.getId(), b.getBatchCode(), b.getExpiryDate(),
                b.getRipenessTag(), b.computeFreshnessLabel(), b.getAvailableQuantity(),
                pct, clearancePrice
        );
    }

    private Long resolveAuthenticatedUserId() {
        try {
            var attrs = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
            if (attrs instanceof org.springframework.web.context.request.ServletRequestAttributes sra) {
                Object uid = sra.getRequest().getAttribute("userId");
                if (uid instanceof Number n) {
                    return n.longValue();
                }
            }
        } catch (Exception ignored) {
            // no request context
        }
        return null;
    }

    private RawProductRow mapRawRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new RawProductRow(
                rs.getLong("id"),
                rs.getString("sku"),
                rs.getString("slug"),
                rs.getString("name"),
                rs.getString("brand"),
                rs.getString("category"),
                rs.getString("category_slug"),
                rs.getString("sub_category"),
                rs.getString("sub_category_slug"),
                rs.getString("variant_group_id"),
                rs.getString("unit"),
                rs.getString("pack_size_display"),
                rs.getBigDecimal("unit_value"),
                rs.getString("unit_label"),
                rs.getString("unit_price_label"),
                rs.getString("short_highlight"),
                rs.getBigDecimal("mrp"),
                rs.getBigDecimal("selling_price"),
                rs.getString("dietary_type"),
                rs.getDouble("protein_grams"),
                rs.getInt("calories"),
                rs.getString("allergens"),
                rs.getBoolean("is_sponsored"),
                rs.getString("sponsor_tag"),
                rs.getBoolean("bestseller"),
                rs.getInt("available_stock"),
                rs.getString("image_key"),
                sanitizeImageUrl(rs.getString("image_url")),
                rs.getString("image_source"),
                rs.getString("image_license"),
                rs.getString("image_attribution")
        );
    }

    private String sanitizeImageUrl(String raw) {
        if (raw == null || raw.isBlank() || "/products/categories/default.webp".equals(raw.trim())) {
            return null;
        }
        return raw.trim();
    }

    private String escapeLike(String raw) {
        return raw.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private int calcDiscount(BigDecimal mrp, BigDecimal sell) {
        if (mrp == null || sell == null || mrp.compareTo(BigDecimal.ZERO) <= 0 || mrp.compareTo(sell) <= 0) {
            return 0;
        }
        return mrp.subtract(sell).multiply(BigDecimal.valueOf(100))
                .divide(mrp, 0, RoundingMode.HALF_UP).intValue();
    }

    private static final class DeptBuilder {
        final String name;
        final String slug;
        final String imageUrl;
        long total = 0;
        final List<SubCategoryDto> subs = new ArrayList<>();

        DeptBuilder(String name, String slug, String imageUrl) {
            this.name = name;
            this.slug = slug;
            this.imageUrl = imageUrl;
        }
    }

    private record RawProductRow(
            Long id, String sku, String slug, String name, String brand,
            String category, String categorySlug, String subCategory, String subCategorySlug,
            String variantGroupId, String unit, String packSizeDisplay,
            BigDecimal unitValue, String unitLabel, String unitPriceLabel,
            String shortHighlight, BigDecimal mrp, BigDecimal sellingPrice, String dietaryType,
            double proteinG, int calories, String allergens,
            boolean sponsored, String sponsorTag, boolean bestseller,
            int availableStock, String imageKey, String imageUrl,
            String imageSource, String imageLicense, String imageAttribution) {}

    private record VariantRow(
            Long id, String sku, String slug, String variantGroupId,
            String unit, String unitPriceLabel, BigDecimal mrp, BigDecimal sell,
            int availableStock, BigDecimal unitValue, String unitLabel, String packSizeDisplay) {}
}
