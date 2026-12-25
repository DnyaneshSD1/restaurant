package com.platform.superadmin;

import com.platform.notification.Templates;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.platform.common.audit.AuditLog;
import com.platform.common.audit.AuditReader;
import com.platform.common.database.PlatformDatabase;
import com.platform.common.database.TenantContext;
import com.platform.common.events.Outbox;
import com.platform.common.security.RevokedSessions;
import com.platform.common.web.ApiException;
import com.platform.common.web.ApiResponse;
import com.platform.common.web.Cursor;
import com.platform.subscription.Entitlements;
import com.platform.tenant.Tenants;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Every change here is audited with the Super Admin who made it. */
@Service
class Platform {
    record Overview(long activeRestaurants, long activeBranches, long monthlyRecurring, long inGrace, long pendingApprovals) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Restaurant(UUID id, String slug, String name, List<String> cuisines, String status) {}

    private record Dated(Restaurant restaurant, Instant createdAt) {}

    record Ticket(UUID id, String subject, String body, String status, String restaurantName, Instant createdAt) {}

    private static final String TICKET = "SELECT s.id, s.subject, s.body, s.status, t.name, s.created_at FROM support_ticket s JOIN tenant t ON t.id = s.tenant_id";

    record Flag(String key, boolean enabled, int rolloutPercent) {}

    record Setting(String key, JsonNode value, String description) {}

    record Override(String feature, boolean granted, Integer monthlyLimit, String reason, Instant expiresAt) {}

    private final PlatformDatabase platform;
    private final Tenants tenants;
    private final Entitlements entitlements;
    private final RevokedSessions revoked;
    private final AuditLog audit;
    private final AuditReader auditReader;
    private final Outbox outbox;
    private final ObjectMapper json;
    private final Templates templates;

    Platform(PlatformDatabase platform, Tenants tenants, Entitlements entitlements, RevokedSessions revoked, AuditLog audit, AuditReader auditReader, Outbox outbox, ObjectMapper json, Templates templates) {
        this.templates = templates;
        this.platform = platform;
        this.tenants = tenants;
        this.entitlements = entitlements;
        this.revoked = revoked;
        this.audit = audit;
        this.auditReader = auditReader;
        this.outbox = outbox;
        this.json = json;
    }

    /** Recurring revenue counts paying branches only; a year's price counts as a twelfth. Trials bring in nothing yet. */
    Overview overview() {
        return platform.in(db -> db.sql("""
                SELECT (SELECT count(*) FROM tenant WHERE status = 'ACTIVE') AS active_restaurants,
                       (SELECT count(*) FROM branch b JOIN tenant t ON t.id = b.tenant_id WHERE b.status = 'OPEN' AND t.status = 'ACTIVE') AS active_branches,
                       (SELECT coalesce(sum(CASE s.cycle WHEN 'ANNUAL' THEN p.per_branch_paise / 12 ELSE p.per_branch_paise END), 0)::bigint
                          FROM subscription s JOIN subscription_branch sb ON sb.tenant_id = s.tenant_id AND sb.subscription_id = s.id AND sb.removed_at IS NULL
                          JOIN LATERAL (SELECT per_branch_paise FROM plan_price WHERE plan_code = s.plan_code AND cycle = s.cycle AND valid_from <= current_date ORDER BY valid_from DESC LIMIT 1) p ON true
                         WHERE s.status IN ('ACTIVE','GRACE')) AS monthly_recurring,
                       (SELECT count(*) FROM subscription WHERE status = 'GRACE') AS in_grace,
                       (SELECT count(*) FROM onboarding_case WHERE status = 'SUBMITTED') AS pending_approvals""").query(Overview.class).single());
    }

    record ConnectionRow(String restaurantName, String branchName, String provider, String outletRef, String status, Instant requestedAt) {}

    record RiderRow(String restaurantName, String provider, String mode, String status, Instant connectedAt) {}

    record Integrations(List<ConnectionRow> connections, List<RiderRow> riders) {}

    /** Who asked for which delivery app, for when an app approves the platform; and who uses a rider service. Never keys. */
    Integrations integrations() {
        return platform.in(db -> new Integrations(
                db.sql("""
                        SELECT t.name, b.name, c.provider, c.outlet_ref, c.status, c.requested_at FROM provider_connection c JOIN tenant t ON t.id = c.tenant_id
                          JOIN branch b ON b.tenant_id = c.tenant_id AND b.id = c.branch_id ORDER BY c.provider, c.requested_at LIMIT 1000""")
                        .query((r, n) -> new ConnectionRow(r.getString(1), r.getString(2), r.getString(3), r.getString(4), r.getString(5), r.getObject(6, OffsetDateTime.class).toInstant())).list(),
                db.sql("SELECT t.name, a.provider, a.mode, a.status, a.connected_at FROM logistics_account a JOIN tenant t ON t.id = a.tenant_id ORDER BY a.connected_at DESC LIMIT 1000")
                        .query((r, n) -> new RiderRow(r.getString(1), r.getString(2), r.getString(3), r.getString(4), r.getObject(5, OffsetDateTime.class).toInstant())).list()));
    }

    ApiResponse<List<Restaurant>> restaurants(Cursor before, int limit) {
        List<Dated> rows = platform.in(db -> db.sql("SELECT id, slug, name, cuisines, status, created_at FROM tenant WHERE (created_at, id) < (:at, :id) ORDER BY created_at DESC, id DESC LIMIT :limit")
                .param("at", Timestamp.from(before.at())).param("id", before.id()).param("limit", limit + 1)
                .query((r, n) -> new Dated(restaurant(r), r.getObject(6, OffsetDateTime.class).toInstant())).list());
        ApiResponse<List<Dated>> page = Cursor.page(rows, limit, d -> new Cursor(d.createdAt(), d.restaurant().id()));
        return ApiResponse.page("OK", page.data().stream().map(Dated::restaurant).toList(), page.nextCursor());
    }

    Restaurant setStatus(UUID id, Tenants.Status to, String reason, UUID admin) {
        record Done(Restaurant restaurant, List<UUID> sessions) {}
        Done done = platform.in(db -> {
            Tenants.Status from = tenants.changeStatus(db, id, to);
            List<UUID> ended = to == Tenants.Status.ACTIVE ? List.of()
                    : db.sql("UPDATE user_session SET revoked_at = now(), revoke_reason = 'RESTAURANT_STATUS' WHERE active_tenant_id = ? AND revoked_at IS NULL RETURNING id").param(id).query(UUID.class).list();
            outbox.publish(db, "tenant.events", to == Tenants.Status.ACTIVE ? "TenantActivated" : "TenantSuspended", id, id, Map.of("status", to.name()));
            record(db, id, admin, "Changed status to " + to.name().toLowerCase(), "tenant", id, Map.of("status", from.name()), Map.of("status", to.name()), reason);
            return new Done(db.sql("SELECT id, slug, name, cuisines, status FROM tenant WHERE id = ?").param(id).query((r, n) -> restaurant(r)).single(), ended);
        });
        revoked.add(done.sessions());
        return done.restaurant();
    }

    /** The restaurant sees this in its own audit log. */
    Instant openRestaurant(UUID tenantId, String reason, UUID admin) {
        return platform.in(db -> {
            if (db.sql("SELECT count(*) FROM tenant WHERE id = ?").param(tenantId).query(Long.class).single() == 0) {
                throw ApiException.notFound();
            }
            Instant until = db.sql("""
                    INSERT INTO admin_access_grant (tenant_id, admin_user_id, reason, expires_at)
                    SELECT ?, ?, ?, now() + make_interval(mins => (value #>> '{}')::int) FROM platform_setting WHERE key = 'admin.access_minutes' RETURNING expires_at""")
                    .param(tenantId).param(admin).param(reason).query((r, n) -> r.getObject(1, OffsetDateTime.class).toInstant()).single();
            record(db, tenantId, admin, "Opened restaurant data", "tenant", tenantId, null, Map.of("until", until.toString()), reason);
            return until;
        });
    }

    java.util.List<Templates.Template> templates() {
        return platform.in(templates::all);
    }

    Templates.Template template(String code, String channel, String subject, String body, UUID admin) {
        return platform.in(db -> {
            Templates.Template t = templates.update(db, code, channel, subject, body);
            audit.write(db, new AuditLog.Entry(null, admin, AuditLog.By.PLATFORM_ADMIN, "Changed a message template", "notification_template", code + "/" + channel, null, Map.of("body", t.body()), null));
            return t;
        });
    }

    Entitlements.All entitlements(UUID tenantId) {
        return platform.in(db -> entitlements.all(db, new TenantContext(tenantId, null)));
    }

    ApiResponse<List<Ticket>> tickets(Cursor before, int limit) {
        List<Ticket> rows = platform.in(db -> db.sql(TICKET + " WHERE (s.created_at, s.id) < (:at, :id) ORDER BY s.created_at DESC, s.id DESC LIMIT :limit")
                .param("at", Timestamp.from(before.at())).param("id", before.id()).param("limit", limit + 1).query(Platform::ticket).list());
        return Cursor.page(rows, limit, t -> new Cursor(t.createdAt(), t.id()));
    }

    Ticket setTicketStatus(UUID id, String status, UUID admin) {
        return platform.in(db -> {
            UUID tenant = db.sql("UPDATE support_ticket SET status = ?, resolved_at = CASE WHEN ? = 'RESOLVED' THEN now() END WHERE id = ? RETURNING tenant_id")
                    .param(status).param(status).param(id).query(UUID.class).optional().orElseThrow(ApiException::notFound);
            record(db, tenant, admin, "Marked a support ticket " + status.toLowerCase(), "support_ticket", id, null, Map.of("status", status), "Support");
            return db.sql(TICKET + " WHERE s.id = ?").param(id).query(Platform::ticket).single();
        });
    }

    private static Ticket ticket(ResultSet r, int n) throws SQLException {
        return new Ticket(r.getObject(1, UUID.class), r.getString(2), r.getString(3), r.getString(4), r.getString(5), r.getObject(6, OffsetDateTime.class).toInstant());
    }

    Entitlements.All override(UUID tenantId, Override o, UUID admin) {
        return platform.in(db -> {
            if (db.sql("SELECT count(*) FROM feature WHERE code = ?").param(o.feature()).query(Long.class).single() == 0) {
                throw ApiException.field("feature", "There is no such feature.");
            }
            // Fails with 404 first if the restaurant or its subscription does not exist.
            entitlements.all(db, new TenantContext(tenantId, null));
            db.sql("""
                    INSERT INTO entitlement_override (tenant_id, feature_code, granted, monthly_limit, reason, created_by, expires_at)
                    VALUES (:tenant, :feature, :granted, :limit::int, :reason, :by, :expires::timestamptz)
                    ON CONFLICT (tenant_id, feature_code) DO UPDATE SET granted = EXCLUDED.granted, monthly_limit = EXCLUDED.monthly_limit,
                           reason = EXCLUDED.reason, created_by = EXCLUDED.created_by, expires_at = EXCLUDED.expires_at""")
                    .param("tenant", tenantId).param("feature", o.feature()).param("granted", o.granted()).param("limit", o.monthlyLimit()).param("reason", o.reason()).param("by", admin)
                    .param("expires", o.expiresAt() == null ? null : Timestamp.from(o.expiresAt())).update();
            Map<String, Object> after = new HashMap<>(Map.of("feature", o.feature(), "granted", o.granted()));
            after.put("monthlyLimit", o.monthlyLimit());
            record(db, tenantId, admin, "Changed a feature by hand", "entitlement_override", o.feature(), null, after, o.reason());
            outbox.publish(db, "subscription.events", "EntitlementsChanged", tenantId, tenantId, Map.of("feature", o.feature()));
            return entitlements.all(db, new TenantContext(tenantId, null));
        });
    }

    ApiResponse<List<AuditReader.Row>> audit(String cursor, int limit) {
        return platform.in(db -> auditReader.page(db, cursor, limit));
    }

    List<Flag> flags() {
        return platform.in(db -> db.sql("SELECT key, enabled, rollout_percent FROM feature_flag ORDER BY key").query(Flag.class).list());
    }

    Flag setFlag(Flag flag, UUID admin) {
        return platform.in(db -> {
            if (db.sql("UPDATE feature_flag SET enabled = ?, rollout_percent = ? WHERE key = ?").param(flag.enabled()).param(flag.rolloutPercent()).param(flag.key()).update() == 0) {
                throw ApiException.notFound();
            }
            record(db, null, admin, "Changed a feature flag", "feature_flag", flag.key(), null, Map.of("enabled", flag.enabled(), "rolloutPercent", flag.rolloutPercent()), null);
            return flag;
        });
    }

    List<Setting> settings() {
        return platform.in(db -> db.sql("SELECT key, value::text, description FROM platform_setting ORDER BY key").query((r, n) -> new Setting(r.getString(1), json.readTree(r.getString(2)), r.getString(3))).list());
    }

    Setting setSetting(String key, JsonNode value, UUID admin) {
        return platform.in(db -> {
            String before = db.sql("SELECT value::text FROM platform_setting WHERE key = ? FOR UPDATE").param(key).query(String.class).optional().orElseThrow(ApiException::notFound);
            JsonNode old = json.readTree(before);
            boolean fits = old.isBoolean() ? value.isBoolean() : value.isIntegralNumber() && value.canConvertToInt() && value.intValue() >= 0 && value.intValue() <= 100_000;
            if (!fits) {
                throw ApiException.field("value", old.isBoolean() ? "This setting is on or off." : "Enter a whole number, zero or more.");
            }
            db.sql("UPDATE platform_setting SET value = ?::jsonb WHERE key = ?").param(value.toString()).param(key).update();
            record(db, null, admin, "Changed a setting", "platform_setting", key, Map.of("value", before), Map.of("value", value.toString()), null);
            return new Setting(key, value, db.sql("SELECT description FROM platform_setting WHERE key = ?").param(key).query(String.class).single());
        });
    }

    private void record(JdbcClient db, UUID tenant, UUID admin, String action, String entity, Object id, Map<String, ?> before, Map<String, ?> after, String reason) {
        audit.write(db, new AuditLog.Entry(tenant, admin, AuditLog.By.PLATFORM_ADMIN, action, entity, id, before, after, reason));
    }

    private static Restaurant restaurant(ResultSet r) throws SQLException {
        return new Restaurant(r.getObject(1, UUID.class), r.getString(2), r.getString(3), Arrays.asList((String[]) r.getArray(4).getArray()), r.getString(5));
    }
}
