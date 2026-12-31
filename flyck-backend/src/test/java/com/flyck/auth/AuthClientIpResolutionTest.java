package com.flyck.auth;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;

import com.flyck.auth.controller.AuthController;
import com.flyck.auth.dto.LoginRequest;
import com.flyck.auth.security.AuthRateLimiter;
import com.flyck.auth.security.JwtService;
import com.flyck.auth.service.AuthService;

class AuthClientIpResolutionTest {

    private static final class Fixture {
        final AuthService service = Mockito.mock(AuthService.class);
        final AuthRateLimiter limiter = Mockito.mock(AuthRateLimiter.class);
        final JwtService jwt = Mockito.mock(JwtService.class);
        final AuthController controller;

        Fixture(boolean trustProxyHeaders) {
            this.controller = new AuthController(service, limiter, jwt);
            ReflectionTestUtils.setField(controller, "trustProxyHeaders", trustProxyHeaders);
            ReflectionTestUtils.setField(controller, "secureCookies", false);
            ReflectionTestUtils.setField(controller, "allowedOrigins", List.of("http://localhost:5173"));
            Mockito.when(limiter.allow(Mockito.anyString())).thenReturn(false);
        }
    }

    private static MockHttpServletRequest request(String remoteAddr) {
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setRemoteAddr(remoteAddr);
        return req;
    }

    private static ResponseEntity<?> attemptLogin(AuthController controller, MockHttpServletRequest req) {
        return controller.login(new LoginRequest("user@flyck.dev", "password123"), req);
    }

    @Test
    void prefersNginxOverwrittenXRealIpOverAttackerSuppliedForwardedFor() {
        Fixture fx = new Fixture(true);
        MockHttpServletRequest req = request("10.0.0.5");
        req.addHeader("X-Forwarded-For", "6.6.6.6, 203.0.113.9");
        req.addHeader("X-Real-IP", "203.0.113.9");

        ResponseEntity<?> response = attemptLogin(fx.controller, req);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        Mockito.verify(fx.limiter).allow("login:203.0.113.9:user@flyck.dev");
        Mockito.verify(fx.service, Mockito.never()).loginWithRefresh(Mockito.any());
    }

    @Test
    void fallsBackToRightmostForwardedForHopWhenXRealIpIsAbsentOrBlank() {
        Fixture fx = new Fixture(true);
        MockHttpServletRequest req = request("10.0.0.5");
        req.addHeader("X-Forwarded-For", "6.6.6.6, 7.7.7.7, 203.0.113.9");
        req.addHeader("X-Real-IP", "   ");

        ResponseEntity<?> response = attemptLogin(fx.controller, req);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        Mockito.verify(fx.limiter).allow("login:203.0.113.9:user@flyck.dev");
    }

    @Test
    void spoofedLeadingForwardedForHopsShareTheSameRateLimitBucket() {
        Fixture fx = new Fixture(true);
        MockHttpServletRequest first = request("10.0.0.5");
        first.addHeader("X-Forwarded-For", "1.2.3.4, 203.0.113.9");
        MockHttpServletRequest second = request("10.0.0.5");
        second.addHeader("X-Forwarded-For", "9.9.9.9, 203.0.113.9");

        attemptLogin(fx.controller, first);
        attemptLogin(fx.controller, second);

        Mockito.verify(fx.limiter, Mockito.times(2)).allow("login:203.0.113.9:user@flyck.dev");
        Mockito.verify(fx.limiter, Mockito.never()).allow(Mockito.contains("1.2.3.4"));
        Mockito.verify(fx.limiter, Mockito.never()).allow(Mockito.contains("9.9.9.9"));
    }

    @Test
    void trustProxyHeadersDisabledIgnoresSpoofedClientIpHeaders() {
        Fixture fx = new Fixture(false);
        MockHttpServletRequest req = request("198.51.100.7");
        req.addHeader("X-Forwarded-For", "1.2.3.4");
        req.addHeader("X-Real-IP", "1.2.3.4");

        ResponseEntity<?> response = attemptLogin(fx.controller, req);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        Mockito.verify(fx.limiter).allow("login:198.51.100.7:user@flyck.dev");
    }
}
