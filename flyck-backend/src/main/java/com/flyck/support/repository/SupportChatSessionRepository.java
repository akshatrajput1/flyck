package com.flyck.support.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import com.flyck.support.entity.SupportChatSession;

public interface SupportChatSessionRepository extends JpaRepository<SupportChatSession, Long> {

    Optional<SupportChatSession> findByIdAndUserId(Long id, Long userId);

    List<SupportChatSession> findTop10ByUserIdOrderByUpdatedAtDesc(Long userId);

    List<SupportChatSession> findByEscalatedTicketIdIn(List<Long> ticketIds);
}
