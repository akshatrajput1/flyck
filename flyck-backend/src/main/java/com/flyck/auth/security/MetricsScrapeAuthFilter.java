package com.flyck.auth.security;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Grants a read-only Prometheus scrape principal (ROLE_ADMIN, sufficient for /actuator/prometheus)
 * only when the request carries the configured shared scrape token via X-Metrics-Token or Bearer.
 * Admin JWTs continue to work through JwtAuthFilter; all other actuator endpoints stay ADMIN-only.
 */
@Component
public class MetricsScrapeAuthFilter extends OncePerRequestFilter {

    private final String scrapeToken;

    public MetricsScrapeAuthFilter(@Value("${flyck.metrics.scrape-token:}") String scrapeToken) {
        this.scrapeToken = scrapeToken;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        tryAuthenticateScrape(request);
        filterChain.doFilter(request, response);
    }

    boolean tryAuthenticateScrape(HttpServletRequest request) {
        if (!"GET".equalsIgnoreCase(request.getMethod())
                || !"/actuator/prometheus".equals(request.getRequestURI())) {
            return false;
        }
        String configured = scrapeToken == null ? "" : scrapeToken.trim();
        if (configured.isEmpty()) {
            return false;
        }
        String provided = request.getHeader("X-Metrics-Token");
        if (provided == null || provided.isBlank()) {
            String auth = request.getHeader("Authorization");
            if (auth != null && auth.startsWith("Bearer ")) {
                provided = auth.substring(7).trim();
            }
        }
        if (provided == null || provided.isBlank()) {
            return false;
        }
        boolean matches = MessageDigest.isEqual(
                configured.getBytes(StandardCharsets.UTF_8),
                provided.trim().getBytes(StandardCharsets.UTF_8));
        if (!matches) {
            return false;
        }
        var authToken = new UsernamePasswordAuthenticationToken(
                "prometheus-scraper",
                null,
                List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));
        SecurityContextHolder.getContext().setAuthentication(authToken);
        return true;
    }
}
