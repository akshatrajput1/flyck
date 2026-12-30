package com.flyck.support.service;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

/**
 * Deterministic, non-LLM intent planner. Runs before any model call so typed tools are
 * chosen in Java (never by the LLM), which keeps IDs and ownership server-controlled.
 */
@Component
public class SupportIntentPlanner {

    public enum Intent {
        ORDER_STATUS,
        RESTOCK,
        INVOICE,
        CLAIM,
        CANCEL,
        REFUND_STATUS,
        TICKETS,
        HUMAN,
        POLICY,
        GENERAL
    }

    public record Plan(
            Intent intent,
            String orderRef,
            BigDecimal refundAmount,
            boolean explicitHuman,
            int frustrationScore,
            String issueType,
            String skuQuery) {
    }

    private static final Pattern ORDER_REF_PATTERN = Pattern.compile("\\bORD-[A-Za-z0-9]{4,}\\b");
    private static final Pattern SKU_PATTERN = Pattern.compile("\\bSKU-[A-Za-z0-9-]+\\b");
    private static final Pattern REFUND_AMOUNT_PATTERN =
            Pattern.compile("(?:₹|rs\\.?|inr)\\s*(\\d+(?:\\.\\d{1,2})?)", Pattern.CASE_INSENSITIVE);

    private static final String[] HUMAN_PHRASES = {
            "human", "real person", "talk to support", "speak to support", "talk to an agent",
            "speak to an agent", "customer care", "representative", "escalate", "manager", "connect me to"
    };

    private static final String[] FRUSTRATION_PHRASES = {
            "angry", "frustrat", "ridiculous", "unacceptable", "worst", "terrible", "pathetic",
            "fed up", "still not", "again and again", "third time", "second time", "no one",
            "nobody", "useless", "scam", "chargeback", "consumer court", "never received",
            "so annoyed", "sick of"
    };

    private static final String[] CLAIM_PHRASES = {
            "damaged", "broken", "spilled", "leaked", "missing", "wrong item", "wrong product",
            "expired", "rotten", "stale", "claim", "smash", "crushed", "not delivered item", "short delivered"
    };

    private static final String[] CANCEL_PHRASES = {
            "cancel my order", "cancel order", "cancel the order", "cancel it", "want to cancel",
            "please cancel", "cancellation"
    };

    private static final String[] REFUND_STATUS_PHRASES = {
            "refund status", "where is my refund", "refund not received", "refund pending",
            "refund not credited", "track my refund", "refund update", "status of my refund"
    };

    private static final String[] INVOICE_PHRASES = {
            "invoice", "gst", "tax bill", "tax invoice", "receipt", "bill download", "download bill"
    };

    private static final String[] RESTOCK_PHRASES = {
            "out of stock", "restock", "back in stock", "when will", "return to stock", "available again",
            "when is it back", "when it will be back", "stock eta", "unavailable"
    };

    private static final String[] TICKET_PHRASES = {
            "my tickets", "my ticket", "support ticket", "ticket status", "tickets"
    };

    private static final String[] ORDER_STATUS_PHRASES = {
            "where is my order", "order status", "track", "eta", "late", "not delivered",
            "where is my", "my order", "delivery status", "when will my order", "order update"
    };

    private static final String[] POLICY_PHRASES = {
            "policy", "fee", "fees", "charge", "charges", "otp", "freshness", "guarantee",
            "delivery time", "how do refunds work", "small cart", "handling", "expiry guarantee",
            "surge", "free delivery"
    };

    public Plan plan(String rawMessage) {
        String message = rawMessage == null ? "" : rawMessage;
        String lower = message.toLowerCase(Locale.ROOT);

        String orderRef = null;
        Matcher om = ORDER_REF_PATTERN.matcher(message);
        if (om.find()) {
            orderRef = om.group().toUpperCase(Locale.ROOT);
        }

        String skuQuery = null;
        Matcher sm = SKU_PATTERN.matcher(message);
        if (sm.find()) {
            skuQuery = sm.group().toUpperCase(Locale.ROOT);
        }

        BigDecimal refundAmount = null;
        Matcher rm = REFUND_AMOUNT_PATTERN.matcher(message);
        if (rm.find()) {
            try {
                refundAmount = new BigDecimal(rm.group(1));
            } catch (NumberFormatException ignored) {
                refundAmount = null;
            }
        }

        boolean explicitHuman = containsAny(lower, HUMAN_PHRASES);
        int frustration = 0;
        for (String phrase : FRUSTRATION_PHRASES) {
            if (lower.contains(phrase)) {
                frustration++;
            }
        }
        frustration = Math.min(3, frustration);

        Intent intent;
        if (explicitHuman) {
            intent = Intent.HUMAN;
        } else if (containsAny(lower, CANCEL_PHRASES)) {
            intent = Intent.CANCEL;
        } else if (containsAny(lower, CLAIM_PHRASES)) {
            intent = Intent.CLAIM;
        } else if (containsAny(lower, REFUND_STATUS_PHRASES)) {
            intent = Intent.REFUND_STATUS;
        } else if (containsAny(lower, INVOICE_PHRASES)) {
            intent = Intent.INVOICE;
        } else if (containsAny(lower, RESTOCK_PHRASES)) {
            intent = Intent.RESTOCK;
        } else if (containsAny(lower, TICKET_PHRASES)) {
            intent = Intent.TICKETS;
        } else if (containsAny(lower, ORDER_STATUS_PHRASES)) {
            intent = Intent.ORDER_STATUS;
        } else if (containsAny(lower, POLICY_PHRASES)) {
            intent = Intent.POLICY;
        } else {
            intent = Intent.GENERAL;
        }

        String issueType = null;
        if (intent == Intent.CLAIM) {
            issueType = detectIssueType(lower);
        }

        return new Plan(intent, orderRef, refundAmount, explicitHuman, frustration, issueType, skuQuery);
    }

    private String detectIssueType(String lower) {
        if (lower.contains("expired") || lower.contains("rotten") || lower.contains("stale")
                || lower.contains("spoiled") || lower.contains("expiry")) {
            return "EXPIRED_ITEM";
        }
        if (lower.contains("missing")) {
            return "MISSING_ITEM";
        }
        if (lower.contains("wrong")) {
            return "WRONG_ITEM";
        }
        if (lower.contains("late")) {
            return "LATE_DELIVERY";
        }
        return "DAMAGED_ITEM";
    }

    private boolean containsAny(String lower, String[] phrases) {
        for (String phrase : phrases) {
            if (lower.contains(phrase)) {
                return true;
            }
        }
        return false;
    }
}
