package com.flyck.realtime.dto;

import com.fasterxml.jackson.annotation.JsonAlias;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record LocationPingRequest(
        @JsonAlias("lat")
        @NotNull
        @DecimalMin("-90.0")
        @DecimalMax("90.0")
        Double latitude,
        @JsonAlias("lng")
        @NotNull
        @DecimalMin("-180.0")
        @DecimalMax("180.0")
        Double longitude,
        @Size(max = 64)
        String activeOrderReference,
        Double heading,
        Double speedKmh,
        Integer etaSeconds
        ) {
    public LocationPingRequest(Double latitude, Double longitude) {
        this(latitude, longitude, null, null, null, null);
    }
}
