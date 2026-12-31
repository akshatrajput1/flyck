package com.flyck.order.repository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.query.Param;

import com.flyck.order.entity.Order;
import com.flyck.order.entity.Order.OrderStatus;
import com.flyck.order.entity.Order.PaymentStatus;

import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;

public interface OrderRepository extends JpaRepository<Order, Long> {

    Optional<Order> findByOrderReference(String orderReference);

    Optional<Order> findByPaymentTransactionId(String paymentTransactionId);

    List<Order> findByCustomerIdOrderByCreatedAtDesc(Long customerId);

    List<Order> findByStoreIdAndStatusInOrderByCreatedAtAsc(Long storeId, Collection<OrderStatus> statuses);

    List<Order> findByRiderIdAndStatusInOrderByCreatedAtAsc(Long riderId, Collection<OrderStatus> statuses);

    // Candidate lookup runs outside a transaction; each order is re-read and locked
    // under its own short REQUIRES_NEW transaction before any state change.
    List<Order> findByStatusAndCreatedAtBefore(OrderStatus status, LocalDateTime cutoff);

    // Candidate lookup for the stranded-PACKED sweep; each order is locked in its own REQUIRES_NEW tx.
    List<Order> findByStatusAndRiderIdIsNullOrderByCreatedAtAsc(OrderStatus status, Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM Order o WHERE o.orderReference = :ref")
    Optional<Order> lockByOrderReference(@Param("ref") String ref);

    boolean existsByOrderReferenceAndCustomerId(String orderReference, Long customerId);

    long countByStatus(OrderStatus status);

    long countByStatusIn(Collection<OrderStatus> statuses);

    @Query("SELECT COALESCE(SUM(o.totalAmount), 0) FROM Order o WHERE o.paymentStatus = :status")
    BigDecimal sumTotalAmountByPaymentStatus(@Param("status") PaymentStatus status);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(
            @QueryHint(name = "jakarta.persistence.lock.timeout", value = "-2"))
    @Query("""
        SELECT o FROM Order o
        WHERE o.status = com.flyck.order.entity.Order$OrderStatus.PACKED
          AND o.riderId IS NULL
        ORDER BY o.createdAt ASC
        """)
    List<Order> lockOldestUnassignedPackedOrder(Pageable pageable);
}
