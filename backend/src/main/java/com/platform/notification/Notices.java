package com.platform.notification;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.platform.common.database.TenantContext;
import com.platform.common.database.TenantTransactions;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/** In-app notices: one per event, person and channel, however often the event arrives. */
@Service
public class Notices {
    private static final Map<String, String> TITLES = Map.of("order.new", "New order", "order.ready", "Order ready", "bill.requested", "Bill requested", "stock.low", "Low stock", "delivery.assigned", "Delivery for you", "delivery.ready", "Ready to pick up");

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Notice(UUID id, String kind, String title, String body, UUID orderId, UUID branchId, Instant readAt, Instant createdAt) {}

    private final JdbcClient jdbc;
    private final TenantTransactions transactions;
    private final LiveHub hub;
    private final ObjectMapper json;

    Notices(JdbcClient jdbc, TenantTransactions transactions, LiveHub hub, ObjectMapper json) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.hub = hub;
        this.json = json;
    }

    /** Stores the notices of one event and tells each person's open screens. A repeated event changes nothing. */
    public void store(String consumer, UUID tenantId, UUID eventId, String template, Collection<UUID> users, Map<String, Object> data) {
        record Made(UUID user, Notice notice) {}
        List<Made> made = transactions.in(new TenantContext(tenantId, null), () -> {
            if (jdbc.sql("INSERT INTO consumed_event (consumer, event_id) VALUES (?, ?) ON CONFLICT DO NOTHING").param(consumer).param(eventId).update() == 0) {
                return List.<Made>of();
            }
            List<Made> rows = new ArrayList<>();
            for (UUID user : users) {
                jdbc.sql("""
                        INSERT INTO notification (tenant_id, user_id, event_id, channel, template_code, data) VALUES (?, ?, ?, 'IN_APP', ?, ?::jsonb)
                        ON CONFLICT (event_id, user_id, channel) DO NOTHING RETURNING id, created_at""").param(tenantId).param(user).param(eventId).param(template)
                        .param(json.writeValueAsString(data)).query((r, n) -> new Made(user, notice(r.getObject(1, UUID.class), template, data, null, r.getObject(2, OffsetDateTime.class).toInstant())))
                        .optional().ifPresent(rows::add);
            }
            return rows;
        });
        made.forEach(m -> hub.toUsers(List.of(m.user()), Map.of("type", "notice", "notice", m.notice())));
    }

    List<Notice> page(UUID userId, boolean unread, Instant before, UUID beforeId, int limit) {
        return jdbc.sql("""
                SELECT id, template_code, data::text, read_at, created_at FROM notification
                 WHERE tenant_id = current_tenant() AND user_id = :user AND channel = 'IN_APP' AND (NOT :unread OR read_at IS NULL) AND (created_at, id) < (:at, :id)
                 ORDER BY created_at DESC, id DESC LIMIT :limit""").param("user", userId).param("unread", unread).param("at", java.sql.Timestamp.from(before)).param("id", beforeId).param("limit", limit)
                .query((r, n) -> {
                    OffsetDateTime read = r.getObject(4, OffsetDateTime.class);
                    return notice(r.getObject(1, UUID.class), r.getString(2), json.readValue(r.getString(3), new TypeReference<Map<String, Object>>() {}), read == null ? null : read.toInstant(),
                            r.getObject(5, OffsetDateTime.class).toInstant());
                }).list();
    }

    private Notice notice(UUID id, String template, Map<String, Object> data, Instant readAt, Instant createdAt) {
        String body = jdbc.sql("SELECT body FROM notification_template WHERE code = ? AND channel = 'IN_APP' AND locale = 'en-IN'").param(template).query(String.class).optional().orElse(template);
        Map<String, String> values = new java.util.HashMap<>();
        data.forEach((k, v) -> values.put(k, String.valueOf(v)));
        return new Notice(id, template, TITLES.getOrDefault(template, "Notice"), Messages.fill(body, values), uuid(data.get("orderId")), uuid(data.get("branchId")), readAt, createdAt);
    }

    private static UUID uuid(Object value) {
        return value == null ? null : UUID.fromString(value.toString());
    }
}
