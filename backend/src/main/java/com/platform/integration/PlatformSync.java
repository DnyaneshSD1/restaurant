package com.platform.integration;

import com.platform.menu.BranchItemChanged;
import com.platform.order.OrderHooks;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/**
 * What delivery apps must be told: an order's new status, and a dish sold out or back. Queued in the same transaction
 * as the change, sent in order per connection, and retried with a growing wait. Nothing is queued for an app without
 * an adapter or a connection that is not active, so the restaurant works the same when an app is unavailable.
 */
@Service
class PlatformSync implements OrderHooks {
    static final Set<String> TOLD = Set.of("ACCEPTED", "PREPARING", "READY", "COMPLETED", "CANCELLED", "REJECTED");

    private final JdbcClient jdbc;
    private final Integrations integrations;
    private final ObjectMapper json;

    PlatformSync(JdbcClient jdbc, Integrations integrations, ObjectMapper json) {
        this.jdbc = jdbc;
        this.integrations = integrations;
        this.json = json;
    }

    // ---- queueing, inside the change's own transaction

    @Override
    public void moved(com.platform.common.security.Actor actor, Moment m) {
        if (!TOLD.contains(m.to())) {
            return;
        }
        record Partner(String source, String externalRef, String reason) {}
        Partner p = jdbc.sql("SELECT source, external_ref, status_reason AS reason FROM orders WHERE tenant_id = current_tenant() AND id = ?").param(m.orderId()).query(Partner.class).single();
        if (p.externalRef() == null || !Set.of("ZOMATO", "SWIGGY", "OTHER_PARTNER").contains(p.source())) {
            return;
        }
        for (Active c : active(m.branchId())) {
            if (c.provider().equals(p.source()) || "MIDDLEWARE".equals(c.provider())) {
                queue(c.id(), "ORDER_STATUS", Map.of("externalRef", p.externalRef(), "status", m.to(), "reason", p.reason() == null ? "" : p.reason()));
            }
        }
    }

    @EventListener
    void stock(BranchItemChanged e) {
        for (Active c : active(e.branchId())) {
            for (String ref : jdbc.sql("SELECT external_item_ref FROM provider_item_mapping WHERE tenant_id = current_tenant() AND connection_id = ? AND menu_item_id = ?")
                    .param(c.id()).param(e.menuItemId()).query(String.class).list()) {
                queue(c.id(), "ITEM_STOCK", Map.of("externalItemRef", ref, "available", e.available()));
            }
        }
    }

    private record Active(UUID id, String provider) {}

    private List<Active> active(UUID branchId) {
        return jdbc.sql("SELECT id, provider FROM provider_connection WHERE tenant_id = current_tenant() AND branch_id = ? AND status = 'ACTIVE'").param(branchId)
                .query(Active.class).list().stream().filter(c -> integrations.installed(c.provider())).toList();
    }

    private void queue(UUID connectionId, String kind, Map<String, Object> payload) {
        jdbc.sql("INSERT INTO provider_task (tenant_id, connection_id, kind, payload) VALUES (current_tenant(), ?, ?, ?::jsonb)").param(connectionId).param(kind)
                .param(json.writeValueAsString(payload)).update();
    }
}
