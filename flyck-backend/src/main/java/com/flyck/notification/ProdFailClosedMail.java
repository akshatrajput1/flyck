package com.flyck.notification;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;

/**
 * Production refuses to pretend an email was sent when SMTP is not configured.
 */
@Slf4j
public class ProdFailClosedMail implements OutboundMail {

    @PostConstruct
    void warn() {
        log.error("STARTUP WARNING: SMTP_HOST is empty while a production profile is active. "
                + "Transactional email (password reset, refunds, OTP) will fail closed until SMTP is configured.");
    }

    @Override
    public void send(String to, String subject, String text) {
        log.error("Refusing to record a successful email send in production without SMTP. to={} subject={}", to, subject);
        throw new IllegalStateException("SMTP is not configured in production");
    }
}
