package com.flyck.payment.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.flyck.common.metrics.FlyckMetrics;
import com.flyck.inventory.service.InventoryService;
import com.flyck.notification.OrderConfirmedEmailEvent;
import com.flyck.order.entity.Order;
import com.flyck.order.entity.Order.OrderStatus;
import com.flyck.order.entity.Order.PaymentStatus;
import com.flyck.order.repository.OrderRepository;
import com.flyck.payment.dto.PaymentDtos.OnlinePaymentInitResponse;
import com.flyck.payment.dto.PaymentDtos.PaymentSummaryDto;
import com.flyck.payment.dto.PaymentDtos.VerifyRazorpayPaymentRequest;
import com.flyck.payment.entity.PaymentRefund;
import com.flyck.payment.entity.PaymentRefund.RefundStatus;
import com.flyck.payment.entity.PaymentTransaction;
import com.flyck.payment.entity.PaymentTransaction.TxnStatus;
import com.flyck.payment.repository.PaymentRefundRepository;
import com.flyck.payment.repository.PaymentTransactionRepository;
import com.flyck.realtime.service.OrderEventPublisher;
import com.google.gson.Gson;
import com.google.gson.JsonObject;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Service
@RequiredArgsConstructor
@Slf4j
public class PaymentService {

    private final RazorpayConfig razorpayConfig;
    private final RazorpayGatewayClient gatewayClient;
    private final PaymentTransactionRepository txnRepo;
    private final PaymentRefundRepository refundRepo;
    private final OrderRepository orderRepo;
    private final InventoryService inventoryService;
    private final OrderEventPublisher eventPublisher;
    private final JdbcTemplate jdbcTemplate;
    private final Gson gson = new Gson();
    private PlatformTransactionManager transactionManager;
    private ApplicationEventPublisher applicationEvents;

    @Autowired(required = false)
    void setTransactionManager(PlatformTransactionManager transactionManager) {
        this.transactionManager = transactionManager;
    }

    @Autowired(required = false)
    void setApplicationEvents(ApplicationEventPublisher applicationEvents) {
        this.applicationEvents = applicationEvents;
    }

    public boolean isRazorpayReady() {
        return razorpayConfig.isRazorpayEnabled();
    }

    /**
     * Creates (or reuses) the Razorpay order for an awaiting-payment order.
     * Deliberately NOT transactional: the Razorpay HTTP call executes outside any DB transaction.
     * Two short transactions lock the order row and persist the payment transaction separately.
     */
    public OnlinePaymentInitResponse initiateOnlinePayment(Order order) {
        if (order.getStatus() != OrderStatus.PAYMENT_PENDING) {
            throw new IllegalStateException("Order is not awaiting payment: " + order.getStatus());
        }
        String orderRef = order.getOrderReference();
        long amountPaise = toPaise(order.getTotalAmount());

        // Short TX 1: lock the order and reuse an existing CREATED gateway order if present.
        OnlinePaymentInitResponse reusable = inNewTransaction(() -> {
            Order locked = orderRepo.lockByOrderReference(orderRef).orElse(order);
            if (locked.getStatus() != OrderStatus.PAYMENT_PENDING) {
                throw new IllegalStateException("Order is not awaiting payment: " + locked.getStatus());
            }
            return findReusableCreatedTransaction(locked).orElse(null);
        });
        if (reusable != null) {
            return reusable;
        }

        // External gateway call with no DB transaction and no row lock held.
        var gatewayOrder = gatewayClient.createOrder(
                amountPaise,
                "INR",
                orderRef,
                Map.of("orderReference", orderRef, "storeId", String.valueOf(order.getStoreId()))
        );

        // Short TX 2: lock the order again, persist the new transaction unless a concurrent
        // initiator already stored a reusable CREATED one (then reuse that one).
        return inNewTransaction(() -> {
            Order locked = orderRepo.lockByOrderReference(orderRef).orElse(order);
            if (locked.getStatus() != OrderStatus.PAYMENT_PENDING) {
                throw new IllegalStateException("Order is not awaiting payment: " + locked.getStatus());
            }
            OnlinePaymentInitResponse concurrent = findReusableCreatedTransaction(locked).orElse(null);
            if (concurrent != null) {
                log.info("Reusing concurrently created payment transaction {} for order {}",
                        concurrent.razorpayOrderId(), orderRef);
                return concurrent;
            }
            txnRepo.save(PaymentTransaction.builder()
                    .orderId(locked.getId())
                    .orderReference(orderRef)
                    .provider("RAZORPAY")
                    .gatewayOrderId(gatewayOrder.razorpayOrderId())
                    .amountPaise(amountPaise)
                    .currency("INR")
                    .status(TxnStatus.CREATED)
                    .build());
            return new OnlinePaymentInitResponse(
                    locked.getId(),
                    orderRef,
                    gatewayOrder.razorpayOrderId(),
                    razorpayConfig.getKeyId(),
                    amountPaise,
                    "INR"
            );
        });
    }

    private Optional<OnlinePaymentInitResponse> findReusableCreatedTransaction(Order order) {
        Optional<PaymentTransaction> existing = txnRepo.findTopByOrderReferenceOrderByIdDesc(order.getOrderReference());
        if (existing.isPresent()
                && existing.get().getStatus() == TxnStatus.CREATED
                && existing.get().getGatewayOrderId() != null) {
            return Optional.of(new OnlinePaymentInitResponse(
                    order.getId(),
                    order.getOrderReference(),
                    existing.get().getGatewayOrderId(),
                    razorpayConfig.getKeyId(),
                    existing.get().getAmountPaise(),
                    existing.get().getCurrency()
            ));
        }
        return Optional.empty();
    }

    @Transactional
    public Order verifyCheckoutCallback(Long customerId, VerifyRazorpayPaymentRequest req) {
        Order order = orderRepo.lockByOrderReference(req.orderReference())
                .orElseThrow(() -> new IllegalArgumentException("Order not found: " + req.orderReference()));
        if (!order.getCustomerId().equals(customerId)) {
            throw new IllegalStateException("Order does not belong to you");
        }
        if (!gatewayClient.verifyCheckoutSignature(
                req.razorpayOrderId(), req.razorpayPaymentId(), req.razorpaySignature())) {
            throw new IllegalArgumentException("Invalid Razorpay payment signature");
        }
        return confirmCapturedPayment(
                req.orderReference(),
                req.razorpayOrderId(),
                req.razorpayPaymentId(),
                toPaise(order.getTotalAmount()),
                null
        );
    }

    @Transactional
    public Order confirmCapturedPayment(
            String orderRef,
            String gatewayOrderId,
            String gatewayPaymentId,
            long amountPaise,
            String method) {
        Order order = orderRepo.lockByOrderReference(orderRef)
                .orElseThrow(() -> new IllegalArgumentException("Order not found: " + orderRef));

        if (order.getPaymentStatus() == PaymentStatus.PAID
                || order.getPaymentStatus() == PaymentStatus.REFUNDED
                || order.getStatus() != OrderStatus.PAYMENT_PENDING) {
            log.warn("Ignored payment.captured for {} in status {} payment {}",
                    orderRef, order.getStatus(), order.getPaymentStatus());
            return order;
        }

        long expectedPaise = toPaise(order.getTotalAmount());
        if (amountPaise > 0 && amountPaise != expectedPaise) {
            throw new IllegalArgumentException(
                    "Captured amount " + amountPaise + " paise does not match order total " + expectedPaise + " paise");
        }

        PaymentTransaction txn = txnRepo.findByGatewayOrderId(gatewayOrderId)
                .or(() -> txnRepo.findTopByOrderReferenceOrderByIdDesc(orderRef))
                .orElse(null);
        if (txn != null && (txn.getStatus() == TxnStatus.REFUNDED || txn.getStatus() == TxnStatus.CAPTURED)) {
            log.warn("Ignored payment.captured for {} transaction on {}", txn.getStatus(), orderRef);
            return order;
        }

        order.setPaymentTransactionId(gatewayPaymentId);
        inventoryService.confirmOrder(order.getOrderReference());
        order.setPaymentStatus(PaymentStatus.PAID);
        order.setStatus(OrderStatus.PLACED);
        Order saved = orderRepo.save(order);

        if (txn == null) {
            txn = PaymentTransaction.builder()
                    .orderId(saved.getId())
                    .orderReference(orderRef)
                    .provider("RAZORPAY")
                    .gatewayOrderId(gatewayOrderId)
                    .amountPaise(expectedPaise)
                    .currency("INR")
                    .build();
        }
        txn.setGatewayPaymentId(gatewayPaymentId);
        txn.setStatus(TxnStatus.CAPTURED);
        if (method != null && !method.isBlank()) {
            txn.setMethod(method);
        }
        txnRepo.save(txn);

        eventPublisher.publishOrderUpdate(saved);
        if (applicationEvents != null) {
            applicationEvents.publishEvent(new OrderConfirmedEmailEvent(saved.getOrderReference()));
        }
        return saved;
    }

    /**
     * Handles raw-body Razorpay webhook with constant-time HMAC-SHA256 verification
     * and atomic event-ID deduplication in processed_webhook_events.
     */
    @Transactional
    public WebhookOutcome handleRawWebhook(String eventId, String signature, byte[] rawBody) {
        if (razorpayConfig.getWebhookSecret() == null || razorpayConfig.getWebhookSecret().isBlank()) {
            FlyckMetrics.paymentWebhookFailure();
            return WebhookOutcome.unauthorized("Razorpay webhook secret not configured");
        }
        if (!gatewayClient.verifyWebhookSignature(rawBody, signature)) {
            FlyckMetrics.paymentWebhookFailure();
            return WebhookOutcome.unauthorized("Invalid X-Razorpay-Signature");
        }

        JsonObject root;
        try {
            root = gson.fromJson(new String(rawBody, StandardCharsets.UTF_8), JsonObject.class);
        } catch (Exception ex) {
            FlyckMetrics.paymentWebhookFailure();
            return WebhookOutcome.badRequest("Malformed JSON webhook body");
        }
        if (root == null || !root.has("event")) {
            FlyckMetrics.paymentWebhookFailure();
            return WebhookOutcome.badRequest("Missing event field");
        }

        String eventType = root.get("event").getAsString();
        String dedupKey = (eventId != null && !eventId.isBlank())
                ? "rzp:" + eventId.trim()
                : "rzp:" + RazorpayGatewayClient.computeHmacSha256Hex("dedup", rawBody).substring(0, 32);

        String orderRefHint = extractOrderRefHint(root);
        int inserted = jdbcTemplate.update(
                """
                INSERT INTO processed_webhook_events (event_key, order_reference, processed_at)
                VALUES (?, ?, ?)
                ON CONFLICT (event_key) DO NOTHING
                """,
                dedupKey,
                orderRefHint != null ? orderRefHint : eventType,
                Timestamp.from(Instant.now())
        );
        if (inserted == 0) {
            return WebhookOutcome.duplicate("Duplicate webhook event ignored");
        }

        try {
            switch (eventType) {
                case "payment.captured" -> processPaymentCapturedWebhook(root);
                case "payment.failed" -> processPaymentFailedWebhook(root);
                case "refund.processed" -> processRefundWebhook(root, RefundStatus.PROCESSED);
                case "refund.failed" -> processRefundWebhook(root, RefundStatus.FAILED);
                default -> log.info("Ignored unhandled Razorpay webhook event: {}", eventType);
            }
        } catch (RuntimeException ex) {
            FlyckMetrics.paymentWebhookFailure();
            throw ex;
        }
        return WebhookOutcome.ok("Processed " + eventType);
    }

    private void processPaymentCapturedWebhook(JsonObject root) {
        JsonObject payment = extractEntity(root, "payment");
        if (payment == null) return;
        String paymentId = getString(payment, "id");
        String gatewayOrderId = getString(payment, "order_id");
        long amountPaise = payment.has("amount") ? payment.get("amount").getAsLong() : 0L;
        String method = getString(payment, "method");

        String orderRef = resolveOrderRef(gatewayOrderId, payment);
        if (orderRef == null) {
            log.warn("payment.captured webhook could not resolve orderReference for {}", gatewayOrderId);
            return;
        }
        confirmCapturedPayment(orderRef, gatewayOrderId, paymentId, amountPaise, method);
    }

    private void processPaymentFailedWebhook(JsonObject root) {
        JsonObject payment = extractEntity(root, "payment");
        if (payment == null) return;
        String paymentId = getString(payment, "id");
        String gatewayOrderId = getString(payment, "order_id");
        String errDesc = getString(payment, "error_description");

        txnRepo.findByGatewayOrderId(gatewayOrderId).ifPresent(hint -> {
            if (isProtectedTxnStatus(hint.getStatus())) {
                log.info("Ignoring late payment.failed for {} already {}", hint.getOrderReference(), hint.getStatus());
                return;
            }
            inNewTransaction(() -> {
                // Lock the order first, then re-read the transaction under that lock so a concurrent
                // CAPTURED/REFUNDED transition committed just before the lock is observed.
                Order order = orderRepo.lockByOrderReference(hint.getOrderReference()).orElse(null);
                if (order != null && isOrderFinalizedForPayment(order)) {
                    log.info("Ignoring late payment.failed for order {} in status {} payment {}",
                            order.getOrderReference(), order.getStatus(), order.getPaymentStatus());
                    return null;
                }
                PaymentTransaction txn = hint.getId() != null
                        ? txnRepo.findById(hint.getId()).orElse(hint)
                        : txnRepo.findByGatewayOrderId(gatewayOrderId).orElse(hint);
                if (isProtectedTxnStatus(txn.getStatus())) {
                    log.info("Ignoring late payment.failed for {} already {}", txn.getOrderReference(), txn.getStatus());
                    return null;
                }
                txn.setGatewayPaymentId(paymentId);
                txn.setStatus(TxnStatus.FAILED);
                txn.setFailureReason(errDesc);
                txnRepo.save(txn);
                log.info("Recorded failed Razorpay payment {} for gateway order {}", paymentId, gatewayOrderId);
                return null;
            });
        });
    }

    private static boolean isProtectedTxnStatus(TxnStatus status) {
        return status == TxnStatus.CAPTURED
                || status == TxnStatus.REFUNDED
                || status == TxnStatus.AUTHORIZED;
    }

    private static boolean isOrderFinalizedForPayment(Order order) {
        return order.getPaymentStatus() == PaymentStatus.PAID
                || order.getPaymentStatus() == PaymentStatus.REFUNDED
                || order.getStatus() != OrderStatus.PAYMENT_PENDING;
    }

    private void processRefundWebhook(JsonObject root, RefundStatus newStatus) {
        JsonObject refund = extractEntity(root, "refund");
        if (refund == null) return;
        String refundId = getString(refund, "id");
        String paymentId = getString(refund, "payment_id");

        Optional<PaymentRefund> found = refundRepo.findByGatewayRefundId(refundId);
        if (found.isEmpty() && paymentId != null) {
            found = txnRepo.findByGatewayPaymentId(paymentId)
                    .flatMap(t -> refundRepo.findByOrderReferenceOrderByIdDesc(t.getOrderReference()).stream().findFirst());
        }
        found.ifPresent(hint -> {
            if (hint.getStatus() == RefundStatus.PROCESSED && newStatus != RefundStatus.PROCESSED) {
                log.info("Ignoring late {} for refund {} already PROCESSED", newStatus, hint.getId());
                return;
            }
            if (hint.getStatus() == newStatus) {
                return;
            }
            inNewTransaction(() -> {
                // Lock the order first, then re-read the refund under that lock.
                Order lockedOrder = orderRepo.lockByOrderReference(hint.getOrderReference()).orElse(null);
                PaymentRefund pr = hint.getId() != null
                        ? refundRepo.findById(hint.getId()).orElse(hint)
                        : hint;
                if (pr.getStatus() == RefundStatus.PROCESSED && newStatus != RefundStatus.PROCESSED) {
                    log.info("Ignoring late {} for refund {} already PROCESSED", newStatus, pr.getId());
                    return null;
                }
                if (pr.getStatus() == newStatus) {
                    return null;
                }
                if (lockedOrder != null && lockedOrder.getPaymentStatus() == PaymentStatus.REFUNDED
                        && newStatus != RefundStatus.PROCESSED) {
                    log.info("Ignoring {} that would move refunded order {}", newStatus, pr.getOrderReference());
                    return null;
                }
                pr.setGatewayRefundId(refundId);
                pr.setStatus(newStatus);
                refundRepo.save(pr);
                if (newStatus == RefundStatus.PROCESSED) {
                    if (lockedOrder != null) {
                        applyProcessedRefund(pr, lockedOrder);
                    } else {
                        log.warn("Refund {} marked PROCESSED but order {} was not found", pr.getId(), pr.getOrderReference());
                    }
                }
                return null;
            });
        });
    }

    /**
     * Persists a PENDING full-cancellation refund inside the caller's short transaction.
     * Does not call Razorpay. Returns null for COD, non-PAID orders, synthetic payment
     * references, and real ONLINE orders that have no captured gateway payment id yet.
     */
    public PaymentRefund stageRefundForOrder(Order order, String reason) {
        if (order.getPaymentMethod() != Order.PaymentMethod.ONLINE
                || order.getPaymentStatus() != PaymentStatus.PAID) {
            return null;
        }
        Optional<PaymentTransaction> txnOpt = txnRepo.findTopByOrderReferenceOrderByIdDesc(order.getOrderReference());
        String gatewayPaymentId = txnOpt.map(PaymentTransaction::getGatewayPaymentId)
                .orElse(order.getPaymentTransactionId());
        if (!isRealGatewayPaymentId(gatewayPaymentId)) {
            return null;
        }
        BigDecimal total = order.getTotalAmount() != null ? order.getTotalAmount() : BigDecimal.ZERO;
        if (total.signum() <= 0) {
            return null;
        }

        String idempKey = refundIdempotencyKey(order.getOrderReference(), gatewayPaymentId);
        Optional<PaymentRefund> existing = refundRepo.findByIdempotencyKey(idempKey);
        if (existing.isPresent()) {
            return existing.get();
        }

        return refundRepo.save(PaymentRefund.builder()
                .orderId(order.getId())
                .orderReference(order.getOrderReference())
                .paymentTransactionId(txnOpt.map(PaymentTransaction::getId).orElse(null))
                .gatewayPaymentId(gatewayPaymentId)
                .idempotencyKey(idempKey)
                .amountPaise(toPaise(total))
                .status(RefundStatus.PENDING)
                .reason(reason != null ? reason : "Order cancelled")
                .build());
    }

    /**
     * Persists a PENDING partial refund (unavailable pick item / support ticket) when the order
     * was really captured ONLINE via Razorpay. Non-gateway COD/dev bookkeeping is handled by the
     * caller with its existing order.refundedAmount logic. The deterministic idempotency key
     * includes the caller's event key so each refund event is staged at most once.
     */
    public PaymentRefund stagePartialRefund(Order order, long amountPaise, String eventKey, String reason) {
        if (amountPaise <= 0
                || order.getPaymentMethod() != Order.PaymentMethod.ONLINE
                || order.getPaymentStatus() != PaymentStatus.PAID) {
            return null;
        }
        Optional<PaymentTransaction> txnOpt = txnRepo.findTopByOrderReferenceOrderByIdDesc(order.getOrderReference());
        String gatewayPaymentId = txnOpt.map(PaymentTransaction::getGatewayPaymentId)
                .orElse(order.getPaymentTransactionId());
        if (!isRealGatewayPaymentId(gatewayPaymentId)) {
            log.info("Partial refund for {} left as non-gateway bookkeeping (gatewayPaymentId={})",
                    order.getOrderReference(), gatewayPaymentId);
            return null;
        }
        String idempKey = partialRefundIdempotencyKey(order.getOrderReference(), eventKey);
        Optional<PaymentRefund> existing = refundRepo.findByIdempotencyKey(idempKey);
        if (existing.isPresent()) {
            return existing.get();
        }
        return refundRepo.save(PaymentRefund.builder()
                .orderId(order.getId())
                .orderReference(order.getOrderReference())
                .paymentTransactionId(txnOpt.map(PaymentTransaction::getId).orElse(null))
                .gatewayPaymentId(gatewayPaymentId)
                .idempotencyKey(idempKey)
                .amountPaise(amountPaise)
                .status(RefundStatus.PENDING)
                .reason(reason != null && !reason.isBlank() ? reason : "Partial order refund")
                .build());
    }

    public static String partialRefundIdempotencyKey(String orderReference, String eventKey) {
        String digest = sha256Hex(orderReference + ":" + (eventKey == null ? "" : eventKey)).substring(0, 24);
        String orderPart = (orderReference == null ? "order" : orderReference).replaceAll("[^A-Za-z0-9_-]", "_");
        String key = "rfnd_p_" + orderPart + "_" + digest;
        return key.length() <= 128 ? key : key.substring(0, 128);
    }

    private static boolean isRealGatewayPaymentId(String gatewayPaymentId) {
        return gatewayPaymentId != null
                && gatewayPaymentId.startsWith("pay_")
                && !gatewayPaymentId.startsWith("pay_demo_");
    }

    private static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    /**
     * Calls Razorpay with no transaction held, then writes PROCESSED or FAILED in a new short transaction.
     * A gateway failure does not roll back the cancellation that already committed.
     */
    public PaymentRefund dispatchStagedRefund(Long refundId) {
        PaymentRefund refund = refundRepo.findById(refundId).orElse(null);
        if (refund == null || refund.getStatus() != RefundStatus.PENDING) {
            return refund;
        }
        if (!razorpayConfig.isRazorpayEnabled()
                || refund.getGatewayPaymentId() == null
                || !refund.getGatewayPaymentId().startsWith("pay_")) {
            log.info("Refund {} left PENDING. No Razorpay capture id is available for an outbound refund.", refundId);
            return refund;
        }
        try {
            var result = gatewayClient.createRefund(
                    refund.getGatewayPaymentId(),
                    refund.getAmountPaise(),
                    refund.getIdempotencyKey(),
                    refund.getReason());
            return markRefundProcessed(refundId, result.refundId(), result.status());
        } catch (Exception ex) {
            log.error("Razorpay refund failed for {}: {}", refund.getOrderReference(), ex.getMessage());
            FlyckMetrics.refundFailure();
            return inNewTransaction(() -> markRefundFailed(refundId, ex.getMessage()));
        }
    }

    public Optional<PaymentRefund> findRefund(Long refundId) {
        return refundRepo.findById(refundId);
    }

    /**
     * True only when the order has a real captured Razorpay payment id. Demo/synthetic
     * references (pay_demo_*, blank, local dev ids) are deliberately excluded.
     */
    public boolean hasRealGatewayCapture(String orderReference) {
        if (orderReference == null) {
            return false;
        }
        return txnRepo.findTopByOrderReferenceOrderByIdDesc(orderReference)
                .map(PaymentTransaction::getGatewayPaymentId)
                .filter(PaymentService::isRealGatewayPaymentId)
                .isPresent();
    }

    public void assertCodSwitchAllowed(String orderReference) {
        for (PaymentTransaction txn : txnRepo.findByOrderReferenceOrderByIdDesc(orderReference)) {
            if (txn.getStatus() == TxnStatus.CAPTURED
                    || txn.getStatus() == TxnStatus.AUTHORIZED
                    || txn.getStatus() == TxnStatus.REFUNDED) {
                throw new IllegalStateException(
                        "Cannot switch to cash on delivery because payment is already " + txn.getStatus());
            }
        }
    }

    public void abandonCreatedCheckoutTransactions(String orderReference) {
        for (PaymentTransaction txn : txnRepo.findByOrderReferenceOrderByIdDesc(orderReference)) {
            if (txn.getStatus() == TxnStatus.CREATED) {
                txn.setStatus(TxnStatus.FAILED);
                txn.setFailureReason("Abandoned: customer switched to COD");
                txnRepo.save(txn);
            }
        }
    }

    private PaymentRefund markRefundProcessed(Long refundId, String gatewayRefundId, String gatewayStatus) {
        // Read the order reference outside the write transaction so the order lock is the first
        // statement of the new transaction and the refund re-read inside it sees fresh committed state.
        PaymentRefund initial = refundRepo.findById(refundId).orElseThrow();
        return inNewTransaction(() -> {
            Order lockedOrder = orderRepo.lockByOrderReference(initial.getOrderReference()).orElse(null);
            PaymentRefund refund = refundRepo.findById(refundId).orElse(initial);
            refund.setGatewayRefundId(gatewayRefundId);
            boolean processed = "processed".equalsIgnoreCase(gatewayStatus);
            refund.setStatus(processed ? RefundStatus.PROCESSED : RefundStatus.PENDING);
            refundRepo.save(refund);
            if (processed && lockedOrder != null) {
                applyProcessedRefund(refund, lockedOrder);
            }
            return refund;
        });
    }

    /**
     * Recomputes cumulative PROCESSED refunds for the order. Partial refunds keep the
     * transaction CAPTURED and the order PAID until cumulative refunded paise cover the
     * captured amount; only then are payment_transactions and order marked REFUNDED.
     * Caller must hold the order row lock via orderRepo.lockByOrderReference.
     */
    private void applyProcessedRefund(PaymentRefund refund, Order order) {
        String orderRef = refund.getOrderReference();
        long cumulativeProcessedPaise = refundRepo.findByOrderReferenceOrderByIdDesc(orderRef).stream()
                .filter(r -> r.getStatus() == RefundStatus.PROCESSED)
                .mapToLong(r -> r.getAmountPaise() != null ? r.getAmountPaise() : 0L)
                .sum();
        long capturedPaise = capturedPaiseForOrder(order);
        boolean fullyRefunded = cumulativeProcessedPaise > 0 && cumulativeProcessedPaise >= capturedPaise;
        BigDecimal cumulativeInr = BigDecimal.valueOf(cumulativeProcessedPaise)
                .divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
        BigDecimal existing = order.getRefundedAmount() != null ? order.getRefundedAmount() : BigDecimal.ZERO;
        order.setRefundedAmount(existing.max(cumulativeInr));
        if (fullyRefunded) {
            order.setPaymentStatus(PaymentStatus.REFUNDED);
        }
        orderRepo.save(order);
        if (fullyRefunded) {
            PaymentTransaction txn = refund.getPaymentTransactionId() != null
                    ? txnRepo.findById(refund.getPaymentTransactionId()).orElse(null)
                    : null;
            if (txn == null) {
                txn = txnRepo.findTopByOrderReferenceOrderByIdDesc(orderRef).orElse(null);
            }
            if (txn != null && txn.getStatus() != TxnStatus.REFUNDED) {
                txn.setStatus(TxnStatus.REFUNDED);
                txnRepo.save(txn);
            }
        }
        eventPublisher.publishOrderUpdate(order);
    }

    private long capturedPaiseForOrder(Order order) {
        return txnRepo.findTopByOrderReferenceOrderByIdDesc(order.getOrderReference())
                .map(PaymentTransaction::getAmountPaise)
                .filter(amount -> amount != null && amount > 0)
                .orElseGet(() -> {
                    BigDecimal total = order.getTotalAmount() != null ? order.getTotalAmount() : BigDecimal.ZERO;
                    BigDecimal refunded = order.getRefundedAmount() != null ? order.getRefundedAmount() : BigDecimal.ZERO;
                    return toPaise(total.add(refunded));
                });
    }

    private PaymentRefund markRefundFailed(Long refundId, String failure) {
        PaymentRefund refund = refundRepo.findById(refundId).orElseThrow();
        refund.setStatus(RefundStatus.FAILED);
        refund.setFailureReason(failure);
        return refundRepo.save(refund);
    }

    private <T> T inNewTransaction(java.util.function.Supplier<T> work) {
        if (transactionManager == null) {
            return work.get();
        }
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return template.execute(status -> work.get());
    }

    private static String refundIdempotencyKey(String orderReference, String gatewayPaymentId) {
        String idempKey = ("rfnd_" + orderReference + "_" + Math.abs(gatewayPaymentId.hashCode()))
                .replaceAll("[^A-Za-z0-9_-]", "_");
        return idempKey.length() < 10 ? idempKey + "_refund" : idempKey;
    }

    public List<PaymentSummaryDto> getPaymentSummaries(List<String> orderRefs) {
        return orderRefs.stream().map(ref -> {
            PaymentTransaction txn = txnRepo.findTopByOrderReferenceOrderByIdDesc(ref).orElse(null);
            PaymentRefund rf = refundRepo.findByOrderReferenceOrderByIdDesc(ref).stream().findFirst().orElse(null);
            return new PaymentSummaryDto(
                    ref,
                    txn != null ? txn.getGatewayOrderId() : null,
                    txn != null ? txn.getGatewayPaymentId() : null,
                    txn != null ? txn.getStatus().name() : null,
                    rf != null ? rf.getStatus().name() : null,
                    rf != null ? rf.getGatewayRefundId() : null,
                    rf != null ? rf.getAmountPaise() : null
            );
        }).toList();
    }

    public long toPaise(BigDecimal inr) {
        return inr.setScale(2, RoundingMode.HALF_UP).movePointRight(2).longValueExact();
    }

    private JsonObject extractEntity(JsonObject root, String key) {
        if (root.has("payload") && root.getAsJsonObject("payload").has(key)) {
            JsonObject wrapper = root.getAsJsonObject("payload").getAsJsonObject(key);
            if (wrapper.has("entity")) {
                return wrapper.getAsJsonObject("entity");
            }
        }
        return null;
    }

    private String extractOrderRefHint(JsonObject root) {
        JsonObject p = extractEntity(root, "payment");
        if (p != null) {
            return resolveOrderRef(getString(p, "order_id"), p);
        }
        return null;
    }

    private String resolveOrderRef(String gatewayOrderId, JsonObject payment) {
        if (gatewayOrderId != null) {
            var found = txnRepo.findByGatewayOrderId(gatewayOrderId);
            if (found.isPresent()) {
                return found.get().getOrderReference();
            }
        }
        if (payment != null && payment.has("notes") && payment.get("notes").isJsonObject()) {
            return getString(payment.getAsJsonObject("notes"), "orderReference");
        }
        return null;
    }

    private String getString(JsonObject obj, String key) {
        return obj != null && obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsString() : null;
    }

    public record WebhookOutcome(int statusCode, String status, String message) {
        static WebhookOutcome ok(String msg) { return new WebhookOutcome(200, "OK", msg); }
        static WebhookOutcome duplicate(String msg) { return new WebhookOutcome(200, "DUPLICATE", msg); }
        static WebhookOutcome badRequest(String msg) { return new WebhookOutcome(400, "BAD_REQUEST", msg); }
        static WebhookOutcome unauthorized(String msg) { return new WebhookOutcome(401, "UNAUTHORIZED", msg); }
    }
}
