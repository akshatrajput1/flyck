package com.flyck.order;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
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
import com.flyck.inventory.repository.InventoryBatchRepository;
import com.flyck.inventory.service.InventoryService;
import com.flyck.notification.FlyckMailService;
import com.flyck.order.dto.PaymentWebhookRequest;
import com.flyck.order.entity.Order;
import com.flyck.order.entity.Order.OrderStatus;
import com.flyck.order.entity.Order.PaymentMethod;
import com.flyck.order.entity.Order.PaymentStatus;
import com.flyck.order.entity.ProcessedWebhookEvent;
import com.flyck.order.repository.OrderRepository;
import com.flyck.order.repository.ProcessedWebhookEventRepository;
import com.flyck.order.service.OrderService;
import com.flyck.payment.service.PaymentService;
import com.flyck.realtime.service.OrderEventPublisher;
import com.flyck.storage.MediaStorageService;
import com.flyck.store.repository.DarkStoreRepository;
import com.flyck.store.service.GeofencingService;
import com.flyck.store.service.StoreCatalogService;

class LegacyWebhookHardeningTest {

    private static final class Fixture {
        final OrderRepository orderRepo = Mockito.mock(OrderRepository.class);
        final InventoryService inventoryService = Mockito.mock(InventoryService.class);
        final PaymentService paymentService = Mockito.mock(PaymentService.class);
        final OrderEventPublisher eventPublisher = Mockito.mock(OrderEventPublisher.class);
        final FlyckMailService mailService = Mockito.mock(FlyckMailService.class);
        final TransactionTemplate requiresNewTx = Mockito.mock(TransactionTemplate.class);
        final StringRedisTemplate redis = Mockito.mock(StringRedisTemplate.class);
        final ProcessedWebhookEventRepository webhookEventRepo =
                Mockito.mock(ProcessedWebhookEventRepository.class);
        @SuppressWarnings("unchecked")
        final ValueOperations<String, String> valueOps = Mockito.mock(ValueOperations.class);
        final OrderService service;

        Fixture() {
            MockEnvironment env = new MockEnvironment();
            env.setActiveProfiles("dev");

            Mockito.when(redis.opsForValue()).thenReturn(valueOps);
            Mockito.when(requiresNewTx.execute(Mockito.any(TransactionCallback.class)))
                    .thenAnswer(inv -> {
                        TransactionCallback<?> callback = inv.getArgument(0);
                        return callback.doInTransaction(null);
                    });
            Mockito.when(orderRepo.save(Mockito.any(Order.class))).thenAnswer(inv -> inv.getArgument(0));
            Mockito.when(paymentService.toPaise(Mockito.any(BigDecimal.class)))
                    .thenAnswer(inv -> ((BigDecimal) inv.getArgument(0)).movePointRight(2).longValueExact());

            this.service = new OrderService(
                    orderRepo,
                    webhookEventRepo,
                    Mockito.mock(CartItemRepository.class),
                    Mockito.mock(ProductRepository.class),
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
                    redis,
                    env,
                    Mockito.mock(AuthRateLimiter.class),
                    requiresNewTx,
                    Mockito.mock(UserRepository.class),
                    mailService
            );
        }
    }

    private static Order pendingOrder(String ref) {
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
                .totalAmount(new BigDecimal("199.00"))
                .paymentMethod(PaymentMethod.ONLINE)
                .paymentStatus(PaymentStatus.PAID)
                .status(OrderStatus.PLACED)
                .deliveryOtp("1234")
                .build();
    }

    @Test
    void transientValidationFailureDoesNotPoisonRedisMarkerAndRetryRoutesThroughPaymentService() {
        Fixture fx = new Fixture();
        Order pending = pendingOrder("ORD-WH");
        Order placed = paidPlacedOrder("ORD-WH");

        Mockito.when(fx.valueOps.get("webhook:idemp:TXN-WH")).thenReturn(null);
        Mockito.when(fx.orderRepo.findByPaymentTransactionId("TXN-WH")).thenReturn(Optional.empty());
        Mockito.when(fx.webhookEventRepo.findById("TXN-WH")).thenReturn(Optional.empty());
        Mockito.when(fx.orderRepo.lockByOrderReference("ORD-WH")).thenReturn(Optional.of(pending));
        Mockito.when(fx.orderRepo.findByOrderReference("ORD-WH")).thenReturn(Optional.of(pending));
        Mockito.when(fx.paymentService.confirmCapturedPayment(
                Mockito.eq("ORD-WH"), Mockito.isNull(), Mockito.eq("TXN-WH"),
                Mockito.eq(19900L), Mockito.isNull()))
                .thenReturn(placed);

        // 1) Transient validation failure (amount mismatch) rolls back before any marker is written.
        PaymentWebhookRequest bad = new PaymentWebhookRequest(
                "ORD-WH", "TXN-WH", "SUCCESS", new BigDecimal("150.00"));
        assertThatThrownBy(() -> fx.service.processPaymentWebhook(bad))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("does not match");

        Mockito.verify(fx.valueOps, Mockito.never())
                .set(Mockito.anyString(), Mockito.anyString(), Mockito.any(Duration.class));
        Mockito.verify(fx.paymentService, Mockito.never())
                .confirmCapturedPayment(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyLong(), Mockito.any());
        assertThat(pending.getPaymentStatus()).isEqualTo(PaymentStatus.PENDING);

        // 2) Gateway retry with the same idempotency key succeeds and moves the
        //    PaymentTransaction/order through PaymentService.confirmCapturedPayment.
        PaymentWebhookRequest good = new PaymentWebhookRequest(
                "ORD-WH", "TXN-WH", "SUCCESS", new BigDecimal("199.00"));
        TransactionSynchronizationManager.initSynchronization();
        try {
            Order result = fx.service.processPaymentWebhook(good);
            assertThat(result.getStatus()).isEqualTo(OrderStatus.PLACED);
            assertThat(result.getPaymentStatus()).isEqualTo(PaymentStatus.PAID);

            Mockito.verify(fx.paymentService)
                    .confirmCapturedPayment("ORD-WH", null, "TXN-WH", 19900L, null);

            // Marker must not be written inside the transaction window, only after commit.
            Mockito.verify(fx.valueOps, Mockito.never())
                    .set(Mockito.anyString(), Mockito.anyString(), Mockito.any(Duration.class));

            List<TransactionSynchronization> syncs = TransactionSynchronizationManager.getSynchronizations();
            assertThat(syncs).isNotEmpty();
            syncs.forEach(TransactionSynchronization::afterCommit);

            Mockito.verify(fx.valueOps).set("webhook:idemp:TXN-WH", "ORD-WH", Duration.ofHours(24));
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }

        Mockito.verify(fx.webhookEventRepo).save(Mockito.argThat((ProcessedWebhookEvent e) ->
                "TXN-WH".equals(e.getEventKey()) && "ORD-WH".equals(e.getOrderReference())));
    }

    @Test
    void failedLegacyWebhookReleasesReservationsAndDoesNotTouchPaymentService() {
        Fixture fx = new Fixture();
        Order pending = pendingOrder("ORD-FAIL");

        Mockito.when(fx.valueOps.get("webhook:idemp:TXN-FAIL")).thenReturn(null);
        Mockito.when(fx.orderRepo.findByPaymentTransactionId("TXN-FAIL")).thenReturn(Optional.empty());
        Mockito.when(fx.webhookEventRepo.findById("TXN-FAIL")).thenReturn(Optional.empty());
        Mockito.when(fx.orderRepo.lockByOrderReference("ORD-FAIL")).thenReturn(Optional.of(pending));

        Order result = fx.service.processPaymentWebhook(
                new PaymentWebhookRequest("ORD-FAIL", "TXN-FAIL", "FAILED", new BigDecimal("199.00")));

        assertThat(result.getStatus()).isEqualTo(OrderStatus.CANCELLED);
        assertThat(result.getPaymentStatus()).isEqualTo(PaymentStatus.FAILED);
        assertThat(result.getPaymentTransactionId()).isEqualTo("TXN-FAIL");
        Mockito.verify(fx.inventoryService).releaseOrderReservations("ORD-FAIL", "Online payment failed");
        Mockito.verify(fx.paymentService, Mockito.never())
                .confirmCapturedPayment(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyLong(), Mockito.any());
    }

    @Test
    void redisMarkerForAnotherOrderIsRejectedWithoutLockingOrder() {
        Fixture fx = new Fixture();
        Mockito.when(fx.valueOps.get("webhook:idemp:TXN-X")).thenReturn("ORD-OTHER");

        assertThatThrownBy(() -> fx.service.processPaymentWebhook(
                new PaymentWebhookRequest("ORD-WH", "TXN-X", "SUCCESS", new BigDecimal("10.00"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("different order");

        Mockito.verify(fx.orderRepo, Mockito.never()).lockByOrderReference(Mockito.anyString());
    }
}
