package com.flyck.payment;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;

import com.flyck.inventory.service.InventoryService;
import com.flyck.order.entity.Order;
import com.flyck.order.entity.Order.OrderStatus;
import com.flyck.order.entity.Order.PaymentStatus;
import com.flyck.order.entity.Order.PaymentMethod;
import com.flyck.order.repository.OrderRepository;
import com.flyck.payment.entity.PaymentRefund;
import com.flyck.payment.entity.PaymentRefund.RefundStatus;
import com.flyck.payment.entity.PaymentTransaction;
import com.flyck.payment.entity.PaymentTransaction.TxnStatus;
import com.flyck.payment.repository.PaymentRefundRepository;
import com.flyck.payment.repository.PaymentTransactionRepository;
import com.flyck.payment.service.PaymentService;
import com.flyck.payment.service.RazorpayConfig;
import com.flyck.payment.service.RazorpayGatewayClient;
import com.flyck.realtime.service.OrderEventPublisher;

class PaymentServiceRefundTest {

    private static final String WEBHOOK_SECRET = "whsec_unit_test_secret";

    private static final class Fixture {
        final OrderRepository orderRepo = Mockito.mock(OrderRepository.class);
        final PaymentTransactionRepository txnRepo = Mockito.mock(PaymentTransactionRepository.class);
        final PaymentRefundRepository refundRepo = Mockito.mock(PaymentRefundRepository.class);
        final InventoryService inventoryService = Mockito.mock(InventoryService.class);
        final OrderEventPublisher eventPublisher = Mockito.mock(OrderEventPublisher.class);
        final JdbcTemplate jdbc = Mockito.mock(JdbcTemplate.class);
        final RazorpayConfig config;
        final RazorpayGatewayClient gatewayClient;
        final PaymentService service;

        Fixture() {
            MockEnvironment env = new MockEnvironment();
            env.setActiveProfiles("dev");
            this.config = new RazorpayConfig(env);
            ReflectionTestUtils.setField(config, "provider", "razorpay");
            ReflectionTestUtils.setField(config, "keyId", "rzp_test_unit");
            ReflectionTestUtils.setField(config, "keySecret", "key_secret_unit");
            ReflectionTestUtils.setField(config, "webhookSecret", WEBHOOK_SECRET);
            ReflectionTestUtils.setField(config, "baseUrl", "https://api.razorpay.com");
            this.gatewayClient = new RazorpayGatewayClient(config);
            this.service = new PaymentService(
                    config, gatewayClient, txnRepo, refundRepo, orderRepo,
                    inventoryService, eventPublisher, jdbc);
        }
    }

    private static String failedPayload(String gatewayOrderId) {
        return "{\"event\":\"payment.failed\",\"payload\":{\"payment\":{\"entity\":{"
                + "\"id\":\"pay_failed_1\",\"order_id\":\"" + gatewayOrderId + "\","
                + "\"error_description\":\"Card declined\"}}}}";
    }

    @Test
    void latePaymentFailedWebhookIsIgnoredForCapturedRefundedAndAuthorizedTransactions() {
        Fixture fx = new Fixture();
        Mockito.when(fx.jdbc.update(Mockito.anyString(), Mockito.any(), Mockito.any(), Mockito.any()))
                .thenReturn(1);
        int eventSeq = 0;

        for (TxnStatus protectedStatus : List.of(
                TxnStatus.CAPTURED, TxnStatus.REFUNDED, TxnStatus.AUTHORIZED)) {
            String gatewayOrderId = "order_" + protectedStatus.name().toLowerCase();
            PaymentTransaction txn = PaymentTransaction.builder()
                    .id(100L + eventSeq)
                    .orderId(1L)
                    .orderReference("ORD-LATE")
                    .gatewayOrderId(gatewayOrderId)
                    .gatewayPaymentId("pay_captured_" + eventSeq)
                    .amountPaise(19900L)
                    .status(protectedStatus)
                    .build();
            Mockito.when(fx.txnRepo.findByGatewayOrderId(gatewayOrderId))
                    .thenReturn(Optional.of(txn));

            byte[] raw = failedPayload(gatewayOrderId).getBytes(StandardCharsets.UTF_8);
            String signature = RazorpayGatewayClient.computeHmacSha256Hex(WEBHOOK_SECRET, raw);
            var outcome = fx.service.handleRawWebhook("evt_late_" + (++eventSeq), signature, raw);

            assertThat(outcome.statusCode()).isEqualTo(200);
            assertThat(txn.getStatus()).isEqualTo(protectedStatus);
            assertThat(txn.getFailureReason()).isNull();
        }

        Mockito.verify(fx.txnRepo, Mockito.never()).save(Mockito.any());
        Mockito.verify(fx.orderRepo, Mockito.never()).findByOrderReference(Mockito.anyString());
    }

    @Test
    void paymentFailedForCreatedTransactionRecordsFailure() {
        Fixture fx = new Fixture();
        Mockito.when(fx.jdbc.update(Mockito.anyString(), Mockito.any(), Mockito.any(), Mockito.any()))
                .thenReturn(1);
        PaymentTransaction txn = PaymentTransaction.builder()
                .id(10L)
                .orderId(2L)
                .orderReference("ORD-CREATED")
                .gatewayOrderId("order_created")
                .status(TxnStatus.CREATED)
                .build();
        Order pending = Order.builder()
                .id(2L).orderReference("ORD-CREATED").customerId(5L).storeId(2L)
                .status(OrderStatus.PAYMENT_PENDING).paymentStatus(PaymentStatus.PENDING)
                .paymentMethod(PaymentMethod.ONLINE).totalAmount(new BigDecimal("199.00"))
                .build();
        Mockito.when(fx.txnRepo.findByGatewayOrderId("order_created")).thenReturn(Optional.of(txn));
        Mockito.when(fx.orderRepo.findByOrderReference("ORD-CREATED")).thenReturn(Optional.of(pending));
        Mockito.when(fx.txnRepo.save(Mockito.any(PaymentTransaction.class))).thenAnswer(inv -> inv.getArgument(0));

        byte[] raw = failedPayload("order_created").getBytes(StandardCharsets.UTF_8);
        String signature = RazorpayGatewayClient.computeHmacSha256Hex(WEBHOOK_SECRET, raw);
        var outcome = fx.service.handleRawWebhook("evt_created_failed", signature, raw);

        assertThat(outcome.statusCode()).isEqualTo(200);
        assertThat(txn.getStatus()).isEqualTo(TxnStatus.FAILED);
        assertThat(txn.getGatewayPaymentId()).isEqualTo("pay_failed_1");
        assertThat(txn.getFailureReason()).isEqualTo("Card declined");
        Mockito.verify(fx.txnRepo).save(txn);
    }

    @Test
    void cumulativePartialRefundsOnlyFlipOrderAndTransactionAtFullCapture() {
        Fixture fx = new Fixture();
        Order order = Order.builder()
                .id(1L).orderReference("ORD-PART").customerId(5L).storeId(2L)
                .totalAmount(new BigDecimal("100.00"))
                .refundedAmount(BigDecimal.ZERO)
                .paymentMethod(PaymentMethod.ONLINE)
                .paymentStatus(PaymentStatus.PAID)
                .status(OrderStatus.PLACED)
                .build();
        PaymentTransaction txn = PaymentTransaction.builder()
                .id(10L).orderId(1L).orderReference("ORD-PART")
                .gatewayOrderId("order_part").gatewayPaymentId("pay_real")
                .amountPaise(10000L).status(TxnStatus.CAPTURED)
                .build();
        PaymentRefund first = PaymentRefund.builder()
                .id(1L).orderId(1L).orderReference("ORD-PART").paymentTransactionId(10L)
                .gatewayPaymentId("pay_real").idempotencyKey("k1")
                .amountPaise(5000L).status(RefundStatus.PROCESSED)
                .build();

        Mockito.when(fx.orderRepo.findByOrderReference("ORD-PART")).thenReturn(Optional.of(order));
        Mockito.when(fx.orderRepo.save(Mockito.any(Order.class))).thenAnswer(inv -> inv.getArgument(0));
        Mockito.when(fx.txnRepo.findTopByOrderReferenceOrderByIdDesc("ORD-PART"))
                .thenReturn(Optional.of(txn));
        Mockito.when(fx.refundRepo.findByOrderReferenceOrderByIdDesc("ORD-PART"))
                .thenReturn(List.of(first));

        ReflectionTestUtils.invokeMethod(fx.service, "applyProcessedRefund", first);

        assertThat(order.getPaymentStatus()).isEqualTo(PaymentStatus.PAID);
        assertThat(order.getRefundedAmount()).isEqualByComparingTo("50.00");
        assertThat(txn.getStatus()).isEqualTo(TxnStatus.CAPTURED);
        Mockito.verify(fx.txnRepo, Mockito.never()).save(Mockito.any());

        PaymentRefund second = PaymentRefund.builder()
                .id(2L).orderId(1L).orderReference("ORD-PART").paymentTransactionId(10L)
                .gatewayPaymentId("pay_real").idempotencyKey("k2")
                .amountPaise(5000L).status(RefundStatus.PROCESSED)
                .build();
        Mockito.when(fx.refundRepo.findByOrderReferenceOrderByIdDesc("ORD-PART"))
                .thenReturn(List.of(second, first));
        Mockito.when(fx.txnRepo.findById(10L)).thenReturn(Optional.of(txn));
        Mockito.when(fx.txnRepo.save(Mockito.any(PaymentTransaction.class))).thenAnswer(inv -> inv.getArgument(0));

        ReflectionTestUtils.invokeMethod(fx.service, "applyProcessedRefund", second);

        assertThat(order.getPaymentStatus()).isEqualTo(PaymentStatus.REFUNDED);
        assertThat(order.getRefundedAmount()).isEqualByComparingTo("100.00");
        assertThat(txn.getStatus()).isEqualTo(TxnStatus.REFUNDED);
        Mockito.verify(fx.txnRepo).save(txn);
    }

    @Test
    void codSwitchRejectsCapturedAuthorizedAndRefundedTransactions() {
        Fixture fx = new Fixture();
        for (TxnStatus status : List.of(TxnStatus.CAPTURED, TxnStatus.AUTHORIZED, TxnStatus.REFUNDED)) {
            PaymentTransaction txn = PaymentTransaction.builder()
                    .id(1L).orderId(1L).orderReference("ORD-COD")
                    .gatewayOrderId("order_cod").status(status).amountPaise(10000L).build();
            Mockito.when(fx.txnRepo.findByOrderReferenceOrderByIdDesc("ORD-COD"))
                    .thenReturn(List.of(txn));

            assertThatThrownBy(() -> fx.service.assertCodSwitchAllowed("ORD-COD"))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining(status.name());
        }
    }

    @Test
    void codSwitchAllowsCreatedPaymentAndAbandonsIt() {
        Fixture fx = new Fixture();
        PaymentTransaction txn = PaymentTransaction.builder()
                .id(2L).orderId(1L).orderReference("ORD-COD-OK")
                .gatewayOrderId("order_cod_ok").status(TxnStatus.CREATED).amountPaise(10000L).build();
        Mockito.when(fx.txnRepo.findByOrderReferenceOrderByIdDesc("ORD-COD-OK"))
                .thenReturn(List.of(txn));
        Mockito.when(fx.txnRepo.save(Mockito.any(PaymentTransaction.class))).thenAnswer(inv -> inv.getArgument(0));

        assertThatCode(() -> fx.service.assertCodSwitchAllowed("ORD-COD-OK"))
                .doesNotThrowAnyException();

        fx.service.abandonCreatedCheckoutTransactions("ORD-COD-OK");

        assertThat(txn.getStatus()).isEqualTo(TxnStatus.FAILED);
        assertThat(txn.getFailureReason()).contains("switched to COD");
        Mockito.verify(fx.txnRepo).save(txn);
    }

    @Test
    void partialRefundIdempotencyKeyIsDeterministicAndUniquePerTicketEvent() {
        String first = PaymentService.partialRefundIdempotencyKey("ORD-1", "support-instant:SUP-A:SKU-1");
        String replay = PaymentService.partialRefundIdempotencyKey("ORD-1", "support-instant:SUP-A:SKU-1");
        String anotherTicket = PaymentService.partialRefundIdempotencyKey("ORD-1", "support-instant:SUP-B:SKU-1");
        String pickEvent = PaymentService.partialRefundIdempotencyKey("ORD-1", "pick-unavailable:11:SKU-1");

        assertThat(first).isEqualTo(replay);
        assertThat(first).isNotEqualTo(anotherTicket);
        assertThat(first).isNotEqualTo(pickEvent);
        assertThat(first).startsWith("rfnd_p_ORD-1_");
        assertThat(first.length()).isLessThanOrEqualTo(128);
    }

    @Test
    void stageRefundForOrderOnlyStagesRealGatewayCaptureAndSkipsDemoPaymentIds() {
        Fixture fx = new Fixture();
        Order order = Order.builder()
                .id(1L).orderReference("ORD-STAGE").customerId(5L).storeId(2L)
                .totalAmount(new BigDecimal("199.00"))
                .paymentMethod(PaymentMethod.ONLINE)
                .paymentStatus(PaymentStatus.PAID)
                .status(OrderStatus.PLACED)
                .build();
        PaymentTransaction real = PaymentTransaction.builder()
                .id(10L).orderId(1L).orderReference("ORD-STAGE")
                .gatewayOrderId("order_stage").gatewayPaymentId("pay_real_stage")
                .amountPaise(19900L).status(TxnStatus.CAPTURED).build();
        Mockito.when(fx.txnRepo.findTopByOrderReferenceOrderByIdDesc("ORD-STAGE"))
                .thenReturn(Optional.of(real));
        Mockito.when(fx.refundRepo.findByIdempotencyKey(Mockito.anyString()))
                .thenReturn(Optional.empty());
        Mockito.when(fx.refundRepo.save(Mockito.any(PaymentRefund.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        PaymentRefund staged = fx.service.stageRefundForOrder(order, "Cancelled");

        assertThat(staged).isNotNull();
        assertThat(staged.getStatus()).isEqualTo(RefundStatus.PENDING);
        assertThat(staged.getGatewayPaymentId()).isEqualTo("pay_real_stage");
        assertThat(staged.getAmountPaise()).isEqualTo(19900L);
        assertThat(staged.getIdempotencyKey()).startsWith("rfnd_ORD-STAGE_");

        PaymentTransaction demo = PaymentTransaction.builder()
                .id(11L).orderId(1L).orderReference("ORD-STAGE")
                .gatewayOrderId("order_stage").gatewayPaymentId("pay_demo_123")
                .amountPaise(19900L).status(TxnStatus.CAPTURED).build();
        Mockito.when(fx.txnRepo.findTopByOrderReferenceOrderByIdDesc("ORD-STAGE"))
                .thenReturn(Optional.of(demo));

        assertThat(fx.service.stageRefundForOrder(order, "Cancelled")).isNull();
        assertThat(fx.service.stagePartialRefund(order, 1000L, "event-1", "Partial")).isNull();
    }
}
