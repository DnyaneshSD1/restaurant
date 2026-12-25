package com.platform.integration;

import com.platform.common.database.TenantContext;
import com.platform.common.database.TenantTransactions;
import java.time.Duration;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Sends queued work to delivery apps and retries events that could not be applied yet. */
@Service
class IntegrationWorker {
    private final JdbcClient jdbc;
    private final TenantTransactions transactions;
    private final PlatformEvents events;
    private final Integrations integrations;
    private final ObjectMapper json;

    IntegrationWorker(JdbcClient jdbc, TenantTransactions transactions, PlatformEvents events, Integrations integrations, ObjectMapper json) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.events = events;
        this.integrations = integrations;
        this.json = json;
    }

    private record Pending(String kind, UUID id, UUID tenantId) {}

    @Scheduled(fixedDelayString = "${platform.integrations.retry-ms:30000}", initialDelayString = "${platform.integrations.retry-ms:30000}")
    void work() {
        for (Pending p : jdbc.sql("SELECT kind, id, tenant_id FROM pending_integration_work(50)").query(Pending.class).list()) {
            TenantContext tenant = new TenantContext(p.tenantId(), null);
            switch (p.kind()) {
                case "PROVIDER_EVENT" -> events.process(tenant, p.id());
                case "PROVIDER_TASK" -> send(tenant, p.id());
                default -> { } // the logistics module's own work
            }
        }
    }

    private record Task(UUID connectionId, String provider, String kind, String payload, int attempts, boolean waiting) {}

    /** Sends one task, unless an older one for the same connection is still waiting: the app hears things in order. */
    void send(TenantContext tenant, UUID taskId) {
        Task t = transactions.in(tenant, () -> jdbc.sql("""
                SELECT k.connection_id, c.provider, k.kind, k.payload::text, k.attempts,
                       EXISTS (SELECT 1 FROM provider_task o WHERE o.tenant_id = k.tenant_id AND o.connection_id = k.connection_id AND o.done_at IS NULL AND o.created_at < k.created_at) AS waiting
                  FROM provider_task k JOIN provider_connection c ON c.tenant_id = k.tenant_id AND c.id = k.connection_id
                 WHERE k.tenant_id = current_tenant() AND k.id = ? AND k.done_at IS NULL AND c.status = 'ACTIVE'""").param(taskId).query(Task.class).optional().orElse(null));
        if (t == null || t.waiting()) {
            return;
        }
        DeliveryPlatform adapter = events.adapter(t.provider());
        DeliveryPlatform.Connection c = transactions.in(tenant, () -> events.connection(t.connectionId()));
        JsonNode p = json.readTree(t.payload());
        String operation = "ORDER_STATUS".equals(t.kind()) ? "SEND_STATUS" : "SEND_STOCK";
        String what = "ORDER_STATUS".equals(t.kind()) ? p.path("externalRef").asString() + " is " + p.path("status").asString().toLowerCase().replace('_', ' ')
                : p.path("externalItemRef").asString() + (p.path("available").asBoolean() ? " is back" : " sold out");
        String error = null;
        boolean retry = true;
        try {
            if (adapter == null) {
                throw new DeliveryPlatform.Failure("No adapter for this app", false);
            }
            if ("ORDER_STATUS".equals(t.kind())) {
                adapter.sendStatus(c, p.path("externalRef").asString(), p.path("status").asString(), p.path("reason").asString(""));
            } else {
                adapter.sendStock(c, p.path("externalItemRef").asString(), p.path("available").asBoolean());
            }
        } catch (DeliveryPlatform.Failure f) {
            error = f.getMessage();
            retry = f.retry();
        } catch (RuntimeException x) {
            error = "The app did not answer: " + x.getClass().getSimpleName();
        }
        String failed = error;
        boolean again = retry && t.attempts() + 1 < 20;
        Duration wait = Duration.ofSeconds(Math.min(1800, 30L << Math.min(6, t.attempts())));
        transactions.in(tenant, () -> {
            if (failed == null) {
                jdbc.sql("UPDATE provider_task SET done_at = now(), attempts = attempts + 1, last_error = NULL WHERE tenant_id = current_tenant() AND id = ?").param(taskId).update();
                integrations.log(t.connectionId(), operation, "OK", what);
            } else {
                // Given up: closed, so the tasks after it can go.
                jdbc.sql("""
                        UPDATE provider_task SET attempts = attempts + 1, last_error = left(?, 300), next_at = now() + ?::interval, done_at = CASE WHEN ? THEN NULL ELSE now() END
                         WHERE tenant_id = current_tenant() AND id = ?""").param(failed).param(wait.toSeconds() + " seconds").param(again).param(taskId).update();
                integrations.log(t.connectionId(), operation, again ? "RETRY" : "FAILED", what + ": " + failed);
            }
            return null;
        });
    }
}
