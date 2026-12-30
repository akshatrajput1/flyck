package com.flyck.order.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import com.flyck.order.entity.Order;
import com.flyck.order.entity.Order.OrderStatus;
import com.flyck.order.entity.Order.PaymentMethod;
import com.flyck.order.entity.Order.PaymentStatus;
import com.flyck.order.entity.OrderItem;

/**
 * Customer-facing order projection avoiding direct exposure of internal storage keys,
 * staff IDs, or payment gateway transaction references.
 */
public record CustomerOrderResponse(
        Long id,
        String orderReference,
        Long storeId,
        String deliveryAddress,
        Double deliveryLat,
        Double deliveryLng,
        BigDecimal itemTotal,
        BigDecimal taxIncludedAmount,
        BigDecimal mrpSavings,
        BigDecimal deliveryFee,
        BigDecimal handlingFee,
        BigDecimal smallCartFee,
        BigDecimal surgeFee,
        BigDecimal riderTip,
        BigDecimal discountAmount,
        BigDecimal refundedAmount,
        String couponCode,
        String deliveryInstructions,
        String cancellationReason,
        Integer rating,
        String reviewComment,
        BigDecimal totalAmount,
        PaymentMethod paymentMethod,
        PaymentStatus paymentStatus,
        OrderStatus status,
        String packedBagPhotoUrl,
        String deliveryPhotoUrl,
        String deliveryOtp,
        List<OrderItem> items,
        LocalDateTime createdAt,
        LocalDateTime updatedAt
        ) {

    public static CustomerOrderResponse from(Order order) {
        return new CustomerOrderResponse(
                order.getId(),
                order.getOrderReference(),
                order.getStoreId(),
                order.getDeliveryAddress(),
                order.getDeliveryLat(),
                order.getDeliveryLng(),
                order.getItemTotal(),
                order.getTaxIncludedAmount(),
                order.getMrpSavings(),
                order.getDeliveryFee(),
                order.getHandlingFee(),
                order.getSmallCartFee(),
                order.getSurgeFee(),
                order.getRiderTip(),
                order.getDiscountAmount(),
                order.getRefundedAmount(),
                order.getCouponCode(),
                order.getDeliveryInstructions(),
                order.getCancellationReason(),
                order.getRating(),
                order.getReviewComment(),
                order.getTotalAmount(),
                order.getPaymentMethod(),
                order.getPaymentStatus(),
                order.getStatus(),
                order.getPackedBagPhotoUrl(),
                order.getDeliveryPhotoUrl(),
                order.getDeliveryOtp(),
                order.getItems(),
                order.getCreatedAt(),
                order.getUpdatedAt()
        );
    }
}
