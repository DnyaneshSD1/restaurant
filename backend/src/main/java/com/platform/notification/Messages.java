package com.platform.notification;

import com.platform.common.security.Sealer;
import java.util.UUID;
import tools.jackson.databind.ObjectMapper;

import com.platform.common.web.ApiException;
import com.platform.common.web.ErrorCode;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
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

    private final Sealer sealer;
    private final ObjectMapper json;

    Messages(JdbcClient jdbc, JavaMailSender mail, ObjectProvider<SmsGateway> sms, Sealer sealer, ObjectMapper json,
             @Value("${platform.mail-from}") String from, @Value("${platform.public-origin}") String origin) {
        this.sealer = sealer;
        this.json = json;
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

    /** Never throws: the change behind it is saved. If sending fails, the message waits, sealed, and is tried again. */
    public void email(String template, String to, Map<String, String> values) {
        later("EMAIL", template, to, values);
    }

    /** For links sent by text message. A sign-in code uses {@link #sms}, because its reader is waiting for it now. */
    public void smsLink(String template, String phone, Map<String, String> values) {
        later("SMS", template, phone, values);
    }

    private void later(String channel, String template, String to, Map<String, String> values) {
        try {
            deliver(channel, template, to, values);
        } catch (RuntimeException e) {
            log.warn("Could not send {} {} now; it will be tried again: {}", channel, template, e.toString());
            try {
                jdbc.sql("SELECT queue_message(?, ?, ?, ?)").param(channel).param(to).param(template).param(sealer.seal(json.writeValueAsBytes(values))).query(UUID.class).single();
            } catch (RuntimeException stored) {
                log.error("Could not keep {} {} for a retry", channel, template, stored);
            }
        }
    }

    /** Sends now or throws. */
    void deliver(String channel, String template, String to, Map<String, String> values) {
        if ("SMS".equals(channel)) {
            sms(template, to, values);
            return;
        }
        Template t = load(template, "EMAIL");
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(from);
        message.setTo(to);
        message.setSubject(fill(t.subject(), values).replaceAll("[\\r\\n]+", " "));
        message.setText(fill(t.body(), values));
        mail.send(message);
    }

    private Template load(String code, String channel) {
        return jdbc.sql("SELECT subject, body FROM notification_template WHERE code = ? AND channel = ? AND locale = 'en-IN'")
                .param(code).param(channel).query(Template.class).single();
    }

    static String fill(String text, Map<String, String> values) {
        String result = text;
        for (Map.Entry<String, String> v : values.entrySet()) {
            result = result.replace("{" + v.getKey() + "}", v.getValue());
        }
        return result;
    }
}
