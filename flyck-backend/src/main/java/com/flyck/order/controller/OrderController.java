package com.flyck.order.controller;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.flyck.auth.security.AuthRateLimiter;
import com.flyck.order.dto.CheckoutRequest;
import com.flyck.order.dto.CustomerOrderResponse;
import com.flyck.order.dto.PaymentWebhookRequest;
import com.flyck.order.entity.Order;
import com.flyck.order.repository.OrderRepository;
import com.flyck.order.service.GstInvoiceService;
import com.flyck.order.service.OrderService;
import com.flyck.payment.dto.PaymentDtos.OnlinePaymentInitResponse;
import com.flyck.payment.dto.PaymentDtos.PaymentSummaryDto;
import com.flyck.payment.dto.PaymentDtos.VerifyRazorpayPaymentRequest;
import com.flyck.payment.service.PaymentService;
import com.flyck.realtime.service.OsrmRoutingService;
import com.flyck.realtime.service.OsrmRoutingService.StreetRouteResponse;
import com.flyck.store.entity.DarkStore;
import com.flyck.store.repository.DarkStoreRepository;
import com.google.gson.Gson;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;

@RestController
@RequestMapping("/api/v1/orders")
public class OrderController {

    private final OrderService orderService;
    private final OrderRepository orderRepo;
    private final DarkStoreRepository storeRepo;
    private final OsrmRoutingService osrmRoutingService;
    private final PaymentService paymentService;
    private final Environment environment;
    private final Gson gson = new Gson();

    @Value("${flyck.payment.webhook-secret:}")
    private String webhookSecret;

    @Value("${flyck.payment.webhook-max-skew-seconds:300}")
    private long webhookMaxSkewSeconds = 300;

    @Autowired(required = false)
    private AuthRateLimiter authRateLimiter;

    @Autowired(required = false)
    private GstInvoiceService gstInvoiceService;

    public OrderController(
            OrderService orderService,
            OrderRepository orderRepo,
            DarkStoreRepository storeRepo,
            OsrmRoutingService osrmRoutingService) {
        this(orderService, orderRepo, storeRepo, osrmRoutingService, null, null);
    }

    public OrderController(
            OrderService orderService,
            OrderRepository orderRepo,
            DarkStoreRepository storeRepo,
            OsrmRoutingService osrmRoutingService,
            Environment environment) {
        this(orderService, orderRepo, storeRepo, osrmRoutingService, null, environment);
    }

    @Autowired
    public OrderController(
            OrderService orderService,
            OrderRepository orderRepo,
            DarkStoreRepository storeRepo,
            OsrmRoutingService osrmRoutingService,
            PaymentService paymentService,
            Environment environment) {
        this.orderService = orderService;
        this.orderRepo = orderRepo;
        this.storeRepo = storeRepo;
        this.osrmRoutingService = osrmRoutingService;
        this.paymentService = paymentService;
        this.environment = environment;
    }

    @PostMapping("/checkout")
    public ResponseEntity<CustomerOrderResponse> checkout(
            @RequestAttribute("userId") Long customerId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody CheckoutRequest req) {
        if (authRateLimiter != null) {
            authRateLimiter.enforce("checkout", "user:" + customerId, 30, 60,
                    "Too many checkout attempts. Please wait and try again.");
        }
        return ResponseEntity.ok(CustomerOrderResponse.from(orderService.checkout(customerId, req, idempotencyKey)));
    }

    @PostMapping("/webhook/payment")
    public ResponseEntity<?> paymentWebhookRaw(
            @RequestHeader(value = "X-Webhook-Signature", required = false) String signature,
            @RequestHeader(value = "X-Webhook-Timestamp", required = false) String timestampHeader,
            @RequestHeader(value = "X-Webhook-Secret", required = false) String providedSecret,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody byte[] rawBody) {
        if (authRateLimiter != null) {
            authRateLimiter.enforce("payment-webhook", "legacy", 300, 60,
                    "Too many payment webhook deliveries. Retry shortly.");
        }
        if (webhookSecret == null || webhookSecret.isBlank()) {
            com.flyck.common.metrics.FlyckMetrics.paymentWebhookFailure();
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("error", "Webhook verification not configured"));
        }

        boolean verified = false;
        if (signature != null && !signature.isBlank() && timestampHeader != null && !timestampHeader.isBlank()) {
            long ts;
            try {
                ts = Long.parseLong(timestampHeader.trim());
            } catch (NumberFormatException ex) {
                com.flyck.common.metrics.FlyckMetrics.paymentWebhookFailure();
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                        .body(Map.of("error", "Invalid webhook timestamp"));
            }
            long skew = Math.abs(Instant.now().getEpochSecond() - ts);
            if (skew > webhookMaxSkewSeconds) {
                com.flyck.common.metrics.FlyckMetrics.paymentWebhookFailure();
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                        .body(Map.of("error", "Webhook timestamp outside allowed replay window"));
            }
            verified = verifyHmacSha256(webhookSecret, timestampHeader.trim(), rawBody, signature.trim());
        } else if (isDevOrTestProfile() && providedSecret != null) {
            verified = MessageDigest.isEqual(
                    webhookSecret.getBytes(StandardCharsets.UTF_8),
                    providedSecret.getBytes(StandardCharsets.UTF_8));
        }

        if (!verified) {
            com.flyck.common.metrics.FlyckMetrics.paymentWebhookFailure();
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("error", "Invalid webhook signature"));
        }

        PaymentWebhookRequest req;
        try {
            req = gson.fromJson(new String(rawBody, StandardCharsets.UTF_8), PaymentWebhookRequest.class);
        } catch (Exception ex) {
            com.flyck.common.metrics.FlyckMetrics.paymentWebhookFailure();
            return ResponseEntity.badRequest().body(Map.of("error", "Malformed webhook JSON payload"));
        }
        if (req == null || req.orderReference() == null || req.orderReference().isBlank()
                || req.transactionId() == null || req.transactionId().isBlank()
                || req.status() == null || req.status().isBlank()) {
            com.flyck.common.metrics.FlyckMetrics.paymentWebhookFailure();
            return ResponseEntity.badRequest().body(Map.of("error", "Missing required webhook fields"));
        }
        if (req.amount() == null || req.amount().signum() <= 0) {
            com.flyck.common.metrics.FlyckMetrics.paymentWebhookFailure();
            return ResponseEntity.badRequest()
                    .body(Map.of("error", "Settled payment amount must be positive"));
        }
        return ResponseEntity.ok(CustomerOrderResponse.from(orderService.processPaymentWebhook(req, idempotencyKey)));
    }

    /**
     * Convenience overload retained for direct controller unit tests.
     */
    public ResponseEntity<?> paymentWebhook(String providedSecret, String idempotencyKey, PaymentWebhookRequest req) {
        byte[] raw = gson.toJson(req).getBytes(StandardCharsets.UTF_8);
        return paymentWebhookRaw(null, null, providedSecret, idempotencyKey, raw);
    }

    @PostMapping("/{orderRef}/payment/initiate")
    public ResponseEntity<OnlinePaymentInitResponse> initiateOnlinePayment(
            @PathVariable String orderRef,
            @RequestAttribute("userId") Long customerId) {
        Order order = orderRepo.findByOrderReference(orderRef)
                .orElseThrow(() -> new IllegalArgumentException("Order not found: " + orderRef));
        if (!order.getCustomerId().equals(customerId)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        return ResponseEntity.ok(paymentService.initiateOnlinePayment(order));
    }

    @PostMapping("/{orderRef}/payment/verify")
    public ResponseEntity<CustomerOrderResponse> verifyOnlinePayment(
            @PathVariable String orderRef,
            @RequestAttribute("userId") Long customerId,
            @Valid @RequestBody VerifyRazorpayPaymentRequest req) {
        if (!orderRef.equals(req.orderReference())) {
            throw new IllegalArgumentException("Order reference mismatch");
        }
        return ResponseEntity.ok(CustomerOrderResponse.from(paymentService.verifyCheckoutCallback(customerId, req)));
    }

    @GetMapping("/payments/summary")
    public List<PaymentSummaryDto> getMyPaymentSummaries(@RequestAttribute("userId") Long customerId) {
        List<String> refs = orderService.getCustomerOrders(customerId).stream()
                .map(Order::getOrderReference)
                .toList();
        return paymentService.getPaymentSummaries(refs);
    }

    @PostMapping("/{orderRef}/switch-to-cod")
    public ResponseEntity<CustomerOrderResponse> switchToCod(
            @PathVariable String orderRef,
            @RequestAttribute("userId") Long customerId) {
        return ResponseEntity.ok(CustomerOrderResponse.from(orderService.switchToCod(orderRef, customerId)));
    }

    @GetMapping(value = "/{orderRef}/invoice.pdf", produces = MediaType.APPLICATION_PDF_VALUE)
    public ResponseEntity<byte[]> downloadInvoice(
            @PathVariable String orderRef,
            @RequestAttribute("userId") Long userId,
            @RequestAttribute("role") String role) {
        if (gstInvoiceService == null) {
            throw new IllegalStateException("Invoice rendering is not available");
        }
        byte[] pdf = gstInvoiceService.renderDeliveredInvoice(orderRef, userId, role);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"Flyck-" + orderRef + ".pdf\"")
                .contentType(MediaType.APPLICATION_PDF)
                .body(pdf);
    }

    @PostMapping("/{orderRef}/cancel")
    public ResponseEntity<CustomerOrderResponse> cancelOrder(
            @PathVariable String orderRef,
            @RequestAttribute("userId") Long customerId,
            @RequestParam(required = false) @Size(max = 250) String reason) {
        return ResponseEntity.ok(CustomerOrderResponse.from(orderService.cancelOrderByCustomer(orderRef, customerId, reason)));
    }

    @PostMapping("/{orderRef}/rate")
    public ResponseEntity<CustomerOrderResponse> rateOrder(
            @PathVariable String orderRef,
            @RequestAttribute("userId") Long customerId,
            @RequestParam @Min(1) @Max(5) int rating,
            @RequestParam(required = false) @Size(max = 500) String comment) {
        return ResponseEntity.ok(CustomerOrderResponse.from(orderService.rateDeliveredOrder(orderRef, customerId, rating, comment)));
    }

    @GetMapping
    public List<CustomerOrderResponse> getMyOrders(@RequestAttribute("userId") Long customerId) {
        return orderService.getCustomerOrders(customerId).stream().map(CustomerOrderResponse::from).toList();
    }

    @GetMapping("/{orderRef}/route")
    public ResponseEntity<StreetRouteResponse> getOrderStreetRoute(
            @PathVariable String orderRef,
            @RequestAttribute("userId") Long userId,
            @RequestAttribute("role") String role) {
        Order order = orderRepo.findByOrderReference(orderRef)
                .orElseThrow(() -> new IllegalArgumentException("Order not found: " + orderRef));
        boolean authorized = "ADMIN".equals(role)
                || userId.equals(order.getCustomerId())
                || userId.equals(order.getRiderId());
        if (!authorized) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        DarkStore store = storeRepo.findById(order.getStoreId())
                .orElseThrow(() -> new IllegalArgumentException("Store not found"));
        return ResponseEntity.ok(osrmRoutingService.computeRoute(
                store.getLatitude(), store.getLongitude(),
                order.getDeliveryLat(), order.getDeliveryLng()
        ));
    }

    public static String computeHmacSha256Hex(String secret, String timestamp, byte[] rawBody) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update((timestamp + ".").getBytes(StandardCharsets.UTF_8));
            byte[] digest = mac.doFinal(rawBody);
            return HexFormat.of().formatHex(digest);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to compute webhook HMAC", ex);
        }
    }

    private boolean verifyHmacSha256(String secret, String timestamp, byte[] rawBody, String providedSig) {
        String cleanSig = providedSig.startsWith("sha256=") ? providedSig.substring(7) : providedSig;
        String expectedHex = computeHmacSha256Hex(secret, timestamp, rawBody);
        return MessageDigest.isEqual(
                expectedHex.getBytes(StandardCharsets.UTF_8),
                cleanSig.toLowerCase().getBytes(StandardCharsets.UTF_8));
    }

    private boolean isDevOrTestProfile() {
        return environment != null && environment.acceptsProfiles(Profiles.of("dev", "test"));
    }
}
