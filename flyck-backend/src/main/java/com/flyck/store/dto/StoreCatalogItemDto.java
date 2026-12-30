package com.flyck.store.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import com.flyck.catalog.entity.Product.DietaryType;

public record StoreCatalogItemDto(
        Long storeId,
        String sku,
        String name,
        String brand,
        String description,
        String category,
        String unit,
        BigDecimal mrp,
        BigDecimal sellingPrice,
        int discountPercent,
        DietaryType dietaryType,
        boolean bestseller,
        String binLocation,
        Integer availableStock,
        boolean inStock,
        String imageUrl,
        BigDecimal gstRate,
        double proteinGrams,
        int calories,
        String allergens,
        boolean sponsored,
        String sponsorTag,
        List<BatchOptionDto> batches
        ) {
    public record BatchOptionDto(
            Long batchId,
            String batchCode,
            LocalDate expiryDate,
            String ripenessTag,
            String freshnessTag,
            Integer availableQuantity,
            Integer clearanceDiscountPct,
            BigDecimal clearancePrice
            ) {}
}
