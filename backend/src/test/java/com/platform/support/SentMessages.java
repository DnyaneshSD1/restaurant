package com.platform.support;

import com.platform.notification.SmsGateway;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSenderImpl;

/** Keeps what would have been sent, so tests can read codes and links as a person would. */
public class SentMessages {
    private record Sent(String to, String text) {}

    private final List<Sent> all = new CopyOnWriteArrayList<>();
    /** The next this many emails fail, as when a mail server is down. */
    public final java.util.concurrent.atomic.AtomicInteger failNext = new java.util.concurrent.atomic.AtomicInteger();

    /** The newest message to this address. Some are sent on another thread, hence the wait. */
    public String last(String to) {
        long end = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (System.nanoTime() < end) {
            List<Sent> mine = all.stream().filter(m -> m.to().equals(to)).toList();
            if (!mine.isEmpty()) {
                return mine.getLast().text();
            }
            Thread.onSpinWait();
        }
        throw new AssertionError("Nothing was sent to " + to);
    }

    public String code(String phone) {
        return find("\\b\\d{6}\\b", last(phone));
    }

    public String linkToken(String email) {
        return find("(?<=#)[A-Za-z0-9_-]{43}", last(email));
    }

    public boolean nothingTo(String address) {
        return all.stream().noneMatch(m -> m.to().equals(address));
    }

    public void clear() {
        all.clear();
        failNext.set(0);
    }

    private static String find(String pattern, String text) {
        Matcher m = Pattern.compile(pattern).matcher(text);
        if (!m.find()) {
            throw new AssertionError("Nothing like " + pattern + " in: " + text);
        }
        return m.group();
    }

    @TestConfiguration
    public static class Config {
        @Bean
        SentMessages sentMessages() {
            return new SentMessages();
        }

        @Bean
        SmsGateway testSms(SentMessages sent) {
            return (phone, text) -> sent.all.add(new Sent(phone, text));
        }

        @Bean
        @Primary
        JavaMailSenderImpl testMail(SentMessages sent) {
            return new JavaMailSenderImpl() {
                @Override
                public void send(SimpleMailMessage message) {
                    if (sent.failNext.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
                        throw new org.springframework.mail.MailSendException("The mail server did not answer");
                    }
                    sent.all.add(new Sent(message.getTo()[0], message.getSubject() + "\n" + message.getText()));
                }
            };
        }
    }
}
