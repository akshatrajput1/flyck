package com.flyck.inventory.repository;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import com.flyck.inventory.entity.InventoryLedger;

public interface InventoryLedgerRepository extends JpaRepository<InventoryLedger, Long> {

    Page<InventoryLedger> findByStoreIdOrderByIdDesc(Long storeId, Pageable pageable);
}
