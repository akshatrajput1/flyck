package com.flyck.payment;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.mockito.Mockito;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;

import com.flyck.inventory.service.InventoryService;
import com.flyck.order.entity.Order;
import com.flyck.order.entity.Order.OrderStatus;
import com.flyck.order.entity.Order.PaymentMethod;
import com.flyck.order.entity.Order.PaymentStatus;
import com.flyck.order.repository.OrderRepository;
import com.flyck.payment.dto.PaymentDtos.OnlinePaymentInitResponse;
import com.flyck.payment.entity.PaymentRefund;
import com.flyck.payment.entity.PaymentRefund.RefundStatus;
import com.flyck.payment.entity.PaymentTransaction;
import com.flyck.payment.entity.PaymentTransaction.TxnStatus;
import com.flyck.payment.repository.PaymentRefundRepository;
import com.flyck.payment.repository.PaymentTransactionRepository;
import com.flyck.payment.service.PaymentService;
import com.flyck.payment.service.RazorpayConfig;
import com.flyck.payment.service.RazorpayGatewayClient;
import com.flyck.payment.service.RazorpayGatewayClient.GatewayOrderResult;
import com.flyck.realtime.service.OrderEventPublisher;

class PaymentServiceRaceAndInitiationTest {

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
            this.gatewayClient = Mockito.spy(new RazorpayGatewayClient(config));
            this.service = new PaymentService(
                    config, gatewayClient, txnRepo, refundRepo, orderRepo,
                    inventoryService, eventPublisher, jdbc);
        }
    }

    private static Order paymentPendingOrder(Long id, String ref, Long storeId, String total) {
        return Order.builder()
                .id(id).orderReference(ref).customerId(5L).storeId(storeId)
                .status(OrderStatus.PAYMENT_PENDING).paymentStatus(PaymentStatus.PENDING)
                .paymentMethod(PaymentMethod.ONLINE).totalAmount(new BigDecimal(total))
                .build();
    }

    private static String failedPayload(String gatewayOrderId) {
        return "{\"event\":\"payment.failed\",\"payload\":{\"payment\":{\"entity\":{"
                + "\"id\":\"pay_failed_late\",\"order_id\":\"" + gatewayOrderId + "\","
                + "\"error_description\":\"Card declined\"}}}}";
    }

    @Test
    void lateFailedWebhookCannotOverwriteCapturedTransactionReReadUnderOrderLock() {
        Fixture fx = new Fixture();
        Mockito.when(fx.jdbc.update(Mockito.anyString(), Mockito.any(), Mockito.any(), Mockito.any()))
                .thenReturn(1);

        PaymentTransaction staleHint = PaymentTransaction.builder()
                .id(10L).orderId(2L).orderReference("ORD-RACE")
                .gatewayOrderId("order_race").status(TxnStatus.CREATED)
                .build();
        PaymentTransaction freshCaptured = PaymentTransaction.builder()
                .id(10L).orderId(2L).orderReference("ORD-RACE")
                .gatewayOrderId("order_race").gatewayPaymentId("pay_cap")
                .status(TxnStatus.CAPTURED)
                .build();
        Order pending = paymentPendingOrder(2L, "ORD-RACE", 2L, "199.00");

        Mockito.when(fx.txnRepo.findByGatewayOrderId("order_race")).thenReturn(Optional.of(staleHint));
        Mockito.when(fx.orderRepo.lockByOrderReference("ORD-RACE")).thenReturn(Optional.of(pending));
        Mockito.when(fx.txnRepo.findById(10L)).thenReturn(Optional.of(freshCaptured));

        byte[] raw = failedPayload("order_race").getBytes(StandardCharsets.UTF_8);
        String signature = RazorpayGatewayClient.computeHmacSha256Hex(WEBHOOK_SECRET, raw);
        var outcome = fx.service.handleRawWebhook("evt_race_failed", signature, raw);

        assertThat(outcome.statusCode()).isEqualTo(200);
        assertThat(freshCaptured.getStatus()).isEqualTo(TxnStatus.CAPTURED);
        assertThat(freshCaptured.getFailureReason()).isNull();
        assertThat(freshCaptured.getGatewayPaymentId()).isEqualTo("pay_cap");
        assertThat(staleHint.getStatus()).isEqualTo(TxnStatus.CREATED);

        InOrder inOrder = Mockito.inOrder(fx.orderRepo, fx.txnRepo);
        inOrder.verify(fx.orderRepo).lockByOrderReference("ORD-RACE");
        inOrder.verify(fx.txnRepo).findById(10L);
        Mockito.verify(fx.txnRepo, Mockito.never()).save(Mockito.any());
    }

    @Test
    void lateFailedWebhookSkipsFinalizedOrderWithoutTouchingTransaction() {
        Fixture fx = new Fixture();
        Mockito.when(fx.jdbc.update(Mockito.anyString(), Mockito.any(), Mockito.any(), Mockito.any()))
                .thenReturn(1);

        PaymentTransaction staleHint = PaymentTransaction.builder()
                .id(11L).orderId(2L).orderReference("ORD-PAID")
                .gatewayOrderId("order_paid").status(TxnStatus.CREATED)
                .build();
        Order placed = Order.builder()
                .id(2L).orderReference("ORD-PAID").customerId(5L).storeId(2L)
                .status(OrderStatus.PLACED).paymentStatus(PaymentStatus.PAID)
                .paymentMethod(PaymentMethod.ONLINE).totalAmount(new BigDecimal("199.00"))
                .build();

        Mockito.when(fx.txnRepo.findByGatewayOrderId("order_paid")).thenReturn(Optional.of(staleHint));
        Mockito.when(fx.orderRepo.lockByOrderReference("ORD-PAID")).thenReturn(Optional.of(placed));

        byte[] raw = failedPayload("order_paid").getBytes(StandardCharsets.UTF_8);
        String signature = RazorpayGatewayClient.computeHmacSha256Hex(WEBHOOK_SECRET, raw);
        var outcome = fx.service.handleRawWebhook("evt_paid_failed", signature, raw);

        assertThat(outcome.statusCode()).isEqualTo(200);
        assertThat(staleHint.getStatus()).isEqualTo(TxnStatus.CREATED);
        assertThat(staleHint.getFailureReason()).isNull();
        assertThat(placed.getPaymentStatus()).isEqualTo(PaymentStatus.PAID);
        Mockito.verify(fx.orderRepo).lockByOrderReference("ORD-PAID");
        Mockito.verify(fx.txnRepo, Mockito.never()).save(Mockito.any());
    }

    @Test
    void duplicateInitiateOnlinePaymentReusesCreatedTransactionWithoutSecondGatewayCall() {
        Fixture fx = new Fixture();
        Order order = paymentPendingOrder(2L, "ORD-INIT", 2L, "199.00");
        AtomicReference<PaymentTransaction> stored = new AtomicReference<>();

        Mockito.when(fx.orderRepo.lockByOrderReference("ORD-INIT")).thenReturn(Optional.of(order));
        Mockito.when(fx.txnRepo.findTopByOrderReferenceOrderByIdDesc("ORD-INIT"))
                .thenAnswer(inv -> Optional.ofNullable(stored.get()));
        Mockito.when(fx.txnRepo.save(Mockito.any(PaymentTransaction.class))).thenAnswer(inv -> {
            PaymentTransaction txn = inv.getArgument(0);
            txn.setId(77L);
            stored.set(txn);
            return txn;
        });
        Mockito.doReturn(new GatewayOrderResult("order_init_1", 19900L, "INR", "created"))
                .when(fx.gatewayClient).createOrder(
                        Mockito.anyLong(), Mockito.anyString(), Mockito.eq("ORD-INIT"), Mockito.anyMap());

        OnlinePaymentInitResponse first = fx.service.initiateOnlinePayment(order);
        OnlinePaymentInitResponse second = fx.service.initiateOnlinePayment(order);

        assertThat(first.razorpayOrderId()).isEqualTo("order_init_1");
        assertThat(second).isEqualTo(first);
        assertThat(second.amountPaise()).isEqualTo(19900L);
        assertThat(second.keyId()).isEqualTo("rzp_test_unit");
        Mockito.verify(fx.gatewayClient, Mockito.times(1)).createOrder(
                Mockito.anyLong(), Mockito.anyString(), Mockito.eq("ORD-INIT"), Mockito.anyMap());
        Mockito.verify(fx.txnRepo, Mockito.times(1)).save(Mockito.any(PaymentTransaction.class));
    }

    @Test
    void initiationCallsGatewayOutsideOrderLockAndReusesConcurrentCreatedTransaction() {
        Fixture fx = new Fixture();
        Order order = paymentPendingOrder(2L, "ORD-CONC", 2L, "199.00");
        PaymentTransaction concurrent = PaymentTransaction.builder()
                .id(88L).orderId(2L).orderReference("ORD-CONC")
                .gatewayOrderId("order_other").amountPaise(19900L).currency("INR")
                .status(TxnStatus.CREATED)
                .build();

        Mockito.when(fx.orderRepo.lockByOrderReference("ORD-CONC")).thenReturn(Optional.of(order));
        Mockito.when(fx.txnRepo.findTopByOrderReferenceOrderByIdDesc("ORD-CONC"))
                .thenReturn(Optional.empty(), Optional.of(concurrent));
        Mockito.doReturn(new GatewayOrderResult("order_mine", 19900L, "INR", "created"))
                .when(fx.gatewayClient).createOrder(
                        Mockito.anyLong(), Mockito.anyString(), Mockito.eq("ORD-CONC"), Mockito.anyMap());

        OnlinePaymentInitResponse response = fx.service.initiateOnlinePayment(order);

        assertThat(response.razorpayOrderId()).isEqualTo("order_other");
        assertThat(response.orderReference()).isEqualTo("ORD-CONC");
        Mockito.verify(fx.txnRepo, Mockito.never()).save(Mockito.any());

        InOrder inOrder = Mockito.inOrder(fx.orderRepo, fx.gatewayClient);
        inOrder.verify(fx.orderRepo).lockByOrderReference("ORD-CONC");
        inOrder.verify(fx.gatewayClient).createOrder(
                Mockito.anyLong(), Mockito.anyString(), Mockito.eq("ORD-CONC"), Mockito.anyMap());
        inOrder.verify(fx.orderRepo).lockByOrderReference("ORD-CONC");
    }

    @Test
    void refundProcessedWebhookLocksOrderAndReReadsRefundBeforeApplying() {
        Fixture fx = new Fixture();
        Mockito.when(fx.jdbc.update(Mockito.anyString(), Mockito.any(), Mockito.any(), Mockito.any()))
                .thenReturn(1);

        Order order = Order.builder()
                .id(1L).orderReference("ORD-R").customerId(5L).storeId(2L)
                .totalAmount(new BigDecimal("100.00")).refundedAmount(BigDecimal.ZERO)
                .paymentMethod(PaymentMethod.ONLINE).paymentStatus(PaymentStatus.PAID)
                .status(OrderStatus.PLACED)
                .build();
        PaymentTransaction txn = PaymentTransaction.builder()
                .id(10L).orderId(1L).orderReference("ORD-R")
                .gatewayOrderId("order_r").gatewayPaymentId("pay_1")
                .amountPaise(10000L).status(TxnStatus.CAPTURED)
                .build();
        PaymentRefund hint = PaymentRefund.builder()
                .id(5L).orderId(1L).orderReference("ORD-R").paymentTransactionId(10L)
                .gatewayPaymentId("pay_1").idempotencyKey("rfnd_r")
                .amountPaise(10000L).status(RefundStatus.PENDING)
                .build();
        PaymentRefund fresh = PaymentRefund.builder()
                .id(5L).orderId(1L).orderReference("ORD-R").paymentTransactionId(10L)
                .gatewayPaymentId("pay_1").idempotencyKey("rfnd_r")
                .amountPaise(10000L).status(RefundStatus.PENDING)
                .build();

        Mockito.when(fx.refundRepo.findByGatewayRefundId("rfnd_1")).thenReturn(Optional.of(hint));
        Mockito.when(fx.orderRepo.lockByOrderReference("ORD-R")).thenReturn(Optional.of(order));
        Mockito.when(fx.refundRepo.findById(5L)).thenReturn(Optional.of(fresh));
        Mockito.when(fx.refundRepo.save(Mockito.any(PaymentRefund.class))).thenAnswer(inv -> inv.getArgument(0));
        Mockito.when(fx.refundRepo.findByOrderReferenceOrderByIdDesc("ORD-R")).thenReturn(List.of(fresh));
        Mockito.when(fx.txnRepo.findTopByOrderReferenceOrderByIdDesc("ORD-R")).thenReturn(Optional.of(txn));
        Mockito.when(fx.txnRepo.findById(10L)).thenReturn(Optional.of(txn));
        Mockito.when(fx.txnRepo.save(Mockito.any(PaymentTransaction.class))).thenAnswer(inv -> inv.getArgument(0));
        Mockito.when(fx.orderRepo.save(Mockito.any(Order.class))).thenAnswer(inv -> inv.getArgument(0));

        String body = "{\"event\":\"refund.processed\",\"payload\":{\"refund\":{\"entity\":{"
                + "\"id\":\"rfnd_1\",\"payment_id\":\"pay_1\"}}}}";
        byte[] raw = body.getBytes(StandardCharsets.UTF_8);
        String signature = RazorpayGatewayClient.computeHmacSha256Hex(WEBHOOK_SECRET, raw);
        var outcome = fx.service.handleRawWebhook("evt_refund_processed", signature, raw);

        assertThat(outcome.statusCode()).isEqualTo(200);
        assertThat(fresh.getStatus()).isEqualTo(RefundStatus.PROCESSED);
        assertThat(fresh.getGatewayRefundId()).isEqualTo("rfnd_1");
        assertThat(order.getRefundedAmount()).isEqualByComparingTo("100.00");
        assertThat(order.getPaymentStatus()).isEqualTo(PaymentStatus.REFUNDED);
        assertThat(txn.getStatus()).isEqualTo(TxnStatus.REFUNDED);

        InOrder inOrder = Mockito.inOrder(fx.orderRepo, fx.refundRepo);
        inOrder.verify(fx.orderRepo).lockByOrderReference("ORD-R");
        inOrder.verify(fx.refundRepo).findById(5L);
        Mockito.verify(fx.eventPublisher).publishOrderUpdate(order);
    }
}
