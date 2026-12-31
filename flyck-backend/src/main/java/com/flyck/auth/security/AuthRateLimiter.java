package com.flyck.auth.security;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import com.flyck.common.exception.RateLimitExceededException;

import lombok.extern.slf4j.Slf4j;

/**
 * Atomic fixed-window limiter. Redis Lua is the source of truth when Redis is up.
 * If Redis throws, the same limits are enforced in memory (fail-safe, not fail-open).
 * Delivery OTP locks for 24 hours after 5 wrong guesses until a rider or admin regenerates it.
 */
@Component
@Slf4j
public class AuthRateLimiter {

    public static final int OTP_MAX_ATTEMPTS = 5;
    public static final int OTP_LOCK_SECONDS = 86_400;

    private static final int MAX_ATTEMPTS = 20;
    private static final long WINDOW_SECONDS = 60;
    private static final int MAX_MEMORY_BUCKETS = 10_000;

    private static final String FIXED_WINDOW_LUA = """
            local current = redis.call('INCR', KEYS[1])
            local window = tonumber(ARGV[1])
            local limit = tonumber(ARGV[2])
            if current == 1 then
              redis.call('EXPIRE', KEYS[1], window)
            end
            local ttl = redis.call('TTL', KEYS[1])
            if ttl < 1 then
              redis.call('EXPIRE', KEYS[1], window)
              ttl = window
            end
            if current > limit then
              return {0, ttl, current}
            end
            return {1, ttl, current}
            """;

    private static final String OTP_FAIL_LUA = """
            local lockTtl = redis.call('TTL', KEYS[2])
            if lockTtl > 0 then
              local existing = redis.call('GET', KEYS[1])
              return {0, lockTtl, tonumber(existing) or 5}
            end
            local strikes = redis.call('INCR', KEYS[1])
            local lockSeconds = tonumber(ARGV[2])
            if strikes == 1 then
              redis.call('EXPIRE', KEYS[1], lockSeconds)
            end
            if strikes >= tonumber(ARGV[1]) then
              redis.call('SET', KEYS[2], '1', 'EX', lockSeconds)
              redis.call('EXPIRE', KEYS[1], lockSeconds)
              return {0, lockSeconds, strikes}
            end
            local ttl = redis.call('TTL', KEYS[1])
            if ttl < 1 then ttl = lockSeconds end
            return {1, ttl, strikes}
            """;

    private static final String OTP_STATE_LUA = """
            local lockTtl = redis.call('TTL', KEYS[2])
            local strikes = tonumber(redis.call('GET', KEYS[1]) or '0')
            if lockTtl > 0 then
              return {0, lockTtl, strikes}
            end
            return {1, 0, strikes}
            """;

    private final StringRedisTemplate redisTemplate;
    private final DefaultRedisScript<List> fixedWindowScript;
    private final DefaultRedisScript<List> otpFailScript;
    private final DefaultRedisScript<List> otpStateScript;
    private final Map<String, MemoryWindow> windows = new ConcurrentHashMap<>();
    private final Map<String, OtpMemory> otpMemory = new ConcurrentHashMap<>();

    public AuthRateLimiter() {
        this(null);
    }

    @Autowired
    public AuthRateLimiter(@Autowired(required = false) StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
        this.fixedWindowScript = script(FIXED_WINDOW_LUA);
        this.otpFailScript = script(OTP_FAIL_LUA);
        this.otpStateScript = script(OTP_STATE_LUA);
    }

    public record Decision(boolean allowed, int retryAfterSeconds, int observedCount) {
    }

    public boolean allow(String key) {
        return tryAcquire("auth", key, MAX_ATTEMPTS, (int) WINDOW_SECONDS).allowed();
    }

    public Decision tryAcquire(String bucket, String key, int limit, int windowSeconds) {
        if (key == null || key.isBlank()) {
            return new Decision(true, windowSeconds, 0);
        }
        String redisKey = redisKey(bucket, key);
        Decision fromRedis = evalFixed(redisKey, limit, windowSeconds);
        if (fromRedis != null) {
            return fromRedis;
        }
        return memoryFixed(redisKey, limit, windowSeconds);
    }

    public void enforce(String bucket, String key, int limit, int windowSeconds, String message) {
        Decision decision = tryAcquire(bucket, key, limit, windowSeconds);
        if (!decision.allowed()) {
            throw new RateLimitExceededException(message, decision.retryAfterSeconds());
        }
    }

    /** Named bucket reserved for Checkpoint 6 support chat. Not wired to a route yet. */
    public void enforceSupportChat(String userId) {
        enforce("ai-support-chat", "user:" + userId, 30, 60,
                "Too many support messages. Please wait and try again.");
    }

    public Decision deliveryOtpState(String orderReference) {
        String strikes = otpStrikesKey(orderReference);
        String lock = otpLockKey(orderReference);
        Decision fromRedis = evalOtp(otpStateScript, strikes, lock, OTP_MAX_ATTEMPTS, OTP_LOCK_SECONDS);
        if (fromRedis != null) {
            return fromRedis;
        }
        return memoryOtpState(orderReference);
    }

    public Decision recordDeliveryOtpFailure(String orderReference) {
        String strikes = otpStrikesKey(orderReference);
        String lock = otpLockKey(orderReference);
        Decision fromRedis = evalOtp(otpFailScript, strikes, lock, OTP_MAX_ATTEMPTS, OTP_LOCK_SECONDS);
        if (fromRedis != null) {
            return fromRedis;
        }
        return memoryOtpFailure(orderReference);
    }

    public void clearDeliveryOtp(String orderReference) {
        if (redisTemplate != null) {
            try {
                redisTemplate.delete(List.of(otpStrikesKey(orderReference), otpLockKey(orderReference)));
            } catch (Exception ex) {
                log.warn("Redis OTP lock clear failed, clearing memory copy: {}", ex.getMessage());
            }
        }
        otpMemory.remove(orderReference);
    }

    public void reset(String key) {
        if (key == null) {
            return;
        }
        String redisKey = redisKey("auth", key);
        if (redisTemplate != null) {
            try {
                redisTemplate.delete(redisKey);
            } catch (Exception ignored) {
                // memory clear below
            }
        }
        windows.remove(redisKey);
    }

    private Decision evalFixed(String redisKey, int limit, int windowSeconds) {
        if (redisTemplate == null) {
            return null;
        }
        try {
            List<?> raw = redisTemplate.execute(
                    fixedWindowScript,
                    List.of(redisKey),
                    String.valueOf(windowSeconds),
                    String.valueOf(limit));
            return parse(raw, windowSeconds);
        } catch (Exception ex) {
            log.warn("Redis rate limiter unavailable for {} — enforcing the same limit in memory: {}", redisKey, ex.getMessage());
            return null;
        }
    }

    private Decision evalOtp(DefaultRedisScript<List> script, String strikesKey, String lockKey, int max, int lockSeconds) {
        if (redisTemplate == null) {
            return null;
        }
        try {
            List<?> raw = redisTemplate.execute(
                    script,
                    List.of(strikesKey, lockKey),
                    String.valueOf(max),
                    String.valueOf(lockSeconds));
            return parse(raw, lockSeconds);
        } catch (Exception ex) {
            log.warn("Redis OTP limiter unavailable — enforcing the 5-strike lock in memory: {}", ex.getMessage());
            return null;
        }
    }

    private Decision memoryFixed(String redisKey, int limit, int windowSeconds) {
        long now = System.currentTimeMillis();
        long windowMs = windowSeconds * 1000L;
        if (windows.size() >= MAX_MEMORY_BUCKETS && !windows.containsKey(redisKey)) {
            evictExpiredWindows(now);
            if (windows.size() >= MAX_MEMORY_BUCKETS) {
                // Bounded fallback memory: fail closed instead of growing past the cap.
                return new Decision(false, Math.max(1, windowSeconds), limit + 1);
            }
        }
        MemoryWindow window = windows.computeIfAbsent(redisKey, k -> new MemoryWindow());
        synchronized (window) {
            if (window.windowStartMs == 0 || window.windowMs <= 0 || now - window.windowStartMs >= window.windowMs) {
                window.windowStartMs = now;
                window.windowMs = windowMs;
                window.count = 0;
            } else if (windowMs > window.windowMs) {
                window.windowMs = windowMs;
            }
            window.count++;
            int elapsed = (int) ((now - window.windowStartMs) / 1000L);
            int retry = Math.max(1, windowSeconds - elapsed);
            if (window.count > limit) {
                return new Decision(false, retry, window.count);
            }
            return new Decision(true, retry, window.count);
        }
    }

    private void evictExpiredWindows(long now) {
        for (Map.Entry<String, MemoryWindow> entry : windows.entrySet()) {
            MemoryWindow window = entry.getValue();
            synchronized (window) {
                if (window.windowStartMs > 0 && now - window.windowStartMs >= window.windowMs) {
                    windows.remove(entry.getKey(), window);
                }
            }
        }
    }

    private Decision memoryOtpState(String orderReference) {
        OtpMemory state = otpMemory.get(orderReference);
        long now = System.currentTimeMillis();
        if (state == null) {
            return new Decision(true, 0, 0);
        }
        synchronized (state) {
            if (isOtpEntryExpired(state, now)) {
                otpMemory.remove(orderReference, state);
                return new Decision(true, 0, 0);
            }
            long remainingMs = state.lockUntilMs - now;
            if (remainingMs > 0) {
                return new Decision(false, (int) Math.max(1, remainingMs / 1000L), state.strikes);
            }
            return new Decision(true, 0, state.strikes);
        }
    }

    private Decision memoryOtpFailure(String orderReference) {
        long now = System.currentTimeMillis();
        if (!otpMemory.containsKey(orderReference) && otpMemory.size() >= MAX_MEMORY_BUCKETS) {
            evictExpiredOtp(now);
            if (otpMemory.size() >= MAX_MEMORY_BUCKETS) {
                // Bounded fallback memory: fail closed instead of growing past the cap.
                return new Decision(false, OTP_LOCK_SECONDS, OTP_MAX_ATTEMPTS);
            }
        }
        OtpMemory state = otpMemory.computeIfAbsent(orderReference, k -> new OtpMemory());
        synchronized (state) {
            if (isOtpEntryExpired(state, now)) {
                state.strikes = 0;
                state.lockUntilMs = 0;
                state.expiresAtMs = 0;
            }
            if (state.lockUntilMs > now) {
                return new Decision(false, (int) Math.max(1, (state.lockUntilMs - now) / 1000L), state.strikes);
            }
            if (state.strikes == 0) {
                state.expiresAtMs = now + OTP_LOCK_SECONDS * 1000L;
            }
            state.strikes++;
            if (state.strikes >= OTP_MAX_ATTEMPTS) {
                state.lockUntilMs = now + OTP_LOCK_SECONDS * 1000L;
                state.expiresAtMs = state.lockUntilMs;
                return new Decision(false, OTP_LOCK_SECONDS, state.strikes);
            }
            return new Decision(true, OTP_LOCK_SECONDS, state.strikes);
        }
    }

    private void evictExpiredOtp(long now) {
        for (Map.Entry<String, OtpMemory> entry : otpMemory.entrySet()) {
            OtpMemory state = entry.getValue();
            synchronized (state) {
                if (isOtpEntryExpired(state, now)) {
                    otpMemory.remove(entry.getKey(), state);
                }
            }
        }
    }

    private static boolean isOtpEntryExpired(OtpMemory state, long now) {
        return state.expiresAtMs > 0 && now >= state.expiresAtMs && state.lockUntilMs <= now;
    }

    private static Decision parse(List<?> raw, int fallbackRetry) {
        if (raw == null || raw.size() < 2) {
            return null;
        }
        long allowed = toLong(raw.get(0));
        long ttl = toLong(raw.get(1));
        int count = raw.size() > 2 ? (int) toLong(raw.get(2)) : 0;
        int retry = (int) Math.max(1, ttl > 0 ? ttl : fallbackRetry);
        return new Decision(allowed == 1L, retry, count);
    }

    private static long toLong(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        return Long.parseLong(String.valueOf(value));
    }

    @SuppressWarnings("unchecked")
    private static DefaultRedisScript<List> script(String text) {
        DefaultRedisScript<List> script = new DefaultRedisScript<>();
        script.setScriptText(text);
        script.setResultType((Class<List>) (Class<?>) List.class);
        return script;
    }

    private static String redisKey(String bucket, String key) {
        String normalized = key.length() > 160 ? key.substring(0, 160) : key;
        return "rl:" + bucket + ":" + normalized;
    }

    private static String otpStrikesKey(String orderReference) {
        return "rl:otp:strikes:" + orderReference;
    }

    private static String otpLockKey(String orderReference) {
        return "rl:otp:lock:" + orderReference;
    }

    private static final class MemoryWindow {
        private int count;
        private long windowStartMs;
        private long windowMs;
    }

    private static final class OtpMemory {
        private int strikes;
        private long lockUntilMs;
        private long expiresAtMs;
    }
}
