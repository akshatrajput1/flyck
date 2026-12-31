package com.flyck.inventory.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.flyck.common.tx.AfterCommit;
import com.flyck.inventory.dto.ReplenishmentDtos.CreateManualPoRequest;
import com.flyck.inventory.dto.ReplenishmentDtos.ExpiringBatchDto;
import com.flyck.inventory.dto.ReplenishmentDtos.MarkInTransitRequest;
import com.flyck.inventory.dto.ReplenishmentDtos.PurchaseOrderDto;
import com.flyck.inventory.dto.ReplenishmentDtos.ReceiveGrnRequest;
import com.flyck.inventory.dto.ReplenishmentDtos.ReplenishmentKpiDto;
import com.flyck.inventory.dto.ReplenishmentDtos.RestockEventPayload;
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
import com.flyck.notification.FlyckMailService;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Service
@RequiredArgsConstructor
@Slf4j
public class ReplenishmentService {

    private final PurchaseOrderRepository poRepo;
    private final StoreInventoryRepository inventoryRepo;
    private final InventoryBatchRepository batchRepo;
    private final InventoryLedgerRepository ledgerRepo;
    private final SupplierRepository supplierRepo;
    private final SupplierProductRepository supplierProductRepo;
    private final RestockSubscriptionRepository restockSubRepo;
    private final StringRedisTemplate redisTemplate;
    private final SimpMessagingTemplate messagingTemplate;
    private final JdbcTemplate jdbcTemplate;

    @Autowired(required = false)
    private FlyckMailService flyckMailService;

    /**
     * Inbound-aware reorder check: evaluates (nonExpiredAvailable + openPoRemaining) <= reorderLevel.
     * Protected by PostgreSQL partial unique index uq_open_po_store_sku against duplicate open POs.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public PurchaseOrder evaluateAndTriggerReorder(Long storeId, String sku, TriggerReason reason) {
        StoreInventory item = inventoryRepo.findByStoreIdAndSku(storeId, sku).orElse(null);
        if (item == null) {
            return null;
        }

        int batchSum = batchRepo.sumNonExpiredAvailableQty(storeId, sku, LocalDate.now());
        int effectiveAvailable = Math.min(item.getAvailableStock(), Math.max(0, batchSum));
        if (batchSum == 0 && item.getAvailableStock() > 0) {
            // Legacy SKU without batch rows: trust store_inventory availableStock
            List<InventoryBatch> allBatches = batchRepo.findByStoreIdAndSkuOrderByExpiryDateAsc(storeId, sku);
            if (allBatches.isEmpty()) {
                effectiveAvailable = item.getAvailableStock();
            }
        }

        int openPoRemaining = poRepo.sumOpenRemainingQty(storeId, sku, PurchaseOrder.OPEN_STATUSES);
        if (effectiveAvailable + openPoRemaining > item.getReorderLevel()) {
            return null;
        }

        SupplierProduct sp = supplierProductRepo.findBySku(sku).orElse(null);
        Long supplierId = sp != null ? sp.getSupplierId() : defaultSupplierId();
        int leadMinutes = 30;
        if (supplierId != null) {
            leadMinutes = supplierRepo.findById(supplierId)
                    .map(Supplier::getLeadTimeMinutes)
                    .orElse(30);
        }
        int orderQty = sp != null && sp.getReorderQty() != null && sp.getReorderQty() > 0
                ? sp.getReorderQty()
                : Math.max(12, item.getReorderQuantity());
        BigDecimal unitCost = sp != null ? sp.getUnitCost() : BigDecimal.ZERO;

        String poNum = "PO-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        LocalDateTime eta = LocalDateTime.now().plusMinutes(leadMinutes);

        LocalDateTime now = LocalDateTime.now();
        int inserted = jdbcTemplate.update(
                """
                INSERT INTO purchase_orders (
                    po_number, store_id, supplier_id, sku, ordered_quantity, received_qty,
                    unit_cost, expected_eta, trigger_reason, status, created_at, updated_at
                )
                VALUES (?, ?, ?, ?, ?, 0, ?, ?, ?, ?, ?, ?)
                ON CONFLICT DO NOTHING
                """,
                poNum, storeId, supplierId, sku, orderQty,
                unitCost, eta, reason.name(), PoStatus.AUTO_CREATED.name(), now, now);
        if (inserted == 0) {
            log.debug("Skipped duplicate open PO for store {} SKU {} ({})", storeId, sku, reason);
            return null;
        }

        PurchaseOrder saved = poRepo.findByPoNumber(poNum).orElse(null);
        item.setRestockStatus(RestockStatus.PO_GENERATED);
        inventoryRepo.save(item);

        broadcastRestockEvent(new RestockEventPayload(
                "PO_AUTO_CREATED",
                storeId,
                sku,
                item.getAvailableStock(),
                poNum,
                RestockStatus.PO_GENERATED.name(),
                eta
        ));
        log.warn("AUTO-RESTOCK TRIGGERED: {} ({}) Store {} SKU {} effective={} open={} reorder={}",
                poNum, reason, storeId, sku, effectiveAvailable, openPoRemaining, item.getReorderLevel());
        return saved;
    }

    @Transactional
    public PurchaseOrderDto createManualPo(CreateManualPoRequest req) {
        StoreInventory item = inventoryRepo.findByStoreIdAndSku(req.storeId(), req.sku())
                .orElseThrow(() -> new IllegalArgumentException("SKU not found in store " + req.storeId() + ": " + req.sku()));

        List<PurchaseOrder> existing = poRepo.findByStoreIdAndSkuAndStatusIn(
                req.storeId(), req.sku(), PurchaseOrder.OPEN_STATUSES);
        if (!existing.isEmpty()) {
            throw new IllegalStateException("An open purchase order already exists for " + req.sku()
                    + " (" + existing.get(0).getPoNumber() + ")");
        }

        SupplierProduct sp = supplierProductRepo.findBySku(req.sku()).orElse(null);
        Long supplierId = req.supplierId() != null
                ? req.supplierId()
                : (sp != null ? sp.getSupplierId() : defaultSupplierId());
        int leadMinutes = req.etaMinutes() != null ? req.etaMinutes()
                : (supplierId != null ? supplierRepo.findById(supplierId).map(Supplier::getLeadTimeMinutes).orElse(30) : 30);
        BigDecimal unitCost = req.unitCost() != null ? req.unitCost()
                : (sp != null ? sp.getUnitCost() : BigDecimal.ZERO);

        String poNum = "PO-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        LocalDateTime eta = LocalDateTime.now().plusMinutes(leadMinutes);

        PurchaseOrder po = poRepo.save(PurchaseOrder.builder()
                .poNumber(poNum)
                .storeId(req.storeId())
                .supplierId(supplierId)
                .sku(req.sku())
                .orderedQuantity(req.orderedQuantity())
                .receivedQty(0)
                .unitCost(unitCost)
                .expectedEta(eta)
                .triggerReason(TriggerReason.MANUAL)
                .status(PoStatus.AUTO_CREATED)
                .build());

        item.setRestockStatus(RestockStatus.PO_GENERATED);
        inventoryRepo.save(item);

        broadcastRestockEvent(new RestockEventPayload(
                "PO_CREATED", req.storeId(), req.sku(), item.getAvailableStock(),
                po.getPoNumber(), RestockStatus.PO_GENERATED.name(), eta));
        return toDto(po, loadSupplierNames(), Map.of(key(item.getStoreId(), item.getSku()), item.getProductName()));
    }

    @Transactional
    public PurchaseOrderDto approvePo(String poNumber) {
        PurchaseOrder po = poRepo.findByPoNumberWithLock(poNumber)
                .orElseThrow(() -> new IllegalArgumentException("Purchase Order not found: " + poNumber));
        if (po.getStatus() != PoStatus.AUTO_CREATED) {
            throw new IllegalStateException("Only AUTO_CREATED POs can be approved (current: " + po.getStatus() + ")");
        }
        po.setStatus(PoStatus.APPROVED);
        po.setApprovedAt(LocalDateTime.now());
        PurchaseOrder saved = poRepo.save(po);

        StoreInventory inv = inventoryRepo.findByStoreIdAndSku(po.getStoreId(), po.getSku()).orElse(null);
        broadcastRestockEvent(new RestockEventPayload(
                "PO_APPROVED", po.getStoreId(), po.getSku(),
                inv != null ? inv.getAvailableStock() : 0,
                saved.getPoNumber(), RestockStatus.PO_GENERATED.name(), saved.getExpectedEta()));
        return toSingleDto(saved);
    }

    @Transactional
    public PurchaseOrderDto markInTransit(String poNumber, MarkInTransitRequest req) {
        PurchaseOrder po = poRepo.findByPoNumberWithLock(poNumber)
                .orElseThrow(() -> new IllegalArgumentException("Purchase Order not found: " + poNumber));
        if (po.getStatus() != PoStatus.AUTO_CREATED && po.getStatus() != PoStatus.APPROVED) {
            throw new IllegalStateException("Cannot mark PO IN_TRANSIT from status " + po.getStatus());
        }
        LocalDateTime eta = po.getExpectedEta();
        if (req != null) {
            if (req.expectedEta() != null) {
                eta = req.expectedEta();
            } else if (req.etaMinutes() != null) {
                eta = LocalDateTime.now().plusMinutes(req.etaMinutes());
            }
        }
        if (eta == null || eta.isBefore(LocalDateTime.now())) {
            eta = LocalDateTime.now().plusMinutes(25);
        }
        po.setStatus(PoStatus.IN_TRANSIT);
        po.setExpectedEta(eta);
        if (po.getApprovedAt() == null) {
            po.setApprovedAt(LocalDateTime.now());
        }
        PurchaseOrder saved = poRepo.save(po);

        int available = 0;
        StoreInventory inv = inventoryRepo.findByStoreIdAndSkuWithLock(po.getStoreId(), po.getSku()).orElse(null);
        if (inv != null) {
            inv.setRestockStatus(RestockStatus.IN_TRANSIT);
            inventoryRepo.save(inv);
            available = inv.getAvailableStock();
        }
        broadcastRestockEvent(new RestockEventPayload(
                "PO_IN_TRANSIT", po.getStoreId(), po.getSku(), available,
                saved.getPoNumber(), RestockStatus.IN_TRANSIT.name(), eta));
        return toSingleDto(saved);
    }

    @Transactional
    public PurchaseOrderDto cancelPo(String poNumber) {
        PurchaseOrder po = poRepo.findByPoNumberWithLock(poNumber)
                .orElseThrow(() -> new IllegalArgumentException("Purchase Order not found: " + poNumber));
        if (!po.isOpen()) {
            throw new IllegalStateException("Only open POs can be cancelled (current: " + po.getStatus() + ")");
        }
        po.setStatus(PoStatus.CANCELLED);
        PurchaseOrder saved = poRepo.save(po);

        int available = 0;
        StoreInventory inv = inventoryRepo.findByStoreIdAndSkuWithLock(po.getStoreId(), po.getSku()).orElse(null);
        if (inv != null) {
            inv.setRestockStatus(RestockStatus.IDLE);
            inventoryRepo.save(inv);
            available = inv.getAvailableStock();
        }
        broadcastRestockEvent(new RestockEventPayload(
                "PO_CANCELLED", po.getStoreId(), po.getSku(), available,
                saved.getPoNumber(), RestockStatus.IDLE.name(), null));
        return toSingleDto(saved);
    }

    /**
     * Receives a Goods Receipt Note (GRN), supporting partial and full receipt.
     * Creates a fresh FEFO inventory_batches row, increments store_inventory, logs PURCHASE_RECEIPT,
     * refreshes Redis stock cache, notifies restock subscribers, and broadcasts STOMP update.
     */
    @Transactional
    public PurchaseOrderDto receiveGrn(String poNumber, ReceiveGrnRequest req) {
        if (req.receivedQty() == null || req.receivedQty() <= 0) {
            throw new IllegalArgumentException("Received quantity must be greater than 0");
        }
        if (req.expiryDate() == null || req.expiryDate().isBefore(LocalDate.now())) {
            throw new IllegalArgumentException("GRN batch expiry date must be today or in the future");
        }

        PurchaseOrder po = poRepo.findByPoNumberWithLock(poNumber)
                .orElseThrow(() -> new IllegalArgumentException("Purchase Order not found: " + poNumber));
        if (!po.isOpen()) {
            throw new IllegalStateException("Purchase Order is already closed: " + po.getStatus());
        }

        int orderedQty = po.getOrderedQuantity() != null ? po.getOrderedQuantity() : 0;
        int alreadyReceived = po.getReceivedQty() != null ? po.getReceivedQty() : 0;
        int remainingQty = orderedQty - alreadyReceived;
        if (remainingQty <= 0) {
            throw new IllegalStateException("Purchase Order " + poNumber + " has no remaining quantity to receive");
        }
        if (req.receivedQty() > remainingQty) {
            throw new IllegalStateException("Received quantity " + req.receivedQty()
                    + " exceeds remaining ordered quantity " + remainingQty + " for " + poNumber);
        }

        StoreInventory inv = inventoryRepo.findByStoreIdAndSkuWithLock(po.getStoreId(), po.getSku())
                .orElseThrow(() -> new IllegalStateException("Store inventory missing for SKU: " + po.getSku()));

        int newReceivedTotal = alreadyReceived + req.receivedQty();
        BigDecimal effectiveCost = req.unitCost() != null ? req.unitCost() : po.getUnitCost();

        // Create a fresh FEFO batch row (handling unique (store, sku, expiry_date, ripeness_tag) safely)
        String suffix = po.getPoNumber().replace("PO-", "");
        String batchCode = (req.batchCode() != null && !req.batchCode().isBlank())
                ? req.batchCode().trim()
                : "GRN-" + suffix + "-" + UUID.randomUUID().toString().substring(0, 4).toUpperCase();
        if (batchRepo.findByStoreIdAndSkuAndBatchCode(po.getStoreId(), po.getSku(), batchCode).isPresent()) {
            throw new IllegalStateException("Batch code " + batchCode + " already exists for SKU "
                    + po.getSku() + " in store " + po.getStoreId());
        }
        long daysOut = Math.max(0, ChronoUnit.DAYS.between(LocalDate.now(), req.expiryDate()));
        String baseTag = (req.ripenessTag() != null && !req.ripenessTag().isBlank())
                ? req.ripenessTag().trim()
                : "Fresh (" + daysOut + "d) • " + batchCode;

        InventoryBatch freshBatch = InventoryBatch.builder()
                .storeId(po.getStoreId())
                .sku(po.getSku())
                .batchCode(batchCode)
                .expiryDate(req.expiryDate())
                .ripenessTag(baseTag)
                .availableQuantity(req.receivedQty())
                .reservedQuantity(0)
                .unitCost(effectiveCost)
                .build();
        batchRepo.save(freshBatch);

        inv.setAvailableStock(inv.getAvailableStock() + req.receivedQty());
        boolean fullyReceived = newReceivedTotal >= po.getOrderedQuantity();
        po.setReceivedQty(newReceivedTotal);
        if (effectiveCost != null) {
            po.setUnitCost(effectiveCost);
        }
        if (fullyReceived) {
            po.setStatus(PoStatus.RECEIVED);
            po.setReceivedAt(LocalDateTime.now());
            inv.setRestockStatus(RestockStatus.IDLE);
        } else {
            po.setStatus(PoStatus.PARTIALLY_RECEIVED);
            inv.setRestockStatus(RestockStatus.IN_TRANSIT);
        }

        StoreInventory savedInv = inventoryRepo.save(inv);
        PurchaseOrder savedPo = poRepo.save(po);

        ledgerRepo.save(InventoryLedger.builder()
                .storeId(po.getStoreId())
                .sku(po.getSku())
                .movementType(MovementType.PURCHASE_RECEIPT)
                .quantityChange(req.receivedQty())
                .balanceAfter(savedInv.getAvailableStock())
                .referenceId(po.getPoNumber())
                .remarks("GRN batch " + freshBatch.getBatchCode() + " (exp " + req.expiryDate() + ")")
                .build());

        AfterCommit.run(() -> {
            try {
                redisTemplate.opsForValue().set(
                        "stock:" + po.getStoreId() + ":" + po.getSku(),
                        String.valueOf(savedInv.getAvailableStock()),
                        Duration.ofMinutes(10)
                );
            } catch (Exception ex) {
                log.debug("Redis cache refresh skipped during GRN: {}", ex.getMessage());
            }
        });

        // Flip matching restock subscriptions to notified and queue async back-in-stock emails after commit.
        List<RestockSubscription> subs = restockSubRepo
                .findByStoreIdAndSkuAndNotifiedFalse(po.getStoreId(), po.getSku());
        if (!subs.isEmpty()) {
            for (RestockSubscription sub : subs) {
                sub.setNotified(true);
            }
            restockSubRepo.saveAll(subs);
            log.info("RESTOCK NOTIFY READY: {} subscriber(s) alerted for Store {} SKU {}",
                    subs.size(), po.getStoreId(), po.getSku());
            String productName = savedInv.getProductName() != null && !savedInv.getProductName().isBlank()
                    ? savedInv.getProductName() : po.getSku();
            String storeLabel = "Flyck dark store " + po.getStoreId();
            for (RestockSubscription sub : subs) {
                String email = sub.getEmail();
                if (email != null && !email.isBlank()) {
                    AfterCommit.run(() -> {
                        if (flyckMailService != null) {
                            flyckMailService.sendBackInStock(email, productName, storeLabel);
                        }
                    });
                }
            }
        }

        broadcastRestockEvent(new RestockEventPayload(
                fullyReceived ? "INVENTORY_RESTOCKED" : "PO_PARTIALLY_RECEIVED",
                po.getStoreId(),
                po.getSku(),
                savedInv.getAvailableStock(),
                savedPo.getPoNumber(),
                savedInv.getRestockStatus().name(),
                fullyReceived ? null : savedPo.getExpectedEta()
        ));

        return toSingleDto(savedPo);
    }

    public Page<PurchaseOrderDto> listPurchaseOrders(Long storeId, PoStatus status, int page, int size) {
        int safePage = Math.max(0, Math.min(10_000, page));
        int safeSize = Math.min(100, Math.max(1, size));
        PageRequest pageable = PageRequest.of(safePage, safeSize, Sort.by(Sort.Direction.DESC, "id"));

        Page<PurchaseOrder> rawPage;
        if (storeId != null && status != null) {
            rawPage = poRepo.findByStoreIdAndStatusOrderByIdDesc(storeId, status, pageable);
        } else if (storeId != null) {
            rawPage = poRepo.findByStoreIdOrderByIdDesc(storeId, pageable);
        } else if (status != null) {
            rawPage = poRepo.findByStatusOrderByIdDesc(status, pageable);
        } else {
            rawPage = poRepo.findAll(pageable);
        }

        Map<Long, String> supplierNames = loadSupplierNames();
        Map<String, String> productNames = new HashMap<>();
        for (PurchaseOrder po : rawPage.getContent()) {
            String k = key(po.getStoreId(), po.getSku());
            productNames.computeIfAbsent(k, ignored ->
                    inventoryRepo.findByStoreIdAndSku(po.getStoreId(), po.getSku())
                            .map(StoreInventory::getProductName)
                            .orElse(po.getSku()));
        }

        List<PurchaseOrderDto> dtos = rawPage.getContent().stream()
                .map(po -> toDto(po, supplierNames, productNames))
                .toList();
        return new PageImpl<>(dtos, pageable, rawPage.getTotalElements());
    }

    public ReplenishmentKpiDto getKpis(Long storeId) {
        long stockoutSkus = storeId != null
                ? inventoryRepo.findByStoreId(storeId).stream().filter(i -> i.getAvailableStock() <= 0).count()
                : inventoryRepo.findAll().stream().filter(i -> i.getAvailableStock() <= 0).count();

        List<PurchaseOrder> allPos = storeId != null
                ? poRepo.findByStoreIdOrderByIdDesc(storeId, PageRequest.of(0, 500)).getContent()
                : poRepo.findAll();

        long openCount = 0;
        long inTransitCount = 0;
        BigDecimal inTransitValue = BigDecimal.ZERO;
        long closedOrdered = 0;
        long closedReceived = 0;

        for (PurchaseOrder po : allPos) {
            if (po.isOpen()) {
                openCount++;
            }
            if (po.getStatus() == PoStatus.IN_TRANSIT || po.getStatus() == PoStatus.PARTIALLY_RECEIVED) {
                inTransitCount++;
                BigDecimal cost = po.getUnitCost() != null ? po.getUnitCost() : BigDecimal.ZERO;
                inTransitValue = inTransitValue.add(cost.multiply(BigDecimal.valueOf(po.remainingQty())));
            }
            if (po.getStatus() == PoStatus.RECEIVED || po.getStatus() == PoStatus.PARTIALLY_RECEIVED) {
                closedOrdered += po.getOrderedQuantity() != null ? po.getOrderedQuantity() : 0;
                closedReceived += po.getReceivedQty() != null ? po.getReceivedQty() : 0;
            }
        }

        double fillRate = closedOrdered > 0
                ? BigDecimal.valueOf(closedReceived * 100.0 / closedOrdered)
                        .setScale(1, RoundingMode.HALF_UP)
                        .doubleValue()
                : 100.0;

        return new ReplenishmentKpiDto(stockoutSkus, openCount, inTransitCount, inTransitValue, fillRate);
    }

    public List<Supplier> listSuppliers() {
        return supplierRepo.findByActiveTrueOrderByNameAsc();
    }

    /**
     * Active batches expiring within the next 24-48 hours (day granularity: tomorrow and the day after).
     * Expired batches (expiry_date &lt; today) are strictly excluded and remain quarantined.
     */
    public List<ExpiringBatchDto> listExpiringSoonBatches(Long storeId) {
        LocalDate today = LocalDate.now();
        List<InventoryBatch> batches = batchRepo
                .findByExpiryDateBetweenAndAvailableQuantityGreaterThanOrderByExpiryDateAsc(
                        today.plusDays(1), today.plusDays(2), 0);
        if (batches.isEmpty()) {
            return List.of();
        }
        Map<Long, String> namesByBatch = new HashMap<>();
        Map<Long, BigDecimal> priceByBatch = new HashMap<>();
        List<Object> args = new java.util.ArrayList<>();
        String placeholders = batches.stream().map(b -> "?").collect(java.util.stream.Collectors.joining(","));
        batches.forEach(b -> args.add(b.getId()));
        jdbcTemplate.query(
                "SELECT b.id, COALESCE(si.product_name, p.name, b.sku) AS product_name, "
                        + "COALESCE(p.selling_price, 0) AS selling_price "
                        + "FROM inventory_batches b "
                        + "LEFT JOIN products p ON p.sku = b.sku "
                        + "LEFT JOIN store_inventory si ON si.store_id = b.store_id AND si.sku = b.sku "
                        + "WHERE b.id IN (" + placeholders + ")",
                rs -> {
                    namesByBatch.put(rs.getLong("id"), rs.getString("product_name"));
                    priceByBatch.put(rs.getLong("id"), rs.getBigDecimal("selling_price"));
                },
                args.toArray());
        return batches.stream()
                .filter(b -> storeId == null || storeId.equals(b.getStoreId()))
                .map(b -> toExpiringBatchDto(
                        b,
                        namesByBatch.getOrDefault(b.getId(), b.getSku()),
                        priceByBatch.getOrDefault(b.getId(), BigDecimal.ZERO),
                        today))
                .toList();
    }

    @Transactional
    public ExpiringBatchDto applyClearanceMarkdown(Long batchId, Integer discountPct) {
        if (batchId == null) {
            throw new IllegalArgumentException("Batch id is required");
        }
        if (discountPct == null || discountPct < InventoryBatch.MIN_CLEARANCE_PCT
                || discountPct > InventoryBatch.MAX_CLEARANCE_PCT) {
            throw new IllegalArgumentException("Clearance discount must be between "
                    + InventoryBatch.MIN_CLEARANCE_PCT + "% and " + InventoryBatch.MAX_CLEARANCE_PCT + "%");
        }
        InventoryBatch batch = batchRepo.lockById(batchId)
                .orElseThrow(() -> new IllegalArgumentException("Inventory batch not found: " + batchId));
        LocalDate today = LocalDate.now();
        if (batch.getExpiryDate() == null || batch.getExpiryDate().isBefore(today)) {
            throw new IllegalStateException("Expired or quarantined batches cannot receive clearance markdown");
        }
        if (batch.getExpiryDate().isAfter(today.plusDays(2))) {
            throw new IllegalStateException("Clearance markdown is only allowed on batches expiring within 48 hours");
        }
        if (batch.getAvailableQuantity() == null || batch.getAvailableQuantity() <= 0) {
            throw new IllegalStateException("Batch has no available stock to mark down");
        }
        batch.setClearanceDiscountPct(discountPct);
        InventoryBatch saved = batchRepo.save(batch);

        List<Map<String, Object>> meta = jdbcTemplate.queryForList(
                "SELECT si.product_name AS store_product_name, p.name AS catalog_product_name, "
                        + "p.selling_price "
                        + "FROM (SELECT 1) x "
                        + "LEFT JOIN products p ON p.sku = ? "
                        + "LEFT JOIN store_inventory si ON si.store_id = ? AND si.sku = ? LIMIT 1",
                saved.getSku(), saved.getStoreId(), saved.getSku());
        String productName = saved.getSku();
        BigDecimal sellingPrice = BigDecimal.ZERO;
        if (!meta.isEmpty()) {
            Object spn = meta.get(0).get("store_product_name");
            Object cpn = meta.get(0).get("catalog_product_name");
            Object sp = meta.get(0).get("selling_price");
            if (spn != null) {
                productName = String.valueOf(spn);
            } else if (cpn != null) {
                productName = String.valueOf(cpn);
            }
            if (sp instanceof BigDecimal bd) sellingPrice = bd;
        }
        ExpiringBatchDto dto = toExpiringBatchDto(saved, productName, sellingPrice, today);

        storeInventoryFor(saved.getStoreId(), saved.getSku()).ifPresent(inv -> broadcastRestockEvent(
                new RestockEventPayload(
                        "BATCH_CLEARANCE",
                        saved.getStoreId(),
                        saved.getSku(),
                        inv.getAvailableStock(),
                        null,
                        inv.getRestockStatus() != null ? inv.getRestockStatus().name() : null,
                        null)));
        return dto;
    }

    private java.util.Optional<StoreInventory> storeInventoryFor(Long storeId, String sku) {
        try {
            return inventoryRepo.findByStoreIdAndSku(storeId, sku);
        } catch (Exception ex) {
            return java.util.Optional.empty();
        }
    }

    private ExpiringBatchDto toExpiringBatchDto(
            InventoryBatch b, String productName, BigDecimal sellingPrice, LocalDate today) {
        long days = ChronoUnit.DAYS.between(today, b.getExpiryDate());
        BigDecimal base = sellingPrice != null ? sellingPrice : BigDecimal.ZERO;
        Integer pct = b.effectiveClearancePct();
        BigDecimal clearancePrice = pct != null ? InventoryBatch.applyClearance(base, pct) : null;
        String label = days <= 1 ? "Expiring tomorrow" : "Expires in " + days + " days";
        return new ExpiringBatchDto(
                b.getId(),
                b.getStoreId(),
                b.getSku(),
                productName,
                b.getBatchCode(),
                b.getExpiryDate(),
                days,
                b.getAvailableQuantity(),
                b.getUnitCost(),
                base,
                pct,
                clearancePrice,
                label);
    }

    @Transactional
    public RestockSubscription subscribeRestock(Long userId, String email, Long storeId, String sku) {
        var existing = restockSubRepo.findByUserIdAndStoreIdAndSkuAndNotifiedFalse(userId, storeId, sku);
        if (existing.isPresent()) {
            return existing.get();
        }
        return restockSubRepo.save(RestockSubscription.builder()
                .userId(userId)
                .storeId(storeId)
                .sku(sku)
                .email(email != null ? email : "")
                .notified(false)
                .build());
    }

    @Transactional
    public void unsubscribeRestock(Long userId, Long storeId, String sku) {
        restockSubRepo.deleteByUserIdAndStoreIdAndSkuAndNotifiedFalse(userId, storeId, sku);
    }

    private void broadcastRestockEvent(RestockEventPayload payload) {
        AfterCommit.run(() -> {
            try {
                messagingTemplate.convertAndSend("/topic/stores/" + payload.storeId() + "/inventory", payload);
                messagingTemplate.convertAndSend("/topic/admin/replenishment", payload);
            } catch (Exception ex) {
                log.debug("STOMP restock broadcast skipped: {}", ex.getMessage());
            }
        });
    }

    private Long defaultSupplierId() {
        return supplierRepo.findByActiveTrueOrderByNameAsc().stream()
                .findFirst()
                .map(Supplier::getId)
                .orElse(null);
    }

    private Map<Long, String> loadSupplierNames() {
        Map<Long, String> map = new HashMap<>();
        for (Supplier s : supplierRepo.findAll()) {
            map.put(s.getId(), s.getName());
        }
        return map;
    }

    private PurchaseOrderDto toSingleDto(PurchaseOrder po) {
        String prodName = inventoryRepo.findByStoreIdAndSku(po.getStoreId(), po.getSku())
                .map(StoreInventory::getProductName)
                .orElse(po.getSku());
        return toDto(po, loadSupplierNames(), Map.of(key(po.getStoreId(), po.getSku()), prodName));
    }

    private PurchaseOrderDto toDto(PurchaseOrder po, Map<Long, String> suppliers, Map<String, String> products) {
        BigDecimal cost = po.getUnitCost() != null ? po.getUnitCost() : BigDecimal.ZERO;
        BigDecimal lineValue = cost.multiply(BigDecimal.valueOf(po.getOrderedQuantity() != null ? po.getOrderedQuantity() : 0));
        return new PurchaseOrderDto(
                po.getId(),
                po.getPoNumber(),
                po.getStoreId(),
                po.getSupplierId(),
                po.getSupplierId() != null ? suppliers.getOrDefault(po.getSupplierId(), "Default Supplier") : "Default Supplier",
                po.getSku(),
                products.getOrDefault(key(po.getStoreId(), po.getSku()), po.getSku()),
                po.getOrderedQuantity(),
                po.getReceivedQty(),
                po.remainingQty(),
                cost,
                lineValue,
                po.getExpectedEta(),
                po.getTriggerReason(),
                po.getStatus(),
                po.getCreatedAt(),
                po.getApprovedAt(),
                po.getReceivedAt(),
                po.getUpdatedAt()
        );
    }

    private String key(Long storeId, String sku) {
        return storeId + ":" + sku;
    }
}
