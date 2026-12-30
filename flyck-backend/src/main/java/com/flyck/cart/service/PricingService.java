package com.flyck.cart.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import com.flyck.cart.dto.BillPreviewDto;
import com.flyck.cart.entity.CartItem;
import com.flyck.catalog.entity.Product;
import com.flyck.catalog.repository.ProductRepository;
import com.flyck.inventory.entity.InventoryBatch;
import com.flyck.inventory.repository.InventoryBatchRepository;
import com.flyck.promo.entity.Coupon;
import com.flyck.promo.entity.Coupon.DiscountType;
import com.flyck.promo.repository.CouponRepository;
import com.flyck.store.entity.DarkStore;
import com.flyck.store.repository.DarkStoreRepository;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class PricingService {

    public static final BigDecimal FREE_DELIVERY_THRESHOLD = new BigDecimal("199.00");
    public static final BigDecimal STANDARD_DELIVERY_FEE = new BigDecimal("25.00");
    public static final BigDecimal HANDLING_FEE = new BigDecimal("4.00");
    public static final BigDecimal SMALL_CART_THRESHOLD = new BigDecimal("99.00");
    public static final BigDecimal SMALL_CART_FEE = new BigDecimal("20.00");

    private final ProductRepository productRepo;
    private final DarkStoreRepository storeRepo;
    private final CouponRepository couponRepo;

    @Autowired(required = false)
    private InventoryBatchRepository batchRepo;

    /**
     * Authoritative unit price for a SKU at a store, honoring any active clearance markdown
     * on the explicit batch or on the earliest-expiring (FEFO) batch with stock.
     */
    public BigDecimal effectiveUnitPrice(Product product, Long storeId, String sku, Long batchId) {
        if (product == null) {
            return BigDecimal.ZERO;
        }
        BigDecimal base = product.getSellingPrice();
        if (base == null || batchRepo == null) {
            return base;
        }
        try {
            LocalDate today = LocalDate.now();
            InventoryBatch batch = null;
            if (batchId != null) {
                batch = batchRepo.findById(batchId)
                        .filter(b -> (storeId == null || storeId.equals(b.getStoreId()))
                                && (sku == null || sku.equals(b.getSku())))
                        .filter(b -> b.getExpiryDate() == null || !b.getExpiryDate().isBefore(today))
                        .orElse(null);
            } else if (storeId != null && sku != null) {
                batch = batchRepo.findByStoreIdAndSkuOrderByExpiryDateAsc(storeId, sku).stream()
                        .filter(b -> b.getExpiryDate() == null || !b.getExpiryDate().isBefore(today))
                        .filter(b -> b.getAvailableQuantity() != null && b.getAvailableQuantity() > 0)
                        .findFirst()
                        .orElse(null);
            }
            if (batch != null && batch.hasClearance()) {
                return InventoryBatch.applyClearance(base, batch.getClearanceDiscountPct());
            }
        } catch (RuntimeException ignored) {
            // Batch lookup is best-effort; fall back to base shelf price.
        }
        return base;
    }

    public BillPreviewDto calculateBill(List<CartItem> cartItems, String couponCode, BigDecimal tipInput) {
        BigDecimal tip = (tipInput != null && tipInput.compareTo(BigDecimal.ZERO) > 0)
                ? tipInput.setScale(2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO;

        if (cartItems.isEmpty()) {
            return new BillPreviewDto(
                    0, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO,
                    FREE_DELIVERY_THRESHOLD, FREE_DELIVERY_THRESHOLD,
                    BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, null,
                    BigDecimal.ZERO, null, null, null, tip, BigDecimal.ZERO
            );
        }

        Set<String> skus = cartItems.stream().map(CartItem::getSku).collect(Collectors.toSet());
        Map<String, Product> products = productRepo.findBySkuIn(skus).stream()
                .collect(Collectors.toMap(Product::getSku, Function.identity()));

        int totalUnits = 0;
        BigDecimal itemTotal = BigDecimal.ZERO;
        BigDecimal taxIncludedAmount = BigDecimal.ZERO;
        BigDecimal mrpSavings = BigDecimal.ZERO;

        for (CartItem item : cartItems) {
            Product p = products.get(item.getSku());
            if (p == null) {
                continue;
            }
            BigDecimal qty = BigDecimal.valueOf(item.getQuantity());
            BigDecimal unitPrice = effectiveUnitPrice(p, item.getStoreId(), item.getSku(), item.getBatchId());
            BigDecimal lineTotal = unitPrice.multiply(qty);
            totalUnits += item.getQuantity();
            itemTotal = itemTotal.add(lineTotal);

            BigDecimal gstRate = p.getGstRate() != null ? p.getGstRate() : new BigDecimal("5.00");
            if (gstRate.compareTo(BigDecimal.ZERO) > 0) {
                BigDecimal divisor = BigDecimal.valueOf(100).add(gstRate);
                BigDecimal includedTax = lineTotal.multiply(gstRate).divide(divisor, 2, RoundingMode.HALF_UP);
                taxIncludedAmount = taxIncludedAmount.add(includedTax);
            }

            if (p.getMrp().compareTo(unitPrice) > 0) {
                mrpSavings = mrpSavings.add(p.getMrp().subtract(unitPrice).multiply(qty));
            }
        }

        BigDecimal deliveryFee = itemTotal.compareTo(FREE_DELIVERY_THRESHOLD) >= 0
                ? BigDecimal.ZERO
                : STANDARD_DELIVERY_FEE;
        BigDecimal amountForFreeDelivery = itemTotal.compareTo(FREE_DELIVERY_THRESHOLD) >= 0
                ? BigDecimal.ZERO
                : FREE_DELIVERY_THRESHOLD.subtract(itemTotal);

        BigDecimal smallCartFee = itemTotal.compareTo(SMALL_CART_THRESHOLD) < 0
                ? SMALL_CART_FEE
                : BigDecimal.ZERO;

        DarkStore store = storeRepo.findById(cartItems.get(0).getStoreId()).orElse(null);
        BigDecimal surgeFee = store != null ? store.effectiveSurgeFee() : BigDecimal.ZERO;
        String surgeReason = (store != null && surgeFee.compareTo(BigDecimal.ZERO) > 0)
                ? (store.getSurgeReason() != null ? store.getSurgeReason() : "High demand surge")
                : null;

        BigDecimal discountAmount = BigDecimal.ZERO;
        String appliedCoupon = null;
        String couponMessage = null;
        String bestPerkApplied = deliveryFee.compareTo(BigDecimal.ZERO) == 0 ? "Free Delivery Unlocked" : null;

        if (couponCode != null && !couponCode.isBlank()) {
            String normalized = couponCode.trim().toUpperCase(Locale.ROOT);
            var couponOpt = couponRepo.findByCodeIgnoreCaseAndActiveTrue(normalized);
            if (couponOpt.isEmpty()) {
                couponMessage = "Invalid or inactive coupon code";
            } else {
                Coupon coupon = couponOpt.get();
                if (coupon.getExpiresAt() != null && coupon.getExpiresAt().isBefore(LocalDateTime.now())) {
                    couponMessage = "Coupon has expired";
                } else if (itemTotal.compareTo(coupon.getMinOrderAmount()) < 0) {
                    couponMessage = "Add ₹" + coupon.getMinOrderAmount().subtract(itemTotal)
                            + " more to unlock " + coupon.getCode();
                } else {
                    discountAmount = computeDiscount(coupon, itemTotal);
                    appliedCoupon = coupon.getCode();
                    couponMessage = "Saved ₹" + discountAmount + " with " + coupon.getCode();
                    bestPerkApplied = "Coupon " + coupon.getCode() + " (-₹" + discountAmount + ")";
                }
            }
        } else {
            // Auto-apply best eligible active perk/coupon
            LocalDateTime now = LocalDateTime.now();
            Coupon bestCoupon = null;
            BigDecimal bestDiscount = BigDecimal.ZERO;
            for (Coupon candidate : couponRepo.findByActiveTrueOrderByMinOrderAmountAsc()) {
                if (candidate.getExpiresAt() != null && candidate.getExpiresAt().isBefore(now)) {
                    continue;
                }
                if (itemTotal.compareTo(candidate.getMinOrderAmount()) >= 0) {
                    BigDecimal d = computeDiscount(candidate, itemTotal);
                    if (d.compareTo(bestDiscount) > 0) {
                        bestDiscount = d;
                        bestCoupon = candidate;
                    }
                }
            }
            if (bestCoupon != null && bestDiscount.compareTo(BigDecimal.ZERO) > 0) {
                discountAmount = bestDiscount;
                appliedCoupon = bestCoupon.getCode();
                couponMessage = "Auto-applied best perk: " + bestCoupon.getCode() + " (saved ₹" + bestDiscount + ")";
                bestPerkApplied = (deliveryFee.compareTo(BigDecimal.ZERO) == 0 ? "Free Delivery + " : "")
                        + bestCoupon.getCode() + " (-₹" + bestDiscount + ")";
            }
        }

        BigDecimal grandTotal = itemTotal
                .subtract(discountAmount)
                .add(deliveryFee)
                .add(HANDLING_FEE)
                .add(smallCartFee)
                .add(surgeFee)
                .add(tip)
                .max(BigDecimal.ZERO)
                .setScale(2, RoundingMode.HALF_UP);

        return new BillPreviewDto(
                totalUnits,
                itemTotal.setScale(2, RoundingMode.HALF_UP),
                taxIncludedAmount.setScale(2, RoundingMode.HALF_UP),
                mrpSavings.setScale(2, RoundingMode.HALF_UP),
                deliveryFee,
                FREE_DELIVERY_THRESHOLD,
                amountForFreeDelivery,
                HANDLING_FEE,
                smallCartFee,
                surgeFee,
                surgeReason,
                discountAmount,
                appliedCoupon,
                couponMessage,
                bestPerkApplied,
                tip,
                grandTotal
        );
    }

    private BigDecimal computeDiscount(Coupon coupon, BigDecimal itemTotal) {
        BigDecimal raw;
        if (coupon.getDiscountType() == DiscountType.FLAT) {
            raw = coupon.getDiscountValue();
        } else {
            raw = itemTotal.multiply(coupon.getDiscountValue())
                    .divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
            if (coupon.getMaxDiscount() != null && raw.compareTo(coupon.getMaxDiscount()) > 0) {
                raw = coupon.getMaxDiscount();
            }
        }
        return raw.min(itemTotal).setScale(2, RoundingMode.HALF_UP);
    }
}
