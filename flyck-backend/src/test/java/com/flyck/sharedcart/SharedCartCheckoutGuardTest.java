package com.flyck.sharedcart;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.mock.env.MockEnvironment;

import com.flyck.auth.repository.UserRepository;
import com.flyck.cart.service.PricingEngineService;
import com.flyck.catalog.repository.ProductRepository;
import com.flyck.inventory.repository.StoreInventoryRepository;
import com.flyck.order.service.OrderService;
import com.flyck.sharedcart.service.SharedCartService;

class SharedCartCheckoutGuardTest {

    @Test
    void guardBlocksSyntheticSplitCheckoutInProdAndProductionProfiles() {
        MockEnvironment prod = new MockEnvironment();
        prod.setActiveProfiles("prod");
        assertThatThrownBy(() -> SharedCartCheckoutGuard.rejectSyntheticPaidCheckoutInProd(prod))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("synthetic SPLIT")
                .hasMessageContaining("production");

        MockEnvironment production = new MockEnvironment();
        production.setActiveProfiles("production");
        assertThatThrownBy(() -> SharedCartCheckoutGuard.rejectSyntheticPaidCheckoutInProd(production))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void guardAllowsLocalDevDemoProfiles() {
        MockEnvironment dev = new MockEnvironment();
        dev.setActiveProfiles("dev");

        assertThatCode(() -> SharedCartCheckoutGuard.rejectSyntheticPaidCheckoutInProd(dev))
                .doesNotThrowAnyException();
        assertThatCode(() -> SharedCartCheckoutGuard.rejectSyntheticPaidCheckoutInProd(null))
                .doesNotThrowAnyException();
    }

    @Test
    @SuppressWarnings("unchecked")
    void confirmVerifiedMemberShareRejectsWhenAnotherFinalizerHoldsRedisCommitLock() {
        StringRedisTemplate redis = Mockito.mock(StringRedisTemplate.class);
        ValueOperations<String, String> ops = Mockito.mock(ValueOperations.class);
        Mockito.when(redis.opsForValue()).thenReturn(ops);
        Mockito.when(ops.setIfAbsent(
                        Mockito.anyString(), Mockito.anyString(), Mockito.any(Duration.class)))
                .thenReturn(false);
        Mockito.when(redis.hasKey(Mockito.anyString())).thenReturn(true);

        SharedCartService service = new SharedCartService(
                redis,
                Mockito.mock(UserRepository.class),
                Mockito.mock(ProductRepository.class),
                Mockito.mock(StoreInventoryRepository.class),
                Mockito.mock(PricingEngineService.class),
                Mockito.mock(OrderService.class),
                Mockito.mock(SimpMessagingTemplate.class));

        assertThatThrownBy(() -> service.confirmVerifiedMemberShare(
                "SC-LOCKED", 2L, "Shared address", 26.8, 80.9))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("already being committed");

        Mockito.verify(ops).setIfAbsent(
                Mockito.eq("shared_cart:commit_lock:SC-LOCKED"),
                Mockito.anyString(),
                Mockito.eq(Duration.ofSeconds(20)));
    }

    @Test
    @SuppressWarnings("unchecked")
    void confirmVerifiedMemberShareFailsClosedWhenRedisLockErrors() {
        StringRedisTemplate redis = Mockito.mock(StringRedisTemplate.class);
        ValueOperations<String, String> ops = Mockito.mock(ValueOperations.class);
        Mockito.when(redis.opsForValue()).thenReturn(ops);
        Mockito.when(ops.setIfAbsent(
                        Mockito.anyString(), Mockito.anyString(), Mockito.any(Duration.class)))
                .thenThrow(new org.springframework.data.redis.RedisConnectionFailureException("redis down"));

        SharedCartService service = new SharedCartService(
                redis,
                Mockito.mock(UserRepository.class),
                Mockito.mock(ProductRepository.class),
                Mockito.mock(StoreInventoryRepository.class),
                Mockito.mock(PricingEngineService.class),
                Mockito.mock(OrderService.class),
                Mockito.mock(SimpMessagingTemplate.class));

        assertThatThrownBy(() -> service.confirmVerifiedMemberShare(
                "SC-REDIS-DOWN", 2L, "Shared address", 26.8, 80.9))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("cannot be serialized");
    }
}
