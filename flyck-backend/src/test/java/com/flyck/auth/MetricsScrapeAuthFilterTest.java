package com.flyck.auth;

import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import com.flyck.auth.security.MetricsScrapeAuthFilter;

class MetricsScrapeAuthFilterTest {

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void acceptsConfiguredTokenViaHeaderOrBearerOnPrometheusGet() throws Exception {
        MetricsScrapeAuthFilter filter = new MetricsScrapeAuthFilter("scrape-secret");

        MockHttpServletRequest headerReq = new MockHttpServletRequest("GET", "/actuator/prometheus");
        headerReq.addHeader("X-Metrics-Token", "scrape-secret");
        MockFilterChain headerChain = new MockFilterChain();
        filter.doFilter(headerReq, new MockHttpServletResponse(), headerChain);

        Authentication headerAuth = SecurityContextHolder.getContext().getAuthentication();
        assertThat(headerAuth).isNotNull();
        assertThat(headerAuth.getAuthorities())
                .extracting("authority")
                .containsExactly("ROLE_ADMIN");
        assertThat(headerChain.getRequest()).isNotNull();

        SecurityContextHolder.clearContext();

        MockHttpServletRequest bearerReq = new MockHttpServletRequest("GET", "/actuator/prometheus");
        bearerReq.addHeader("Authorization", "Bearer scrape-secret");
        MockFilterChain bearerChain = new MockFilterChain();
        filter.doFilter(bearerReq, new MockHttpServletResponse(), bearerChain);

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNotNull();
        assertThat(bearerChain.getRequest()).isNotNull();
    }

    @Test
    void rejectsWrongTokenBlankConfigAndNonPrometheusOrNonGetRequests() throws Exception {
        MetricsScrapeAuthFilter filter = new MetricsScrapeAuthFilter("scrape-secret");

        MockHttpServletRequest wrong = new MockHttpServletRequest("GET", "/actuator/prometheus");
        wrong.addHeader("X-Metrics-Token", "not-the-token");
        filter.doFilter(wrong, new MockHttpServletResponse(), new MockFilterChain());
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();

        MockHttpServletRequest nonGet = new MockHttpServletRequest("POST", "/actuator/prometheus");
        nonGet.addHeader("X-Metrics-Token", "scrape-secret");
        filter.doFilter(nonGet, new MockHttpServletResponse(), new MockFilterChain());
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();

        MockHttpServletRequest health = new MockHttpServletRequest("GET", "/actuator/health");
        health.addHeader("X-Metrics-Token", "scrape-secret");
        filter.doFilter(health, new MockHttpServletResponse(), new MockFilterChain());
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();

        MetricsScrapeAuthFilter blankConfig = new MetricsScrapeAuthFilter("");
        MockHttpServletRequest blankTokenReq = new MockHttpServletRequest("GET", "/actuator/prometheus");
        blankTokenReq.addHeader("X-Metrics-Token", "anything");
        MockFilterChain blankChain = new MockFilterChain();
        blankConfig.doFilter(blankTokenReq, new MockHttpServletResponse(), blankChain);
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        // Filter never short-circuits; authorization is still enforced downstream.
        assertThat(blankChain.getRequest()).isNotNull();
    }
}
