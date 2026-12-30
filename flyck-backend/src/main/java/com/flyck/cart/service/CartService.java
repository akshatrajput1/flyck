package com.flyck.cart.service;

import java.time.LocalDate;
import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.flyck.cart.dto.AddToCartRequest;
import com.flyck.cart.entity.CartItem;
import com.flyck.cart.repository.CartItemRepository;
import com.flyck.inventory.entity.InventoryBatch;
import com.flyck.inventory.entity.StoreInventory;
import com.flyck.inventory.repository.InventoryBatchRepository;
import com.flyck.inventory.repository.StoreInventoryRepository;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class CartService {

    private final CartItemRepository cartRepo;
    private final StoreInventoryRepository inventoryRepo;
    private final InventoryBatchRepository batchRepo;

    @Transactional
    public List<CartItem> updateCartItem(Long userId, AddToCartRequest req) {
        List<CartItem> existingItems = cartRepo.findByUserId(userId);

        boolean switchingStore = existingItems.stream()
                .anyMatch(item -> !item.getStoreId().equals(req.storeId()));
        if (switchingStore) {
            cartRepo.deleteByUserId(userId);
        }

        if (req.quantity() == 0) {
            cartRepo.findByUserIdAndSku(userId, req.sku()).ifPresent(cartRepo::delete);
            return cartRepo.findByUserId(userId);
        }

        StoreInventory inventory = inventoryRepo.findByStoreIdAndSku(req.storeId(), req.sku())
                .orElseThrow(() -> new IllegalArgumentException("Item not available in this store"));

        if (inventory.getAvailableStock() < req.quantity()) {
            throw new IllegalStateException("Only " + inventory.getAvailableStock() + " units left in stock");
        }

        LocalDate today = LocalDate.now();
        Long selectedBatchId = req.batchId();
        String freshnessTag = req.freshnessTag();
        if (selectedBatchId != null) {
            InventoryBatch batch = batchRepo.findById(selectedBatchId)
                    .filter(b -> b.getStoreId().equals(req.storeId()) && b.getSku().equals(req.sku()))
                    .orElseThrow(() -> new IllegalArgumentException("Selected batch is unavailable for this SKU"));
            if (batch.getExpiryDate() != null && batch.getExpiryDate().isBefore(today)) {
                throw new IllegalStateException("Selected batch " + batch.getBatchCode() + " has expired and cannot be sold");
            }
            if (batch.getAvailableQuantity() < req.quantity()) {
                throw new IllegalStateException("Only " + batch.getAvailableQuantity() + " units left in batch " + batch.getBatchCode());
            }
            freshnessTag = batch.computeFreshnessLabel();
        } else {
            // FEFO (First Expiry, First Out): choose earliest non-expired batch with sufficient quantity
            List<InventoryBatch> batches = batchRepo.findByStoreIdAndSkuOrderByExpiryDateAsc(req.storeId(), req.sku());
            InventoryBatch firstAvailable = batches.stream()
                    .filter(b -> b.getExpiryDate() == null || !b.getExpiryDate().isBefore(today))
                    .filter(b -> b.getAvailableQuantity() >= req.quantity())
                    .findFirst()
                    .orElse(null);
            if (firstAvailable != null) {
                selectedBatchId = firstAvailable.getId();
                if (freshnessTag == null || freshnessTag.isBlank()) {
                    freshnessTag = firstAvailable.computeFreshnessLabel();
                }
            }
        }

        CartItem item = cartRepo.findByUserIdAndSku(userId, req.sku())
                .orElseGet(() -> CartItem.builder()
                        .userId(userId)
                        .storeId(req.storeId())
                        .sku(req.sku())
                        .build());

        item.setQuantity(req.quantity());
        item.setBatchId(selectedBatchId);
        item.setFreshnessTag(freshnessTag);
        cartRepo.save(item);
        return cartRepo.findByUserId(userId);
    }

    public List<CartItem> getUserCart(Long userId) {
        return cartRepo.findByUserId(userId);
    }

    @Transactional
    public void clearCart(Long userId) {
        cartRepo.deleteByUserId(userId);
    }
}
