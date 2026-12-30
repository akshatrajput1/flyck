package com.flyck.cart.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record AddToCartRequest(
        @NotNull
        Long storeId,
        @NotBlank
        String sku,
        @NotNull
        @Min(0)
        Integer quantity,
        Long batchId,
        String freshnessTag
        ) {
    public AddToCartRequest(Long storeId, String sku, Integer quantity) {
        this(storeId, sku, quantity, null, null);
    }
}
