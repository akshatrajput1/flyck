package com.flyck.inventory.repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.flyck.inventory.entity.StoreInventory;

import jakarta.persistence.LockModeType;

public interface StoreInventoryRepository extends JpaRepository<StoreInventory, Long> {

    List<StoreInventory> findByStoreId(Long storeId);

    Optional<StoreInventory> findByStoreIdAndSku(Long storeId, String sku);

    List<StoreInventory> findByStoreIdAndSkuIn(Long storeId, Collection<String> skus);

    List<StoreInventory> findBySkuOrderByAvailableStockDesc(String sku);

    @Query("SELECT COUNT(s) FROM StoreInventory s WHERE s.availableStock <= s.reorderLevel")
    long countLowStockItems();

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM StoreInventory s WHERE s.storeId = :storeId AND s.sku = :sku")
    Optional<StoreInventory> findByStoreIdAndSkuWithLock(
            @Param("storeId") Long storeId,
            @Param("sku") String sku
    );
}
