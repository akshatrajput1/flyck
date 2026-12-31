package com.flyck.inventory;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import com.flyck.admin.controller.AdminController;
import com.flyck.auth.repository.RiderProfileRepository;
import com.flyck.common.exception.GlobalExceptionHandler;
import com.flyck.inventory.dto.ReplenishmentDtos.ReceiveGrnRequest;
import com.flyck.inventory.entity.InventoryBatch;
import com.flyck.inventory.entity.PurchaseOrder;
import com.flyck.inventory.entity.PurchaseOrder.PoStatus;
import com.flyck.inventory.entity.PurchaseOrder.TriggerReason;
import com.flyck.inventory.entity.StoreInventory;
import com.flyck.inventory.entity.StoreInventory.RestockStatus;
import com.flyck.inventory.repository.InventoryBatchRepository;
import com.flyck.inventory.repository.InventoryLedgerRepository;
import com.flyck.inventory.repository.PurchaseOrderRepository;
import com.flyck.inventory.repository.RestockSubscriptionRepository;
import com.flyck.inventory.repository.StoreInventoryRepository;
import com.flyck.inventory.repository.SupplierProductRepository;
import com.flyck.inventory.repository.SupplierRepository;
import com.flyck.inventory.service.InventoryService;
import com.flyck.inventory.service.ReplenishmentService;
import com.flyck.order.repository.OrderRepository;
import com.flyck.order.service.OrderService;
import com.flyck.store.repository.DarkStoreRepository;

class P1InventoryAdminIntegrityTest {

    private static final class GrnFixture {
        final PurchaseOrderRepository poRepo = Mockito.mock(PurchaseOrderRepository.class);
        final StoreInventoryRepository invRepo = Mockito.mock(StoreInventoryRepository.class);
        final InventoryBatchRepository batchRepo = Mockito.mock(InventoryBatchRepository.class);
        final InventoryLedgerRepository ledgerRepo = Mockito.mock(InventoryLedgerRepository.class);
        final ReplenishmentService service = new ReplenishmentService(
                poRepo, invRepo, batchRepo, ledgerRepo,
                Mockito.mock(SupplierRepository.class),
                Mockito.mock(SupplierProductRepository.class),
                Mockito.mock(RestockSubscriptionRepository.class),
                Mockito.mock(StringRedisTemplate.class),
                Mockito.mock(SimpMessagingTemplate.class),
                Mockito.mock(JdbcTemplate.class));
    }

    private static PurchaseOrder inTransitPo(int ordered, int received) {
        return PurchaseOrder.builder()
                .id(7L).poNumber("PO-P1TEST").storeId(1L).supplierId(2L).sku("SKU-MILK")
                .orderedQuantity(ordered).receivedQty(received).unitCost(new BigDecimal("21.50"))
                .status(PoStatus.IN_TRANSIT).triggerReason(TriggerReason.SALE).build();
    }

    @Test
    void receiveGrnRejectsOverReceiptAndMapsTo409() {
        GrnFixture fx = new GrnFixture();
        Mockito.when(fx.poRepo.findByPoNumberWithLock("PO-P1TEST"))
                .thenReturn(Optional.of(inTransitPo(20, 15)));

        Throwable error = org.assertj.core.api.Assertions.catchThrowable(() ->
                fx.service.receiveGrn("PO-P1TEST", new ReceiveGrnRequest(
                        6, LocalDate.now().plusDays(5), new BigDecimal("21.50"), null, null)));

        assertThat(error).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("exceeds remaining ordered quantity");
        var response = new GlobalExceptionHandler().handleConflict((IllegalStateException) error);
        assertThat(response.getStatusCode().value()).isEqualTo(409);
        Mockito.verify(fx.invRepo, Mockito.never()).findByStoreIdAndSkuWithLock(Mockito.anyLong(), Mockito.anyString());
        Mockito.verify(fx.batchRepo, Mockito.never()).save(Mockito.any());
        Mockito.verify(fx.poRepo, Mockito.never()).save(Mockito.any());
    }

    @Test
    void receiveGrnRejectsAlreadyFullyReceivedPoAndMapsTo409() {
        GrnFixture fx = new GrnFixture();
        Mockito.when(fx.poRepo.findByPoNumberWithLock("PO-P1TEST"))
                .thenReturn(Optional.of(inTransitPo(20, 20)));

        Throwable error = org.assertj.core.api.Assertions.catchThrowable(() ->
                fx.service.receiveGrn("PO-P1TEST", new ReceiveGrnRequest(
                        1, LocalDate.now().plusDays(5), new BigDecimal("21.50"), null, null)));

        assertThat(error).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("no remaining quantity");
        assertThat(new GlobalExceptionHandler().handleConflict((IllegalStateException) error)
                .getStatusCode().value()).isEqualTo(409);
    }

    @Test
    void receiveGrnRejectsDuplicateStoreSkuBatchCodeCleanly() {
        GrnFixture fx = new GrnFixture();
        PurchaseOrder po = inTransitPo(20, 0);
        Mockito.when(fx.poRepo.findByPoNumberWithLock("PO-P1TEST")).thenReturn(Optional.of(po));
        Mockito.when(fx.invRepo.findByStoreIdAndSkuWithLock(1L, "SKU-MILK")).thenReturn(Optional.of(
                StoreInventory.builder().storeId(1L).sku("SKU-MILK").productName("Milk")
                        .availableStock(0).reorderLevel(5).reorderQuantity(20)
                        .restockStatus(RestockStatus.IN_TRANSIT).build()));
        Mockito.when(fx.batchRepo.findByStoreIdAndSkuAndBatchCode(1L, "SKU-MILK", "BATCH-DUP"))
                .thenReturn(Optional.of(InventoryBatch.builder().id(99L).storeId(1L).sku("SKU-MILK")
                        .batchCode("BATCH-DUP").expiryDate(LocalDate.now().plusDays(10)).build()));

        Throwable error = org.assertj.core.api.Assertions.catchThrowable(() ->
                fx.service.receiveGrn("PO-P1TEST", new ReceiveGrnRequest(
                        5, LocalDate.now().plusDays(5), new BigDecimal("21.50"), "BATCH-DUP", null)));

        assertThat(error).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("already exists");
        assertThat(new GlobalExceptionHandler().handleConflict((IllegalStateException) error)
                .getStatusCode().value()).isEqualTo(409);
        Mockito.verify(fx.batchRepo, Mockito.never()).save(Mockito.any());
    }

    private static AdminController adminController(
            PurchaseOrderRepository poRepo, ReplenishmentService replenishmentService) {
        return new AdminController(
                Mockito.mock(OrderRepository.class),
                Mockito.mock(DarkStoreRepository.class),
                Mockito.mock(RiderProfileRepository.class),
                Mockito.mock(StoreInventoryRepository.class),
                poRepo,
                Mockito.mock(InventoryService.class),
                replenishmentService,
                Mockito.mock(OrderService.class));
    }

    @Test
    void adminReceivePurchaseOrderRejectsWhenNoRemainingQtyInsteadOfClampingToOne() {
        PurchaseOrderRepository poRepo = Mockito.mock(PurchaseOrderRepository.class);
        ReplenishmentService replenishment = Mockito.mock(ReplenishmentService.class);
        PurchaseOrder fullyReceived = inTransitPo(10, 10);
        Mockito.when(poRepo.findByPoNumber("PO-P1TEST")).thenReturn(Optional.of(fullyReceived));

        AdminController controller = adminController(poRepo, replenishment);

        assertThatThrownBy(() -> controller.receivePurchaseOrder("PO-P1TEST"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("already fully received");
        Mockito.verify(replenishment, Mockito.never())
                .receiveGrn(Mockito.anyString(), Mockito.any(ReceiveGrnRequest.class));
    }

    @Test
    void adminReceivePurchaseOrderPassesExactRemainingQty() {
        PurchaseOrderRepository poRepo = Mockito.mock(PurchaseOrderRepository.class);
        ReplenishmentService replenishment = Mockito.mock(ReplenishmentService.class);
        PurchaseOrder partial = inTransitPo(10, 4);
        Mockito.when(poRepo.findByPoNumber("PO-P1TEST")).thenReturn(Optional.of(partial));

        AdminController controller = adminController(poRepo, replenishment);
        controller.receivePurchaseOrder("PO-P1TEST");

        org.mockito.ArgumentCaptor<ReceiveGrnRequest> cap =
                org.mockito.ArgumentCaptor.forClass(ReceiveGrnRequest.class);
        Mockito.verify(replenishment).receiveGrn(Mockito.eq("PO-P1TEST"), cap.capture());
        assertThat(cap.getValue().receivedQty()).isEqualTo(6);
    }
}
