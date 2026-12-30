package com.flyck.inventory.controller;

import java.util.List;
import java.util.Map;

import org.springframework.data.domain.Page;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.flyck.inventory.dto.ReplenishmentDtos.ClearanceMarkdownRequest;
import com.flyck.inventory.dto.ReplenishmentDtos.CreateManualPoRequest;
import com.flyck.inventory.dto.ReplenishmentDtos.ExpiringBatchDto;
import com.flyck.inventory.dto.ReplenishmentDtos.MarkInTransitRequest;
import com.flyck.inventory.dto.ReplenishmentDtos.PurchaseOrderDto;
import com.flyck.inventory.dto.ReplenishmentDtos.ReceiveGrnRequest;
import com.flyck.inventory.dto.ReplenishmentDtos.ReplenishmentKpiDto;
import com.flyck.inventory.dto.ReplenishmentDtos.RestockSubscriptionRequest;
import com.flyck.inventory.entity.PurchaseOrder.PoStatus;
import com.flyck.inventory.entity.Supplier;
import com.flyck.inventory.service.ReplenishmentService;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

@RestController
@RequiredArgsConstructor
public class ReplenishmentController {

    private final ReplenishmentService replenishmentService;

    // ------------------------------------------------------------------
    // Admin RBAC Replenishment & PO Endpoints (/api/v1/admin/**)
    // ------------------------------------------------------------------

    @GetMapping("/api/v1/admin/replenishment/kpis")
    public ReplenishmentKpiDto getKpis(@RequestParam(required = false) Long storeId) {
        return replenishmentService.getKpis(storeId);
    }

    @GetMapping("/api/v1/admin/suppliers")
    public List<Supplier> listSuppliers() {
        return replenishmentService.listSuppliers();
    }

    @GetMapping("/api/v1/admin/replenishment/expiring-soon")
    public List<ExpiringBatchDto> listExpiringSoon(@RequestParam(required = false) Long storeId) {
        return replenishmentService.listExpiringSoonBatches(storeId);
    }

    @PostMapping("/api/v1/admin/replenishment/batches/{batchId}/clearance")
    public ExpiringBatchDto applyClearanceMarkdown(
            @PathVariable Long batchId,
            @Valid @RequestBody ClearanceMarkdownRequest req) {
        return replenishmentService.applyClearanceMarkdown(batchId, req.discountPct());
    }

    @GetMapping("/api/v1/admin/purchase-orders")
    public Page<PurchaseOrderDto> listPurchaseOrders(
            @RequestParam(required = false) Long storeId,
            @RequestParam(required = false) PoStatus status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size) {
        return replenishmentService.listPurchaseOrders(storeId, status, page, size);
    }

    @PostMapping("/api/v1/admin/purchase-orders")
    public ResponseEntity<PurchaseOrderDto> createManualPo(@Valid @RequestBody CreateManualPoRequest req) {
        return ResponseEntity.status(201).body(replenishmentService.createManualPo(req));
    }

    @PostMapping("/api/v1/admin/purchase-orders/{poNumber}/approve")
    public PurchaseOrderDto approvePo(@PathVariable String poNumber) {
        return replenishmentService.approvePo(poNumber);
    }

    @PostMapping("/api/v1/admin/purchase-orders/{poNumber}/in-transit")
    public PurchaseOrderDto markInTransit(
            @PathVariable String poNumber,
            @Valid @RequestBody(required = false) MarkInTransitRequest req) {
        return replenishmentService.markInTransit(poNumber, req);
    }

    @PostMapping("/api/v1/admin/purchase-orders/{poNumber}/cancel")
    public PurchaseOrderDto cancelPo(@PathVariable String poNumber) {
        return replenishmentService.cancelPo(poNumber);
    }

    @PostMapping("/api/v1/admin/purchase-orders/{poNumber}/grn")
    public PurchaseOrderDto receiveGrn(
            @PathVariable String poNumber,
            @Valid @RequestBody ReceiveGrnRequest req) {
        return replenishmentService.receiveGrn(poNumber, req);
    }

    // ------------------------------------------------------------------
    // Customer Back-in-Stock "Notify me" Endpoints (/api/v1/restock-subscriptions)
    // ------------------------------------------------------------------

    @PostMapping("/api/v1/restock-subscriptions")
    public ResponseEntity<Map<String, Object>> subscribe(
            @RequestAttribute("userId") Long userId,
            @RequestAttribute(value = "email", required = false) String email,
            @Valid @RequestBody RestockSubscriptionRequest req) {
        var sub = replenishmentService.subscribeRestock(userId, email, req.storeId(), req.sku());
        return ResponseEntity.status(201).body(Map.of(
                "subscribed", true,
                "id", sub.getId(),
                "storeId", sub.getStoreId(),
                "sku", sub.getSku()
        ));
    }

    @DeleteMapping("/api/v1/restock-subscriptions")
    public Map<String, Object> unsubscribe(
            @RequestAttribute("userId") Long userId,
            @RequestParam Long storeId,
            @RequestParam String sku) {
        replenishmentService.unsubscribeRestock(userId, storeId, sku);
        return Map.of("subscribed", false, "storeId", storeId, "sku", sku);
    }
}
