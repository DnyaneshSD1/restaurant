package com.platform.order;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.platform.common.events.Outbox;
import com.platform.common.security.Actor;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/** What other modules may read about orders, and the one way they may announce something about one. */
@Component
@Transactional(propagation = Propagation.MANDATORY)
public class OrderFacts {
    /** One dish of an order, for working out the stock it uses. */
    public record Dish(UUID lineId, UUID menuItemId, UUID variantId, int quantity) {}

    public record Item(String name, int quantity) {}

    /** A delivery order as the rider and the dispatcher see it. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record DeliveryOrder(UUID id, String number, UUID branchId, String branchName, String status, String paymentStatus, long total, String notes,
                                Map<String, Object> address, List<Item> items, int version, List<String> allowedNext, Instant createdAt) {}

    private final JdbcClient jdbc;
    private final Outbox outbox;
    private final ObjectMapper json;

    OrderFacts(JdbcClient jdbc, Outbox outbox, ObjectMapper json) {
        this.jdbc = jdbc;
        this.outbox = outbox;
        this.json = json;
    }

    public List<Dish> dishes(UUID orderId) {
        return jdbc.sql("SELECT id, menu_item_id, variant_id, quantity FROM order_item WHERE tenant_id = current_tenant() AND order_id = ? ORDER BY position, id")
                .param(orderId).query((r, n) -> new Dish(r.getObject(1, UUID.class), r.getObject(2, UUID.class), r.getObject(3, UUID.class), r.getInt(4))).list();
    }

    /** Delivery orders still in progress, or delivered and not yet paid for. Limited to the person's branches. */
    public List<DeliveryOrder> deliveries(Actor actor, UUID branchId, Collection<UUID> only) {
        String[] ids = only == null ? null : only.stream().map(UUID::toString).toArray(String[]::new);
        List<DeliveryOrder> found = jdbc.sql("""
                SELECT o.id, o.number, o.branch_id, b.name, o.status, o.payment_status, o.total_paise, o.notes, o.delivery_address::text, o.version, o.created_at,
                       ARRAY(SELECT x.to_status FROM order_transition x JOIN order_status s ON s.code = x.to_status WHERE x.fulfilment = o.fulfilment AND x.from_status = o.status
                              AND x.permission_code = ANY(:permissions) AND x.to_status NOT IN ('REFUNDED','CANCELLED') ORDER BY s.position)
                  FROM orders o JOIN branch b ON b.tenant_id = o.tenant_id AND b.id = o.branch_id
                 WHERE o.tenant_id = current_tenant() AND o.fulfilment = 'DELIVERY' AND o.delivery_address IS NOT NULL
                   AND (o.status NOT IN ('COMPLETED','CANCELLED','REJECTED','REFUNDED','DELIVERED') OR (o.status = 'DELIVERED' AND o.payment_status = 'UNPAID'))
                   AND (:all OR o.branch_id = ANY(:mine::uuid[])) AND (:branch::uuid IS NULL OR o.branch_id = :branch::uuid) AND (:ids::uuid[] IS NULL OR o.id = ANY(:ids::uuid[]))
                 ORDER BY o.created_at LIMIT 200""")
                .param("permissions", actor.permissions().toArray(String[]::new)).param("all", actor.allBranches()).param("mine", actor.branchIds().stream().map(UUID::toString).toArray(String[]::new))
                .param("branch", branchId).param("ids", ids)
                .query((r, n) -> new DeliveryOrder(r.getObject(1, UUID.class), r.getString(2), r.getObject(3, UUID.class), r.getString(4), r.getString(5), r.getString(6), r.getLong(7), r.getString(8),
                        json.readValue(r.getString(9), new TypeReference<LinkedHashMap<String, Object>>() {}), new ArrayList<>(), r.getInt(10),
                        List.of((String[]) r.getArray(12).getArray()), r.getObject(11, OffsetDateTime.class).toInstant())).list();
        Map<UUID, List<Item>> items = new HashMap<>();
        jdbc.sql("SELECT order_id, name, quantity FROM order_item WHERE tenant_id = current_tenant() AND order_id = ANY(?::uuid[]) ORDER BY position, id")
                .param(found.stream().map(o -> o.id().toString()).toArray(String[]::new))
                .query(r -> {
                    items.computeIfAbsent(r.getObject(1, UUID.class), k -> new ArrayList<>()).add(new Item(r.getString(2), r.getInt(3)));
                });
        found.forEach(o -> o.items().addAll(items.getOrDefault(o.id(), List.of())));
        return found;
    }

    /** The order's branch and kind, or empty if this restaurant has no such order. */
    public java.util.Optional<String[]> kindOf(UUID orderId) {
        return jdbc.sql("SELECT branch_id::text, fulfilment, status, number FROM orders WHERE tenant_id = current_tenant() AND id = ?").param(orderId)
                .query((r, n) -> new String[] {r.getString(1), r.getString(2), r.getString(3), r.getString(4)}).optional();
    }

    /** Tells screens and, through a notice, the people named. The event goes to order.events like the order's own. */
    public void announce(UUID tenantId, UUID orderId, UUID branchId, String type, String template, Collection<UUID> users, Map<String, Object> data) {
        Map<String, Object> payload = new LinkedHashMap<>(Map.of("orderId", orderId, "branchId", branchId));
        if (template != null && !users.isEmpty()) {
            payload.put("notice", Map.of("template", template, "users", List.copyOf(users), "data", data));
        }
        outbox.publish(jdbc, "order.events", type, tenantId, orderId, payload);
    }
}
