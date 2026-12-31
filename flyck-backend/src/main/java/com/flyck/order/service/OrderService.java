package com.flyck.order.service;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.geo.Circle;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.GeoResults;
import org.springframework.data.geo.Metrics;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.flyck.auth.entity.RiderProfile;
import com.flyck.auth.entity.User;
import com.flyck.auth.repository.RiderProfileRepository;
import com.flyck.auth.repository.UserRepository;
import com.flyck.auth.security.AuthRateLimiter;
import com.flyck.auth.security.AuthRateLimiter.Decision;
import com.flyck.cart.dto.BillPreviewDto;
import com.flyck.cart.dto.CartQuote;
import com.flyck.cart.dto.CartQuote.QuotedItem;
import com.flyck.cart.entity.CartItem;
import com.flyck.cart.repository.CartItemRepository;
import com.flyck.cart.service.PricingEngineService;
import com.flyck.cart.service.PricingService;
import com.flyck.catalog.entity.Product;
import com.flyck.catalog.repository.ProductRepository;
import com.flyck.common.exception.RateLimitExceededException;
import com.flyck.common.tx.AfterCommit;
import com.flyck.inventory.dto.ReserveRequest;
import com.flyck.inventory.entity.InventoryBatch;
import com.flyck.inventory.repository.InventoryBatchRepository;
import com.flyck.inventory.service.InventoryService;
import com.flyck.notification.FlyckMailService;
import com.flyck.order.dto.CheckoutRequest;
import com.flyck.order.dto.PaymentWebhookRequest;
import com.flyck.order.dto.PickerManifestDto;
import com.flyck.order.dto.PickerManifestItemDto;
import com.flyck.order.entity.Order;
import com.flyck.order.entity.Order.OrderStatus;
import com.flyck.order.entity.Order.PaymentMethod;
import com.flyck.order.entity.Order.PaymentStatus;
import com.flyck.order.entity.OrderItem;
import com.flyck.order.entity.OrderItem.PickItemStatus;
import com.flyck.order.entity.ProcessedWebhookEvent;
import com.flyck.order.repository.OrderRepository;
import com.flyck.order.repository.ProcessedWebhookEventRepository;
import com.flyck.payment.entity.PaymentRefund;
import com.flyck.payment.service.PaymentService;
import com.flyck.realtime.service.OrderEventPublisher;
import com.flyck.sharedcart.SharedCartCheckoutGuard;
import com.flyck.storage.MediaStorageService;
import com.flyck.store.dto.StoreCatalogItemDto;
import com.flyck.store.entity.DarkStore;
import com.flyck.store.repository.DarkStoreRepository;
import com.flyck.store.service.GeofencingService;
import com.flyck.store.service.StoreCatalogService;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Service
@RequiredArgsConstructor
@Slf4j
public class OrderService {

    private static final SecureRandom OTP_RANDOM = new SecureRandom();
    private static final String RIDERS_GEO_KEY = "riders:geo";
    private static final String WEBHOOK_IDEMP_PREFIX = "webhook:idemp:";
    private static final String CHECKOUT_IDEMP_PREFIX = "checkout:idemp:";
    private static final String CHECKOUT_IDEMP_PENDING = "__PENDING__";
    private static final Duration CHECKOUT_IDEMP_TTL = Duration.ofMinutes(15);

    private final OrderRepository orderRepo;
    private final ProcessedWebhookEventRepository webhookEventRepo;
    private final CartItemRepository cartRepo;
    private final ProductRepository productRepo;
    private final DarkStoreRepository storeRepo;
    private final RiderProfileRepository riderRepo;
    private final StoreCatalogService storeCatalogService;
    private final GeofencingService geofencingService;
    private final InventoryService inventoryService;
    private final InventoryBatchRepository batchRepo;
    private final OrderEventPublisher eventPublisher;
    private final PricingService pricingService;
    private final PricingEngineService pricingEngineService;
    private final MediaStorageService mediaStorageService;
    private final PaymentService paymentService;
    private final StringRedisTemplate redisTemplate;
    private final Environment environment;
    private final AuthRateLimiter authRateLimiter;
    private final TransactionTemplate requiresNewTransactionTemplate;
    private final UserRepository userRepository;
    private final FlyckMailService flyckMailService;

    @Transactional
    public Order checkout(Long customerId, CheckoutRequest req) {
        return checkout(customerId, req, null);
    }

    @Transactional
    public Order checkout(Long customerId, CheckoutRequest req, String idempotencyKey) {
        String idempKey = null;
        AtomicReference<String> idempOrderRef = null;
        boolean idempSyncRegistered = false;
        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            String key = CHECKOUT_IDEMP_PREFIX + customerId + ":" + idempotencyKey.trim();
            for (int attempt = 0; attempt < 2 && idempKey == null; attempt++) {
                Boolean claimed = redisTemplate.opsForValue()
                        .setIfAbsent(key, CHECKOUT_IDEMP_PENDING, CHECKOUT_IDEMP_TTL);
                if (Boolean.TRUE.equals(claimed)) {
                    idempKey = key;
                    idempOrderRef = new AtomicReference<>();
                    break;
                }
                String existing = redisTemplate.opsForValue().get(key);
                if (existing == null || existing.isBlank()) {
                    continue;
                }
                if (CHECKOUT_IDEMP_PENDING.equals(existing)) {
                    throw new IllegalStateException("A checkout with this Idempotency-Key is already in progress; retry shortly");
                }
                Optional<Order> existingOrder = orderRepo.findByOrderReference(existing);
                if (existingOrder.isPresent()) {
                    return existingOrder.get();
                }
                // Stale mapping to a missing order; clear and re-claim.
                redisTemplate.delete(key);
            }
            if (idempKey == null) {
                throw new IllegalStateException("Unable to claim checkout idempotency key; retry shortly");
            }
            final String claimedKey = idempKey;
            final AtomicReference<String> claimedRef = idempOrderRef;
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                idempSyncRegistered = true;
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        try {
                            String orderRef = claimedRef.get();
                            if (orderRef != null && !orderRef.isBlank()) {
                                redisTemplate.opsForValue().set(claimedKey, orderRef, CHECKOUT_IDEMP_TTL);
                            } else {
                                redisTemplate.delete(claimedKey);
                            }
                        } catch (Exception ex) {
                            log.warn("Failed to finalize checkout idempotency key {}: {}", claimedKey, ex.getMessage());
                        }
                    }

                    @Override
                    public void afterCompletion(int status) {
                        if (status != TransactionSynchronization.STATUS_COMMITTED) {
                            try {
                                redisTemplate.delete(claimedKey);
                            } catch (Exception ex) {
                                log.debug("Failed to release checkout idempotency key {} on rollback: {}", claimedKey, ex.getMessage());
                            }
                        }
                    }
                });
            }
        }

        CartQuote lockedQuote = null;
        if (req.quoteId() != null && !req.quoteId().isBlank()) {
            lockedQuote = pricingEngineService.validateAndConsumeQuote(req.quoteId(), customerId);
        }

        List<CartItem> cartItems = cartRepo.findByUserId(customerId);
        if (lockedQuote == null && cartItems.isEmpty()) {
            throw new IllegalStateException("Your cart is empty");
        }

        Long storeId = lockedQuote != null ? lockedQuote.storeId() : cartItems.get(0).getStoreId();
        if (lockedQuote == null) {
            boolean mixedStores = cartItems.stream().anyMatch(item -> !storeId.equals(item.getStoreId()));
            if (mixedStores) {
                throw new IllegalStateException("Cart contains items from multiple dark stores");
            }
        }

        DarkStore store = storeRepo.findById(storeId)
                .orElseThrow(() -> new IllegalArgumentException("Dark store not found"));
        if (Boolean.FALSE.equals(store.getOpen())) {
            throw new IllegalStateException("This dark store is currently closed");
        }

        double distance = storeCatalogService.calculateDistanceKm(
                req.deliveryLat(), req.deliveryLng(), store.getLatitude(), store.getLongitude());
        boolean inPolygon = geofencingService.isPinInsideStorePolygon(store, req.deliveryLat(), req.deliveryLng());
        if (!inPolygon && distance > store.getServiceRadiusKm()) {
            throw new IllegalStateException("Delivery pin is outside this store's geofenced service area");
        }

        String orderRef = "ORD-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        String otp = String.format("%04d", OTP_RANDOM.nextInt(10_000));

        Order order;
        List<ReserveRequest> reserveRequests = new ArrayList<>();
        List<OrderItem> builtItems = new ArrayList<>();

        if (lockedQuote != null) {
            order = Order.builder()
                    .orderReference(orderRef)
                    .customerId(customerId)
                    .storeId(storeId)
                    .quoteId(lockedQuote.quoteId())
                    .deliveryAddress(req.deliveryAddress())
                    .deliveryLat(req.deliveryLat())
                    .deliveryLng(req.deliveryLng())
                    .itemTotal(lockedQuote.itemTotal())
                    .taxIncludedAmount(lockedQuote.taxIncludedAmount())
                    .mrpSavings(lockedQuote.mrpSavings())
                    .deliveryFee(lockedQuote.deliveryFee())
                    .handlingFee(lockedQuote.handlingFee())
                    .smallCartFee(lockedQuote.smallCartFee())
                    .surgeFee(lockedQuote.surgeFee())
                    .riderTip(lockedQuote.riderTip())
                    .discountAmount(lockedQuote.discountAmount())
                    .couponCode(lockedQuote.appliedCoupon())
                    .deliveryInstructions(req.deliveryInstructions())
                    .paymentMethod(req.paymentMethod())
                    .paymentStatus(PaymentStatus.PENDING)
                    .status(OrderStatus.PAYMENT_PENDING)
                    .deliveryOtp(otp)
                    .totalAmount(lockedQuote.grandTotal())
                    .build();

            for (QuotedItem qi : lockedQuote.items()) {
                reserveRequests.add(new ReserveRequest(orderRef, storeId, qi.sku(), qi.quantity(), qi.batchId()));
                builtItems.add(OrderItem.builder()
                        .sku(qi.sku())
                        .productName(qi.productName())
                        .unit(qi.unit())
                        .quantity(qi.quantity())
                        .unitPrice(qi.unitPrice())
                        .lineTotal(qi.lineTotal())
                        .batchId(qi.batchId())
                        .freshnessTag(qi.freshnessTag())
                        .build());
            }
        } else {
            List<CartItem> sortedItems = cartItems.stream()
                    .sorted(Comparator.comparing(CartItem::getSku))
                    .toList();

            BillPreviewDto bill = pricingService.calculateBill(sortedItems, req.couponCode(), req.riderTip());
            if (req.couponCode() != null && !req.couponCode().isBlank() && bill.appliedCoupon() == null) {
                throw new IllegalArgumentException(bill.couponMessage() != null ? bill.couponMessage() : "Invalid coupon");
            }

            Set<String> skus = sortedItems.stream().map(CartItem::getSku).collect(Collectors.toSet());
            Map<String, Product> productsBySku = productRepo.findBySkuIn(skus).stream()
                    .collect(Collectors.toMap(Product::getSku, Function.identity()));

            order = Order.builder()
                    .orderReference(orderRef)
                    .customerId(customerId)
                    .storeId(storeId)
                    .deliveryAddress(req.deliveryAddress())
                    .deliveryLat(req.deliveryLat())
                    .deliveryLng(req.deliveryLng())
                    .itemTotal(bill.itemTotal())
                    .taxIncludedAmount(bill.taxIncludedAmount())
                    .mrpSavings(bill.mrpSavings())
                    .deliveryFee(bill.deliveryFee())
                    .handlingFee(bill.handlingFee())
                    .smallCartFee(bill.smallCartFee())
                    .surgeFee(bill.surgeFee())
                    .riderTip(bill.riderTip())
                    .discountAmount(bill.discountAmount())
                    .couponCode(bill.appliedCoupon())
                    .deliveryInstructions(req.deliveryInstructions())
                    .paymentMethod(req.paymentMethod())
                    .paymentStatus(PaymentStatus.PENDING)
                    .status(OrderStatus.PAYMENT_PENDING)
                    .deliveryOtp(otp)
                    .totalAmount(bill.grandTotal())
                    .build();

            for (CartItem cartItem : sortedItems) {
                Product product = productsBySku.get(cartItem.getSku());
                if (product == null) {
                    throw new IllegalArgumentException("Product not found: " + cartItem.getSku());
                }
                reserveRequests.add(new ReserveRequest(
                        orderRef, storeId, cartItem.getSku(), cartItem.getQuantity(), cartItem.getBatchId()));
                BigDecimal unitPrice = pricingService.effectiveUnitPrice(
                        product, storeId, cartItem.getSku(), cartItem.getBatchId());
                BigDecimal lineTotal = unitPrice.multiply(BigDecimal.valueOf(cartItem.getQuantity()));
                builtItems.add(OrderItem.builder()
                        .sku(product.getSku())
                        .productName(product.getName())
                        .unit(product.getUnit())
                        .quantity(cartItem.getQuantity())
                        .unitPrice(unitPrice)
                        .lineTotal(lineTotal)
                        .batchId(cartItem.getBatchId())
                        .freshnessTag(cartItem.getFreshnessTag())
                        .build());
            }
        }

        List<String> reservedSkus = new ArrayList<>();
        try {
            for (int i = 0; i < reserveRequests.size(); i++) {
                ReserveRequest rr = reserveRequests.get(i);
                inventoryService.reserveStock(rr);
                reservedSkus.add(rr.sku());
                order.addItem(builtItems.get(i));
            }

            if (req.paymentMethod() == PaymentMethod.COD) {
                inventoryService.confirmOrder(orderRef);
                order.setStatus(OrderStatus.PLACED);
            }
        } catch (RuntimeException ex) {
            for (String sku : reservedSkus) {
                inventoryService.rollbackRedisHold(orderRef, storeId, sku);
            }
            throw ex;
        }

        Order savedOrder = orderRepo.save(order);
        cartRepo.deleteByUserId(customerId);
        if (lockedQuote != null) {
            pricingEngineService.releaseQuoteLocks(lockedQuote);
        }

        if (idempKey != null) {
            idempOrderRef.set(savedOrder.getOrderReference());
            if (!idempSyncRegistered) {
                redisTemplate.opsForValue().set(
                        idempKey,
                        savedOrder.getOrderReference(),
                        CHECKOUT_IDEMP_TTL
                );
            }
        }

        if (savedOrder.getStatus() == OrderStatus.PLACED) {
            eventPublisher.publishOrderUpdate(savedOrder);
            AfterCommit.run(() -> emailOrderConfirmed(savedOrder));
        }
        return savedOrder;
    }

    @Transactional
    public Order checkoutFromSharedCartQuote(Long hostCustomerId, CartQuote lockedQuote, CheckoutRequest req) {
        SharedCartCheckoutGuard.rejectSyntheticPaidCheckoutInProd(environment);
        Long storeId = lockedQuote.storeId();
        DarkStore store = storeRepo.findById(storeId)
                .orElseThrow(() -> new IllegalArgumentException("Dark store not found"));
        if (Boolean.FALSE.equals(store.getOpen())) {
            throw new IllegalStateException("This dark store is currently closed");
        }
        double distance = storeCatalogService.calculateDistanceKm(
                req.deliveryLat(), req.deliveryLng(), store.getLatitude(), store.getLongitude());
        boolean inPolygon = geofencingService.isPinInsideStorePolygon(store, req.deliveryLat(), req.deliveryLng());
        if (!inPolygon && distance > store.getServiceRadiusKm()) {
            throw new IllegalStateException("Delivery pin is outside this store's geofenced service area");
        }

        String orderRef = "ORD-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        String otp = String.format("%04d", OTP_RANDOM.nextInt(10_000));

        Order order = Order.builder()
                .orderReference(orderRef)
                .customerId(hostCustomerId)
                .storeId(storeId)
                .quoteId(lockedQuote.quoteId())
                .deliveryAddress(req.deliveryAddress())
                .deliveryLat(req.deliveryLat())
                .deliveryLng(req.deliveryLng())
                .itemTotal(lockedQuote.itemTotal())
                .taxIncludedAmount(lockedQuote.taxIncludedAmount())
                .mrpSavings(lockedQuote.mrpSavings())
                .deliveryFee(lockedQuote.deliveryFee())
                .handlingFee(lockedQuote.handlingFee())
                .smallCartFee(lockedQuote.smallCartFee())
                .surgeFee(lockedQuote.surgeFee())
                .riderTip(lockedQuote.riderTip())
                .discountAmount(lockedQuote.discountAmount())
                .couponCode(lockedQuote.appliedCoupon())
                .deliveryInstructions(req.deliveryInstructions())
                .paymentMethod(PaymentMethod.ONLINE)
                .paymentStatus(PaymentStatus.PAID)
                .paymentTransactionId("SPLIT-" + lockedQuote.quoteId())
                .status(OrderStatus.PLACED)
                .deliveryOtp(otp)
                .totalAmount(lockedQuote.grandTotal())
                .build();

        List<String> reservedSkus = new ArrayList<>();
        try {
            for (QuotedItem qi : lockedQuote.items()) {
                inventoryService.reserveStock(new ReserveRequest(orderRef, storeId, qi.sku(), qi.quantity(), qi.batchId()));
                reservedSkus.add(qi.sku());
                order.addItem(OrderItem.builder()
                        .sku(qi.sku())
                        .productName(qi.productName())
                        .unit(qi.unit())
                        .quantity(qi.quantity())
                        .unitPrice(qi.unitPrice())
                        .lineTotal(qi.lineTotal())
                        .batchId(qi.batchId())
                        .freshnessTag(qi.freshnessTag())
                        .build());
            }
            inventoryService.confirmOrder(orderRef);
        } catch (RuntimeException ex) {
            for (String sku : reservedSkus) {
                inventoryService.rollbackRedisHold(orderRef, storeId, sku);
            }
            throw ex;
        }

        Order savedOrder = orderRepo.save(order);
        pricingEngineService.releaseQuoteLocks(lockedQuote);
        eventPublisher.publishOrderUpdate(savedOrder);
        AfterCommit.run(() -> emailOrderConfirmed(savedOrder));
        return savedOrder;
    }

    public Order cancelOrderByCustomer(String orderRef, Long customerId, String reason) {
        String cancelReason = (reason != null && !reason.isBlank()) ? reason : "Cancelled by customer";
        return cancelOrderUnified(orderRef, cancelReason, customerId, true);
    }

    /**
     * Cancels an order in a short transaction, then calls Razorpay only after that transaction commits.
     */
    public Order cancelOrderUnified(String orderRef, String reason) {
        return cancelOrderUnified(orderRef, reason, null, false);
    }

    private Order cancelOrderUnified(String orderRef, String reason, Long customerId, boolean customerCancel) {
        Long refundId = requiresNewTransactionTemplate.execute(status -> {
            Order order = orderRepo.lockByOrderReference(orderRef)
                    .orElseThrow(() -> new IllegalArgumentException("Order not found: " + orderRef));
            if (customerId != null && !order.getCustomerId().equals(customerId)) {
                throw new AccessDeniedException("Order does not belong to you");
            }
            if (order.getStatus() == OrderStatus.CANCELLED) {
                return null;
            }
            if (customerCancel
                    && order.getStatus() != OrderStatus.PAYMENT_PENDING
                    && order.getStatus() != OrderStatus.PLACED) {
                throw new IllegalStateException(
                        "Order cannot be cancelled once picking has started (" + order.getStatus() + ")");
            }
            return applyCancellation(order, reason);
        });
        dispatchRefundQuietly(refundId);
        return orderRepo.findByOrderReference(orderRef)
                .orElseThrow(() -> new IllegalArgumentException("Order not found: " + orderRef));
    }

    public Order switchToCod(String orderRef, Long customerId) {
        try {
            Order switched = requiresNewTransactionTemplate.execute(status -> {
                Order order = orderRepo.lockByOrderReference(orderRef)
                        .orElseThrow(() -> new IllegalArgumentException("Order not found: " + orderRef));
                if (!order.getCustomerId().equals(customerId)) {
                    throw new AccessDeniedException("Order does not belong to you");
                }
                if (order.getStatus() != OrderStatus.PAYMENT_PENDING) {
                    throw new IllegalStateException(
                            "Only a payment-pending order can switch to cash on delivery. Current status: " + order.getStatus());
                }
                paymentService.assertCodSwitchAllowed(orderRef);
                if (!inventoryService.hasUnexpiredCheckoutHold(orderRef)) {
                    throw new CheckoutHoldExpiredException(orderRef);
                }
                inventoryService.confirmOrder(orderRef);
                paymentService.abandonCreatedCheckoutTransactions(orderRef);
                order.setPaymentMethod(PaymentMethod.COD);
                order.setStatus(OrderStatus.PLACED);
                Order saved = orderRepo.save(order);
                eventPublisher.publishOrderUpdate(saved);
                return saved;
            });
            emailOrderConfirmed(switched);
            return switched;
        } catch (CheckoutHoldExpiredException ex) {
            cancelOrderUnified(orderRef, "Checkout hold expired before switching to cash on delivery");
            throw new IllegalStateException(
                    "Checkout hold expired. The pending order was cancelled and reserved stock was released. Place a new order.");
        }
    }

    /**
     * Re-reads the order under a lock. A switch to COD that already committed is left alone.
     * Captured gateway payments are confirmed only while the order is still PAYMENT_PENDING.
     */
    public void resolveStalePaymentPending(
            String orderRef,
            boolean capturedAtGateway,
            String gatewayOrderId,
            String gatewayPaymentId,
            long amountPaise,
            String method) {
        Long refundId = requiresNewTransactionTemplate.execute(status -> {
            Order order = orderRepo.lockByOrderReference(orderRef)
                    .orElseThrow(() -> new IllegalArgumentException("Order not found: " + orderRef));
            if (order.getStatus() != OrderStatus.PAYMENT_PENDING) {
                log.info("Reconciliation left {} unchanged because status is {}", orderRef, order.getStatus());
                return null;
            }
            if (capturedAtGateway) {
                paymentService.confirmCapturedPayment(
                        orderRef, gatewayOrderId, gatewayPaymentId, amountPaise, method);
                return null;
            }
            return applyCancellation(order, "Unpaid order expired after 5-minute checkout window");
        });
        dispatchRefundQuietly(refundId);
    }

    @Transactional
    public Order regenerateDeliveryOtp(String orderRef, Long actorId, boolean admin) {
        Order order = orderRepo.lockByOrderReference(orderRef)
                .orElseThrow(() -> new IllegalArgumentException("Order not found: " + orderRef));
        if (!admin && (order.getRiderId() == null || !order.getRiderId().equals(actorId))) {
            throw new AccessDeniedException("Only the assigned rider or an admin can regenerate the delivery OTP");
        }
        if (order.getStatus() != OrderStatus.PACKED && order.getStatus() != OrderStatus.OUT_FOR_DELIVERY) {
            throw new IllegalStateException("OTP can only be regenerated while the order is packed or out for delivery");
        }
        String otp = String.format("%04d", OTP_RANDOM.nextInt(10_000));
        order.setDeliveryOtp(otp);
        order.setOtpFailedAttempts(0);
        order.setOtpLockedUntil(null);
        authRateLimiter.clearDeliveryOtp(orderRef);
        Order saved = orderRepo.save(order);
        AfterCommit.run(() -> emailDeliveryOtp(saved));
        return saved;
    }

    private Long applyCancellation(Order order, String reason) {
        String cancelReason = (reason != null && !reason.isBlank()) ? reason : "Order cancelled";
        if (order.getStatus() == OrderStatus.PAYMENT_PENDING) {
            inventoryService.releaseOrderReservations(order.getOrderReference(), cancelReason);
        } else {
            inventoryService.restockCancelledConfirmedOrder(order.getOrderReference(), cancelReason);
        }

        Long refundId = null;
        if (order.getPaymentStatus() == PaymentStatus.PAID) {
            PaymentRefund refund = paymentService.stageRefundForOrder(order, cancelReason);
            if (refund != null && refund.getId() != null
                    && refund.getStatus() == PaymentRefund.RefundStatus.PENDING) {
                refundId = refund.getId();
            } else if (refund != null && refund.getStatus() == PaymentRefund.RefundStatus.PROCESSED) {
                // Only an already-processed gateway refund may mark the order REFUNDED here.
                order.setPaymentStatus(PaymentStatus.REFUNDED);
                order.setRefundedAmount(order.getTotalAmount());
            } else if (isSyntheticDevOrDemoOrder(order.getOrderReference())) {
                // Local demo/synthetic flows have no real gateway capture; keep their fake-refund
                // bookkeeping strictly in non-production and only for SPLIT-/DEMO- references.
                order.setPaymentStatus(PaymentStatus.REFUNDED);
                order.setRefundedAmount(order.getTotalAmount());
                log.info("Synthetic dev/demo order {} marked refunded locally (no gateway capture)",
                        order.getOrderReference());
            } else {
                // Never fake a REFUNDED state for a real online payment that has no gateway
                // refund id/capture. Leave it PAID and make the manual follow-up conspicuous.
                log.error("Manual refund required for cancelled order {}: payment stays PAID because no gateway refund could be staged",
                        order.getOrderReference());
            }
        } else if (order.getPaymentStatus() == PaymentStatus.PENDING) {
            order.setPaymentStatus(PaymentStatus.FAILED);
        }

        order.setStatus(OrderStatus.CANCELLED);
        order.setCancellationReason(cancelReason);
        Order saved = orderRepo.save(order);
        eventPublisher.publishOrderUpdate(saved);
        return refundId;
    }

    private boolean isSyntheticDevOrDemoOrder(String orderRef) {
        if (orderRef == null) {
            return false;
        }
        boolean production = environment != null
                && environment.acceptsProfiles(Profiles.of("prod", "production"));
        return !production && (orderRef.startsWith("SPLIT-") || orderRef.startsWith("DEMO-"));
    }

    private boolean isProduction() {
        return environment != null && environment.acceptsProfiles(Profiles.of("prod", "production"));
    }

    /**
     * Non-gateway bookkeeping (COD, local dev synthetic payments, or explicit demo orders)
     * stays local. A production ONLINE order missing a captured Razorpay id must never be
     * silently marked refunded.
     */
    private boolean usesLocalRefundBookkeeping(Order order) {
        if (order.getPaymentMethod() != PaymentMethod.ONLINE) {
            return true;
        }
        if (paymentService.hasRealGatewayCapture(order.getOrderReference())) {
            return false;
        }
        return !isProduction() || isSyntheticDevOrDemoOrder(order.getOrderReference());
    }

    private void dispatchRefundQuietly(Long refundId) {
        if (refundId == null) {
            return;
        }
        paymentService.findRefund(refundId).ifPresent(refund -> emailRefund(refund, false));
        try {
            PaymentRefund done = paymentService.dispatchStagedRefund(refundId);
            if (done != null && done.getStatus() == PaymentRefund.RefundStatus.PROCESSED) {
                emailRefund(done, true);
            }
        } catch (RuntimeException ex) {
            log.error("Refund {} stayed recorded after the gateway call failed: {}", refundId, ex.getMessage());
        }
    }

    @Transactional
    public Order rateDeliveredOrder(String orderRef, Long customerId, int rating, String comment) {
        if (rating < 1 || rating > 5) {
            throw new IllegalArgumentException("Rating must be between 1 and 5");
        }
        Order order = orderRepo.lockByOrderReference(orderRef)
                .orElseThrow(() -> new IllegalArgumentException("Order not found: " + orderRef));
        if (!order.getCustomerId().equals(customerId)) {
            throw new IllegalStateException("Order does not belong to you");
        }
        if (order.getStatus() != OrderStatus.DELIVERED) {
            throw new IllegalStateException("Only delivered orders can be rated");
        }
        order.setRating(rating);
        order.setReviewComment(comment);
        return orderRepo.save(order);
    }

    @Transactional
    public Order processPaymentWebhook(PaymentWebhookRequest req) {
        return processPaymentWebhook(req, null);
    }

    @Transactional
    public Order processPaymentWebhook(PaymentWebhookRequest req, String idempotencyKey) {
        String effectiveKey = (idempotencyKey != null && !idempotencyKey.isBlank())
                ? idempotencyKey.trim()
                : req.transactionId();
        String idempCacheKey = WEBHOOK_IDEMP_PREFIX + effectiveKey;

        Optional<Order> existingByTxn = orderRepo.findByPaymentTransactionId(req.transactionId());
        if (existingByTxn.isPresent()) {
            Order matched = existingByTxn.get();
            if (!matched.getOrderReference().equals(req.orderReference())) {
                throw new IllegalArgumentException("Transaction ID is already associated with a different order");
            }
            return matched;
        }

        Optional<ProcessedWebhookEvent> dbEvent = webhookEventRepo.findById(effectiveKey);
        if (dbEvent.isPresent()) {
            if (!dbEvent.get().getOrderReference().equals(req.orderReference())) {
                throw new IllegalArgumentException("Idempotency key is already associated with a different order");
            }
            return orderRepo.findByOrderReference(req.orderReference())
                    .orElseThrow(() -> new IllegalArgumentException("Order not found: " + req.orderReference()));
        }

        // Redis idempotency marker is only a fast-path cache. It is written after a
        // successful commit (never before lock/validation), so a transient rollback
        // can no longer poison legitimate gateway retries for 24 hours.
        if (effectiveKey != null && !effectiveKey.isBlank()) {
            String cachedRef = redisTemplate.opsForValue().get(idempCacheKey);
            if (cachedRef != null) {
                if (!cachedRef.equals(req.orderReference())) {
                    throw new IllegalArgumentException("Idempotency key is already associated with a different order");
                }
                return orderRepo.findByOrderReference(req.orderReference())
                        .orElseThrow(() -> new IllegalArgumentException("Order not found: " + req.orderReference()));
            }
        }

        Order order = orderRepo.lockByOrderReference(req.orderReference())
                .orElseThrow(() -> new IllegalArgumentException("Order not found: " + req.orderReference()));

        if (order.getPaymentStatus() == PaymentStatus.PAID) {
            return order;
        }
        if (order.getPaymentStatus() == PaymentStatus.FAILED && "FAILED".equalsIgnoreCase(req.status())) {
            return order;
        }
        if (order.getStatus() != OrderStatus.PAYMENT_PENDING) {
            throw new IllegalStateException("Order is no longer awaiting payment. Current status: " + order.getStatus());
        }

        if (!"SUCCESS".equalsIgnoreCase(req.status()) && !"FAILED".equalsIgnoreCase(req.status())) {
            throw new IllegalArgumentException("Invalid payment webhook status: must be SUCCESS or FAILED");
        }

        Order saved;
        if ("SUCCESS".equalsIgnoreCase(req.status())) {
            if (req.amount() == null || req.amount().compareTo(order.getTotalAmount()) != 0) {
                throw new IllegalArgumentException(
                        "Settled amount " + req.amount() + " does not match locked total " + order.getTotalAmount());
            }
            // Route captured legacy/demo updates through PaymentService so the
            // PaymentTransaction is moved from CREATED to CAPTURED (and the order
            // transitions, events and confirmation email stay identical to Razorpay).
            saved = paymentService.confirmCapturedPayment(
                    req.orderReference(),
                    null,
                    req.transactionId(),
                    paymentService.toPaise(req.amount()),
                    null);
        } else {
            order.setPaymentTransactionId(req.transactionId());
            inventoryService.releaseOrderReservations(order.getOrderReference(), "Online payment failed");
            order.setPaymentStatus(PaymentStatus.FAILED);
            order.setStatus(OrderStatus.CANCELLED);
            order.setCancellationReason("Online payment failed");
            saved = orderRepo.save(order);
            eventPublisher.publishOrderUpdate(saved);
        }

        webhookEventRepo.save(ProcessedWebhookEvent.builder()
                .eventKey(effectiveKey)
                .orderReference(saved.getOrderReference())
                .processedAt(Instant.now())
                .build());
        Order resultOrder = saved;
        AfterCommit.run(() -> redisTemplate.opsForValue().set(
                idempCacheKey, resultOrder.getOrderReference(), Duration.ofHours(24)));
        return saved;
    }

    public List<Order> getCustomerOrders(Long customerId) {
        return orderRepo.findByCustomerIdOrderByCreatedAtDesc(customerId);
    }

    public List<Order> getStoreQueueForPicker(Long storeId) {
        return orderRepo.findByStoreIdAndStatusInOrderByCreatedAtAsc(
                storeId, List.of(OrderStatus.PLACED, OrderStatus.PICKING, OrderStatus.PACKED)
        );
    }

    @Transactional
    public Order startPicking(String orderRef, Long pickerId, Long pickerStoreId) {
        Order order = getValidatedLockedStoreOrder(orderRef, pickerStoreId);
        if (order.getStatus() != OrderStatus.PLACED) {
            throw new IllegalStateException("Only PLACED orders can be claimed for picking");
        }
        order.setPickerId(pickerId);
        order.setStatus(OrderStatus.PICKING);
        Order saved = orderRepo.save(order);
        eventPublisher.publishOrderUpdate(saved);
        return saved;
    }

    @Transactional
    public Order markPackedAndAssignRider(String orderRef, Long pickerId, Long pickerStoreId) {
        return markPackedAndAssignRider(orderRef, pickerId, pickerStoreId, null);
    }

    @Transactional
    public Order markPackedAndAssignRider(String orderRef, Long pickerId, Long pickerStoreId, String packedBagPhotoKey) {
        Order order = getValidatedLockedStoreOrder(orderRef, pickerStoreId);
        if (order.getStatus() != OrderStatus.PICKING) {
            throw new IllegalStateException("Order must be in PICKING state before packing");
        }
        if (order.getPickerId() != null && !order.getPickerId().equals(pickerId)) {
            throw new IllegalStateException("This order is assigned to another picker");
        }

        boolean hasUnpickedItems = order.getItems().stream()
                .anyMatch(item -> item.getPickStatus() == PickItemStatus.PENDING);
        if (hasUnpickedItems) {
            throw new IllegalStateException("Mark all items as Picked, Substituted, or Out-of-Stock before packing");
        }

        boolean allItemsRefunded = !order.getItems().isEmpty() && order.getItems().stream()
                .allMatch(item -> item.getPickStatus() == PickItemStatus.UNAVAILABLE_REFUNDED);
        if (allItemsRefunded) {
            BigDecimal remainingTotal = order.getTotalAmount() != null
                    ? order.getTotalAmount() : BigDecimal.ZERO;
            boolean localBookkeeping = usesLocalRefundBookkeeping(order);
            if (localBookkeeping) {
                BigDecimal prevRefund = order.getRefundedAmount() != null
                        ? order.getRefundedAmount() : BigDecimal.ZERO;
                order.setRefundedAmount(prevRefund.add(remainingTotal));
                if (order.getPaymentStatus() == PaymentStatus.PAID) {
                    order.setPaymentStatus(PaymentStatus.REFUNDED);
                }
            } else if (order.getPaymentStatus() == PaymentStatus.PAID) {
                // Gateway refunds were staged while resolving each item; wait for the
                // processed webhook/cumulative accounting before marking REFUNDED.
                log.info("All items unavailable for {}; gateway refunds remain in progress before REFUNDED",
                        order.getOrderReference());
            }
            order.setTotalAmount(BigDecimal.ZERO);
            order.setStatus(OrderStatus.CANCELLED);
            order.setCancellationReason("All items unavailable at dark store");
            Order cancelled = orderRepo.save(order);
            eventPublisher.publishOrderUpdate(cancelled);
            return cancelled;
        }

        if (packedBagPhotoKey == null || packedBagPhotoKey.isBlank()) {
            throw new IllegalStateException("Packed-bag photo upload is mandatory before sealing and dispatching");
        }
        String cleanBagKey = packedBagPhotoKey.trim();
        validateScopedMediaKey(cleanBagKey, "packed-bags/", order.getStoreId());
        order.setPackedBagPhotoKey(cleanBagKey);
        order.setPackedBagPhotoUrl(mediaStorageService.resolveReadUrl(cleanBagKey));

        order.setStatus(OrderStatus.PACKED);
        assignAvailableRiderToOrder(order);

        Order saved = orderRepo.save(order);
        eventPublisher.publishOrderUpdate(saved);
        return saved;
    }

    private boolean assignAvailableRiderToOrder(Order order) {
        DarkStore store = storeRepo.findById(order.getStoreId())
                .orElseThrow(() -> new IllegalStateException("Dark store not found: " + order.getStoreId()));

        List<Long> nearbyRiderIds = findNearestOnlineRiderIds(
                store.getLongitude(),
                store.getLatitude(),
                store.getServiceRadiusKm() + 2.0
        );

        Optional<RiderProfile> assignedRider = nearbyRiderIds.isEmpty()
                ? riderRepo.lockAnyAvailableRider(PageRequest.of(0, 1)).stream().findFirst()
                : riderRepo.lockFirstAvailableAmong(nearbyRiderIds, PageRequest.of(0, 1)).stream().findFirst()
                        .or(() -> riderRepo.lockAnyAvailableRider(PageRequest.of(0, 1)).stream().findFirst());

        if (assignedRider.isPresent()) {
            RiderProfile rider = assignedRider.get();
            rider.setBusy(true);
            riderRepo.save(rider);
            order.setRiderId(rider.getUserId());
            log.info("Auto-assigned Rider {} to Order {}", rider.getUserId(), order.getOrderReference());
            return true;
        }
        return false;
    }

    public List<Order> getRiderActiveDeliveries(Long riderId) {
        return orderRepo.findByRiderIdAndStatusInOrderByCreatedAtAsc(
                riderId, List.of(OrderStatus.PACKED, OrderStatus.OUT_FOR_DELIVERY)
        );
    }

    @Transactional
    public Order markPickedUpByRider(String orderRef, Long riderId) {
        Order order = getValidatedRiderOrder(orderRef, riderId);
        if (order.getStatus() != OrderStatus.PACKED) {
            throw new IllegalStateException("Order is not packed yet");
        }
        order.setStatus(OrderStatus.OUT_FOR_DELIVERY);
        Order saved = orderRepo.save(order);
        eventPublisher.publishOrderUpdate(saved);
        AfterCommit.run(() -> emailDeliveryOtp(saved));
        return saved;
    }

    public static class InvalidOtpException extends IllegalArgumentException {

        InvalidOtpException() {
            super("Invalid delivery OTP");
        }
    }

    @Transactional(noRollbackFor = {InvalidOtpException.class, RateLimitExceededException.class})
    public Order markDelivered(String orderRef, Long riderId, String otp) {
        return markDelivered(orderRef, riderId, otp, null);
    }

    @Transactional(noRollbackFor = {InvalidOtpException.class, RateLimitExceededException.class})
    public Order markDelivered(String orderRef, Long riderId, String otp, String deliveryPhotoKey) {
        Order order = getValidatedRiderOrder(orderRef, riderId);
        if (order.getStatus() != OrderStatus.OUT_FOR_DELIVERY) {
            throw new IllegalStateException("Order is not out for delivery");
        }
        String lockMessage = "Delivery OTP is locked after 5 incorrect attempts. A rider or admin must regenerate the OTP.";
        if (order.getOtpLockedUntil() != null && order.getOtpLockedUntil().isAfter(LocalDateTime.now())) {
            long seconds = java.time.Duration.between(LocalDateTime.now(), order.getOtpLockedUntil()).getSeconds();
            throw new RateLimitExceededException(lockMessage, (int) Math.max(1, seconds));
        }
        Decision otpState = authRateLimiter.deliveryOtpState(orderRef);
        if (!otpState.allowed()) {
            throw new RateLimitExceededException(lockMessage, otpState.retryAfterSeconds());
        }
        if (!MessageDigest.isEqual(
                order.getDeliveryOtp().getBytes(StandardCharsets.UTF_8),
                (otp != null ? otp : "").getBytes(StandardCharsets.UTF_8))) {
            Decision after = authRateLimiter.recordDeliveryOtpFailure(orderRef);
            order.setOtpFailedAttempts(Math.min(AuthRateLimiter.OTP_MAX_ATTEMPTS, after.observedCount()));
            if (!after.allowed()) {
                order.setOtpLockedUntil(LocalDateTime.now().plusSeconds(after.retryAfterSeconds()));
                orderRepo.save(order);
                throw new RateLimitExceededException(lockMessage, after.retryAfterSeconds());
            }
            order.setOtpLockedUntil(null);
            orderRepo.save(order);
            throw new InvalidOtpException();
        }
        authRateLimiter.clearDeliveryOtp(orderRef);
        order.setOtpFailedAttempts(0);
        order.setOtpLockedUntil(null);

        order.setStatus(OrderStatus.DELIVERED);
        if (deliveryPhotoKey != null && !deliveryPhotoKey.isBlank()) {
            String cleanDeliveryKey = deliveryPhotoKey.trim();
            validateScopedMediaKey(cleanDeliveryKey, "delivery-proofs/", riderId);
            order.setDeliveryPhotoKey(cleanDeliveryKey);
            order.setDeliveryPhotoUrl(mediaStorageService.resolveReadUrl(cleanDeliveryKey));
        }
        if (order.getPaymentMethod() == PaymentMethod.COD) {
            order.setPaymentStatus(PaymentStatus.PAID);
        }

        Order saved = orderRepo.save(order);
        eventPublisher.publishOrderUpdate(saved);
        AfterCommit.run(() -> emailDelivered(saved));

        BigDecimal basePayout = new BigDecimal("30.00");
        if (saved.getSurgeFee() != null && saved.getSurgeFee().compareTo(BigDecimal.ZERO) > 0) {
            basePayout = basePayout.add(new BigDecimal("10.00"));
        }
        BigDecimal tipEarned = saved.getRiderTip() != null ? saved.getRiderTip() : BigDecimal.ZERO;
        final BigDecimal finalBasePayout = basePayout;

        riderRepo.findByUserId(riderId).ifPresent(rider -> {
            rider.setBusy(false);
            Integer totalDeliveries = rider.getTotalDeliveries();
            rider.setTotalDeliveries((totalDeliveries != null ? totalDeliveries : 0) + 1);
            rider.setTotalBaseEarnings(
                    (rider.getTotalBaseEarnings() != null ? rider.getTotalBaseEarnings() : BigDecimal.ZERO)
                            .add(finalBasePayout));
            rider.setTotalTipsEarned(
                    (rider.getTotalTipsEarned() != null ? rider.getTotalTipsEarned() : BigDecimal.ZERO)
                            .add(tipEarned));
            riderRepo.save(rider);
            assignNextStrandedOrder(rider);
        });

        return saved;
    }

    @Transactional
    public void assignNextStrandedOrder(RiderProfile rider) {
        RiderProfile lockedRider = riderRepo.lockByUserId(rider.getUserId()).orElse(null);
        if (lockedRider == null || !Boolean.TRUE.equals(lockedRider.getOnline()) || Boolean.TRUE.equals(lockedRider.getBusy())) {
            return;
        }
        orderRepo.lockOldestUnassignedPackedOrder(PageRequest.of(0, 1)).stream()
                .findFirst()
                .ifPresent(strandedOrder -> {
                    lockedRider.setBusy(true);
                    riderRepo.save(lockedRider);
                    strandedOrder.setRiderId(lockedRider.getUserId());
                    Order saved = orderRepo.save(strandedOrder);
                    eventPublisher.publishOrderUpdate(saved);
                    log.info("Assigned stranded Order {} to freed Rider {}", saved.getOrderReference(), lockedRider.getUserId());
                });
    }

    @Scheduled(fixedDelay = 15000)
    public void recoverStrandedPackedOrders() {
        List<Order> candidates = orderRepo.findByStatusAndRiderIdIsNullOrderByCreatedAtAsc(
                OrderStatus.PACKED, PageRequest.of(0, 10));
        for (Order candidate : candidates) {
            String orderRef = candidate.getOrderReference();
            try {
                Integer outcome = requiresNewTransactionTemplate.execute(status -> {
                    Order order = orderRepo.lockByOrderReference(orderRef).orElse(null);
                    if (order == null || order.getStatus() != OrderStatus.PACKED || order.getRiderId() != null) {
                        return -1; // already handled or no longer eligible; continue sweep
                    }
                    if (!assignAvailableRiderToOrder(order)) {
                        return 0; // no available rider; stop sweeping this tick
                    }
                    Order saved = orderRepo.save(order);
                    eventPublisher.publishOrderUpdate(saved);
                    return 1;
                });
                if (outcome != null && outcome == 0) {
                    break;
                }
            } catch (RuntimeException ex) {
                // Isolate lock (NOWAIT/lock_timeout) failures per order so one collision never aborts the sweep.
                log.warn("Skipping stranded packed order {} after recovery failure: {}", orderRef, ex.getMessage());
            }
        }
    }

    // Expired PAYMENT_PENDING orders are reconciled and cancelled via PaymentReconciliationJob
    // using the single transactional cancelOrderUnified(...) path.

    private List<Long> findNearestOnlineRiderIds(double storeLng, double storeLat, double radiusKm) {
        try {
            GeoResults<RedisGeoCommands.GeoLocation<String>> results = redisTemplate.opsForGeo().radius(
                    RIDERS_GEO_KEY,
                    new Circle(new Point(storeLng, storeLat), new Distance(radiusKm, Metrics.KILOMETERS)),
                    RedisGeoCommands.GeoRadiusCommandArgs.newGeoRadiusArgs().sortAscending()
            );
            if (results == null) {
                return List.of();
            }
            return results.getContent().stream()
                    .map(r -> Long.valueOf(r.getContent().getName()))
                    .toList();
        } catch (Exception ex) {
            log.warn("Redis GEO lookup unavailable, falling back to DB rider pool: {}", ex.getMessage());
            return List.of();
        }
    }

    private Order getValidatedLockedStoreOrder(String orderRef, Long pickerStoreId) {
        if (pickerStoreId == null) {
            throw new IllegalStateException("Picker account has no assigned dark store");
        }
        Order order = orderRepo.lockByOrderReference(orderRef)
                .orElseThrow(() -> new IllegalArgumentException("Order not found: " + orderRef));
        if (!order.getStoreId().equals(pickerStoreId)) {
            throw new IllegalStateException("Order belongs to Dark Store " + order.getStoreId() + ", not your assigned store");
        }
        return order;
    }

    private Order getValidatedStoreOrder(String orderRef, Long pickerStoreId) {
        if (pickerStoreId == null) {
            throw new IllegalStateException("Picker account has no assigned dark store");
        }
        Order order = orderRepo.findByOrderReference(orderRef)
                .orElseThrow(() -> new IllegalArgumentException("Order not found: " + orderRef));
        if (!order.getStoreId().equals(pickerStoreId)) {
            throw new IllegalStateException("Order belongs to Dark Store " + order.getStoreId() + ", not your assigned store");
        }
        return order;
    }

    private void validateScopedMediaKey(String key, String prefix, Long ownerScopeId) {
        if (key.contains("..") || key.contains("\\") || key.contains("\0") || !key.startsWith(prefix)) {
            throw new IllegalArgumentException("Invalid media key prefix");
        }
        String expectedScoped = prefix + ownerScopeId + "/";
        if (!key.startsWith(expectedScoped)) {
            throw new IllegalArgumentException("Media key does not belong to authorized scope");
        }
    }

    @Transactional(readOnly = true)
    public PickerManifestDto getPickerManifest(String orderRef, Long pickerStoreId) {
        Order order = getValidatedStoreOrder(orderRef, pickerStoreId);
        List<StoreCatalogItemDto> storeCatalog = storeCatalogService.getStoreCatalog(order.getStoreId(), null, null, null);
        Map<String, StoreCatalogItemDto> catalogBySku = storeCatalog.stream()
                .collect(Collectors.toMap(StoreCatalogItemDto::sku, Function.identity(), (a, b) -> a));

        List<PickerManifestItemDto> manifestItems = order.getItems().stream()
                .map(item -> {
                    StoreCatalogItemDto meta = catalogBySku.get(item.getSku());
                    String bin = (meta != null && meta.binLocation() != null && !meta.binLocation().isBlank())
                            ? meta.binLocation()
                            : "Z-UNASSIGNED";
                    String category = meta != null ? meta.category() : null;

                    List<StoreCatalogItemDto> substitutes = category == null ? List.of() : storeCatalog.stream()
                            .filter(c -> !c.sku().equals(item.getSku()))
                            .filter(c -> category.equalsIgnoreCase(c.category()))
                            .filter(c -> c.availableStock() >= item.getQuantity())
                            .limit(4)
                            .toList();

                    List<InventoryBatch> itemBatches = batchRepo.findByStoreIdAndSkuOrderByExpiryDateAsc(order.getStoreId(), item.getSku());
                    String expectedBatchCode = itemBatches.stream()
                            .filter(b -> item.getBatchId() == null || b.getId().equals(item.getBatchId()))
                            .findFirst()
                            .map(InventoryBatch::getBatchCode)
                            .orElse("B-" + (item.getSku().length() > 6 ? item.getSku().substring(0, 6) : item.getSku()) + "-01");

                    return new PickerManifestItemDto(
                            item.getId(),
                            item.getSku(),
                            item.getProductName(),
                            item.getUnit(),
                            item.getQuantity(),
                            item.getUnitPrice(),
                            item.getLineTotal(),
                            bin,
                            item.getPickStatus(),
                            item.getSubstitutedSku(),
                            item.getSubstitutedProductName(),
                            item.getBatchId(),
                            item.getFreshnessTag(),
                            expectedBatchCode,
                            item.getVerifiedBatchCode(),
                            Boolean.TRUE.equals(item.getBatchVerified()),
                            substitutes
                    );
                })
                .sorted(Comparator.comparing(PickerManifestItemDto::binLocation)
                        .thenComparing(PickerManifestItemDto::productName))
                .toList();

        return new PickerManifestDto(
                order.getOrderReference(),
                order.getStoreId(),
                order.getStatus(),
                order.getTotalAmount(),
                order.getRefundedAmount() != null ? order.getRefundedAmount() : BigDecimal.ZERO,
                order.getPackedBagPhotoUrl(),
                order.getCreatedAt(),
                order.getCreatedAt().plusMinutes(10),
                manifestItems
        );
    }

    @Transactional
    public Order verifyItemBatch(String orderRef, Long itemId, Long pickerStoreId, String batchCode) {
        Order order = getValidatedLockedStoreOrder(orderRef, pickerStoreId);
        if (order.getStatus() != OrderStatus.PICKING) {
            throw new IllegalStateException("Start picking before verifying item batch codes");
        }
        OrderItem item = order.getItems().stream()
                .filter(i -> i.getId().equals(itemId))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Order item not found"));

        String normalized = batchCode != null ? batchCode.trim() : "";
        if (normalized.isBlank()) {
            throw new IllegalArgumentException("Batch code is required");
        }

        List<InventoryBatch> batches = batchRepo.findByStoreIdAndSkuOrderByExpiryDateAsc(order.getStoreId(), item.getSku());
        if (batches.isEmpty()) {
            // Never accept an arbitrary batch code when the SKU has no real batch records.
            throw new IllegalStateException("No dark-store batch records exist for " + item.getSku()
                    + "; batch verification cannot be completed");
        }
        boolean matched = batches.stream()
                .anyMatch(b -> b.getBatchCode().equalsIgnoreCase(normalized));
        if (!matched) {
            throw new IllegalArgumentException("Batch code " + normalized + " does not match dark-store batch records for " + item.getSku());
        }
        item.setVerifiedBatchCode(normalized.toUpperCase());
        item.setBatchVerified(true);
        if (item.getPickStatus() == PickItemStatus.PENDING) {
            item.setPickStatus(PickItemStatus.PICKED);
        }
        return orderRepo.save(order);
    }

    @Transactional
    public Order toggleItemPicked(String orderRef, Long itemId, Long pickerStoreId) {
        Order order = getValidatedLockedStoreOrder(orderRef, pickerStoreId);
        if (order.getStatus() != OrderStatus.PICKING) {
            throw new IllegalStateException("Start picking before checking off items");
        }
        OrderItem item = order.getItems().stream()
                .filter(i -> i.getId().equals(itemId))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Order item not found"));

        if (item.getPickStatus() == PickItemStatus.PENDING) {
            item.setPickStatus(PickItemStatus.PICKED);
        } else if (item.getPickStatus() == PickItemStatus.PICKED) {
            item.setPickStatus(PickItemStatus.PENDING);
        }
        return orderRepo.save(order);
    }

    @Transactional
    public Order resolveUnavailablePickItem(
            String orderRef,
            Long itemId,
            Long pickerStoreId,
            String replacementSku,
            boolean refundUnavailable) {
        Order order = getValidatedLockedStoreOrder(orderRef, pickerStoreId);
        if (order.getStatus() != OrderStatus.PICKING) {
            throw new IllegalStateException("Order must be in PICKING state to substitute or refund items");
        }

        OrderItem item = order.getItems().stream()
                .filter(i -> i.getId().equals(itemId))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Order item not found"));

        if (item.getPickStatus() == PickItemStatus.SUBSTITUTED
                || item.getPickStatus() == PickItemStatus.UNAVAILABLE_REFUNDED) {
            throw new IllegalStateException("This item has already been resolved");
        }

        Long stagedRefundId = null;

        if (refundUnavailable || replacementSku == null || replacementSku.isBlank()) {
            item.setPickStatus(PickItemStatus.UNAVAILABLE_REFUNDED);
            BigDecimal refundDelta = item.getLineTotal().min(order.getTotalAmount());
            order.setTotalAmount(order.getTotalAmount().subtract(refundDelta).max(BigDecimal.ZERO));
            stagedRefundId = stagePartialRefundOrLocalBookkeeping(
                    order,
                    refundDelta,
                    "pick-unavailable:" + item.getId() + ":" + item.getSku(),
                    "Item unavailable during picking: " + item.getSku(),
                    true);
            if (order.getPaymentStatus() == PaymentStatus.PAID
                    && order.getTotalAmount().compareTo(BigDecimal.ZERO) == 0
                    && stagedRefundId == null
                    && usesLocalRefundBookkeeping(order)) {
                // Local dev/COD bookkeeping only; real ONLINE orders become REFUNDED when
                // cumulative processed gateway refunds cover the captured amount.
                order.setPaymentStatus(PaymentStatus.REFUNDED);
            }
        } else {
            Product replacement = productRepo.findBySku(replacementSku.trim())
                    .orElseThrow(() -> new IllegalArgumentException("Replacement product not found: " + replacementSku));

            inventoryService.swapSubstitutedStock(
                    order.getStoreId(),
                    item.getSku(),
                    replacement.getSku(),
                    item.getQuantity(),
                    order.getOrderReference()
            );

            // Blinkit price-match policy: never charge extra if replacement is pricier; refund difference if cheaper
            BigDecimal effectiveUnitPrice = replacement.getSellingPrice().min(item.getUnitPrice());
            BigDecimal newLineTotal = effectiveUnitPrice.multiply(BigDecimal.valueOf(item.getQuantity()));
            BigDecimal priceDiffRefund = item.getLineTotal().subtract(newLineTotal).max(BigDecimal.ZERO);

            item.setPickStatus(PickItemStatus.SUBSTITUTED);
            item.setSubstitutedSku(replacement.getSku());
            item.setSubstitutedProductName(replacement.getName());
            item.setUnitPrice(effectiveUnitPrice);
            item.setLineTotal(newLineTotal);

            if (priceDiffRefund.compareTo(BigDecimal.ZERO) > 0) {
                order.setTotalAmount(order.getTotalAmount().subtract(priceDiffRefund).max(BigDecimal.ZERO));
                stagedRefundId = stagePartialRefundOrLocalBookkeeping(
                        order,
                        priceDiffRefund,
                        "pick-sub-diff:" + item.getId() + ":" + item.getSku() + "->" + replacement.getSku(),
                        "Substitution price difference for " + item.getSku() + " -> " + replacement.getSku(),
                        true);
            }
        }

        Order saved = orderRepo.save(order);
        eventPublisher.publishOrderUpdate(saved);
        if (stagedRefundId != null) {
            Long refundId = stagedRefundId;
            AfterCommit.run(() -> dispatchRefundQuietly(refundId));
        }
        return saved;
    }

    /**
     * Stages a PENDING partial refund inside the caller's transaction when a real gateway
     * capture exists, otherwise keeps local dev/COD bookkeeping. Returns the staged refund id,
     * or null when no gateway dispatch is needed. Dispatch happens after commit.
     */
    private Long stagePartialRefundOrLocalBookkeeping(
            Order order,
            BigDecimal refundAmount,
            String eventKey,
            String reason,
            boolean updateLocalRefundedAmount) {
        if (refundAmount == null || refundAmount.signum() <= 0) {
            return null;
        }
        if (order.getPaymentStatus() != PaymentStatus.PAID) {
            if (updateLocalRefundedAmount) {
                addRefundedAmount(order, refundAmount);
            }
            return null;
        }
        PaymentRefund staged = paymentService.stagePartialRefund(
                order,
                paymentService.toPaise(refundAmount),
                eventKey,
                reason);
        if (staged != null && staged.getId() != null) {
            return staged.getId();
        }
        if (usesLocalRefundBookkeeping(order)) {
            if (updateLocalRefundedAmount) {
                addRefundedAmount(order, refundAmount);
            }
            log.info("Partial refund {} for order {} kept in local dev/COD bookkeeping (no real gateway capture)",
                    refundAmount, order.getOrderReference());
        } else {
            log.error("Manual partial refund of {} required for order {}: no real gateway capture id",
                    refundAmount, order.getOrderReference());
        }
        return null;
    }

    /**
     * Public CP5 bridge for Admin Support ticket resolution. Stages a PENDING partial refund
     * when a real gateway capture exists, otherwise keeps local dev/COD bookkeeping, inside
     * the caller's transaction. Returns the staged refund id (dispatch happens after commit).
     */
    public Long stageSupportPartialRefund(Order order, BigDecimal refundAmount, String eventKey, String reason) {
        return stagePartialRefundOrLocalBookkeeping(order, refundAmount, eventKey, reason, true);
    }

    private void addRefundedAmount(Order order, BigDecimal delta) {
        BigDecimal current = order.getRefundedAmount() != null ? order.getRefundedAmount() : BigDecimal.ZERO;
        order.setRefundedAmount(current.add(delta));
    }

    private Order getValidatedRiderOrder(String orderRef, Long riderId) {
        Order order = orderRepo.lockByOrderReference(orderRef)
                .orElseThrow(() -> new IllegalArgumentException("Order not found: " + orderRef));
        if (order.getRiderId() == null || !order.getRiderId().equals(riderId)) {
            throw new IllegalStateException("Order is not assigned to you");
        }
        return order;
    }

    private void emailOrderConfirmed(Order order) {
        customerEmail(order).ifPresent(email ->
                flyckMailService.sendOrderConfirmed(email, order.getOrderReference(), order.getTotalAmount().toPlainString()));
    }

    private void emailDeliveryOtp(Order order) {
        customerEmail(order).ifPresent(email ->
                flyckMailService.sendDeliveryOtp(email, order.getOrderReference(), order.getDeliveryOtp()));
    }

    private void emailDelivered(Order order) {
        customerEmail(order).ifPresent(email ->
                flyckMailService.sendDeliveredReceipt(email, order.getOrderReference(), order.getTotalAmount().toPlainString()));
    }

    private void emailRefund(PaymentRefund refund, boolean processed) {
        orderRepo.findByOrderReference(refund.getOrderReference()).ifPresent(order ->
                customerEmail(order).ifPresent(email -> {
                    String amount = BigDecimal.valueOf(refund.getAmountPaise())
                            .movePointLeft(2)
                            .setScale(2, java.math.RoundingMode.HALF_UP)
                            .toPlainString();
                    if (processed) {
                        flyckMailService.sendRefundProcessed(email, order.getOrderReference(), amount);
                    } else {
                        flyckMailService.sendRefundInitiated(email, order.getOrderReference(), amount);
                    }
                }));
    }

    private java.util.Optional<String> customerEmail(Order order) {
        if (order == null || order.getCustomerId() == null) {
            return java.util.Optional.empty();
        }
        return userRepository.findById(order.getCustomerId()).map(User::getEmail).filter(email -> email != null && !email.isBlank());
    }
}
