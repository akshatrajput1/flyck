package com.flyck.realtime.service;

import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;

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

        // Customer live order tracker
        messagingTemplate.convertAndSend("/topic/orders/" + order.getOrderReference(), event);

        // Dark Store Picker live queue
        messagingTemplate.convertAndSend("/topic/stores/" + order.getStoreId() + "/orders", event);
    }

    public void publishRiderLocation(RiderLocationEvent event) {
        messagingTemplate.convertAndSend(
                "/topic/orders/" + event.orderReference() + "/location",
                event
        );
    }
}
