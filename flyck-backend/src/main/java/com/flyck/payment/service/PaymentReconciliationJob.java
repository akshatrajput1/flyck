package com.flyck.payment.service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.flyck.order.entity.Order;
import com.flyck.order.entity.Order.OrderStatus;
import com.flyck.order.entity.Order.PaymentMethod;
import com.flyck.order.repository.OrderRepository;
import com.flyck.order.service.OrderService;
import com.flyck.payment.repository.PaymentTransactionRepository;
import com.flyck.payment.service.RazorpayGatewayClient.GatewayPaymentStatus;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Expires PAYMENT_PENDING orders past the 5-minute hold. Razorpay is queried only when keys exist,
 * and the status is re-checked under a row lock so a switch to COD is not cancelled afterwards.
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
    private final AtomicBoolean loggedMissingKeys = new AtomicBoolean(false);

    @Scheduled(fixedDelay = 60000)
    public void reconcileExpiredPendingOrders() {
        boolean razorpayReady = paymentService.isRazorpayReady();
        if (!razorpayReady && loggedMissingKeys.compareAndSet(false, true)) {
            log.info("Razorpay keys are not configured. Reconciliation will not call the Razorpay API. "
                    + "PAYMENT_PENDING orders older than 5 minutes are still cancelled.");
        }

        List<Order> pending = orderRepo.findByStatusAndCreatedAtBefore(
                OrderStatus.PAYMENT_PENDING, LocalDateTime.now().minusMinutes(5));

        for (Order order : pending) {
            try {
                Captured captured = null;
                if (razorpayReady && order.getPaymentMethod() == PaymentMethod.ONLINE) {
                    var txnOpt = txnRepo.findTopByOrderReferenceOrderByIdDesc(order.getOrderReference());
                    if (txnOpt.isPresent() && txnOpt.get().getGatewayOrderId() != null
                            && txnOpt.get().getStatus() != com.flyck.payment.entity.PaymentTransaction.TxnStatus.FAILED) {
                        try {
                            List<GatewayPaymentStatus> payments = gatewayClient.fetchOrderPayments(txnOpt.get().getGatewayOrderId());
                            captured = payments.stream()
                                    .filter(p -> "captured".equalsIgnoreCase(p.status()))
                                    .findFirst()
                                    .map(p -> new Captured(
                                            txnOpt.get().getGatewayOrderId(),
                                            p.paymentId(),
                                            p.amountPaise(),
                                            p.method()))
                                    .orElse(null);
                        } catch (Exception ex) {
                            log.warn("Skipping expiry for {} because the Razorpay lookup failed: {}",
                                    order.getOrderReference(), ex.getMessage());
                            continue;
                        }
                    }
                }
                if (captured != null) {
                    orderService.resolveStalePaymentPending(
                            order.getOrderReference(),
                            true,
                            captured.gatewayOrderId(),
                            captured.paymentId(),
                            captured.amountPaise(),
                            captured.method());
                } else {
                    orderService.resolveStalePaymentPending(
                            order.getOrderReference(), false, null, null, 0L, null);
                }
            } catch (Exception ex) {
                log.warn("Reconciliation skipped {}: {}", order.getOrderReference(), ex.getMessage());
            }
        }
    }

    private record Captured(String gatewayOrderId, String paymentId, long amountPaise, String method) {
    }
}
