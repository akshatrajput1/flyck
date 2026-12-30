package com.flyck.order.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import com.flyck.order.entity.Order;
import com.flyck.order.entity.Order.OrderStatus;
import com.flyck.order.entity.Order.PaymentMethod;
import com.flyck.order.entity.Order.PaymentStatus;
import com.flyck.order.entity.OrderItem;
import com.flyck.store.entity.DarkStore;

public record RiderOrderResponse(
        Long id,
        String orderReference,
        Long storeId,
        Double storeLat,
        Double storeLng,
        OrderStatus status,
        PaymentMethod paymentMethod,
        PaymentStatus paymentStatus,
        String deliveryAddress,
        Double deliveryLat,
        Double deliveryLng,
        String deliveryInstructions,
        BigDecimal riderTip,
        BigDecimal totalAmount,
        List<OrderItem> items,
        LocalDateTime createdAt
        ) {

    public static RiderOrderResponse from(Order order) {
        return from(order, null);
    }

    public static RiderOrderResponse from(Order order, DarkStore store) {
        return new RiderOrderResponse(
                order.getId(),
                order.getOrderReference(),
                order.getStoreId(),
                store != null ? store.getLatitude() : null,
                store != null ? store.getLongitude() : null,
                order.getStatus(),
                order.getPaymentMethod(),
                order.getPaymentStatus(),
                order.getDeliveryAddress(),
                order.getDeliveryLat(),
                order.getDeliveryLng(),
                order.getDeliveryInstructions(),
                order.getRiderTip(),
                order.getTotalAmount(),
                order.getItems(),
                order.getCreatedAt()
        );
    }
}
