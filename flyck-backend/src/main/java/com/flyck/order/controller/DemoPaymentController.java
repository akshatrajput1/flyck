package com.flyck.order.controller;

import java.util.UUID;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.flyck.order.dto.CustomerOrderResponse;
import com.flyck.order.dto.PaymentWebhookRequest;
import com.flyck.order.entity.Order;
import com.flyck.order.repository.OrderRepository;
import com.flyck.order.service.OrderService;

import lombok.RequiredArgsConstructor;

/**
 * Simulated payment gateway for local development only.
 * Forbidden in prod/production profiles (also guarded by DemoModeProdGuard).
 */
@RestController
@RequestMapping("/api/v1/orders")
@RequiredArgsConstructor
@Profile("!prod & !production")
@ConditionalOnProperty(name = "flyck.demo-mode", havingValue = "true")
public class DemoPaymentController {

    private final OrderService orderService;
    private final OrderRepository orderRepo;

    @PostMapping("/{orderRef}/simulate-payment")
    public CustomerOrderResponse simulate(
            @PathVariable String orderRef,
            @RequestAttribute("userId") Long customerId,
            @RequestParam String status) {
        String normalized = status != null ? status.trim().toUpperCase() : "";
        if (!"SUCCESS".equals(normalized) && !"FAILED".equals(normalized)) {
            throw new IllegalArgumentException("Status must be SUCCESS or FAILED");
        }
        Order order = orderRepo.findByOrderReference(orderRef)
                .filter(o -> customerId.equals(o.getCustomerId()))
                .orElseThrow(() -> new IllegalArgumentException("Order not found"));
        return CustomerOrderResponse.from(orderService.processPaymentWebhook(
                new PaymentWebhookRequest(orderRef, "SIM-" + UUID.randomUUID(), normalized, order.getTotalAmount()),
                "demo-" + orderRef + "-" + normalized));
    }
}
