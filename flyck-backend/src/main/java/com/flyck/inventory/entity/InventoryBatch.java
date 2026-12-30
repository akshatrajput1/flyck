package com.flyck.inventory.entity;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(
        name = "inventory_batches",
        uniqueConstraints = @UniqueConstraint(columnNames = {"storeId", "sku", "expiryDate", "ripenessTag"})
)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class InventoryBatch {

    public static final int MIN_CLEARANCE_PCT = 5;
    public static final int MAX_CLEARANCE_PCT = 50;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long storeId;

    @Column(nullable = false)
    private String sku;

    @Column(nullable = false)
    private String batchCode;

    @Column(nullable = false)
    private LocalDate expiryDate;

    @Column(nullable = false)
    private String ripenessTag;

    @Column(nullable = false)
    private Integer availableQuantity;

    @Column(nullable = false)
    @Builder.Default
    private Integer reservedQuantity = 0;

    @Column(name = "unit_cost", precision = 10, scale = 2)
    private java.math.BigDecimal unitCost;

    @Column(name = "clearance_discount_pct")
    private Integer clearanceDiscountPct;

    private LocalDateTime createdAt;

    @PrePersist
    public void onCreate() {
        this.createdAt = LocalDateTime.now();
        if (this.reservedQuantity == null) {
            this.reservedQuantity = 0;
        }
    }

    public boolean hasClearance() {
        return clearanceDiscountPct != null
                && clearanceDiscountPct >= MIN_CLEARANCE_PCT
                && clearanceDiscountPct <= MAX_CLEARANCE_PCT;
    }

    public Integer effectiveClearancePct() {
        return hasClearance() ? clearanceDiscountPct : null;
    }

    public BigDecimal clearancePrice(BigDecimal basePrice) {
        return applyClearance(basePrice, clearanceDiscountPct);
    }

    public static BigDecimal applyClearance(BigDecimal basePrice, Integer pct) {
        if (basePrice == null) {
            return null;
        }
        if (pct == null || pct < MIN_CLEARANCE_PCT || pct > MAX_CLEARANCE_PCT) {
            return basePrice.setScale(2, RoundingMode.HALF_UP);
        }
        return basePrice.multiply(BigDecimal.valueOf(100 - pct))
                .divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
    }

    public String computeFreshnessLabel() {
        if (ripenessTag != null && (ripenessTag.toLowerCase().contains("eat") || ripenessTag.toLowerCase().contains("fresh"))) {
            return ripenessTag;
        }
        long days = ChronoUnit.DAYS.between(LocalDate.now(), expiryDate);
        if (days <= 1) {
            return "Eat today";
        }
        if (days <= 3) {
            return "Eat in 3 days";
        }
        return "Fresh (" + days + "d)";
    }
}
