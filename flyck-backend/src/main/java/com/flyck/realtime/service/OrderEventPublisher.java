package com.flyck.realtime.service;

import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;

import com.flyck.common.tx.AfterCommit;
import com.flyck.order.entity.Order;
import com.flyck.order.entity.Order.OrderStatus;
import com.flyck.order.entity.Order.PaymentStatus;
import com.flyck.realtime.dto.RiderLocationEvent;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class OrderEventPublisher {

    private final SimpMessagingTemplate messagingTemplate;

    public record OrderStatusEvent(
            String orderReference,
            OrderStatus status,
            PaymentStatus paymentStatus,
            Long storeId,
            Long pickerId,
            Long riderId,
            String updatedAt
            ) {}

    public void publishOrderUpdate(Order order) {
        OrderStatusEvent event = new OrderStatusEvent(
                order.getOrderReference(),
                order.getStatus(),
                order.getPaymentStatus(),
                order.getStoreId(),
                order.getPickerId(),
                order.getRiderId(),
                order.getUpdatedAt() != null ? order.getUpdatedAt().toString() : ""
        );

        String orderReference = order.getOrderReference();
        Long storeId = order.getStoreId();
        // Defer broadcasts until the surrounding transaction commits so subscribers
        // never observe state that later rolls back.
        AfterCommit.run(() -> {
            // Customer live order tracker
            messagingTemplate.convertAndSend("/topic/orders/" + orderReference, event);

            // Dark Store Picker live queue
            messagingTemplate.convertAndSend("/topic/stores/" + storeId + "/orders", event);
        });
    }

    public void publishRiderLocation(RiderLocationEvent event) {
        AfterCommit.run(() -> messagingTemplate.convertAndSend(
                "/topic/orders/" + event.orderReference() + "/location",
                event
        ));
    }
}
