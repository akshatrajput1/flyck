package com.flyck.notification;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.mail.javamail.JavaMailSenderImpl;

@Configuration
public class MailConfig {

    @Bean
    public OutboundMail outboundMail(
            Environment environment,
            @Value("${flyck.mail.host:}") String host,
            @Value("${flyck.mail.port:587}") int port,
            @Value("${flyck.mail.username:}") String username,
            @Value("${flyck.mail.password:}") String password,
            @Value("${flyck.mail.from:noreply@flyck.local}") String from,
            @Value("${flyck.mail.starttls:true}") boolean starttls,
            @Value("${flyck.mail.dev-log-raw-bodies:false}") boolean devLogRawBodies) {
        if (host != null && !host.isBlank()) {
            JavaMailSenderImpl sender = new JavaMailSenderImpl();
            sender.setHost(host);
            sender.setPort(port);
            if (username != null && !username.isBlank()) {
                sender.setUsername(username);
                sender.setPassword(password);
            }
            sender.getJavaMailProperties().put("mail.smtp.auth", username != null && !username.isBlank());
            sender.getJavaMailProperties().put("mail.smtp.starttls.enable", Boolean.toString(starttls));
            sender.getJavaMailProperties().put("mail.smtp.connectiontimeout", "5000");
            sender.getJavaMailProperties().put("mail.smtp.timeout", "5000");
            sender.getJavaMailProperties().put("mail.smtp.writetimeout", "5000");
            return new SmtpOutboundMail(sender, from);
        }
        if (environment.acceptsProfiles(Profiles.of("prod", "production"))) {
            return new ProdFailClosedMail();
        }
        return new DevLogMailSink(devLogRawBodies);
    }
}
