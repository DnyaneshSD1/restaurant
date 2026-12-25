package com.platform.payment;

import com.platform.billing.BillPayments;
import com.platform.common.audit.AuditLog;
import com.platform.common.database.TenantTransactions;
import com.platform.common.events.Outbox;
import com.platform.common.payments.Razorpay;
import com.platform.common.security.Actor;
import com.platform.common.web.ApiException;
import com.platform.common.web.ErrorCode;
import com.platform.employee.Memberships;
import com.platform.payment.PaymentData.Payment;
import com.platform.payment.PaymentData.Refund;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Payments against bills. Counter payments (cash into the register, a card machine, the restaurant's own UPI code) are
 * taken at once. A payment link goes through the restaurant's Razorpay account and counts only when Razorpay's signed
 * event says it was paid. Every write is keyed, so a repeated request or event changes nothing.
 */
@Service
class Payments {
    private static final Logger log = LoggerFactory.getLogger(Payments.class);

    private final JdbcClient jdbc;
    private final TenantTransactions transactions;
    private final BillPayments bills;
    private final Gateways gateways;
    private final Razorpay razorpay;
    private final Outbox outbox;
    private final AuditLog audit;
    private final Memberships memberships;

    Payments(JdbcClient jdbc, TenantTransactions transactions, BillPayments bills, Gateways gateways, Razorpay razorpay, Outbox outbox, AuditLog audit, Memberships memberships) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.bills = bills;
        this.gateways = gateways;
        this.razorpay = razorpay;
        this.outbox = outbox;
        this.audit = audit;
        this.memberships = memberships;
    }

    // ---------------------------------------------------------------- taking

    Payment take(Actor actor, UUID billId, PaymentData.Input in, String key) {
        Optional<Payment> again = transactions.in(actor.tenant(), () -> byKey(key));
        if (again.isPresent()) {
            Payment p = again.get();
            if (!p.billId().equals(billId) || p.amount() != in.amount() || !p.method().equals(in.method())) {
                throw new ApiException(ErrorCode.DUPLICATE_REQUEST, "This request key was already used for a different payment.");
            }
            return p;
        }
        boolean link = "PAYMENT_LINK".equals(in.method());
        Gateways.Connected connected = link ? gateways.auth(actor.tenant()) : null;
        Payment made = transactions.in(actor.tenant(), () -> {
            BillPayments.Owed owed = bills.lock(billId).orElseThrow(ApiException::notFound);
            actor.requireBranch(owed.branchId());
            if (!"OPEN".equals(owed.status())) {
                throw new ApiException(ErrorCode.ILLEGAL_TRANSITION, "SETTLED".equals(owed.status()) ? "This bill is already paid." : "This bill was cancelled.");
            }
            if (in.amount() > owed.due()) {
                throw ApiException.field("amount", owed.due() == 0 ? "Nothing is left to pay on this bill." : "Only " + money(owed.due()) + " is left to pay.");
            }
            UUID shift = null;
            if ("CASH".equals(in.method())) {
                shift = openShift(owed.branchId()).orElseThrow(() -> new ApiException(ErrorCode.CONFLICT, "Open the register at this branch before taking cash."));
            }
            UUID id = jdbc.sql("""
                    INSERT INTO payment (tenant_id, bill_id, gateway_account_id, shift_id, method, amount_paise, status, idempotency_key, taken_by, guest_phone)
                    VALUES (current_tenant(), ?, ?, ?, ?, ?, ?, ?, (SELECT id FROM membership WHERE tenant_id = current_tenant() AND user_id = ?), ?) RETURNING id""")
                    .param(billId).param(connected == null ? null : connected.accountId()).param(shift).param(in.method()).param(in.amount()).param(link ? "PENDING" : "CAPTURED")
                    .param(key).param(actor.userId()).param(link ? in.guestPhone() : null).query(UUID.class).single();
            audit.write(jdbc, new AuditLog.Entry(actor.tenantId(), actor.userId(), AuditLog.By.MEMBER, link ? "Sent a payment link" : "Took a payment", "payment", id, null,
                    Map.of("method", in.method(), "amount", in.amount(), "bill", owed.label()), null));
            if (!link) {
                captured(actor.tenantId(), id, owed, false);
            } else {
                publish(actor.tenantId(), "PaymentStarted", id, owed, null);
            }
            return find(id);
        });
        if (!link) {
            return made;
        }
        // The row holds the bill's share before Razorpay is asked, so cash taken meanwhile cannot overpay it.
        try {
            Razorpay.Link l = razorpay.createPaymentLink(connected.token(), in.amount(), made.id().toString(), "Bill " + made.billLabel(), in.guestPhone(),
                    Instant.now().plus(Duration.ofDays(1)).getEpochSecond(), Map.of("payment_id", made.id().toString(), "bill_id", billId.toString()));
            return transactions.in(actor.tenant(), () -> {
                jdbc.sql("UPDATE payment SET provider_link_ref = ?, link_url = ? WHERE tenant_id = current_tenant() AND id = ?").param(l.id()).param(l.shortUrl()).param(made.id()).update();
                return find(made.id());
            });
        } catch (Razorpay.Failure f) {
            transactions.in(actor.tenant(), () -> {
                jdbc.sql("UPDATE payment SET status = 'FAILED', failure_reason = ? WHERE tenant_id = current_tenant() AND id = ? AND status = 'PENDING'")
                        .param("Razorpay could not make the link: " + f.getMessage()).param(made.id()).update();
                return null;
            });
            throw f.toApi();
        }
    }

    /** Cancels a waiting link. If the guest has just paid, Razorpay refuses and the payment arrives as usual. */
    Payment cancel(Actor actor, UUID paymentId) {
        record Waiting(String linkRef, String status, UUID branchId) {}
        Waiting w = transactions.in(actor.tenant(), () -> jdbc.sql("""
                SELECT p.provider_link_ref AS link_ref, p.status, b.branch_id FROM payment p JOIN bill b ON b.tenant_id = p.tenant_id AND b.id = p.bill_id
                 WHERE p.tenant_id = current_tenant() AND p.id = ?""").param(paymentId).query(Waiting.class).optional().orElseThrow(ApiException::notFound));
        actor.requireBranch(w.branchId());
        if (!"PENDING".equals(w.status())) {
            throw new ApiException(ErrorCode.ILLEGAL_TRANSITION, "Only a payment link that is still waiting can be cancelled.");
        }
        if (w.linkRef() != null) {
            try {
                razorpay.cancelPaymentLink(gateways.auth(actor.tenant()).token(), w.linkRef());
            } catch (Razorpay.Failure f) {
                if (f.refused()) {
                    throw new ApiException(ErrorCode.CONFLICT, "Razorpay would not cancel the link; the guest may have just paid. Check again in a moment.");
                }
                throw f.toApi();
            }
        }
        return transactions.in(actor.tenant(), () -> {
            failed(actor.tenantId(), paymentId, "Cancelled by " + name(actor.userId()));
            return find(paymentId);
        });
    }

    // ---------------------------------------------------------------- refunds

    Refund refund(Actor actor, UUID paymentId, PaymentData.RefundInput in, String key) {
        Optional<Refund> again = transactions.in(actor.tenant(), () -> refundByKey(key));
        if (again.isPresent()) {
            if (!again.get().paymentId().equals(paymentId) || again.get().amount() != in.amount()) {
                throw new ApiException(ErrorCode.DUPLICATE_REQUEST, "This request key was already used for a different refund.");
            }
            return again.get();
        }
        record Paid(String method, String status, long amount, long refunded, String providerRef, UUID billId, UUID branchId) {}
        Paid p = transactions.in(actor.tenant(), () -> jdbc.sql("""
                SELECT p.method, p.status, p.amount_paise AS amount, p.refunded_paise AS refunded, p.provider_payment_ref AS provider_ref, p.bill_id, b.branch_id FROM payment p
                  JOIN bill b ON b.tenant_id = p.tenant_id AND b.id = p.bill_id WHERE p.tenant_id = current_tenant() AND p.id = ?""")
                .param(paymentId).query(Paid.class).optional().orElseThrow(ApiException::notFound));
        actor.requireBranch(p.branchId());
        boolean online = p.providerRef() != null;
        Gateways.Connected connected = online ? gateways.auth(actor.tenant()) : null;
        Refund asked = transactions.in(actor.tenant(), () -> {
            jdbc.sql("SELECT id FROM payment WHERE tenant_id = current_tenant() AND id = ? FOR UPDATE").param(paymentId).query(UUID.class).single();
            record Now(String status, long amount, long refunded) {}
            Now now = jdbc.sql("SELECT status, amount_paise AS amount, refunded_paise AS refunded FROM payment WHERE tenant_id = current_tenant() AND id = ?").param(paymentId).query(Now.class).single();
            if (!"CAPTURED".equals(now.status())) {
                throw new ApiException(ErrorCode.ILLEGAL_TRANSITION, "Only a payment that was taken can be refunded.");
            }
            long left = now.amount() - now.refunded();
            if (in.amount() > left) {
                throw ApiException.field("amount", left == 0 ? "This payment is already refunded in full." : "At most " + money(left) + " can be refunded on this payment.");
            }
            UUID shift = null;
            if ("CASH".equals(p.method())) {
                shift = openShift(p.branchId()).orElseThrow(() -> new ApiException(ErrorCode.CONFLICT, "Open the register at this branch to give cash back."));
            }
            UUID id = jdbc.sql("""
                    INSERT INTO refund (tenant_id, payment_id, amount_paise, reason, status, idempotency_key, requested_by, shift_id)
                    VALUES (current_tenant(), ?, ?, ?, 'REQUESTED', ?, (SELECT id FROM membership WHERE tenant_id = current_tenant() AND user_id = ?), ?) RETURNING id""")
                    .param(paymentId).param(in.amount()).param(in.reason().strip()).param(key).param(actor.userId()).param(shift).query(UUID.class).single();
            audit.write(jdbc, new AuditLog.Entry(actor.tenantId(), actor.userId(), AuditLog.By.MEMBER, "Refunded a payment", "refund", id, null,
                    Map.of("amount", in.amount(), "method", p.method()), in.reason().strip()));
            if (!online) {
                // Cash comes out of the register; a card machine or UPI refund is done there, and recorded here.
                settleRefund(actor.tenantId(), id);
            }
            return findRefund(id);
        });
        if (!online) {
            return asked;
        }
        try {
            Razorpay.RefundMade r = razorpay.refund(connected.token(), p.providerRef(), in.amount(), asked.id().toString().substring(0, 36),
                    Map.of("refund_id", asked.id().toString()));
            return transactions.in(actor.tenant(), () -> {
                jdbc.sql("UPDATE refund SET provider_refund_ref = ? WHERE tenant_id = current_tenant() AND id = ?").param(r.id()).param(asked.id()).update();
                if ("processed".equals(r.status())) {
                    settleRefund(actor.tenantId(), asked.id());
                }
                return findRefund(asked.id());
            });
        } catch (Razorpay.Failure f) {
            if (f.refused()) {
                transactions.in(actor.tenant(), () -> {
                    refundFailed(actor.tenantId(), asked.id(), f.getMessage());
                    return null;
                });
                throw ApiException.field("amount", "Razorpay refused the refund: " + f.getMessage());
            }
            // Razorpay may or may not have made it; its event, matched by our ID in the notes, will settle this.
            transactions.in(actor.tenant(), () -> jdbc.sql("UPDATE refund SET failure_reason = 'Waiting for Razorpay to confirm' WHERE tenant_id = current_tenant() AND id = ?")
                    .param(asked.id()).update());
            return transactions.in(actor.tenant(), () -> findRefund(asked.id()));
        }
    }

    // ---------------------------------------------------------------- what Razorpay tells us (inside a tenant transaction)

    /** A link was paid. Matched by our payment ID, which the link carries. */
    void linkPaid(UUID tenantId, UUID paymentId, String providerPaymentRef, long amount) {
        record Row(String status, long amount) {}
        Optional<Row> row = jdbc.sql("SELECT status, amount_paise AS amount FROM payment WHERE tenant_id = current_tenant() AND id = ? FOR UPDATE").param(paymentId).query(Row.class).optional();
        if (row.isEmpty()) {
            throw new IllegalStateException("No payment " + paymentId + " for a paid link");
        }
        if ("CAPTURED".equals(row.get().status())) {
            return;
        }
        if ("FAILED".equals(row.get().status())) {
            throw new IllegalStateException("Payment " + paymentId + " was paid after it was cancelled; refund it in Razorpay");
        }
        if (row.get().amount() != amount) {
            throw new IllegalStateException("Payment " + paymentId + " was paid " + amount + " paise, not " + row.get().amount());
        }
        jdbc.sql("UPDATE payment SET status = 'CAPTURED', provider_payment_ref = ?, failure_reason = NULL WHERE tenant_id = current_tenant() AND id = ?")
                .param(providerPaymentRef).param(paymentId).update();
        UUID bill = jdbc.sql("SELECT bill_id FROM payment WHERE tenant_id = current_tenant() AND id = ?").param(paymentId).query(UUID.class).single();
        BillPayments.Owed owed = bills.lock(bill).orElseThrow();
        audit.write(jdbc, new AuditLog.Entry(tenantId, null, AuditLog.By.SYSTEM, "Payment link paid", "payment", paymentId, Map.of("status", "PENDING"), Map.of("status", "CAPTURED"), null));
        captured(tenantId, paymentId, owed, true);
    }

    void linkEnded(UUID tenantId, UUID paymentId, String why) {
        failed(tenantId, paymentId, why);
    }

    /** A refund finished at Razorpay; found by its ID, or by ours in the notes when its answer never reached us. */
    boolean refundProcessed(UUID tenantId, String providerRefundRef, UUID ourId, boolean ok, String reason) {
        Optional<UUID> id = jdbc.sql("SELECT id FROM refund WHERE tenant_id = current_tenant() AND (provider_refund_ref = ? OR id = ?) FOR UPDATE")
                .param(providerRefundRef).param(ourId).query(UUID.class).optional();
        if (id.isEmpty()) {
            return false;
        }
        jdbc.sql("UPDATE refund SET provider_refund_ref = coalesce(provider_refund_ref, ?) WHERE tenant_id = current_tenant() AND id = ?").param(providerRefundRef).param(id.get()).update();
        String status = jdbc.sql("SELECT status FROM refund WHERE tenant_id = current_tenant() AND id = ?").param(id.get()).query(String.class).single();
        if ("REQUESTED".equals(status)) {
            if (ok) {
                settleRefund(tenantId, id.get());
            } else {
                refundFailed(tenantId, id.get(), reason == null ? "Razorpay could not refund it" : reason);
            }
        }
        return true;
    }

    // ---------------------------------------------------------------- shared steps

    private void captured(UUID tenantId, UUID paymentId, BillPayments.Owed owed, boolean online) {
        boolean settled = bills.settleIfPaid(tenantId, owed.billId());
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("settled", settled);
        if (online) {
            long amount = jdbc.sql("SELECT amount_paise FROM payment WHERE tenant_id = current_tenant() AND id = ?").param(paymentId).query(Long.class).single();
            extra.put("notice", Map.of("template", "payment.received", "users", memberships.usersWith(jdbc, owed.branchId(), "bill.create"),
                    "data", Map.of("amount", money(amount), "place", owed.label())));
        }
        publish(tenantId, "PaymentCaptured", paymentId, owed, extra);
    }

    private void failed(UUID tenantId, UUID paymentId, String why) {
        UUID bill = jdbc.sql("UPDATE payment SET status = 'FAILED', failure_reason = ? WHERE tenant_id = current_tenant() AND id = ? AND status = 'PENDING' RETURNING bill_id")
                .param(why).param(paymentId).query(UUID.class).optional().orElse(null);
        if (bill != null) {
            BillPayments.Owed owed = bills.lock(bill).orElseThrow();
            publish(tenantId, "PaymentFailed", paymentId, owed, null);
        }
    }

    private void settleRefund(UUID tenantId, UUID refundId) {
        record R(UUID paymentId, long amount, String reason, UUID billId) {}
        R r = jdbc.sql("SELECT r.payment_id, r.amount_paise AS amount, r.reason, p.bill_id FROM refund r JOIN payment p ON p.tenant_id = r.tenant_id AND p.id = r.payment_id WHERE r.tenant_id = current_tenant() AND r.id = ?")
                .param(refundId).query(R.class).single();
        Optional<BillPayments.Note> note = bills.creditNote(tenantId, r.billId(), r.amount(), r.reason());
        jdbc.sql("UPDATE refund SET status = 'SETTLED', failure_reason = NULL, credit_note_id = ? WHERE tenant_id = current_tenant() AND id = ? AND status = 'REQUESTED'")
                .param(note.map(BillPayments.Note::id).orElse(null)).param(refundId).update();
        bills.refunded(r.billId());
        BillPayments.Owed owed = bills.lock(r.billId()).orElseThrow();
        publish(tenantId, "RefundSettled", r.paymentId(), owed, Map.of("refundId", refundId));
    }

    private void refundFailed(UUID tenantId, UUID refundId, String reason) {
        record R(UUID paymentId, long amount, UUID billId) {}
        R r = jdbc.sql("SELECT r.payment_id, r.amount_paise AS amount, p.bill_id FROM refund r JOIN payment p ON p.tenant_id = r.tenant_id AND p.id = r.payment_id WHERE r.tenant_id = current_tenant() AND r.id = ?")
                .param(refundId).query(R.class).single();
        jdbc.sql("UPDATE refund SET status = 'FAILED', failure_reason = ? WHERE tenant_id = current_tenant() AND id = ? AND status = 'REQUESTED'").param(reason).param(refundId).update();
        BillPayments.Owed owed = bills.lock(r.billId()).orElseThrow();
        publish(tenantId, "RefundFailed", r.paymentId(), owed, Map.of("refundId", refundId, "notice", Map.of("template", "refund.failed",
                "users", memberships.usersWith(jdbc, owed.branchId(), "payment.refund"), "data", Map.of("amount", money(r.amount()), "place", owed.label(), "reason", reason))));
    }

    /** A customer's online payment is waiting at Razorpay. */
    void started(UUID tenantId, UUID paymentId, BillPayments.Owed owed) {
        publish(tenantId, "PaymentStarted", paymentId, owed, null);
    }

    private void publish(UUID tenantId, String type, UUID paymentId, BillPayments.Owed owed, Map<String, Object> extra) {
        Map<String, Object> payload = new LinkedHashMap<>(Map.of("paymentId", paymentId, "billId", owed.billId(), "branchId", owed.branchId()));
        if (extra != null) {
            payload.putAll(extra);
        }
        outbox.publish(jdbc, "billing.events", type, tenantId, owed.billId(), payload);
    }

    Optional<UUID> openShift(UUID branchId) {
        return jdbc.sql("SELECT id FROM register_shift WHERE tenant_id = current_tenant() AND branch_id = ? AND closed_at IS NULL").param(branchId).query(UUID.class).optional();
    }

    private String name(UUID userId) {
        return jdbc.sql("SELECT coalesce(full_name, 'staff') FROM user_account WHERE id = ?").param(userId).query(String.class).optional().orElse("staff");
    }

    // ---------------------------------------------------------------- reading

    List<Payment> page(Actor actor, UUID branchId, UUID billId, String status, Instant before, UUID beforeId, int limit) {
        if (branchId != null) {
            actor.requireBranch(branchId);
        }
        return transactions.in(actor.tenant(), () -> jdbc.sql(PAYMENT + """
                 WHERE p.tenant_id = current_tenant() AND (:all OR b.branch_id = ANY(:mine::uuid[])) AND (:branch::uuid IS NULL OR b.branch_id = :branch::uuid)
                   AND (:bill::uuid IS NULL OR p.bill_id = :bill::uuid) AND (:status::text IS NULL OR p.status = :status::text)
                   AND (p.created_at, p.id) < (:at, :id) ORDER BY p.created_at DESC, p.id DESC LIMIT :limit""")
                .param("all", actor.allBranches()).param("mine", actor.branchIds().stream().map(UUID::toString).toArray(String[]::new)).param("branch", branchId)
                .param("bill", billId).param("status", status).param("at", Timestamp.from(before)).param("id", beforeId).param("limit", limit + 1)
                .query(this::payment).list());
    }

    Payment find(UUID id) {
        return jdbc.sql(PAYMENT + " WHERE p.tenant_id = current_tenant() AND p.id = ?").param(id).query(this::payment).single();
    }

    private Optional<Payment> byKey(String key) {
        return jdbc.sql(PAYMENT + " WHERE p.tenant_id = current_tenant() AND p.idempotency_key = ?").param(key).query(this::payment).optional();
    }

    private Optional<Refund> refundByKey(String key) {
        return jdbc.sql(REFUND + " WHERE r.tenant_id = current_tenant() AND r.idempotency_key = ?").param(key).query(Payments::refund).optional();
    }

    private Refund findRefund(UUID id) {
        return jdbc.sql(REFUND + " WHERE r.tenant_id = current_tenant() AND r.id = ?").param(id).query(Payments::refund).single();
    }

    private static final String PAYMENT = """
            SELECT p.id, p.bill_id, b.branch_id, b.label, p.method, p.amount_paise, p.refunded_paise, p.status, p.provider_payment_ref IS NOT NULL OR p.method IN ('PAYMENT_LINK','ONLINE'),
                   CASE WHEN p.status = 'PENDING' THEN p.link_url END, p.failure_reason, u.full_name, p.created_at, p.captured_at
              FROM payment p JOIN bill b ON b.tenant_id = p.tenant_id AND b.id = p.bill_id
              LEFT JOIN membership m ON m.tenant_id = p.tenant_id AND m.id = p.taken_by LEFT JOIN user_account u ON u.id = m.user_id\s""";

    private static final String REFUND = """
            SELECT r.id, r.payment_id, r.amount_paise, r.status, r.reason, r.created_at, r.settled_at, c.number, r.failure_reason
              FROM refund r LEFT JOIN credit_note c ON c.tenant_id = r.tenant_id AND c.id = r.credit_note_id\s""";

    private Payment payment(ResultSet r, int n) throws SQLException {
        UUID id = r.getObject(1, UUID.class);
        List<Refund> refunds = jdbc.sql(REFUND + " WHERE r.tenant_id = current_tenant() AND r.payment_id = ? ORDER BY r.created_at").param(id).query(Payments::refund).list();
        return new Payment(id, r.getObject(2, UUID.class), r.getObject(3, UUID.class), r.getString(4), r.getString(5), r.getLong(6), r.getLong(7), r.getString(8), r.getBoolean(9),
                r.getString(10), r.getString(11), r.getString(12), instant(r, 13), instant(r, 14), refunds);
    }

    private static Refund refund(ResultSet r, int n) throws SQLException {
        return new Refund(r.getObject(1, UUID.class), r.getObject(2, UUID.class), r.getLong(3), r.getString(4), r.getString(5), instant(r, 6), instant(r, 7), r.getString(8), r.getString(9));
    }

    static Instant instant(ResultSet r, int column) throws SQLException {
        OffsetDateTime t = r.getObject(column, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }

    static String money(long paise) {
        return com.platform.common.web.Rupees.format(paise);
    }
}
