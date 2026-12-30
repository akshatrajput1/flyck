package com.flyck.inventory.dto;

import jakarta.validation.constraints.NotBlank;

public record ConfirmOrderRequest(
        @NotBlank
        String orderReference
        ) {}
