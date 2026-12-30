package com.flyck.inventory.repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.flyck.inventory.entity.InventoryBatch;

import jakarta.persistence.LockModeType;

public interface InventoryBatchRepository extends JpaRepository<InventoryBatch, Long> {

    List<InventoryBatch> findByStoreIdAndSkuOrderByExpiryDateAsc(Long storeId, String sku);

    List<InventoryBatch> findByStoreIdAndSkuInAndAvailableQuantityGreaterThanOrderByExpiryDateAsc(
            Long storeId, Collection<String> skus, int minQty);

    Optional<InventoryBatch> findByStoreIdAndSkuAndBatchCode(Long storeId, String sku, String batchCode);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT b FROM InventoryBatch b WHERE b.id = :id")
    Optional<InventoryBatch> lockById(@Param("id") Long id);
}
