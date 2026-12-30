package com.flyck.support.service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.springframework.stereotype.Component;

import com.flyck.order.entity.Order;
import com.flyck.order.entity.Order.OrderStatus;
import com.flyck.order.entity.Order.PaymentStatus;
import com.flyck.support.entity.SupportTicket;
import com.flyck.support.service.SupportIntentPlanner.Plan;

/**
 * Deterministic risk-tiered escalation. High-risk conversations are auto-escalated to a
 * human SupportTicket; medium-risk ones propose escalation in the UI.
 */
@Component
public class SupportRiskEvaluator {

    public static final BigDecimal HIGH_VALUE_REFUND = new BigDecimal("500.00");
    public static final BigDecimal MEDIUM_REFUND_LIMIT = new BigDecimal("250.00");
    public static final long STALE_PAYMENT_PENDING_MINUTES = 5;

    public static final String FLAG_NONE = "NONE";
    public static final String FLAG_HUMAN_REQUEST = "HUMAN_REQUEST";
    public static final String FLAG_PAYMENT_MISMATCH = "PAYMENT_MISMATCH";
    public static final String FLAG_REPEAT_CLAIMS = "REPEAT_CLAIMS";
    public static final String FLAG_HIGH_VALUE_REFUND = "HIGH_VALUE_REFUND";
    public static final String FLAG_FRUSTRATION = "FRUSTRATION";

    public record RiskInput(
            Plan plan,
            Order order,
            List<SupportTicket> customerTickets,
            BigDecimal refundAmount,
            String gatewayPaymentStatus,
            LocalDateTime now) {
    }

    public record RiskAssessment(
            String priority,
            String riskFlag,
            List<String> reasons,
            boolean autoEscalate) {
    }

    public RiskAssessment evaluate(RiskInput input) {
        Plan plan = input.plan();
        Order order = input.order();
        List<SupportTicket> tickets = input.customerTickets() != null ? input.customerTickets() : List.of();
        LocalDateTime now = input.now() != null ? input.now() : LocalDateTime.now();

        List<String> highReasons = new ArrayList<>();
        List<String> mediumReasons = new ArrayList<>();
        String flag = FLAG_NONE;

        boolean human = plan != null && plan.explicitHuman();
        if (human) {
            highReasons.add("Customer explicitly asked for a human agent");
            if (FLAG_NONE.equals(flag)) {
                flag = FLAG_HUMAN_REQUEST;
            }
        }

        String mismatch = detectPaymentMismatch(order, input.gatewayPaymentStatus(), now);
        if (mismatch != null) {
            highReasons.add("Payment mismatch: " + mismatch);
            if (FLAG_NONE.equals(flag)) {
                flag = FLAG_PAYMENT_MISMATCH;
            }
        }

        boolean repeatClaims = detectRepeatClaims(plan, order, tickets);
        if (repeatClaims) {
            highReasons.add("Repeat claim activity detected on this account or order");
            if (FLAG_NONE.equals(flag)) {
                flag = FLAG_REPEAT_CLAIMS;
            }
        }

        BigDecimal effectiveRefund = resolveRefundAmount(input, plan, order);
        if (effectiveRefund != null) {
            if (effectiveRefund.compareTo(HIGH_VALUE_REFUND) > 0) {
                highReasons.add("Refund amount Rs " + effectiveRefund + " exceeds Rs 500 human-approval threshold");
                if (FLAG_NONE.equals(flag)) {
                    flag = FLAG_HIGH_VALUE_REFUND;
                }
            } else if (effectiveRefund.compareTo(MEDIUM_REFUND_LIMIT) > 0) {
                mediumReasons.add("Refund amount Rs " + effectiveRefund + " exceeds Rs 250 instant auto-refund limit");
            }
        }

        int frustration = plan != null ? plan.frustrationScore() : 0;
        if (frustration >= 2) {
            highReasons.add("Repeated frustration detected in the conversation");
            if (FLAG_NONE.equals(flag)) {
                flag = FLAG_FRUSTRATION;
            }
        } else if (frustration == 1) {
            mediumReasons.add("Customer expressed frustration");
        }

        if (!highReasons.isEmpty()) {
            List<String> all = new ArrayList<>(highReasons);
            all.addAll(mediumReasons);
            return new RiskAssessment("HIGH", flag, all, true);
        }
        if (!mediumReasons.isEmpty()) {
            return new RiskAssessment("MEDIUM", FLAG_NONE.equals(flag) ? FLAG_FRUSTRATION : flag, mediumReasons, false);
        }
        return new RiskAssessment("LOW", FLAG_NONE, List.of(), false);
    }

    private BigDecimal resolveRefundAmount(RiskInput input, Plan plan, Order order) {
        if (input.refundAmount() != null) {
            return input.refundAmount();
        }
        if (plan != null && plan.refundAmount() != null) {
            return plan.refundAmount();
        }
        if (plan != null && plan.intent() == SupportIntentPlanner.Intent.CLAIM && order != null) {
            return order.getTotalAmount();
        }
        return null;
    }

    private boolean detectRepeatClaims(Plan plan, Order order, List<SupportTicket> tickets) {
        if (tickets.isEmpty()) {
            return false;
        }
        if (plan != null && plan.intent() == SupportIntentPlanner.Intent.CLAIM && order != null) {
            boolean sameOrderClaim = tickets.stream()
                    .anyMatch(t -> order.getOrderReference() != null
                            && order.getOrderReference().equals(t.getOrderReference()));
            if (sameOrderClaim) {
                return true;
            }
        }
        return tickets.size() >= 3;
    }

    /**
     * Surfaces payment mismatches that need human reconciliation:
     * - PAYMENT_PENDING longer than the 5-minute checkout hold
     * - gateway reports FAILED/CAPTURED while the order is still PAYMENT_PENDING
     * - order payment status FAILED
     * - CANCELLED + PAID with no refund recorded (manual refund needed)
     */
    public String detectPaymentMismatch(Order order, String gatewayPaymentStatus, LocalDateTime now) {
        if (order == null) {
            return null;
        }
        LocalDateTime ref = now != null ? now : LocalDateTime.now();
        if (order.getStatus() == OrderStatus.PAYMENT_PENDING) {
            if (order.getCreatedAt() != null
                    && order.getCreatedAt().plusMinutes(STALE_PAYMENT_PENDING_MINUTES).isBefore(ref)) {
                return "order stuck in PAYMENT_PENDING past the 5-minute checkout hold";
            }
            String gw = gatewayPaymentStatus == null ? "" : gatewayPaymentStatus.toUpperCase(Locale.ROOT);
            if ("FAILED".equals(gw) || "CAPTURED".equals(gw) || "PAID".equals(gw)) {
                return "gateway reports " + gw + " while the order is still PAYMENT_PENDING";
            }
        }
        if (order.getPaymentStatus() == PaymentStatus.FAILED) {
            return "payment failed before capture";
        }
        if (order.getStatus() == OrderStatus.CANCELLED
                && order.getPaymentStatus() == PaymentStatus.PAID
                && (order.getRefundedAmount() == null || order.getRefundedAmount().signum() == 0)) {
            return "cancelled order was paid online and needs a manual refund";
        }
        return null;
    }
}
