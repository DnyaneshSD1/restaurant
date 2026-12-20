package com.platform.notification;

import org.springframework.context.annotation.Profile;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

/** On a developer's machine, text messages land in the same local inbox as email: 919876543210@sms.local. */
@Component
@Profile("local")
class LocalSmsGateway implements SmsGateway {
    private final JavaMailSender mail;

    LocalSmsGateway(JavaMailSender mail) {
        this.mail = mail;
    }

    @Override
    public void send(String phone, String text) {
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom("sms@sms.local");
        message.setTo(phone.substring(1) + "@sms.local");
        message.setSubject("Text message to " + phone);
        message.setText(text);
        mail.send(message);
    }
}
