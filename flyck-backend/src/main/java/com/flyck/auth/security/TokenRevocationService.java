package com.flyck.auth.security;

import java.time.Duration;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import lombok.extern.slf4j.Slf4j;

/**
 * Tracks per-user JWT token versions and revoked JTIs in Redis so logout,
 * password resets, and account deactivation take effect immediately.
 */
@Service
@Slf4j
public class TokenRevocationService {

    private static final String TOKEN_VERSION_PREFIX = "auth:tver:";
    private static final String REVOKED_JTI_PREFIX = "auth:revoked:";

    private final StringRedisTemplate redisTemplate;

    public TokenRevocationService() {
        this.redisTemplate = null;
    }

    @Autowired
    public TokenRevocationService(@Autowired(required = false) StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    public long currentTokenVersion(Long userId) {
        if (userId == null || redisTemplate == null) {
            return 0L;
        }
        try {
            String raw = redisTemplate.opsForValue().get(TOKEN_VERSION_PREFIX + userId);
            return raw != null ? Long.parseLong(raw) : 0L;
        } catch (Exception ex) {
            log.warn("Unable to read token version for user {}: {}", userId, ex.getMessage());
            return 0L;
        }
    }

    public long bumpTokenVersion(Long userId) {
        if (userId == null || redisTemplate == null) {
            return 0L;
        }
        try {
            Long next = redisTemplate.opsForValue().increment(TOKEN_VERSION_PREFIX + userId);
            return next != null ? next : 0L;
        } catch (Exception ex) {
            log.warn("Unable to bump token version for user {}: {}", userId, ex.getMessage());
            return 0L;
        }
    }

    public void revokeJti(String jti, Duration ttl) {
        if (jti == null || jti.isBlank() || redisTemplate == null || ttl == null || ttl.isNegative() || ttl.isZero()) {
            return;
        }
        try {
            redisTemplate.opsForValue().set(REVOKED_JTI_PREFIX + jti, "1", ttl);
        } catch (Exception ex) {
            log.warn("Unable to revoke JWT jti: {}", ex.getMessage());
        }
    }

    public boolean isJtiRevoked(String jti) {
        if (jti == null || jti.isBlank() || redisTemplate == null) {
            return false;
        }
        try {
            return Boolean.TRUE.equals(redisTemplate.hasKey(REVOKED_JTI_PREFIX + jti));
        } catch (Exception ex) {
            log.warn("Unable to verify revoked JWT jti: {}", ex.getMessage());
            return false;
        }
    }
}
