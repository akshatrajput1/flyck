package com.flyck.sharedcart.controller;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.flyck.sharedcart.dto.SharedCartDtos.SharedCartSession;
import com.flyck.sharedcart.service.SharedCartService;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/v1/shared-cart")
@RequiredArgsConstructor
public class SharedCartController {

    private final SharedCartService sharedCartService;

    public record CreateSharedCartRequest(@NotNull Long storeId) {}

    public record JoinSharedCartRequest(String inviteCode) {}

    public record SharedCartItemRequest(@NotBlank @Size(max = 64) String sku, @Min(0) @Max(50) int quantity) {}

    public record PayShareRequest(
            @Size(max = 300) String deliveryAddress,
            @DecimalMin("-90.0") @DecimalMax("90.0") Double deliveryLat,
            @DecimalMin("-180.0") @DecimalMax("180.0") Double deliveryLng) {}

    @PostMapping
    public SharedCartSession create(
            @RequestAttribute("userId") Long userId,
            @Valid @RequestBody CreateSharedCartRequest req) {
        return sharedCartService.createSession(userId, req.storeId());
    }

    @GetMapping("/{sessionId}")
    public SharedCartSession get(
            @PathVariable String sessionId,
            @RequestAttribute("userId") Long userId,
            @RequestAttribute("role") String role) {
        SharedCartSession session = sharedCartService.getSession(sessionId);
        enforceMemberOrAdmin(session, userId, role);
        return session;
    }

    @PostMapping("/{sessionId}/join")
    public SharedCartSession join(
            @PathVariable String sessionId,
            @RequestAttribute("userId") Long userId,
            @RequestParam(required = false) String inviteCode,
            @RequestBody(required = false) JoinSharedCartRequest body) {
        String code = (inviteCode != null && !inviteCode.isBlank())
                ? inviteCode
                : (body != null ? body.inviteCode() : null);
        return sharedCartService.joinSession(sessionId, userId, code);
    }

    @PostMapping("/{sessionId}/items")
    public SharedCartSession updateItem(
            @PathVariable String sessionId,
            @RequestAttribute("userId") Long userId,
            @RequestAttribute("role") String role,
            @Valid @RequestBody SharedCartItemRequest req) {
        SharedCartSession session = sharedCartService.getSession(sessionId);
        enforceMemberOrAdmin(session, userId, role);
        return sharedCartService.upsertItem(sessionId, userId, req.sku(), req.quantity());
    }

    @PostMapping("/{sessionId}/lock-split")
    public SharedCartSession lockAndSplit(
            @PathVariable String sessionId,
            @RequestAttribute("userId") Long userId,
            @RequestAttribute("role") String role,
            @RequestParam(defaultValue = "EQUAL") String splitMode) {
        SharedCartSession session = sharedCartService.getSession(sessionId);
        if (!"ADMIN".equals(role) && !userId.equals(session.hostUserId())) {
            throw new AccessDeniedException("Only the shared cart host can lock and split the bill");
        }
        return sharedCartService.lockAndSplitUpi(sessionId, userId, splitMode);
    }

    @PostMapping("/{sessionId}/pay-share")
    public SharedCartSession payMyShare(
            @PathVariable String sessionId,
            @RequestAttribute("userId") Long userId,
            @RequestAttribute("role") String role,
            @Valid @RequestBody(required = false) PayShareRequest req) {
        SharedCartSession session = sharedCartService.getSession(sessionId);
        enforceMemberOrAdmin(session, userId, role);
        return sharedCartService.markMemberSharePaid(
                sessionId,
                userId,
                req != null ? req.deliveryAddress() : null,
                req != null ? req.deliveryLat() : null,
                req != null ? req.deliveryLng() : null
        );
    }

    private void enforceMemberOrAdmin(SharedCartSession session, Long userId, String role) {
        if ("ADMIN".equals(role)) {
            return;
        }
        boolean isMember = session.members().stream().anyMatch(m -> userId.equals(m.userId()));
        if (!isMember) {
            throw new AccessDeniedException("Join this shared cart session first using its invite code");
        }
    }
}
