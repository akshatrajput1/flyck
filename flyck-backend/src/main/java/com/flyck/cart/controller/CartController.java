package com.flyck.cart.controller;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.flyck.cart.dto.AddToCartRequest;
import com.flyck.cart.dto.BillPreviewDto;
import com.flyck.cart.dto.CartItemDto;
import com.flyck.cart.dto.CartQuote;
import com.flyck.cart.entity.CartItem;
import com.flyck.cart.service.CartService;
import com.flyck.cart.service.PricingEngineService;
import com.flyck.cart.service.PricingService;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/v1/cart")
@RequiredArgsConstructor
public class CartController {

    private final CartService cartService;
    private final PricingService pricingService;
    private final PricingEngineService pricingEngineService;

    @PostMapping("/items")
    public ResponseEntity<?> addOrUpdateItem(
            @RequestAttribute("userId") Long userId,
            @Valid @RequestBody AddToCartRequest req) {
        try {
            return ResponseEntity.ok(cartService.enrichCartItems(cartService.updateCartItem(userId, req)));
        } catch (IllegalStateException | IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @GetMapping
    public List<CartItemDto> getMyCart(@RequestAttribute("userId") Long userId) {
        return cartService.enrichCartItems(cartService.getUserCart(userId));
    }

    @GetMapping("/bill-preview")
    public BillPreviewDto getBillPreview(
            @RequestAttribute("userId") Long userId,
            @RequestParam(required = false) String couponCode,
            @RequestParam(required = false) BigDecimal riderTip) {
        List<CartItem> items = cartService.getUserCart(userId);
        return pricingService.calculateBill(items, couponCode, riderTip);
    }

    @PostMapping("/quote")
    public CartQuote createQuoteLock(
            @RequestAttribute("userId") Long userId,
            @RequestParam(required = false) String couponCode,
            @RequestParam(required = false) BigDecimal riderTip) {
        return pricingEngineService.createLockedQuote(userId, couponCode, riderTip);
    }

    @DeleteMapping
    public ResponseEntity<?> clearMyCart(@RequestAttribute("userId") Long userId) {
        cartService.clearCart(userId);
        return ResponseEntity.ok(Map.of("message", "Cart cleared"));
    }
}
