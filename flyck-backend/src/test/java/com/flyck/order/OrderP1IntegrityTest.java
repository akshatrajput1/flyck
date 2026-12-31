package com.flyck.order;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.core.env.Environment;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import com.flyck.auth.repository.RiderProfileRepository;
import com.flyck.auth.repository.UserRepository;
import com.flyck.auth.security.AuthRateLimiter;
import com.flyck.cart.repository.CartItemRepository;
import com.flyck.cart.service.PricingEngineService;
import com.flyck.cart.service.PricingService;
import com.flyck.catalog.repository.ProductRepository;
import com.flyck.inventory.entity.InventoryBatch;
import com.flyck.inventory.repository.InventoryBatchRepository;
import com.flyck.inventory.service.InventoryService;
import com.flyck.notification.FlyckMailService;
import com.flyck.order.controller.RiderOrderController;
import com.flyck.order.controller.RiderOrderController.DeliveryConfirmationRequest;
import com.flyck.order.dto.CheckoutRequest;
import com.flyck.order.dto.RiderOrderResponse;
import com.flyck.order.entity.Order;
import com.flyck.order.entity.Order.OrderStatus;
import com.flyck.order.entity.Order.PaymentMethod;
import com.flyck.order.entity.Order.PaymentStatus;
import com.flyck.order.entity.OrderItem;
import com.flyck.order.entity.OrderItem.PickItemStatus;
import com.flyck.order.repository.OrderRepository;
import com.flyck.order.repository.ProcessedWebhookEventRepository;
import com.flyck.order.service.OrderService;
import com.flyck.payment.service.PaymentService;
import com.flyck.realtime.service.OrderEventPublisher;
import com.flyck.storage.MediaStorageService;
import com.flyck.store.entity.DarkStore;
import com.flyck.store.repository.DarkStoreRepository;
import com.flyck.store.service.GeofencingService;
import com.flyck.store.service.StoreCatalogService;

import jakarta.validation.Validation;
import jakarta.validation.Validator;

class OrderP1IntegrityTest {

    @SuppressWarnings("unchecked")
    private static final class Fixture {
        final OrderRepository orderRepo = Mockito.mock(OrderRepository.class);
        final InventoryBatchRepository batchRepo = Mockito.mock(InventoryBatchRepository.class);
        final StringRedisTemplate redis = Mockito.mock(StringRedisTemplate.class);
        final ValueOperations<String, String> ops = Mockito.mock(ValueOperations.class);
        final TransactionTemplate requiresNewTx = Mockito.mock(TransactionTemplate.class);
        final Environment environment;
        final OrderService service;

        Fixture() {
            MockEnvironment env = new MockEnvironment();
            env.setActiveProfiles("dev");
            this.environment = env;
            Mockito.when(redis.opsForValue()).thenReturn(ops);
            Mockito.when(requiresNewTx.execute(Mockito.any(TransactionCallback.class))).thenAnswer(inv -> {
                TransactionCallback<?> cb = inv.getArgument(0);
                return cb.doInTransaction(null);
            });
            Mockito.when(orderRepo.save(Mockito.any(Order.class))).thenAnswer(inv -> inv.getArgument(0));
            Mockito.when(orderRepo.findByOrderReference(Mockito.anyString()))
                    .thenAnswer(inv -> Optional.empty());
            this.service = new OrderService(
                    orderRepo,
                    Mockito.mock(ProcessedWebhookEventRepository.class),
                    Mockito.mock(CartItemRepository.class),
                    Mockito.mock(ProductRepository.class),
                    Mockito.mock(DarkStoreRepository.class),
                    Mockito.mock(RiderProfileRepository.class),
                    Mockito.mock(StoreCatalogService.class),
                    Mockito.mock(GeofencingService.class),
                    Mockito.mock(InventoryService.class),
                    batchRepo,
                    Mockito.mock(OrderEventPublisher.class),
                    Mockito.mock(PricingService.class),
                    Mockito.mock(PricingEngineService.class),
                    Mockito.mock(MediaStorageService.class),
                    Mockito.mock(PaymentService.class),
                    redis,
                    environment,
                    Mockito.mock(AuthRateLimiter.class),
                    requiresNewTx,
                    Mockito.mock(UserRepository.class),
                    Mockito.mock(FlyckMailService.class));
        }
    }

    private static Order pickingOrder(String ref) {
        OrderItem item = OrderItem.builder()
                .id(11L).sku("SKU-A").productName("Milk").unit("1L")
                .quantity(1).unitPrice(new BigDecimal("59.00")).lineTotal(new BigDecimal("59.00"))
                .pickStatus(PickItemStatus.PENDING).build();
        Order order = Order.builder()
                .id(31L).orderReference(ref).customerId(5L).storeId(2L)
                .deliveryAddress("12 MG Road").deliveryLat(26.8).deliveryLng(80.9)
                .totalAmount(new BigDecimal("59.00"))
                .paymentMethod(PaymentMethod.COD).paymentStatus(PaymentStatus.PENDING)
                .status(OrderStatus.PICKING).deliveryOtp("1234")
                .items(new ArrayList<>(List.of(item))).build();
        item.setOrder(order);
        return order;
    }

    private static CheckoutRequest checkoutRequest() {
        return new CheckoutRequest(
                "12 MG Road", 26.8, 80.9, PaymentMethod.COD,
                null, BigDecimal.ZERO, null, "Q-TEST123");
    }

    @Test
    void verifyItemBatchRejectsWhenSkuHasNoRealBatchRecords() {
        Fixture fx = new Fixture();
        Order order = pickingOrder("ORD-PICK1");
        Mockito.when(fx.orderRepo.lockByOrderReference("ORD-PICK1")).thenReturn(Optional.of(order));
        Mockito.when(fx.batchRepo.findByStoreIdAndSkuOrderByExpiryDateAsc(2L, "SKU-A")).thenReturn(List.of());

        assertThatThrownBy(() -> fx.service.verifyItemBatch("ORD-PICK1", 11L, 2L, "ANY-CODE"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("batch verification cannot be completed");
        assertThat(order.getItems().get(0).getBatchVerified()).isNotEqualTo(Boolean.TRUE);
        assertThat(order.getItems().get(0).getVerifiedBatchCode()).isNull();
    }

    @Test
    void verifyItemBatchAcceptsMatchingRealBatchCode() {
        Fixture fx = new Fixture();
        Order order = pickingOrder("ORD-PICK2");
        Mockito.when(fx.orderRepo.lockByOrderReference("ORD-PICK2")).thenReturn(Optional.of(order));
        Mockito.when(fx.batchRepo.findByStoreIdAndSkuOrderByExpiryDateAsc(2L, "SKU-A"))
                .thenReturn(List.of(InventoryBatch.builder().id(1L).storeId(2L).sku("SKU-A")
                        .batchCode("B-REAL-1").build()));

        Order saved = fx.service.verifyItemBatch("ORD-PICK2", 11L, 2L, "b-real-1");

        OrderItem item = saved.getItems().get(0);
        assertThat(item.getBatchVerified()).isTrue();
        assertThat(item.getVerifiedBatchCode()).isEqualTo("B-REAL-1");
        assertThat(item.getPickStatus()).isEqualTo(PickItemStatus.PICKED);
    }

    @Test
    void recoverStrandedPackedOrdersIsolatesPerOrderTransactionFailures() {
        Fixture fx = new Fixture();
        Order candA = Order.builder().id(1L).orderReference("ORD-A").storeId(2L).status(OrderStatus.PACKED).build();
        Order candB = Order.builder().id(2L).orderReference("ORD-B").storeId(2L).status(OrderStatus.PACKED).build();
        Mockito.when(fx.orderRepo.findByStatusAndRiderIdIsNullOrderByCreatedAtAsc(
                        Mockito.eq(OrderStatus.PACKED), Mockito.any(PageRequest.class)))
                .thenReturn(List.of(candA, candB));

        AtomicInteger attempts = new AtomicInteger();
        Mockito.when(fx.requiresNewTx.execute(Mockito.any(TransactionCallback.class))).thenAnswer(inv -> {
            if (attempts.getAndIncrement() == 0) {
                throw new IllegalStateException("could not obtain lock on row");
            }
            return ((TransactionCallback<?>) inv.getArgument(0)).doInTransaction(null);
        });
        Mockito.when(fx.orderRepo.lockByOrderReference("ORD-B")).thenReturn(Optional.empty());

        fx.service.recoverStrandedPackedOrders();

        assertThat(attempts.get()).isEqualTo(2);
        Mockito.verify(fx.orderRepo).lockByOrderReference("ORD-B");
        Mockito.verify(fx.orderRepo, Mockito.never()).lockByOrderReference("ORD-A");
    }

    @Test
    void checkoutIdempotencyKeyConflictWhilePendingMapsTo409() {
        Fixture fx = new Fixture();
        Mockito.when(fx.ops.setIfAbsent(
                        Mockito.eq("checkout:idemp:5:idem-pending"), Mockito.anyString(), Mockito.any(Duration.class)))
                .thenReturn(false);
        Mockito.when(fx.ops.get("checkout:idemp:5:idem-pending")).thenReturn("__PENDING__");

        Throwable error = org.assertj.core.api.Assertions.catchThrowable(() ->
                fx.service.checkout(5L, checkoutRequest(), "idem-pending"));

        assertThat(error).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("already in progress");
    }

    @Test
    void checkoutIdempotencyKeyReplaysExistingOrderForCompletedKey() {
        Fixture fx = new Fixture();
        Order existing = Order.builder().id(77L).orderReference("ORD-DONE").status(OrderStatus.PLACED).build();
        Mockito.when(fx.ops.setIfAbsent(Mockito.eq("checkout:idemp:5:idem-done"),
                Mockito.anyString(), Mockito.any(Duration.class))).thenReturn(false);
        Mockito.when(fx.ops.get("checkout:idemp:5:idem-done")).thenReturn("ORD-DONE");
        Mockito.when(fx.orderRepo.findByOrderReference("ORD-DONE")).thenReturn(Optional.of(existing));

        Order replayed = fx.service.checkout(5L, checkoutRequest(), "idem-done");

        assertThat(replayed.getOrderReference()).isEqualTo("ORD-DONE");
    }

    @Test
    void riderDeliverEndpointAcceptsJsonBodyAndValidatesOtp() {
        OrderService orderService = Mockito.mock(OrderService.class);
        DarkStoreRepository storeRepo = Mockito.mock(DarkStoreRepository.class);
        Order delivered = Order.builder()
                .id(7L).orderReference("ORD-DLV").customerId(4L).storeId(1L).riderId(3L)
                .deliveryAddress("Civic Center").deliveryLat(21.2).deliveryLng(81.3)
                .totalAmount(new BigDecimal("120.00"))
                .paymentMethod(PaymentMethod.COD).paymentStatus(PaymentStatus.PENDING)
                .status(OrderStatus.DELIVERED).deliveryOtp("1234").build();
        Mockito.when(orderService.markDelivered("ORD-DLV", 3L, "1234", "proofs/7.jpg")).thenReturn(delivered);
        Mockito.when(storeRepo.findById(1L)).thenReturn(Optional.of(DarkStore.builder().id(1L).build()));

        RiderOrderController controller = new RiderOrderController(
                orderService, Mockito.mock(RiderProfileRepository.class), storeRepo);

        ResponseEntity<RiderOrderResponse> res = controller.confirmDelivery(
                "ORD-DLV", new DeliveryConfirmationRequest("1234", "proofs/7.jpg"), 3L);

        assertThat(res.getStatusCode().value()).isEqualTo(200);
        assertThat(res.getBody()).isNotNull();
        assertThat(res.getBody().status()).isEqualTo(OrderStatus.DELIVERED);
        Mockito.verify(orderService).markDelivered("ORD-DLV", 3L, "1234", "proofs/7.jpg");

        Validator validator = Validation.buildDefaultValidatorFactory().getValidator();
        assertThat(validator.validate(new DeliveryConfirmationRequest("", "k"))).isNotEmpty();
        assertThat(validator.validate(new DeliveryConfirmationRequest("1234", "proofs/7.jpg"))).isEmpty();
    }
}
