package com.flyck.notification;

import java.util.Locale;
import java.util.regex.Pattern;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;

/**
 * Dev-only sink. Writes mail content to the application log and never claims the mail was
 * delivered. Raw password-reset tokens are redacted by default; set
 * {@code flyck.mail.dev-log-raw-bodies=true} to log full bodies in local development.
 */
@Slf4j
public class DevLogMailSink implements OutboundMail {

    private static final Pattern TOKEN_LINE = Pattern.compile("(?m)^\\s*[A-Za-z0-9._~+/=-]{16,}\\s*$");
    private static final Pattern QUERY_TOKEN = Pattern.compile("(?i)(token=)[^&\\s]+");

    private final boolean logRawBodies;

    public DevLogMailSink() {
        this(false);
    }

    public DevLogMailSink(boolean logRawBodies) {
        this.logRawBodies = logRawBodies;
    }

    @PostConstruct
    void warn() {
        log.warn("SMTP is not configured. Transactional email will be written to the application log and will not be delivered.");
    }

    @Override
    public void send(String to, String subject, String text) {
        String loggedBody = text;
        boolean passwordReset = subject != null
                && subject.toLowerCase(Locale.ROOT).contains("reset");
        if (passwordReset && !logRawBodies && text != null) {
            loggedBody = redactSecrets(text);
        }
        log.info("FLYCK-MAIL dev sink to={} subject={} body={}", to, subject, loggedBody);
    }

    static String redactSecrets(String text) {
        String masked = TOKEN_LINE.matcher(text).replaceAll("[REDACTED]");
        return QUERY_TOKEN.matcher(masked).replaceAll("$1[REDACTED]");
    }
}
