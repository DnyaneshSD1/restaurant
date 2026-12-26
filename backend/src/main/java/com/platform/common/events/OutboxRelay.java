package com.platform.common.events;

import com.zaxxer.hikari.HikariDataSource;
import jakarta.annotation.PreDestroy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.kafka.core.KafkaTemplate;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Sends saved events to Kafka in order. Any node may run it, but a lock lets only one work at a time. If
 * Kafka is down, or this stops after sending and before marking, the rows are sent again: consumers must
 * ignore an event ID they have already handled.
 */
@Component
@ConditionalOnProperty(name = "platform.relay.enabled", havingValue = "true", matchIfMissing = true)
public class OutboxRelay {
    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
    private static final long LOCK = 7_205_759_403L;
    private static final int BATCH = 200;

    private record Event(UUID id, String tenantId, String topic, String key, String type, int version, String payload, String correlationId, String at) {}

    private final HikariDataSource source = new HikariDataSource();
    private final JdbcClient jdbc;
    private final TransactionTemplate transaction;
    private final KafkaTemplate<String, String> kafka;
    private final MeterRegistry meters;

    OutboxRelay(@Value("${spring.datasource.url}") String url, @Value("${platform.relay-password}") String password, KafkaTemplate<String, String> kafka,
                MeterRegistry meters) {
        source.setPoolName("outbox-relay");
        source.setJdbcUrl(url);
        source.setUsername("app_relay");
        source.setPassword(password);
        source.setMaximumPoolSize(1);
        source.setInitializationFailTimeout(-1);
        this.jdbc = JdbcClient.create(source);
        this.transaction = new TransactionTemplate(new JdbcTransactionManager(source));
        this.kafka = kafka;
        this.meters = meters;
    }

    @Scheduled(fixedDelayString = "${platform.relay.delay-ms:200}")
    void run() {
        try {
            while (sendBatch() == BATCH) {
                log.debug("Outbox has more than one batch waiting");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.warn("Events are waiting; Kafka or the database did not answer: {}", e.toString());
        }
    }

    /** Returns how many events were sent. */
    int sendBatch() throws Exception {
        try {
            Integer sent = transaction.execute(status -> {
                if (!jdbc.sql("SELECT pg_try_advisory_xact_lock(:lock)").param("lock", LOCK).query(Boolean.class).single()) {
                    return 0;
                }
                List<Event> events = jdbc.sql("""
                        SELECT id, tenant_id, topic, aggregate_id, type, schema_version, payload, correlation_id, created_at
                          FROM outbox_event WHERE published_at IS NULL ORDER BY position LIMIT :batch""").param("batch", BATCH)
                        .query((r, n) -> new Event(r.getObject(1, UUID.class), r.getString(2), r.getString(3), r.getString(4), r.getString(5),
                                r.getInt(6), r.getString(7), r.getString(8), r.getString(9))).list();
                if (!events.isEmpty()) {
                    send(events);
                    jdbc.sql("UPDATE outbox_event SET published_at = now() WHERE id IN (:ids)").param("ids", events.stream().map(Event::id).toList()).update();
                    // Business activity for dashboards and alarms: orders placed, payments captured and so on, by event type.
                    events.forEach(e -> meters.counter("platform.events.published", "topic", e.topic(), "type", e.type()).increment());
                }
                return events.size();
            });
            return sent == null ? 0 : sent;
        } catch (SendFailed e) {
            throw (Exception) e.getCause();
        }
    }

    private void send(List<Event> events) {
        List<CompletableFuture<?>> waiting = new ArrayList<>();
        for (Event e : events) {
            ProducerRecord<String, String> message = new ProducerRecord<>(e.topic(), e.key(), e.payload());
            header(message, "event-id", e.id().toString());
            header(message, "type", e.type());
            header(message, "schema-version", String.valueOf(e.version()));
            header(message, "correlation-id", e.correlationId());
            header(message, "created-at", e.at());
            if (e.tenantId() != null) {
                header(message, "tenant-id", e.tenantId());
            }
            waiting.add(kafka.send(message));
        }
        try {
            CompletableFuture.allOf(waiting.toArray(CompletableFuture[]::new)).get(20, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new SendFailed(e);
        }
    }

    private static void header(ProducerRecord<String, String> message, String name, String value) {
        message.headers().add(name, value.getBytes(StandardCharsets.UTF_8));
    }

    @PreDestroy
    void close() {
        source.close();
    }

    private static class SendFailed extends RuntimeException {
        SendFailed(Exception cause) {
            super(cause);
        }
    }
}
