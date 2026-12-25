package com.platform.payment;

import com.platform.common.audit.AuditLog;
import com.platform.common.database.TenantTransactions;
import com.platform.common.security.Actor;
import com.platform.common.web.ApiException;
import com.platform.common.web.ErrorCode;
import com.platform.payment.PaymentData.Shift;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** The cash register: one open at a time per branch. Closing compares the count with what the till recorded. */
@Service
class Shifts {
    private final JdbcClient jdbc;
    private final TenantTransactions transactions;
    private final AuditLog audit;

    Shifts(JdbcClient jdbc, TenantTransactions transactions, AuditLog audit) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.audit = audit;
    }

    Shift open(Actor actor, PaymentData.ShiftOpen in) {
        actor.requireBranch(in.branchId());
        return transactions.in(actor.tenant(), () -> {
            if (jdbc.sql("SELECT count(*) FROM branch WHERE tenant_id = current_tenant() AND id = ?").param(in.branchId()).query(Long.class).single() == 0) {
                throw ApiException.notFound();
            }
            UUID id;
            try {
                id = jdbc.sql("""
                        INSERT INTO register_shift (tenant_id, branch_id, opened_by, opening_paise)
                        VALUES (current_tenant(), ?, (SELECT id FROM membership WHERE tenant_id = current_tenant() AND user_id = ?), ?) RETURNING id""")
                        .param(in.branchId()).param(actor.userId()).param(in.openingCash()).query(UUID.class).single();
            } catch (DuplicateKeyException e) {
                throw new ApiException(ErrorCode.CONFLICT, "The register at this branch is already open. Close it first.");
            }
            audit.write(jdbc, new AuditLog.Entry(actor.tenantId(), actor.userId(), AuditLog.By.MEMBER, "Opened the register", "register_shift", id, null, Map.of("float", in.openingCash()), null));
            return find(id);
        });
    }

    Shift close(Actor actor, UUID id, PaymentData.ShiftClose in) {
        return transactions.in(actor.tenant(), () -> {
            Shift s = jdbc.sql(SHIFT + " WHERE s.tenant_id = current_tenant() AND s.id = ? FOR UPDATE OF s").param(id).query(Shifts::shift).optional().orElseThrow(ApiException::notFound);
            actor.requireBranch(s.branchId());
            if (s.closedAt() != null) {
                throw new ApiException(ErrorCode.ILLEGAL_TRANSITION, "This register is already closed.");
            }
            String note = in.note() == null ? null : in.note().strip();
            if (in.countedCash() != s.expectedCash() && (note == null || note.length() < 3)) {
                throw ApiException.field("note", "The count is " + Payments.money(in.countedCash() - s.expectedCash()) + " different from what was expected. Say why.");
            }
            jdbc.sql("""
                    UPDATE register_shift SET counted_paise = ?, difference_note = ?, closed_at = now(),
                           closed_by = (SELECT id FROM membership WHERE tenant_id = current_tenant() AND user_id = ?) WHERE tenant_id = current_tenant() AND id = ?""")
                    .param(in.countedCash()).param(note).param(actor.userId()).param(id).update();
            Shift closed = find(id);
            audit.write(jdbc, new AuditLog.Entry(actor.tenantId(), actor.userId(), AuditLog.By.MEMBER, "Closed the register", "register_shift", id, null,
                    Map.of("expected", closed.expectedCash(), "counted", in.countedCash()), note));
            return closed;
        });
    }

    List<Shift> page(Actor actor, UUID branchId, Instant before, UUID beforeId, int limit) {
        if (branchId != null) {
            actor.requireBranch(branchId);
        }
        return transactions.in(actor.tenant(), () -> jdbc.sql(SHIFT + """
                 WHERE s.tenant_id = current_tenant() AND (:all OR s.branch_id = ANY(:mine::uuid[])) AND (:branch::uuid IS NULL OR s.branch_id = :branch::uuid)
                   AND (s.opened_at, s.id) < (:at, :id) ORDER BY s.closed_at IS NULL DESC, s.opened_at DESC, s.id DESC LIMIT :limit""")
                .param("all", actor.allBranches()).param("mine", actor.branchIds().stream().map(UUID::toString).toArray(String[]::new)).param("branch", branchId)
                .param("at", Timestamp.from(before)).param("id", beforeId).param("limit", limit + 1).query(Shifts::shift).list());
    }

    private Shift find(UUID id) {
        return jdbc.sql(SHIFT + " WHERE s.tenant_id = current_tenant() AND s.id = ?").param(id).query(Shifts::shift).single();
    }

    private static final String SHIFT = """
            SELECT s.id, s.branch_id, b.name, s.opening_paise,
                   coalesce((SELECT sum(p.amount_paise) FROM payment p WHERE p.tenant_id = s.tenant_id AND p.shift_id = s.id AND p.method = 'CASH' AND p.status = 'CAPTURED'), 0),
                   coalesce((SELECT sum(r.amount_paise) FROM refund r WHERE r.tenant_id = s.tenant_id AND r.shift_id = s.id AND r.status = 'SETTLED'), 0),
                   coalesce(s.expected_paise, expected_cash(s.tenant_id, s.id)), s.counted_paise, s.difference_note,
                   (SELECT u.full_name FROM membership m JOIN user_account u ON u.id = m.user_id WHERE m.tenant_id = s.tenant_id AND m.id = s.opened_by),
                   (SELECT u.full_name FROM membership m JOIN user_account u ON u.id = m.user_id WHERE m.tenant_id = s.tenant_id AND m.id = s.closed_by),
                   s.opened_at, s.closed_at
              FROM register_shift s JOIN branch b ON b.tenant_id = s.tenant_id AND b.id = s.branch_id\s""";

    private static Shift shift(ResultSet r, int n) throws SQLException {
        long expected = r.getLong(7);
        Long counted = r.getObject(8) == null ? null : r.getLong(8);
        return new Shift(r.getObject(1, UUID.class), r.getObject(2, UUID.class), r.getString(3), r.getLong(4), r.getLong(5), r.getLong(6), expected, counted,
                counted == null ? null : counted - expected, r.getString(9), r.getString(10), r.getString(11), Payments.instant(r, 12), Payments.instant(r, 13));
    }
}
