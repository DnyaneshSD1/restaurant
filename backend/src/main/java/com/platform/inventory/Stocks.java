package com.platform.inventory;

import com.platform.common.audit.AuditLog;
import com.platform.common.audit.AuditLog.By;
import com.platform.common.database.TenantTransactions;
import com.platform.common.security.Actor;
import com.platform.common.web.ApiException;
import com.platform.common.web.Cursor;
import com.platform.inventory.InventoryData.Alerts;
import com.platform.inventory.InventoryData.Expiring;
import com.platform.inventory.InventoryData.Low;
import com.platform.inventory.InventoryData.Movement;
import com.platform.inventory.InventoryData.MovementInput;
import com.platform.inventory.InventoryData.Report;
import com.platform.inventory.InventoryData.ReportRow;
import com.platform.inventory.InventoryData.Stock;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** What is in stock at a branch, what it is worth, and every change to it. */
@Service
class Stocks {
    static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");

    private final JdbcClient jdbc;
    private final TenantTransactions transactions;
    private final Ledger ledger;
    private final AuditLog audit;
    private final Clock clock;

    Stocks(JdbcClient jdbc, TenantTransactions transactions, Ledger ledger, AuditLog audit, Clock clock) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.ledger = ledger;
        this.audit = audit;
        this.clock = clock;
    }

    /** Every active ingredient, with what this branch holds. Value counts only what is there: stock below zero is worth nothing. */
    List<Stock> at(Actor actor, UUID branchId) {
        actor.requireBranch(branchId);
        return transactions.in(actor.tenant(), () -> {
            branch(branchId);
            return jdbc.sql("""
                    SELECT i.id, i.name, i.base_unit, coalesce(s.quantity, 0), s.reorder_level, coalesce(s.average_cost_paise, 0) FROM ingredient i
                      LEFT JOIN stock_balance s ON s.tenant_id = i.tenant_id AND s.ingredient_id = i.id AND s.branch_id = ?
                     WHERE i.tenant_id = current_tenant() AND i.archived_at IS NULL ORDER BY lower(i.name), i.id""").param(branchId).query((r, n) -> stock(r)).list();
        });
    }

    Stock reorderLevel(Actor actor, UUID branchId, UUID ingredientId, BigDecimal level) {
        actor.requireBranch(branchId);
        return transactions.in(actor.tenant(), () -> {
            branch(branchId);
            String[] ing = ledger.ingredient(ingredientId).orElseThrow(ApiException::notFound);
            jdbc.sql("""
                    INSERT INTO stock_balance (tenant_id, branch_id, ingredient_id, reorder_level) VALUES (?, ?, ?, ?)
                    ON CONFLICT (tenant_id, branch_id, ingredient_id) DO UPDATE SET reorder_level = EXCLUDED.reorder_level,
                      low_since = CASE WHEN EXCLUDED.reorder_level IS NULL OR stock_balance.quantity > EXCLUDED.reorder_level THEN NULL ELSE coalesce(stock_balance.low_since, now()) END""")
                    .param(actor.tenantId()).param(branchId).param(ingredientId).param(level).update();
            audit.write(jdbc, new AuditLog.Entry(actor.tenantId(), actor.userId(), By.MEMBER, "Set a reorder level", "ingredient", ingredientId, null,
                    Map.of("ingredient", ing[0], "level", level == null ? "off" : Units.words(level, ing[1])), null));
            return one(branchId, ingredientId);
        });
    }

    /** A count that differs from the books, or food thrown away. Both need a reason, which goes to the audit log. */
    Movement adjust(Actor actor, String key, MovementInput in) {
        actor.requireBranch(in.branchId());
        if (key == null || key.length() < 16 || key.length() > 64) {
            throw new ApiException(com.platform.common.web.ErrorCode.BAD_REQUEST, "The Idempotency-Key must have 16 to 64 characters.");
        }
        if (in.quantity().signum() == 0 || "WASTE".equals(in.kind()) && in.quantity().signum() < 0) {
            throw ApiException.field("quantity", "WASTE".equals(in.kind()) ? "Enter how much was thrown away." : "Enter how much more or less there is.");
        }
        return transactions.in(actor.tenant(), () -> {
            branch(in.branchId());
            String[] ing = ledger.ingredient(in.ingredientId()).orElseThrow(() -> ApiException.field("ingredientId", "Choose an ingredient from the list."));
            BigDecimal base = Units.toBase(in.quantity().abs(), in.unit(), ing[1], "unit", ing[0]);
            BigDecimal signed = "WASTE".equals(in.kind()) || in.quantity().signum() < 0 ? base.negate() : base;
            // The key names the request, so sending it again records nothing new.
            UUID source = UUID.nameUUIDFromBytes((actor.userId() + ":" + key).getBytes(StandardCharsets.UTF_8));
            String type = "WASTE".equals(in.kind()) ? "WASTE" : "COUNT";
            ledger.record(new Ledger.Entry(actor.tenantId(), in.branchId(), in.ingredientId(), null, in.kind(), signed, null, type, source, in.reason().strip(), actor.userId()))
                    .ifPresent(id -> audit.write(jdbc, new AuditLog.Entry(actor.tenantId(), actor.userId(), By.MEMBER, "WASTE".equals(in.kind()) ? "Recorded waste" : "Adjusted stock",
                            "ingredient", in.ingredientId(), null, Map.of("ingredient", ing[0], "change", Units.words(signed, ing[1])), in.reason().strip())));
            return jdbc.sql(MOVEMENTS + " AND m.source_type = ? AND m.source_id = ? AND m.ingredient_id = ?").param(type).param(source).param(in.ingredientId()).query((r, n) -> movement(r)).single();
        });
    }

    private static final String MOVEMENTS = """
            SELECT m.id, m.branch_id, m.ingredient_id, i.name, m.kind, m.quantity, i.base_unit, m.reason, m.source_type, m.at FROM stock_movement m
              JOIN ingredient i ON i.tenant_id = m.tenant_id AND i.id = m.ingredient_id WHERE m.tenant_id = current_tenant()""";

    List<Movement> movements(Actor actor, UUID branchId, UUID ingredientId, Cursor before, int limit) {
        if (branchId != null) {
            actor.requireBranch(branchId);
        }
        return transactions.in(actor.tenant(), () -> jdbc.sql(MOVEMENTS + """
                 AND (:all OR m.branch_id = ANY(:mine::uuid[])) AND (:branch::uuid IS NULL OR m.branch_id = :branch::uuid) AND (:ing::uuid IS NULL OR m.ingredient_id = :ing::uuid)
                 AND (m.at, m.id) < (:at, :id) ORDER BY m.at DESC, m.id DESC LIMIT :limit""")
                .param("all", actor.allBranches()).param("mine", actor.branchIds().stream().map(UUID::toString).toArray(String[]::new)).param("branch", branchId).param("ing", ingredientId)
                .param("at", Timestamp.from(before.at())).param("id", before.id()).param("limit", limit + 1).query((r, n) -> movement(r)).list());
    }

    Alerts alerts(Actor actor, UUID branchId) {
        if (branchId != null) {
            actor.requireBranch(branchId);
        }
        LocalDate today = LocalDate.now(clock.withZone(INDIA));
        return transactions.in(actor.tenant(), () -> {
            String[] mine = actor.branchIds().stream().map(UUID::toString).toArray(String[]::new);
            List<Low> low = jdbc.sql("""
                    SELECT s.branch_id, b.name, s.ingredient_id, i.name, i.base_unit, s.quantity, s.reorder_level FROM stock_balance s
                      JOIN ingredient i ON i.tenant_id = s.tenant_id AND i.id = s.ingredient_id JOIN branch b ON b.tenant_id = s.tenant_id AND b.id = s.branch_id
                     WHERE s.tenant_id = current_tenant() AND i.archived_at IS NULL AND s.reorder_level IS NOT NULL AND s.quantity <= s.reorder_level
                       AND (:all OR s.branch_id = ANY(:mine::uuid[])) AND (:branch::uuid IS NULL OR s.branch_id = :branch::uuid)
                     ORDER BY s.quantity / nullif(s.reorder_level, 0) NULLS FIRST, i.name""")
                    .param("all", actor.allBranches()).param("mine", mine).param("branch", branchId)
                    .query((r, n) -> new Low(r.getObject(1, UUID.class), r.getString(2), r.getObject(3, UUID.class), r.getString(4), r.getString(5), plain(r.getBigDecimal(6)), plain(r.getBigDecimal(7)))).list();
            // Batches are not drawn down one by one, so a batch counts while the branch still holds some of that ingredient.
            List<Expiring> expiring = jdbc.sql("""
                    SELECT x.id, x.branch_id, b.name, x.ingredient_id, i.name, x.batch_code, x.expires_on, coalesce(sum(m.quantity), 0), i.base_unit FROM stock_batch x
                      JOIN ingredient i ON i.tenant_id = x.tenant_id AND i.id = x.ingredient_id JOIN branch b ON b.tenant_id = x.tenant_id AND b.id = x.branch_id
                      JOIN stock_balance s ON s.tenant_id = x.tenant_id AND s.branch_id = x.branch_id AND s.ingredient_id = x.ingredient_id AND s.quantity > 0
                      LEFT JOIN stock_movement m ON m.tenant_id = x.tenant_id AND m.batch_id = x.id AND m.kind = 'RECEIPT'
                     WHERE x.tenant_id = current_tenant() AND x.expires_on BETWEEN :from AND :to AND i.archived_at IS NULL
                       AND (:all OR x.branch_id = ANY(:mine::uuid[])) AND (:branch::uuid IS NULL OR x.branch_id = :branch::uuid)
                     GROUP BY x.tenant_id, x.id, b.name, i.name, i.base_unit ORDER BY x.expires_on, i.name LIMIT 100""")
                    .param("from", today.minusDays(14)).param("to", today.plusDays(7)).param("all", actor.allBranches()).param("mine", mine).param("branch", branchId)
                    .query((r, n) -> new Expiring(r.getObject(1, UUID.class), r.getObject(2, UUID.class), r.getString(3), r.getObject(4, UUID.class), r.getString(5), r.getString(6),
                            r.getObject(7, LocalDate.class), plain(r.getBigDecimal(8)), r.getString(9))).list();
            return new Alerts(low, expiring);
        });
    }

    /** Days are counted in India's time, from the start of the first day to the end of the last. */
    Report report(Actor actor, UUID branchId, LocalDate from, LocalDate to) {
        actor.requireBranch(branchId);
        if (to.isBefore(from)) {
            throw ApiException.field("to", "The end comes before the start.");
        }
        if (ChronoUnit.DAYS.between(from, to) > 366) {
            throw ApiException.field("to", "Choose at most a year.");
        }
        OffsetDateTime start = from.atStartOfDay(INDIA).toOffsetDateTime();
        OffsetDateTime end = to.plusDays(1).atStartOfDay(INDIA).toOffsetDateTime();
        return transactions.in(actor.tenant(), () -> {
            branch(branchId);
            List<ReportRow> rows = jdbc.sql("""
                    SELECT i.id, i.name, i.base_unit,
                           coalesce(sum(m.quantity) FILTER (WHERE m.at < :start), 0) AS opening,
                           coalesce(sum(m.quantity) FILTER (WHERE m.at >= :start AND m.kind = 'RECEIPT'), 0) AS received,
                           -coalesce(sum(m.quantity) FILTER (WHERE m.at >= :start AND m.kind IN ('CONSUME','REVERSE')), 0) AS used,
                           -coalesce(sum(m.quantity) FILTER (WHERE m.at >= :start AND m.kind = 'WASTE'), 0) AS wasted,
                           coalesce(sum(m.quantity) FILTER (WHERE m.at >= :start AND m.kind = 'ADJUST'), 0) AS adjusted,
                           coalesce(sum(m.quantity) FILTER (WHERE m.at >= :start AND m.kind IN ('TRANSFER_IN','TRANSFER_OUT')), 0) AS transferred,
                           coalesce(sum(m.quantity), 0) AS closing
                      FROM ingredient i LEFT JOIN stock_movement m ON m.tenant_id = i.tenant_id AND m.ingredient_id = i.id AND m.branch_id = :branch AND m.at < :end
                     WHERE i.tenant_id = current_tenant() GROUP BY i.tenant_id, i.id HAVING count(m.id) > 0 OR bool_and(i.archived_at IS NULL) ORDER BY lower(i.name)""")
                    .param("start", start).param("end", end).param("branch", branchId)
                    .query((r, n) -> new ReportRow(r.getObject(1, UUID.class), r.getString(2), r.getString(3), plain(r.getBigDecimal(4)), plain(r.getBigDecimal(5)), plain(r.getBigDecimal(6)),
                            plain(r.getBigDecimal(7)), plain(r.getBigDecimal(8)), plain(r.getBigDecimal(9)), plain(r.getBigDecimal(10)))).list();
            record Values(BigDecimal used, BigDecimal wasted, BigDecimal received) {}
            Values v = jdbc.sql("""
                    SELECT -coalesce(sum(quantity * coalesce(unit_cost_paise, 0)) FILTER (WHERE kind IN ('CONSUME','REVERSE')), 0),
                           -coalesce(sum(quantity * coalesce(unit_cost_paise, 0)) FILTER (WHERE kind = 'WASTE'), 0),
                           coalesce(sum(quantity * coalesce(unit_cost_paise, 0)) FILTER (WHERE kind = 'RECEIPT'), 0)
                      FROM stock_movement WHERE tenant_id = current_tenant() AND branch_id = ? AND at >= ? AND at < ?""").param(branchId).param(start).param(end)
                    .query((r, n) -> new Values(r.getBigDecimal(1), r.getBigDecimal(2), r.getBigDecimal(3))).single();
            BigDecimal held = jdbc.sql("SELECT coalesce(sum(greatest(quantity, 0) * average_cost_paise), 0) FROM stock_balance WHERE tenant_id = current_tenant() AND branch_id = ?")
                    .param(branchId).query(BigDecimal.class).single();
            return new Report(from, to, rows, paise(v.used()), paise(v.wasted()), paise(v.received()), paise(held));
        });
    }

    private Stock one(UUID branchId, UUID ingredientId) {
        return jdbc.sql("""
                SELECT i.id, i.name, i.base_unit, coalesce(s.quantity, 0), s.reorder_level, coalesce(s.average_cost_paise, 0) FROM ingredient i
                  LEFT JOIN stock_balance s ON s.tenant_id = i.tenant_id AND s.ingredient_id = i.id AND s.branch_id = ?
                 WHERE i.tenant_id = current_tenant() AND i.id = ?""").param(branchId).param(ingredientId).query((r, n) -> stock(r)).single();
    }

    private void branch(UUID branchId) {
        if (!jdbc.sql("SELECT EXISTS (SELECT 1 FROM branch WHERE tenant_id = current_tenant() AND id = ?)").param(branchId).query(Boolean.class).single()) {
            throw ApiException.notFound();
        }
    }

    private static Stock stock(ResultSet r) throws SQLException {
        BigDecimal quantity = r.getBigDecimal(4);
        BigDecimal level = r.getBigDecimal(5);
        BigDecimal cost = r.getBigDecimal(6);
        return new Stock(r.getObject(1, UUID.class), r.getString(2), r.getString(3), plain(quantity), plain(level), paise(quantity.max(BigDecimal.ZERO).multiply(cost)),
                cost.setScale(4, RoundingMode.HALF_UP).stripTrailingZeros(), level != null && quantity.compareTo(level) <= 0);
    }

    private static Movement movement(ResultSet r) throws SQLException {
        return new Movement(r.getObject(1, UUID.class), r.getObject(2, UUID.class), r.getObject(3, UUID.class), r.getString(4), r.getString(5), plain(r.getBigDecimal(6)), r.getString(7),
                r.getString(8), r.getString(9), r.getObject(10, OffsetDateTime.class).toInstant());
    }

    static long paise(BigDecimal amount) {
        return amount.setScale(0, RoundingMode.HALF_UP).longValueExact();
    }

    static BigDecimal plain(BigDecimal b) {
        if (b == null) {
            return null;
        }
        BigDecimal s = b.stripTrailingZeros();
        return s.scale() < 0 ? s.setScale(0) : s;
    }
}
