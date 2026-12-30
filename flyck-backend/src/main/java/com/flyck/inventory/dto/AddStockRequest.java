package com.flyck.inventory.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record AddStockRequest(
        @NotNull
        Long storeId,
        @NotBlank
        String sku,
        @NotBlank
        String productName,
        @NotNull
        @Min(1)
        Integer initialStock,
        @NotNull
        @Min(1)
        Integer reorderLevel,
        @NotNull
        @Min(1)
        Integer reorderQuantity
        ) {}
