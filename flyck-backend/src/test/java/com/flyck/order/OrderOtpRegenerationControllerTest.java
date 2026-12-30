package com.flyck.order;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.ResponseEntity;

import com.flyck.admin.controller.AdminController;
import com.flyck.auth.repository.RiderProfileRepository;
import com.flyck.inventory.repository.PurchaseOrderRepository;
import com.flyck.inventory.repository.StoreInventoryRepository;
import com.flyck.inventory.service.InventoryService;
import com.flyck.inventory.service.ReplenishmentService;
import com.flyck.order.controller.RiderOrderController;
import com.flyck.order.dto.RiderOrderResponse;
import com.flyck.order.entity.Order;
import com.flyck.order.entity.Order.OrderStatus;
import com.flyck.order.entity.Order.PaymentMethod;
import com.flyck.order.entity.Order.PaymentStatus;
import com.flyck.order.repository.OrderRepository;
import com.flyck.order.service.OrderService;
import com.flyck.store.entity.DarkStore;
import com.flyck.store.repository.DarkStoreRepository;

class OrderOtpRegenerationControllerTest {

    private static Order outForDeliveryOrder() {
        return Order.builder()
                .id(7L)
                .orderReference("ORD-OTP-K")
                .customerId(4L)
                .storeId(1L)
                .riderId(3L)
                .deliveryAddress("Civic Center")
                .deliveryLat(21.204)
                .deliveryLng(81.36)
                .totalAmount(new java.math.BigDecimal("120.00"))
                .paymentMethod(PaymentMethod.COD)
                .paymentStatus(PaymentStatus.PENDING)
                .status(OrderStatus.OUT_FOR_DELIVERY)
                .deliveryOtp("9999")
                .build();
    }

    @Test
    void riderRegenerateOtpDelegatesAsNonAdminAndReturnsSafeOrderPayload() {
        OrderService orderService = Mockito.mock(OrderService.class);
        DarkStoreRepository storeRepo = Mockito.mock(DarkStoreRepository.class);
        RiderProfileRepository riderRepo = Mockito.mock(RiderProfileRepository.class);
        Order regenerated = outForDeliveryOrder();
        Mockito.when(orderService.regenerateDeliveryOtp("ORD-OTP-K", 3L, false)).thenReturn(regenerated);
        Mockito.when(storeRepo.findById(1L)).thenReturn(Optional.of(DarkStore.builder().id(1L).latitude(21.201).longitude(81.355).build()));

        RiderOrderController controller = new RiderOrderController(orderService, riderRepo, storeRepo);
        ResponseEntity<RiderOrderResponse> res = controller.regenerateDeliveryOtp("ORD-OTP-K", 3L);

        assertThat(res.getStatusCode().value()).isEqualTo(200);
        assertThat(res.getBody()).isNotNull();
        assertThat(res.getBody().orderReference()).isEqualTo("ORD-OTP-K");
        assertThat(res.getBody().status()).isEqualTo(OrderStatus.OUT_FOR_DELIVERY);
        // Rider payload must never echo the delivery OTP.
        assertThat(res.getBody().toString()).doesNotContain("9999");
        Mockito.verify(orderService).regenerateDeliveryOtp("ORD-OTP-K", 3L, false);
    }

    @Test
    void riderRegenerateOtpRejectsOrderAssignedToAnotherRider() {
        OrderService orderService = Mockito.mock(OrderService.class);
        Mockito.when(orderService.regenerateDeliveryOtp("ORD-OTP-K", 99L, false))
                .thenThrow(new org.springframework.security.access.AccessDeniedException("Only the assigned rider or an admin can regenerate the delivery OTP"));

        RiderOrderController controller = new RiderOrderController(
                orderService, Mockito.mock(RiderProfileRepository.class), Mockito.mock(DarkStoreRepository.class));

        assertThatThrownBy(() -> controller.regenerateDeliveryOtp("ORD-OTP-K", 99L))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
    }

    @Test
    void adminRegenerateOtpDelegatesWithAdminFlag() {
        OrderService orderService = Mockito.mock(OrderService.class);
        Mockito.when(orderService.regenerateDeliveryOtp("ORD-OTP-K", null, true)).thenReturn(outForDeliveryOrder());

        AdminController controller = new AdminController(
                Mockito.mock(OrderRepository.class),
                Mockito.mock(DarkStoreRepository.class),
                Mockito.mock(RiderProfileRepository.class),
                Mockito.mock(StoreInventoryRepository.class),
                Mockito.mock(PurchaseOrderRepository.class),
                Mockito.mock(InventoryService.class),
                Mockito.mock(ReplenishmentService.class),
                orderService);

        var body = controller.regenerateDeliveryOtp("ORD-OTP-K");

        assertThat(body).containsEntry("orderReference", "ORD-OTP-K")
                .containsEntry("otpRegenerated", true);
        assertThat(body.values()).doesNotContain("9999");
        Mockito.verify(orderService).regenerateDeliveryOtp("ORD-OTP-K", null, true);
    }
}
