package com.platform.common.events;

import com.platform.common.web.CorrelationIdFilter;
import java.util.Map;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.ObjectMapper;

/** Saves an event with the change it describes. OutboxRelay sends it to Kafka afterwards. */
@Component
public class Outbox {
    private final ObjectMapper json;

    Outbox(ObjectMapper json) {
        this.json = json;
    }

    /** Payloads hold IDs and changed values, never names, numbers or addresses. */
    public void publish(JdbcClient jdbc, String topic, String type, UUID tenantId, UUID aggregateId, Map<String, ?> payload) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("An event must be saved in the same transaction as its change");
        }
        String correlation = MDC.get(CorrelationIdFilter.KEY);
        jdbc.sql("""
                INSERT INTO outbox_event (tenant_id, topic, aggregate_id, type, payload, correlation_id)
                VALUES (:tenant::uuid, :topic, :aggregate, :type, :payload::jsonb, :correlation)""")
                .param("tenant", tenantId).param("topic", topic).param("aggregate", aggregateId).param("type", type)
                .param("payload", json.writeValueAsString(payload)).param("correlation", correlation == null ? "system" : correlation)
                .update();
    }
}
