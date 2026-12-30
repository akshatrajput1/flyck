package com.flyck.inventory.repository;

import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import com.flyck.inventory.entity.PurchaseOrder;
import com.flyck.inventory.entity.PurchaseOrder.PoStatus;

public interface PurchaseOrderRepository extends JpaRepository<PurchaseOrder, Long> {

    Optional<PurchaseOrder> findByPoNumber(String poNumber);

    long countByStatusNot(PoStatus status);

    Page<PurchaseOrder> findByStoreIdOrderByIdDesc(Long storeId, Pageable pageable);
}
