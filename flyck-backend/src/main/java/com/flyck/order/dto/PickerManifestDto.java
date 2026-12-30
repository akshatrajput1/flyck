package com.flyck.order.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import com.flyck.order.entity.Order.OrderStatus;

public record PickerManifestDto(
        String orderReference,
        Long storeId,
        OrderStatus status,
        BigDecimal totalAmount,
        BigDecimal refundedAmount,
        String packedBagPhotoUrl,
        LocalDateTime createdAt,
        LocalDateTime slaDeadline,
        List<PickerManifestItemDto> items
        ) {}
