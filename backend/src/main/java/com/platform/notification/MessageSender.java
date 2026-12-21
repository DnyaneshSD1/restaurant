package com.platform.notification;

import com.platform.common.security.Sealer;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.annotation.PreDestroy;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * Tries again the emails and text messages that could not be sent at once, waiting longer each time, six times in
 * all. It connects as the relay's database user, which reaches the queue only through two functions.
 */
@Component
public class MessageSender {
    private static final Logger log = LoggerFactory.getLogger(MessageSender.class);

    private record Waiting(UUID id, String channel, String address, String templateCode, byte[] sealed, short attempts) {}

    private final HikariDataSource source = new HikariDataSource();
    private final JdbcClient jdbc;
    private final Messages messages;
    private final Sealer sealer;
    private final ObjectMapper json;
    private final boolean enabled;

    MessageSender(@Value("${spring.datasource.url}") String url, @Value("${platform.relay-password}") String password, @Value("${platform.messages.enabled:true}") boolean enabled,
                  Messages messages, Sealer sealer, ObjectMapper json) {
        source.setPoolName("message-sender");
        source.setJdbcUrl(url);
        source.setUsername("app_relay");
        source.setPassword(password);
        source.setMaximumPoolSize(2);
        source.setMinimumIdle(0);
        this.jdbc = JdbcClient.create(source);
        this.messages = messages;
        this.sealer = sealer;
        this.json = json;
        this.enabled = enabled;
    }

    @Scheduled(fixedDelayString = "${platform.messages.delay-ms:5000}")
    void run() {
        if (enabled) {
            try {
                sendDue();
            } catch (RuntimeException e) {
                log.warn("Waiting messages could not be checked: {}", e.toString());
            }
        }
    }

    /** Returns how many were sent. */
    public int sendDue() {
        List<Waiting> due = jdbc.sql("SELECT id, channel, address, template_code, sealed, attempts FROM claim_messages(20)").query(Waiting.class).list();
        int sent = 0;
        for (Waiting w : due) {
            String error = null;
            try {
                Map<String, String> values = json.readValue(sealer.open(w.sealed()), new TypeReference<>() {});
                messages.deliver(w.channel(), w.templateCode(), w.address(), values);
                sent++;
            } catch (RuntimeException e) {
                error = e.getClass().getSimpleName() + ": " + e.getMessage();
                log.warn("Message {} failed again (try {}): {}", w.id(), w.attempts() + 1, error);
            }
            jdbc.sql("SELECT finish_message(?, ?, ?)").param(w.id()).param(error == null).param(error).query(r -> {});
        }
        return sent;
    }

    @PreDestroy
    void close() {
        source.close();
    }
}
