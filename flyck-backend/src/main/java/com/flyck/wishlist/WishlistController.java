package com.flyck.wishlist;

import java.util.List;
import java.util.Map;

import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/v1/wishlist")
@RequiredArgsConstructor
public class WishlistController {

    private final WishlistRepository wishlistRepo;

    @GetMapping
    public List<String> getMyWishlistSkus(@RequestAttribute("userId") Long userId) {
        return wishlistRepo.findByUserIdOrderByCreatedAtDesc(userId).stream()
                .map(WishlistItem::getSku)
                .toList();
    }

    @PostMapping("/{sku}")
    @Transactional
    public Map<String, Object> toggle(
            @RequestAttribute("userId") Long userId,
            @PathVariable String sku) {
        String clean = sku.trim();
        var existing = wishlistRepo.findByUserIdAndSku(userId, clean);
        if (existing.isPresent()) {
            wishlistRepo.delete(existing.get());
            return Map.of("sku", clean, "saved", false);
        }
        wishlistRepo.save(WishlistItem.builder().userId(userId).sku(clean).build());
        return Map.of("sku", clean, "saved", true);
    }

    @DeleteMapping("/{sku}")
    @Transactional
    public Map<String, Object> remove(
            @RequestAttribute("userId") Long userId,
            @PathVariable String sku) {
        wishlistRepo.findByUserIdAndSku(userId, sku.trim()).ifPresent(wishlistRepo::delete);
        return Map.of("sku", sku.trim(), "saved", false);
    }
}
