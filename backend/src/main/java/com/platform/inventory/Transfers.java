package com.platform.inventory;

import com.platform.common.audit.AuditLog;
import com.platform.common.audit.AuditLog.By;
import com.platform.common.database.TenantTransactions;
import com.platform.common.security.Actor;
import com.platform.common.web.ApiException;
import com.platform.common.web.Cursor;
import com.platform.common.web.ErrorCode;
import com.platform.inventory.InventoryData.Line;
import com.platform.inventory.InventoryData.Transfer;
import com.platform.inventory.InventoryData.TransferInput;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Stock sent from one branch to another. It leaves at once, carrying its value, and arrives when the other branch says so. */
@Service
class Transfers {
    private final JdbcClient jdbc;
    private final TenantTransactions transactions;
    private final Ledger ledger;
    private final AuditLog audit;

    Transfers(JdbcClient jdbc, TenantTransactions transactions, Ledger ledger, AuditLog audit) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.ledger = ledger;
        this.audit = audit;
    }

    Transfer send(Actor actor, String key, TransferInput in) {
        actor.requireBranch(in.fromBranchId());
        if (key == null || key.length() < 16 || key.length() > 64) {
            throw new ApiException(ErrorCode.BAD_REQUEST, "The Idempotency-Key must have 16 to 64 characters.");
        }
        if (in.fromBranchId().equals(in.toBranchId())) {
            throw ApiException.field("toBranchId", "Choose another branch to send to.");
        }
        UUID id = UUID.nameUUIDFromBytes((actor.userId() + ":transfer:" + key).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return transactions.in(actor.tenant(), () -> {
            jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))").param(id.toString()).query(r -> {});
            if (jdbc.sql("SELECT EXISTS (SELECT 1 FROM stock_transfer WHERE tenant_id = current_tenant() AND id = ?)").param(id).query(Boolean.class).single()) {
                return one(id);
            }
            long branches = jdbc.sql("SELECT count(*) FROM branch WHERE tenant_id = current_tenant() AND id IN (?, ?)").param(in.fromBranchId()).param(in.toBranchId()).query(Long.class).single();
            if (branches < 2) {
                throw ApiException.field("toBranchId", "Choose one of your branches.");
            }
            jdbc.sql("INSERT INTO stock_transfer (id, tenant_id, from_branch_id, to_branch_id, status, note, created_by) VALUES (?, ?, ?, ?, 'SENT', ?, ?)")
                    .param(id).param(actor.tenantId()).param(in.fromBranchId()).param(in.toBranchId()).param(blank(in.note())).param(actor.userId()).update();
            Set<UUID> seen = new HashSet<>();
            for (int i = 0; i < in.lines().size(); i++) {
                Line l = in.lines().get(i);
                String field = "lines[" + i + "].";
                String[] ing = ledger.ingredient(l.ingredientId()).orElseThrow(() -> ApiException.field(field + "ingredientId", "Choose an ingredient from the list."));
                if (!seen.add(l.ingredientId())) {
                    throw ApiException.field(field + "ingredientId", ing[0] + " is listed twice.");
                }
                BigDecimal base = Units.toBase(l.quantity(), l.unit(), ing[1], field + "unit", ing[0]);
                BigDecimal cost = ledger.averageCost(in.fromBranchId(), l.ingredientId());
                jdbc.sql("INSERT INTO stock_transfer_line (tenant_id, transfer_id, ingredient_id, quantity, unit_cost_paise) VALUES (?, ?, ?, ?, ?)")
                        .param(actor.tenantId()).param(id).param(l.ingredientId()).param(base).param(cost).update();
                ledger.record(new Ledger.Entry(actor.tenantId(), in.fromBranchId(), l.ingredientId(), null, "TRANSFER_OUT", base.negate(), cost, "TRANSFER", id, null, actor.userId()));
            }
            audit.write(jdbc, new AuditLog.Entry(actor.tenantId(), actor.userId(), By.MEMBER, "Sent stock to another branch", "stock_transfer", id, null, Map.of("lines", in.lines().size()), blank(in.note())));
            return one(id);
        });
    }

    Transfer receive(Actor actor, UUID id) {
        return transactions.in(actor.tenant(), () -> {
            Transfer t = lock(id);
            actor.requireBranch(t.toBranchId());
            if ("RECEIVED".equals(t.status())) {
                return t; // a second tap changes nothing
            }
            requireSent(t);
            for (Line l : raw(id)) {
                ledger.record(new Ledger.Entry(actor.tenantId(), t.toBranchId(), l.ingredientId(), null, "TRANSFER_IN", l.quantity(), cost(id, l.ingredientId()), "TRANSFER", id, null, actor.userId()));
            }
            jdbc.sql("UPDATE stock_transfer SET status = 'RECEIVED', received_at = now(), received_by = ? WHERE tenant_id = current_tenant() AND id = ?").param(actor.userId()).param(id).update();
            audit.write(jdbc, new AuditLog.Entry(actor.tenantId(), actor.userId(), By.MEMBER, "Received stock from another branch", "stock_transfer", id, null, null, null));
            return one(id);
        });
    }

    Transfer cancel(Actor actor, UUID id, String reason) {
        return transactions.in(actor.tenant(), () -> {
            Transfer t = lock(id);
            actor.requireBranch(t.fromBranchId());
            requireSent(t);
            // The stock comes back to where it left, at the value it left with.
            for (Line l : raw(id)) {
                ledger.record(new Ledger.Entry(actor.tenantId(), t.fromBranchId(), l.ingredientId(), null, "TRANSFER_IN", l.quantity(), cost(id, l.ingredientId()), "TRANSFER", id, null, actor.userId()));
            }
            jdbc.sql("UPDATE stock_transfer SET status = 'CANCELLED', cancel_reason = ? WHERE tenant_id = current_tenant() AND id = ?").param(reason.strip()).param(id).update();
            audit.write(jdbc, new AuditLog.Entry(actor.tenantId(), actor.userId(), By.MEMBER, "Cancelled a stock transfer", "stock_transfer", id, null, null, reason.strip()));
            return one(id);
        });
    }

    List<Transfer> page(Actor actor, UUID branchId, Cursor before, int limit) {
        if (branchId != null) {
            actor.requireBranch(branchId);
        }
        return transactions.in(actor.tenant(), () -> {
            List<UUID> ids = jdbc.sql("""
                    SELECT id FROM stock_transfer WHERE tenant_id = current_tenant()
                       AND (:all OR from_branch_id = ANY(:mine::uuid[]) OR to_branch_id = ANY(:mine::uuid[]))
                       AND (:branch::uuid IS NULL OR from_branch_id = :branch::uuid OR to_branch_id = :branch::uuid)
                       AND (created_at, id) < (:at, :id) ORDER BY created_at DESC, id DESC LIMIT :limit""")
                    .param("all", actor.allBranches()).param("mine", actor.branchIds().stream().map(UUID::toString).toArray(String[]::new)).param("branch", branchId)
                    .param("at", Timestamp.from(before.at())).param("id", before.id()).param("limit", limit + 1).query(UUID.class).list();
            return ids.stream().map(this::one).toList();
        });
    }

    private void requireSent(Transfer t) {
        if (!"SENT".equals(t.status())) {
            throw new ApiException(ErrorCode.ILLEGAL_TRANSITION, "This transfer is " + t.status().toLowerCase() + ".");
        }
    }

    private Transfer lock(UUID id) {
        jdbc.sql("SELECT id FROM stock_transfer WHERE tenant_id = current_tenant() AND id = ? FOR UPDATE").param(id).query(UUID.class).optional().orElseThrow(ApiException::notFound);
        return one(id);
    }

    private BigDecimal cost(UUID transfer, UUID ingredient) {
        return jdbc.sql("SELECT unit_cost_paise FROM stock_transfer_line WHERE tenant_id = current_tenant() AND transfer_id = ? AND ingredient_id = ?").param(transfer).param(ingredient).query(BigDecimal.class).single();
    }

    private List<Line> raw(UUID id) {
        return jdbc.sql("""
                SELECT l.ingredient_id, i.name, l.quantity, i.base_unit FROM stock_transfer_line l JOIN ingredient i ON i.tenant_id = l.tenant_id AND i.id = l.ingredient_id
                 WHERE l.tenant_id = current_tenant() AND l.transfer_id = ? ORDER BY i.name""").param(id)
                .query((r, n) -> new Line(r.getObject(1, UUID.class), r.getString(2), Stocks.plain(r.getBigDecimal(3)), r.getString(4))).list();
    }

    private Transfer one(UUID id) {
        return jdbc.sql("""
                SELECT t.id, t.from_branch_id, t.to_branch_id, f.name, d.name, t.status, t.note, t.created_at, t.received_at FROM stock_transfer t
                  JOIN branch f ON f.tenant_id = t.tenant_id AND f.id = t.from_branch_id JOIN branch d ON d.tenant_id = t.tenant_id AND d.id = t.to_branch_id
                 WHERE t.tenant_id = current_tenant() AND t.id = ?""").param(id)
                .query((r, n) -> new Transfer(r.getObject(1, UUID.class), r.getObject(2, UUID.class), r.getObject(3, UUID.class), r.getString(4), r.getString(5), r.getString(6), raw(id),
                        r.getString(7), r.getObject(8, OffsetDateTime.class).toInstant(), Optional.ofNullable(r.getObject(9, OffsetDateTime.class)).map(OffsetDateTime::toInstant).orElse(null))).single();
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
