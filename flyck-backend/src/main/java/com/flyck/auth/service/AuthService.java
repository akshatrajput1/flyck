package com.flyck.auth.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.Date;
import java.util.HexFormat;

import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.flyck.auth.dto.AuthResponse;
import com.flyck.auth.dto.LoginRequest;
import com.flyck.auth.dto.RegisterRequest;
import com.flyck.auth.entity.PasswordResetToken;
import com.flyck.auth.entity.PickerProfile;
import com.flyck.auth.entity.RiderProfile;
import com.flyck.auth.entity.User;
import com.flyck.auth.entity.User.Role;
import com.flyck.auth.repository.PasswordResetTokenRepository;
import com.flyck.auth.repository.PickerProfileRepository;
import com.flyck.auth.repository.RiderProfileRepository;
import com.flyck.auth.repository.UserRepository;
import com.flyck.auth.security.JwtService;
import com.flyck.auth.security.TokenRevocationService;
import com.flyck.notification.FlyckMailService;

import io.jsonwebtoken.Claims;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class AuthService {

    private static final SecureRandom RESET_TOKEN_RANDOM = new SecureRandom();
    private static final long RESET_TOKEN_TTL_MINUTES = 30;

    private final UserRepository userRepo;
    private final PickerProfileRepository pickerRepo;
    private final RiderProfileRepository riderRepo;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final TokenRevocationService tokenRevocationService;
    private final PasswordResetTokenRepository passwordResetTokenRepo;
    private final FlyckMailService flyckMailService;

    private volatile String dummyBcryptHash;

    public record AuthTokens(AuthResponse response, String refreshToken) {}

    @Transactional
    public AuthResponse register(RegisterRequest req) {
        return registerWithRefresh(req).response();
    }

    @Transactional
    public AuthTokens registerWithRefresh(RegisterRequest req) {
        // Public sign-up strictly forces CUSTOMER and ignores any client-supplied role.
        RegisterRequest customerOnly = new RegisterRequest(
                req.name(),
                req.email(),
                req.phone(),
                req.password(),
                Role.CUSTOMER,
                null,
                null);
        return createAccountWithRefresh(customerOnly);
    }

    /**
     * Staff accounts: reachable only through the ADMIN-protected endpoint.
     */
    @Transactional
    public AuthResponse createAccount(RegisterRequest req) {
        return createAccountWithRefresh(req).response();
    }

    @Transactional
    public AuthTokens createAccountWithRefresh(RegisterRequest req) {
        if (userRepo.existsByEmailOrPhone(req.email(), req.phone())) {
            throw new IllegalArgumentException("Unable to create account with the provided details");
        }
        if (req.role() == Role.PICKER && req.assignedStoreId() == null) {
            throw new IllegalArgumentException("assignedStoreId is required for PICKER registration");
        }
        if (req.role() == Role.RIDER && (req.vehicleNumber() == null || req.vehicleNumber().isBlank())) {
            throw new IllegalArgumentException("vehicleNumber is required for RIDER registration");
        }

        User user = userRepo.save(User.builder()
                .name(req.name())
                .email(req.email())
                .phone(req.phone())
                .passwordHash(passwordEncoder.encode(req.password()))
                .role(req.role())
                .active(true)
                .build());

        Long storeId = null;
        if (req.role() == Role.PICKER) {
            pickerRepo.save(PickerProfile.builder()
                    .userId(user.getId())
                    .assignedStoreId(req.assignedStoreId())
                    .onShift(true)
                    .build());
            storeId = req.assignedStoreId();
        } else if (req.role() == Role.RIDER) {
            riderRepo.save(RiderProfile.builder()
                    .userId(user.getId())
                    .vehicleNumber(req.vehicleNumber())
                    .online(true)
                    .busy(false)
                    .build());
        }

        return issueTokens(user, storeId);
    }

    public AuthResponse login(LoginRequest req) {
        return loginWithRefresh(req).response();
    }

    public AuthTokens loginWithRefresh(LoginRequest req) {
        User user = userRepo.findByEmail(req.emailOrPhone())
                .or(() -> userRepo.findByPhone(req.emailOrPhone()))
                .orElse(null);

        if (user == null) {
            // Timing equalization against account enumeration
            passwordEncoder.matches(req.password(), getDummyHash());
            throw new IllegalArgumentException("Invalid credentials");
        }

        if (!Boolean.TRUE.equals(user.getActive()) || !passwordEncoder.matches(req.password(), user.getPasswordHash())) {
            throw new IllegalArgumentException("Invalid credentials");
        }

        Long storeId = resolveStoreId(user);
        return issueTokens(user, storeId);
    }

    public AuthTokens refreshSession(String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank()) {
            throw new IllegalArgumentException("Missing refresh token");
        }
        Claims claims = jwtService.extractAllClaims(refreshToken);
        if (!"refresh".equals(claims.get("typ", String.class)) || !jwtService.isClaimsActive(claims)) {
            throw new IllegalArgumentException("Invalid or expired refresh token");
        }
        Number userIdNum = claims.get("userId", Number.class);
        if (userIdNum == null) {
            throw new IllegalArgumentException("Invalid refresh token");
        }
        User user = userRepo.findById(userIdNum.longValue())
                .filter(u -> Boolean.TRUE.equals(u.getActive()))
                .orElseThrow(() -> new IllegalArgumentException("User account is inactive"));

        // Rotate refresh token by revoking old jti
        if (claims.getId() != null && claims.getExpiration() != null) {
            long ttlMs = claims.getExpiration().getTime() - System.currentTimeMillis();
            if (ttlMs > 0) {
                tokenRevocationService.revokeJti(claims.getId(), Duration.ofMillis(ttlMs));
            }
        }
        return issueTokens(user, resolveStoreId(user));
    }

    public void logout(Long userId, String accessJti, Date accessExpiry, String refreshToken) {
        if (accessJti != null && accessExpiry != null) {
            long ttlMs = accessExpiry.getTime() - System.currentTimeMillis();
            if (ttlMs > 0) {
                tokenRevocationService.revokeJti(accessJti, Duration.ofMillis(ttlMs));
            }
        }
        if (userId != null) {
            tokenRevocationService.bumpTokenVersion(userId);
        } else if (refreshToken != null && !refreshToken.isBlank()) {
            try {
                Claims claims = jwtService.extractAllClaims(refreshToken);
                Number uid = claims.get("userId", Number.class);
                if (uid != null) {
                    tokenRevocationService.bumpTokenVersion(uid.longValue());
                }
            } catch (Exception ignored) {
                // ignore invalid token during logout
            }
        }
    }

    /**
     * Starts a single-use, 30-minute password reset. Unknown/inactive emails silently
     * receive the same generic outcome (no user enumeration) and no token is ever logged
     * or returned. Only the SHA-256 hash is persisted.
     */
    @Transactional
    public void requestPasswordReset(String email) {
        if (email == null || email.isBlank()) {
            return;
        }
        User user = userRepo.findByEmailIgnoreCase(email.trim()).orElse(null);
        if (user == null || !Boolean.TRUE.equals(user.getActive())) {
            // Equalize hashing work and never reveal whether the account exists.
            hashResetToken(randomResetToken());
            return;
        }
        String rawToken = randomResetToken();
        passwordResetTokenRepo.save(PasswordResetToken.builder()
                .userId(user.getId())
                .tokenHash(hashResetToken(rawToken))
                .expiresAt(LocalDateTime.now().plusMinutes(RESET_TOKEN_TTL_MINUTES))
                .build());
        flyckMailService.sendPasswordReset(user.getEmail(), rawToken);
    }

    /**
     * Validates the SHA-256 token hash, atomically consumes the token, updates the password
     * hash and bumps the user's token version so every existing access/refresh JWT is revoked.
     */
    @Transactional
    public void resetPassword(String rawToken, String newPassword) {
        if (rawToken == null || rawToken.isBlank()) {
            throw new IllegalArgumentException("Invalid or expired password reset token");
        }
        if (newPassword == null || newPassword.length() < 8) {
            throw new IllegalArgumentException("Password must be at least 8 characters");
        }
        String tokenHash = hashResetToken(rawToken.trim());
        PasswordResetToken token = passwordResetTokenRepo.findByTokenHash(tokenHash)
                .orElseThrow(() -> new IllegalArgumentException("Invalid or expired password reset token"));
        LocalDateTime now = LocalDateTime.now();
        if (token.getUsedAt() != null || token.getExpiresAt() == null || !token.getExpiresAt().isAfter(now)) {
            throw new IllegalArgumentException("Invalid or expired password reset token");
        }
        // Conditional UPDATE guarantees a concurrent replay cannot consume the same token twice.
        int consumed = passwordResetTokenRepo.markUsedIfUnused(token.getId(), now);
        if (consumed != 1) {
            throw new IllegalArgumentException("Invalid or expired password reset token");
        }
        User user = userRepo.findById(token.getUserId())
                .filter(u -> Boolean.TRUE.equals(u.getActive()))
                .orElseThrow(() -> new IllegalArgumentException("Invalid or expired password reset token"));
        user.setPasswordHash(passwordEncoder.encode(newPassword));
        userRepo.save(user);
        tokenRevocationService.bumpTokenVersion(user.getId());
    }

    public static String hashResetToken(String rawToken) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(rawToken.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static String randomResetToken() {
        byte[] bytes = new byte[32];
        RESET_TOKEN_RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private Long resolveStoreId(User user) {
        if (user.getRole() == Role.PICKER) {
            return pickerRepo.findByUserId(user.getId())
                    .map(PickerProfile::getAssignedStoreId)
                    .orElse(null);
        }
        return null;
    }

    private AuthTokens issueTokens(User user, Long storeId) {
        String accessToken = jwtService.generateAccessToken(user, storeId);
        String refreshToken = jwtService.generateRefreshToken(user, storeId);
        return new AuthTokens(
                new AuthResponse(accessToken, user.getId(), user.getName(), user.getRole(), storeId),
                refreshToken
        );
    }

    private String getDummyHash() {
        if (dummyBcryptHash == null) {
            dummyBcryptHash = passwordEncoder.encode("timing-equalization-dummy-value");
        }
        return dummyBcryptHash;
    }
}
