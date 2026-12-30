package com.flyck.support.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.flyck.ai.service.EmbeddingService;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;

/**
 * Policy RAG over support_kb_chunks. Uses pgvector cosine distance (<=>) with the
 * 384-dim EmbeddingService when available, and falls back to lexical keyword scoring
 * (or bundled seed policy text if the table is unreachable) so support never goes dark.
 */
@Service
@Slf4j
public class SupportPolicyService {

    private static final Set<String> STOP_WORDS = Set.of(
            "the", "and", "for", "with", "when", "what", "how", "can", "you", "your", "are",
            "this", "that", "does", "will", "was", "after", "before", "from", "have", "has",
            "about", "please", "want", "need", "there", "their", "not", "but", "its", "our",
            "where", "why", "who", "which", "into", "out", "get", "got", "any", "all", "too"
    );

    public record PolicyHit(String topic, String title, String content, double score, String retrievalMode) {
    }

    private record SeedChunk(String topic, String title, String content) {
    }

    private static final List<SeedChunk> SEED_CHUNKS = List.of(
            new SeedChunk("fees", "Delivery, handling and small-cart fees",
                    "Delivery is FREE for orders of Rs 199 or more. Orders below Rs 199 pay a Rs 25 standard delivery fee. "
                            + "A Rs 4 handling fee applies to every order. Orders below Rs 99 also pay a Rs 20 small-cart fee. "
                            + "A store-level surge fee may apply during peak demand and is always shown in the bill preview."),
            new SeedChunk("cancellation", "Order cancellation cutoffs",
                    "Customers can cancel for free while the order is PAYMENT_PENDING or PLACED (before a picker starts picking). "
                            + "Once the order moves to PICKING, PACKED or OUT_FOR_DELIVERY it can no longer be cancelled by the customer. "
                            + "Paid ONLINE cancellations are refunded to the original payment method; COD cancellations need no refund."),
            new SeedChunk("checkout", "5-minute checkout hold",
                    "When you place an order your reserved stock is held for 5 minutes while payment is pending. If payment is not "
                            + "completed in time the hold expires, stock is released and the unpaid order is cancelled automatically."),
            new SeedChunk("freshness", "Freshness and expiry guarantee",
                    "Perishable items are picked using FIFO batch expiry tracking. If an item arrives damaged, expired, missing or wrong, "
                            + "raise a claim from the delivered order with a live camera photo. Low-risk claims up to Rs 250 can be auto-refunded "
                            + "instantly; medium or high risk claims require a 3-second rotation video before human review."),
            new SeedChunk("delivery_otp", "Delivery OTP 5-strike and 24-hour lock",
                    "Share the delivery OTP with the rider only at handover. After 5 wrong OTP attempts the order is locked for 24 hours "
                            + "and the rider or an admin must regenerate the OTP before delivery can complete."),
            new SeedChunk("payments", "Razorpay payments and refund SLAs",
                    "ONLINE payments are processed by Razorpay. If a payment callback is delayed or fails, Flyck reconciles it automatically "
                            + "or flags a payment mismatch for support. Refunds are initiated immediately on approval; Razorpay normally settles "
                            + "refunds to the original payment method in 5 to 7 business days. Partial refunds on captured payments are supported."),
            new SeedChunk("invoices", "GST invoices",
                    "A GST tax invoice PDF is available once an order is DELIVERED. Download it from the Support drawer with the Download GST Invoice "
                            + "button, which calls GET /api/v1/orders/{orderRef}/invoice.pdf. Invoices are issued under DEMO GSTIN with CGST and SGST "
                            + "each at half of the applicable GST rate (50/50 split)."),
            new SeedChunk("restock", "Restock ETAs",
                    "Out-of-stock items are refilled from supplier purchase orders. Ask support for a SKU and the agent reports live dark-store stock "
                            + "plus the open purchase order ETA. Replenishment typically arrives within 24 to 48 hours."),
            new SeedChunk("claims", "Item damage or missing claims",
                    "Raise a claim on a DELIVERED order. Choose the item and issue type, capture a live photo, and Flyck forensics checks EXIF, "
                            + "perceptual hash and provenance heuristics. Claims over Rs 250 or flagged medium/high risk require a 3-second rotation video "
                            + "and appear in the admin Support Queue. Repeat or duplicate claims are flagged for review."),
            new SeedChunk("support_escalation", "Human support escalation",
                    "AI Support is available 24/7. A human ticket is created automatically when a refund is above Rs 500, there is a payment mismatch, "
                            + "the customer repeatedly claims on the same order, or the customer explicitly asks for a human. Each ticket gets a SUP-XXXXXXXX reference."),
            new SeedChunk("delivery_eta", "Delivery time estimates",
                    "Flyck delivers from neighbourhood dark stores, usually in 10 to 20 minutes. Live order status moves through PAYMENT_PENDING, PLACED, "
                            + "PICKING, PACKED, OUT_FOR_DELIVERY and DELIVERED. You can track rider location in real time from the Orders tab.")
    );

    private final JdbcTemplate jdbcTemplate;
    private final EmbeddingService embeddingService;

    private final AtomicBoolean backfillInFlight = new AtomicBoolean(false);
    private volatile boolean vectorReady = false;
    private volatile boolean backfillComplete = false;

    public SupportPolicyService(JdbcTemplate jdbcTemplate, EmbeddingService embeddingService) {
        this.jdbcTemplate = jdbcTemplate;
        this.embeddingService = embeddingService;
    }

    @PostConstruct
    public void initKb() {
        try {
            jdbcTemplate.execute("CREATE EXTENSION IF NOT EXISTS vector");
        } catch (Exception ex) {
            vectorReady = false;
            log.warn("Support policy KB pgvector unavailable ({}); lexical retrieval fallback active.", ex.getMessage());
            return;
        }
        vectorReady = true;
        int updated = 0;
        try {
            updated = backfillEmbeddings();
        } catch (Exception ex) {
            log.warn("Support KB startup embedding backfill skipped ({}); will retry lazily.", ex.getMessage());
        }
        log.info("Support policy KB initialized (pgvector cosine retrieval over support_kb_chunks, backfilled {} null embeddings).", updated);
    }

    /**
     * Idempotently embeds support_kb_chunks rows whose embedding is NULL (V10 seeds them
     * without vectors). Per-row failures are isolated so one bad row cannot poison the whole
     * KB or block startup; rows that still fail are retried lazily on the next retrieval.
     */
    public int backfillEmbeddings() {
        if (embeddingService == null || !backfillInFlight.compareAndSet(false, true)) {
            return 0;
        }
        try {
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                    "SELECT id, topic, title, content FROM support_kb_chunks WHERE embedding IS NULL");
            int updated = 0;
            int failed = 0;
            for (Map<String, Object> row : rows) {
                try {
                    long id = ((Number) row.get("id")).longValue();
                    String text = row.get("topic") + " " + row.get("title") + " " + row.get("content");
                    float[] vec = embeddingService.embed(text);
                    if (vec == null || vec.length == 0) {
                        failed++;
                        continue;
                    }
                    String literal = embeddingService.toPgVectorLiteral(vec);
                    jdbcTemplate.update(
                            "UPDATE support_kb_chunks SET embedding = CAST(? AS vector), updated_at = CURRENT_TIMESTAMP WHERE id = ?",
                            literal, id);
                    updated++;
                } catch (Exception ex) {
                    failed++;
                    log.warn("Support KB embedding backfill skipped row id={}: {}", row.get("id"), ex.getMessage());
                }
            }
            backfillComplete = failed == 0;
            if (updated > 0 || failed > 0) {
                log.info("Support KB embedding backfill updated {} row(s), {} failed.", updated, failed);
            }
            return updated;
        } finally {
            backfillInFlight.set(false);
        }
    }

    public boolean isVectorReady() {
        return vectorReady;
    }

    public List<PolicyHit> retrieve(String query, int limit) {
        int safeLimit = Math.max(1, Math.min(6, limit));
        String clean = query == null ? "" : query;
        if (vectorReady) {
            if (!backfillComplete) {
                try {
                    backfillEmbeddings();
                } catch (Exception ex) {
                    log.debug("Lazy support KB backfill failed ({}); lexical fallback remains active.", ex.getMessage());
                }
            }
            try {
                List<PolicyHit> hits = vectorSearch(clean, safeLimit);
                if (!hits.isEmpty()) {
                    return hits;
                }
            } catch (Exception ex) {
                log.warn("Support KB vector query failed ({}); falling back to lexical scoring.", ex.getMessage());
            }
        }
        return lexicalSearch(clean, safeLimit);
    }

    private List<PolicyHit> vectorSearch(String query, int limit) {
        if (embeddingService == null) {
            return List.of();
        }
        float[] queryVector = embeddingService.embed(query);
        if (queryVector == null || queryVector.length == 0) {
            return List.of();
        }
        String literal = embeddingService.toPgVectorLiteral(queryVector);
        return jdbcTemplate.query(
                """
                SELECT topic, title, content, (1.0 - (embedding <=> CAST(? AS vector))) AS score
                FROM support_kb_chunks
                WHERE embedding IS NOT NULL
                ORDER BY embedding <=> CAST(? AS vector)
                LIMIT ?
                """,
                (rs, rowNum) -> new PolicyHit(
                        rs.getString("topic"),
                        rs.getString("title"),
                        rs.getString("content"),
                        rs.getDouble("score"),
                        "VECTOR"),
                literal, literal, limit);
    }

    private List<PolicyHit> lexicalSearch(String query, int limit) {
        List<PolicyHit> candidates = new ArrayList<>();
        try {
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                    "SELECT topic, title, content FROM support_kb_chunks");
            for (Map<String, Object> row : rows) {
                candidates.add(new PolicyHit(
                        String.valueOf(row.get("topic")),
                        String.valueOf(row.get("title")),
                        String.valueOf(row.get("content")),
                        0.0,
                        "LEXICAL"));
            }
        } catch (Exception ex) {
            log.warn("Support KB table unreachable ({}); using bundled seed policy chunks.", ex.getMessage());
        }
        if (candidates.isEmpty()) {
            for (SeedChunk seed : SEED_CHUNKS) {
                candidates.add(new PolicyHit(seed.topic(), seed.title(), seed.content(), 0.0, "LEXICAL"));
            }
        }
        Set<String> tokens = tokens(query);
        List<PolicyHit> scored = new ArrayList<>();
        for (PolicyHit candidate : candidates) {
            scored.add(new PolicyHit(
                    candidate.topic(),
                    candidate.title(),
                    candidate.content(),
                    lexicalScore(tokens, candidate),
                    "LEXICAL"));
        }
        scored.sort(Comparator.comparingDouble(PolicyHit::score).reversed());
        return scored.stream().limit(limit).toList();
    }

    private Set<String> tokens(String query) {
        Set<String> out = new HashSet<>();
        if (query == null) {
            return out;
        }
        for (String raw : query.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")) {
            if (raw.length() >= 3 && !STOP_WORDS.contains(raw)) {
                out.add(raw);
            }
        }
        return out;
    }

    private double lexicalScore(Set<String> tokens, PolicyHit hit) {
        if (tokens.isEmpty()) {
            return 0.0;
        }
        String topic = hit.topic().toLowerCase(Locale.ROOT);
        String title = hit.title().toLowerCase(Locale.ROOT);
        String content = hit.content().toLowerCase(Locale.ROOT);
        double score = 0.0;
        for (String token : tokens) {
            if (topic.contains(token)) {
                score += 3.0;
            }
            if (title.contains(token)) {
                score += 3.0;
            }
            if (content.contains(token)) {
                score += 2.0;
            }
            // simple plural/singular tolerance
            if (token.length() > 4) {
                String stem = token.endsWith("s") ? token.substring(0, token.length() - 1) : token + "s";
                if (title.contains(stem) || content.contains(stem)) {
                    score += 1.0;
                }
            }
        }
        return score;
    }
}
