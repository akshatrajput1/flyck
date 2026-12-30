package com.flyck.notification;

import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Service
@RequiredArgsConstructor
@Slf4j
public class FlyckMailService {

    private final OutboundMail outboundMail;

    @Async("flyckMailExecutor")
    public void sendOrderConfirmed(String to, String orderReference, String totalInr) {
        send("ORDER_CONFIRMED", to, "Flyck order confirmed " + orderReference,
                "Your Flyck order " + orderReference + " is confirmed. Total INR " + totalInr + ".");
    }

    @Async("flyckMailExecutor")
    public void sendDeliveryOtp(String to, String orderReference, String otp) {
        send("DELIVERY_OTP", to, "Flyck delivery OTP for " + orderReference,
                "Your delivery OTP for order " + orderReference + " is " + otp
                        + ". Share it only with the Flyck rider at your door.");
    }

    @Async("flyckMailExecutor")
    public void sendDeliveredReceipt(String to, String orderReference, String totalInr) {
        send("DELIVERED_RECEIPT", to, "Flyck delivery receipt " + orderReference,
                "Order " + orderReference + " was delivered. Total INR " + totalInr
                        + ". Download the GST tax invoice from your orders: "
                        + orderReference + "/invoice.pdf.");
    }

    @Async("flyckMailExecutor")
    public void sendRefundInitiated(String to, String orderReference, String amountInr) {
        send("REFUND_INITIATED", to, "Flyck refund initiated " + orderReference,
                "A refund of INR " + amountInr + " was initiated for cancelled order " + orderReference + ".");
    }

    @Async("flyckMailExecutor")
    public void sendRefundProcessed(String to, String orderReference, String amountInr) {
        send("REFUND_PROCESSED", to, "Flyck refund processed " + orderReference,
                "The refund of INR " + amountInr + " for order " + orderReference + " was accepted by the payment provider.");
    }

    @Async("flyckMailExecutor")
    public void sendBackInStock(String to, String productName, String storeLabel) {
        send("BACK_IN_STOCK", to, "Flyck back in stock: " + productName,
                productName + " is back in stock at " + storeLabel + ". Open Flyck to add it before it sells out.");
    }

    @Async("flyckMailExecutor")
    public void sendPasswordReset(String to, String rawToken) {
        // The raw token is intentionally only in the message body (logged by the dev sink
        // outside prod, or sent over SMTP). Error logs below never include body text.
        send("PASSWORD_RESET", to, "Reset your Flyck password",
                "Use this single-use reset token within 30 minutes. It will not be shown again in the app.\n\n"
                        + rawToken);
    }

    private void send(String eventType, String to, String subject, String text) {
        if (to == null || to.isBlank()) {
            log.warn("Transactional email skipped event={} target=blank", eventType);
            return;
        }
        try {
            outboundMail.send(to, subject, text);
        } catch (Exception ex) {
            String reason = ex.getMessage();
            if (outboundMail instanceof ProdFailClosedMail
                    || (reason != null && reason.contains("SMTP is not configured in production"))) {
                log.error("ProdFailClosedMail event={} target={} subject={} reason={}",
                        eventType, to, subject, reason);
            } else {
                log.error("Transactional email delivery failed event={} target={} subject={} reason={}",
                        eventType, to, subject, reason);
            }
        }
    }
}
