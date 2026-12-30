package com.flyck.sharedcart.dto;

import java.math.BigDecimal;
import java.util.List;

import com.flyck.cart.dto.CartQuote;

public final class SharedCartDtos {

    private SharedCartDtos() {}

    public record MemberInfo(
            Long userId,
            String name,
            boolean host
            ) {}

    public record SharedCartItem(
            String sku,
            String productName,
            String unit,
            BigDecimal unitPrice,
            int quantity,
            Long addedByUserId,
            String addedByName,
            Long batchId,
            String freshnessTag
            ) {}

    public record MemberSplitShare(
            Long userId,
            String name,
            BigDecimal amountInr,
            String upiDeepLink,
            String status, // PENDING | PAID
            String paidAtIso
            ) {}

    public record SharedCartSession(
            String sessionId,
            String inviteCode,
            Long storeId,
            Long hostUserId,
            String hostName,
            String status, // OPEN | PAYMENT_LOCKED | SETTLED
            List<MemberInfo> members,
            List<SharedCartItem> items,
            CartQuote lockedQuote,
            List<MemberSplitShare> splitShares,
            String committedOrderReference,
            String updatedAtIso
            ) {}
}
