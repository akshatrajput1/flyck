package com.flyck.auth.security;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import javax.crypto.SecretKey;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Service;

import com.flyck.auth.entity.User;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;

@Service
@Slf4j
public class JwtService {

    private final Environment environment;
    private final TokenRevocationService tokenRevocationService;

    @Value("${jwt.secret:}")
    private String secretKey;

    @Value("${jwt.expiration-ms:3600000}")
    private long jwtExpirationMs;

    @Value("${jwt.refresh-expiration-ms:604800000}")
    private long refreshExpirationMs;

    private SecretKey signingKey;

    public JwtService(Environment environment) {
        this(environment, new TokenRevocationService());
    }

    @Autowired
    public JwtService(Environment environment, TokenRevocationService tokenRevocationService) {
        this.environment = environment;
        this.tokenRevocationService = tokenRevocationService;
    }

    @PostConstruct
    void initKey() {
        if (secretKey == null || secretKey.isBlank()) {
            if (environment.acceptsProfiles(Profiles.of("dev", "test"))) {
                byte[] ephemeral = new byte[32];
                new SecureRandom().nextBytes(ephemeral);
                secretKey = Base64.getEncoder().encodeToString(ephemeral);
                log.warn("JWT_SECRET was empty in dev/test profile; generated an ephemeral 256-bit Base64 signing key for this run.");
            } else {
                throw new IllegalStateException("jwt.secret (JWT_SECRET) must be configured with a Base64-encoded 256-bit key");
            }
        }
        byte[] keyBytes;
        try {
            keyBytes = Decoders.BASE64.decode(secretKey.trim());
        } catch (Exception ex) {
            throw new IllegalStateException("jwt.secret (JWT_SECRET) must be valid Base64 (44 chars for 256-bit key)", ex);
        }
        if (keyBytes.length < 32) {
            throw new IllegalStateException("jwt.secret (JWT_SECRET) decoded length must be at least 32 bytes (256 bits) for HS256, got " + keyBytes.length);
        }
        this.signingKey = Keys.hmacShaKeyFor(keyBytes);
    }

    public String generateToken(User user, Long assignedStoreId) {
        return generateAccessToken(user, assignedStoreId);
    }

    public String generateAccessToken(User user, Long assignedStoreId) {
        long tver = tokenRevocationService.currentTokenVersion(user.getId());
        Map<String, Object> claims = new HashMap<>();
        claims.put("userId", user.getId());
        claims.put("role", user.getRole().name());
        claims.put("typ", "access");
        claims.put("tver", tver);
        if (assignedStoreId != null) {
            claims.put("storeId", assignedStoreId);
        }

        return Jwts.builder()
                .id(UUID.randomUUID().toString())
                .claims(claims)
                .subject(user.getEmail())
                .issuedAt(new Date())
                .expiration(new Date(System.currentTimeMillis() + jwtExpirationMs))
                .signWith(getSignInKey())
                .compact();
    }

    public String generateRefreshToken(User user, Long assignedStoreId) {
        long tver = tokenRevocationService.currentTokenVersion(user.getId());
        Map<String, Object> claims = new HashMap<>();
        claims.put("userId", user.getId());
        claims.put("role", user.getRole().name());
        claims.put("typ", "refresh");
        claims.put("tver", tver);
        if (assignedStoreId != null) {
            claims.put("storeId", assignedStoreId);
        }

        return Jwts.builder()
                .id(UUID.randomUUID().toString())
                .claims(claims)
                .subject(user.getEmail())
                .issuedAt(new Date())
                .expiration(new Date(System.currentTimeMillis() + refreshExpirationMs))
                .signWith(getSignInKey())
                .compact();
    }

    public long getRefreshExpirationSeconds() {
        return Math.max(60L, refreshExpirationMs / 1000L);
    }

    public Claims extractAllClaims(String token) {
        return Jwts.parser()
                .verifyWith(getSignInKey())
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }

    public boolean isClaimsActive(Claims claims) {
        if (claims == null || claims.getExpiration() == null || !claims.getExpiration().after(new Date())) {
            return false;
        }
        String jti = claims.getId();
        if (tokenRevocationService.isJtiRevoked(jti)) {
            return false;
        }
        Number userIdNum = claims.get("userId", Number.class);
        Number tokenVerNum = claims.get("tver", Number.class);
        if (userIdNum != null && tokenVerNum != null) {
            long currentVer = tokenRevocationService.currentTokenVersion(userIdNum.longValue());
            if (tokenVerNum.longValue() != currentVer) {
                return false;
            }
        }
        return true;
    }

    public boolean isTokenValid(String token) {
        try {
            Claims claims = extractAllClaims(token);
            String typ = claims.get("typ", String.class);
            if (typ != null && !"access".equals(typ)) {
                return false;
            }
            return isClaimsActive(claims);
        } catch (Exception e) {
            return false;
        }
    }

    private SecretKey getSignInKey() {
        if (signingKey != null) {
            return signingKey;
        }
        byte[] keyBytes = Decoders.BASE64.decode(secretKey.trim());
        return Keys.hmacShaKeyFor(keyBytes);
    }
}
