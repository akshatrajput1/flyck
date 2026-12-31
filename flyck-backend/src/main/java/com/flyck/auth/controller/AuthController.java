package com.flyck.auth.controller;

import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.flyck.auth.dto.ForgotPasswordRequest;
import com.flyck.auth.dto.LoginRequest;
import com.flyck.auth.dto.RegisterRequest;
import com.flyck.auth.dto.ResetPasswordRequest;
import com.flyck.auth.security.AuthRateLimiter;
import com.flyck.auth.security.JwtService;
import com.flyck.auth.service.AuthService;
import com.flyck.auth.service.AuthService.AuthTokens;

import io.jsonwebtoken.Claims;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
public class AuthController {

    private static final String REFRESH_COOKIE_NAME = "flyck_refresh";

    private final AuthService authService;
    private final AuthRateLimiter rateLimiter;
    private final JwtService jwtService;

    @Value("${flyck.security.trust-proxy-headers:false}")
    private boolean trustProxyHeaders;

    @Value("${flyck.security.secure-cookies:true}")
    private boolean secureCookies;

    @Value("${flyck.cors.allowed-origins:http://localhost:5173,http://127.0.0.1:5173}")
    private List<String> allowedOrigins;

    @PostMapping("/register")
    public ResponseEntity<?> register(
            @Valid @RequestBody RegisterRequest req,
            HttpServletRequest httpReq) {
        String key = "reg:" + resolveClientIp(httpReq);
        if (!rateLimiter.allow(key)) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(Map.of("error", "Too many registration attempts. Please try again in a minute."));
        }
        try {
            AuthTokens tokens = authService.registerWithRefresh(req);
            return ResponseEntity.ok()
                    .header(HttpHeaders.SET_COOKIE, buildRefreshCookie(tokens.refreshToken(), jwtService.getRefreshExpirationSeconds()).toString())
                    .body(tokens.response());
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/login")
    public ResponseEntity<?> login(
            @Valid @RequestBody LoginRequest req,
            HttpServletRequest httpReq) {
        String key = "login:" + resolveClientIp(httpReq) + ":" + req.emailOrPhone().trim().toLowerCase();
        if (!rateLimiter.allow(key)) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(Map.of("error", "Too many login attempts. Please wait a minute and try again."));
        }
        try {
            AuthTokens tokens = authService.loginWithRefresh(req);
            rateLimiter.reset(key);
            return ResponseEntity.ok()
                    .header(HttpHeaders.SET_COOKIE, buildRefreshCookie(tokens.refreshToken(), jwtService.getRefreshExpirationSeconds()).toString())
                    .body(tokens.response());
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "Invalid credentials"));
        }
    }

    @PostMapping("/forgot-password")
    public ResponseEntity<?> forgotPassword(
            @Valid @RequestBody ForgotPasswordRequest req,
            HttpServletRequest httpReq) {
        String key = "forgot-password:" + resolveClientIp(httpReq) + ":"
                + req.email().trim().toLowerCase();
        rateLimiter.enforce("forgot-password", key, 5, 900,
                "Too many password reset requests. Please try again later.");
        authService.requestPasswordReset(req.email());
        // Always generic: never confirms whether the email belongs to an account and never returns a token.
        return ResponseEntity.ok(Map.of(
                "message", "If an account exists for that email, password reset instructions have been sent."));
    }

    @PostMapping("/reset-password")
    public ResponseEntity<?> resetPassword(
            @Valid @RequestBody ResetPasswordRequest req,
            HttpServletRequest httpReq) {
        String key = "reset-password:" + resolveClientIp(httpReq);
        rateLimiter.enforce("reset-password", key, 10, 900,
                "Too many password reset attempts. Please try again later.");
        try {
            authService.resetPassword(req.token(), req.newPassword());
            return ResponseEntity.ok(Map.of(
                    "message", "Password has been reset. Please sign in with your new password."));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/refresh")
    public ResponseEntity<?> refresh(HttpServletRequest httpReq) {
        if (!isOriginAllowed(httpReq)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Untrusted request origin"));
        }
        String refreshToken = readCookie(httpReq, REFRESH_COOKIE_NAME);
        try {
            AuthTokens tokens = authService.refreshSession(refreshToken);
            return ResponseEntity.ok()
                    .header(HttpHeaders.SET_COOKIE, buildRefreshCookie(tokens.refreshToken(), jwtService.getRefreshExpirationSeconds()).toString())
                    .body(tokens.response());
        } catch (Exception ex) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .header(HttpHeaders.SET_COOKIE, buildRefreshCookie("", 0).toString())
                    .body(Map.of("error", "Session expired. Please sign in again."));
        }
    }

    @PostMapping("/logout")
    public ResponseEntity<?> logout(HttpServletRequest httpReq) {
        if (!isOriginAllowed(httpReq)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Untrusted request origin"));
        }
        Long userId = (Long) httpReq.getAttribute("userId");
        String jti = null;
        java.util.Date expiry = null;
        String authHeader = httpReq.getHeader(HttpHeaders.AUTHORIZATION);
        if (authHeader != null && authHeader.startsWith("Bearer ")) {
            try {
                Claims claims = jwtService.extractAllClaims(authHeader.substring(7).trim());
                jti = claims.getId();
                expiry = claims.getExpiration();
                Number uid = claims.get("userId", Number.class);
                if (userId == null && uid != null) {
                    userId = uid.longValue();
                }
            } catch (Exception ignored) {
                // proceed to clear cookie
            }
        }
        authService.logout(userId, jti, expiry, readCookie(httpReq, REFRESH_COOKIE_NAME));
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, buildRefreshCookie("", 0).toString())
                .body(Map.of("message", "Signed out"));
    }

    private ResponseCookie buildRefreshCookie(String value, long maxAgeSeconds) {
        return ResponseCookie.from(REFRESH_COOKIE_NAME, value)
                .httpOnly(true)
                .secure(secureCookies)
                .sameSite("Lax")
                .path("/api/v1/auth")
                .maxAge(maxAgeSeconds)
                .build();
    }

    private String readCookie(HttpServletRequest req, String name) {
        Cookie[] cookies = req.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie c : cookies) {
            if (name.equals(c.getName())) {
                return c.getValue();
            }
        }
        return null;
    }

    private boolean isOriginAllowed(HttpServletRequest req) {
        String origin = req.getHeader("Origin");
        if (origin == null || origin.isBlank()) {
            return true; // non-browser clients without Origin header
        }
        return allowedOrigins != null && allowedOrigins.stream().anyMatch(o -> o.trim().equalsIgnoreCase(origin.trim()));
    }

    /**
     * Resolves the client IP used as a rate-limit key when running behind the bundled Nginx.
     * <p>Nginx overwrites {@code X-Real-IP} with {@code $remote_addr} and appends the real peer as the
     * right-most {@code X-Forwarded-For} hop ({@code $proxy_add_x_forwarded_for}); the left-most hops are
     * attacker-controlled, so they are never trusted. We prefer the single-hop {@code X-Real-IP} and fall
     * back to the right-most non-blank {@code X-Forwarded-For} hop. Only enable
     * {@code flyck.security.trust-proxy-headers} when the backend is exclusively reachable through a trusted
     * proxy that overwrites these headers (never when clients can connect directly).
     */
    private String resolveClientIp(HttpServletRequest req) {
        if (trustProxyHeaders) {
            String realIp = req.getHeader("X-Real-IP");
            if (realIp != null && !realIp.isBlank()) {
                return realIp.trim();
            }
            String forwarded = req.getHeader("X-Forwarded-For");
            if (forwarded != null && !forwarded.isBlank()) {
                String[] hops = forwarded.split(",");
                for (int i = hops.length - 1; i >= 0; i--) {
                    String hop = hops[i].trim();
                    if (!hop.isEmpty()) {
                        return hop;
                    }
                }
            }
        }
        return req.getRemoteAddr() != null ? req.getRemoteAddr() : "unknown";
    }
}
