package com.flyck.auth.entity;

import java.math.BigDecimal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "rider_profiles")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class RiderProfile {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true)
    private Long userId;

    @Column(nullable = false)
    private String vehicleNumber;

    @Column(nullable = false)
    @Builder.Default
    private Boolean online = false;

    @Column(nullable = false)
    @Builder.Default
    private Boolean busy = false;

    @Column(nullable = false)
    @Builder.Default
    private Integer totalDeliveries = 0;

    @Column(nullable = false, precision = 10, scale = 2)
    @Builder.Default
    private BigDecimal totalBaseEarnings = BigDecimal.ZERO;

    @Column(nullable = false, precision = 10, scale = 2)
    @Builder.Default
    private BigDecimal totalTipsEarned = BigDecimal.ZERO;

    @PrePersist
    public void onCreate() {
        if (online == null) {
            online = false;
        }
        if (busy == null) {
            busy = false;
        }
        if (totalDeliveries == null) {
            totalDeliveries = 0;
        }
        if (totalBaseEarnings == null) {
            totalBaseEarnings = BigDecimal.ZERO;
        }
        if (totalTipsEarned == null) {
            totalTipsEarned = BigDecimal.ZERO;
        }
    }
}
