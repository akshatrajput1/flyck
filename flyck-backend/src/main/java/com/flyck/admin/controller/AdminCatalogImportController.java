package com.flyck.admin.controller;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.flyck.ai.service.PgVectorSearchService;
import com.flyck.catalog.entity.Product;
import com.flyck.catalog.entity.Product.DietaryType;
import com.flyck.inventory.dto.AddStockRequest;
import com.flyck.inventory.service.InventoryService;
import com.flyck.store.service.StoreCatalogService;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/v1/admin/catalog")
@RequiredArgsConstructor
public class AdminCatalogImportController {

    private final StoreCatalogService catalogService;
    private final InventoryService inventoryService;
    private final PgVectorSearchService vectorSearchService;
    private final StringRedisTemplate redisTemplate;

    public record BulkSkuItem(
            @NotBlank @Size(max = 64) @Pattern(regexp = "^[A-Za-z0-9_-]+$") String sku,
            @NotBlank @Size(max = 180) String name,
            @Size(max = 100) String brand,
            @Size(max = 100) String category,
            @Size(max = 100) String subCategory,
            @Size(max = 60) String unit,
            @Size(max = 64) String variantGroupId,
            @Size(max = 32) String gtinBarcode,
            @NotNull @DecimalMin("0.01") BigDecimal mrp,
            @NotNull @DecimalMin("0.01") BigDecimal sellingPrice,
            @DecimalMin("0.00") @DecimalMax("28.00") BigDecimal gstRate,
            DietaryType dietaryType,
            @DecimalMin("0.0") @DecimalMax("1000.0") Double proteinGrams,
            @Min(0) Integer calories,
            @Size(max = 250) String allergens,
            @Size(max = 512)
            @Pattern(regexp = "^(https://|/catalog/|/api/v1/media/files/catalog/).*$",
                    message = "imageUrl must be an https:// URL or a /catalog/ path")
            String imageUrl,
            @Pattern(regexp = "^(DEMO_SEED|OPEN_FOOD_FACTS|ADMIN_IMPORT)$",
                    message = "dataSource must be DEMO_SEED, OPEN_FOOD_FACTS, or ADMIN_IMPORT")
            String dataSource,
            Long storeId,
            @Min(0) Integer initialStock
            ) {}

    public record BulkImportRequest(
            @NotEmpty @Size(max = 500) List<@Valid BulkSkuItem> items
            ) {}

    @PostMapping("/import")
    @Transactional
    public Map<String, Object> bulkImport(@Valid @RequestBody BulkImportRequest req) {
        int imported = 0;
        List<String> updatedSkus = new ArrayList<>();
        for (BulkSkuItem item : req.items()) {
            String cat = item.category() != null && !item.category().isBlank() ? item.category().trim() : "General Essentials";
            String subCat = item.subCategory() != null && !item.subCategory().isBlank() ? item.subCategory().trim() : cat;
            Product p = catalogService.createOrUpdateProduct(Product.builder()
                    .sku(item.sku().trim().toUpperCase())
                    .name(item.name().trim())
                    .brand(item.brand())
                    .category(cat)
                    .categorySlug(Product.toSlug(cat))
                    .subCategory(subCat)
                    .subCategorySlug(Product.toSlug(subCat))
                    .unit(item.unit() != null && !item.unit().isBlank() ? item.unit().trim() : "1 unit")
                    .variantGroupId(item.variantGroupId())
                    .gtinBarcode(item.gtinBarcode())
                    .mrp(item.mrp())
                    .sellingPrice(item.sellingPrice())
                    .gstRate(item.gstRate() != null ? item.gstRate() : new BigDecimal("5.00"))
                    .dietaryType(item.dietaryType() != null ? item.dietaryType() : DietaryType.NA)
                    .proteinGrams(item.proteinGrams() != null ? item.proteinGrams() : 0.0)
                    .calories(item.calories() != null ? item.calories() : 0)
                    .allergens(item.allergens() != null ? item.allergens() : "")
                    .imageUrl(item.imageUrl())
                    .dataSource(item.dataSource() != null && !item.dataSource().isBlank() ? item.dataSource() : "ADMIN_IMPORT")
                    .build());
            vectorSearchService.upsertProductEmbedding(p);
            if (item.storeId() != null && item.initialStock() != null && item.initialStock() > 0) {
                inventoryService.addOrRestockItem(new AddStockRequest(
                        item.storeId(), p.getSku(), p.getName(), item.initialStock(), 5, 20
                ));
                try {
                    redisTemplate.delete("catalog:categories:" + item.storeId());
                } catch (Exception ignored) {
                    // cache optional
                }
            }
            updatedSkus.add(p.getSku());
            imported++;
        }
        return Map.of(
                "importedCount", imported,
                "skus", updatedSkus
        );
    }
}
