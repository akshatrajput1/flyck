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
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.geo.Circle;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.GeoResults;
import org.springframework.data.geo.Metrics;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.flyck.auth.entity.RiderProfile;
import com.flyck.auth.repository.RiderProfileRepository;
import com.flyck.cart.dto.BillPreviewDto;
import com.flyck.cart.dto.CartQuote;
import com.flyck.cart.dto.CartQuote.QuotedItem;
import com.flyck.cart.entity.CartItem;
import com.flyck.cart.repository.CartItemRepository;
import com.flyck.cart.service.PricingEngineService;
import com.flyck.cart.service.PricingService;
import com.flyck.catalog.entity.Product;
import com.flyck.catalog.repository.ProductRepository;
import com.flyck.inventory.dto.ReserveRequest;
import com.flyck.inventory.entity.InventoryBatch;
import com.flyck.inventory.repository.InventoryBatchRepository;
import com.flyck.inventory.service.InventoryService;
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
import com.flyck.payment.service.PaymentService;
import com.flyck.realtime.service.OrderEventPublisher;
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

    @Transactional
    public Order checkout(Long customerId, CheckoutRequest req) {
        return checkout(customerId, req, null);
    }

    @Transactional
    public Order checkout(Long customerId, CheckoutRequest req, String idempotencyKey) {
        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            String existingRef = redisTemplate.opsForValue().get(CHECKOUT_IDEMP_PREFIX + customerId + ":" + idempotencyKey.trim());
            if (existingRef != null) {
                Optional<Order> existingOrder = orderRepo.findByOrderReference(existingRef);
                if (existingOrder.isPresent()) {
                    return existingOrder.get();
                }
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
                BigDecimal lineTotal = product.getSellingPrice().multiply(BigDecimal.valueOf(cartItem.getQuantity()));
                builtItems.add(OrderItem.builder()
                        .sku(product.getSku())
                        .productName(product.getName())
                        .unit(product.getUnit())
                        .quantity(cartItem.getQuantity())
                        .unitPrice(product.getSellingPrice())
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

        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            redisTemplate.opsForValue().set(
                    CHECKOUT_IDEMP_PREFIX + customerId + ":" + idempotencyKey.trim(),
                    savedOrder.getOrderReference(),
                    Duration.ofMinutes(15)
            );
        }

        if (savedOrder.getStatus() == OrderStatus.PLACED) {
            eventPublisher.publishOrderUpdate(savedOrder);
        }
        return savedOrder;
    }

    @Transactional
    public Order checkoutFromSharedCartQuote(Long hostCustomerId, CartQuote lockedQuote, CheckoutRequest req) {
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
        return savedOrder;
    }

    @Transactional
    public Order cancelOrderByCustomer(String orderRef, Long customerId, String reason) {
        Order order = orderRepo.lockByOrderReference(orderRef)
                .orElseThrow(() -> new IllegalArgumentException("Order not found: " + orderRef));
        if (!order.getCustomerId().equals(customerId)) {
            throw new IllegalStateException("Order does not belong to you");
        }
        if (order.getStatus() != OrderStatus.PAYMENT_PENDING && order.getStatus() != OrderStatus.PLACED) {
            throw new IllegalStateException("Order cannot be cancelled once picking has started (" + order.getStatus() + ")");
        }

        String cancelReason = (reason != null && !reason.isBlank()) ? reason : "Cancelled by customer";
        return cancelOrderUnified(orderRef, cancelReason);
    }

    /**
     * Single transactional cancellation & refund path used by Customer API, Admin,
     * Support Agent, and Payment Reconciliation Sweeper.
     */
    @Transactional
    public Order cancelOrderUnified(String orderRef, String reason) {
        Order order = orderRepo.lockByOrderReference(orderRef)
                .orElseThrow(() -> new IllegalArgumentException("Order not found: " + orderRef));
        if (order.getStatus() == OrderStatus.CANCELLED) {
            return order;
        }
        String cancelReason = (reason != null && !reason.isBlank()) ? reason : "Order cancelled";
        if (order.getStatus() == OrderStatus.PAYMENT_PENDING) {
            inventoryService.releaseOrderReservations(orderRef, cancelReason);
        } else {
            inventoryService.restockCancelledConfirmedOrder(orderRef, cancelReason);
        }

        if (order.getPaymentStatus() == PaymentStatus.PAID) {
            var refund = paymentService.initiateRefundForOrder(order, cancelReason);
            if (refund != null && refund.getStatus() == com.flyck.payment.entity.PaymentRefund.RefundStatus.PROCESSED) {
                order.setPaymentStatus(PaymentStatus.REFUNDED);
                order.setRefundedAmount(order.getTotalAmount());
            } else if (refund == null) {
                order.setPaymentStatus(PaymentStatus.REFUNDED);
                order.setRefundedAmount(order.getTotalAmount());
            }
        } else if (order.getPaymentStatus() == PaymentStatus.PENDING) {
            order.setPaymentStatus(PaymentStatus.FAILED);
        }

        order.setStatus(OrderStatus.CANCELLED);
        order.setCancellationReason(cancelReason);
        Order saved = orderRepo.save(order);
        eventPublisher.publishOrderUpdate(saved);
        return saved;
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

        Boolean firstSeen = redisTemplate.opsForValue().setIfAbsent(
                idempCacheKey, req.orderReference(), Duration.ofHours(24));
        if (Boolean.FALSE.equals(firstSeen)) {
            return orderRepo.findByOrderReference(req.orderReference())
                    .orElseThrow(() -> new IllegalArgumentException("Order not found: " + req.orderReference()));
        }

        Order order = orderRepo.lockByOrderReference(req.orderReference())
                .orElseThrow(() -> new IllegalArgumentException("Order not found: " + req.orderReference()));

        if (order.getPaymentStatus() == PaymentStatus.PAID) {
            return order;
        }
        if (order.getStatus() != OrderStatus.PAYMENT_PENDING) {
            throw new IllegalStateException("Order is no longer awaiting payment. Current status: " + order.getStatus());
        }

        if (!"SUCCESS".equalsIgnoreCase(req.status()) && !"FAILED".equalsIgnoreCase(req.status())) {
            redisTemplate.delete(idempCacheKey);
            throw new IllegalArgumentException("Invalid payment webhook status: must be SUCCESS or FAILED");
        }

        if ("SUCCESS".equalsIgnoreCase(req.status())) {
            if (req.amount() == null || req.amount().compareTo(order.getTotalAmount()) != 0) {
                redisTemplate.delete(idempCacheKey);
                throw new IllegalArgumentException(
                        "Settled amount " + req.amount() + " does not match locked total " + order.getTotalAmount());
            }
            order.setPaymentTransactionId(req.transactionId());
            inventoryService.confirmOrder(order.getOrderReference());
            order.setPaymentStatus(PaymentStatus.PAID);
            order.setStatus(OrderStatus.PLACED);
        } else {
            order.setPaymentTransactionId(req.transactionId());
            inventoryService.releaseOrderReservations(order.getOrderReference(), "Online payment failed");
            order.setPaymentStatus(PaymentStatus.FAILED);
            order.setStatus(OrderStatus.CANCELLED);
            order.setCancellationReason("Online payment failed");
        }

        Order saved = orderRepo.save(order);
        webhookEventRepo.save(ProcessedWebhookEvent.builder()
                .eventKey(effectiveKey)
                .orderReference(saved.getOrderReference())
                .processedAt(Instant.now())
                .build());
        eventPublisher.publishOrderUpdate(saved);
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
            BigDecimal prevRefund = order.getRefundedAmount() != null ? order.getRefundedAmount() : BigDecimal.ZERO;
            order.setRefundedAmount(prevRefund.add(order.getTotalAmount()));
            order.setTotalAmount(BigDecimal.ZERO);
            order.setStatus(OrderStatus.CANCELLED);
            order.setCancellationReason("All items unavailable at dark store");
            if (order.getPaymentStatus() == PaymentStatus.PAID) {
                order.setPaymentStatus(PaymentStatus.REFUNDED);
            }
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
        return saved;
    }

    public static class InvalidOtpException extends IllegalArgumentException {

        InvalidOtpException() {
            super("Invalid delivery OTP");
        }
    }

    @Transactional(noRollbackFor = InvalidOtpException.class)
    public Order markDelivered(String orderRef, Long riderId, String otp) {
        return markDelivered(orderRef, riderId, otp, null);
    }

    @Transactional(noRollbackFor = InvalidOtpException.class)
    public Order markDelivered(String orderRef, Long riderId, String otp, String deliveryPhotoKey) {
        Order order = getValidatedRiderOrder(orderRef, riderId);
        if (order.getStatus() != OrderStatus.OUT_FOR_DELIVERY) {
            throw new IllegalStateException("Order is not out for delivery");
        }
        if (order.getOtpLockedUntil() != null && order.getOtpLockedUntil().isAfter(LocalDateTime.now())) {
            throw new IllegalStateException("Too many wrong codes. Try again in 15 minutes");
        }
        if (!MessageDigest.isEqual(
                order.getDeliveryOtp().getBytes(StandardCharsets.UTF_8),
                (otp != null ? otp : "").getBytes(StandardCharsets.UTF_8))) {
            Integer failedAttempts = order.getOtpFailedAttempts();
            int attempts = failedAttempts == null ? 1 : failedAttempts + 1;
            boolean lockOut = attempts >= 5;
            order.setOtpFailedAttempts(lockOut ? 0 : attempts);
            if (lockOut) {
                order.setOtpLockedUntil(LocalDateTime.now().plusMinutes(15));
            }
            orderRepo.save(order);
            throw new InvalidOtpException();
        }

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
    @Transactional
    public void recoverStrandedPackedOrders() {
        List<Order> strandedOrders = orderRepo.lockOldestUnassignedPackedOrder(PageRequest.of(0, 10));
        for (Order order : strandedOrders) {
            if (!assignAvailableRiderToOrder(order)) {
                break;
            }
            Order saved = orderRepo.save(order);
            eventPublisher.publishOrderUpdate(saved);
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
        boolean matched = batches.isEmpty() || batches.stream()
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
        orderRepo.lockByOrderReference(orderRef);
        Order order = getValidatedStoreOrder(orderRef, pickerStoreId);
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
        orderRepo.lockByOrderReference(orderRef);
        Order order = getValidatedStoreOrder(orderRef, pickerStoreId);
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

        BigDecimal currentRefund = order.getRefundedAmount() != null ? order.getRefundedAmount() : BigDecimal.ZERO;

        if (refundUnavailable || replacementSku == null || replacementSku.isBlank()) {
            item.setPickStatus(PickItemStatus.UNAVAILABLE_REFUNDED);
            BigDecimal refundDelta = item.getLineTotal().min(order.getTotalAmount());
            order.setTotalAmount(order.getTotalAmount().subtract(refundDelta).max(BigDecimal.ZERO));
            order.setRefundedAmount(currentRefund.add(refundDelta));
            if (order.getPaymentStatus() == PaymentStatus.PAID
                    && order.getTotalAmount().compareTo(BigDecimal.ZERO) == 0) {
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
                order.setRefundedAmount(currentRefund.add(priceDiffRefund));
            }
        }

        Order saved = orderRepo.save(order);
        eventPublisher.publishOrderUpdate(saved);
        return saved;
    }

    private Order getValidatedRiderOrder(String orderRef, Long riderId) {
        Order order = orderRepo.lockByOrderReference(orderRef)
                .orElseThrow(() -> new IllegalArgumentException("Order not found: " + orderRef));
        if (order.getRiderId() == null || !order.getRiderId().equals(riderId)) {
            throw new IllegalStateException("Order is not assigned to you");
        }
        return order;
    }
}
