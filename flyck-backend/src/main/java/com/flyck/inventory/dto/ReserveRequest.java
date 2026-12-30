package com.flyck.inventory.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record ReserveRequest(
        @NotBlank
        String orderReference,
        @NotNull
        Long storeId,
        @NotBlank
        String sku,
        @NotNull
        @Min(1)
        Integer quantity,
        Long batchId
        ) {
    public ReserveRequest(String orderReference, Long storeId, String sku, Integer quantity) {
        this(orderReference, storeId, sku, quantity, null);
    }
}
