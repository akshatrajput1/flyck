package com.flyck.inventory.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

import com.flyck.inventory.entity.PurchaseOrder.PoStatus;
import com.flyck.inventory.entity.PurchaseOrder.TriggerReason;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public final class ReplenishmentDtos {

    private ReplenishmentDtos() {}

    public record PurchaseOrderDto(
            Long id,
            String poNumber,
            Long storeId,
            Long supplierId,
            String supplierName,
            String sku,
            String productName,
            Integer orderedQuantity,
            Integer receivedQty,
            Integer remainingQty,
            BigDecimal unitCost,
            BigDecimal lineValue,
            LocalDateTime expectedEta,
            TriggerReason triggerReason,
            PoStatus status,
            LocalDateTime createdAt,
            LocalDateTime approvedAt,
            LocalDateTime receivedAt,
            LocalDateTime updatedAt
            ) {}

    public record ReplenishmentKpiDto(
            long stockoutSkus,
            long openPoCount,
            long inTransitPoCount,
            BigDecimal inTransitValueInr,
            double avgFillRatePercent
            ) {}

    public record CreateManualPoRequest(
            @NotNull Long storeId,
            @NotBlank @Size(max = 64) String sku,
            Long supplierId,
            @NotNull @Min(1) @Max(100000) Integer orderedQuantity,
            @DecimalMin("0.00") BigDecimal unitCost,
            Integer etaMinutes
            ) {}

    public record MarkInTransitRequest(
            @Min(1) @Max(10080) Integer etaMinutes,
            LocalDateTime expectedEta
            ) {}

    public record ReceiveGrnRequest(
            @NotNull @Min(1) @Max(100000) Integer receivedQty,
            @NotNull LocalDate expiryDate,
            @DecimalMin("0.00") BigDecimal unitCost,
            @Size(max = 64) String batchCode,
            @Size(max = 64) String ripenessTag
            ) {}

    public record RestockSubscriptionRequest(
            @NotNull Long storeId,
            @NotBlank @Size(max = 64) String sku
            ) {}

    public record RestockEventPayload(
            String type,
            Long storeId,
            String sku,
            int availableStock,
            String poNumber,
            String restockStatus,
            LocalDateTime expectedEta
            ) {}

    public record ExpiringBatchDto(
            Long batchId,
            Long storeId,
            String sku,
            String productName,
            String batchCode,
            LocalDate expiryDate,
            long daysToExpiry,
            Integer availableQuantity,
            BigDecimal unitCost,
            BigDecimal sellingPrice,
            Integer clearanceDiscountPct,
            BigDecimal clearancePrice,
            String freshnessLabel
            ) {}

    public record ClearanceMarkdownRequest(
            @NotNull @Min(5) @Max(50) Integer discountPct
            ) {}
}
