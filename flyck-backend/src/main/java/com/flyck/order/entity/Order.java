package com.flyck.order.entity;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnore;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "orders")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Order {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true)
    private String orderReference;

    @Column(nullable = false)
    private Long customerId;

    @Column(nullable = false)
    private Long storeId;

    @Column(nullable = false)
    private String deliveryAddress;

    @Column(nullable = false)
    private Double deliveryLat;

    @Column(nullable = false)
    private Double deliveryLng;

    @Column(precision = 10, scale = 2)
    private BigDecimal itemTotal;

    @Column(precision = 10, scale = 2)
    private BigDecimal taxIncludedAmount;

    private String quoteId;

    @Column(precision = 10, scale = 2)
    private BigDecimal mrpSavings;

    @Column(precision = 10, scale = 2)
    private BigDecimal deliveryFee;

    @Column(precision = 10, scale = 2)
    private BigDecimal handlingFee;

    @Column(precision = 10, scale = 2)
    private BigDecimal smallCartFee;

    @Column(precision = 10, scale = 2)
    private BigDecimal surgeFee;

    @Column(precision = 10, scale = 2)
    private BigDecimal riderTip;

    @Column(precision = 10, scale = 2)
    private BigDecimal discountAmount;

    @Column(precision = 10, scale = 2)
    @Builder.Default
    private BigDecimal refundedAmount = BigDecimal.ZERO;

    private String couponCode;
    private String deliveryInstructions;
    private String cancellationReason;

    private Integer rating;
    private String reviewComment;

    @Column(nullable = false, precision = 10, scale = 2)
    private BigDecimal totalAmount;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private PaymentMethod paymentMethod;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private PaymentStatus paymentStatus;

    @Column(unique = true)
    private String paymentTransactionId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private OrderStatus status;

    private Long pickerId;
    private Long riderId;

    private String packedBagPhotoKey;
    private String packedBagPhotoUrl;
    private String deliveryPhotoKey;
    private String deliveryPhotoUrl;

    @JsonIgnore
    @Column(nullable = false)
    private String deliveryOtp;

    @JsonIgnore
    private Integer otpFailedAttempts;

    @JsonIgnore
    private LocalDateTime otpLockedUntil;

    @OneToMany(mappedBy = "order", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.EAGER)
    @Builder.Default
    private List<OrderItem> items = new ArrayList<>();

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    @PrePersist
    public void onCreate() {
        this.createdAt = LocalDateTime.now();
        this.updatedAt = LocalDateTime.now();
    }

    @PreUpdate
    public void touch() {
        this.updatedAt = LocalDateTime.now();
    }

    public void addItem(OrderItem item) {
        item.setOrder(this);
        this.items.add(item);
    }

    public enum PaymentMethod {
        ONLINE, COD
    }

    public enum PaymentStatus {
        PENDING, PAID, FAILED, REFUNDED
    }

    public enum OrderStatus {
        PAYMENT_PENDING,
        PLACED,
        PICKING,
        PACKED,
        OUT_FOR_DELIVERY,
        DELIVERED,
        CANCELLED
    }
}
