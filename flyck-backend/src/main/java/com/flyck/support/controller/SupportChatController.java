package com.flyck.support.controller;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.flyck.support.dto.SupportChatDtos.ConfirmCancelRequest;
import com.flyck.support.dto.SupportChatDtos.CreateSessionRequest;
import com.flyck.support.dto.SupportChatDtos.SendMessageRequest;
import com.flyck.support.dto.SupportChatDtos.SessionResponse;
import com.flyck.support.dto.SupportChatDtos.TurnResponse;
import com.flyck.support.service.SupportAgentService;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

/**
 * Customer-facing AI Support chat endpoints. The authenticated userId comes from Spring
 * Security's request attributes (set by JwtAuthFilter), never from the request body.
 */
@RestController
@RequestMapping("/api/v1/support/chat")
@PreAuthorize("hasRole('CUSTOMER')")
@RequiredArgsConstructor
public class SupportChatController {

    private final SupportAgentService agentService;

    @PostMapping("/sessions")
    public SessionResponse startSession(
            @RequestAttribute("userId") Long userId,
            @Valid @RequestBody(required = false) CreateSessionRequest req) {
        return agentService.startSession(userId, req != null ? req.activeOrderRef() : null);
    }

    @GetMapping("/sessions/{sessionId}")
    public SessionResponse getSession(
            @RequestAttribute("userId") Long userId,
            @PathVariable Long sessionId) {
        return agentService.getSession(userId, sessionId);
    }

    @PostMapping("/sessions/{sessionId}/messages")
    public TurnResponse sendMessage(
            @RequestAttribute("userId") Long userId,
            @PathVariable Long sessionId,
            @Valid @RequestBody SendMessageRequest req) {
        return agentService.handleMessage(userId, sessionId, req.message(),
                Boolean.TRUE.equals(req.escalate()));
    }

    @PostMapping("/sessions/{sessionId}/confirm-cancel")
    public TurnResponse confirmCancel(
            @RequestAttribute("userId") Long userId,
            @PathVariable Long sessionId,
            @Valid @RequestBody ConfirmCancelRequest req) {
        return agentService.confirmCancel(userId, sessionId, req.orderRef());
    }
}
