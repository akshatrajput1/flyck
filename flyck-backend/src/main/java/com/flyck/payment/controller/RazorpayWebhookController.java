package com.flyck.payment.controller;

import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.flyck.auth.security.AuthRateLimiter;
import com.flyck.payment.service.PaymentService;
import com.flyck.payment.service.PaymentService.WebhookOutcome;

import lombok.RequiredArgsConstructor;

/**
 * Raw-body Razorpay webhook endpoint. Narrowly excluded from session auth/CSRF in SecurityConfig;
 * authenticated exclusively via constant-time HMAC-SHA256 verification of X-Razorpay-Signature.
 */
@RestController
@RequestMapping("/api/v1/webhooks/razorpay")
@RequiredArgsConstructor
public class RazorpayWebhookController {

    private final PaymentService paymentService;
    private final AuthRateLimiter authRateLimiter;

    @PostMapping
    public ResponseEntity<Map<String, String>> receiveWebhook(
            @RequestHeader(value = "X-Razorpay-Signature", required = false) String signature,
            @RequestHeader(value = "x-razorpay-event-id", required = false) String eventId,
            @RequestBody byte[] rawBody) {
        authRateLimiter.enforce("razorpay-webhook", "razorpay", 300, 60,
                "Too many Razorpay webhook deliveries. Retry shortly.");
        WebhookOutcome outcome = paymentService.handleRawWebhook(eventId, signature, rawBody);
        return ResponseEntity.status(outcome.statusCode())
                .body(Map.of("status", outcome.status(), "message", outcome.message()));
    }
}
