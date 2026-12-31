package com.flyck.inventory;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.flyck.inventory.entity.InventoryBatch;
import com.flyck.inventory.entity.InventoryReservation;
import com.flyck.inventory.entity.InventoryReservation.ReservationStatus;
import com.flyck.inventory.entity.PurchaseOrder.TriggerReason;
import com.flyck.inventory.entity.StoreInventory;
import com.flyck.inventory.repository.InventoryBatchRepository;
import com.flyck.inventory.repository.InventoryLedgerRepository;
import com.flyck.inventory.repository.InventoryReservationRepository;
import com.flyck.inventory.repository.StoreInventoryRepository;
import com.flyck.inventory.service.InventoryService;
import com.flyck.inventory.service.ReplenishmentService;

class InventoryReorderAfterCommitTest {

    private static final class Fixture {
        final StoreInventoryRepository inventoryRepo = Mockito.mock(StoreInventoryRepository.class);
        final InventoryReservationRepository reservationRepo = Mockito.mock(InventoryReservationRepository.class);
        final InventoryBatchRepository batchRepo = Mockito.mock(InventoryBatchRepository.class);
        final InventoryLedgerRepository ledgerRepo = Mockito.mock(InventoryLedgerRepository.class);
        final ReplenishmentService replenishmentService = Mockito.mock(ReplenishmentService.class);
        final StringRedisTemplate redis = Mockito.mock(StringRedisTemplate.class);
        final InventoryService service = new InventoryService(
                inventoryRepo, reservationRepo, batchRepo, ledgerRepo, replenishmentService, redis);
        final StoreInventory item = StoreInventory.builder()
                .storeId(1L).sku("SKU-LAST").productName("Last Unit")
                .availableStock(0).reservedStock(5).damagedStock(0)
                .reorderLevel(10).reorderQuantity(12)
                .restockStatus(StoreInventory.RestockStatus.IDLE).build();
        final InventoryReservation reservation = InventoryReservation.builder()
                .orderReference("ORD-LAST").storeId(1L).sku("SKU-LAST")
                .quantity(5).status(ReservationStatus.HELD).build();

        @SuppressWarnings("unchecked")
        Fixture() {
            Mockito.when(redis.opsForValue()).thenReturn(Mockito.mock(ValueOperations.class));
            Mockito.when(reservationRepo.findByOrderReference("ORD-LAST")).thenReturn(List.of(reservation));
            Mockito.when(inventoryRepo.findByStoreIdAndSkuWithLock(1L, "SKU-LAST")).thenReturn(Optional.of(item));
            Mockito.when(inventoryRepo.save(Mockito.any(StoreInventory.class))).thenAnswer(inv -> inv.getArgument(0));
            Mockito.when(reservationRepo.save(Mockito.any(InventoryReservation.class))).thenAnswer(inv -> inv.getArgument(0));
            Mockito.when(batchRepo.save(Mockito.any(InventoryBatch.class))).thenAnswer(inv -> inv.getArgument(0));
        }
    }

    @AfterEach
    void clearSynchronization() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void confirmsReservationAndDefersReorderEvaluationUntilAfterCommit() {
        Fixture fx = new Fixture();
        TransactionSynchronizationManager.initSynchronization();

        fx.service.confirmOrder("ORD-LAST");

        assertThat(fx.reservation.getStatus()).isEqualTo(ReservationStatus.CONFIRMED);
        assertThat(fx.item.getReservedStock()).isZero();
        // REQUIRES_NEW evaluation must not run inside the still-open outer transaction.
        Mockito.verify(fx.replenishmentService, Mockito.never())
                .evaluateAndTriggerReorder(Mockito.any(), Mockito.anyString(), Mockito.any(TriggerReason.class));

        List<TransactionSynchronization> syncs = TransactionSynchronizationManager.getSynchronizations();
        assertThat(syncs).isNotEmpty();
        syncs.forEach(TransactionSynchronization::afterCommit);

        Mockito.verify(fx.replenishmentService, Mockito.times(1))
                .evaluateAndTriggerReorder(1L, "SKU-LAST", TriggerReason.SALE);
    }

    @Test
    void runsReorderEvaluationInlineWhenNoTransactionSynchronizationIsActive() {
        Fixture fx = new Fixture();

        fx.service.confirmOrder("ORD-LAST");

        Mockito.verify(fx.replenishmentService, Mockito.times(1))
                .evaluateAndTriggerReorder(1L, "SKU-LAST", TriggerReason.SALE);
    }

    @Test
    void skipsReorderWhenRemainingStockIsAboveReorderLevel() {
        Fixture fx = new Fixture();
        fx.item.setAvailableStock(25);
        fx.item.setReservedStock(0);
        TransactionSynchronizationManager.initSynchronization();

        fx.service.confirmOrder("ORD-LAST");

        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        Mockito.verify(fx.replenishmentService, Mockito.never())
                .evaluateAndTriggerReorder(Mockito.any(), Mockito.anyString(), Mockito.any(TriggerReason.class));
    }

    @Test
    void reportDamagedStockDefersReorderEvaluationUntilAfterCommit() {
        Fixture fx = new Fixture();
        fx.item.setAvailableStock(5);
        fx.item.setReservedStock(0);
        TransactionSynchronizationManager.initSynchronization();

        fx.service.reportDamagedStock(1L, "SKU-LAST", 2, "Crushed carton");

        assertThat(fx.item.getAvailableStock()).isEqualTo(3);
        assertThat(fx.item.getDamagedStock()).isEqualTo(2);
        // REQUIRES_NEW evaluation must not run while this transaction still holds the row lock.
        Mockito.verify(fx.replenishmentService, Mockito.never())
                .evaluateAndTriggerReorder(Mockito.any(), Mockito.anyString(), Mockito.any(TriggerReason.class));

        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);

        Mockito.verify(fx.replenishmentService, Mockito.times(1))
                .evaluateAndTriggerReorder(1L, "SKU-LAST", TriggerReason.DAMAGE_WRITEOFF);
    }

    @Test
    void quarantineExpiredBatchesDefersReorderEvaluationUntilAfterCommit() {
        Fixture fx = new Fixture();
        fx.item.setAvailableStock(4);
        fx.item.setReservedStock(0);
        InventoryBatch expired = InventoryBatch.builder()
                .id(9L).storeId(1L).sku("SKU-LAST").batchCode("B-EXP")
                .expiryDate(LocalDate.now().minusDays(1))
                .availableQuantity(4).reservedQuantity(0)
                .unitCost(BigDecimal.TEN)
                .build();
        Mockito.when(fx.batchRepo.findByExpiryDateBeforeAndAvailableQuantityGreaterThanOrderByExpiryDateAsc(
                Mockito.any(LocalDate.class), Mockito.eq(0), Mockito.any())).thenReturn(List.of(expired));
        TransactionSynchronizationManager.initSynchronization();

        fx.service.quarantineExpiredBatches();

        assertThat(expired.getAvailableQuantity()).isZero();
        assertThat(fx.item.getAvailableStock()).isZero();
        // REQUIRES_NEW evaluation must not run while this transaction still holds the row lock.
        Mockito.verify(fx.replenishmentService, Mockito.never())
                .evaluateAndTriggerReorder(Mockito.any(), Mockito.anyString(), Mockito.any(TriggerReason.class));

        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);

        Mockito.verify(fx.replenishmentService, Mockito.times(1))
                .evaluateAndTriggerReorder(1L, "SKU-LAST", TriggerReason.EXPIRY_QUARANTINE);
    }
}
