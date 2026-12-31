package com.flyck.auth;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;

import com.flyck.auth.security.AuthRateLimiter;
import com.flyck.auth.security.AuthRateLimiter.Decision;
import com.flyck.common.exception.GlobalExceptionHandler;
import com.flyck.common.exception.RateLimitExceededException;

class AuthRateLimiterTest {

    @Test
    @SuppressWarnings("unchecked")
    void redisLuaDenialRaises429WithRetryAfterHeader() {
        StringRedisTemplate redis = Mockito.mock(StringRedisTemplate.class);
        Mockito.when(redis.execute(
                Mockito.any(RedisScript.class),
                Mockito.anyList(),
                Mockito.any(),
                Mockito.any()))
                .thenReturn(List.of(0, 45, 21));
        AuthRateLimiter limiter = new AuthRateLimiter(redis);

        RateLimitExceededException ex = assertThrows(RateLimitExceededException.class,
                () -> limiter.enforce("forgot-password", "ip:email", 20, 60, "Too many attempts"));

        assertThat(ex.getRetryAfterSeconds()).isEqualTo(45);
        assertThat(ex.getMessage()).isEqualTo("Too many attempts");

        ResponseEntity<java.util.Map<String, Object>> response =
                new GlobalExceptionHandler().handleRateLimit(ex);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("45");
        assertThat(response.getBody())
                .containsEntry("error", "Too many attempts")
                .containsEntry("retryAfterSeconds", 45);
    }

    @Test
    @SuppressWarnings("unchecked")
    void redisLuaOtpFiveStrikeLockReturns24HourDenialAndParsesDecision() {
        StringRedisTemplate redis = Mockito.mock(StringRedisTemplate.class);
        Mockito.when(redis.execute(
                Mockito.any(RedisScript.class),
                Mockito.anyList(),
                Mockito.any(),
                Mockito.any()))
                .thenReturn(
                        List.of(1, 86400, 1),
                        List.of(1, 86400, 2),
                        List.of(1, 86400, 3),
                        List.of(1, 86400, 4),
                        List.of(0, 86400, 5));
        AuthRateLimiter limiter = new AuthRateLimiter(redis);

        for (int strike = 1; strike <= 4; strike++) {
            Decision decision = limiter.recordDeliveryOtpFailure("ORD-OTP");
            assertThat(decision.allowed()).isTrue();
            assertThat(decision.observedCount()).isEqualTo(strike);
        }
        Decision locked = limiter.recordDeliveryOtpFailure("ORD-OTP");
        assertThat(locked.allowed()).isFalse();
        assertThat(locked.observedCount()).isEqualTo(5);
        assertThat(locked.retryAfterSeconds()).isEqualTo(86400);

        ArgumentCaptor<List<String>> keysCap = ArgumentCaptor.forClass(List.class);
        Mockito.verify(redis, Mockito.times(5)).execute(
                Mockito.any(RedisScript.class), keysCap.capture(), Mockito.any(), Mockito.any());
        assertThat(keysCap.getValue())
                .containsExactly("rl:otp:strikes:ORD-OTP", "rl:otp:lock:ORD-OTP");
    }

    @Test
    void memoryOtpLockAfterFiveStrikesLasts24HoursUntilCleared() {
        AuthRateLimiter limiter = new AuthRateLimiter();

        for (int strike = 1; strike <= 4; strike++) {
            Decision decision = limiter.recordDeliveryOtpFailure("ORD-MEM");
            assertThat(decision.allowed()).isTrue();
            assertThat(decision.observedCount()).isEqualTo(strike);
        }
        Decision fifth = limiter.recordDeliveryOtpFailure("ORD-MEM");
        assertThat(fifth.allowed()).isFalse();
        assertThat(fifth.observedCount()).isEqualTo(5);
        assertThat(fifth.retryAfterSeconds()).isEqualTo(AuthRateLimiter.OTP_LOCK_SECONDS);

        Decision lockedState = limiter.deliveryOtpState("ORD-MEM");
        assertThat(lockedState.allowed()).isFalse();
        assertThat(lockedState.observedCount()).isEqualTo(5);
        assertThat(lockedState.retryAfterSeconds()).isBetween(1, AuthRateLimiter.OTP_LOCK_SECONDS);

        Decision anotherTry = limiter.recordDeliveryOtpFailure("ORD-MEM");
        assertThat(anotherTry.allowed()).isFalse();
        assertThat(anotherTry.retryAfterSeconds()).isBetween(1, AuthRateLimiter.OTP_LOCK_SECONDS);

        limiter.clearDeliveryOtp("ORD-MEM");
        assertThat(limiter.deliveryOtpState("ORD-MEM").allowed()).isTrue();
    }

    @Test
    void fixedWindowFallsBackToSameLimitWhenRedisFails() {
        StringRedisTemplate redis = Mockito.mock(StringRedisTemplate.class);
        Mockito.when(redis.execute(
                Mockito.any(RedisScript.class),
                Mockito.anyList(),
                Mockito.any(),
                Mockito.any()))
                .thenThrow(new RuntimeException("redis down"));
        AuthRateLimiter limiter = new AuthRateLimiter(redis);

        for (int i = 0; i < 20; i++) {
            assertThat(limiter.allow("login:1.2.3.4:a@flyck.dev")).isTrue();
        }
        assertThat(limiter.allow("login:1.2.3.4:a@flyck.dev")).isFalse();
    }

    @Test
    @SuppressWarnings("unchecked")
    void memoryFixedEvictsExpiredBucketsBeforeFailingClosedAtCap() {
        AuthRateLimiter limiter = new AuthRateLimiter();
        for (int i = 0; i < 10_000; i++) {
            assertThat(limiter.tryAcquire("evict", "k" + i, 5, 0).allowed()).isTrue();
        }
        Map<String, Object> windows = (Map<String, Object>) ReflectionTestUtils.getField(limiter, "windows");
        assertThat(windows).hasSize(10_000);

        Decision overflow = limiter.tryAcquire("evict", "overflow", 5, 60);

        assertThat(overflow.allowed()).isTrue();
        assertThat(windows.size()).isLessThan(10_000);
        assertThat(windows).containsKey("rl:evict:overflow");
    }

    @Test
    @SuppressWarnings("unchecked")
    void memoryFixedFailsClosedWhenAllBucketsAreStillActiveAtCap() {
        AuthRateLimiter limiter = new AuthRateLimiter();
        for (int i = 0; i < 10_000; i++) {
            assertThat(limiter.tryAcquire("active", "k" + i, 5, 60).allowed()).isTrue();
        }
        Map<String, Object> windows = (Map<String, Object>) ReflectionTestUtils.getField(limiter, "windows");
        assertThat(windows).hasSize(10_000);

        Decision overflow = limiter.tryAcquire("active", "overflow", 5, 60);

        assertThat(overflow.allowed()).isFalse();
        assertThat(windows).hasSize(10_000);
        assertThat(windows).doesNotContainKey("rl:active:overflow");
        assertThat(limiter.tryAcquire("active", "k0", 5, 60).allowed()).isTrue();
    }

    @Test
    @SuppressWarnings("unchecked")
    void otpMemoryEvictsExpiredEntriesBeforeFailingClosedAtCap() {
        AuthRateLimiter limiter = new AuthRateLimiter();
        for (int i = 0; i < 10_000; i++) {
            assertThat(limiter.recordDeliveryOtpFailure("OTP-" + i).allowed()).isTrue();
        }
        Map<String, Object> otpMemory = (Map<String, Object>) ReflectionTestUtils.getField(limiter, "otpMemory");
        assertThat(otpMemory).hasSize(10_000);
        for (Object entry : otpMemory.values()) {
            ReflectionTestUtils.setField(entry, "expiresAtMs", 1L);
            ReflectionTestUtils.setField(entry, "lockUntilMs", 0L);
        }

        Decision next = limiter.recordDeliveryOtpFailure("OTP-NEW");

        assertThat(next.allowed()).isTrue();
        assertThat(next.observedCount()).isEqualTo(1);
        assertThat(otpMemory).containsOnlyKeys("OTP-NEW");
    }

    @Test
    @SuppressWarnings("unchecked")
    void otpMemoryReadAndFailureCleanExpiredStrikes() {
        AuthRateLimiter limiter = new AuthRateLimiter();
        limiter.recordDeliveryOtpFailure("ORD-EXP-READ");
        limiter.recordDeliveryOtpFailure("ORD-EXP-READ");
        limiter.recordDeliveryOtpFailure("ORD-EXP-FAIL");
        Map<String, Object> otpMemory = (Map<String, Object>) ReflectionTestUtils.getField(limiter, "otpMemory");
        ReflectionTestUtils.setField(otpMemory.get("ORD-EXP-READ"), "expiresAtMs", 1L);
        ReflectionTestUtils.setField(otpMemory.get("ORD-EXP-READ"), "lockUntilMs", 0L);
        ReflectionTestUtils.setField(otpMemory.get("ORD-EXP-FAIL"), "expiresAtMs", 1L);

        Decision state = limiter.deliveryOtpState("ORD-EXP-READ");
        Decision afterExpiry = limiter.recordDeliveryOtpFailure("ORD-EXP-FAIL");

        assertThat(state.allowed()).isTrue();
        assertThat(state.observedCount()).isZero();
        assertThat(otpMemory).doesNotContainKey("ORD-EXP-READ");
        assertThat(afterExpiry.allowed()).isTrue();
        assertThat(afterExpiry.observedCount()).isEqualTo(1);
    }
}
