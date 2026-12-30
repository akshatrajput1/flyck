package com.flyck.inventory;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import org.mockito.Mockito;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;

import com.flyck.common.config.DemoModeProdGuard;
import com.flyck.inventory.dto.ReplenishmentDtos.ReceiveGrnRequest;
import com.flyck.inventory.entity.InventoryBatch;
import com.flyck.inventory.entity.InventoryLedger;
import com.flyck.inventory.entity.InventoryLedger.MovementType;
import com.flyck.inventory.entity.PurchaseOrder;
import com.flyck.inventory.entity.PurchaseOrder.PoStatus;
import com.flyck.inventory.entity.PurchaseOrder.TriggerReason;
import com.flyck.inventory.entity.RestockSubscription;
import com.flyck.inventory.entity.StoreInventory;
import com.flyck.inventory.entity.StoreInventory.RestockStatus;
import com.flyck.inventory.entity.Supplier;
import com.flyck.inventory.entity.SupplierProduct;
import com.flyck.inventory.repository.InventoryBatchRepository;
import com.flyck.inventory.repository.InventoryLedgerRepository;
import com.flyck.inventory.repository.PurchaseOrderRepository;
import com.flyck.inventory.repository.RestockSubscriptionRepository;
import com.flyck.inventory.repository.StoreInventoryRepository;
import com.flyck.inventory.repository.SupplierProductRepository;
import com.flyck.inventory.repository.SupplierRepository;
import com.flyck.inventory.service.ReplenishmentService;
import com.flyck.notification.FlyckMailService;

class ReplenishmentServiceTest {

    @Test
    void demoModeProdGuardBlocksAutoFulfillSimulatorInProd() {
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("prod");
        DemoModeProdGuard guard = new DemoModeProdGuard(env);
        ReflectionTestUtils.setField(guard, "demoMode", false);
        ReflectionTestUtils.setField(guard, "autoFulfillPos", true);

        IllegalStateException ex = assertThrows(
                IllegalStateException.class,
                () -> ReflectionTestUtils.invokeMethod(guard, "verifyNotDemoInProd")
        );
        assertTrue(ex.getMessage().contains("auto-fulfill-pos"));
    }

    @Test
    void inboundAwareCheckSkipsReorderWhenOpenPoCoversThreshold() {
        PurchaseOrderRepository poRepo = Mockito.mock(PurchaseOrderRepository.class);
        StoreInventoryRepository invRepo = Mockito.mock(StoreInventoryRepository.class);
        InventoryBatchRepository batchRepo = Mockito.mock(InventoryBatchRepository.class);
        InventoryLedgerRepository ledgerRepo = Mockito.mock(InventoryLedgerRepository.class);
        SupplierRepository supRepo = Mockito.mock(SupplierRepository.class);
        SupplierProductRepository spRepo = Mockito.mock(SupplierProductRepository.class);
        RestockSubscriptionRepository subRepo = Mockito.mock(RestockSubscriptionRepository.class);
        StringRedisTemplate redis = Mockito.mock(StringRedisTemplate.class);
        SimpMessagingTemplate ws = Mockito.mock(SimpMessagingTemplate.class);
        JdbcTemplate jdbc = Mockito.mock(JdbcTemplate.class);

        ReplenishmentService svc = new ReplenishmentService(
                poRepo, invRepo, batchRepo, ledgerRepo, supRepo, spRepo, subRepo, redis, ws, jdbc);

        StoreInventory inv = StoreInventory.builder()
                .storeId(1L).sku("SKU-LOW").productName("Milk")
                .availableStock(2).reorderLevel(5).reorderQuantity(24)
                .restockStatus(RestockStatus.IDLE).build();

        Mockito.when(invRepo.findByStoreIdAndSku(1L, "SKU-LOW")).thenReturn(Optional.of(inv));
        Mockito.when(batchRepo.sumNonExpiredAvailableQty(eq(1L), eq("SKU-LOW"), any(LocalDate.class))).thenReturn(2);
        Mockito.when(poRepo.sumOpenRemainingQty(1L, "SKU-LOW", PurchaseOrder.OPEN_STATUSES)).thenReturn(20);

        PurchaseOrder result = svc.evaluateAndTriggerReorder(1L, "SKU-LOW", TriggerReason.SALE);
        assertNull(result);
        Mockito.verify(poRepo, Mockito.never()).saveAndFlush(any());
    }

    @Test
    void concurrentDuplicateOpenPoIsHandledGracefully() {
        PurchaseOrderRepository poRepo = Mockito.mock(PurchaseOrderRepository.class);
        StoreInventoryRepository invRepo = Mockito.mock(StoreInventoryRepository.class);
        InventoryBatchRepository batchRepo = Mockito.mock(InventoryBatchRepository.class);
        InventoryLedgerRepository ledgerRepo = Mockito.mock(InventoryLedgerRepository.class);
        SupplierRepository supRepo = Mockito.mock(SupplierRepository.class);
        SupplierProductRepository spRepo = Mockito.mock(SupplierProductRepository.class);
        RestockSubscriptionRepository subRepo = Mockito.mock(RestockSubscriptionRepository.class);
        StringRedisTemplate redis = Mockito.mock(StringRedisTemplate.class);
        SimpMessagingTemplate ws = Mockito.mock(SimpMessagingTemplate.class);
        JdbcTemplate jdbc = Mockito.mock(JdbcTemplate.class);

        ReplenishmentService svc = new ReplenishmentService(
                poRepo, invRepo, batchRepo, ledgerRepo, supRepo, spRepo, subRepo, redis, ws, jdbc);

        StoreInventory inv = StoreInventory.builder()
                .storeId(1L).sku("SKU-RACE").productName("Paneer")
                .availableStock(0).reorderLevel(5).reorderQuantity(20)
                .restockStatus(RestockStatus.IDLE).build();

        Mockito.when(invRepo.findByStoreIdAndSku(1L, "SKU-RACE")).thenReturn(Optional.of(inv));
        Mockito.when(batchRepo.sumNonExpiredAvailableQty(eq(1L), eq("SKU-RACE"), any(LocalDate.class))).thenReturn(0);
        Mockito.when(poRepo.sumOpenRemainingQty(1L, "SKU-RACE", PurchaseOrder.OPEN_STATUSES)).thenReturn(0);
        Mockito.when(spRepo.findBySku("SKU-RACE")).thenReturn(Optional.of(
                SupplierProduct.builder().supplierId(1L).sku("SKU-RACE")
                        .unitCost(new BigDecimal("42.00")).reorderQty(24).minOrderQty(12).build()));
        Mockito.when(supRepo.findById(1L)).thenReturn(Optional.of(
                Supplier.builder().id(1L).name("Amul").leadTimeMinutes(20).build()));
        Mockito.when(jdbc.update(any(String.class), any(Object[].class))).thenReturn(0);

        PurchaseOrder result = svc.evaluateAndTriggerReorder(1L, "SKU-RACE", TriggerReason.SALE);
        assertNull(result);
    }

    @Test
    @SuppressWarnings("unchecked")
    void receiveGrnCreatesFreshBatchLogsPurchaseReceiptAndNotifiesSubscribers() {
        PurchaseOrderRepository poRepo = Mockito.mock(PurchaseOrderRepository.class);
        StoreInventoryRepository invRepo = Mockito.mock(StoreInventoryRepository.class);
        InventoryBatchRepository batchRepo = Mockito.mock(InventoryBatchRepository.class);
        InventoryLedgerRepository ledgerRepo = Mockito.mock(InventoryLedgerRepository.class);
        SupplierRepository supRepo = Mockito.mock(SupplierRepository.class);
        SupplierProductRepository spRepo = Mockito.mock(SupplierProductRepository.class);
        RestockSubscriptionRepository subRepo = Mockito.mock(RestockSubscriptionRepository.class);
        StringRedisTemplate redis = Mockito.mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOps = Mockito.mock(ValueOperations.class);
        Mockito.when(redis.opsForValue()).thenReturn(valueOps);
        SimpMessagingTemplate ws = Mockito.mock(SimpMessagingTemplate.class);
        JdbcTemplate jdbc = Mockito.mock(JdbcTemplate.class);

        ReplenishmentService svc = new ReplenishmentService(
                poRepo, invRepo, batchRepo, ledgerRepo, supRepo, spRepo, subRepo, redis, ws, jdbc);
        FlyckMailService mailService = Mockito.mock(FlyckMailService.class);
        ReflectionTestUtils.setField(svc, "flyckMailService", mailService);

        PurchaseOrder po = PurchaseOrder.builder()
                .id(7L).poNumber("PO-TEST1234").storeId(1L).supplierId(2L).sku("SKU-MILK")
                .orderedQuantity(20).receivedQty(0).unitCost(new BigDecimal("21.50"))
                .status(PoStatus.IN_TRANSIT).triggerReason(TriggerReason.SALE).build();
        StoreInventory inv = StoreInventory.builder()
                .storeId(1L).sku("SKU-MILK").productName("Amul Milk")
                .availableStock(0).reorderLevel(5).reorderQuantity(20)
                .restockStatus(RestockStatus.IN_TRANSIT).build();
        RestockSubscription sub = RestockSubscription.builder()
                .id(1L).userId(9L).storeId(1L).sku("SKU-MILK").email("u@flyck.dev").notified(false).build();

        Mockito.when(poRepo.findByPoNumberWithLock("PO-TEST1234")).thenReturn(Optional.of(po));
        Mockito.when(invRepo.findByStoreIdAndSkuWithLock(1L, "SKU-MILK")).thenReturn(Optional.of(inv));
        Mockito.when(invRepo.findByStoreIdAndSku(1L, "SKU-MILK")).thenReturn(Optional.of(inv));
        Mockito.when(invRepo.save(any())).thenAnswer(a -> a.getArgument(0));
        Mockito.when(poRepo.save(any())).thenAnswer(a -> a.getArgument(0));
        Mockito.when(batchRepo.save(any(InventoryBatch.class))).thenAnswer(a -> a.getArgument(0));
        Mockito.when(subRepo.findByStoreIdAndSkuAndNotifiedFalse(1L, "SKU-MILK")).thenReturn(List.of(sub));
        Mockito.when(supRepo.findAll()).thenReturn(List.of(
                Supplier.builder().id(2L).name("Amul Coldchain").build()));

        var dto = svc.receiveGrn("PO-TEST1234", new ReceiveGrnRequest(
                20, LocalDate.now().plusDays(10), new BigDecimal("21.50"), null, null));

        assertEquals(PoStatus.RECEIVED, dto.status());
        assertEquals(20, dto.receivedQty());
        assertEquals(20, inv.getAvailableStock());
        assertEquals(RestockStatus.IDLE, inv.getRestockStatus());
        assertTrue(sub.getNotified());

        Mockito.verify(batchRepo).save(any(InventoryBatch.class));
        Mockito.verify(ledgerRepo).save(Mockito.argThat((InventoryLedger l) ->
                l.getMovementType() == MovementType.PURCHASE_RECEIPT && l.getQuantityChange() == 20));
        Mockito.verify(valueOps).set("stock:1:SKU-MILK", "20");
        Mockito.verify(mailService).sendBackInStock("u@flyck.dev", "Amul Milk", "Flyck dark store 1");
    }
}
