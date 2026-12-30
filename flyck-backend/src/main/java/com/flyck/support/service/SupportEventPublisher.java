package com.flyck.support.service;

import java.time.LocalDateTime;

import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;

import com.flyck.support.entity.SupportTicket;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Broadcasts live support queue updates to the ADMIN-only STOMP topic /topic/admin/support.
 * WebSocketConfig.canSubscribe enforces that only ADMIN tokens may subscribe.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SupportEventPublisher {

    public static final String ADMIN_SUPPORT_TOPIC = "/topic/admin/support";

    private final SimpMessagingTemplate messagingTemplate;

    public record AdminSupportEvent(
            String type,
            String ticketRef,
            String orderReference,
            Long customerId,
            String priority,
            String riskFlag,
            String summary,
            String status,
            String timestamp) {
    }

    public void publishTicketEvent(String type, SupportTicket ticket) {
        if (ticket == null) {
            return;
        }
        publish(new AdminSupportEvent(
                type,
                ticket.getTicketRef(),
                ticket.getOrderReference(),
                ticket.getCustomerId(),
                ticket.getAiPriority() != null ? ticket.getAiPriority() : ticket.getRiskTier(),
                ticket.getRiskFlag(),
                ticket.getAiSummary(),
                ticket.getStatus() != null ? ticket.getStatus().name() : null,
                LocalDateTime.now().toString()));
    }

    public void publish(AdminSupportEvent event) {
        if (event == null) {
            return;
        }
        try {
            messagingTemplate.convertAndSend(ADMIN_SUPPORT_TOPIC, event);
        } catch (RuntimeException ex) {
            log.warn("Failed to broadcast support event for {}: {}", event.ticketRef(), ex.getMessage());
        }
    }
}
