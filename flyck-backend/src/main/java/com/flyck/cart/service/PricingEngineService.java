package com.flyck.cart.service;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import com.flyck.cart.dto.BillPreviewDto;
import com.flyck.cart.dto.CartQuote;
import com.flyck.cart.dto.CartQuote.QuotedItem;
import com.flyck.cart.entity.CartItem;
import com.flyck.cart.repository.CartItemRepository;
import com.flyck.catalog.entity.Product;
import com.flyck.catalog.repository.ProductRepository;
import com.flyck.inventory.entity.StoreInventory;
import com.flyck.inventory.repository.StoreInventoryRepository;
import com.google.gson.Gson;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class PricingEngineService {

    private static final Duration QUOTE_TTL = Duration.ofMinutes(10);
    private static final Duration SOFT_LOCK_TTL = Duration.ofMinutes(5);
    private static final String QUOTE_PREFIX = "cart_quote:";
    private static final String SOFT_LOCK_PREFIX = "soft_lock:";

    private final CartItemRepository cartRepo;
    private final ProductRepository productRepo;
    private final StoreInventoryRepository inventoryRepo;
    private final PricingService pricingService;
    private final StringRedisTemplate redisTemplate;
    private final Gson gson = new Gson();

    public CartQuote createLockedQuote(Long customerId, String couponCode, BigDecimal riderTip) {
        List<CartItem> items = cartRepo.findByUserId(customerId);
        if (items.isEmpty()) {
            throw new IllegalStateException("Your cart is empty");
        }
        return lockQuoteForItems(customerId, items, couponCode, riderTip);
    }

    public CartQuote lockQuoteForItems(Long customerId, List<CartItem> items, String couponCode, BigDecimal riderTip) {
        Long storeId = items.get(0).getStoreId();
        boolean mixed = items.stream().anyMatch(i -> !storeId.equals(i.getStoreId()));
        if (mixed) {
            throw new IllegalStateException("Cart contains items from multiple dark stores");
        }

        List<CartItem> sorted = items.stream()
                .sorted(Comparator.comparing(CartItem::getSku))
                .toList();

        BillPreviewDto bill = pricingService.calculateBill(sorted, couponCode, riderTip);
        if (couponCode != null && !couponCode.isBlank() && bill.appliedCoupon() == null) {
            throw new IllegalArgumentException(bill.couponMessage() != null ? bill.couponMessage() : "Invalid coupon");
        }

        Set<String> skus = sorted.stream().map(CartItem::getSku).collect(Collectors.toSet());
        Map<String, Product> productsBySku = productRepo.findBySkuIn(skus).stream()
                .collect(Collectors.toMap(Product::getSku, Function.identity()));

        String quoteId = "Q-" + UUID.randomUUID().toString().substring(0, 12).toUpperCase();
        List<QuotedItem> quotedItems = new ArrayList<>();
        List<String> acquiredSoftLocks = new ArrayList<>();

        try {
            for (CartItem ci : sorted) {
                Product p = productsBySku.get(ci.getSku());
                if (p == null) {
                    throw new IllegalArgumentException("Product not found: " + ci.getSku());
                }
                StoreInventory inv = inventoryRepo.findByStoreIdAndSku(storeId, ci.getSku())
                        .orElseThrow(() -> new IllegalArgumentException("SKU not stocked at store: " + ci.getSku()));
                if (inv.getAvailableStock() < ci.getQuantity()) {
                    throw new IllegalStateException("Insufficient stock for " + p.getName() + " (available: " + inv.getAvailableStock() + ")");
                }

                // 5-minute Redis soft lock via setIfAbsent on checkout open
                String softLockKey = SOFT_LOCK_PREFIX + quoteId + ":" + ci.getSku();
                Boolean locked = redisTemplate.opsForValue().setIfAbsent(
                        softLockKey,
                        storeId + ":" + customerId + ":" + ci.getQuantity(),
                        SOFT_LOCK_TTL
                );
                if (Boolean.FALSE.equals(locked)) {
                    throw new IllegalStateException("Concurrent quote lock conflict for SKU " + ci.getSku());
                }
                acquiredSoftLocks.add(softLockKey);

                BigDecimal unitPrice = pricingService.effectiveUnitPrice(p, storeId, ci.getSku(), ci.getBatchId());
                BigDecimal lineTotal = unitPrice.multiply(BigDecimal.valueOf(ci.getQuantity()));
                quotedItems.add(new QuotedItem(
                        p.getSku(),
                        p.getName(),
                        p.getUnit(),
                        ci.getQuantity(),
                        unitPrice,
                        lineTotal,
                        ci.getBatchId(),
                        ci.getFreshnessTag()
                ));
            }
        } catch (RuntimeException ex) {
            acquiredSoftLocks.forEach(redisTemplate::delete);
            throw ex;
        }

        Instant now = Instant.now();
        CartQuote quote = new CartQuote(
                quoteId,
                customerId,
                storeId,
                quotedItems,
                bill.itemTotal(),
                bill.taxIncludedAmount(),
                bill.mrpSavings(),
                bill.deliveryFee(),
                bill.handlingFee(),
                bill.smallCartFee(),
                bill.surgeFee(),
                bill.discountAmount(),
                bill.appliedCoupon(),
                bill.bestPerkApplied(),
                bill.riderTip(),
                bill.grandTotal(),
                now.toString(),
                now.plus(QUOTE_TTL).toString(),
                now.plus(SOFT_LOCK_TTL).toString()
        );

        redisTemplate.opsForValue().set(QUOTE_PREFIX + quoteId, gson.toJson(quote), QUOTE_TTL);
        return quote;
    }

    public Optional<CartQuote> getQuote(String quoteId) {
        if (quoteId == null || quoteId.isBlank()) {
            return Optional.empty();
        }
        String raw = redisTemplate.opsForValue().get(QUOTE_PREFIX + quoteId.trim());
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(gson.fromJson(raw, CartQuote.class));
    }

    public CartQuote validateAndConsumeQuote(String quoteId, Long customerId) {
        CartQuote quote = getQuote(quoteId)
                .orElseThrow(() -> new IllegalStateException("Price quote expired or invalid. Please refresh your quote."));
        if (!customerId.equals(quote.customerId())) {
            throw new IllegalStateException("Quote does not belong to this customer");
        }
        if (Instant.now().isAfter(Instant.parse(quote.expiresAtIso()))) {
            redisTemplate.delete(QUOTE_PREFIX + quoteId);
            throw new IllegalStateException("Price quote expired after 10 minutes. Please re-lock your cart.");
        }
        return quote;
    }

    public void releaseQuoteLocks(CartQuote quote) {
        if (quote == null) {
            return;
        }
        redisTemplate.delete(QUOTE_PREFIX + quote.quoteId());
        for (QuotedItem item : quote.items()) {
            redisTemplate.delete(SOFT_LOCK_PREFIX + quote.quoteId() + ":" + item.sku());
        }
    }
}
