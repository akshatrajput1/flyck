package com.flyck.payment.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Component
@RequiredArgsConstructor
@Getter
@Slf4j
public class RazorpayConfig {

    private final Environment environment;

    @Value("${flyck.payments.provider:razorpay}")
    private String provider;

    @Value("${flyck.payments.razorpay.key-id:}")
    private String keyId;

    @Value("${flyck.payments.razorpay.key-secret:}")
    private String keySecret;

    @Value("${flyck.payments.razorpay.webhook-secret:}")
    private String webhookSecret;

    @Value("${flyck.payments.razorpay.base-url:https://api.razorpay.com}")
    private String baseUrl;

    public boolean isRazorpayEnabled() {
        return "razorpay".equalsIgnoreCase(provider)
                && keyId != null && !keyId.isBlank()
                && keySecret != null && !keySecret.isBlank();
    }

    @PostConstruct
    void validateConfig() {
        boolean isProd = environment.acceptsProfiles(Profiles.of("prod", "production"));
        boolean wantsRazorpay = "razorpay".equalsIgnoreCase(provider);
        boolean missingKeys = keyId == null || keyId.isBlank()
                || keySecret == null || keySecret.isBlank()
                || webhookSecret == null || webhookSecret.isBlank();

        if (wantsRazorpay && missingKeys) {
            if (isProd) {
                throw new IllegalStateException(
                        "Refusing to start in prod: FLYCK_PAYMENTS_PROVIDER=razorpay requires "
                        + "RAZORPAY_KEY_ID, RAZORPAY_KEY_SECRET, and RAZORPAY_WEBHOOK_SECRET.");
            }
            log.warn("Razorpay keys not configured (FLYCK_PAYMENTS_PROVIDER={}). "
                    + "Online Razorpay checkout is disabled in local dev; COD checkout remains fully active.", provider);
        }
    }
}
