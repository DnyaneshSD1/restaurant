package com.platform.billing;

import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * What the payment module may do to bills. Every method runs inside the caller's tenant transaction, so a payment and
 * the bill it settles commit together.
 */
@Service
public class BillPayments {
    public record Owed(UUID billId, UUID branchId, String label, long total, long paid, long pending, String status) {
        /** What is left to take. */
        public long due() {
            return "OPEN".equals(status) ? Math.max(0, total - paid - pending) : 0;
        }
    }

    public record Note(UUID id, String number) {}

    private final Bills bills;
    private final JdbcClient jdbc;

    BillPayments(Bills bills, JdbcClient jdbc) {
        this.bills = bills;
        this.jdbc = jdbc;
    }

    /** Locks the bill, so two payments on it wait for each other. */
    public Optional<Owed> lock(UUID billId) {
        record Head(UUID id, UUID branchId, String label, long total, String status) {}
        return jdbc.sql("SELECT id, branch_id, label, total_paise AS total, status FROM bill WHERE tenant_id = current_tenant() AND id = ? FOR UPDATE").param(billId)
                .query(Head.class).optional().map(h -> new Owed(h.id(), h.branchId(), h.label(), h.total(), bills.paid(billId), bills.pending(billId), h.status()));
    }

    /** True when this settled the bill: its payments now cover it and no link is waiting. */
    public boolean settleIfPaid(UUID tenantId, UUID billId) {
        return bills.settleIfPaid(tenantId, billId);
    }

    /** A credit note for a refund, when the bill already has an invoice. */
    public Optional<Note> creditNote(UUID tenantId, UUID billId, long amount, String reason) {
        return bills.creditNote(tenantId, billId, amount, reason).map(n -> new Note(n.id(), n.number()));
    }

    /** The bill for a customer's own order, opened by the system if staff have not billed it yet. */
    public UUID forOrder(UUID tenantId, UUID orderId) {
        return bills.forOrder(tenantId, orderId);
    }

    public void refunded(UUID billId) {
        bills.refunded(billId);
    }
}
