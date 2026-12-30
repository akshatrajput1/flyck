package com.flyck.admin.controller;

import java.math.BigDecimal;
import java.util.List;

import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.flyck.promo.repository.CouponRepository;
import com.flyck.store.entity.DarkStore;
import com.flyck.store.repository.DarkStoreRepository;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/v1/admin")
@RequiredArgsConstructor
public class AdminStoreOperationsController {

    private final DarkStoreRepository storeRepo;
    private final CouponRepository couponRepo;

    public record StoreOperationsRequest(
            Boolean open,
            @DecimalMin("0.00") @DecimalMax("500.00") BigDecimal surgeFee,
            @Size(max = 120) String surgeReason
            ) {}

    @GetMapping("/stores")
    public List<DarkStore> getAllStores() {
        return storeRepo.findAll();
    }

    @PostMapping("/stores/{storeId}/operations")
    public DarkStore updateStoreOperations(
            @PathVariable Long storeId,
            @Valid @RequestBody StoreOperationsRequest req) {
        DarkStore store = storeRepo.findById(storeId)
                .orElseThrow(() -> new IllegalArgumentException("Dark store not found: " + storeId));
        if (req.open() != null) {
            store.setOpen(req.open());
        }
        if (req.surgeFee() != null) {
            store.setSurgeFee(req.surgeFee().max(BigDecimal.ZERO));
        }
        store.setSurgeReason(
                (req.surgeFee() != null && req.surgeFee().compareTo(BigDecimal.ZERO) > 0)
                ? (req.surgeReason() != null && !req.surgeReason().isBlank() ? req.surgeReason().trim() : "High demand surge")
                : null
        );
        return storeRepo.save(store);
    }

    @DeleteMapping("/coupons/{couponId}")
    public void deactivateCoupon(@PathVariable Long couponId) {
        var coupon = couponRepo.findById(couponId)
                .orElseThrow(() -> new IllegalArgumentException("Coupon not found: " + couponId));
        coupon.setActive(false);
        couponRepo.save(coupon);
    }
}
