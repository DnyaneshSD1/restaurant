package com.platform.order;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.platform.common.database.TenantContext;
import com.platform.common.database.TenantTransactions;
import com.platform.common.security.Actor;
import com.platform.common.web.ApiException;
import com.platform.common.web.ErrorCode;
import com.platform.order.OrderData.Order;
import com.platform.subscription.Entitlements;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

/** A customer's own orders, wherever they ordered: history, live progress and reviews. */
@Service
class CustomerOrders {
    record Summary(UUID id, String number, String status, String fulfilment, long total, Instant createdAt, String restaurantName, String slug, String branchName,
                   boolean reviewed, int items) {}

    record Step(String status, Instant at) {}

    record TrackedLine(String name, int quantity, long total) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Review(UUID id, int rating, String body, String authorName, Instant createdAt) {}

    record ReviewInput(@NotNull @Min(value = 1, message = "Choose 1 to 5 stars") @Max(value = 5, message = "Choose 1 to 5 stars") Integer rating,
                       @Size(max = 1000, message = "Keep it under 1,000 characters") String body) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Tracking(UUID id, String number, String status, String statusReason, String fulfilment, String restaurantName, String slug, String branchName, String tableLabel,
                    Instant createdAt, List<Step> steps, List<TrackedLine> lines, long total, long paid, long due, boolean canPayOnline, boolean canCancel, int version,
                    Instant promisedAt, String partnerName, String receiptUrl, boolean canReview, Review review) {}

    private static final List<String> ENDED = List.of("CANCELLED", "REJECTED", "REFUNDED");

    private final JdbcClient jdbc;
    private final TenantTransactions transactions;
    private final OrderReader reader;
    private final Entitlements entitlements;

    CustomerOrders(JdbcClient jdbc, TenantTransactions transactions, OrderReader reader, Entitlements entitlements) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.reader = reader;
        this.entitlements = entitlements;
    }

    List<Summary> mine(Actor actor, Instant before, UUID beforeId, int limit) {
        customer(actor);
        return transactions.in(actor.self(), () -> jdbc.sql("SELECT * FROM my_orders(?, ?, ?, ?)").param(actor.userId()).param(Timestamp.from(before)).param(beforeId).param(limit + 1)
                .query((r, n) -> new Summary(r.getObject("id", UUID.class), r.getString("number"), r.getString("status"), r.getString("fulfilment"), r.getLong("total_paise"),
                        r.getObject("created_at", OffsetDateTime.class).toInstant(), r.getString("restaurant"), r.getString("slug"), r.getString("branch"), r.getBoolean("reviewed"),
                        r.getInt("item_count"))).list());
    }

    Tracking track(Actor actor, UUID id) {
        TenantContext shop = shopOf(actor, id);
        return transactions.in(shop, () -> {
            Order o = reader.one(actor, id);
            record Head(String restaurant, String slug, String branch) {}
            Head h = jdbc.sql("SELECT t.name AS restaurant, t.slug, b.name AS branch FROM orders o JOIN tenant t ON t.id = o.tenant_id JOIN branch b ON b.tenant_id = o.tenant_id AND b.id = o.branch_id WHERE o.tenant_id = current_tenant() AND o.id = ?")
                    .param(id).query(Head.class).single();
            List<Step> steps = jdbc.sql("SELECT to_status, at FROM order_event WHERE tenant_id = current_tenant() AND order_id = ? ORDER BY seq").param(id)
                    .query((r, n) -> new Step(r.getString(1), r.getObject(2, OffsetDateTime.class).toInstant())).list();
            Money m = money(id, o.total());
            boolean online = List.of("TAKEAWAY", "DELIVERY").contains(o.fulfilment()) && m.due() > 0 && !ENDED.contains(o.status()) && m.ownBill()
                    && entitlements.includes(jdbc, shop.tenantId(), "payments.online")
                    && jdbc.sql("SELECT count(*) FROM gateway_account WHERE tenant_id = current_tenant() AND status = 'ACTIVE'").query(Long.class).single() > 0;
            Optional<Review> review = jdbc.sql("""
                    SELECT r.id, r.rating, r.body, split_part(coalesce(c.display_name, ''), ' ', 1), r.created_at FROM review r JOIN customer c ON c.tenant_id = r.tenant_id AND c.id = r.customer_id
                     WHERE r.tenant_id = current_tenant() AND r.order_id = ?""").param(id)
                    .query((r, n) -> new Review(r.getObject(1, UUID.class), r.getInt(2), r.getString(3), blank(r.getString(4)), r.getObject(5, OffsetDateTime.class).toInstant())).optional();
            var d = o.deliveryDetails();
            return new Tracking(o.id(), o.number(), o.status(), o.statusReason(), o.fulfilment(), h.restaurant(), h.slug(), h.branch(), o.tableLabel(), o.createdAt(), steps,
                    o.lines().stream().map(l -> new TrackedLine(l.name(), l.quantity(), l.lineTotal())).toList(), o.total(), m.paid(), m.due(), online,
                    o.allowedNext().contains("CANCELLED"), o.version(), d == null ? null : d.promisedAt(), d == null ? null : d.partnerName(),
                    m.settledBill() == null ? null : "/api/v1/bills/" + m.settledBill() + "/receipt.pdf",
                    review.isEmpty() && List.of("COMPLETED", "DELIVERED").contains(o.status()), review.orElse(null));
        });
    }

    /** What is paid and what is left. An order on a bill with other orders is paid at the counter. */
    private record Money(long paid, long due, boolean ownBill, UUID settledBill) {}

    private Money money(UUID orderId, long total) {
        record B(UUID id, String status, long total, long paid, long pending, long orders) {}
        List<B> bills = jdbc.sql("""
                SELECT b.id, b.status, b.total_paise AS total,
                       coalesce((SELECT sum(p.amount_paise - p.refunded_paise) FROM payment p WHERE p.tenant_id = b.tenant_id AND p.bill_id = b.id AND p.status = 'CAPTURED'), 0) AS paid,
                       coalesce((SELECT sum(p.amount_paise) FROM payment p WHERE p.tenant_id = b.tenant_id AND p.bill_id = b.id AND p.status = 'PENDING'), 0) AS pending,
                       (SELECT count(DISTINCT i2.order_id) FROM bill_line l2 JOIN order_item i2 ON i2.tenant_id = l2.tenant_id AND i2.id = l2.order_item_id
                         WHERE l2.tenant_id = b.tenant_id AND l2.bill_id = b.id) AS orders
                  FROM bill b WHERE b.tenant_id = current_tenant() AND b.status <> 'CANCELLED'
                   AND EXISTS (SELECT 1 FROM bill_line l JOIN order_item i ON i.tenant_id = l.tenant_id AND i.id = l.order_item_id
                                WHERE l.tenant_id = b.tenant_id AND l.bill_id = b.id AND i.order_id = ?)
                 ORDER BY b.created_at DESC""").param(orderId).query(B.class).list();
        if (bills.isEmpty()) {
            return new Money(0, total, true, null);
        }
        B b = bills.getFirst();
        if ("SETTLED".equals(b.status())) {
            return new Money(b.total(), 0, b.orders() == 1, b.id());
        }
        return new Money(b.paid(), Math.max(0, b.total() - b.paid() - b.pending()), b.orders() == 1 && bills.size() == 1, null);
    }

    Review review(Actor actor, UUID id, ReviewInput in) {
        TenantContext shop = shopOf(actor, id);
        return transactions.in(shop, () -> {
            UUID customer = jdbc.sql("SELECT o.customer_id FROM orders o JOIN customer c ON c.tenant_id = o.tenant_id AND c.id = o.customer_id WHERE o.tenant_id = current_tenant() AND o.id = ? AND c.user_id = ?")
                    .param(id).param(actor.userId()).query(UUID.class).optional().orElseThrow(ApiException::notFound);
            String status = jdbc.sql("SELECT status FROM orders WHERE tenant_id = current_tenant() AND id = ?").param(id).query(String.class).single();
            if (!List.of("COMPLETED", "DELIVERED").contains(status)) {
                throw new ApiException(ErrorCode.ILLEGAL_TRANSITION, "You can review an order once it is finished.");
            }
            String body = in.body() == null || in.body().isBlank() ? null : in.body().strip();
            UUID rid;
            try {
                rid = jdbc.sql("INSERT INTO review (tenant_id, order_id, customer_id, rating, body) VALUES (current_tenant(), ?, ?, ?, ?) RETURNING id")
                        .param(id).param(customer).param(in.rating()).param(body).query(UUID.class).single();
            } catch (DuplicateKeyException e) {
                throw new ApiException(ErrorCode.CONFLICT, "You have already reviewed this order.");
            }
            return jdbc.sql("SELECT r.id, r.rating, r.body, split_part(coalesce(c.display_name, ''), ' ', 1), r.created_at FROM review r JOIN customer c ON c.tenant_id = r.tenant_id AND c.id = r.customer_id WHERE r.tenant_id = current_tenant() AND r.id = ?")
                    .param(rid).query((r, n) -> new Review(r.getObject(1, UUID.class), r.getInt(2), r.getString(3), blank(r.getString(4)), r.getObject(5, OffsetDateTime.class).toInstant())).single();
        });
    }

    private TenantContext shopOf(Actor actor, UUID orderId) {
        customer(actor);
        return transactions.in(actor.self(), () -> jdbc.sql("SELECT tenant_id FROM resolve_my_order(?)").param(orderId).query(UUID.class).optional())
                .map(t -> new TenantContext(t, actor.userId())).orElseThrow(ApiException::notFound);
    }

    private static void customer(Actor actor) {
        if (actor.kind() != Actor.Kind.CUSTOMER) {
            throw new AccessDeniedException("For customers");
        }
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s;
    }
}
