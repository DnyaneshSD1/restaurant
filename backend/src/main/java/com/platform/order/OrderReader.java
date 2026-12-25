package com.platform.order;

import com.platform.common.security.Actor;
import com.platform.common.web.ApiException;
import com.platform.common.web.Cursor;
import com.platform.order.OrderData.Event;
import com.platform.order.OrderData.Line;
import com.platform.order.OrderData.Order;
import com.platform.table.OpenOrders;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/**
 * Reads orders. Every query names the tenant, although row-level security is on: a person may also read their own
 * orders at other restaurants, and those must never appear in an employee's list.
 */
@Component
@Transactional(propagation = Propagation.MANDATORY)
class OrderReader implements OpenOrders {
    private static final String FINISHED = "('COMPLETED','CANCELLED','REJECTED','REFUNDED')";
    private static final String ORDER = """
            SELECT o.id, o.number, o.branch_id, o.fulfilment, o.source, d.label, c.display_name, o.notes, o.status, o.status_reason, o.payment_status, o.subtotal_paise, o.discount_paise, o.tax_paise, o.delivery_paise,
                   o.total_paise, o.version, o.created_at,
                   CASE WHEN :staff THEN ARRAY(SELECT x.to_status FROM order_transition x JOIN order_status s ON s.code = x.to_status WHERE x.fulfilment = o.fulfilment AND x.from_status = o.status
                                                  AND x.permission_code = ANY(:permissions) AND x.to_status <> 'REFUNDED' ORDER BY s.position)
                        WHEN o.status = 'CREATED' THEN ARRAY['CANCELLED'] ELSE '{}' END, o.priority, o.external_ref, o.collected_by
              FROM orders o LEFT JOIN customer c ON c.tenant_id = o.tenant_id AND c.id = o.customer_id
              LEFT JOIN table_session v ON v.tenant_id = o.tenant_id AND v.id = o.table_session_id LEFT JOIN dining_table d ON d.tenant_id = v.tenant_id AND d.id = v.table_id
             WHERE o.tenant_id = current_tenant()""";

    private record Choice(String name, long price) {}

    private final JdbcClient jdbc;
    private final ObjectMapper json;
    private final ObjectProvider<DeliveryDesk> deliveryDesk;

    OrderReader(JdbcClient jdbc, ObjectMapper json, ObjectProvider<DeliveryDesk> deliveryDesk) {
        this.jdbc = jdbc;
        this.json = json;
        this.deliveryDesk = deliveryDesk;
    }

    @Override
    public boolean anyAt(UUID tableSessionId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM orders WHERE tenant_id = current_tenant() AND table_session_id = ? AND status NOT IN " + FINISHED + ")").param(tableSessionId).query(Boolean.class).single();
    }

    Order one(Actor actor, UUID id) {
        boolean staff = actor.kind() == Actor.Kind.STAFF;
        List<Order> found = jdbc.sql(ORDER + " AND o.id = :id AND (:staff OR c.user_id = :user)").param("id", id).param("user", actor.userId()).param("staff", staff).param("permissions", permissions(actor)).query((r, n) -> order(r)).list();
        if (found.isEmpty() || staff && !actor.worksAt(found.getFirst().branchId())) {
            throw ApiException.notFound();
        }
        return withLines(found).getFirst();
    }

    List<Order> page(Actor actor, UUID branchId, boolean live, List<String> statuses, Cursor before, int limit) {
        String sql = ORDER + " AND (:all OR o.branch_id = ANY(:mine::uuid[])) AND (o.created_at, o.id) < (:at, :id)"
                + (branchId == null ? "" : " AND o.branch_id = :branch") + (live ? " AND o.status NOT IN " + FINISHED : "") + (statuses.isEmpty() ? "" : " AND o.status = ANY(:statuses)")
                + " ORDER BY o.created_at DESC, o.id DESC LIMIT :limit";
        return withLines(jdbc.sql(sql).param("staff", true).param("permissions", permissions(actor)).param("all", actor.allBranches()).param("mine", actor.branchIds().stream().map(UUID::toString).toArray(String[]::new))
                .param("at", Timestamp.from(before.at())).param("id", before.id()).param("branch", branchId).param("statuses", statuses.toArray(String[]::new)).param("limit", limit + 1).query((r, n) -> order(r)).list());
    }

    /** What the kitchen works on: confirmed and later, rush orders first, then the oldest. */
    List<Order> kitchen(Actor actor, UUID branchId) {
        return withLines(jdbc.sql(ORDER + """
                 AND o.status IN ('CONFIRMED','ACCEPTED','PREPARING','READY') AND (:all OR o.branch_id = ANY(:mine::uuid[])) AND (:branch::uuid IS NULL OR o.branch_id = :branch::uuid)
                 ORDER BY o.priority DESC, o.created_at, o.id LIMIT 200""").param("staff", true).param("permissions", permissions(actor)).param("all", actor.allBranches())
                .param("mine", actor.branchIds().stream().map(UUID::toString).toArray(String[]::new)).param("branch", branchId).query((r, n) -> order(r)).list());
    }

    Map<UUID, java.time.Instant> acceptedAt(List<UUID> orders) {
        Map<UUID, java.time.Instant> at = new HashMap<>();
        jdbc.sql("SELECT order_id, max(at) FROM order_event WHERE tenant_id = current_tenant() AND to_status = 'ACCEPTED' AND order_id = ANY(?::uuid[]) GROUP BY order_id")
                .param(orders.stream().map(UUID::toString).toArray(String[]::new)).query(r -> {
                    at.put(r.getObject(1, UUID.class), r.getObject(2, OffsetDateTime.class).toInstant());
                });
        return at;
    }

    List<Event> events(Actor actor, UUID id) {
        one(actor, id);
        return jdbc.sql("""
                SELECT e.seq, e.from_status, e.to_status, e.reason, u.full_name, e.at FROM order_event e LEFT JOIN user_account u ON u.id = e.actor_user_id
                 WHERE e.tenant_id = current_tenant() AND e.order_id = ? ORDER BY e.seq""").param(id)
                .query((r, n) -> new Event(r.getInt(1), r.getString(2), r.getString(3), r.getString(4), r.getString(5), r.getObject(6, OffsetDateTime.class).toInstant())).list();
    }

    private List<Order> withLines(List<Order> orders) {
        Map<UUID, List<Line>> lines = new HashMap<>();
        jdbc.sql("SELECT order_id, id, menu_item_id, name, quantity, unit_paise, line_paise, choices::text, instructions, prep, prep_started_at, prepared_at FROM order_item WHERE tenant_id = current_tenant() AND order_id = ANY(?::uuid[]) ORDER BY position, id")
                .param(orders.stream().map(o -> o.id().toString()).toArray(String[]::new)).query(r -> {
                    List<String> choices = Arrays.stream(json.readValue(r.getString(8), Choice[].class)).map(Choice::name).toList();
                    lines.computeIfAbsent(r.getObject(1, UUID.class), k -> new ArrayList<>()).add(new Line(r.getObject(2, UUID.class), r.getObject(3, UUID.class), r.getString(4), r.getInt(5), r.getLong(6), r.getLong(7), choices, r.getString(9), r.getString(10), instant(r.getObject(11, OffsetDateTime.class)), instant(r.getObject(12, OffsetDateTime.class))));
                });
        return orders.stream().map(o -> new Order(o.id(), o.number(), o.branchId(), o.fulfilment(), o.source(), o.tableLabel(), o.customerName(), o.notes(), o.status(), o.statusReason(), o.paymentStatus(), lines.getOrDefault(o.id(), List.of()),
                o.subtotal(), o.discount(), o.tax(), o.delivery(), o.total(), o.version(), o.allowedNext(), o.createdAt(), o.priority(), null, o.externalRef(), o.collectedBy())).map(this::withDelivery).toList();
    }

    private Order withDelivery(Order o) {
        if (!"DELIVERY".equals(o.fulfilment())) {
            return o;
        }
        DeliveryDesk desk = deliveryDesk.getIfAvailable();
        return desk == null ? o : o.withDelivery(desk.view(List.of(o.id())).get(o.id()));
    }

    private static String[] permissions(Actor actor) {
        return actor.permissions().toArray(String[]::new);
    }

    private static Order order(ResultSet r) throws SQLException {
        return new Order(r.getObject(1, UUID.class), r.getString(2), r.getObject(3, UUID.class), r.getString(4), r.getString(5), r.getString(6), r.getString(7), r.getString(8), r.getString(9), r.getString(10), r.getString(11), List.of(),
                r.getLong(12), r.getLong(13), r.getLong(14), r.getLong(15), r.getLong(16), r.getInt(17), Arrays.asList((String[]) r.getArray(19).getArray()), r.getObject(18, OffsetDateTime.class).toInstant(), r.getInt(20), null,
                r.getString(21), r.getString(22));
    }

    static java.time.Instant instant(OffsetDateTime t) {
        return t == null ? null : t.toInstant();
    }
}
