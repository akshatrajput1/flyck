package com.flyck.order.dto;

import java.math.BigDecimal;
import java.util.List;

import com.flyck.order.entity.OrderItem.PickItemStatus;
import com.flyck.store.dto.StoreCatalogItemDto;

public record PickerManifestItemDto(
        Long itemId,
        String sku,
        String productName,
        String unit,
        int quantity,
        BigDecimal unitPrice,
        BigDecimal lineTotal,
        String binLocation,
        PickItemStatus pickStatus,
        String substitutedSku,
        String substitutedProductName,
        Long batchId,
        String freshnessTag,
        String expectedBatchCode,
        String verifiedBatchCode,
        boolean batchVerified,
        List<StoreCatalogItemDto> suggestedSubstitutes
        ) {}
