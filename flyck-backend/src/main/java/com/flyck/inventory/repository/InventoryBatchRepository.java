package com.flyck.inventory.repository;

import java.time.LocalDate;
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

    List<InventoryBatch> findByStoreIdAndSkuAndExpiryDateGreaterThanEqualOrderByExpiryDateAsc(
            Long storeId, String sku, LocalDate minExpiryDate);

    List<InventoryBatch> findByStoreIdAndSkuInAndAvailableQuantityGreaterThanOrderByExpiryDateAsc(
            Long storeId, Collection<String> skus, int minQty);

    List<InventoryBatch> findByStoreIdAndSkuInAndAvailableQuantityGreaterThanAndExpiryDateGreaterThanEqualOrderByExpiryDateAsc(
            Long storeId, Collection<String> skus, int minQty, LocalDate minExpiryDate);

    List<InventoryBatch> findByExpiryDateBeforeAndAvailableQuantityGreaterThan(
            LocalDate beforeDate, int minQty);

    List<InventoryBatch> findByExpiryDateBeforeAndAvailableQuantityGreaterThanOrderByExpiryDateAsc(
            LocalDate beforeDate, int minQty, org.springframework.data.domain.Pageable pageable);

    List<InventoryBatch> findByExpiryDateBetweenAndAvailableQuantityGreaterThanOrderByExpiryDateAsc(
            LocalDate fromDate, LocalDate toDate, int minQty);

    long countByExpiryDateBefore(LocalDate beforeDate);

    Optional<InventoryBatch> findByStoreIdAndSkuAndBatchCode(Long storeId, String sku, String batchCode);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT b FROM InventoryBatch b WHERE b.id = :id")
    Optional<InventoryBatch> lockById(@Param("id") Long id);

    @Query("""
            SELECT COALESCE(SUM(b.availableQuantity), 0)
            FROM InventoryBatch b
            WHERE b.storeId = :storeId
              AND b.sku = :sku
              AND b.expiryDate >= :today
            """)
    int sumNonExpiredAvailableQty(
            @Param("storeId") Long storeId,
            @Param("sku") String sku,
            @Param("today") LocalDate today);
}
