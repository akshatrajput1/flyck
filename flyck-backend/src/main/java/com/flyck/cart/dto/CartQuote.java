package com.flyck.cart.dto;

import java.math.BigDecimal;
import java.util.List;

public record CartQuote(
        String quoteId,
        Long customerId,
        Long storeId,
        List<QuotedItem> items,
        BigDecimal itemTotal,
        BigDecimal taxIncludedAmount,
        BigDecimal mrpSavings,
        BigDecimal deliveryFee,
        BigDecimal handlingFee,
        BigDecimal smallCartFee,
        BigDecimal surgeFee,
        BigDecimal discountAmount,
        String appliedCoupon,
        String bestPerkApplied,
        BigDecimal riderTip,
        BigDecimal grandTotal,
        String createdAtIso,
        String expiresAtIso,
        String softLockExpiresAtIso
        ) {
    public record QuotedItem(
            String sku,
            String productName,
            String unit,
            int quantity,
            BigDecimal unitPrice,
            BigDecimal lineTotal,
            Long batchId,
            String freshnessTag
            ) {}
}
