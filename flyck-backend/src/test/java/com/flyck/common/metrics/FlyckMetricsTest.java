package com.flyck.common.metrics;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.jdbc.core.JdbcTemplate;

import com.flyck.common.metrics.FlyckMetrics.OpsMetricsSnapshot;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

class FlyckMetricsTest {

    @Test
    void registersCustomGaugesCountersAndTimersAndBuildsSnapshot() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        JdbcTemplate jdbc = Mockito.mock(JdbcTemplate.class);
        Mockito.when(jdbc.queryForObject(Mockito.anyString(), Mockito.eq(Number.class)))
                .thenAnswer(inv -> {
                    String sql = inv.getArgument(0);
                    if (sql.contains("inventory_reservations")) {
                        return 3L;
                    }
                    if (sql.contains("inventory_batches")) {
                        return 2L;
                    }
                    if (sql.contains("FROM products")) {
                        return 5L;
                    }
                    if (sql.contains("purchase_orders") && sql.contains("COUNT(*)")) {
                        return 4L;
                    }
                    if (sql.contains("purchase_orders") && sql.contains("SUM(")) {
                        return new BigDecimal("1234.50");
                    }
                    return 0L;
                });

        FlyckMetrics metrics = new FlyckMetrics(registry, jdbc);

        assertThat(registry.find("flyck.checkout.reservations.held").gauge()).isNotNull();
        assertThat(registry.find("flyck.inventory.quarantined.expired.batches").gauge()).isNotNull();
        assertThat(registry.find("flyck.inventory.out.of.stock.skus").gauge()).isNotNull();
        assertThat(registry.find("flyck.replenishment.open.pos").gauge()).isNotNull();
        assertThat(registry.find("flyck.replenishment.open.po.value.inr").gauge()).isNotNull();
        assertThat(registry.find("flyck.payment.webhook.failures").counter()).isNotNull();
        assertThat(registry.find("flyck.payment.refund.failures").counter()).isNotNull();
        assertThat(registry.find("flyck.ai.support.escalations").counter()).isNotNull();
        assertThat(registry.find("flyck.ai.support.chat.latency").timer()).isNotNull();
        assertThat(registry.find("flyck.ai.dish.to.cart.latency").timer()).isNotNull();

        // Gauges query the database lazily through the registered callback.
        assertThat(registry.find("flyck.checkout.reservations.held").gauge().value()).isEqualTo(3.0);

        FlyckMetrics.paymentWebhookFailure();
        FlyckMetrics.refundFailure();
        FlyckMetrics.aiSupportEscalation();
        long start = FlyckMetrics.startTimerNanos();
        FlyckMetrics.recordAiChatLatencyNanos(start);
        FlyckMetrics.recordDishToCartLatencyNanos(start);

        OpsMetricsSnapshot snap = metrics.snapshot();
        assertThat(snap.heldReservations()).isEqualTo(3L);
        assertThat(snap.quarantinedExpiredBatches()).isEqualTo(2L);
        assertThat(snap.outOfStockSkus()).isEqualTo(5L);
        assertThat(snap.openPurchaseOrders()).isEqualTo(4L);
        assertThat(snap.openPurchaseOrderValueInr()).isEqualByComparingTo("1234.50");
        assertThat(snap.paymentWebhookFailures()).isEqualTo(1L);
        assertThat(snap.refundFailures()).isEqualTo(1L);
        assertThat(snap.aiSupportEscalations()).isEqualTo(1L);
        assertThat(snap.aiChatCount()).isEqualTo(1L);
        assertThat(snap.dishToCartCount()).isEqualTo(1L);
        assertThat(snap.aiChatAvgLatencyMs()).isGreaterThanOrEqualTo(0.0);
        assertThat(snap.capturedAt()).isNotNull();

        assertThat(registry.find("flyck.payment.webhook.failures").counter().count()).isEqualTo(1.0);
        assertThat(registry.find("flyck.payment.refund.failures").counter().count()).isEqualTo(1.0);
        assertThat(registry.find("flyck.ai.support.escalations").counter().count()).isEqualTo(1.0);
    }

    @Test
    void gaugeCallbacksFailSafeToZeroWhenDatabaseUnavailable() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        JdbcTemplate jdbc = Mockito.mock(JdbcTemplate.class);
        Mockito.when(jdbc.queryForObject(Mockito.anyString(), Mockito.eq(Number.class)))
                .thenThrow(new RuntimeException("db down"));

        FlyckMetrics metrics = new FlyckMetrics(registry, jdbc);
        OpsMetricsSnapshot snap = metrics.snapshot();

        assertThat(snap.heldReservations()).isZero();
        assertThat(snap.quarantinedExpiredBatches()).isZero();
        assertThat(snap.outOfStockSkus()).isZero();
        assertThat(snap.openPurchaseOrders()).isZero();
        assertThat(snap.openPurchaseOrderValueInr()).isEqualByComparingTo(BigDecimal.ZERO);
    }
}
