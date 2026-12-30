package com.flyck.inventory.controller;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.flyck.inventory.dto.AddStockRequest;
import com.flyck.inventory.dto.ConfirmOrderRequest;
import com.flyck.inventory.dto.ReserveRequest;
import com.flyck.inventory.entity.InventoryLedger;
import com.flyck.inventory.entity.PurchaseOrder;
import com.flyck.inventory.entity.StoreInventory;
import com.flyck.inventory.repository.InventoryLedgerRepository;
import com.flyck.inventory.repository.PurchaseOrderRepository;
import com.flyck.inventory.repository.StoreInventoryRepository;
import com.flyck.inventory.service.InventoryService;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/v1/inventory")
@RequiredArgsConstructor
public class InventoryController {

    private static final int MAX_STRESS_USERS = 200;

    private final InventoryService inventoryService;
    private final StoreInventoryRepository inventoryRepo;
    private final InventoryLedgerRepository ledgerRepo;
    private final PurchaseOrderRepository poRepo;

    @PostMapping("/stock")
    public ResponseEntity<StoreInventory> addOrRestock(
            @RequestAttribute("role") String role,
            @RequestAttribute(value = "storeId", required = false) Long userStoreId,
            @Valid @RequestBody AddStockRequest request) {
        enforceStoreAccess(role, userStoreId, request.storeId());
        return ResponseEntity.ok(inventoryService.addOrRestockItem(request));
    }

    @PostMapping("/reserve")
    public ResponseEntity<?> reserve(
            @RequestAttribute("role") String role,
            @RequestAttribute(value = "storeId", required = false) Long userStoreId,
            @Valid @RequestBody ReserveRequest request) {
        enforceStoreAccess(role, userStoreId, request.storeId());
        try {
            return ResponseEntity.ok(inventoryService.reserveStock(request));
        } catch (IllegalStateException | IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/confirm")
    public ResponseEntity<?> confirm(
            @RequestAttribute("role") String role,
            @Valid @RequestBody ConfirmOrderRequest request) {
        if (!"ADMIN".equals(role)) {
            throw new AccessDeniedException("Only ADMIN can manually confirm inventory reservations");
        }
        try {
            return ResponseEntity.ok(inventoryService.confirmOrder(request.orderReference()));
        } catch (IllegalStateException | IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @GetMapping("/{storeId}/{sku}")
    public ResponseEntity<?> getStock(
            @RequestAttribute("role") String role,
            @RequestAttribute(value = "storeId", required = false) Long userStoreId,
            @PathVariable Long storeId,
            @PathVariable String sku) {
        enforceStoreAccess(role, userStoreId, storeId);
        return inventoryRepo.findByStoreIdAndSku(storeId, sku)
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.notFound().build());
    }

    @GetMapping("/ledger")
    public Page<InventoryLedger> getLedger(
            @RequestAttribute("role") String role,
            @RequestAttribute(value = "storeId", required = false) Long userStoreId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        int safeSize = Math.min(100, Math.max(1, size));
        int safePage = Math.max(0, Math.min(10_000, page));
        PageRequest pageable = PageRequest.of(safePage, safeSize, Sort.by(Sort.Direction.DESC, "id"));
        if (!"ADMIN".equals(role)) {
            if (userStoreId == null) {
                throw new AccessDeniedException("Missing assigned store for role " + role);
            }
            return ledgerRepo.findByStoreIdOrderByIdDesc(userStoreId, pageable);
        }
        return ledgerRepo.findAll(pageable);
    }

    @GetMapping("/purchase-orders")
    public Page<PurchaseOrder> getPurchaseOrders(
            @RequestAttribute("role") String role,
            @RequestAttribute(value = "storeId", required = false) Long userStoreId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        int safeSize = Math.min(100, Math.max(1, size));
        int safePage = Math.max(0, Math.min(10_000, page));
        PageRequest pageable = PageRequest.of(safePage, safeSize, Sort.by(Sort.Direction.DESC, "id"));
        if (!"ADMIN".equals(role)) {
            if (userStoreId == null) {
                throw new AccessDeniedException("Missing assigned store for role " + role);
            }
            return poRepo.findByStoreIdOrderByIdDesc(userStoreId, pageable);
        }
        return poRepo.findAll(pageable);
    }

    @PostMapping("/stress-test")
    public Map<String, Object> runConcurrencyStressTest(
            @RequestParam Long storeId,
            @RequestParam String sku,
            @RequestParam(defaultValue = "50") int concurrentUsers) throws InterruptedException {
        int safeUsers = Math.max(1, Math.min(MAX_STRESS_USERS, concurrentUsers));

        AtomicInteger successCount = new AtomicInteger(0);
        AtomicInteger outOfStockCount = new AtomicInteger(0);
        CountDownLatch startGun = new CountDownLatch(1);
        CountDownLatch doneSignal = new CountDownLatch(safeUsers);

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < safeUsers; i++) {
                executor.submit(() -> {
                    try {
                        startGun.await();
                        String orderRef = "STRESS-" + UUID.randomUUID().toString().substring(0, 8);
                        inventoryService.reserveStock(new ReserveRequest(orderRef, storeId, sku, 1));
                        inventoryService.confirmOrder(orderRef);
                        successCount.incrementAndGet();
                    } catch (Exception e) {
                        outOfStockCount.incrementAndGet();
                    } finally {
                        doneSignal.countDown();
                    }
                });
            }
            startGun.countDown();
            doneSignal.await();
        }

        StoreInventory finalState = inventoryRepo.findByStoreIdAndSku(storeId, sku).orElseThrow();
        return Map.of(
                "concurrentRequestsFired", safeUsers,
                "ordersSucceeded", successCount.get(),
                "cleanlyRejectedOutOfStock", outOfStockCount.get(),
                "finalAvailableStock", finalState.getAvailableStock(),
                "restockStatus", finalState.getRestockStatus()
        );
    }

    private void enforceStoreAccess(String role, Long assignedStoreId, Long requestedStoreId) {
        if ("ADMIN".equals(role)) {
            return;
        }
        if ("PICKER".equals(role) && assignedStoreId != null && assignedStoreId.equals(requestedStoreId)) {
            return;
        }
        throw new AccessDeniedException("Not authorized to access inventory for store " + requestedStoreId);
    }
}
