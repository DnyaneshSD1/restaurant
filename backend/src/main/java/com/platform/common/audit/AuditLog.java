package com.platform.common.audit;

import com.platform.common.web.CorrelationIdFilter;
import java.util.Map;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** Writes in the caller's transaction, so a change and its record are saved together or not at all. */
@Component
public class AuditLog {
    public enum By { MEMBER, CUSTOMER, PLATFORM_ADMIN, SYSTEM }

    /** Leave out passwords, tokens and codes: this table is read by people. */
    public record Entry(UUID tenantId, UUID actorId, By by, String action, String entity, Object entityId,
                        Map<String, ?> before, Map<String, ?> after, String reason) {}

    private final ObjectMapper json;

    AuditLog(ObjectMapper json) {
        this.json = json;
    }

    public void write(JdbcClient jdbc, Entry e) {
        String correlation = MDC.get(CorrelationIdFilter.KEY);
        jdbc.sql("""
                INSERT INTO audit_log (tenant_id, actor_user_id, actor_kind, action, entity, entity_id, before, after, reason, correlation_id)
                VALUES (:tenant::uuid, :actor::uuid, :by, :action, :entity, :id, :before::jsonb, :after::jsonb, :reason, :correlation)""")
                .param("tenant", e.tenantId()).param("actor", e.actorId()).param("by", e.by().name())
                .param("action", e.action()).param("entity", e.entity()).param("id", String.valueOf(e.entityId()))
                .param("before", e.before() == null ? null : json.writeValueAsString(e.before()))
                .param("after", e.after() == null ? null : json.writeValueAsString(e.after()))
                .param("reason", e.reason()).param("correlation", correlation == null ? "system" : correlation)
                .update();
    }
}
