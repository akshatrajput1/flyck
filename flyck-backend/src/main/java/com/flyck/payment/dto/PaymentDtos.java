package com.flyck.payment.dto;

import jakarta.validation.constraints.NotBlank;

public final class PaymentDtos {

    private PaymentDtos() {}

    public record OnlinePaymentInitResponse(
            Long orderId,
            String orderReference,
            String razorpayOrderId,
            String keyId,
            long amountPaise,
            String currency
            ) {}

    public record VerifyRazorpayPaymentRequest(
            @NotBlank String orderReference,
            @NotBlank String razorpayOrderId,
            @NotBlank String razorpayPaymentId,
            @NotBlank String razorpaySignature
            ) {}

    public record PaymentSummaryDto(
            String orderReference,
            String gatewayOrderId,
            String gatewayPaymentId,
            String paymentStatus,
            String refundStatus,
            String refundId,
            Long refundedAmountPaise
            ) {}
}
