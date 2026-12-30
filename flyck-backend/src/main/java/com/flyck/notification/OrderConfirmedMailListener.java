package com.flyck.notification;

import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import com.flyck.auth.repository.UserRepository;
import com.flyck.order.repository.OrderRepository;

import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
public class OrderConfirmedMailListener {

    private final OrderRepository orderRepository;
    private final UserRepository userRepository;
    private final FlyckMailService mailService;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onOrderConfirmed(OrderConfirmedEmailEvent event) {
        orderRepository.findByOrderReference(event.orderReference()).ifPresent(order ->
                userRepository.findById(order.getCustomerId()).ifPresent(user ->
                        mailService.sendOrderConfirmed(
                                user.getEmail(),
                                order.getOrderReference(),
                                order.getTotalAmount().toPlainString())));
    }
}
