package com.flyck.realtime.controller;

import java.security.Principal;
import java.util.List;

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
import com.flyck.realtime.dto.LocationPingRequest;
import com.flyck.realtime.dto.RiderLocationEvent;
import com.flyck.realtime.service.LiveOpsService;

import io.jsonwebtoken.Claims;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
public class LiveOpsController {

    private final LiveOpsService liveOpsService;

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
        if (principal instanceof UsernamePasswordAuthenticationToken auth
                && auth.getDetails() instanceof Claims claims) {
            Number userId = claims.get("userId", Number.class);
            if (userId != null && req.latitude() != null && req.longitude() != null) {
                liveOpsService.updateRiderLocation(
                        userId.longValue(),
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
        }
    }
}
