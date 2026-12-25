package com.platform.integration;

import com.platform.common.database.TenantContext;
import com.platform.common.database.TenantTransactions;
import com.platform.common.events.Outbox;
import com.platform.common.security.Sealer;
import com.platform.common.web.ApiException;
import com.platform.common.web.ErrorCode;
import com.platform.employee.Memberships;
import com.platform.order.PartnerOrders;
import com.platform.subscription.Entitlements;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Events from delivery apps: checked by the app's adapter, kept once by the app's event ID, then applied. An order whose
 * dishes are not all matched to the menu waits and is tried again, so matching them in time still brings it in.
 */
@Service
class PlatformEvents {
    private static final Logger log = LoggerFactory.getLogger(PlatformEvents.class);

    private record Target(UUID tenantId, UUID connectionId, String provider) {}

    record Loaded(DeliveryPlatform.Connection connection, String provider, byte[] payload, int attempts) {}

    private final JdbcClient jdbc;
    private final TenantTransactions transactions;
    private final Map<String, DeliveryPlatform> adapters = new HashMap<>();
    private final Sealer sealer;
    private final PartnerOrders orders;
    private final Integrations integrations;
    private final Entitlements entitlements;
    private final Memberships memberships;
    private final Outbox outbox;

    PlatformEvents(JdbcClient jdbc, TenantTransactions transactions, List<DeliveryPlatform> adapters, Sealer sealer, PartnerOrders orders, Integrations integrations,
                   Entitlements entitlements, Memberships memberships, Outbox outbox) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        adapters.forEach(a -> this.adapters.put(a.provider(), a));
        this.sealer = sealer;
        this.orders = orders;
        this.integrations = integrations;
        this.entitlements = entitlements;
        this.memberships = memberships;
        this.outbox = outbox;
    }

    void receive(String publicId, byte[] body, Map<String, String> headers) {
        Target target = jdbc.sql("SELECT tenant_id, connection_id, provider FROM resolve_provider(?)").param(publicId).query(Target.class).optional().orElseThrow(ApiException::notFound);
        DeliveryPlatform adapter = Optional.ofNullable(adapters.get(target.provider())).orElseThrow(ApiException::notFound);
        TenantContext tenant = new TenantContext(target.tenantId(), null);
        Optional<UUID> stored = transactions.in(tenant, () -> {
            DeliveryPlatform.Connection c = connection(target.connectionId());
            if (!adapter.verified(c, body, headers)) {
                throw new ApiException(ErrorCode.BAD_REQUEST, "The signature does not match.");
            }
            DeliveryPlatform.Event event;
            try {
                event = adapter.read(body, headers);
            } catch (IllegalArgumentException e) {
                throw new ApiException(ErrorCode.BAD_REQUEST, "The event could not be read.");
            }
            return jdbc.sql("""
                    INSERT INTO provider_event (tenant_id, connection_id, external_event_id, payload) VALUES (current_tenant(), ?, ?, ?)
                    ON CONFLICT (tenant_id, connection_id, external_event_id) DO NOTHING RETURNING id""")
                    .param(target.connectionId()).param(event.id()).param(body).query(UUID.class).optional();
        });
        // A repeat was kept before; the app gets its 200 either way once the event is stored.
        stored.ifPresent(id -> process(tenant, id));
    }

    /** Applies one stored event. A failure stays on the event for the retry job. */
    void process(TenantContext tenant, UUID eventId) {
        Loaded e = transactions.in(tenant, () -> jdbc.sql("""
                SELECT e.connection_id, c.provider, e.payload, e.attempts FROM provider_event e JOIN provider_connection c ON c.tenant_id = e.tenant_id AND c.id = e.connection_id
                 WHERE e.tenant_id = current_tenant() AND e.id = ? AND e.processed_at IS NULL FOR UPDATE OF e SKIP LOCKED""").param(eventId)
                .query((r, n) -> new Loaded(connection(r.getObject(1, UUID.class)), r.getString(2), r.getBytes(3), r.getInt(4))).optional().orElse(null));
        if (e == null) {
            return;
        }
        DeliveryPlatform adapter = adapters.get(e.provider());
        try {
            if (adapter == null) {
                throw new IllegalStateException("No adapter for " + e.provider());
            }
            if (!transactions.in(tenant, () -> entitlements.includes(jdbc, tenant.tenantId(), "integrations.delivery"))) {
                throw new Unusable("The plan no longer includes delivery app connections. Type the order in by hand.");
            }
            for (DeliveryPlatform.IncomingOrder o : adapter.read(e.payload(), Map.of()).orders()) {
                apply(tenant, e, o);
            }
            transactions.in(tenant, () -> jdbc.sql("UPDATE provider_event SET processed_at = now(), attempts = attempts + 1, last_error = NULL WHERE tenant_id = current_tenant() AND id = ?")
                    .param(eventId).update());
        } catch (Unusable | RuntimeException x) {
            String why = x.getMessage() == null ? x.getClass().getSimpleName() : x.getMessage();
            log.warn("Delivery app event {} not applied: {}", eventId, why);
            boolean finalTry = x instanceof Unusable;
            transactions.in(tenant, () -> {
                jdbc.sql("UPDATE provider_event SET attempts = attempts + 1, last_error = left(?, 300), processed_at = CASE WHEN ? THEN now() END WHERE tenant_id = current_tenant() AND id = ?")
                        .param(why).param(finalTry).param(eventId).update();
                integrations.log(e.connection().id(), "RECEIVE_ORDER", finalTry ? "FAILED" : "RETRY", why);
                return null;
            });
        }
    }

    private void apply(TenantContext tenant, Loaded e, DeliveryPlatform.IncomingOrder o) throws Unusable {
        if (o.externalRef() == null || o.externalRef().isBlank() || o.externalRef().length() > 64) {
            throw new Unusable("An order came without a usable order ID.");
        }
        record Match(UUID menuItemId, UUID variantId) {}
        List<String> missing = new ArrayList<>();
        List<PartnerOrders.Line> lines = transactions.in(tenant, () -> {
            List<PartnerOrders.Line> found = new ArrayList<>();
            for (DeliveryPlatform.IncomingLine l : o.lines()) {
                Optional<Match> m = jdbc.sql("SELECT menu_item_id, variant_id FROM provider_item_mapping WHERE tenant_id = current_tenant() AND connection_id = ? AND external_item_ref = ?")
                        .param(e.connection().id()).param(l.externalItemRef()).query(Match.class).optional();
                if (m.isEmpty()) {
                    missing.add(l.externalItemRef());
                } else {
                    found.add(new PartnerOrders.Line(m.get().menuItemId(), m.get().variantId(), List.of(), Math.max(1, Math.min(99, l.quantity())), l.instructions()));
                }
            }
            return found;
        });
        if (!missing.isEmpty()) {
            if (e.attempts() == 0) {
                transactions.in(tenant, () -> {
                    List<UUID> people = memberships.usersWith(jdbc, e.connection().branchId(), "integration.manage");
                    outbox.publish(jdbc, "integration.events", "ExternalOrderUnmapped", tenant.tenantId(), e.connection().id(), Map.of("branchId", e.connection().branchId().toString(),
                            "notice", Map.of("template", "integration.unmapped", "users", people, "data", Map.of("provider", Integrations.name(e.provider()), "items", String.join(", ", missing)))));
                    return null;
                });
            }
            throw new IllegalStateException("Order " + o.externalRef() + " has items not matched to the menu: " + String.join(", ", missing));
        }
        String source = switch (e.provider()) {
            case "ZOMATO", "SWIGGY" -> e.provider();
            default -> "OTHER_PARTNER";
        };
        PartnerOrders.Recorded r = orders.record(tenant, new PartnerOrders.Incoming(e.connection().branchId(), source, o.externalRef(),
                Integrations.name(e.provider()).replace("the middleware", "Delivery app") + " rider", o.notes(), lines));
        transactions.in(tenant, () -> {
            integrations.log(e.connection().id(), "RECEIVE_ORDER", "OK", (r.created() ? "Received order " : "Order already here: ") + o.externalRef());
            if (r.created()) {
                outbox.publish(jdbc, "integration.events", "ExternalOrderReceived", tenant.tenantId(), r.orderId(), Map.of("orderId", r.orderId().toString(), "provider", e.provider()));
            }
            return null;
        });
    }

    /** Within a tenant transaction. */
    DeliveryPlatform.Connection connection(UUID id) {
        record Row(UUID tenantId, UUID branchId, String outletRef, byte[] sealedSecret) {}
        Row r = jdbc.sql("SELECT tenant_id, branch_id, outlet_ref, sealed_secret FROM provider_connection WHERE tenant_id = current_tenant() AND id = ?").param(id).query(Row.class).single();
        return new DeliveryPlatform.Connection(id, r.tenantId(), r.branchId(), r.outletRef(), r.sealedSecret() == null ? null : sealer.open(r.sealedSecret()));
    }

    DeliveryPlatform adapter(String provider) {
        return adapters.get(provider);
    }

    /** Trying again will not help; the event is closed with its reason. */
    static class Unusable extends Exception {
        Unusable(String message) {
            super(message);
        }
    }
}
