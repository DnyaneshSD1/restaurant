package com.platform.order;

import com.platform.common.security.Actor;
import com.platform.common.web.ApiException;
import com.platform.common.web.ErrorCode;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** What billing may know and change about orders. Runs inside the caller's tenant transaction. */
@Service
@Transactional(propagation = Propagation.MANDATORY)
public class BillableOrders {
    /** One dish as ordered. GST applies only when the restaurant charges it. */
    public record Item(UUID orderItemId, UUID orderId, String orderNumber, UUID tableSessionId, String tableLabel, String fulfilment, String name, int quantity, long unit,
                       int taxBps, boolean gst, String prep) {}

    public record Sales(UUID menuItemId, String name, long quantity, long revenue) {}

    public record Day(long orders, long pending, long completed, long cancelled, List<Sales> bestSellers) {}

    private final JdbcClient jdbc;
    private final Orders orders;

    BillableOrders(JdbcClient jdbc, Orders orders) {
        this.jdbc = jdbc;
        this.orders = orders;
    }

    /** All dishes of these orders. Refuses orders elsewhere, and orders that were cancelled. */
    public List<Item> items(Actor actor, UUID branchId, Collection<UUID> orderIds) {
        record Head(UUID id, UUID branchId, String number, String status, String source) {}
        String[] ids = orderIds.stream().map(UUID::toString).toArray(String[]::new);
        List<Head> heads = jdbc.sql("SELECT id, branch_id, number, status, source FROM orders WHERE tenant_id = current_tenant() AND id = ANY(?::uuid[])").param(ids).query(Head.class).list();
        if (heads.size() != orderIds.size() || heads.stream().anyMatch(h -> !h.branchId().equals(branchId) || !actor.worksAt(h.branchId()))) {
            throw ApiException.field("orderIds", "Choose open orders from this branch.");
        }
        heads.stream().filter(h -> Set.of("ZOMATO", "SWIGGY", "OTHER_PARTNER").contains(h.source())).findFirst().ifPresent(h -> {
            throw ApiException.field("orderIds", "Order " + h.number() + " was paid on the delivery app, so it needs no bill here.");
        });
        heads.stream().filter(h -> Set.of("CANCELLED", "REJECTED").contains(h.status())).findFirst().ifPresent(h -> {
            throw ApiException.field("orderIds", "Order " + h.number() + " was " + h.status().toLowerCase() + ".");
        });
        return byOrders(ids);
    }

    /** Every dish ordered during one visit to a table. */
    public List<Item> itemsOfVisit(UUID tableSessionId) {
        String[] ids = jdbc.sql("SELECT id::text FROM orders WHERE tenant_id = current_tenant() AND table_session_id = ? AND status NOT IN ('CANCELLED','REJECTED')")
                .param(tableSessionId).query(String.class).list().toArray(String[]::new);
        return byOrders(ids);
    }

    /** One order's dishes, for the bill a customer pays online. The caller has already checked the order is theirs. */
    public List<Item> itemsOf(UUID orderId) {
        return byOrders(new String[] {orderId.toString()});
    }

    private List<Item> byOrders(String[] ids) {
        return jdbc.sql("""
                SELECT i.id, o.id, o.number, o.table_session_id, d.label, o.fulfilment, i.name, i.quantity, i.unit_paise, i.tax_bps, o.tax_treatment = 'RESTAURANT_PAYS', i.prep
                  FROM order_item i JOIN orders o ON o.tenant_id = i.tenant_id AND o.id = i.order_id
                  LEFT JOIN table_session v ON v.tenant_id = o.tenant_id AND v.id = o.table_session_id LEFT JOIN dining_table d ON d.tenant_id = v.tenant_id AND d.id = v.table_id
                 WHERE i.tenant_id = current_tenant() AND o.id = ANY(?::uuid[]) ORDER BY o.created_at, i.position, i.id""").param(ids)
                .query((r, n) -> new Item(r.getObject(1, UUID.class), r.getObject(2, UUID.class), r.getString(3), r.getObject(4, UUID.class), r.getString(5), r.getString(6), r.getString(7),
                        r.getInt(8), r.getLong(9), r.getInt(10), r.getBoolean(11), r.getString(12))).list();
    }

    public List<Item> itemsOfOrder(UUID orderId) {
        return byOrders(new String[] {orderId.toString()});
    }

    /** The table's visit and branch for asking for the bill. */
    public record Where(UUID branchId, UUID tableSessionId, String place) {}

    public Where where(Actor actor, UUID orderId) {
        Where w = jdbc.sql("""
                SELECT o.branch_id, o.table_session_id, coalesce('Table ' || d.label, CASE WHEN o.external_ref IS NOT NULL THEN CASE o.source WHEN 'ZOMATO' THEN 'Zomato ' WHEN 'SWIGGY' THEN 'Swiggy ' ELSE coalesce(replace(o.collected_by, ' rider', ''), 'App') || ' ' END || o.external_ref
                       WHEN o.fulfilment = 'DELIVERY' THEN 'Delivery ' || o.number ELSE 'Takeaway ' || o.number END) AS place FROM orders o
                  LEFT JOIN table_session v ON v.tenant_id = o.tenant_id AND v.id = o.table_session_id LEFT JOIN dining_table d ON d.tenant_id = v.tenant_id AND d.id = v.table_id
                 WHERE o.tenant_id = current_tenant() AND o.id = ? AND o.status NOT IN ('CANCELLED','REJECTED')""").param(orderId).query(Where.class).optional().orElseThrow(ApiException::notFound);
        actor.requireBranch(w.branchId());
        return w;
    }

    /**
     * After a bill is paid: orders paid in full are marked so, and those waiting at the pass are completed.
     * Orders still cooking finish in the usual way.
     */
    public void paid(UUID tenantId, Collection<UUID> paidInFull) {
        paid(tenantId, paidInFull, "SETTLED_OFFLINE");
    }

    /** {@code how}: SETTLED_OFFLINE when marked paid outside the app, PAID when payments were recorded here. */
    public void paid(UUID tenantId, Collection<UUID> paidInFull, String how) {
        for (UUID id : paidInFull) {
            jdbc.sql("UPDATE orders SET payment_status = ?, updated_at = now() WHERE tenant_id = current_tenant() AND id = ?").param(how).param(id).update();
            record Now(UUID branchId, String status, String fulfilment) {}
            Now now = jdbc.sql("SELECT branch_id, status, fulfilment FROM orders WHERE tenant_id = current_tenant() AND id = ? FOR UPDATE").param(id).query(Now.class).single();
            // Served at the table or the counter, or already handed over at the door.
            boolean done = "DELIVERY".equals(now.fulfilment()) ? "DELIVERED".equals(now.status()) : "READY".equals(now.status());
            if (done) {
                orders.complete(null, tenantId, id, now.branchId(), now.fulfilment(), now.status());
            }
        }
    }

    /** Delivery fees on these orders, charged on the bill after tax. */
    public long fees(Collection<UUID> orderIds) {
        return jdbc.sql("SELECT coalesce(sum(delivery_paise), 0) FROM orders WHERE tenant_id = current_tenant() AND id = ANY(?::uuid[])")
                .param(orderIds.stream().map(UUID::toString).toArray(String[]::new)).query(Long.class).single();
    }

    /** After a refund: the orders show whether all of it came back. Their status, such as COMPLETED, stays. */
    public void refunded(Collection<UUID> orderIds, boolean all) {
        jdbc.sql("UPDATE orders SET payment_status = ?, updated_at = now() WHERE tenant_id = current_tenant() AND id = ANY(?::uuid[])")
                .param(all ? "REFUNDED" : "PARTIALLY_REFUNDED").param(orderIds.stream().map(UUID::toString).toArray(String[]::new)).update();
    }

    /** After a paid bill is cancelled, its orders are owed again. */
    public void unpaid(Collection<UUID> orderIds) {
        jdbc.sql("UPDATE orders SET payment_status = 'UNPAID', updated_at = now() WHERE tenant_id = current_tenant() AND id = ANY(?::uuid[])")
                .param(orderIds.stream().map(UUID::toString).toArray(String[]::new)).update();
    }

    public Day day(Actor actor, UUID branchId, Instant from, Instant to) {
        String[] mine = actor.branchIds().stream().map(UUID::toString).toArray(String[]::new);
        String where = " o.tenant_id = current_tenant() AND o.created_at >= :from AND o.created_at < :to AND (:all OR o.branch_id = ANY(:mine::uuid[])) AND (:branch::uuid IS NULL OR o.branch_id = :branch::uuid)";
        record Counts(long orders, long pending, long completed, long cancelled) {}
        Counts c = jdbc.sql("""
                SELECT count(*) AS orders, count(*) FILTER (WHERE o.status NOT IN ('COMPLETED','CANCELLED','REJECTED','REFUNDED','DELIVERED')) AS pending,
                       count(*) FILTER (WHERE o.status IN ('COMPLETED','DELIVERED')) AS completed, count(*) FILTER (WHERE o.status IN ('CANCELLED','REJECTED')) AS cancelled
                  FROM orders o WHERE""" + where).param("from", java.sql.Timestamp.from(from)).param("to", java.sql.Timestamp.from(to)).param("all", actor.allBranches())
                .param("mine", mine).param("branch", branchId).query(Counts.class).single();
        List<Sales> best = jdbc.sql("""
                SELECT i.menu_item_id, min(i.name), sum(i.quantity), sum(i.line_paise) FROM order_item i JOIN orders o ON o.tenant_id = i.tenant_id AND o.id = i.order_id
                 WHERE i.prep <> 'CANCELLED' AND o.status NOT IN ('CANCELLED','REJECTED') AND""" + where + """
                 GROUP BY i.menu_item_id ORDER BY sum(i.quantity) DESC, min(i.name) LIMIT 5""").param("from", java.sql.Timestamp.from(from)).param("to", java.sql.Timestamp.from(to))
                .param("all", actor.allBranches()).param("mine", mine).param("branch", branchId)
                .query((r, n) -> new Sales(r.getObject(1, UUID.class), r.getString(2), r.getLong(3), r.getLong(4))).list();
        return new Day(c.orders(), c.pending(), c.completed(), c.cancelled(), best);
    }

    static ApiException conflict(String message) {
        return new ApiException(ErrorCode.CONFLICT, message);
    }
}
