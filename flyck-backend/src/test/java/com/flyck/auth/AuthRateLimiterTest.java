package com.flyck.auth;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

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
}
