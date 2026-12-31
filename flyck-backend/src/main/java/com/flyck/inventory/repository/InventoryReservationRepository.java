package com.flyck.inventory.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

import com.flyck.inventory.entity.InventoryReservation;
import com.flyck.inventory.entity.InventoryReservation.ReservationStatus;

import jakarta.persistence.LockModeType;

public interface InventoryReservationRepository extends JpaRepository<InventoryReservation, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    List<InventoryReservation> findByOrderReference(String orderReference);

    Optional<InventoryReservation> findByOrderReferenceAndSku(String orderReference, String sku);

    List<InventoryReservation> findByOrderReferenceAndStatus(String orderReference, ReservationStatus status);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    List<InventoryReservation> findByStatusAndExpiresAtBeforeOrderByStoreIdAscSkuAsc(
            ReservationStatus status, LocalDateTime now, Pageable pageable);

    long countByStatus(ReservationStatus status);
}
