package com.flyck.support.repository;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.flyck.support.entity.SupportTicket;

import jakarta.persistence.LockModeType;

public interface SupportTicketRepository extends JpaRepository<SupportTicket, Long> {

    List<SupportTicket> findByCustomerIdOrderByCreatedAtDesc(Long customerId);

    List<SupportTicket> findAllByOrderByCreatedAtDesc();

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT t FROM SupportTicket t WHERE t.ticketRef = :ref")
    Optional<SupportTicket> lockByTicketRef(@Param("ref") String ref);

    @Query("SELECT COALESCE(SUM(t.refundAmount), 0) FROM SupportTicket t WHERE t.orderReference = :ref")
    BigDecimal sumRefunds(@Param("ref") String ref);

    boolean existsByOrderReferenceAndSku(String orderReference, String sku);

    List<SupportTicket> findByImagePhashIsNotNull();

    java.util.Optional<SupportTicket> findByChatSessionId(Long chatSessionId);

    List<SupportTicket> findByCustomerIdAndOrderReferenceOrderByCreatedAtDesc(Long customerId, String orderReference);
}
