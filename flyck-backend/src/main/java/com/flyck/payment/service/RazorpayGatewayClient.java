package com.flyck.payment.service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.stereotype.Service;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Lightweight, zero-dependency Java 21 client for Razorpay REST API v1.
 * Avoids pulling legacy OkHttp/org.json transitive dependencies into Spring Boot 4.2.0.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class RazorpayGatewayClient {

    private final RazorpayConfig config;
    private final Gson gson = new Gson();
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    public record GatewayOrderResult(String razorpayOrderId, long amountPaise, String currency, String status) {}

    public record GatewayPaymentStatus(String paymentId, String status, String method, long amountPaise, String errorDescription) {}

    public record GatewayRefundResult(String refundId, String status, long amountPaise) {}

    public GatewayOrderResult createOrder(long amountPaise, String currency, String receipt, Map<String, String> notes) {
        if (!config.isRazorpayEnabled()) {
            throw new IllegalStateException("Razorpay is not configured. Please switch to Cash on Delivery (COD).");
        }
        JsonObject body = new JsonObject();
        body.addProperty("amount", amountPaise);
        body.addProperty("currency", currency);
        body.addProperty("receipt", receipt);
        if (notes != null && !notes.isEmpty()) {
            JsonObject notesObj = new JsonObject();
            notes.forEach(notesObj::addProperty);
            body.add("notes", notesObj);
        }

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(trimSlash(config.getBaseUrl()) + "/v1/orders"))
                .timeout(Duration.ofSeconds(15))
                .header("Authorization", basicAuthHeader())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(gson.toJson(body), StandardCharsets.UTF_8))
                .build();

        JsonObject json = sendAndParse(request, "create Razorpay order");
        return new GatewayOrderResult(
                json.get("id").getAsString(),
                json.get("amount").getAsLong(),
                json.get("currency").getAsString(),
                json.has("status") ? json.get("status").getAsString() : "created"
        );
    }

    public List<GatewayPaymentStatus> fetchOrderPayments(String razorpayOrderId) {
        if (!config.isRazorpayEnabled()) {
            return List.of();
        }
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(trimSlash(config.getBaseUrl()) + "/v1/orders/" + razorpayOrderId + "/payments"))
                .timeout(Duration.ofSeconds(15))
                .header("Authorization", basicAuthHeader())
                .GET()
                .build();

        JsonObject json = sendAndParse(request, "fetch Razorpay order payments");
        JsonArray items = json.has("items") ? json.getAsJsonArray("items") : new JsonArray();
        List<GatewayPaymentStatus> result = new java.util.ArrayList<>();
        for (JsonElement el : items) {
            JsonObject obj = el.getAsJsonObject();
            result.add(new GatewayPaymentStatus(
                    obj.get("id").getAsString(),
                    obj.has("status") ? obj.get("status").getAsString() : "",
                    obj.has("method") && !obj.get("method").isJsonNull() ? obj.get("method").getAsString() : null,
                    obj.has("amount") ? obj.get("amount").getAsLong() : 0L,
                    obj.has("error_description") && !obj.get("error_description").isJsonNull()
                            ? obj.get("error_description").getAsString()
                            : null
            ));
        }
        return result;
    }

    public GatewayRefundResult createRefund(String paymentId, long amountPaise, String idempotencyKey, String reason) {
        if (!config.isRazorpayEnabled()) {
            throw new IllegalStateException("Razorpay is not configured for automated refunds");
        }
        JsonObject body = new JsonObject();
        body.addProperty("amount", amountPaise);
        if (reason != null && !reason.isBlank()) {
            JsonObject notes = new JsonObject();
            notes.addProperty("reason", reason);
            body.add("notes", notes);
        }

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(trimSlash(config.getBaseUrl()) + "/v1/payments/" + paymentId + "/refund"))
                .timeout(Duration.ofSeconds(15))
                .header("Authorization", basicAuthHeader())
                .header("Content-Type", "application/json")
                .header("X-Refund-Idempotency", idempotencyKey)
                .POST(HttpRequest.BodyPublishers.ofString(gson.toJson(body), StandardCharsets.UTF_8))
                .build();

        JsonObject json = sendAndParse(request, "initiate Razorpay refund");
        return new GatewayRefundResult(
                json.get("id").getAsString(),
                json.has("status") ? json.get("status").getAsString() : "pending",
                json.has("amount") ? json.get("amount").getAsLong() : amountPaise
        );
    }

    /**
     * Constant-time verification of Checkout callback signature:
     * HMAC-SHA256(razorpayOrderId + "|" + razorpayPaymentId, keySecret)
     */
    public boolean verifyCheckoutSignature(String razorpayOrderId, String razorpayPaymentId, String providedSignature) {
        return verifyCheckoutSignature(razorpayOrderId, razorpayPaymentId, providedSignature, config.getKeySecret());
    }

    public static boolean verifyCheckoutSignature(
            String razorpayOrderId, String razorpayPaymentId, String providedSignature, String secret) {
        if (razorpayOrderId == null || razorpayPaymentId == null || providedSignature == null
                || secret == null || secret.isBlank()) {
            return false;
        }
        String payload = razorpayOrderId + "|" + razorpayPaymentId;
        String expected = computeHmacSha256Hex(secret, payload.getBytes(StandardCharsets.UTF_8));
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                providedSignature.trim().toLowerCase().getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Constant-time verification of raw-body Razorpay webhook signature:
     * HMAC-SHA256(rawBodyBytes, webhookSecret)
     */
    public boolean verifyWebhookSignature(byte[] rawBody, String providedSignature) {
        return verifyWebhookSignature(rawBody, providedSignature, config.getWebhookSecret());
    }

    public static boolean verifyWebhookSignature(byte[] rawBody, String providedSignature, String webhookSecret) {
        if (rawBody == null || rawBody.length == 0 || providedSignature == null
                || webhookSecret == null || webhookSecret.isBlank()) {
            return false;
        }
        String expected = computeHmacSha256Hex(webhookSecret, rawBody);
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                providedSignature.trim().toLowerCase().getBytes(StandardCharsets.UTF_8));
    }

    public static String computeHmacSha256Hex(String secret, byte[] payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(payload));
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to compute HMAC-SHA256", ex);
        }
    }

    private JsonObject sendAndParse(HttpRequest request, String action) {
        try {
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                log.error("Razorpay API error during {} (HTTP {}): {}", action, response.statusCode(), response.body());
                throw new IllegalStateException("Payment gateway error during " + action + " (HTTP " + response.statusCode() + ")");
            }
            return gson.fromJson(response.body(), JsonObject.class);
        } catch (IllegalStateException ex) {
            throw ex;
        } catch (Exception ex) {
            log.error("Razorpay network error during {}: {}", action, ex.getMessage());
            throw new IllegalStateException("Unable to reach payment gateway to " + action);
        }
    }

    private String basicAuthHeader() {
        String creds = config.getKeyId() + ":" + config.getKeySecret();
        return "Basic " + Base64.getEncoder().encodeToString(creds.getBytes(StandardCharsets.UTF_8));
    }

    private String trimSlash(String url) {
        if (url == null || url.isBlank()) return "https://api.razorpay.com";
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }
}
