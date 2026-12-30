package com.flyck.common.metrics;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.concurrent.TimeUnit;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

/**
 * Registers Flyck operational metrics (gauge + counter + timer) and exposes static
 * ingestion hooks so services can record events without changing their constructors.
 */
@Component
public class FlyckMetrics {

    private static final String OPEN_PO_STATUSES =
            "('AUTO_CREATED','APPROVED','IN_TRANSIT','PARTIALLY_RECEIVED')";

    private static volatile FlyckMetrics INSTANCE;

    private final JdbcTemplate jdbcTemplate;
    private final Counter paymentWebhookFailures;
    private final Counter refundFailures;
    private final Counter aiSupportEscalations;
    private final Timer aiChatLatency;
    private final Timer dishToCartLatency;

    public FlyckMetrics(MeterRegistry registry, JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;

        Gauge.builder("flyck.checkout.reservations.held", this, FlyckMetrics::queryHeldReservations)
                .description("Active checkout inventory reservations in HELD state")
                .register(registry);
        Gauge.builder("flyck.inventory.quarantined.expired.batches", this, FlyckMetrics::queryExpiredBatches)
                .description("Inventory batches expired before today (quarantined and excluded from sale)")
                .register(registry);
        Gauge.builder("flyck.inventory.out.of.stock.skus", this, FlyckMetrics::queryOutOfStockSkus)
                .description("Active catalog SKUs with zero available stock across all stores")
                .register(registry);
        Gauge.builder("flyck.replenishment.open.pos", this, FlyckMetrics::queryOpenPoCount)
                .description("Purchase orders currently in an open status")
                .register(registry);
        Gauge.builder("flyck.replenishment.open.po.value.inr", this, FlyckMetrics::queryOpenPoValue)
                .description("Remaining value in INR of open purchase orders")
                .register(registry);

        this.paymentWebhookFailures = Counter.builder("flyck.payment.webhook.failures")
                .description("Rejected or failed payment webhook deliveries")
                .register(registry);
        this.refundFailures = Counter.builder("flyck.payment.refund.failures")
                .description("Razorpay refund dispatch failures")
                .register(registry);
        this.aiSupportEscalations = Counter.builder("flyck.ai.support.escalations")
                .description("AI support conversations escalated to the human support queue")
                .register(registry);
        this.aiChatLatency = Timer.builder("flyck.ai.support.chat.latency")
                .description("Latency of AI support chat message handling")
                .register(registry);
        this.dishToCartLatency = Timer.builder("flyck.ai.dish.to.cart.latency")
                .description("Latency of AI dish-to-cart plan generation")
                .register(registry);

        INSTANCE = this;
    }

    public static void paymentWebhookFailure() {
        FlyckMetrics m = INSTANCE;
        if (m != null) {
            m.paymentWebhookFailures.increment();
        }
    }

    public static void refundFailure() {
        FlyckMetrics m = INSTANCE;
        if (m != null) {
            m.refundFailures.increment();
        }
    }

    public static void aiSupportEscalation() {
        FlyckMetrics m = INSTANCE;
        if (m != null) {
            m.aiSupportEscalations.increment();
        }
    }

    public static long startTimerNanos() {
        return System.nanoTime();
    }

    public static void recordAiChatLatencyNanos(long startNanos) {
        FlyckMetrics m = INSTANCE;
        if (m != null) {
            m.aiChatLatency.record(Math.max(0L, System.nanoTime() - startNanos), TimeUnit.NANOSECONDS);
        }
    }

    public static void recordDishToCartLatencyNanos(long startNanos) {
        FlyckMetrics m = INSTANCE;
        if (m != null) {
            m.dishToCartLatency.record(Math.max(0L, System.nanoTime() - startNanos), TimeUnit.NANOSECONDS);
        }
    }

    public OpsMetricsSnapshot snapshot() {
        return new OpsMetricsSnapshot(
                queryHeldReservations(),
                queryExpiredBatches(),
                queryOutOfStockSkus(),
                queryOpenPoCount(),
                queryOpenPoValueInr(),
                (long) paymentWebhookFailures.count(),
                (long) refundFailures.count(),
                (long) aiSupportEscalations.count(),
                aiChatLatency.count(),
                round2(aiChatLatency.count() > 0 ? aiChatLatency.mean(TimeUnit.MILLISECONDS) : 0.0),
                aiChatLatency.count() > 0 ? round2(aiChatLatency.max(TimeUnit.MILLISECONDS)) : 0.0,
                dishToCartLatency.count(),
                round2(dishToCartLatency.count() > 0 ? dishToCartLatency.mean(TimeUnit.MILLISECONDS) : 0.0),
                dishToCartLatency.count() > 0 ? round2(dishToCartLatency.max(TimeUnit.MILLISECONDS)) : 0.0,
                Instant.now());
    }

    private long queryHeldReservations() {
        return queryLong("SELECT COUNT(*) FROM inventory_reservations WHERE status = 'HELD'");
    }

    private long queryExpiredBatches() {
        return queryLong("SELECT COUNT(*) FROM inventory_batches WHERE expiry_date < CURRENT_DATE");
    }

    private long queryOutOfStockSkus() {
        return queryLong("""
                SELECT COUNT(*)
                FROM products p
                WHERE COALESCE(p.active, true) = true
                  AND NOT EXISTS (
                      SELECT 1 FROM store_inventory si
                      WHERE si.sku = p.sku AND si.available_stock > 0
                  )
                """);
    }

    private long queryOpenPoCount() {
        return queryLong("SELECT COUNT(*) FROM purchase_orders WHERE status IN " + OPEN_PO_STATUSES);
    }

    private BigDecimal queryOpenPoValueInr() {
        try {
            Number value = jdbcTemplate.queryForObject(
                    "SELECT COALESCE(SUM(GREATEST(ordered_quantity - COALESCE(received_qty, 0), 0) * COALESCE(unit_cost, 0)), 0) "
                            + "FROM purchase_orders WHERE status IN " + OPEN_PO_STATUSES,
                    Number.class);
            BigDecimal bd = value != null ? new BigDecimal(value.toString()) : BigDecimal.ZERO;
            return bd.setScale(2, RoundingMode.HALF_UP);
        } catch (Exception ex) {
            return BigDecimal.ZERO;
        }
    }

    private double queryOpenPoValue() {
        return queryOpenPoValueInr().doubleValue();
    }

    private long queryLong(String sql) {
        try {
            Number value = jdbcTemplate.queryForObject(sql, Number.class);
            return value != null ? value.longValue() : 0L;
        } catch (Exception ex) {
            return 0L;
        }
    }

    private static double round2(double value) {
        return BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP).doubleValue();
    }

    public record OpsMetricsSnapshot(
            long heldReservations,
            long quarantinedExpiredBatches,
            long outOfStockSkus,
            long openPurchaseOrders,
            BigDecimal openPurchaseOrderValueInr,
            long paymentWebhookFailures,
            long refundFailures,
            long aiSupportEscalations,
            long aiChatCount,
            double aiChatAvgLatencyMs,
            double aiChatMaxLatencyMs,
            long dishToCartCount,
            double dishToCartAvgLatencyMs,
            double dishToCartMaxLatencyMs,
            Instant capturedAt
            ) {}
}
