package com.platform.table;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.platform.common.audit.AuditLog;
import com.platform.common.audit.AuditLog.By;
import com.platform.common.database.TenantTransactions;
import com.platform.common.security.Actor;
import com.platform.common.web.ApiException;
import com.platform.common.web.ErrorCode;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

@Service
class Tables {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Table(UUID id, @NotNull(message = "Choose a branch") UUID branchId, @NotBlank(message = "Enter a table number or name") @Size(max = 20) String label, @Min(value = 1, message = "Enter the number of seats") @Max(100) int seats,
                 @Size(max = 40) String area, @NotNull Boolean active, UUID openSessionId, List<UUID> assignedTo, java.time.Instant billRequestedAt, Boolean mine) {}

    private final JdbcClient jdbc;
    private final TenantTransactions transactions;
    private final TableSessions sessions;
    private final OpenOrders orders;
    private final AuditLog audit;

    Tables(JdbcClient jdbc, TenantTransactions transactions, TableSessions sessions, OpenOrders orders, AuditLog audit) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.sessions = sessions;
        this.orders = orders;
        this.audit = audit;
    }

    List<Table> list(Actor actor, UUID branchId) {
        if (branchId != null) {
            actor.requireBranch(branchId);
        }
        return transactions.in(actor.tenant(), () -> load(actor, branchId, null));
    }

    private List<Table> load(Actor actor, UUID branchId, UUID only) {
        return jdbc.sql("""
                SELECT t.id, t.branch_id, t.label, t.seats, t.area, t.is_active, s.id,
                       ARRAY(SELECT a.membership_id FROM table_assignment a JOIN membership m ON m.id = a.membership_id AND m.status = 'ACTIVE' WHERE a.table_id = t.id), s.bill_requested_at,
                       EXISTS (SELECT 1 FROM table_assignment a JOIN membership m ON m.id = a.membership_id AND m.status = 'ACTIVE' WHERE a.table_id = t.id AND m.user_id = :me::uuid)
                  FROM dining_table t LEFT JOIN table_session s ON s.table_id = t.id AND s.closed_at IS NULL
                 WHERE (:branch::uuid IS NULL OR t.branch_id = :branch::uuid) AND (:only::uuid IS NULL OR t.id = :only::uuid) AND (:all OR t.branch_id = ANY(:mine::uuid[]))
                 ORDER BY t.area NULLS FIRST, length(t.label), t.label""")
                .param("branch", branchId).param("only", only).param("me", actor.userId()).param("all", actor.allBranches()).param("mine", actor.branchIds().stream().map(UUID::toString).toArray(String[]::new))
                .query((r, n) -> new Table(r.getObject(1, UUID.class), r.getObject(2, UUID.class), r.getString(3), r.getInt(4), r.getString(5), r.getBoolean(6), r.getObject(7, UUID.class),
                        Arrays.asList((UUID[]) r.getArray(8).getArray()), r.getObject(9, java.time.OffsetDateTime.class) == null ? null : r.getObject(9, java.time.OffsetDateTime.class).toInstant(), r.getBoolean(10))).list();
    }

    Table save(Actor actor, UUID id, Table in) {
        actor.requireBranch(in.branchId());
        return transactions.in(actor.tenant(), () -> {
            UUID tableId = id == null ? UUID.randomUUID() : id;
            String label = in.label().strip();
            String area = in.area() == null || in.area().isBlank() ? null : in.area().strip();
            Table before = id == null ? null : find(actor, id);
            if (jdbc.sql("SELECT count(*) FROM dining_table WHERE branch_id = ? AND lower(label) = lower(?) AND id <> ?").param(in.branchId()).param(label).param(tableId).query(Long.class).single() > 0) {
                throw ApiException.field("label", "This branch already has a table called " + label + ".");
            }
            if (before == null) {
                jdbc.sql("INSERT INTO dining_table (id, tenant_id, branch_id, label, seats, area, is_active) VALUES (?, ?, ?, ?, ?, ?, ?)").param(tableId).param(actor.tenantId()).param(in.branchId())
                        .param(label).param(in.seats()).param(area).param(in.active()).update();
            } else {
                if (!before.branchId().equals(in.branchId())) {
                    throw ApiException.field("branchId", "A table cannot move to another branch.");
                }
                if (!in.active() && before.openSessionId() != null) {
                    end(before.openSessionId());
                }
                jdbc.sql("UPDATE dining_table SET label = ?, seats = ?, area = ?, is_active = ? WHERE id = ?").param(label).param(in.seats()).param(area).param(in.active()).param(tableId).update();
            }
            audit.write(jdbc, new AuditLog.Entry(actor.tenantId(), actor.userId(), By.MEMBER, before == null ? "Added a table" : "Edited a table", "dining_table", tableId,
                    before == null ? null : Map.of("label", before.label(), "active", before.active()), Map.of("label", label, "active", in.active()), null));
            return find(actor, tableId);
        });
    }

    void assign(Actor actor, UUID id, List<UUID> memberships) {
        transactions.in(actor.tenant(), () -> {
            Table table = find(actor, id);
            List<UUID> wanted = memberships.stream().distinct().toList();
            String[] ids = wanted.stream().map(UUID::toString).toArray(String[]::new);
            long working = jdbc.sql("""
                    SELECT count(*) FROM membership m JOIN role r ON r.id = m.role_id WHERE m.tenant_id = current_tenant() AND m.status = 'ACTIVE' AND m.id = ANY(?::uuid[])
                       AND (r.all_branches OR EXISTS (SELECT 1 FROM membership_branch b WHERE b.membership_id = m.id AND b.branch_id = ?))""").param(ids).param(table.branchId()).query(Long.class).single();
            if (working != wanted.size()) {
                throw ApiException.field("membershipIds", "Choose people who work at this branch.");
            }
            jdbc.sql("DELETE FROM table_assignment WHERE table_id = ?").param(id).update();
            jdbc.sql("INSERT INTO table_assignment (tenant_id, table_id, membership_id) SELECT ?, ?, unnest(?::uuid[])").param(actor.tenantId()).param(id).param(ids).update();
            return null;
        });
    }

    void clear(Actor actor, UUID id) {
        transactions.in(actor.tenant(), () -> {
            Table table = find(actor, id);
            if (table.openSessionId() != null) {
                end(table.openSessionId());
            }
            return null;
        });
    }

    private void end(UUID sessionId) {
        if (orders.anyAt(sessionId)) {
            throw new ApiException(ErrorCode.CONFLICT, "This table still has open orders. Complete or cancel them first.");
        }
        sessions.close(sessionId);
    }

    Table find(Actor actor, UUID id) {
        return load(actor, null, id).stream().findFirst().orElseThrow(ApiException::notFound);
    }
}
