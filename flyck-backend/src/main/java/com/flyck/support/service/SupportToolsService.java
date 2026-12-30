package com.flyck.support.service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import com.flyck.catalog.entity.Product;
import com.flyck.catalog.repository.ProductRepository;
import com.flyck.inventory.entity.PurchaseOrder;
import com.flyck.inventory.entity.StoreInventory;
import com.flyck.inventory.repository.PurchaseOrderRepository;
import com.flyck.inventory.repository.StoreInventoryRepository;
import com.flyck.order.entity.Order;
import com.flyck.order.entity.Order.OrderStatus;
import com.flyck.order.entity.OrderItem;
import com.flyck.order.repository.OrderRepository;
import com.flyck.payment.dto.PaymentDtos.PaymentSummaryDto;
import com.flyck.payment.service.PaymentService;
import com.flyck.support.dto.SupportChatDtos.CancelConfirmCard;
import com.flyck.support.dto.SupportChatDtos.ClaimPromptCard;
import com.flyck.support.dto.SupportChatDtos.InvoiceCard;
import com.flyck.support.dto.SupportChatDtos.OrderStatusCard;
import com.flyck.support.dto.SupportChatDtos.RefundStatusCard;
import com.flyck.support.dto.SupportChatDtos.RestockEtaCard;
import com.flyck.support.dto.SupportChatDtos.TicketCard;
import com.flyck.support.dto.SupportChatDtos.TicketListCard;
import com.flyck.support.entity.SupportChatSession;
import com.flyck.support.entity.SupportTicket;
import com.flyck.support.entity.SupportTicket.IssueType;
import com.flyck.support.entity.SupportTicket.TicketStatus;
import com.flyck.support.repository.SupportChatSessionRepository;
import com.flyck.support.repository.SupportTicketRepository;

import lombok.extern.slf4j.Slf4j;

/**
 * Typed support tools. Every method takes the authenticated userId injected by the
 * controller (never an LLM-supplied parameter) and verifies ownership before returning
 * data. Non-owned or missing order refs yield neutral "not found" payloads with no leak.
 * proposeOrderCancellation never mutates state; only confirm-cancel does.
 */
@Service
@Slf4j
public class SupportToolsService {

    private static final Set<String> QUERY_STOP_WORDS = Set.of(
            "out", "stock", "restock", "when", "will", "return", "back", "available", "item", "the",
            "and", "does", "for", "my", "again", "after", "eta", "sku", "product", "buy", "get", "is",
            "are", "please", "status", "order", "refund", "invoice", "gst", "download", "damaged",
            "wrong", "missing", "expired", "claim", "cancel", "support", "talk", "human", "with"
    );

    public record ToolTraceEntry(String tool, boolean ok, String summary) {
    }

    private final OrderRepository orderRepo;
    private final SupportTicketRepository ticketRepo;
    private final SupportChatSessionRepository sessionRepo;
    private final ProductRepository productRepo;
    private final StoreInventoryRepository inventoryRepo;
    private final PurchaseOrderRepository purchaseOrderRepo;
    private final SupportEventPublisher eventPublisher;

    @Autowired(required = false)
    private PaymentService paymentService;

    public SupportToolsService(
            OrderRepository orderRepo,
            SupportTicketRepository ticketRepo,
            SupportChatSessionRepository sessionRepo,
            ProductRepository productRepo,
            StoreInventoryRepository inventoryRepo,
            PurchaseOrderRepository purchaseOrderRepo,
            SupportEventPublisher eventPublisher) {
        this.orderRepo = orderRepo;
        this.ticketRepo = ticketRepo;
        this.sessionRepo = sessionRepo;
        this.productRepo = productRepo;
        this.inventoryRepo = inventoryRepo;
        this.purchaseOrderRepo = purchaseOrderRepo;
        this.eventPublisher = eventPublisher;
    }

    public Optional<Order> resolveOwnedOrder(Long userId, String orderRef) {
        if (userId == null || orderRef == null || orderRef.isBlank()) {
            return Optional.empty();
        }
        return orderRepo.findByOrderReference(orderRef.trim())
                .filter(o -> userId.equals(o.getCustomerId()));
    }

    /**
     * Resolves the order in scope for a turn: explicit ref must be owned (never falls through
     * to another order when a foreign ref was requested), else session ref if still owned,
     * else the customer's most recent order.
     */
    public Optional<Order> resolveScopedOrder(Long userId, String requestedRef, String sessionActiveRef) {
        if (requestedRef != null && !requestedRef.isBlank()) {
            return resolveOwnedOrder(userId, requestedRef);
        }
        if (sessionActiveRef != null && !sessionActiveRef.isBlank()) {
            Optional<Order> ownedSessionOrder = resolveOwnedOrder(userId, sessionActiveRef);
            if (ownedSessionOrder.isPresent()) {
                return ownedSessionOrder;
            }
        }
        List<Order> recent = orderRepo.findByCustomerIdOrderByCreatedAtDesc(userId);
        return recent != null && !recent.isEmpty() ? Optional.of(recent.get(0)) : Optional.empty();
    }

    public Optional<OrderStatusCard> getOrderStatusAndEta(Long userId, String orderRef) {
        return resolveOwnedOrder(userId, orderRef).map(this::toOrderStatusCard);
    }

    public List<OrderStatusCard> getMyRecentOrders(Long userId, int limit) {
        int safe = Math.max(1, Math.min(5, limit));
        List<Order> orders = orderRepo.findByCustomerIdOrderByCreatedAtDesc(userId);
        if (orders == null) {
            return List.of();
        }
        return orders.stream().limit(safe).map(this::toOrderStatusCard).toList();
    }

    public OrderStatusCard toOrderStatusCard(Order order) {
        OrderStatus status = order.getStatus();
        boolean cancellable = status == OrderStatus.PAYMENT_PENDING || status == OrderStatus.PLACED;
        boolean delivered = status == OrderStatus.DELIVERED;
        return new OrderStatusCard(
                "order_status",
                order.getOrderReference(),
                status != null ? status.name() : null,
                order.getPaymentStatus() != null ? order.getPaymentStatus().name() : null,
                order.getPaymentMethod() != null ? order.getPaymentMethod().name() : null,
                order.getTotalAmount(),
                order.getRefundedAmount() != null ? order.getRefundedAmount() : BigDecimal.ZERO,
                order.getItems() != null ? order.getItems().size() : 0,
                etaText(status),
                cancellable,
                delivered,
                delivered,
                order.getCreatedAt() != null ? order.getCreatedAt().toString() : null);
    }

    private String etaText(OrderStatus status) {
        if (status == null) {
            return "Status unavailable";
        }
        return switch (status) {
            case PAYMENT_PENDING -> "Awaiting payment — stock is held for 5 minutes";
            case PLACED -> "Order placed — assigning a picker (~15–18 min)";
            case PICKING -> "Picker is picking your items (~12–15 min)";
            case PACKED -> "Packed and waiting for a rider (~8–10 min)";
            case OUT_FOR_DELIVERY -> "Rider is on the way (~5–8 min)";
            case DELIVERED -> "Delivered";
            case CANCELLED -> "Cancelled";
        };
    }

    public RestockEtaCard checkSkuStockAndRestockEta(Long userId, String query, String orderRefHint) {
        String queryText = query == null ? "" : query.trim();
        Order hintOrder = resolveOwnedOrder(userId, orderRefHint).orElse(null);
        Product product = resolveProduct(queryText, hintOrder);
        if (product == null) {
            return new RestockEtaCard(
                    "restock_eta",
                    null,
                    null,
                    false,
                    0,
                    "UNKNOWN",
                    0,
                    null,
                    "I could not match that item in the catalog. Share a SKU (like SKU-XXXX) or the product name from your order.");
        }

        StoreInventory inv = null;
        if (hintOrder != null && hintOrder.getStoreId() != null) {
            inv = inventoryRepo.findByStoreIdAndSku(hintOrder.getStoreId(), product.getSku()).orElse(null);
        }
        if (inv == null) {
            List<StoreInventory> rows = inventoryRepo.findBySkuOrderByAvailableStockDesc(product.getSku());
            if (rows != null && !rows.isEmpty()) {
                inv = rows.stream()
                        .filter(r -> r.getAvailableStock() != null && r.getAvailableStock() > 0)
                        .findFirst()
                        .orElse(rows.get(0));
            }
        }
        if (inv == null) {
            return new RestockEtaCard(
                    "restock_eta",
                    product.getSku(),
                    product.getName(),
                    false,
                    0,
                    "UNKNOWN",
                    0,
                    null,
                    "This item is not stocked in a dark store right now. Human support can check supplier availability.");
        }

        int available = inv.getAvailableStock() != null ? inv.getAvailableStock() : 0;
        boolean inStock = available > 0;
        List<PurchaseOrder> openPos = purchaseOrderRepo.findByStoreIdAndSkuAndStatusIn(
                inv.getStoreId(), product.getSku(), PurchaseOrder.OPEN_STATUSES);
        int openQty = openPos == null ? 0 : openPos.stream().mapToInt(PurchaseOrder::remainingQty).sum();
        LocalDateTime earliestEta = openPos == null ? null : openPos.stream()
                .map(PurchaseOrder::getExpectedEta)
                .filter(Objects::nonNull)
                .min(Comparator.naturalOrder())
                .orElse(null);
        String restockStatus = inv.getRestockStatus() != null ? inv.getRestockStatus().name() : "IDLE";

        String message;
        if (inStock) {
            message = product.getName() + " is in stock (" + available + " units available).";
        } else if (openQty > 0) {
            message = product.getName() + " is out of stock. " + openQty + " units are on an open purchase order"
                    + (earliestEta != null ? " with expected restock by " + earliestEta : "")
                    + ". Restock ETA is an estimate and can shift with supplier dispatch.";
        } else {
            message = product.getName() + " is out of stock with no open purchase order yet. "
                    + "Replenishment usually arrives within 24–48 hours once a purchase order is raised.";
        }
        return new RestockEtaCard(
                "restock_eta",
                product.getSku(),
                product.getName(),
                inStock,
                available,
                restockStatus,
                openQty,
                earliestEta != null ? earliestEta.toString() : null,
                message);
    }

    private Product resolveProduct(String query, Order hintOrder) {
        if ((query == null || query.isBlank()) && hintOrder != null
                && hintOrder.getItems() != null && !hintOrder.getItems().isEmpty()) {
            OrderItem first = hintOrder.getItems().get(0);
            return productRepo.findBySku(first.getSku()).orElse(null);
        }
        String trimmed = query == null ? "" : query.trim();
        if (trimmed.toUpperCase(Locale.ROOT).startsWith("SKU-")) {
            Optional<Product> bySku = productRepo.findBySku(trimmed.toUpperCase(Locale.ROOT));
            if (bySku.isPresent()) {
                return bySku.get();
            }
        }
        Set<String> tokens = queryTokens(trimmed);
        if (hintOrder != null && hintOrder.getItems() != null) {
            for (OrderItem item : hintOrder.getItems()) {
                String name = item.getProductName() == null ? "" : item.getProductName().toLowerCase(Locale.ROOT);
                boolean matches = tokens.stream().anyMatch(name::contains);
                if (matches) {
                    Optional<Product> found = productRepo.findBySku(item.getSku());
                    if (found.isPresent()) {
                        return found.get();
                    }
                }
            }
        }
        List<String> ordered = new ArrayList<>(tokens);
        ordered.sort(Comparator.comparingInt(String::length).reversed());
        for (String token : ordered) {
            List<Product> found = productRepo.findTop10ByNameContainingIgnoreCaseOrderByNameAsc(token);
            if (found != null && !found.isEmpty()) {
                return found.get(0);
            }
        }
        return null;
    }

    private Set<String> queryTokens(String text) {
        Set<String> tokens = new LinkedHashSet<>();
        if (text == null) {
            return tokens;
        }
        for (String raw : text.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")) {
            if (raw.length() >= 3 && !QUERY_STOP_WORDS.contains(raw)) {
                tokens.add(raw);
            }
        }
        return tokens;
    }

    public RefundStatusCard getRefundStatus(Long userId, String orderRef) {
        Optional<Order> owned = resolveOwnedOrder(userId, orderRef);
        if (owned.isEmpty()) {
            return new RefundStatusCard(
                    "refund_status",
                    orderRef == null ? null : orderRef.trim(),
                    null,
                    BigDecimal.ZERO,
                    "UNAVAILABLE",
                    null,
                    "Order not found in your account.");
        }
        Order order = owned.get();
        PaymentSummaryDto summary = paymentSummary(order.getOrderReference());
        String paymentStatus = summary != null && summary.paymentStatus() != null
                ? summary.paymentStatus()
                : (order.getPaymentStatus() != null ? order.getPaymentStatus().name() : null);
        BigDecimal refunded = order.getRefundedAmount() != null ? order.getRefundedAmount() : BigDecimal.ZERO;
        String refundStatus = summary != null && summary.refundStatus() != null
                ? summary.refundStatus()
                : (refunded.signum() > 0 ? "BOOKED_LOCAL" : "NONE");
        String refundId = summary != null && summary.refundId() != null && !summary.refundId().isBlank()
                ? summary.refundId()
                : null;
        String message;
        if ("PENDING".equalsIgnoreCase(refundStatus)) {
            message = "Your refund is initiated and pending settlement with Razorpay (usually 5–7 business days).";
        } else if ("PROCESSED".equalsIgnoreCase(refundStatus)) {
            message = "Your refund has been processed to the original payment method (Razorpay typically settles in 5–7 business days).";
        } else if ("FAILED".equalsIgnoreCase(refundStatus)) {
            message = "The last refund attempt failed at the gateway. Our team will retry or process it manually.";
        } else if (refunded.signum() > 0) {
            message = "A refund of Rs " + refunded + " is recorded on this order.";
        } else {
            message = "No refund has been initiated for this order yet.";
        }
        return new RefundStatusCard(
                "refund_status",
                order.getOrderReference(),
                paymentStatus,
                refunded,
                refundStatus,
                refundId,
                message);
    }

    private PaymentSummaryDto paymentSummary(String orderRef) {
        if (paymentService == null || orderRef == null) {
            return null;
        }
        try {
            List<PaymentSummaryDto> list = paymentService.getPaymentSummaries(List.of(orderRef));
            if (list != null && !list.isEmpty()) {
                return list.get(0);
            }
        } catch (RuntimeException ex) {
            log.warn("Payment summary unavailable for {}: {}", orderRef, ex.getMessage());
        }
        return null;
    }

    public String gatewayPaymentStatus(String orderRef) {
        PaymentSummaryDto summary = paymentSummary(orderRef);
        return summary != null ? summary.paymentStatus() : null;
    }

    public InvoiceCard getInvoiceDownloadLink(Long userId, String orderRef) {
        Optional<Order> owned = resolveOwnedOrder(userId, orderRef);
        if (owned.isEmpty()) {
            return new InvoiceCard(
                    "invoice",
                    orderRef == null ? null : orderRef.trim(),
                    false,
                    null,
                    "Order not found in your account.");
        }
        Order order = owned.get();
        if (order.getStatus() != OrderStatus.DELIVERED) {
            return new InvoiceCard(
                    "invoice",
                    order.getOrderReference(),
                    false,
                    null,
                    "The GST invoice unlocks once the order is DELIVERED (current status: "
                            + order.getStatus() + ").");
        }
        return new InvoiceCard(
                "invoice",
                order.getOrderReference(),
                true,
                "/api/v1/orders/" + order.getOrderReference() + "/invoice.pdf",
                "GST invoice is ready under DEMO GSTIN with CGST and SGST split 50/50.");
    }

    public TicketListCard getMyTickets(Long userId) {
        List<SupportTicket> tickets = ticketRepo.findByCustomerIdOrderByCreatedAtDesc(userId);
        if (tickets == null) {
            return new TicketListCard("ticket_list", List.of(), 0);
        }
        List<TicketCard> cards = tickets.stream().limit(8).map(this::toTicketCard).toList();
        return new TicketListCard("ticket_list", cards, cards.size());
    }

    public TicketCard toTicketCard(SupportTicket t) {
        return new TicketCard(
                "ticket",
                t.getTicketRef(),
                t.getOrderReference(),
                t.getIssueType() != null ? t.getIssueType().name() : null,
                t.getStatus() != null ? t.getStatus().name() : null,
                t.getRefundAmount(),
                t.getAiSummary(),
                t.getAiIntent(),
                t.getAiPriority(),
                t.getRiskFlag(),
                t.getResolutionNote(),
                t.getCreatedAt() != null ? t.getCreatedAt().toString() : null);
    }

    /**
     * Read-only cancellation proposal. NEVER calls OrderService.cancelOrderUnified here.
     */
    public CancelConfirmCard proposeOrderCancellation(Long userId, Long sessionId, String orderRef) {
        Optional<Order> owned = resolveOwnedOrder(userId, orderRef);
        if (owned.isEmpty()) {
            return new CancelConfirmCard(
                    "cancel_confirm",
                    orderRef == null ? null : orderRef.trim(),
                    false,
                    null,
                    BigDecimal.ZERO,
                    null,
                    null,
                    "Order not found in your account.");
        }
        Order order = owned.get();
        boolean cancellable = order.getStatus() == OrderStatus.PAYMENT_PENDING
                || order.getStatus() == OrderStatus.PLACED;
        BigDecimal refundPreview = BigDecimal.ZERO;
        if (cancellable && order.getPaymentStatus() == Order.PaymentStatus.PAID) {
            BigDecimal total = order.getTotalAmount() != null ? order.getTotalAmount() : BigDecimal.ZERO;
            BigDecimal already = order.getRefundedAmount() != null ? order.getRefundedAmount() : BigDecimal.ZERO;
            refundPreview = total.subtract(already).max(BigDecimal.ZERO);
        }
        String message;
        if (cancellable) {
            message = "Order " + order.getOrderReference() + " is still " + order.getStatus()
                    + " and can be cancelled. Tap Confirm Cancel to cancel it"
                    + (refundPreview.signum() > 0 ? " and refund Rs " + refundPreview : "") + ".";
        } else if (order.getStatus() == OrderStatus.CANCELLED) {
            message = "Order " + order.getOrderReference() + " is already cancelled.";
        } else {
            message = "Order " + order.getOrderReference() + " is now " + order.getStatus()
                    + " and can no longer be cancelled by the customer. You can raise a claim after delivery or talk to support.";
        }
        return new CancelConfirmCard(
                "cancel_confirm",
                order.getOrderReference(),
                cancellable,
                order.getStatus() != null ? order.getStatus().name() : null,
                refundPreview,
                cancellable ? "/api/v1/support/chat/" + sessionId + "/confirm-cancel" : null,
                cancellable ? "Confirm Cancel" : null,
                message);
    }

    public ClaimPromptCard startItemClaim(Long userId, Long sessionId, String orderRef, String sku, String issueType) {
        String resolvedIssue = issueType != null && !issueType.isBlank() ? issueType : IssueType.DAMAGED_ITEM.name();
        Optional<Order> owned = resolveOwnedOrder(userId, orderRef);
        if (owned.isEmpty()) {
            return new ClaimPromptCard(
                    "claim_prompt",
                    orderRef == null ? null : orderRef.trim(),
                    sku,
                    null,
                    resolvedIssue,
                    false,
                    null,
                    "/api/v1/support/tickets",
                    null,
                    "refund-claims",
                    "Order not found in your account.");
        }
        Order order = owned.get();
        if (order.getStatus() != OrderStatus.DELIVERED) {
            return new ClaimPromptCard(
                    "claim_prompt",
                    order.getOrderReference(),
                    sku,
                    null,
                    resolvedIssue,
                    false,
                    null,
                    "/api/v1/support/tickets",
                    null,
                    "refund-claims",
                    "Claims can be raised once the order is DELIVERED (current status: "
                            + order.getStatus() + ").");
        }
        OrderItem matched = null;
        if (sku != null && !sku.isBlank() && order.getItems() != null) {
            matched = order.getItems().stream()
                    .filter(i -> sku.equalsIgnoreCase(i.getSku()))
                    .findFirst()
                    .orElse(null);
        }
        if (matched == null && order.getItems() != null && !order.getItems().isEmpty()) {
            matched = order.getItems().get(0);
        }
        String resolvedSku = matched != null ? matched.getSku() : sku;
        String productName = matched != null ? matched.getProductName() : "Order delivery";
        return new ClaimPromptCard(
                "claim_prompt",
                order.getOrderReference(),
                resolvedSku,
                productName,
                resolvedIssue,
                true,
                "Upload a live photo of " + productName + " to start your claim (gallery uploads are disabled). "
                        + "Low-risk claims up to Rs 250 can be auto-refunded; higher-risk claims need a 3-second rotation video.",
                "/api/v1/support/tickets",
                "/api/v1/support/tickets/{ticketRef}/video-challenge",
                "refund-claims",
                "Live photo verification is required for claims on " + order.getOrderReference() + ".");
    }

    /**
     * Persists/links a human SupportTicket for this chat session (idempotent per session)
     * and broadcasts the new ticket to /topic/admin/support.
     */
    public SupportTicket escalateToHumanTicket(
            Long userId,
            SupportChatSession session,
            String orderRef,
            String summary,
            String intent,
            String priority,
            String riskFlag,
            String issueType,
            String toolTraceJson) {
        if (session != null && session.getEscalatedTicketId() != null) {
            Optional<SupportTicket> existing = ticketRepo.findById(session.getEscalatedTicketId());
            if (existing.isPresent()) {
                return existing.get();
            }
        }
        String ticketRef = "SUP-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
        IssueType parsedIssue = parseIssueType(issueType);
        String ticketOrderRef = (orderRef != null && !orderRef.isBlank()) ? orderRef : "GENERAL";
        String cleanSummary = truncate(summary != null && !summary.isBlank()
                ? summary
                : "Escalated from AI support chat", 500);
        String p = priority != null ? priority : "MEDIUM";
        int riskScore = switch (p) {
            case "HIGH" -> 80;
            case "MEDIUM" -> 50;
            default -> 20;
        };
        SupportTicket ticket = SupportTicket.builder()
                .ticketRef(ticketRef)
                .orderReference(ticketOrderRef)
                .customerId(userId)
                .issueType(parsedIssue)
                .description(cleanSummary)
                .refundAmount(BigDecimal.ZERO)
                .status(TicketStatus.OPEN)
                .resolutionNote("Escalated to human support from AI chat session #"
                        + (session != null ? session.getId() : "new"))
                .aiSummary(cleanSummary)
                .aiIntent(truncate(intent != null ? intent : "HUMAN", 64))
                .aiPriority(p)
                .riskFlag(truncate(riskFlag != null ? riskFlag : "HUMAN_REQUEST", 64))
                .toolTraceJson(toolTraceJson)
                .chatSessionId(session != null ? session.getId() : null)
                .riskScore(riskScore)
                .riskTier(p)
                .requiresVideoChallenge(false)
                .build();
        SupportTicket saved = ticketRepo.save(ticket);
        if (session != null) {
            session.setStatus(SupportChatSession.SessionStatus.ESCALATED);
            session.setEscalatedTicketId(saved.getId());
            sessionRepo.save(session);
        }
        if (eventPublisher != null) {
            eventPublisher.publishTicketEvent("TICKET_ESCALATED", saved);
        }
        return saved;
    }

    private IssueType parseIssueType(String raw) {
        if (raw == null || raw.isBlank()) {
            return IssueType.LATE_DELIVERY;
        }
        try {
            return IssueType.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return IssueType.LATE_DELIVERY;
        }
    }

    private String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }
}
