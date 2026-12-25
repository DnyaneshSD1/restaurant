package com.platform.payment;

import com.platform.common.database.TenantContext;
import com.platform.common.database.TenantTransactions;
import com.platform.common.payments.Razorpay;
import com.platform.common.web.ApiException;
import com.platform.common.web.ErrorCode;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Payment events for one restaurant's Razorpay account, at that restaurant's own address. The event is checked against
 * the restaurant's own webhook secret, stored once by Razorpay's event ID, and then applied. An event that cannot be
 * applied yet, such as a refund's result arriving before our record of the refund, waits and is tried again.
 */
@Service
class Webhooks {
    private static final Logger log = LoggerFactory.getLogger(Webhooks.class);

    private record Target(UUID tenantId, UUID gatewayAccountId) {}

    private final JdbcClient jdbc;
    private final TenantTransactions transactions;
    private final Gateways gateways;
    private final Payments payments;
    private final ObjectMapper json;

    Webhooks(JdbcClient jdbc, TenantTransactions transactions, Gateways gateways, Payments payments, ObjectMapper json) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.gateways = gateways;
        this.payments = payments;
        this.json = json;
    }

    void receive(String publicId, String body, String signature, String eventId) {
        Target target = jdbc.sql("SELECT tenant_id, gateway_account_id FROM resolve_gateway(?)").param(publicId).query(Target.class).optional().orElseThrow(ApiException::notFound);
        TenantContext tenant = new TenantContext(target.tenantId(), null);
        JsonNode event;
        try {
            event = json.readTree(body);
        } catch (RuntimeException e) {
            throw new ApiException(ErrorCode.BAD_REQUEST, "The body is not JSON.");
        }
        Optional<UUID> stored = transactions.in(tenant, () -> {
            String secret = gateways.credential(target.tenantId()).map(Gateways.Credential::webhookSecret).orElse(null);
            if (!Razorpay.validWebhook(body, signature, secret)) {
                throw new ApiException(ErrorCode.BAD_REQUEST, "The signature does not match.");
            }
            String id = eventId != null && !eventId.isBlank() ? eventId : event.path("id").asString(null);
            if (id == null) {
                throw new ApiException(ErrorCode.BAD_REQUEST, "The event has no ID.");
            }
            return jdbc.sql("""
                    INSERT INTO webhook_event (tenant_id, provider, provider_event_id, payload, event_type, gateway_account_id) VALUES (current_tenant(), 'RAZORPAY', ?, ?::jsonb, ?, ?)
                    ON CONFLICT (tenant_id, provider, provider_event_id) DO NOTHING RETURNING id""")
                    .param(id).param(body).param(event.path("event").asString("")).param(target.gatewayAccountId()).query(UUID.class).optional();
        });
        // A repeat was stored before: nothing more to do. Razorpay gets 200 either way once the event is kept.
        stored.ifPresent(id -> process(tenant, id));
    }

    /** Applies one stored event. Failures are kept on the event for the retry. */
    void process(TenantContext tenant, UUID eventId) {
        try {
            boolean done = transactions.in(tenant, () -> {
                JsonNode e = jdbc.sql("SELECT payload::text FROM webhook_event WHERE tenant_id = current_tenant() AND id = ? AND processed_at IS NULL FOR UPDATE SKIP LOCKED")
                        .param(eventId).query(String.class).optional().map(json::readTree).orElse(null);
                if (e == null) {
                    return true;
                }
                boolean applied = apply(tenant.tenantId(), e);
                if (applied) {
                    jdbc.sql("UPDATE webhook_event SET processed_at = now(), attempts = attempts + 1, last_error = NULL WHERE tenant_id = current_tenant() AND id = ?").param(eventId).update();
                }
                return applied;
            });
            if (!done) {
                note(tenant, eventId, "Waiting for the matching record");
            }
        } catch (RuntimeException e) {
            log.warn("Could not apply Razorpay event {} for {}: {}", eventId, tenant.tenantId(), e.getMessage());
            note(tenant, eventId, e.getMessage());
        }
    }

    private void note(TenantContext tenant, UUID eventId, String error) {
        transactions.in(tenant, () -> jdbc.sql("UPDATE webhook_event SET attempts = attempts + 1, last_error = left(?, 300) WHERE tenant_id = current_tenant() AND id = ?")
                .param(error).param(eventId).update());
    }

    /** True when the event is fully handled, including events we do not need. */
    private boolean apply(UUID tenantId, JsonNode e) {
        JsonNode p = e.path("payload");
        switch (e.path("event").asString("")) {
            case "payment_link.paid" -> {
                JsonNode link = p.path("payment_link").path("entity");
                JsonNode pay = p.path("payment").path("entity");
                UUID ours = uuid(link.path("reference_id").asString(null));
                if (ours == null) {
                    return true; // a link made outside this app
                }
                payments.linkPaid(tenantId, ours, pay.path("id").asString(), pay.path("amount").asLong(link.path("amount_paid").asLong()));
                return true;
            }
            case "payment_link.expired", "payment_link.cancelled" -> {
                UUID ours = uuid(p.path("payment_link").path("entity").path("reference_id").asString(null));
                if (ours != null) {
                    payments.linkEnded(tenantId, ours, "payment_link.expired".equals(e.path("event").asString()) ? "The link expired unpaid" : "The link was cancelled");
                }
                return true;
            }
            case "refund.processed", "refund.failed" -> {
                JsonNode r = p.path("refund").path("entity");
                UUID ours = uuid(r.path("notes").path("refund_id").asString(null));
                boolean ok = "refund.processed".equals(e.path("event").asString());
                return payments.refundProcessed(tenantId, r.path("id").asString(), ours, ok, ok ? null : r.path("error_description").asString("Razorpay could not refund it"));
            }
            default -> {
                // payment.captured and payment.failed come with every link payment; payment_link.paid is the one we act on.
                return true;
            }
        }
    }

    /** Events that could not be applied when they arrived. */
    @Scheduled(fixedDelayString = "${platform.payments.retry-ms:60000}", initialDelayString = "${platform.payments.retry-ms:60000}")
    void retry() {
        try {
            for (var w : jdbc.sql("SELECT id, tenant_id FROM unprocessed_webhooks(50)").query((r, n) -> new Object[] {r.getObject(1, UUID.class), r.getObject(2, UUID.class)}).list()) {
                process(new TenantContext((UUID) w[1], null), (UUID) w[0]);
            }
        } catch (RuntimeException e) {
            log.warn("Could not retry payment events: {}", e.getMessage());
        }
    }

    private static UUID uuid(String s) {
        try {
            return s == null ? null : UUID.fromString(s);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
