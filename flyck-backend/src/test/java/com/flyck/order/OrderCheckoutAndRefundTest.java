package com.flyck.order;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.flyck.auth.repository.RiderProfileRepository;
import com.flyck.auth.repository.UserRepository;
import com.flyck.auth.security.AuthRateLimiter;
import com.flyck.cart.repository.CartItemRepository;
import com.flyck.cart.service.PricingEngineService;
import com.flyck.cart.service.PricingService;
import com.flyck.catalog.repository.ProductRepository;
import com.flyck.common.exception.GlobalExceptionHandler;
import com.flyck.inventory.repository.InventoryBatchRepository;
import com.flyck.inventory.service.InventoryService;
import com.flyck.notification.FlyckMailService;
import com.flyck.order.entity.Order;
import com.flyck.order.entity.Order.OrderStatus;
import com.flyck.order.entity.Order.PaymentMethod;
import com.flyck.order.entity.Order.PaymentStatus;
import com.flyck.order.entity.OrderItem;
import com.flyck.order.entity.OrderItem.PickItemStatus;
import com.flyck.order.repository.OrderRepository;
import com.flyck.order.repository.ProcessedWebhookEventRepository;
import com.flyck.order.service.OrderService;
import com.flyck.payment.entity.PaymentRefund;
import com.flyck.payment.service.PaymentService;
import com.flyck.realtime.service.OrderEventPublisher;
import com.flyck.storage.MediaStorageService;
import com.flyck.store.repository.DarkStoreRepository;
import com.flyck.store.service.GeofencingService;
import com.flyck.store.service.StoreCatalogService;

class OrderCheckoutAndRefundTest {

    private static final class Fixture {
        final OrderRepository orderRepo = Mockito.mock(OrderRepository.class);
        final InventoryService inventoryService = Mockito.mock(InventoryService.class);
        final PaymentService paymentService = Mockito.mock(PaymentService.class);
        final OrderEventPublisher eventPublisher = Mockito.mock(OrderEventPublisher.class);
        final ProductRepository productRepo = Mockito.mock(ProductRepository.class);
        final FlyckMailService mailService = Mockito.mock(FlyckMailService.class);
        final TransactionTemplate requiresNewTx = Mockito.mock(TransactionTemplate.class);
        final AtomicBoolean inTransaction = new AtomicBoolean(false);
        final Environment environment;
        final OrderService service;

        Fixture(String... activeProfiles) {
            MockEnvironment env = new MockEnvironment();
            if (activeProfiles.length > 0) {
                env.setActiveProfiles(activeProfiles);
            }
            this.environment = env;

            Mockito.when(requiresNewTx.execute(Mockito.any(TransactionCallback.class))).thenAnswer(inv -> {
                inTransaction.set(true);
                try {
                    TransactionCallback<?> callback = inv.getArgument(0);
                    return callback.doInTransaction(null);
                } finally {
                    inTransaction.set(false);
                }
            });
            Mockito.when(orderRepo.save(Mockito.any(Order.class))).thenAnswer(inv -> inv.getArgument(0));
            Mockito.when(paymentService.toPaise(Mockito.any(BigDecimal.class)))
                    .thenAnswer(inv -> ((BigDecimal) inv.getArgument(0)).movePointRight(2).longValueExact());

            this.service = new OrderService(
                    orderRepo,
                    Mockito.mock(ProcessedWebhookEventRepository.class),
                    Mockito.mock(CartItemRepository.class),
                    productRepo,
                    Mockito.mock(DarkStoreRepository.class),
                    Mockito.mock(RiderProfileRepository.class),
                    Mockito.mock(StoreCatalogService.class),
                    Mockito.mock(GeofencingService.class),
                    inventoryService,
                    Mockito.mock(InventoryBatchRepository.class),
                    eventPublisher,
                    Mockito.mock(PricingService.class),
                    Mockito.mock(PricingEngineService.class),
                    Mockito.mock(MediaStorageService.class),
                    paymentService,
                    Mockito.mock(StringRedisTemplate.class),
                    environment,
                    Mockito.mock(AuthRateLimiter.class),
                    requiresNewTx,
                    Mockito.mock(UserRepository.class),
                    mailService
            );
        }
    }

    private static Order paymentPendingOrder(String ref) {
        return Order.builder()
                .id(11L)
                .orderReference(ref)
                .customerId(5L)
                .storeId(2L)
                .deliveryAddress("12 MG Road")
                .deliveryLat(26.8)
                .deliveryLng(80.9)
                .totalAmount(new BigDecimal("199.00"))
                .paymentMethod(PaymentMethod.ONLINE)
                .paymentStatus(PaymentStatus.PENDING)
                .status(OrderStatus.PAYMENT_PENDING)
                .deliveryOtp("1234")
                .build();
    }

    private static Order paidPlacedOrder(String ref) {
        return Order.builder()
                .id(21L)
                .orderReference(ref)
                .customerId(5L)
                .storeId(2L)
                .deliveryAddress("12 MG Road")
                .deliveryLat(26.8)
                .deliveryLng(80.9)
                .totalAmount(new BigDecimal("200.00"))
                .paymentMethod(PaymentMethod.ONLINE)
                .paymentStatus(PaymentStatus.PAID)
                .status(OrderStatus.PLACED)
                .deliveryOtp("1234")
                .build();
    }

    @Test
    void switchToCodConfirmsHeldStockAbandonsCheckoutAndPlacesOrder() {
        Fixture fx = new Fixture("dev");
        Order order = paymentPendingOrder("ORD-SWITCH");
        Mockito.when(fx.orderRepo.lockByOrderReference("ORD-SWITCH")).thenReturn(Optional.of(order));
        Mockito.when(fx.orderRepo.findByOrderReference("ORD-SWITCH")).thenReturn(Optional.of(order));
        Mockito.when(fx.inventoryService.hasUnexpiredCheckoutHold("ORD-SWITCH")).thenReturn(true);

        Order switched = fx.service.switchToCod("ORD-SWITCH", 5L);

        assertThat(switched.getStatus()).isEqualTo(OrderStatus.PLACED);
        assertThat(switched.getPaymentMethod()).isEqualTo(PaymentMethod.COD);
        assertThat(switched.getPaymentStatus()).isEqualTo(PaymentStatus.PENDING);
        Mockito.verify(fx.paymentService).assertCodSwitchAllowed("ORD-SWITCH");
        Mockito.verify(fx.inventoryService).confirmOrder("ORD-SWITCH");
        Mockito.verify(fx.paymentService).abandonCreatedCheckoutTransactions("ORD-SWITCH");
        Mockito.verify(fx.inventoryService, Mockito.never()).releaseOrderReservations(Mockito.anyString(), Mockito.anyString());
        Mockito.verify(fx.eventPublisher).publishOrderUpdate(order);
    }

    @Test
    void switchToCodWithExpiredHoldCancelsOrderReleasesStockAndMapsTo409() {
        Fixture fx = new Fixture("dev");
        Order order = paymentPendingOrder("ORD-EXPIRED");
        Mockito.when(fx.orderRepo.lockByOrderReference("ORD-EXPIRED")).thenReturn(Optional.of(order));
        Mockito.when(fx.orderRepo.findByOrderReference("ORD-EXPIRED")).thenReturn(Optional.of(order));
        Mockito.when(fx.inventoryService.hasUnexpiredCheckoutHold("ORD-EXPIRED")).thenReturn(false);

        Throwable error = org.assertj.core.api.Assertions.catchThrowable(
                () -> fx.service.switchToCod("ORD-EXPIRED", 5L));

        assertThat(error).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("expired");
        assertThat(order.getStatus()).isEqualTo(OrderStatus.CANCELLED);
        assertThat(order.getPaymentStatus()).isEqualTo(PaymentStatus.FAILED);
        assertThat(order.getCancellationReason()).contains("expired");
        Mockito.verify(fx.inventoryService).releaseOrderReservations("ORD-EXPIRED", order.getCancellationReason());
        Mockito.verify(fx.inventoryService, Mockito.never()).confirmOrder(Mockito.anyString());
        Mockito.verify(fx.paymentService, Mockito.never()).abandonCreatedCheckoutTransactions(Mockito.anyString());

        var response = new GlobalExceptionHandler().handleConflict((IllegalStateException) error);
        assertThat(response.getStatusCode().value()).isEqualTo(409);
    }

    @Test
    void switchToCodRejectsCapturedPaymentWithoutMutatingOrder() {
        Fixture fx = new Fixture("dev");
        Order order = paymentPendingOrder("ORD-CAPTURED");
        Mockito.when(fx.orderRepo.lockByOrderReference("ORD-CAPTURED")).thenReturn(Optional.of(order));
        Mockito.doThrow(new IllegalStateException("Cannot switch to cash on delivery because payment is already CAPTURED"))
                .when(fx.paymentService).assertCodSwitchAllowed("ORD-CAPTURED");

        assertThatThrownBy(() -> fx.service.switchToCod("ORD-CAPTURED", 5L))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("CAPTURED");

        assertThat(order.getStatus()).isEqualTo(OrderStatus.PAYMENT_PENDING);
        assertThat(order.getPaymentMethod()).isEqualTo(PaymentMethod.ONLINE);
        Mockito.verify(fx.inventoryService, Mockito.never()).confirmOrder(Mockito.anyString());
        Mockito.verify(fx.orderRepo, Mockito.never()).save(order);
    }

    @Test
    void cancellationStagesRefundAndDispatchesOnlyAfterTransactionCompletes() {
        Fixture fx = new Fixture("dev");
        Order order = paidPlacedOrder("ORD-REAL");
        Mockito.when(fx.orderRepo.lockByOrderReference("ORD-REAL")).thenReturn(Optional.of(order));
        Mockito.when(fx.orderRepo.findByOrderReference("ORD-REAL")).thenReturn(Optional.of(order));

        PaymentRefund staged = PaymentRefund.builder()
                .id(55L)
                .orderId(21L)
                .orderReference("ORD-REAL")
                .gatewayPaymentId("pay_real_capture")
                .idempotencyKey("rfnd_ORD-REAL_1")
                .amountPaise(20000L)
                .status(PaymentRefund.RefundStatus.PENDING)
                .reason("Customer cancelled")
                .build();
        Mockito.when(fx.paymentService.stageRefundForOrder(order, "Customer cancelled")).thenReturn(staged);
        Mockito.when(fx.paymentService.findRefund(55L)).thenReturn(Optional.empty());
        Mockito.when(fx.paymentService.dispatchStagedRefund(55L)).thenAnswer(inv -> {
            assertThat(fx.inTransaction).isFalse();
            return staged;
        });

        Order cancelled = fx.service.cancelOrderUnified("ORD-REAL", "Customer cancelled");

        assertThat(cancelled.getStatus()).isEqualTo(OrderStatus.CANCELLED);
        assertThat(cancelled.getPaymentStatus()).isEqualTo(PaymentStatus.PAID);
        assertThat(cancelled.getRefundedAmount()).isEqualByComparingTo("0");
        Mockito.verify(fx.inventoryService).restockCancelledConfirmedOrder("ORD-REAL", "Customer cancelled");
        Mockito.verify(fx.paymentService).dispatchStagedRefund(55L);
        Mockito.verify(fx.eventPublisher).publishOrderUpdate(order);
    }

    @Test
    void gatewayFailureLeavesOrderCancelledAndStockRestored() {
        Fixture fx = new Fixture("dev");
        Order order = paidPlacedOrder("ORD-GWFAIL");
        Mockito.when(fx.orderRepo.lockByOrderReference("ORD-GWFAIL")).thenReturn(Optional.of(order));
        Mockito.when(fx.orderRepo.findByOrderReference("ORD-GWFAIL")).thenReturn(Optional.of(order));

        PaymentRefund staged = PaymentRefund.builder()
                .id(56L)
                .orderId(21L)
                .orderReference("ORD-GWFAIL")
                .gatewayPaymentId("pay_real_capture")
                .idempotencyKey("rfnd_ORD-GWFAIL_1")
                .amountPaise(20000L)
                .status(PaymentRefund.RefundStatus.PENDING)
                .reason("Customer cancelled")
                .build();
        Mockito.when(fx.paymentService.stageRefundForOrder(order, "Customer cancelled")).thenReturn(staged);
        Mockito.when(fx.paymentService.findRefund(56L)).thenReturn(Optional.empty());
        Mockito.when(fx.paymentService.dispatchStagedRefund(56L)).thenThrow(new RuntimeException("gateway down"));

        Order cancelled = fx.service.cancelOrderUnified("ORD-GWFAIL", "Customer cancelled");

        assertThat(cancelled.getStatus()).isEqualTo(OrderStatus.CANCELLED);
        assertThat(cancelled.getPaymentStatus()).isEqualTo(PaymentStatus.PAID);
        Mockito.verify(fx.inventoryService).restockCancelledConfirmedOrder("ORD-GWFAIL", "Customer cancelled");
        Mockito.verify(fx.paymentService).dispatchStagedRefund(56L);
    }

    @Test
    void realOnlineOrderWithoutGatewayIdStaysPaidAndNeverFakesRefundedInProd() {
        Fixture fx = new Fixture("prod");
        Order order = paidPlacedOrder("ORD-REAL");
        Mockito.when(fx.orderRepo.lockByOrderReference("ORD-REAL")).thenReturn(Optional.of(order));
        Mockito.when(fx.orderRepo.findByOrderReference("ORD-REAL")).thenReturn(Optional.of(order));
        Mockito.when(fx.paymentService.stageRefundForOrder(order, "Customer cancelled")).thenReturn(null);

        Order cancelled = fx.service.cancelOrderUnified("ORD-REAL", "Customer cancelled");

        assertThat(cancelled.getStatus()).isEqualTo(OrderStatus.CANCELLED);
        assertThat(cancelled.getPaymentStatus()).isEqualTo(PaymentStatus.PAID);
        assertThat(cancelled.getRefundedAmount()).isEqualByComparingTo("0");
        Mockito.verify(fx.inventoryService).restockCancelledConfirmedOrder("ORD-REAL", "Customer cancelled");
        Mockito.verify(fx.paymentService, Mockito.never()).dispatchStagedRefund(Mockito.any());
    }

    @Test
    void syntheticDevOrderWithoutGatewayStillUsesLocalDemoRefundBookkeeping() {
        Fixture fx = new Fixture("dev");
        Order order = paidPlacedOrder("SPLIT-DEV1");
        Mockito.when(fx.orderRepo.lockByOrderReference("SPLIT-DEV1")).thenReturn(Optional.of(order));
        Mockito.when(fx.orderRepo.findByOrderReference("SPLIT-DEV1")).thenReturn(Optional.of(order));
        Mockito.when(fx.paymentService.stageRefundForOrder(order, "Customer cancelled")).thenReturn(null);

        Order cancelled = fx.service.cancelOrderUnified("SPLIT-DEV1", "Customer cancelled");

        assertThat(cancelled.getStatus()).isEqualTo(OrderStatus.CANCELLED);
        assertThat(cancelled.getPaymentStatus()).isEqualTo(PaymentStatus.REFUNDED);
        assertThat(cancelled.getRefundedAmount()).isEqualByComparingTo("200.00");
    }

    @Test
    void unavailablePickItemStagesPartialRefundAndDispatchesAfterCommit() {
        Fixture fx = new Fixture("dev");
        OrderItem item = OrderItem.builder()
                .id(11L)
                .sku("SKU-A")
                .productName("Milk")
                .unit("1L")
                .quantity(2)
                .unitPrice(new BigDecimal("59.00"))
                .lineTotal(new BigDecimal("118.00"))
                .pickStatus(PickItemStatus.PENDING)
                .build();
        Order order = Order.builder()
                .id(31L)
                .orderReference("ORD-PICK")
                .customerId(5L)
                .storeId(2L)
                .deliveryAddress("12 MG Road")
                .deliveryLat(26.8)
                .deliveryLng(80.9)
                .totalAmount(new BigDecimal("200.00"))
                .refundedAmount(BigDecimal.ZERO)
                .paymentMethod(PaymentMethod.ONLINE)
                .paymentStatus(PaymentStatus.PAID)
                .status(OrderStatus.PICKING)
                .deliveryOtp("1234")
                .items(new ArrayList<>(List.of(item)))
                .build();
        item.setOrder(order);

        Mockito.when(fx.orderRepo.lockByOrderReference("ORD-PICK")).thenReturn(Optional.of(order));
        Mockito.when(fx.orderRepo.findByOrderReference("ORD-PICK")).thenReturn(Optional.of(order));
        PaymentRefund staged = PaymentRefund.builder()
                .id(77L)
                .orderId(31L)
                .orderReference("ORD-PICK")
                .gatewayPaymentId("pay_real_capture")
                .idempotencyKey("rfnd_partial")
                .amountPaise(11800L)
                .status(PaymentRefund.RefundStatus.PENDING)
                .build();
        ArgumentCaptor<String> eventKeyCap = ArgumentCaptor.forClass(String.class);
        Mockito.when(fx.paymentService.stagePartialRefund(
                Mockito.eq(order), Mockito.eq(11800L), eventKeyCap.capture(), Mockito.anyString()))
                .thenReturn(staged);
        Mockito.when(fx.paymentService.findRefund(77L)).thenReturn(Optional.empty());
        Mockito.when(fx.paymentService.dispatchStagedRefund(77L)).thenReturn(staged);

        TransactionSynchronizationManager.initSynchronization();
        try {
            Order saved = fx.service.resolveUnavailablePickItem("ORD-PICK", 11L, 2L, null, true);

            assertThat(saved.getStatus()).isEqualTo(OrderStatus.PICKING);
            assertThat(saved.getTotalAmount()).isEqualByComparingTo("82.00");
            assertThat(item.getPickStatus()).isEqualTo(PickItemStatus.UNAVAILABLE_REFUNDED);
            assertThat(eventKeyCap.getValue()).isEqualTo("pick-unavailable:11:SKU-A");
            Mockito.verify(fx.paymentService, Mockito.never()).dispatchStagedRefund(77L);

            List<TransactionSynchronization> syncs = TransactionSynchronizationManager.getSynchronizations();
            assertThat(syncs).isNotEmpty();
            syncs.forEach(TransactionSynchronization::afterCommit);

            Mockito.verify(fx.paymentService).dispatchStagedRefund(77L);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }
}
