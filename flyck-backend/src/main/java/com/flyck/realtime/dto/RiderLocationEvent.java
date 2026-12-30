package com.flyck.realtime.dto;

public record RiderLocationEvent(
        String orderReference,
        Long riderId,
        Double latitude,
        Double longitude,
        Double remainingDistanceKm,
        Integer etaMinutes
        ) {}
