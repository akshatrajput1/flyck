package com.flyck.notification;

public interface OutboundMail {

    void send(String to, String subject, String text);
}
