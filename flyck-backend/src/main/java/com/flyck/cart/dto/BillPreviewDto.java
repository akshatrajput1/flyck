package com.flyck.cart.dto;

import java.math.BigDecimal;

public record BillPreviewDto(
        int totalUnits,
        BigDecimal itemTotal,
        BigDecimal taxIncludedAmount,
        BigDecimal mrpSavings,
        BigDecimal deliveryFee,
        BigDecimal freeDeliveryThreshold,
        BigDecimal amountForFreeDelivery,
        BigDecimal handlingFee,
        BigDecimal smallCartFee,
        BigDecimal surgeFee,
        String surgeReason,
        BigDecimal discountAmount,
        String appliedCoupon,
        String couponMessage,
        String bestPerkApplied,
        BigDecimal riderTip,
        BigDecimal grandTotal
        ) {}
