package com.flyck.notification;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;

/**
 * Dev-only sink. Logs the full message, including reset tokens, and never claims the mail was delivered.
 */
@Slf4j
public class DevLogMailSink implements OutboundMail {

    @PostConstruct
    void warn() {
        log.warn("SMTP is not configured. Transactional email will be written to the application log and will not be delivered.");
    }

    @Override
    public void send(String to, String subject, String text) {
        log.info("FLYCK-MAIL dev sink to={} subject={} body={}", to, subject, text);
    }
}
