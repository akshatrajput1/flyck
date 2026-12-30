package com.flyck.order.dto;

import java.math.BigDecimal;

import com.flyck.order.entity.Order.PaymentMethod;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record CheckoutRequest(
        @NotBlank
        @Size(max = 300)
        String deliveryAddress,
        @NotNull
        @DecimalMin("-90.0")
        @DecimalMax("90.0")
        Double deliveryLat,
        @NotNull
        @DecimalMin("-180.0")
        @DecimalMax("180.0")
        Double deliveryLng,
        @NotNull
        PaymentMethod paymentMethod,
        @Size(max = 32)
        String couponCode,
        @DecimalMin("0.00")
        @DecimalMax("1000.00")
        BigDecimal riderTip,
        @Size(max = 250)
        String deliveryInstructions,
        @Size(max = 64)
        String quoteId
        ) {
    public CheckoutRequest(
            String deliveryAddress,
            Double deliveryLat,
            Double deliveryLng,
            PaymentMethod paymentMethod,
            String couponCode,
            BigDecimal riderTip,
            String deliveryInstructions) {
        this(deliveryAddress, deliveryLat, deliveryLng, paymentMethod, couponCode, riderTip, deliveryInstructions, null);
    }
}
