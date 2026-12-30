package com.flyck.auth.service;

import java.time.Duration;
import java.util.Date;

import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.flyck.auth.dto.AuthResponse;
import com.flyck.auth.dto.LoginRequest;
import com.flyck.auth.dto.RegisterRequest;
import com.flyck.auth.entity.PickerProfile;
import com.flyck.auth.entity.RiderProfile;
import com.flyck.auth.entity.User;
import com.flyck.auth.entity.User.Role;
import com.flyck.auth.repository.PickerProfileRepository;
import com.flyck.auth.repository.RiderProfileRepository;
import com.flyck.auth.repository.UserRepository;
import com.flyck.auth.security.JwtService;
import com.flyck.auth.security.TokenRevocationService;

import io.jsonwebtoken.Claims;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class AuthService {

    private final UserRepository userRepo;
    private final PickerProfileRepository pickerRepo;
    private final RiderProfileRepository riderRepo;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final TokenRevocationService tokenRevocationService;

    private volatile String dummyBcryptHash;

    public record AuthTokens(AuthResponse response, String refreshToken) {}

    @Transactional
    public AuthResponse register(RegisterRequest req) {
        return registerWithRefresh(req).response();
    }

    @Transactional
    public AuthTokens registerWithRefresh(RegisterRequest req) {
        if (req.role() != Role.CUSTOMER) {
            throw new IllegalArgumentException("Public sign-up creates customer accounts only");
        }
        return createAccountWithRefresh(req);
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
