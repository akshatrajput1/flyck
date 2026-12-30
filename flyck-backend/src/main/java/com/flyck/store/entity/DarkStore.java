package com.flyck.store.entity;

import java.math.BigDecimal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "dark_stores")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class DarkStore {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @NotBlank
    @Column(nullable = false)
    private String name;

    @NotBlank
    @Column(nullable = false)
    private String area;

    @NotNull
    @Column(nullable = false)
    private Double latitude;

    @NotNull
    @Column(nullable = false)
    private Double longitude;

    @NotNull
    @Column(nullable = false)
    private Double serviceRadiusKm;

    @Column(columnDefinition = "TEXT")
    private String servicePolygonWkt;

    @Column(nullable = false)
    private Boolean active;

    @Builder.Default
    private Boolean open = true;

    @Column(precision = 10, scale = 2)
    @Builder.Default
    private BigDecimal surgeFee = BigDecimal.ZERO;

    private String surgeReason;

    @PrePersist
    public void onCreate() {
        if (this.active == null) {
            this.active = true;
        }
        if (this.open == null) {
            this.open = true;
        }
        if (this.surgeFee == null) {
            this.surgeFee = BigDecimal.ZERO;
        }
        if ((this.servicePolygonWkt == null || this.servicePolygonWkt.isBlank())
                && this.latitude != null && this.longitude != null && this.serviceRadiusKm != null) {
            this.servicePolygonWkt = buildPolygonWkt(this.latitude, this.longitude, this.serviceRadiusKm);
        }
    }

    public BigDecimal effectiveSurgeFee() {
        return surgeFee != null ? surgeFee : BigDecimal.ZERO;
    }

    public static String buildPolygonWkt(double centerLat, double centerLng, double radiusKm) {
        int sides = 12;
        double latDegPerKm = 1.0 / 111.32;
        double lngDegPerKm = 1.0 / (111.32 * Math.max(0.2, Math.cos(Math.toRadians(centerLat))));
        StringBuilder sb = new StringBuilder("POLYGON ((");
        double firstLng = 0;
        double firstLat = 0;
        for (int i = 0; i < sides; i++) {
            double angle = 2.0 * Math.PI * i / sides;
            double lng = centerLng + Math.cos(angle) * radiusKm * lngDegPerKm;
            double lat = centerLat + Math.sin(angle) * radiusKm * latDegPerKm;
            if (i == 0) {
                firstLng = lng;
                firstLat = lat;
            }
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(String.format(java.util.Locale.ROOT, "%.6f %.6f", lng, lat));
        }
        sb.append(String.format(java.util.Locale.ROOT, ", %.6f %.6f))", firstLng, firstLat));
        return sb.toString();
    }
}
