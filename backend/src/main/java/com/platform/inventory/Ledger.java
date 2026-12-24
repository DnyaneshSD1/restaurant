package com.platform.inventory;

import com.platform.common.events.Outbox;
import com.platform.employee.Memberships;
import com.platform.subscription.Entitlements;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Every change to stock is a row here; the database keeps the balance and the average cost. Stock going out
 * records what it was worth at that moment, so reports can value it later without guessing.
 */
@Component
@Transactional(propagation = Propagation.MANDATORY)
public class Ledger {
    /** @param unitCost paise per base unit; null means the branch's current average */
    public record Entry(UUID tenantId, UUID branchId, UUID ingredientId, UUID batchId, String kind, BigDecimal quantity, BigDecimal unitCost,
                        String sourceType, UUID sourceId, String reason, UUID actorUserId) {}

    private final JdbcClient jdbc;
    private final Entitlements entitlements;
    private final Memberships memberships;
    private final Outbox outbox;

    Ledger(JdbcClient jdbc, Entitlements entitlements, Memberships memberships, Outbox outbox) {
        this.jdbc = jdbc;
        this.entitlements = entitlements;
        this.memberships = memberships;
        this.outbox = outbox;
    }

    /** Records the movement once. A repeat for the same source, ingredient, kind and batch does nothing and returns empty. */
    public Optional<UUID> record(Entry e) {
        Optional<java.time.OffsetDateTime> before = jdbc.sql("SELECT low_since FROM stock_balance WHERE tenant_id = current_tenant() AND branch_id = ? AND ingredient_id = ?")
                .param(e.branchId()).param(e.ingredientId()).query((r, n) -> Optional.ofNullable(r.getObject(1, java.time.OffsetDateTime.class))).optional().flatMap(x -> x);
        BigDecimal cost = e.unitCost() != null ? e.unitCost() : averageCost(e.branchId(), e.ingredientId());
        Optional<UUID> id = jdbc.sql("""
                INSERT INTO stock_movement (tenant_id, branch_id, ingredient_id, batch_id, kind, quantity, unit_cost_paise, source_type, source_id, reason, actor_user_id)
                VALUES (?, ?, ?, ?::uuid, ?, ?, ?, ?, ?, ?, ?::uuid) ON CONFLICT DO NOTHING RETURNING id""")
                .param(e.tenantId()).param(e.branchId()).param(e.ingredientId()).param(e.batchId()).param(e.kind()).param(e.quantity()).param(cost)
                .param(e.sourceType()).param(e.sourceId()).param(e.reason()).param(e.actorUserId()).query(UUID.class).optional();
        if (id.isPresent() && before.isEmpty() && e.quantity().signum() < 0) {
            alertIfLow(e.tenantId(), e.branchId(), e.ingredientId());
        }
        return id;
    }

    public UUID batch(UUID tenantId, UUID branchId, UUID ingredientId, String code, LocalDate expiresOn, BigDecimal unitCost) {
        return jdbc.sql("INSERT INTO stock_batch (tenant_id, branch_id, ingredient_id, batch_code, expires_on, unit_cost_paise) VALUES (?, ?, ?, ?, ?, ?) RETURNING id")
                .param(tenantId).param(branchId).param(ingredientId).param(code).param(expiresOn).param(unitCost).query(UUID.class).single();
    }

    public BigDecimal averageCost(UUID branchId, UUID ingredientId) {
        return jdbc.sql("SELECT average_cost_paise FROM stock_balance WHERE tenant_id = current_tenant() AND branch_id = ? AND ingredient_id = ?")
                .param(branchId).param(ingredientId).query(BigDecimal.class).optional().orElse(BigDecimal.ZERO);
    }

    /** The ingredient's name and base unit, or empty if this restaurant has no such ingredient. */
    public Optional<String[]> ingredient(UUID ingredientId) {
        return jdbc.sql("SELECT name, base_unit, archived_at IS NOT NULL FROM ingredient WHERE tenant_id = current_tenant() AND id = ?").param(ingredientId)
                .query((r, n) -> new String[] {r.getString(1), r.getString(2), String.valueOf(r.getBoolean(3))}).optional();
    }

    /** Tells the people who look after stock at that branch, once each time an ingredient falls to its reorder level. */
    private void alertIfLow(UUID tenantId, UUID branchId, UUID ingredientId) {
        record Now(String name, String unit, String branch, BigDecimal quantity, boolean low) {}
        Now now = jdbc.sql("""
                SELECT i.name, i.base_unit AS unit, b.name AS branch, s.quantity, s.low_since IS NOT NULL AS low FROM stock_balance s
                  JOIN ingredient i ON i.tenant_id = s.tenant_id AND i.id = s.ingredient_id JOIN branch b ON b.tenant_id = s.tenant_id AND b.id = s.branch_id
                 WHERE s.tenant_id = current_tenant() AND s.branch_id = ? AND s.ingredient_id = ?""").param(branchId).param(ingredientId).query(Now.class).single();
        if (!now.low() || !entitlements.includes(jdbc, tenantId, "inventory.alerts")) {
            return;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("branchId", branchId);
        payload.put("ingredientId", ingredientId);
        payload.put("notice", Map.of("template", "stock.low", "users", memberships.usersWith(jdbc, branchId, "inventory.view"),
                "data", Map.of("ingredient", now.name(), "branch", now.branch(), "quantity", Units.words(now.quantity(), now.unit()))));
        outbox.publish(jdbc, "inventory.events", "StockLow", tenantId, ingredientId, payload);
    }
}
