package com.flyck.payment.service;

import java.time.LocalDateTime;
import java.util.List;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.flyck.order.entity.Order;
import com.flyck.order.entity.Order.OrderStatus;
import com.flyck.order.entity.Order.PaymentMethod;
import com.flyck.order.repository.OrderRepository;
import com.flyck.order.service.OrderService;
import com.flyck.payment.repository.PaymentTransactionRepository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Reconciles PAYMENT_PENDING online orders past the 5-minute checkout hold window.
 * If Razorpay reports a captured payment, confirms the order; otherwise cancels via unified path.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class PaymentReconciliationJob {

    private final OrderRepository orderRepo;
    private final PaymentTransactionRepository txnRepo;
    private final RazorpayGatewayClient gatewayClient;
    private final PaymentService paymentService;
    private final OrderService orderService;

    @Scheduled(fixedDelay = 60000)
    public void reconcileExpiredPendingOrders() {
        List<Order> pending = orderRepo.findByStatusAndCreatedAtBefore(
                OrderStatus.PAYMENT_PENDING, LocalDateTime.now().minusMinutes(5));

        for (Order order : pending) {
            try {
                if (order.getPaymentMethod() == PaymentMethod.ONLINE && paymentService.isRazorpayReady()) {
                    var txnOpt = txnRepo.findTopByOrderReferenceOrderByIdDesc(order.getOrderReference());
                    if (txnOpt.isPresent() && txnOpt.get().getGatewayOrderId() != null) {
                        String gwOrderId = txnOpt.get().getGatewayOrderId();
                        var payments = gatewayClient.fetchOrderPayments(gwOrderId);
                        var captured = payments.stream()
                                .filter(p -> "captured".equalsIgnoreCase(p.status()))
                                .findFirst();
                        if (captured.isPresent()) {
                            var cap = captured.get();
                            paymentService.confirmCapturedPayment(
                                    order.getOrderReference(),
                                    gwOrderId,
                                    cap.paymentId(),
                                    cap.amountPaise(),
                                    cap.method()
                            );
                            log.info("Reconciliation confirmed captured Razorpay payment {} for {}",
                                    cap.paymentId(), order.getOrderReference());
                            continue;
                        }
                    }
                }
                orderService.cancelOrderUnified(
                        order.getOrderReference(),
                        "Unpaid order expired after 5-minute checkout window"
                );
            } catch (Exception ex) {
                log.warn("Reconciliation skipped {}: {}", order.getOrderReference(), ex.getMessage());
            }
        }
    }
}
