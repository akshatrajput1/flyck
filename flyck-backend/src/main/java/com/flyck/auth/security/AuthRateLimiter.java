package com.flyck.auth.security;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

/**
 * Sliding-window rate limiter protecting auth endpoints from brute-force attempts.
 * Uses Redis INCR+EXPIRE when available; falls back to a bounded, self-evicting in-memory map.
 */
@Component
@Slf4j
public class AuthRateLimiter {

    private static final int MAX_ATTEMPTS = 20;
    private static final long WINDOW_SECONDS = 60;
    private static final int MAX_MEMORY_BUCKETS = 10_000;
    private static final String REDIS_PREFIX = "rl:auth:";

    private final StringRedisTemplate redisTemplate;
    private final Map<String, Deque<Instant>> buckets = new ConcurrentHashMap<>();

    public AuthRateLimiter() {
        this.redisTemplate = null;
    }

    @Autowired
    public AuthRateLimiter(@Autowired(required = false) StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    public boolean allow(String key) {
        if (key == null || key.isBlank()) {
            return true;
        }
        String normalizedKey = key.length() > 160 ? key.substring(0, 160) : key;

        if (redisTemplate != null) {
            try {
                String rKey = REDIS_PREFIX + normalizedKey;
                Long count = redisTemplate.opsForValue().increment(rKey);
                if (count != null && count == 1L) {
                    redisTemplate.expire(rKey, Duration.ofSeconds(WINDOW_SECONDS));
                }
                return count == null || count <= MAX_ATTEMPTS;
            } catch (Exception ex) {
                log.warn("Redis rate limiter unavailable, falling back to local map: {}", ex.getMessage());
            }
        }

        Instant now = Instant.now();
        Instant cutoff = now.minusSeconds(WINDOW_SECONDS);
        if (buckets.size() >= MAX_MEMORY_BUCKETS) {
            evictExpired(cutoff);
            if (buckets.size() >= MAX_MEMORY_BUCKETS) {
                return false; // fail closed under extreme flood
            }
        }

        Deque<Instant> timestamps = buckets.computeIfAbsent(normalizedKey, k -> new ArrayDeque<>());
        synchronized (timestamps) {
            while (!timestamps.isEmpty() && timestamps.peekFirst().isBefore(cutoff)) {
                timestamps.pollFirst();
            }
            if (timestamps.size() >= MAX_ATTEMPTS) {
                return false;
            }
            timestamps.addLast(now);
            return true;
        }
    }

    public void reset(String key) {
        if (key == null) {
            return;
        }
        String normalizedKey = key.length() > 160 ? key.substring(0, 160) : key;
        if (redisTemplate != null) {
            try {
                redisTemplate.delete(REDIS_PREFIX + normalizedKey);
            } catch (Exception ignored) {
                // fallback clear below
            }
        }
        buckets.remove(normalizedKey);
    }

    private void evictExpired(Instant cutoff) {
        Iterator<Map.Entry<String, Deque<Instant>>> it = buckets.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Deque<Instant>> entry = it.next();
            Deque<Instant> dq = entry.getValue();
            synchronized (dq) {
                while (!dq.isEmpty() && dq.peekFirst().isBefore(cutoff)) {
                    dq.pollFirst();
                }
                if (dq.isEmpty()) {
                    it.remove();
                }
            }
        }
    }
}
