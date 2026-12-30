package com.flyck.order.dto;

import java.math.BigDecimal;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

public record PaymentWebhookRequest(
        @NotBlank
        String orderReference,
        @NotBlank
        String transactionId,
        @NotBlank
        @Pattern(regexp = "^(?i)(SUCCESS|FAILED)$", message = "Status must be SUCCESS or FAILED")
        String status,
        @NotNull
        @DecimalMin("0.01")
        BigDecimal amount
        ) {
    public PaymentWebhookRequest(String orderReference, String transactionId, String status) {
        this(orderReference, transactionId, status, null);
    }
}
