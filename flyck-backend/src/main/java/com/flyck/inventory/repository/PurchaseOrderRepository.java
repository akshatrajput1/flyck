package com.flyck.inventory.repository;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.flyck.inventory.entity.PurchaseOrder;
import com.flyck.inventory.entity.PurchaseOrder.PoStatus;

import jakarta.persistence.LockModeType;

public interface PurchaseOrderRepository extends JpaRepository<PurchaseOrder, Long> {

    Optional<PurchaseOrder> findByPoNumber(String poNumber);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM PurchaseOrder p WHERE p.poNumber = :poNumber")
    Optional<PurchaseOrder> findByPoNumberWithLock(@Param("poNumber") String poNumber);

    long countByStatusNot(PoStatus status);

    long countByStatusIn(Collection<PoStatus> statuses);

    List<PurchaseOrder> findByStatusInOrderByCreatedAtAsc(Collection<PoStatus> statuses);

    List<PurchaseOrder> findByStoreIdAndSkuAndStatusIn(Long storeId, String sku, Collection<PoStatus> statuses);

    List<PurchaseOrder> findByStoreIdAndSkuInAndStatusIn(Long storeId, Collection<String> skus, Collection<PoStatus> statuses);

    Page<PurchaseOrder> findByStoreIdOrderByIdDesc(Long storeId, Pageable pageable);

    Page<PurchaseOrder> findByStatusOrderByIdDesc(PoStatus status, Pageable pageable);

    Page<PurchaseOrder> findByStoreIdAndStatusOrderByIdDesc(Long storeId, PoStatus status, Pageable pageable);

    @Query("""
            SELECT COALESCE(SUM(GREATEST(p.orderedQuantity - p.receivedQty, 0)), 0)
            FROM PurchaseOrder p
            WHERE p.storeId = :storeId
              AND p.sku = :sku
              AND p.status IN :openStatuses
            """)
    int sumOpenRemainingQty(
            @Param("storeId") Long storeId,
            @Param("sku") String sku,
            @Param("openStatuses") Collection<PoStatus> openStatuses);

    @Query("""
            SELECT p FROM PurchaseOrder p
            WHERE p.status IN :openStatuses
              AND p.updatedAt <= :cutoff
            ORDER BY p.updatedAt ASC
            """)
    List<PurchaseOrder> findStaleOpenForSimulator(
            @Param("openStatuses") Collection<PoStatus> openStatuses,
            @Param("cutoff") LocalDateTime cutoff);
}
