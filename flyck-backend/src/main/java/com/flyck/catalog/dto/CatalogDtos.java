package com.flyck.catalog.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import com.flyck.store.dto.StoreCatalogItemDto.BatchOptionDto;

public final class CatalogDtos {

    private CatalogDtos() {}

    public record SubCategoryDto(
            String name,
            String slug,
            long skuCount
            ) {}

    public record CategoryDepartmentDto(
            String name,
            String slug,
            String imageUrl,
            long skuCount,
            List<SubCategoryDto> subCategories
            ) {}

    public record VariantOptionDto(
            Long id,
            String sku,
            String slug,
            String unit,
            String unitPriceLabel,
            BigDecimal mrp,
            BigDecimal sellingPrice,
            int discountPercent,
            int availableStock,
            Integer clearanceDiscountPct,
            BigDecimal clearancePrice
            ) {}

    public record CatalogProductCardDto(
            Long id,
            Long storeId,
            String sku,
            String slug,
            String name,
            String brand,
            String category,
            String categorySlug,
            String subCategory,
            String subCategorySlug,
            String variantGroupId,
            String unit,
            String packSizeDisplay,
            BigDecimal unitValue,
            String unitLabel,
            String unitPriceLabel,
            String shortHighlight,
            BigDecimal mrp,
            BigDecimal sellingPrice,
            int discountPercent,
            String dietaryType,
            double proteinGrams,
            int calories,
            String allergens,
            boolean sponsored,
            String sponsorTag,
            boolean bestseller,
            int availableStock,
            boolean inStock,
            String imageKey,
            String imageUrl,
            String imageSource,
            String imageLicense,
            String imageAttribution,
            String restockStatus,
            LocalDateTime expectedRestockEta,
            boolean notifySubscribed,
            List<VariantOptionDto> variants,
            List<BatchOptionDto> batches,
            Integer clearanceDiscountPct,
            BigDecimal clearancePrice,
            String preferredVariantSku
            ) {}

    public record PagedCatalogResponse(
            List<CatalogProductCardDto> content,
            int page,
            int size,
            long totalElements,
            int totalPages,
            boolean hasNext,
            List<String> availableBrands
            ) {}

    public record SuggestSkuDto(
            Long id,
            String sku,
            String slug,
            String name,
            String brand,
            String category,
            String categorySlug,
            String unit,
            String packSizeDisplay,
            BigDecimal mrp,
            BigDecimal sellingPrice,
            int availableStock,
            String imageKey,
            String imageUrl
            ) {}

    public record SuggestCategoryDto(
            String name,
            String slug,
            String parentCategory,
            String parentSlug
            ) {}

    public record CatalogSuggestResponse(
            String query,
            List<SuggestCategoryDto> categories,
            List<String> brands,
            List<SuggestSkuDto> products
            ) {}

    public record ProductDetailResponse(
            CatalogProductCardDto product,
            String description,
            BigDecimal gstRate,
            double carbsGrams,
            double fatGrams,
            String ingredients,
            String nutritionInfo,
            String shelfLife,
            String storageInfo,
            String countryOfOrigin,
            String dataSource,
            List<CatalogProductCardDto> substitutes
            ) {}
}
