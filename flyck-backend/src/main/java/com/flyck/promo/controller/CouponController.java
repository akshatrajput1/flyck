package com.flyck.promo.controller;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.flyck.promo.entity.Coupon;
import com.flyck.promo.entity.Coupon.DiscountType;
import com.flyck.promo.repository.CouponRepository;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/v1/coupons")
@RequiredArgsConstructor
public class CouponController {

    private final CouponRepository couponRepo;

    public record CreateCouponRequest(
            @NotBlank @Size(min = 3, max = 32) String code,
            @NotBlank @Size(max = 120) String title,
            @NotNull DiscountType discountType,
            @NotNull @DecimalMin("0.01") BigDecimal discountValue,
            @DecimalMin("0.01") BigDecimal maxDiscount,
            @NotNull @DecimalMin("0.00") BigDecimal minOrderAmount,
            Boolean active,
            LocalDateTime expiresAt
            ) {}

    @GetMapping
    public List<Coupon> getActiveCoupons() {
        LocalDateTime now = LocalDateTime.now();
        return couponRepo.findByActiveTrueOrderByMinOrderAmountAsc().stream()
                .filter(c -> c.getExpiresAt() == null || c.getExpiresAt().isAfter(now))
                .toList();
    }

    @PostMapping
    @PreAuthorize("hasRole('ADMIN')")
    public Coupon createCoupon(@Valid @RequestBody CreateCouponRequest req) {
        if (req.discountType() == DiscountType.PERCENT && req.discountValue().compareTo(new BigDecimal("90")) > 0) {
            throw new IllegalArgumentException("Percent discount cannot exceed 90%");
        }
        String normalizedCode = req.code().trim().toUpperCase(Locale.ROOT);
        Coupon coupon = Coupon.builder()
                .code(normalizedCode)
                .title(req.title().trim())
                .discountType(req.discountType())
                .discountValue(req.discountValue())
                .maxDiscount(req.maxDiscount())
                .minOrderAmount(req.minOrderAmount())
                .active(req.active() == null || req.active())
                .expiresAt(req.expiresAt())
                .build();
        return couponRepo.save(coupon);
    }
}
