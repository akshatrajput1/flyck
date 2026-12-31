package com.flyck.realtime.controller;

import java.security.Principal;
import java.time.Duration;
import java.util.List;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.flyck.auth.entity.RiderProfile;
import com.flyck.order.entity.Order.OrderStatus;
import com.flyck.order.repository.OrderRepository;
import com.flyck.realtime.dto.LocationPingRequest;
import com.flyck.realtime.dto.RiderLocationEvent;
import com.flyck.realtime.service.LiveOpsService;

import io.jsonwebtoken.Claims;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
@Slf4j
public class LiveOpsController {

    private static final String PING_THROTTLE_PREFIX = "stomp:ping:throttle:";
    private static final Duration PING_THROTTLE_TTL = Duration.ofSeconds(2);

    private final LiveOpsService liveOpsService;
    private final OrderRepository orderRepo;
    private final StringRedisTemplate redisTemplate;

    @PostMapping("/rider/status")
    public RiderProfile toggleRiderOnline(
            @RequestAttribute("userId") Long riderId,
            @RequestParam boolean online) {
        return liveOpsService.setRiderOnlineStatus(riderId, online);
    }

    @PostMapping("/rider/location")
    public List<RiderLocationEvent> pingRiderLocation(
            @RequestAttribute("userId") Long riderId,
            @Valid @RequestBody LocationPingRequest req) {
        return liveOpsService.updateRiderLocation(riderId, req);
    }

    @MessageMapping("/rider/{orderId}/ping")
    public void handleRiderStompPing(
            @DestinationVariable String orderId,
            @Payload LocationPingRequest req,
            Principal principal) {
        if (!(principal instanceof UsernamePasswordAuthenticationToken auth)
                || !(auth.getDetails() instanceof Claims claims)) {
            return;
        }
        // Defense in depth: STOMP destinations are outside the HTTP security filter chain,
        // so verify the JWT role explicitly before accepting location telemetry.
        String role = claims.get("role", String.class);
        if (!"RIDER".equals(role)) {
            return;
        }
        Number userId = claims.get("userId", Number.class);
        if (userId == null || req == null || req.latitude() == null || req.longitude() == null) {
            return;
        }
        Long riderId = userId.longValue();
        if (!allowStompPing(riderId)) {
            return;
        }
        if (!isOrderAssignedToRider(orderId, riderId)) {
            return;
        }
        liveOpsService.updateRiderLocation(
                riderId,
                new LocationPingRequest(
                        req.latitude(),
                        req.longitude(),
                        orderId,
                        req.heading(),
                        req.speedKmh(),
                        req.etaSeconds()
                )
        );
    }

    private boolean allowStompPing(Long riderId) {
        try {
            Boolean acquired = redisTemplate.opsForValue()
                    .setIfAbsent(PING_THROTTLE_PREFIX + riderId, "1", PING_THROTTLE_TTL);
            return Boolean.TRUE.equals(acquired);
        } catch (Exception ex) {
            log.debug("Rider ping throttle unavailable: {}", ex.getMessage());
            return true;
        }
    }

    private boolean isOrderAssignedToRider(String orderRef, Long riderId) {
        return orderRepo.findByOrderReference(orderRef)
                .filter(order -> riderId.equals(order.getRiderId()))
                .map(order -> order.getStatus() == OrderStatus.PACKED
                        || order.getStatus() == OrderStatus.OUT_FOR_DELIVERY)
                .orElse(false);
    }
}
