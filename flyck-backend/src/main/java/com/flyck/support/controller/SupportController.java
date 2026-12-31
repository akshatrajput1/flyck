package com.flyck.support.controller;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.flyck.catalog.entity.Product;
import com.flyck.catalog.repository.ProductRepository;
import com.flyck.common.tx.AfterCommit;
import com.flyck.order.entity.Order;
import com.flyck.order.entity.Order.OrderStatus;
import com.flyck.order.entity.Order.PaymentMethod;
import com.flyck.order.entity.Order.PaymentStatus;
import com.flyck.order.entity.OrderItem;
import com.flyck.order.entity.OrderItem.PickItemStatus;
import com.flyck.order.repository.OrderRepository;
import com.flyck.order.service.OrderService;
import com.flyck.payment.entity.PaymentRefund;
import com.flyck.payment.service.PaymentService;
import com.flyck.storage.MediaStorageService;
import com.flyck.support.dto.SupportChatDtos.AdminTicketView;
import com.flyck.support.dto.SupportChatDtos.TranscriptMessage;
import com.flyck.support.entity.SupportChatMessage;
import com.flyck.support.entity.SupportTicket;
import com.flyck.support.entity.SupportTicket.IssueType;
import com.flyck.support.entity.SupportTicket.TicketStatus;
import com.flyck.support.repository.SupportChatMessageRepository;
import com.flyck.support.repository.SupportTicketRepository;
import com.flyck.support.service.ImageForensicsService;
import com.flyck.support.service.ImageForensicsService.ForensicAuditReport;
import com.flyck.support.service.SupportEventPublisher;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
@Slf4j
public class SupportController {

    private static final BigDecimal INSTANT_REFUND_LIMIT = new BigDecimal("250.00");

    private final SupportTicketRepository ticketRepo;
    private final OrderRepository orderRepo;
    private final ProductRepository productRepo;
    private final MediaStorageService mediaStorageService;
    private final ImageForensicsService forensicsService;
    private final TransactionTemplate transactionTemplate;

    @Autowired(required = false)
    private PaymentService paymentService;

    @Autowired(required = false)
    private OrderService orderService;

    @Autowired(required = false)
    private SupportEventPublisher supportEventPublisher;

    @Autowired(required = false)
    private SupportChatMessageRepository chatMessageRepo;

    @Autowired(required = false)
    private Environment environment;

    public record CreateTicketRequest(
            @NotBlank @Size(max = 64) String orderReference,
            @Size(max = 64) String sku,
            @NotNull IssueType issueType,
            @Size(max = 500) String description,
            @Size(max = 256) String claimPhotoKey
            ) {}

    public record VideoChallengeRequest(@NotBlank @Size(max = 256) String rotationVideoKey) {}

    public record ResolveTicketRequest(
            boolean approveRefund,
            @DecimalMin("0.00") BigDecimal refundAmount,
            @Size(max = 500) String resolutionNote
            ) {}

    @PostMapping("/support/tickets")
    @PreAuthorize("hasRole('CUSTOMER')")
    public SupportTicket createTicket(
            @RequestAttribute("userId") Long customerId,
            @Valid @RequestBody CreateTicketRequest req) {
        // Pre-validate ownership, status, and scoped photo key WITHOUT holding a DB row lock during external forensics
        Order preCheck = orderRepo.findByOrderReference(req.orderReference())
                .orElseThrow(() -> new IllegalArgumentException("Order not found"));
        if (!preCheck.getCustomerId().equals(customerId)) {
            throw new IllegalStateException("Order does not belong to you");
        }
        if (preCheck.getStatus() != OrderStatus.DELIVERED) {
            throw new IllegalStateException("Support issues can be raised once the order is delivered");
        }

        String cleanClaimKey = null;
        if (req.claimPhotoKey() != null && !req.claimPhotoKey().isBlank()) {
            cleanClaimKey = req.claimPhotoKey().trim();
            validateCustomerMediaKey(cleanClaimKey, "refund-claims/", customerId);
        }

        OrderItem preItem = null;
        if (req.sku() != null && !req.sku().isBlank()) {
            preItem = preCheck.getItems().stream()
                    .filter(i -> i.getSku().equals(req.sku()))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Item not found in order"));
        }

        String catalogPhotoUrl = preItem != null
                ? productRepo.findBySku(preItem.getSku()).map(Product::getImageUrl).orElse(null)
                : null;
        String claimPhotoUrl = cleanClaimKey != null
                ? mediaStorageService.resolveReadUrl(cleanClaimKey)
                : null;

        // Run slow EXIF/pHash/C2PA/Sightengine forensics OUTSIDE the DB pessimistic lock
        ForensicAuditReport audit = forensicsService.runParallelForensics(
                cleanClaimKey,
                claimPhotoUrl,
                catalogPhotoUrl,
                preCheck.getPackedBagPhotoUrl(),
                preCheck.getDeliveryPhotoUrl(),
                req.issueType(),
                preItem != null ? preItem.getProductName() : "Order Delivery"
        );

        final String finalClaimKey = cleanClaimKey;
        AtomicReference<Long> stagedRefundId = new AtomicReference<>();
        SupportTicket created = transactionTemplate.execute(status -> {
            Order order = orderRepo.lockByOrderReference(req.orderReference())
                    .orElseThrow(() -> new IllegalArgumentException("Order not found"));
            if (!order.getCustomerId().equals(customerId)) {
                throw new IllegalStateException("Order does not belong to you");
            }
            if (order.getStatus() != OrderStatus.DELIVERED) {
                throw new IllegalStateException("Support issues can be raised once the order is delivered");
            }

            OrderItem matchedItem = null;
            if (req.sku() != null && !req.sku().isBlank()) {
                if (ticketRepo.existsByOrderReferenceAndSku(req.orderReference(), req.sku())) {
                    throw new IllegalStateException("A support ticket already exists for this item");
                }
                matchedItem = order.getItems().stream()
                        .filter(i -> i.getSku().equals(req.sku()))
                        .findFirst()
                        .orElseThrow(() -> new IllegalArgumentException("Item not found in order"));
            } else {
                boolean hasOrderTicket = ticketRepo.findByCustomerIdOrderByCreatedAtDesc(customerId).stream()
                        .anyMatch(t -> t.getOrderReference().equals(req.orderReference()) && t.getSku() == null);
                if (hasOrderTicket) {
                    throw new IllegalStateException("An order-level support ticket already exists for this order");
                }
            }

            if (matchedItem != null && matchedItem.getPickStatus() == PickItemStatus.UNAVAILABLE_REFUNDED) {
                throw new IllegalStateException("This item was already refunded during picking");
            }
            BigDecimal remaining = order.getTotalAmount()
                    .subtract(ticketRepo.sumRefunds(order.getOrderReference()))
                    .max(BigDecimal.ZERO);
            BigDecimal claimAmount = (matchedItem != null ? matchedItem.getLineTotal() : new BigDecimal("25.00"))
                    .min(remaining);

            boolean eligibleForInstantRefund = matchedItem != null
                    && claimAmount.signum() > 0
                    && claimAmount.compareTo(INSTANT_REFUND_LIMIT) <= 0
                    && "LOW".equals(audit.riskTier())
                    && !audit.requiresVideoChallenge()
                    && (req.issueType() == IssueType.MISSING_ITEM
                    || req.issueType() == IssueType.DAMAGED_ITEM
                    || req.issueType() == IssueType.EXPIRED_ITEM);

            TicketStatus initialStatus = eligibleForInstantRefund
                    ? TicketStatus.AUTO_REFUNDED
                    : (audit.requiresVideoChallenge() ? TicketStatus.VIDEO_CHALLENGE_REQUIRED : TicketStatus.OPEN);

            String resolutionNote = eligibleForInstantRefund
                    ? "10-second Trust Auto-Refund approved (Risk " + audit.riskScore() + "/100)"
                    : (audit.requiresVideoChallenge()
                    ? "Please record a 3-second rotation video of the item to complete verification"
                    : "Queued for dark-store 4-way visual audit");

            String ticketRef = "SUP-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
            String claimSubject = matchedItem != null ? matchedItem.getProductName() : "Order delivery";
            String aiPriority = audit.requiresVideoChallenge() || "HIGH".equals(audit.riskTier())
                    ? "HIGH" : ("MEDIUM".equals(audit.riskTier()) ? "MEDIUM" : "LOW");
            String aiRiskFlag = audit.requiresVideoChallenge()
                    ? "VIDEO_CHALLENGE_REQUIRED"
                    : ("HIGH".equals(audit.riskTier()) ? "HIGH_RISK_CLAIM" : "PHOTO_CLAIM");
            String aiSummary = truncate(
                    "Photo claim (" + req.issueType() + ") on " + claimSubject
                            + " for order " + order.getOrderReference()
                            + ". Forensics risk " + audit.riskScore() + "/100 (" + audit.riskTier() + "): "
                            + resolutionNote,
                    500);
            SupportTicket ticket = SupportTicket.builder()
                    .ticketRef(ticketRef)
                    .orderReference(order.getOrderReference())
                    .customerId(customerId)
                    .sku(matchedItem != null ? matchedItem.getSku() : null)
                    .productName(matchedItem != null ? matchedItem.getProductName() : "Order Delivery")
                    .issueType(req.issueType())
                    .description(req.description())
                    .refundAmount(eligibleForInstantRefund ? claimAmount : BigDecimal.ZERO)
                    .status(initialStatus)
                    .resolutionNote(resolutionNote)
                    .catalogPhotoUrl(catalogPhotoUrl)
                    .packedBagPhotoUrl(order.getPackedBagPhotoUrl())
                    .deliveryPhotoUrl(order.getDeliveryPhotoUrl())
                    .claimPhotoKey(finalClaimKey)
                    .claimPhotoUrl(claimPhotoUrl)
                    .exifDeviceModel(audit.exif().deviceModel())
                    .exifCapturedAt(audit.exif().capturedAt())
                    .exifVerified(audit.exif().verified())
                    .imagePhash(audit.phash().hexHash())
                    .phashDuplicateFlag(audit.phash().duplicateFlag())
                    .phashMinDistance(audit.phash().minDistance())
                    .aiProvenanceScore(audit.provenance().aiScore())
                    .aiTamperFlag(audit.provenance().tamperFlag())
                    .multimodalVerdict(audit.multimodal().verdict())
                    .riskScore(audit.riskScore())
                    .riskTier(audit.riskTier())
                    .requiresVideoChallenge(audit.requiresVideoChallenge())
                    .aiSummary(aiSummary)
                    .aiIntent(req.issueType().name())
                    .aiPriority(aiPriority)
                    .riskFlag(aiRiskFlag)
                    .build();

            if (eligibleForInstantRefund) {
                StagedRefund staged = stageSupportRefund(
                        order,
                        claimAmount,
                        "support-instant:" + ticketRef + ":" + (matchedItem != null ? matchedItem.getSku() : "ORDER"),
                        "Support auto-refund for ticket " + ticketRef);
                stagedRefundId.set(staged.refundId());
                // Real gateway refunds update order.refundedAmount when the cumulative processed
                // webhook lands; non-gateway dev/COD bookkeeping was applied in stageSupportRefund.
                orderRepo.save(order);
            }

            return ticketRepo.save(ticket);
        });
        // transactionTemplate.execute has already committed; the Razorpay call runs outside the DB transaction.
        dispatchStagedRefundQuietly(stagedRefundId.get());
        publishTicketEvent("TICKET_CREATED", created);
        return created;
    }

    @PostMapping("/support/tickets/{ticketRef}/video-challenge")
    @PreAuthorize("hasRole('CUSTOMER')")
    @Transactional
    public SupportTicket submitVideoChallenge(
            @PathVariable String ticketRef,
            @RequestAttribute("userId") Long customerId,
            @Valid @RequestBody VideoChallengeRequest req) {
        SupportTicket ticket = ticketRepo.lockByTicketRef(ticketRef)
                .orElseThrow(() -> new IllegalArgumentException("Ticket not found"));
        if (!ticket.getCustomerId().equals(customerId)) {
            throw new IllegalStateException("Ticket does not belong to you");
        }
        if (ticket.getStatus() != TicketStatus.VIDEO_CHALLENGE_REQUIRED) {
            throw new IllegalStateException("Video challenge is not requested for this ticket");
        }
        String cleanVideoKey = req.rotationVideoKey().trim();
        validateCustomerMediaKey(cleanVideoKey, "refund-videos/", customerId);

        ticket.setRotationVideoKey(cleanVideoKey);
        ticket.setRotationVideoUrl(mediaStorageService.resolveReadUrl(cleanVideoKey));
        ticket.setRequiresVideoChallenge(false);
        ticket.setStatus(TicketStatus.OPEN);
        ticket.setResolutionNote("3-second rotation video submitted; queued for Support audit");
        return ticketRepo.save(ticket);
    }

    @GetMapping("/support/tickets")
    @PreAuthorize("hasRole('CUSTOMER')")
    public List<SupportTicket> getMyTickets(@RequestAttribute("userId") Long customerId) {
        return ticketRepo.findByCustomerIdOrderByCreatedAtDesc(customerId);
    }

    @GetMapping("/admin/support/tickets")
    @PreAuthorize("hasRole('ADMIN')")
    public List<AdminTicketView> getAllTickets() {
        return ticketRepo.findAllByOrderByCreatedAtDesc().stream()
                .map(t -> AdminTicketView.from(t, transcriptPreview(t.getChatSessionId())))
                .toList();
    }

    private List<TranscriptMessage> transcriptPreview(Long chatSessionId) {
        if (chatSessionId == null || chatMessageRepo == null) {
            return List.of();
        }
        try {
            List<SupportChatMessage> recent = chatMessageRepo.findTop8BySessionIdOrderByIdDesc(chatSessionId);
            if (recent == null || recent.isEmpty()) {
                return List.of();
            }
            List<SupportChatMessage> chronological = new ArrayList<>(recent);
            Collections.reverse(chronological);
            return chronological.stream()
                    .filter(m -> m.getRole() == SupportChatMessage.MessageRole.USER
                            || m.getRole() == SupportChatMessage.MessageRole.ASSISTANT)
                    .map(m -> new TranscriptMessage(
                            m.getRole().name(),
                            truncate(m.getContent(), 240),
                            m.getCreatedAt() != null ? m.getCreatedAt().toString() : null))
                    .toList();
        } catch (RuntimeException ex) {
            log.warn("Transcript preview unavailable for chat session {}: {}", chatSessionId, ex.getMessage());
            return List.of();
        }
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    @PostMapping("/admin/support/tickets/{ticketRef}/resolve")
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public SupportTicket resolveTicket(
            @PathVariable String ticketRef,
            @Valid @RequestBody ResolveTicketRequest req) {
        SupportTicket ticket = ticketRepo.lockByTicketRef(ticketRef)
                .orElseThrow(() -> new IllegalArgumentException("Ticket not found"));
        if (ticket.getStatus() != TicketStatus.OPEN && ticket.getStatus() != TicketStatus.VIDEO_CHALLENGE_REQUIRED) {
            throw new IllegalStateException("Ticket is already closed");
        }

        Long stagedRefundId = null;
        if (req.approveRefund()) {
            Order order = orderRepo.lockByOrderReference(ticket.getOrderReference())
                    .orElseThrow(() -> new IllegalArgumentException("Order not found"));
            BigDecimal amount = req.refundAmount() != null ? req.refundAmount() : BigDecimal.ZERO;
            BigDecimal remaining = order.getTotalAmount()
                    .subtract(ticketRepo.sumRefunds(order.getOrderReference()))
                    .max(BigDecimal.ZERO);
            if (amount.signum() < 0) {
                throw new IllegalArgumentException("Refund cannot be negative");
            }
            amount = amount.min(remaining);
            StagedRefund staged = stageSupportRefund(
                    order,
                    amount,
                    "support-resolve:" + ticket.getTicketRef() + ":" + ticket.getId(),
                    "Support refund approved for ticket " + ticket.getTicketRef());
            stagedRefundId = staged.refundId();
            orderRepo.save(order);

            ticket.setRefundAmount(amount);
            ticket.setStatus(TicketStatus.RESOLVED);
            ticket.setResolutionNote(req.resolutionNote() != null ? req.resolutionNote() : "Refund approved by operations");
        } else {
            ticket.setStatus(TicketStatus.REJECTED);
            ticket.setResolutionNote(req.resolutionNote() != null ? req.resolutionNote() : "Claim declined after audit");
        }

        SupportTicket saved = ticketRepo.save(ticket);
        if (stagedRefundId != null) {
            Long refundId = stagedRefundId;
            // Dispatch only after the DB transaction commits; gateway failures never roll back the ticket.
            AfterCommit.run(() -> dispatchStagedRefundQuietly(refundId));
        }
        AfterCommit.run(() -> publishTicketEvent("TICKET_RESOLVED", saved));
        return saved;
    }

    private void publishTicketEvent(String type, SupportTicket ticket) {
        if (supportEventPublisher != null) {
            supportEventPublisher.publishTicketEvent(type, ticket);
        }
    }

    private record StagedRefund(Long refundId) {
    }

    private boolean usesLocalRefundBookkeeping(Order order) {
        if (order.getPaymentMethod() != PaymentMethod.ONLINE) {
            return true;
        }
        if (paymentService != null && paymentService.hasRealGatewayCapture(order.getOrderReference())) {
            return false;
        }
        boolean production = environment != null
                && environment.acceptsProfiles(Profiles.of("prod", "production"));
        return !production;
    }

    /**
     * Stages a PENDING partial refund inside the caller's DB transaction for real gateway
     * captures. Non-gateway dev/COD orders keep their existing local refundedAmount bookkeeping.
     */
    private StagedRefund stageSupportRefund(Order order, BigDecimal amount, String eventKey, String reason) {
        if (amount == null || amount.signum() <= 0) {
            return new StagedRefund(null);
        }
        // CP5 single safe pipeline: OrderService.stagePartialRefundOrLocalBookkeeping handles
        // real gateway staging plus local dev/COD bookkeeping identically for every caller.
        if (orderService != null) {
            return new StagedRefund(orderService.stageSupportPartialRefund(order, amount, eventKey, reason));
        }
        if (order.getPaymentStatus() == PaymentStatus.PAID && paymentService != null) {
            PaymentRefund staged = paymentService.stagePartialRefund(
                    order,
                    paymentService.toPaise(amount),
                    eventKey,
                    reason);
            if (staged != null && staged.getId() != null) {
                return new StagedRefund(staged.getId());
            }
        }
        if (usesLocalRefundBookkeeping(order)) {
            BigDecimal prevRefund = order.getRefundedAmount() != null ? order.getRefundedAmount() : BigDecimal.ZERO;
            order.setRefundedAmount(prevRefund.add(amount));
            log.info("Support refund {} for order {} kept in local dev/COD bookkeeping (no real gateway capture)",
                    amount, order.getOrderReference());
        } else {
            log.error("Manual support refund of {} required for order {}: no real gateway capture id",
                    amount, order.getOrderReference());
        }
        return new StagedRefund(null);
    }

    private void dispatchStagedRefundQuietly(Long refundId) {
        if (refundId == null || paymentService == null) {
            return;
        }
        try {
            PaymentRefund result = paymentService.dispatchStagedRefund(refundId);
            if (result != null && result.getStatus() == PaymentRefund.RefundStatus.FAILED) {
                log.error("Support refund {} failed at gateway for order {}; ticket/order state kept",
                        refundId, result.getOrderReference());
            }
        } catch (RuntimeException ex) {
            log.error("Support refund {} dispatch failed; ticket/order state kept: {}", refundId, ex.getMessage());
        }
    }

    private void validateCustomerMediaKey(String key, String prefix, Long customerId) {
        if (key.contains("..") || key.contains("\\") || key.contains("\0")
                || !key.startsWith(prefix + customerId + "/")) {
            throw new IllegalArgumentException("Media key does not belong to your account");
        }
    }
}
