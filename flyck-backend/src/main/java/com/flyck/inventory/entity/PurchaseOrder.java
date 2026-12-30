package com.flyck.inventory.entity;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Set;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "purchase_orders")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PurchaseOrder {

    public static final Set<PoStatus> OPEN_STATUSES = Set.of(
            PoStatus.AUTO_CREATED,
            PoStatus.APPROVED,
            PoStatus.IN_TRANSIT,
            PoStatus.PARTIALLY_RECEIVED
    );

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true)
    private String poNumber;

    @Column(nullable = false)
    private Long storeId;

    @Column(name = "supplier_id")
    private Long supplierId;

    @Column(nullable = false)
    private String sku;

    @Column(nullable = false)
    private Integer orderedQuantity;

    @Column(name = "received_qty", nullable = false)
    @Builder.Default
    private Integer receivedQty = 0;

    @Column(name = "unit_cost", precision = 10, scale = 2)
    private BigDecimal unitCost;

    @Column(name = "expected_eta")
    private LocalDateTime expectedEta;

    @Enumerated(EnumType.STRING)
    @Column(name = "trigger_reason", nullable = false)
    @Builder.Default
    private TriggerReason triggerReason = TriggerReason.MANUAL;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private PoStatus status;

    private LocalDateTime createdAt;

    @Column(name = "approved_at")
    private LocalDateTime approvedAt;

    @Column(name = "received_at")
    private LocalDateTime receivedAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @PrePersist
    public void onCreate() {
        LocalDateTime now = LocalDateTime.now();
        if (this.createdAt == null) {
            this.createdAt = now;
        }
        this.updatedAt = now;
        if (this.receivedQty == null) {
            this.receivedQty = 0;
        }
        if (this.triggerReason == null) {
            this.triggerReason = TriggerReason.MANUAL;
        }
    }

    @PreUpdate
    public void onUpdate() {
        this.updatedAt = LocalDateTime.now();
    }

    public int remainingQty() {
        int ordered = orderedQuantity != null ? orderedQuantity : 0;
        int received = receivedQty != null ? receivedQty : 0;
        return Math.max(0, ordered - received);
    }

    public boolean isOpen() {
        return status != null && OPEN_STATUSES.contains(status);
    }

    public enum PoStatus {
        AUTO_CREATED,
        APPROVED,
        IN_TRANSIT,
        PARTIALLY_RECEIVED,
        RECEIVED,
        CANCELLED
    }

    public enum TriggerReason {
        SALE,
        DAMAGE_WRITEOFF,
        EXPIRY_QUARANTINE,
        MANUAL
    }
}
