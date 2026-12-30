package com.flyck.support.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import com.flyck.support.entity.SupportChatMessage;

public interface SupportChatMessageRepository extends JpaRepository<SupportChatMessage, Long> {

    List<SupportChatMessage> findBySessionIdOrderByIdAsc(Long sessionId);

    List<SupportChatMessage> findTop12BySessionIdOrderByIdDesc(Long sessionId);

    List<SupportChatMessage> findTop8BySessionIdOrderByIdDesc(Long sessionId);
}
