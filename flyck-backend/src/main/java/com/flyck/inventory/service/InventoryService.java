package com.flyck.inventory.service;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.flyck.common.tx.AfterCommit;
import com.flyck.inventory.dto.AddStockRequest;
import com.flyck.inventory.dto.ReserveRequest;
import com.flyck.inventory.entity.InventoryBatch;
import com.flyck.inventory.entity.InventoryLedger;
import com.flyck.inventory.entity.InventoryLedger.MovementType;
import com.flyck.inventory.entity.InventoryReservation;
import com.flyck.inventory.entity.InventoryReservation.ReservationStatus;
import com.flyck.inventory.entity.PurchaseOrder.TriggerReason;
import com.flyck.inventory.entity.StoreInventory;
import com.flyck.inventory.entity.StoreInventory.RestockStatus;
import com.flyck.inventory.repository.InventoryBatchRepository;
import com.flyck.inventory.repository.InventoryLedgerRepository;
import com.flyck.inventory.repository.InventoryReservationRepository;
import com.flyck.inventory.repository.StoreInventoryRepository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Service
@RequiredArgsConstructor
@Slf4j
public class InventoryService {

    private final StoreInventoryRepository inventoryRepo;
    private final InventoryReservationRepository reservationRepo;
    private final InventoryBatchRepository batchRepo;
    private final InventoryLedgerRepository ledgerRepo;
    private final ReplenishmentService replenishmentService;
    private final StringRedisTemplate redisTemplate;

    private static final int HOLD_MINUTES = 5;
    private static final int SWEEP_BATCH_LIMIT = 50;
    private static final Duration STOCK_CACHE_TTL = Duration.ofMinutes(10);

    @Transactional
    public StoreInventory addOrRestockItem(AddStockRequest req) {
        if (req.initialStock() <= 0) {
            throw new IllegalArgumentException("Restock quantity must be greater than 0");
        }

        StoreInventory item = inventoryRepo.findByStoreIdAndSkuWithLock(req.storeId(), req.sku())
                .orElseGet(() -> StoreInventory.builder()
                        .storeId(req.storeId())
                        .sku(req.sku())
                        .productName(req.productName())
                        .availableStock(0)
                        .reservedStock(0)
                        .damagedStock(0)
                        .reorderLevel(req.reorderLevel())
                        .reorderQuantity(req.reorderQuantity())
                        .restockStatus(RestockStatus.IDLE)
                        .build());

        item.setAvailableStock(item.getAvailableStock() + req.initialStock());
        item.setRestockStatus(RestockStatus.IDLE);
        StoreInventory saved = inventoryRepo.save(item);

        cacheStockAfterCommit(req.storeId(), req.sku(), saved.getAvailableStock());

        recordLedger(req.storeId(), req.sku(), MovementType.RESTOCK_RECEIVED,
                req.initialStock(), saved.getAvailableStock(), "RESTOCK", "Stock added/received");

        List<InventoryBatch> batches = batchRepo.findByStoreIdAndSkuOrderByExpiryDateAsc(req.storeId(), req.sku());
        if (batches.isEmpty()) {
            String shortSku = req.sku().length() > 6 ? req.sku().substring(0, 6) : req.sku();
            batchRepo.save(InventoryBatch.builder()
                    .storeId(req.storeId())
                    .sku(req.sku())
                    .batchCode("B-" + shortSku + "-01")
                    .expiryDate(LocalDate.now().plusDays(5))
                    .ripenessTag("Fresh (5d)")
                    .availableQuantity(req.initialStock())
                    .reservedQuantity(0)
                    .build());
        } else {
            InventoryBatch latest = batches.get(batches.size() - 1);
            latest.setAvailableQuantity(latest.getAvailableQuantity() + req.initialStock());
            batchRepo.save(latest);
        }

        return saved;
    }

    @Transactional
    public StoreInventory reportDamagedStock(Long storeId, String sku, int quantity, String remarks) {
        if (quantity <= 0) {
            throw new IllegalArgumentException("Damaged quantity must be greater than 0");
        }
        StoreInventory item = inventoryRepo.findByStoreIdAndSkuWithLock(storeId, sku)
                .orElseThrow(() -> new IllegalArgumentException("Product SKU not found in store: " + sku));

        if (item.getAvailableStock() < quantity) {
            throw new IllegalStateException("Cannot mark more damaged units than available stock (" + item.getAvailableStock() + ")");
        }

        item.setAvailableStock(item.getAvailableStock() - quantity);
        item.setDamagedStock(item.getDamagedStock() + quantity);

        StoreInventory saved = inventoryRepo.save(item);
        cacheStockAfterCommit(storeId, sku, saved.getAvailableStock());

        recordLedger(storeId, sku, MovementType.DAMAGED_REPORTED,
                -quantity, saved.getAvailableStock(), "DAMAGED", remarks != null ? remarks : "Damaged stock logged");

        if (saved.getAvailableStock() <= saved.getReorderLevel()) {
            // Defer REQUIRES_NEW reorder evaluation until after commit so it never waits on the row lock held here.
            scheduleReorderEvaluation(storeId, sku, TriggerReason.DAMAGE_WRITEOFF);
        }

        return saved;
    }

    @Transactional
    public InventoryReservation reserveStock(ReserveRequest req) {
        if (req.quantity() <= 0) {
            throw new IllegalArgumentException("Reserve quantity must be greater than 0");
        }

        var existing = reservationRepo.findByOrderReferenceAndSku(req.orderReference(), req.sku());
        if (existing.isPresent()) {
            return existing.get();
        }

        StoreInventory item = inventoryRepo.findByStoreIdAndSkuWithLock(req.storeId(), req.sku())
                .orElseThrow(() -> new IllegalArgumentException("Product SKU not found in store: " + req.sku()));

        if (item.getAvailableStock() < req.quantity()) {
            throw new IllegalStateException("Insufficient stock for " + req.sku() + ". Available: " + item.getAvailableStock());
        }

        item.setAvailableStock(item.getAvailableStock() - req.quantity());
        item.setReservedStock(item.getReservedStock() + req.quantity());
        inventoryRepo.save(item);

        Long resolvedBatchId = req.batchId();
        if (resolvedBatchId != null) {
            InventoryBatch batch = batchRepo.lockById(resolvedBatchId)
                    .filter(b -> b.getStoreId().equals(req.storeId()) && b.getSku().equals(req.sku()))
                    .orElseThrow(() -> new IllegalArgumentException("Batch not found for SKU " + req.sku()));
            if (batch.getExpiryDate() != null && batch.getExpiryDate().isBefore(LocalDate.now())) {
                throw new IllegalStateException("Selected batch " + batch.getBatchCode() + " has expired and cannot be sold");
            }
            if (batch.getAvailableQuantity() < req.quantity()) {
                throw new IllegalStateException("Insufficient stock in batch " + batch.getBatchCode());
            }
            batch.setAvailableQuantity(batch.getAvailableQuantity() - req.quantity());
            batch.setReservedQuantity(batch.getReservedQuantity() + req.quantity());
            batchRepo.save(batch);
        }

        LocalDateTime expiresAt = LocalDateTime.now().plusMinutes(HOLD_MINUTES);
        InventoryReservation reservation = InventoryReservation.builder()
                .orderReference(req.orderReference())
                .storeId(req.storeId())
                .sku(req.sku())
                .quantity(req.quantity())
                .batchId(resolvedBatchId)
                .status(ReservationStatus.HELD)
                .expiresAt(expiresAt)
                .build();
        reservationRepo.save(reservation);

        redisTemplate.opsForValue().set(
                redisHoldKey(req.orderReference(), req.sku()),
                req.storeId() + ":" + req.quantity(),
                Duration.ofMinutes(HOLD_MINUTES)
        );
        cacheStockAfterCommit(req.storeId(), req.sku(), item.getAvailableStock());

        recordLedger(req.storeId(), req.sku(), MovementType.STOCK_HELD,
                -req.quantity(), item.getAvailableStock(), req.orderReference(), "Checkout 5-min hold");

        return reservation;
    }

    @Transactional
    public void swapSubstitutedStock(
            Long storeId,
            String missingSku,
            String replacementSku,
            int quantity,
            String orderReference) {
        if (missingSku.equals(replacementSku)) {
            throw new IllegalArgumentException("Replacement SKU must differ from original SKU");
        }

        // Acquire pessimistic locks in deterministic alphabetical SKU order to prevent deadlocks
        String firstSku = missingSku.compareTo(replacementSku) < 0 ? missingSku : replacementSku;
        String secondSku = missingSku.compareTo(replacementSku) < 0 ? replacementSku : missingSku;

        StoreInventory firstLock = inventoryRepo.findByStoreIdAndSkuWithLock(storeId, firstSku)
                .orElseThrow(() -> new IllegalArgumentException("SKU not stocked in store: " + firstSku));
        StoreInventory secondLock = inventoryRepo.findByStoreIdAndSkuWithLock(storeId, secondSku)
                .orElseThrow(() -> new IllegalArgumentException("SKU not stocked in store: " + secondSku));

        StoreInventory missingInv = missingSku.equals(firstSku) ? firstLock : secondLock;
        StoreInventory replacementInv = replacementSku.equals(firstSku) ? firstLock : secondLock;

        if (replacementInv.getAvailableStock() < quantity) {
            throw new IllegalStateException("Insufficient replacement stock for " + replacementSku);
        }

        // Deduct replacement SKU from available shelf stock
        replacementInv.setAvailableStock(replacementInv.getAvailableStock() - quantity);
        inventoryRepo.save(replacementInv);
        cacheStockAfterCommit(storeId, replacementSku, replacementInv.getAvailableStock());
        recordLedger(storeId, replacementSku, MovementType.SUBSTITUTION_SWAPPED,
                -quantity, replacementInv.getAvailableStock(), orderReference,
                "Substituted in place of " + missingSku);

        // Move missing shelf units from original SKU into damaged/shrinkage audit
        missingInv.setDamagedStock(missingInv.getDamagedStock() + quantity);
        inventoryRepo.save(missingInv);
        recordLedger(storeId, missingSku, MovementType.DAMAGED_REPORTED,
                0, missingInv.getAvailableStock(), orderReference,
                "Shelf stock missing/damaged during pick; swapped with " + replacementSku);
    }

    @Transactional
    public boolean hasUnexpiredCheckoutHold(String orderReference) {
        List<InventoryReservation> reservations = reservationRepo.findByOrderReference(orderReference);
        if (reservations.isEmpty()) {
            return false;
        }
        LocalDateTime now = LocalDateTime.now();
        for (InventoryReservation reservation : reservations) {
            if (reservation.getStatus() != ReservationStatus.HELD) {
                return false;
            }
            if (reservation.getExpiresAt() != null && reservation.getExpiresAt().isBefore(now)) {
                return false;
            }
        }
        return true;
    }

    @Transactional
    public List<InventoryReservation> confirmOrder(String orderReference) {
        List<InventoryReservation> reservations = reservationRepo.findByOrderReference(orderReference).stream()
                .sorted(Comparator.comparing(InventoryReservation::getSku))
                .toList();

        if (reservations.isEmpty()) {
            throw new IllegalArgumentException("No reservations found for order: " + orderReference);
        }

        for (InventoryReservation reservation : reservations) {
            if (reservation.getStatus() == ReservationStatus.CONFIRMED) {
                continue;
            }
            if (reservation.getStatus() != ReservationStatus.HELD) {
                throw new IllegalStateException("Cannot confirm reservation in state: " + reservation.getStatus());
            }

            StoreInventory item = inventoryRepo.findByStoreIdAndSkuWithLock(
                    reservation.getStoreId(), reservation.getSku())
                    .orElseThrow(() -> new IllegalStateException("Inventory row missing for SKU: " + reservation.getSku()));

            item.setReservedStock(Math.max(0, item.getReservedStock() - reservation.getQuantity()));
            reservation.setStatus(ReservationStatus.CONFIRMED);

            if (reservation.getBatchId() != null) {
                batchRepo.lockById(reservation.getBatchId()).ifPresent(batch -> {
                    batch.setReservedQuantity(Math.max(0, batch.getReservedQuantity() - reservation.getQuantity()));
                    batchRepo.save(batch);
                });
            }

            inventoryRepo.save(item);
            reservationRepo.save(reservation);
            redisTemplate.delete(redisHoldKey(orderReference, reservation.getSku()));

            recordLedger(reservation.getStoreId(), reservation.getSku(), MovementType.ORDER_CONFIRMED,
                    0, item.getAvailableStock(), orderReference, "Payment confirmed; reserved units sold");

            if (item.getAvailableStock() <= item.getReorderLevel()) {
                // evaluateAndTriggerReorder runs in REQUIRES_NEW; defer until this transaction commits so the
                // separate transaction observes the decremented availableStock instead of the stale pre-commit value.
                scheduleReorderEvaluation(reservation.getStoreId(), reservation.getSku(), TriggerReason.SALE);
            }
        }

        return reservations;
    }

    private void scheduleReorderEvaluation(Long storeId, String sku, TriggerReason reason) {
        AfterCommit.run(() -> {
            try {
                replenishmentService.evaluateAndTriggerReorder(storeId, sku, reason);
            } catch (RuntimeException ex) {
                log.warn("Post-commit reorder evaluation failed for store {} SKU {}: {}", storeId, sku, ex.getMessage());
            }
        });
    }

    @Transactional
    public void releaseOrderReservations(String orderReference, String reason) {
        List<InventoryReservation> reservations = reservationRepo.findByOrderReference(orderReference).stream()
                .sorted(Comparator.comparing(InventoryReservation::getSku))
                .toList();

        for (InventoryReservation res : reservations) {
            if (res.getStatus() == ReservationStatus.HELD) {
                StoreInventory item = inventoryRepo.findByStoreIdAndSkuWithLock(res.getStoreId(), res.getSku())
                        .orElse(null);
                if (item != null) {
                    item.setReservedStock(Math.max(0, item.getReservedStock() - res.getQuantity()));
                    item.setAvailableStock(item.getAvailableStock() + res.getQuantity());
                    inventoryRepo.save(item);
                    if (res.getBatchId() != null) {
                        batchRepo.lockById(res.getBatchId()).ifPresent(batch -> {
                            batch.setReservedQuantity(Math.max(0, batch.getReservedQuantity() - res.getQuantity()));
                            batch.setAvailableQuantity(batch.getAvailableQuantity() + res.getQuantity());
                            batchRepo.save(batch);
                        });
                    }
                    cacheStockAfterCommit(res.getStoreId(), res.getSku(), item.getAvailableStock());
                    recordLedger(res.getStoreId(), res.getSku(), MovementType.HOLD_EXPIRED_RELEASED,
                            res.getQuantity(), item.getAvailableStock(), orderReference, reason);
                }
                res.setStatus(ReservationStatus.CANCELLED);
                reservationRepo.save(res);
                redisTemplate.delete(redisHoldKey(orderReference, res.getSku()));
            }
        }
    }

    @Transactional
    public void restockCancelledConfirmedOrder(String orderReference, String reason) {
        List<InventoryReservation> reservations = reservationRepo.findByOrderReference(orderReference).stream()
                .sorted(Comparator.comparing(InventoryReservation::getSku))
                .toList();

        for (InventoryReservation res : reservations) {
            if (res.getStatus() == ReservationStatus.HELD) {
                releaseOrderReservations(orderReference, reason);
                return;
            }
            if (res.getStatus() == ReservationStatus.CONFIRMED) {
                StoreInventory item = inventoryRepo.findByStoreIdAndSkuWithLock(res.getStoreId(), res.getSku())
                        .orElse(null);
                if (item != null) {
                    item.setAvailableStock(item.getAvailableStock() + res.getQuantity());
                    inventoryRepo.save(item);
                    if (res.getBatchId() != null) {
                        batchRepo.lockById(res.getBatchId()).ifPresent(batch -> {
                            batch.setAvailableQuantity(batch.getAvailableQuantity() + res.getQuantity());
                            batchRepo.save(batch);
                        });
                    }
                    cacheStockAfterCommit(res.getStoreId(), res.getSku(), item.getAvailableStock());
                    recordLedger(res.getStoreId(), res.getSku(), MovementType.ORDER_CANCELLED_RESTOCK,
                            res.getQuantity(), item.getAvailableStock(), orderReference, reason);
                }
                res.setStatus(ReservationStatus.CANCELLED);
                reservationRepo.save(res);
            }
        }
    }

    @Scheduled(fixedDelay = 30000)
    @Transactional
    public void releaseExpiredReservations() {
        List<InventoryReservation> expiredList = reservationRepo
                .findByStatusAndExpiresAtBeforeOrderByStoreIdAscSkuAsc(
                        ReservationStatus.HELD, LocalDateTime.now(), PageRequest.of(0, SWEEP_BATCH_LIMIT));

        for (InventoryReservation res : expiredList) {
            StoreInventory item = inventoryRepo.findByStoreIdAndSkuWithLock(res.getStoreId(), res.getSku())
                    .orElse(null);

            if (item != null) {
                item.setReservedStock(Math.max(0, item.getReservedStock() - res.getQuantity()));
                item.setAvailableStock(item.getAvailableStock() + res.getQuantity());
                inventoryRepo.save(item);
                if (res.getBatchId() != null) {
                    batchRepo.lockById(res.getBatchId()).ifPresent(batch -> {
                        batch.setReservedQuantity(Math.max(0, batch.getReservedQuantity() - res.getQuantity()));
                        batch.setAvailableQuantity(batch.getAvailableQuantity() + res.getQuantity());
                        batchRepo.save(batch);
                    });
                }

                cacheStockAfterCommit(res.getStoreId(), res.getSku(), item.getAvailableStock());

                recordLedger(res.getStoreId(), res.getSku(), MovementType.HOLD_EXPIRED_RELEASED,
                        res.getQuantity(), item.getAvailableStock(), res.getOrderReference(),
                        "Payment window expired; stock released");
            }

            res.setStatus(ReservationStatus.EXPIRED);
            reservationRepo.save(res);
            redisTemplate.delete(redisHoldKey(res.getOrderReference(), res.getSku()));
            log.info("Released expired reservation {} for SKU {}", res.getOrderReference(), res.getSku());
        }
    }

    /**
     * Idempotent expiry quarantine sweep: zeroes availableQuantity on expired batches
     * so expired stock can never be displayed or allocated. Never touches active batches.
     */
    @Scheduled(fixedDelay = 300000)
    @Transactional
    public void quarantineExpiredBatches() {
        List<InventoryBatch> expired = batchRepo
                .findByExpiryDateBeforeAndAvailableQuantityGreaterThanOrderByExpiryDateAsc(
                        LocalDate.now(), 0, PageRequest.of(0, SWEEP_BATCH_LIMIT));
        if (expired.isEmpty()) {
            return;
        }
        int quarantinedBatches = 0;
        int quarantinedUnits = 0;
        for (InventoryBatch batch : expired) {
            int qty = batch.getAvailableQuantity();
            if (qty <= 0) {
                continue;
            }
            batch.setAvailableQuantity(0);
            batchRepo.save(batch);

            inventoryRepo.findByStoreIdAndSkuWithLock(batch.getStoreId(), batch.getSku())
                    .ifPresent(item -> {
                        int deduct = Math.min(item.getAvailableStock(), qty);
                        if (deduct > 0) {
                            item.setAvailableStock(item.getAvailableStock() - deduct);
                            item.setDamagedStock(item.getDamagedStock() + deduct);
                            inventoryRepo.save(item);
                            cacheStockAfterCommit(item.getStoreId(), item.getSku(), item.getAvailableStock());
                        }
                        recordLedger(batch.getStoreId(), batch.getSku(), MovementType.DAMAGED_REPORTED,
                                -deduct, item.getAvailableStock(), batch.getBatchCode(),
                                "Expired batch quarantined (expiry=" + batch.getExpiryDate() + ")");
                        if (item.getAvailableStock() <= item.getReorderLevel()) {
                            // Defer REQUIRES_NEW reorder evaluation until after commit so it never waits on the row lock held here.
                            scheduleReorderEvaluation(item.getStoreId(), item.getSku(), TriggerReason.EXPIRY_QUARANTINE);
                        }
                    });
            quarantinedBatches++;
            quarantinedUnits += qty;
        }
        if (quarantinedBatches > 0) {
            log.warn("Quarantined {} expired inventory batches ({} units).", quarantinedBatches, quarantinedUnits);
        }
    }

    /**
     * Re-syncs Redis stock cache from committed PostgreSQL state if a multi-SKU
     * checkout transaction rolls back.
     */
    public void rollbackRedisHold(String orderReference, Long storeId, String sku) {
        redisTemplate.delete(redisHoldKey(orderReference, sku));
        inventoryRepo.findByStoreIdAndSku(storeId, sku).ifPresent(item -> {
            try {
                redisTemplate.opsForValue().set(
                        redisStockKey(storeId, sku),
                        String.valueOf(item.getAvailableStock()),
                        STOCK_CACHE_TTL);
            } catch (Exception ex) {
                log.debug("Redis stock cache resync skipped for store {} SKU {}: {}", storeId, sku, ex.getMessage());
            }
        });
    }

    /**
     * Defers Redis stock cache refresh until after the surrounding transaction commits and
     * applies a bounded TTL so stale values self-heal from PostgreSQL.
     */
    private void cacheStockAfterCommit(Long storeId, String sku, int availableStock) {
        AfterCommit.run(() -> {
            try {
                redisTemplate.opsForValue().set(
                        redisStockKey(storeId, sku),
                        String.valueOf(availableStock),
                        STOCK_CACHE_TTL);
            } catch (Exception ex) {
                log.debug("Redis stock cache refresh skipped for store {} SKU {}: {}", storeId, sku, ex.getMessage());
            }
        });
    }

    private void recordLedger(Long storeId, String sku, MovementType type,
            int change, int balanceAfter, String ref, String remarks) {
        ledgerRepo.save(InventoryLedger.builder()
                .storeId(storeId)
                .sku(sku)
                .movementType(type)
                .quantityChange(change)
                .balanceAfter(balanceAfter)
                .referenceId(ref)
                .remarks(remarks)
                .build());
    }

    private String redisStockKey(Long storeId, String sku) {
        return "stock:" + storeId + ":" + sku;
    }

    private String redisHoldKey(String orderReference, String sku) {
        return "hold:" + orderReference + ":" + sku;
    }
}
