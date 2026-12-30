package com.flyck.order.dto;

import jakarta.validation.constraints.Size;

public record SubstituteItemRequest(
        @Size(max = 64) String replacementSku,
        boolean refundUnavailable
        ) {}
