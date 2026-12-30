package com.flyck.support.entity;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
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
@Table(name = "support_tickets")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SupportTicket {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true)
    private String ticketRef;

    @Column(nullable = false)
    private String orderReference;

    @Column(nullable = false)
    private Long customerId;

    private String sku;
    private String productName;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private IssueType issueType;

    @Column(length = 500)
    private String description;

    @Column(nullable = false, precision = 10, scale = 2)
    @Builder.Default
    private BigDecimal refundAmount = BigDecimal.ZERO;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private TicketStatus status;

    private String resolutionNote;

    // 4-way visual evidence URLs
    private String catalogPhotoUrl;
    private String packedBagPhotoUrl;
    private String deliveryPhotoUrl;
    private String claimPhotoKey;
    private String claimPhotoUrl;
    private String rotationVideoKey;
    private String rotationVideoUrl;

    // Anti-fraud forensic telemetry
    private String exifDeviceModel;
    private String exifCapturedAt;
    private Boolean exifVerified;

    private String imagePhash;
    private Boolean phashDuplicateFlag;
    private Integer phashMinDistance;

    private Double aiProvenanceScore;
    private Boolean aiTamperFlag;

    @Column(length = 500)
    private String multimodalVerdict;

    private Integer riskScore;
    private String riskTier; // LOW | MEDIUM | HIGH
    private Boolean requiresVideoChallenge;

    // AI support agent triage + linked chat transcript (V10)
    @Column(length = 500)
    private String aiSummary;

    @Column(length = 64)
    private String aiIntent;

    @Column(length = 16)
    private String aiPriority; // LOW | MEDIUM | HIGH

    @Column(length = 64)
    private String riskFlag;

    @Column(columnDefinition = "TEXT")
    private String toolTraceJson;

    private Long chatSessionId;

    private LocalDateTime createdAt;

    @PrePersist
    public void onCreate() {
        this.createdAt = LocalDateTime.now();
    }

    public enum IssueType {
        MISSING_ITEM,
        DAMAGED_ITEM,
        EXPIRED_ITEM,
        WRONG_ITEM,
        LATE_DELIVERY
    }

    public enum TicketStatus {
        OPEN,
        VIDEO_CHALLENGE_REQUIRED,
        AUTO_REFUNDED,
        RESOLVED,
        REJECTED
    }
}
