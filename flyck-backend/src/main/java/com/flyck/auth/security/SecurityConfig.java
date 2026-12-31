package com.flyck.auth.security;

import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy;
import org.springframework.security.web.header.writers.StaticHeadersWriter;
import org.springframework.security.web.util.matcher.AnyRequestMatcher;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
@RequiredArgsConstructor
public class SecurityConfig {

    private final JwtAuthFilter jwtAuthFilter;
    private final MetricsScrapeAuthFilter metricsScrapeAuthFilter;

    @Value("${flyck.cors.allowed-origins:http://localhost:5173,http://127.0.0.1:5173}")
    private List<String> allowedOrigins;

    @Value("${flyck.media.public-origin:}")
    private String mediaPublicOrigin;

    private String buildCspPolicy() {
        String imgSrc = "img-src 'self' data: blob: https://*.tile.openstreetmap.org https://checkout.razorpay.com";
        if (mediaPublicOrigin != null && !mediaPublicOrigin.isBlank()) {
            String trimmed = mediaPublicOrigin.trim();
            if (trimmed.contains("*") || !trimmed.startsWith("https://")) {
                throw new IllegalStateException("flyck.media.public-origin must be an explicit https:// origin without wildcards");
            }
            imgSrc = imgSrc + " " + trimmed;
        }
        return "default-src 'self'; script-src 'self' https://checkout.razorpay.com; style-src 'self' https://fonts.googleapis.com 'unsafe-inline'; "
                + "font-src 'self' https://fonts.gstatic.com; " + imgSrc + "; "
                + "frame-src 'self' https://api.razorpay.com https://checkout.razorpay.com; "
                + "media-src 'self' blob:; connect-src 'self' wss: ws: https://router.project-osrm.org https://api.razorpay.com https://lumberjack.razorpay.com; "
                + "frame-ancestors 'none'; base-uri 'self'; object-src 'none'";
    }

    @PostConstruct
    void validateCorsOrigins() {
        if (allowedOrigins == null || allowedOrigins.isEmpty()) {
            throw new IllegalStateException("flyck.cors.allowed-origins must specify at least one explicit origin");
        }
        for (String origin : allowedOrigins) {
            if (origin == null || origin.isBlank() || origin.trim().equals("*")) {
                throw new IllegalStateException(
                        "Wildcard CORS origin '*' is forbidden when allowCredentials=true in flyck.cors.allowed-origins");
            }
        }
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
                .cors(Customizer.withDefaults())
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .headers(headers -> headers
                        .contentTypeOptions(Customizer.withDefaults())
                        .frameOptions(frame -> frame.deny())
                        .referrerPolicy(ref -> ref.policy(ReferrerPolicy.STRICT_ORIGIN_WHEN_CROSS_ORIGIN))
                        .contentSecurityPolicy(csp -> csp.policyDirectives(buildCspPolicy()))
                        .httpStrictTransportSecurity(hsts -> hsts
                                .includeSubDomains(true)
                                .maxAgeInSeconds(31_536_000)
                                .requestMatcher(AnyRequestMatcher.INSTANCE))
                        .addHeaderWriter(new StaticHeadersWriter(
                                "Permissions-Policy", "geolocation=(self), camera=(self), microphone=()"))
                )
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint((req, res, authEx) -> {
                            res.setStatus(HttpStatus.UNAUTHORIZED.value());
                            res.setContentType(MediaType.APPLICATION_JSON_VALUE);
                            res.getWriter().write("{\"error\":\"Authentication required\"}");
                        })
                        .accessDeniedHandler((req, res, accessEx) -> {
                            res.setStatus(HttpStatus.FORBIDDEN.value());
                            res.setContentType(MediaType.APPLICATION_JSON_VALUE);
                            res.getWriter().write("{\"error\":\"Access denied for your role\"}");
                        })
                )
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        .requestMatchers("/api/v1/auth/**", "/api/v1/health", "/error", "/ws/**").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/stores/nearest", "/api/v1/stores/*/catalog").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/catalog/**", "/api/v1/catalog/**").permitAll()
                        .requestMatchers(HttpMethod.PUT, "/api/v1/media/upload/**").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/media/files/catalog/**").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/media/files/**").permitAll() // signature/auth enforced inside MediaController
                        .requestMatchers(HttpMethod.POST, "/api/v1/media/presign").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/v1/orders/webhook/payment").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/webhooks/razorpay").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/orders/*/route").hasAnyRole("CUSTOMER", "RIDER", "ADMIN")
                        .requestMatchers("/actuator/prometheus").hasRole("ADMIN")
                        .requestMatchers("/actuator/**").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.GET, "/api/v1/coupons/**").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/v1/coupons/**").hasRole("ADMIN")
                        .requestMatchers("/api/v1/admin/**").hasRole("ADMIN")
                        .requestMatchers("/api/v1/picker/**").hasAnyRole("PICKER", "ADMIN")
                        .requestMatchers("/api/v1/rider/**").hasAnyRole("RIDER", "ADMIN")
                        .requestMatchers("/api/v1/addresses/**").hasRole("CUSTOMER")
                        .requestMatchers("/api/v1/wishlist/**").hasRole("CUSTOMER")
                        .requestMatchers("/api/v1/restock-subscriptions/**").hasRole("CUSTOMER")
                        .requestMatchers("/api/v1/cart/**").hasRole("CUSTOMER")
                        .requestMatchers("/api/v1/shared-cart/**").hasAnyRole("CUSTOMER", "ADMIN")
                        .requestMatchers("/api/v1/ai/**").hasAnyRole("CUSTOMER", "ADMIN")
                        .requestMatchers("/api/v1/support/**").hasRole("CUSTOMER")
                        .requestMatchers("/api/v1/orders/**").hasAnyRole("CUSTOMER", "ADMIN")
                        .requestMatchers("/api/v1/inventory/stress-test").hasRole("ADMIN")
                        .requestMatchers("/api/v1/inventory/**").hasAnyRole("ADMIN", "PICKER")
                        .anyRequest().authenticated()
                )
                .addFilterBefore(metricsScrapeAuthFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOrigins(allowedOrigins.stream().map(String::trim).toList());
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of(
                "Authorization", "Content-Type", "Idempotency-Key",
                "X-Webhook-Secret", "X-Webhook-Signature", "X-Webhook-Timestamp",
                "X-Razorpay-Signature", "x-razorpay-event-id", "Accept", "X-Metrics-Token"));
        config.setAllowCredentials(true);
        config.setMaxAge(3600L);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return source;
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    /**
     * Suppresses Spring Security's auto-generated in-memory default password warning;
     * authentication is handled exclusively via JWT + AuthService.
     */
    @Bean
    public UserDetailsService userDetailsService() {
        return username -> {
            throw new UsernameNotFoundException("Form/in-memory login is disabled; use JWT auth.");
        };
    }
}
