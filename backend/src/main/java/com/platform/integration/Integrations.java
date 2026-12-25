package com.platform.integration;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.platform.common.audit.AuditLog;
import com.platform.common.database.TenantTransactions;
import com.platform.common.security.Actor;
import com.platform.common.web.ApiException;
import com.platform.common.web.ErrorCode;
import com.platform.employee.Memberships;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Connections to delivery apps, the dishes matched to each app's items, and what was exchanged with them. */
@Service
class Integrations {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record ConnectionView(UUID id, UUID branchId, String branchName, String provider, String outletRef, String status, boolean adapterInstalled, String webhookUrl, int mappedItems,
                          Instant requestedAt, String problem) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Mapping(String externalItemRef, UUID menuItemId, UUID variantId, String name) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Entry(UUID id, String operation, String outcome, String detail, Instant at) {}

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Map<String, String> NAMES = Map.of("ZOMATO", "Zomato", "SWIGGY", "Swiggy", "MIDDLEWARE", "the middleware");

    private final JdbcClient jdbc;
    private final TenantTransactions transactions;
    private final Memberships memberships;
    private final AuditLog audit;
    private final Set<String> installed = new HashSet<>();
    private final String origin;

    Integrations(JdbcClient jdbc, TenantTransactions transactions, Memberships memberships, AuditLog audit, List<DeliveryPlatform> adapters,
                 @Value("${platform.public-origin}") String origin) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.memberships = memberships;
        this.audit = audit;
        adapters.forEach(a -> installed.add(a.provider()));
        this.origin = origin;
    }

    boolean installed(String provider) {
        return installed.contains(provider);
    }

    List<ConnectionView> list(Actor actor) {
        return transactions.in(actor.tenant(), () -> jdbc.sql(SELECT + " ORDER BY b.name, c.provider").query((r, n) -> view(r)).list().stream()
                .filter(c -> actor.allBranches() || actor.worksAt(c.branchId())).toList());
    }

    ConnectionView request(Actor actor, UUID branchId, String provider, String outletRef) {
        actor.requireBranch(branchId);
        String publicId = token();
        return transactions.in(actor.tenant(), () -> {
            if (jdbc.sql("SELECT count(*) FROM branch WHERE tenant_id = current_tenant() AND id = ?").param(branchId).query(Long.class).single() == 0) {
                throw ApiException.field("branchId", "Choose a branch.");
            }
            UUID id;
            try {
                id = jdbc.sql("""
                        INSERT INTO provider_connection (tenant_id, branch_id, provider, public_id, outlet_ref, status, requested_by)
                        VALUES (current_tenant(), ?, ?, ?, ?, 'AWAITING_APPROVAL', ?) RETURNING id""")
                        .param(branchId).param(provider).param(publicId).param(outletRef.strip()).param(memberships.idOf(jdbc, actor.userId())).query(UUID.class).single();
            } catch (DuplicateKeyException e) {
                throw new ApiException(ErrorCode.CONFLICT, "This branch already has a connection to " + NAMES.get(provider) + ".");
            }
            audit.write(jdbc, new AuditLog.Entry(actor.tenantId(), actor.userId(), AuditLog.By.MEMBER, "Asked to connect a delivery app", "provider_connection", id, null,
                    Map.of("provider", provider, "outletRef", outletRef.strip()), null));
            log(id, "REQUEST", "OK", installed(provider) ? "Waiting for " + NAMES.get(provider) + " to approve this outlet."
                    : NAMES.get(provider) + " has not approved the platform yet, so nothing is sent until it does.");
            return one(id);
        });
    }

    void delete(Actor actor, UUID id) {
        transactions.in(actor.tenant(), () -> {
            ConnectionView c = find(actor, id);
            jdbc.sql("DELETE FROM provider_connection WHERE tenant_id = current_tenant() AND id = ?").param(id).update();
            audit.write(jdbc, new AuditLog.Entry(actor.tenantId(), actor.userId(), AuditLog.By.MEMBER, "Removed a delivery app connection", "provider_connection", id,
                    Map.of("provider", c.provider(), "status", c.status()), null, null));
            return null;
        });
    }

    List<Mapping> mappings(Actor actor, UUID id) {
        return transactions.in(actor.tenant(), () -> {
            find(actor, id);
            return mappingsOf(id);
        });
    }

    /** Replaces the whole list. Each app item matches one dish, and a dish's size where it has sizes. */
    List<Mapping> replace(Actor actor, UUID id, List<Mapping> wanted) {
        return transactions.in(actor.tenant(), () -> {
            find(actor, id);
            Set<String> seen = new HashSet<>();
            for (int i = 0; i < wanted.size(); i++) {
                Mapping m = wanted.get(i);
                if (!seen.add(m.externalItemRef().strip())) {
                    throw ApiException.field("[" + i + "].externalItemRef", "Each app item can match only one dish.");
                }
                record Item(boolean found, boolean hasSizes, boolean variantFits) {}
                Item item = jdbc.sql("""
                        SELECT true AS found, EXISTS (SELECT 1 FROM menu_item_variant v WHERE v.tenant_id = i.tenant_id AND v.menu_item_id = i.id) AS has_sizes,
                               (?::uuid IS NULL OR EXISTS (SELECT 1 FROM menu_item_variant v WHERE v.tenant_id = i.tenant_id AND v.menu_item_id = i.id AND v.id = ?::uuid)) AS variant_fits
                          FROM menu_item i WHERE i.tenant_id = current_tenant() AND i.id = ? AND i.archived_at IS NULL""")
                        .param(m.variantId()).param(m.variantId()).param(m.menuItemId()).query(Item.class).optional().orElse(new Item(false, false, false));
                if (!item.found()) {
                    throw ApiException.field("[" + i + "].menuItemId", "Choose a dish from your menu.");
                }
                if (!item.variantFits() || (item.hasSizes() && m.variantId() == null)) {
                    throw ApiException.field("[" + i + "].variantId", "Choose the size this app item is.");
                }
            }
            jdbc.sql("DELETE FROM provider_item_mapping WHERE tenant_id = current_tenant() AND connection_id = ?").param(id).update();
            for (Mapping m : wanted) {
                jdbc.sql("INSERT INTO provider_item_mapping (tenant_id, connection_id, external_item_ref, menu_item_id, variant_id) VALUES (current_tenant(), ?, ?, ?, ?)")
                        .param(id).param(m.externalItemRef().strip()).param(m.menuItemId()).param(m.variantId()).update();
            }
            log(id, "MAP_ITEMS", "OK", wanted.size() + (wanted.size() == 1 ? " item matched" : " items matched"));
            return mappingsOf(id);
        });
    }

    List<Entry> log(Actor actor, UUID id, Instant before, UUID beforeId, int limit) {
        return transactions.in(actor.tenant(), () -> {
            find(actor, id);
            return jdbc.sql("""
                    SELECT id, operation, outcome, detail, at FROM provider_sync_log WHERE tenant_id = current_tenant() AND connection_id = ? AND (at, id) < (?, ?)
                     ORDER BY at DESC, id DESC LIMIT ?""").param(id).param(java.sql.Timestamp.from(before)).param(beforeId).param(limit + 1)
                    .query((r, n) -> new Entry(r.getObject(1, UUID.class), r.getString(2), r.getString(3), r.getString(4), r.getObject(5, OffsetDateTime.class).toInstant())).list();
        });
    }

    /** Within the caller's tenant transaction. */
    void log(UUID connectionId, String operation, String outcome, String detail) {
        jdbc.sql("INSERT INTO provider_sync_log (tenant_id, connection_id, operation, outcome, detail) VALUES (current_tenant(), ?, ?, ?, left(?, 500))")
                .param(connectionId).param(operation).param(outcome).param(detail).update();
    }

    private ConnectionView find(Actor actor, UUID id) {
        ConnectionView c = jdbc.sql(SELECT + " AND c.id = ?").param(id).query((r, n) -> view(r)).optional().orElseThrow(ApiException::notFound);
        actor.requireBranch(c.branchId());
        return c;
    }

    private ConnectionView one(UUID id) {
        return jdbc.sql(SELECT + " AND c.id = ?").param(id).query((r, n) -> view(r)).single();
    }

    private List<Mapping> mappingsOf(UUID id) {
        return jdbc.sql("""
                SELECT m.external_item_ref, m.menu_item_id, m.variant_id, i.name || coalesce(' (' || v.name || ')', '') FROM provider_item_mapping m
                  JOIN menu_item i ON i.tenant_id = m.tenant_id AND i.id = m.menu_item_id LEFT JOIN menu_item_variant v ON v.tenant_id = m.tenant_id AND v.id = m.variant_id
                 WHERE m.tenant_id = current_tenant() AND m.connection_id = ? ORDER BY m.external_item_ref""").param(id)
                .query((r, n) -> new Mapping(r.getString(1), r.getObject(2, UUID.class), r.getObject(3, UUID.class), r.getString(4))).list();
    }

    private static final String SELECT = """
            SELECT c.id, c.branch_id, b.name, c.provider, c.outlet_ref, c.status, c.public_id, c.requested_at, c.problem,
                   (SELECT count(*) FROM provider_item_mapping m WHERE m.tenant_id = c.tenant_id AND m.connection_id = c.id)::int
              FROM provider_connection c JOIN branch b ON b.tenant_id = c.tenant_id AND b.id = c.branch_id WHERE c.tenant_id = current_tenant()\s""";

    private ConnectionView view(java.sql.ResultSet r) throws java.sql.SQLException {
        String status = r.getString(6);
        return new ConnectionView(r.getObject(1, UUID.class), r.getObject(2, UUID.class), r.getString(3), r.getString(4), r.getString(5), status, installed(r.getString(4)),
                "ACTIVE".equals(status) ? origin + "/api/v1/webhooks/delivery/" + r.getString(7) : null, r.getInt(10), r.getObject(8, OffsetDateTime.class).toInstant(), r.getString(9));
    }

    static String name(String provider) {
        return Optional.ofNullable(NAMES.get(provider)).orElse(provider);
    }

    private static String token() {
        byte[] b = new byte[24];
        RANDOM.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }
}
