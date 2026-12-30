package com.flyck.address.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "customer_addresses")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CustomerAddress {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long userId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    @Builder.Default
    private AddressLabel label = AddressLabel.HOME;

    @NotBlank
    @Column(nullable = false)
    private String flatOrHouse;

    @NotBlank
    @Column(nullable = false)
    private String streetArea;

    private String landmark;

    @NotNull
    @Column(nullable = false)
    private Double latitude;

    @NotNull
    @Column(nullable = false)
    private Double longitude;

    @Builder.Default
    private Boolean isDefault = false;

    public String formattedAddress() {
        String base = flatOrHouse + ", " + streetArea;
        return (landmark != null && !landmark.isBlank()) ? base + " (Near " + landmark + ")" : base;
    }

    public enum AddressLabel {
        HOME, WORK, OTHER
    }
}
