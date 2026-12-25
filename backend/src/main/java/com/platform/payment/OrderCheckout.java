package com.platform.payment;

import com.platform.billing.BillPayments;
import com.platform.common.audit.AuditLog;
import com.platform.common.database.TenantContext;
import com.platform.common.database.TenantTransactions;
import com.platform.common.payments.Razorpay;
import com.platform.common.security.Actor;
import com.platform.common.web.ApiException;
import com.platform.common.web.ErrorCode;
import com.platform.subscription.Entitlements;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * A customer pays their own takeaway or delivery order online, into the restaurant's Razorpay account, on Razorpay's
 * hosted page. Razorpay sends them back to the order; the payment counts only when Razorpay's signed webhook says so.
 */
@Service
class OrderCheckout {
    /** Razorpay needs a link to last at least 15 minutes. */
    static final Duration LASTS = Duration.ofMinutes(30);

    record OrderPayment(UUID paymentId, String url, long amount, Instant expiresAt) {}

    private record Order(UUID id, String number, String fulfilment, String status) {}

    private final JdbcClient jdbc;
    private final TenantTransactions transactions;
    private final BillPayments bills;
    private final Payments payments;
    private final Gateways gateways;
    private final Razorpay razorpay;
    private final Entitlements entitlements;
    private final AuditLog audit;
    private final String origin;

    OrderCheckout(JdbcClient jdbc, TenantTransactions transactions, BillPayments bills, Payments payments, Gateways gateways, Razorpay razorpay, Entitlements entitlements,
                  AuditLog audit, @Value("${platform.public-origin}") String origin) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.bills = bills;
        this.payments = payments;
        this.gateways = gateways;
        this.razorpay = razorpay;
        this.entitlements = entitlements;
        this.audit = audit;
        this.origin = origin;
    }

    OrderPayment pay(Actor actor, UUID orderId, String clientKey) {
        if (actor.kind() != Actor.Kind.CUSTOMER) {
            throw new org.springframework.security.access.AccessDeniedException("Customers pay their own orders here");
        }
        if (clientKey == null || clientKey.length() < 16 || clientKey.length() > 64) {
            throw new ApiException(ErrorCode.BAD_REQUEST, "The Idempotency-Key must have 16 to 64 characters.");
        }
        UUID tenant = transactions.in(actor.self(), () -> jdbc.sql("SELECT tenant_id FROM resolve_my_order(?)").param(orderId).query(UUID.class).optional())
                .orElseThrow(ApiException::notFound);
        TenantContext shop = new TenantContext(tenant, actor.userId());
        entitlements.require(shop, "payments.online", true);
        String key = "customer:" + actor.userId() + ":" + clientKey;
        Optional<OrderPayment> again = transactions.in(shop, () -> waiting("p.idempotency_key = ?", key));
        if (again.isPresent()) {
            return again.get();
        }
        Gateways.Connected connected;
        try {
            connected = gateways.auth(shop);
        } catch (ApiException e) {
            throw new ApiException(ErrorCode.CONFLICT, "This restaurant does not take online payment yet. Pay when you collect.");
        }
        record Started(UUID id, long amount, String number, boolean fresh, OrderPayment existing) {}
        Started s = transactions.in(shop, () -> {
            Order o = jdbc.sql("SELECT id, number, fulfilment, status FROM orders WHERE tenant_id = current_tenant() AND id = ? FOR UPDATE").param(orderId).query(Order.class).single();
            if (!Set.of("TAKEAWAY", "DELIVERY").contains(o.fulfilment())) {
                throw new ApiException(ErrorCode.CONFLICT, "Pay for a table order at the counter, or ask your server for a link.");
            }
            if (Set.of("CANCELLED", "REJECTED").contains(o.status())) {
                throw new ApiException(ErrorCode.ILLEGAL_TRANSITION, "This order was " + o.status().toLowerCase() + ", so there is nothing to pay.");
            }
            UUID billId = bills.forOrder(tenant, orderId);
            BillPayments.Owed owed = bills.lock(billId).orElseThrow();
            // A page still open from a moment ago: send the customer back to the same Razorpay page instead of a second one.
            Optional<OrderPayment> open = waiting("p.bill_id = ? AND p.method = 'ONLINE' AND p.status = 'PENDING' AND p.created_at > now() - interval '25 minutes'", billId);
            if (open.isPresent()) {
                return new Started(null, 0, null, false, open.get());
            }
            if (owed.due() == 0) {
                throw new ApiException(ErrorCode.CONFLICT, owed.pending() > 0 ? "A payment for this order is already waiting. Try again in a few minutes." : "This order is already paid.");
            }
            UUID id = jdbc.sql("""
                    INSERT INTO payment (tenant_id, bill_id, gateway_account_id, method, amount_paise, status, idempotency_key, paid_by_customer)
                    VALUES (current_tenant(), ?, ?, 'ONLINE', ?, 'PENDING', ?, true) RETURNING id""")
                    .param(billId).param(connected.accountId()).param(owed.due()).param(key).query(UUID.class).single();
            audit.write(jdbc, new AuditLog.Entry(tenant, actor.userId(), AuditLog.By.CUSTOMER, "Started paying online", "payment", id, null,
                    Map.of("order", o.number(), "amount", owed.due()), null));
            payments.started(tenant, id, owed);
            return new Started(id, owed.due(), o.number(), true, null);
        });
        if (!s.fresh()) {
            return s.existing();
        }
        Instant ends = Instant.now().plus(LASTS);
        try {
            Razorpay.Link l = razorpay.createPaymentLink(connected.token(), s.amount(), s.id().toString(), "Order " + s.number(), null, ends.getEpochSecond(),
                    Map.of("payment_id", s.id().toString(), "order_id", orderId.toString()), origin + "/orders/" + orderId + "?paid=1");
            transactions.in(shop, () -> jdbc.sql("UPDATE payment SET provider_link_ref = ?, link_url = ? WHERE tenant_id = current_tenant() AND id = ?")
                    .param(l.id()).param(l.shortUrl()).param(s.id()).update());
            return new OrderPayment(s.id(), l.shortUrl(), s.amount(), ends);
        } catch (Razorpay.Failure f) {
            transactions.in(shop, () -> {
                payments.linkEnded(tenant, s.id(), "Razorpay could not start the payment: " + f.getMessage());
                return null;
            });
            throw f.toApi();
        }
    }

    private Optional<OrderPayment> waiting(String where, Object value) {
        return jdbc.sql("SELECT p.id, p.link_url, p.amount_paise, p.created_at FROM payment p WHERE p.tenant_id = current_tenant() AND p.status = 'PENDING' AND p.link_url IS NOT NULL AND " + where
                        + " ORDER BY p.created_at DESC LIMIT 1").param(value)
                .query((r, n) -> new OrderPayment(r.getObject(1, UUID.class), r.getString(2), r.getLong(3), r.getObject(4, java.time.OffsetDateTime.class).toInstant().plus(LASTS))).optional();
    }
}
