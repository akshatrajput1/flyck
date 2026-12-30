package com.flyck.payment.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.flyck.inventory.service.InventoryService;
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

    public boolean isRazorpayReady() {
        return razorpayConfig.isRazorpayEnabled();
    }

    @Transactional
    public OnlinePaymentInitResponse initiateOnlinePayment(Order order) {
        if (order.getStatus() != OrderStatus.PAYMENT_PENDING) {
            throw new IllegalStateException("Order is not awaiting payment: " + order.getStatus());
        }
        long amountPaise = toPaise(order.getTotalAmount());

        Optional<PaymentTransaction> existing = txnRepo.findTopByOrderReferenceOrderByIdDesc(order.getOrderReference());
        if (existing.isPresent()
                && existing.get().getStatus() == TxnStatus.CREATED
                && existing.get().getGatewayOrderId() != null) {
            return new OnlinePaymentInitResponse(
                    order.getId(),
                    order.getOrderReference(),
                    existing.get().getGatewayOrderId(),
                    razorpayConfig.getKeyId(),
                    existing.get().getAmountPaise(),
                    existing.get().getCurrency()
            );
        }

        var gatewayOrder = gatewayClient.createOrder(
                amountPaise,
                "INR",
                order.getOrderReference(),
                Map.of("orderReference", order.getOrderReference(), "storeId", String.valueOf(order.getStoreId()))
        );

        txnRepo.save(PaymentTransaction.builder()
                .orderId(order.getId())
                .orderReference(order.getOrderReference())
                .provider("RAZORPAY")
                .gatewayOrderId(gatewayOrder.razorpayOrderId())
                .amountPaise(amountPaise)
                .currency("INR")
                .status(TxnStatus.CREATED)
                .build());

        return new OnlinePaymentInitResponse(
                order.getId(),
                order.getOrderReference(),
                gatewayOrder.razorpayOrderId(),
                razorpayConfig.getKeyId(),
                amountPaise,
                "INR"
        );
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

        if (order.getPaymentStatus() == PaymentStatus.PAID) {
            return order;
        }
        if (order.getStatus() != OrderStatus.PAYMENT_PENDING) {
            log.warn("Ignored payment.captured for {} in non-pending status {}", orderRef, order.getStatus());
            return order;
        }

        long expectedPaise = toPaise(order.getTotalAmount());
        if (amountPaise > 0 && amountPaise != expectedPaise) {
            throw new IllegalArgumentException(
                    "Captured amount " + amountPaise + " paise does not match order total " + expectedPaise + " paise");
        }

        order.setPaymentTransactionId(gatewayPaymentId);
        inventoryService.confirmOrder(order.getOrderReference());
        order.setPaymentStatus(PaymentStatus.PAID);
        order.setStatus(OrderStatus.PLACED);
        Order saved = orderRepo.save(order);

        PaymentTransaction txn = txnRepo.findByGatewayOrderId(gatewayOrderId)
                .or(() -> txnRepo.findTopByOrderReferenceOrderByIdDesc(orderRef))
                .orElseGet(() -> PaymentTransaction.builder()
                        .orderId(saved.getId())
                        .orderReference(orderRef)
                        .provider("RAZORPAY")
                        .gatewayOrderId(gatewayOrderId)
                        .amountPaise(expectedPaise)
                        .currency("INR")
                        .build());
        txn.setGatewayPaymentId(gatewayPaymentId);
        txn.setStatus(TxnStatus.CAPTURED);
        if (method != null && !method.isBlank()) {
            txn.setMethod(method);
        }
        txnRepo.save(txn);

        eventPublisher.publishOrderUpdate(saved);
        return saved;
    }

    /**
     * Handles raw-body Razorpay webhook with constant-time HMAC-SHA256 verification
     * and atomic event-ID deduplication in processed_webhook_events.
     */
    @Transactional
    public WebhookOutcome handleRawWebhook(String eventId, String signature, byte[] rawBody) {
        if (razorpayConfig.getWebhookSecret() == null || razorpayConfig.getWebhookSecret().isBlank()) {
            return WebhookOutcome.unauthorized("Razorpay webhook secret not configured");
        }
        if (!gatewayClient.verifyWebhookSignature(rawBody, signature)) {
            return WebhookOutcome.unauthorized("Invalid X-Razorpay-Signature");
        }

        JsonObject root;
        try {
            root = gson.fromJson(new String(rawBody, StandardCharsets.UTF_8), JsonObject.class);
        } catch (Exception ex) {
            return WebhookOutcome.badRequest("Malformed JSON webhook body");
        }
        if (root == null || !root.has("event")) {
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

        switch (eventType) {
            case "payment.captured" -> processPaymentCapturedWebhook(root);
            case "payment.failed" -> processPaymentFailedWebhook(root);
            case "refund.processed" -> processRefundWebhook(root, RefundStatus.PROCESSED);
            case "refund.failed" -> processRefundWebhook(root, RefundStatus.FAILED);
            default -> log.info("Ignored unhandled Razorpay webhook event: {}", eventType);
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

        txnRepo.findByGatewayOrderId(gatewayOrderId).ifPresent(txn -> {
            txn.setGatewayPaymentId(paymentId);
            txn.setStatus(TxnStatus.FAILED);
            txn.setFailureReason(errDesc);
            txnRepo.save(txn);
        });
        log.info("Recorded failed Razorpay payment {} for gateway order {}", paymentId, gatewayOrderId);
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
        found.ifPresent(pr -> {
            pr.setGatewayRefundId(refundId);
            pr.setStatus(newStatus);
            refundRepo.save(pr);
            if (newStatus == RefundStatus.PROCESSED) {
                orderRepo.findByOrderReference(pr.getOrderReference()).ifPresent(o -> {
                    o.setPaymentStatus(PaymentStatus.REFUNDED);
                    o.setRefundedAmount(BigDecimal.valueOf(pr.getAmountPaise())
                            .divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP));
                    orderRepo.save(o);
                    eventPublisher.publishOrderUpdate(o);
                });
            }
        });
    }

    /**
     * Initiates an idempotent Razorpay refund for a captured online payment on cancellation.
     * Safe to call in dev without Razorpay keys (records PENDING refund without crashing).
     */
    @Transactional
    public PaymentRefund initiateRefundForOrder(Order order, String reason) {
        if (order.getPaymentMethod() != Order.PaymentMethod.ONLINE
                || order.getPaymentStatus() != PaymentStatus.PAID) {
            return null;
        }
        Optional<PaymentTransaction> txnOpt = txnRepo.findTopByOrderReferenceOrderByIdDesc(order.getOrderReference());
        String gatewayPaymentId = txnOpt.map(PaymentTransaction::getGatewayPaymentId)
                .orElse(order.getPaymentTransactionId());
        if (gatewayPaymentId == null || gatewayPaymentId.isBlank()) {
            return null;
        }

        String idempKey = ("rfnd_" + order.getOrderReference() + "_" + Math.abs(gatewayPaymentId.hashCode()))
                .replaceAll("[^A-Za-z0-9_-]", "_");
        if (idempKey.length() < 10) {
            idempKey = idempKey + "_refund";
        }

        Optional<PaymentRefund> existing = refundRepo.findByIdempotencyKey(idempKey);
        if (existing.isPresent()) {
            return existing.get();
        }

        long amountPaise = toPaise(order.getTotalAmount());
        PaymentRefund refund = refundRepo.save(PaymentRefund.builder()
                .orderId(order.getId())
                .orderReference(order.getOrderReference())
                .paymentTransactionId(txnOpt.map(PaymentTransaction::getId).orElse(null))
                .gatewayPaymentId(gatewayPaymentId)
                .idempotencyKey(idempKey)
                .amountPaise(amountPaise)
                .status(RefundStatus.PENDING)
                .reason(reason != null ? reason : "Order cancelled")
                .build());

        if (razorpayConfig.isRazorpayEnabled() && gatewayPaymentId.startsWith("pay_")) {
            try {
                var result = gatewayClient.createRefund(gatewayPaymentId, amountPaise, idempKey, reason);
                refund.setGatewayRefundId(result.refundId());
                refund.setStatus("processed".equalsIgnoreCase(result.status())
                        ? RefundStatus.PROCESSED : RefundStatus.PENDING);
                refundRepo.save(refund);
                txnOpt.ifPresent(t -> {
                    t.setStatus(TxnStatus.REFUNDED);
                    txnRepo.save(t);
                });
            } catch (Exception ex) {
                refund.setStatus(RefundStatus.FAILED);
                refund.setFailureReason(ex.getMessage());
                refundRepo.save(refund);
                log.error("Razorpay refund failed for {}: {}", order.getOrderReference(), ex.getMessage());
            }
        }
        return refund;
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
