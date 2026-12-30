package com.flyck.cart.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * Authoritative cart line-item response DTO returned by GET /api/v1/cart and POST /api/v1/cart/items.
 * Enriches CartItem with master product metadata so non-default variants and page reloads
 * never display raw SKU codes or ₹0 placeholders.
 */
public record CartItemDto(
        Long id,
        Long userId,
        Long storeId,
        String sku,
        Integer quantity,
        Long batchId,
        String freshnessTag,
        LocalDateTime updatedAt,
        String productName,
        String brand,
        String unit,
        String packSizeDisplay,
        BigDecimal unitPrice,
        BigDecimal mrp,
        String imageKey,
        String imageUrl,
        String categorySlug,
        Integer availableStock
        ) {}
