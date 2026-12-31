package com.flyck.notification;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

class FlyckMailServiceTest {

    private record SentMail(String to, String subject, String body) {
    }

    @Test
    void asyncMethodsDeliverAllTransactionalEmailsIncludingPasswordResetAndBackInStock() {
        List<SentMail> sent = new ArrayList<>();
        OutboundMail outbound = (to, subject, body) -> sent.add(new SentMail(to, subject, body));
        FlyckMailService mail = new FlyckMailService(outbound);

        mail.sendOrderConfirmed("u@flyck.dev", "ORD-1", "199.00");
        mail.sendDeliveryOtp("u@flyck.dev", "ORD-1", "1234");
        mail.sendDeliveredReceipt("u@flyck.dev", "ORD-1", "199.00");
        mail.sendRefundInitiated("u@flyck.dev", "ORD-1", "199.00");
        mail.sendRefundProcessed("u@flyck.dev", "ORD-1", "199.00");
        mail.sendBackInStock("u@flyck.dev", "Amul Milk", "Flyck dark store 1");
        mail.sendPasswordReset("u@flyck.dev", "raw-reset-token-123");

        assertThat(sent).hasSize(7);
        assertThat(sent).allSatisfy(m -> assertThat(m.to()).isEqualTo("u@flyck.dev"));
        assertThat(sent.get(0).body()).contains("ORD-1", "199.00");
        assertThat(sent.get(1).body()).contains("1234");
        assertThat(sent.get(5).subject()).contains("back in stock");
        assertThat(sent.get(5).body()).contains("Amul Milk", "Flyck dark store 1");
        assertThat(sent.get(6).subject()).contains("Reset your Flyck password");
        assertThat(sent.get(6).body()).contains("raw-reset-token-123", "30 minutes");
    }

    @Test
    void devProfileWithoutSmtpUsesDevLogSinkWhileProdFailsClosed() {
        MailConfig config = new MailConfig();

        MockEnvironment dev = new MockEnvironment();
        dev.setActiveProfiles("dev");
        OutboundMail devMail = config.outboundMail(dev, "", 587, "", "", "noreply@flyck.local", true, false);
        assertThat(devMail).isInstanceOf(DevLogMailSink.class);

        MockEnvironment prod = new MockEnvironment();
        prod.setActiveProfiles("prod");
        OutboundMail prodMail = config.outboundMail(prod, "", 587, "", "", "noreply@flyck.local", true, false);
        assertThat(prodMail).isInstanceOf(ProdFailClosedMail.class);
        assertThatThrownBy(() -> prodMail.send("u@flyck.dev", "Subject", "Body"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("SMTP is not configured in production");
    }

    @Test
    void devLogSinkRedactsPasswordResetTokenByDefaultAndCanOptIn() {
        Logger logger = (Logger) LoggerFactory.getLogger(DevLogMailSink.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            FlyckMailService defaultMail = new FlyckMailService(new DevLogMailSink());
            defaultMail.sendPasswordReset("u@flyck.dev", "raw-reset-token-1234567890");

            assertThat(appender.list).hasSize(1);
            assertThat(appender.list.get(0).getFormattedMessage())
                    .contains("Reset your Flyck password")
                    .contains("[REDACTED]")
                    .doesNotContain("raw-reset-token-1234567890");

            FlyckMailService optedInMail = new FlyckMailService(new DevLogMailSink(true));
            optedInMail.sendPasswordReset("u@flyck.dev", "raw-reset-token-1234567890");

            assertThat(appender.list).hasSize(2);
            assertThat(appender.list.get(1).getFormattedMessage())
                    .contains("raw-reset-token-1234567890");
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    void prodFailClosedFailureLogsDistinctErrorWithEventAndTargetButNoBody() {
        Logger logger = (Logger) LoggerFactory.getLogger(FlyckMailService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            String token = "super-secret-reset-token-value";
            FlyckMailService mail = new FlyckMailService(new ProdFailClosedMail());

            mail.sendPasswordReset("u@flyck.dev", token);

            assertThat(appender.list).hasSize(1);
            ILoggingEvent event = appender.list.get(0);
            assertThat(event.getLevel()).isEqualTo(Level.ERROR);
            assertThat(event.getFormattedMessage())
                    .contains("ProdFailClosedMail")
                    .contains("event=PASSWORD_RESET")
                    .contains("target=u@flyck.dev")
                    .doesNotContain(token);
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    void prodFailClosedStartupWarningIsExplicitError() {
        Logger logger = (Logger) LoggerFactory.getLogger(ProdFailClosedMail.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            ReflectionTestUtils.invokeMethod(new ProdFailClosedMail(), "warn");

            assertThat(appender.list).hasSize(1);
            assertThat(appender.list.get(0).getLevel()).isEqualTo(Level.ERROR);
            assertThat(appender.list.get(0).getFormattedMessage())
                    .contains("SMTP_HOST")
                    .contains("production");
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }
}
