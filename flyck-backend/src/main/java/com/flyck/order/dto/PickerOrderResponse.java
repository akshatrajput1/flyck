package com.flyck.order.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import com.flyck.order.entity.Order;
import com.flyck.order.entity.Order.OrderStatus;
import com.flyck.order.entity.OrderItem;

/**
 * Minimal picker-facing order projection (omits customerId, OTP, delivery coordinates,
 * payment transaction references, and raw storage keys).
 */
public record PickerOrderResponse(
        Long id,
        String orderReference,
        Long storeId,
        OrderStatus status,
        BigDecimal totalAmount,
        BigDecimal refundedAmount,
        String packedBagPhotoUrl,
        List<OrderItem> items,
        LocalDateTime createdAt,
        LocalDateTime updatedAt
        ) {

    public static PickerOrderResponse from(Order order) {
        return new PickerOrderResponse(
                order.getId(),
                order.getOrderReference(),
                order.getStoreId(),
                order.getStatus(),
                order.getTotalAmount(),
                order.getRefundedAmount(),
                order.getPackedBagPhotoUrl(),
                order.getItems(),
                order.getCreatedAt(),
                order.getUpdatedAt()
        );
    }
}
