package com.flyck.admin.controller;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.flyck.auth.repository.RiderProfileRepository;
import com.flyck.inventory.dto.ReplenishmentDtos.ReceiveGrnRequest;
import com.flyck.inventory.entity.PurchaseOrder;
import com.flyck.inventory.entity.StoreInventory;
import com.flyck.inventory.repository.PurchaseOrderRepository;
import com.flyck.inventory.repository.StoreInventoryRepository;
import com.flyck.inventory.service.InventoryService;
import com.flyck.inventory.service.ReplenishmentService;
import com.flyck.order.entity.Order.OrderStatus;
import com.flyck.order.entity.Order.PaymentStatus;
import com.flyck.order.repository.OrderRepository;
import com.flyck.order.service.OrderService;
import com.flyck.store.repository.DarkStoreRepository;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/v1/admin")
@RequiredArgsConstructor
public class AdminController {

    private final OrderRepository orderRepo;
    private final DarkStoreRepository storeRepo;
    private final RiderProfileRepository riderRepo;
    private final StoreInventoryRepository inventoryRepo;
    private final PurchaseOrderRepository poRepo;
    private final InventoryService inventoryService;
    private final ReplenishmentService replenishmentService;
    private final OrderService orderService;

    @GetMapping("/dashboard")
    public Map<String, Object> getDashboardMetrics() {
        long activeOrders = orderRepo.countByStatusIn(List.of(
                OrderStatus.PLACED,
                OrderStatus.PICKING,
                OrderStatus.PACKED,
                OrderStatus.OUT_FOR_DELIVERY
        ));

        return Map.of(
                "totalOrders", orderRepo.count(),
                "deliveredOrders", orderRepo.countByStatus(OrderStatus.DELIVERED),
                "activeOrders", activeOrders,
                "totalRevenueInr", orderRepo.sumTotalAmountByPaymentStatus(PaymentStatus.PAID),
                "activeDarkStores", storeRepo.findByActiveTrue().size(),
                "availableRiders", riderRepo.findByOnlineTrueAndBusyFalse().size(),
                "lowStockSkus", inventoryRepo.countLowStockItems(),
                "openPurchaseOrders", poRepo.countByStatusIn(PurchaseOrder.OPEN_STATUSES)
        );
    }

    @PostMapping("/purchase-orders/{poNumber}/receive")
    @Transactional
    public PurchaseOrder receivePurchaseOrder(@PathVariable String poNumber) {
        PurchaseOrder po = poRepo.findByPoNumber(poNumber)
                .orElseThrow(() -> new IllegalArgumentException("Purchase Order not found: " + poNumber));
        int remaining = po.remainingQty();
        if (remaining <= 0) {
            throw new IllegalStateException("Purchase Order " + poNumber + " is already fully received");
        }
        replenishmentService.receiveGrn(poNumber, new ReceiveGrnRequest(
                remaining,
                LocalDate.now().plusDays(14),
                po.getUnitCost(),
                null,
                null
        ));
        return poRepo.findByPoNumber(poNumber).orElse(po);
    }

    @PostMapping("/orders/{orderRef}/regenerate-otp")
    public Map<String, Object> regenerateDeliveryOtp(@PathVariable String orderRef) {
        var order = orderService.regenerateDeliveryOtp(orderRef, null, true);
        return Map.of(
                "orderReference", order.getOrderReference(),
                "status", order.getStatus().name(),
                "otpRegenerated", true
        );
    }

    @PostMapping("/inventory/damaged")
    public StoreInventory logDamagedStock(
            @RequestParam Long storeId,
            @RequestParam @Size(max = 64) String sku,
            @RequestParam @Min(1) @Max(100000) int quantity,
            @RequestParam(required = false) @Size(max = 250) String remarks) {
        return inventoryService.reportDamagedStock(storeId, sku, quantity, remarks);
    }
}
