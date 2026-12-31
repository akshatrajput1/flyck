package com.flyck.payment;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.flyck.payment.service.PaymentService;
import com.flyck.payment.service.RazorpayGatewayClient;

/**
 * Live PostgreSQL verification that the transactional raw-webhook handlers
 * (payment.failed / refund.processed) nest REQUIRES_NEW work without re-locking
 * a row already held by the outer transaction. A nested self-deadlock would stall
 * on the 5s lock_timeout and blow past the elapsed-time assertion.
 */
@SpringBootTest
class PaymentWebhookLockLiveTest {

    private static final String WEBHOOK_SECRET = "whsec_p1_live_nested_lock_test_secret";

    @DynamicPropertySource
    static void registerEphemeralSecrets(DynamicPropertyRegistry registry) {
        SecureRandom rng = new SecureRandom();
        byte[] jwtKey = new byte[32];
        byte[] mediaKey = new byte[32];
        rng.nextBytes(jwtKey);
        rng.nextBytes(mediaKey);
        registry.add("jwt.secret", () -> Base64.getEncoder().encodeToString(jwtKey));
        registry.add("flyck.payment.webhook-secret", () -> WEBHOOK_SECRET);
        registry.add("flyck.payments.razorpay.webhook-secret", () -> WEBHOOK_SECRET);
        registry.add("flyck.storage.local-signing-secret", () -> Base64.getEncoder().encodeToString(mediaKey));
    }

    @Autowired
    private PaymentService paymentService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void paymentFailedWebhookNestedRequiresNewDoesNotSelfDeadlockOnLivePostgres() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String orderRef = "ORD-WHFAIL-" + suffix;
        String gatewayOrderId = "order_whfail_" + suffix;
        String paymentId = "pay_whfail_" + suffix;
        String eventKey = "rzp:evt_p1_fail_" + suffix;

        long orderId = insertOrder(orderRef, "PAYMENT_PENDING", "ONLINE", "PENDING");
        long txnId = insertTxn(orderId, orderRef, gatewayOrderId, null, "CREATED", 10_000L);

        try {
            String body = "{\"event\":\"payment.failed\",\"payload\":{\"payment\":{\"entity\":{"
                    + "\"id\":\"" + paymentId + "\","
                    + "\"order_id\":\"" + gatewayOrderId + "\","
                    + "\"error_description\":\"simulated p1 live failure\"}}}}";
            byte[] raw = body.getBytes(StandardCharsets.UTF_8);
            String sig = RazorpayGatewayClient.computeHmacSha256Hex(WEBHOOK_SECRET, raw);

            long start = System.nanoTime();
            PaymentService.WebhookOutcome outcome = paymentService.handleRawWebhook(eventKey, sig, raw);
            long elapsedMs = (System.nanoTime() - start) / 1_000_000L;

            assertThat(outcome.statusCode()).isEqualTo(200);
            assertThat(outcome.status()).isEqualTo("OK");
            assertThat(elapsedMs).isLessThan(4_000L);

            String status = jdbcTemplate.queryForObject(
                    "SELECT status FROM payment_transactions WHERE id = ?", String.class, txnId);
            String gatewayPaymentId = jdbcTemplate.queryForObject(
                    "SELECT gateway_payment_id FROM payment_transactions WHERE id = ?", String.class, txnId);
            String reason = jdbcTemplate.queryForObject(
                    "SELECT failure_reason FROM payment_transactions WHERE id = ?", String.class, txnId);
            assertThat(status).isEqualTo("FAILED");
            assertThat(gatewayPaymentId).isEqualTo(paymentId);
            assertThat(reason).isEqualTo("simulated p1 live failure");
        } finally {
            jdbcTemplate.update("DELETE FROM processed_webhook_events WHERE event_key = ?", eventKey);
            jdbcTemplate.update("DELETE FROM payment_transactions WHERE id = ?", txnId);
            jdbcTemplate.update("DELETE FROM orders WHERE id = ?", orderId);
        }
    }

    @Test
    void refundProcessedWebhookNestedRequiresNewDoesNotSelfDeadlockOnLivePostgres() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String orderRef = "ORD-WHRFND-" + suffix;
        String gatewayOrderId = "order_whrfnd_" + suffix;
        String paymentId = "pay_whrfnd_" + suffix;
        String refundId = "rfnd_whrfnd_" + suffix;
        String eventKey = "rzp:evt_p1_rfnd_" + suffix;

        long orderId = insertOrder(orderRef, "PLACED", "ONLINE", "PAID");
        long txnId = insertTxn(orderId, orderRef, gatewayOrderId, paymentId, "CAPTURED", 10_000L);
        long refundRowId = insertRefund(orderId, orderRef, txnId, paymentId, "PENDING", "rfnd_live_" + suffix, 10_000L);

        try {
            String body = "{\"event\":\"refund.processed\",\"payload\":{\"refund\":{\"entity\":{"
                    + "\"id\":\"" + refundId + "\","
                    + "\"payment_id\":\"" + paymentId + "\"}}}}";
            byte[] raw = body.getBytes(StandardCharsets.UTF_8);
            String sig = RazorpayGatewayClient.computeHmacSha256Hex(WEBHOOK_SECRET, raw);

            long start = System.nanoTime();
            PaymentService.WebhookOutcome outcome = paymentService.handleRawWebhook(eventKey, sig, raw);
            long elapsedMs = (System.nanoTime() - start) / 1_000_000L;

            assertThat(outcome.statusCode()).isEqualTo(200);
            assertThat(outcome.status()).isEqualTo("OK");
            assertThat(elapsedMs).isLessThan(4_000L);

            String refundStatus = jdbcTemplate.queryForObject(
                    "SELECT status FROM payment_refunds WHERE id = ?", String.class, refundRowId);
            String refundGatewayId = jdbcTemplate.queryForObject(
                    "SELECT gateway_refund_id FROM payment_refunds WHERE id = ?", String.class, refundRowId);
            String orderPaymentStatus = jdbcTemplate.queryForObject(
                    "SELECT payment_status FROM orders WHERE id = ?", String.class, orderId);
            String txnStatus = jdbcTemplate.queryForObject(
                    "SELECT status FROM payment_transactions WHERE id = ?", String.class, txnId);
            assertThat(refundStatus).isEqualTo("PROCESSED");
            assertThat(refundGatewayId).isEqualTo(refundId);
            assertThat(orderPaymentStatus).isEqualTo("REFUNDED");
            assertThat(txnStatus).isEqualTo("REFUNDED");
        } finally {
            jdbcTemplate.update("DELETE FROM processed_webhook_events WHERE event_key = ?", eventKey);
            jdbcTemplate.update("DELETE FROM payment_refunds WHERE id = ?", refundRowId);
            jdbcTemplate.update("DELETE FROM payment_transactions WHERE id = ?", txnId);
            jdbcTemplate.update("DELETE FROM orders WHERE id = ?", orderId);
        }
    }

    private long insertOrder(String orderRef, String status, String paymentMethod, String paymentStatus) {
        Long id = jdbcTemplate.queryForObject(
                """
                INSERT INTO orders (order_reference, customer_id, store_id, status, payment_method, payment_status,
                                    total_amount, delivery_address, delivery_lat, delivery_lng, delivery_otp)
                VALUES (?, 5, 1, ?, ?, ?, 100.00, '12 MG Road', 26.8, 80.9, '1234')
                RETURNING id
                """,
                Long.class, orderRef, status, paymentMethod, paymentStatus);
        assertThat(id).isNotNull();
        return id;
    }

    private long insertTxn(long orderId, String orderRef, String gatewayOrderId,
                           String gatewayPaymentId, String status, long amountPaise) {
        Long id = jdbcTemplate.queryForObject(
                """
                INSERT INTO payment_transactions (order_id, order_reference, gateway_order_id, gateway_payment_id,
                                                  amount_paise, status, provider, currency, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, 'RAZORPAY', 'INR', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                RETURNING id
                """,
                Long.class, orderId, orderRef, gatewayOrderId, gatewayPaymentId, amountPaise, status);
        assertThat(id).isNotNull();
        return id;
    }

    private long insertRefund(long orderId, String orderRef, long txnId, String gatewayPaymentId,
                              String status, String idempotencyKey, long amountPaise) {
        Long id = jdbcTemplate.queryForObject(
                """
                INSERT INTO payment_refunds (order_id, order_reference, payment_transaction_id, gateway_payment_id,
                                             idempotency_key, amount_paise, status, reason, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, 'Customer cancelled', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                RETURNING id
                """,
                Long.class, orderId, orderRef, txnId, gatewayPaymentId, idempotencyKey, amountPaise, status);
        assertThat(id).isNotNull();
        return id;
    }
}
