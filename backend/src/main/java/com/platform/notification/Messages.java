package com.platform.notification;

import com.platform.common.web.ApiException;
import com.platform.common.web.ErrorCode;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;

/** Fills a template and sends it. Call after the transaction, so nobody hears of a change that failed. */
@Service
public class Messages {
    private static final Logger log = LoggerFactory.getLogger(Messages.class);

    private record Template(String subject, String body) {}

    private final JdbcClient jdbc;
    private final JavaMailSender mail;
    private final ObjectProvider<SmsGateway> sms;
    private final String from;
    private final String origin;

    Messages(JdbcClient jdbc, JavaMailSender mail, ObjectProvider<SmsGateway> sms,
             @Value("${platform.mail-from}") String from, @Value("${platform.public-origin}") String origin) {
        this.jdbc = jdbc;
        this.mail = mail;
        this.sms = sms;
        this.from = from;
        this.origin = origin;
    }

    /** The token goes after the #, which browsers never send to a server, so it stays out of access logs. */
    public String link(String page, String token) {
        return origin + page + "#" + token;
    }

    /** Throws if it cannot be sent: the person is waiting for this code. */
    public void sms(String template, String phone, Map<String, String> values) {
        SmsGateway gateway = sms.getIfAvailable();
        if (gateway == null) {
            log.error("No SMS provider is configured");
            throw new ApiException(ErrorCode.UNAVAILABLE, "We cannot send text messages right now. Please try again later.");
        }
        gateway.send(phone, fill(load(template, "SMS").body(), values));
    }

    /** A failure is logged, not thrown: the change behind it is already saved, and each link can be requested again. */
    public void email(String template, String to, Map<String, String> values) {
        Template t = load(template, "EMAIL");
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(from);
        message.setTo(to);
        message.setSubject(fill(t.subject(), values).replaceAll("[\\r\\n]+", " "));
        message.setText(fill(t.body(), values));
        try {
            mail.send(message);
        } catch (MailException e) {
            log.error("Could not send email {}", template, e);
        }
    }

    private Template load(String code, String channel) {
        return jdbc.sql("SELECT subject, body FROM notification_template WHERE code = ? AND channel = ? AND locale = 'en-IN'")
                .param(code).param(channel).query(Template.class).single();
    }

    private static String fill(String text, Map<String, String> values) {
        String result = text;
        for (Map.Entry<String, String> v : values.entrySet()) {
            result = result.replace("{" + v.getKey() + "}", v.getValue());
        }
        return result;
    }
}
