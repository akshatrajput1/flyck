package com.flyck.cart;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.flyck.cart.dto.CartQuote;
import com.flyck.cart.repository.CartItemRepository;
import com.flyck.cart.service.PricingEngineService;
import com.flyck.cart.service.PricingService;
import com.flyck.catalog.repository.ProductRepository;
import com.flyck.inventory.repository.StoreInventoryRepository;
import com.google.gson.Gson;

class P1QuoteConsumptionTest {

    private static final Gson GSON = new Gson();

    @SuppressWarnings("unchecked")
    private static final class Fixture {
        final StringRedisTemplate redis = Mockito.mock(StringRedisTemplate.class);
        final ValueOperations<String, String> ops = Mockito.mock(ValueOperations.class);
        final PricingEngineService service;

        Fixture() {
            Mockito.when(redis.opsForValue()).thenReturn(ops);
            service = new PricingEngineService(
                    Mockito.mock(CartItemRepository.class),
                    Mockito.mock(ProductRepository.class),
                    Mockito.mock(StoreInventoryRepository.class),
                    Mockito.mock(PricingService.class),
                    redis);
        }
    }

    private static CartQuote quote(String quoteId, long customerId) {
        Instant now = Instant.now();
        return new CartQuote(
                quoteId, customerId, 1L, List.of(), new BigDecimal("100.00"),
                BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO,
                BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, null, null,
                BigDecimal.ZERO, new BigDecimal("100.00"),
                now.toString(), now.plus(Duration.ofMinutes(10)).toString(),
                now.plus(Duration.ofMinutes(5)).toString());
    }

    @Test
    void validateAndConsumeQuoteAtomicallyConsumesViaGetDelAndRejectsSecondUse() {
        Fixture fx = new Fixture();
        CartQuote q = quote("Q-ABC123", 5L);
        Mockito.when(fx.ops.getAndDelete("cart_quote:Q-ABC123"))
                .thenReturn(GSON.toJson(q))
                .thenReturn(null);

        CartQuote consumed = fx.service.validateAndConsumeQuote("Q-ABC123", 5L);
        assertThat(consumed.quoteId()).isEqualTo("Q-ABC123");
        assertThat(consumed.customerId()).isEqualTo(5L);

        assertThatThrownBy(() -> fx.service.validateAndConsumeQuote("Q-ABC123", 5L))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("expired or invalid");
        Mockito.verify(fx.ops, Mockito.times(2)).getAndDelete("cart_quote:Q-ABC123");
        Mockito.verify(fx.ops, Mockito.never()).set(Mockito.anyString(), Mockito.anyString(), Mockito.any(Duration.class));
    }

    @Test
    void wrongOwnerRestoresConsumedQuoteAndRejects() {
        Fixture fx = new Fixture();
        String raw = GSON.toJson(quote("Q-OWNER", 5L));
        Mockito.when(fx.ops.getAndDelete("cart_quote:Q-OWNER")).thenReturn(raw);

        assertThatThrownBy(() -> fx.service.validateAndConsumeQuote("Q-OWNER", 99L))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("does not belong");

        Mockito.verify(fx.ops).set(Mockito.eq("cart_quote:Q-OWNER"), Mockito.eq(raw), Mockito.any(Duration.class));
    }

    @Test
    void rollbackRestoresQuoteButCommitDoesNot() {
        Fixture fx = new Fixture();
        String commitRaw = GSON.toJson(quote("Q-COMMIT", 5L));
        String rollbackRaw = GSON.toJson(quote("Q-ROLLBACK", 5L));
        Mockito.when(fx.ops.getAndDelete("cart_quote:Q-ROLLBACK")).thenReturn(rollbackRaw);
        Mockito.when(fx.ops.getAndDelete("cart_quote:Q-COMMIT")).thenReturn(commitRaw);

        TransactionSynchronizationManager.initSynchronization();
        try {
            fx.service.validateAndConsumeQuote("Q-ROLLBACK", 5L);
            List<TransactionSynchronization> rollbackSyncs = TransactionSynchronizationManager.getSynchronizations();
            rollbackSyncs.forEach(s -> s.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
            Mockito.verify(fx.ops).set(Mockito.eq("cart_quote:Q-ROLLBACK"), Mockito.eq(rollbackRaw), Mockito.any(Duration.class));

            TransactionSynchronizationManager.clearSynchronization();
            TransactionSynchronizationManager.initSynchronization();
            fx.service.validateAndConsumeQuote("Q-COMMIT", 5L);
            List<TransactionSynchronization> commitSyncs = TransactionSynchronizationManager.getSynchronizations();
            commitSyncs.forEach(s -> s.afterCompletion(TransactionSynchronization.STATUS_COMMITTED));
            Mockito.verify(fx.ops, Mockito.never())
                    .set(Mockito.eq("cart_quote:Q-COMMIT"), Mockito.anyString(), Mockito.any(Duration.class));
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }
}
