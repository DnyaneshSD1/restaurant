package com.platform.order;

import com.platform.common.database.TenantTransactions;
import com.platform.common.security.Actor;
import com.platform.common.web.ApiException;
import com.platform.common.web.ApiResponse;
import com.platform.common.web.ErrorCode;
import com.platform.order.OrderData.Order;
import com.platform.order.OrderData.Ticket;
import com.platform.subscription.RequiresFeature;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The kitchen display. It lives with orders because a dish's progress moves its order: the first dish started
 * makes the order PREPARING, and the last dish done makes it READY, which tells the waiter.
 */
@RestController
@RequestMapping("/api/v1")
@RequiresFeature("kitchen.display")
class KitchenController {
    private static final Set<String> FINISHED = Set.of("COMPLETED", "CANCELLED", "REJECTED", "REFUNDED", "DELIVERED");
    private final Orders orders;
    private final OrderReader reader;
    private final TenantTransactions transactions;
    private final JdbcClient jdbc;

    KitchenController(Orders orders, OrderReader reader, TenantTransactions transactions, JdbcClient jdbc) {
        this.orders = orders;
        this.reader = reader;
        this.transactions = transactions;
        this.jdbc = jdbc;
    }

    @GetMapping("/kitchen/tickets")
    @PreAuthorize("hasAuthority('kitchen.view')")
    ApiResponse<List<Ticket>> tickets(@RequestParam(required = false) UUID branchId) {
        Actor actor = Actor.current();
        if (branchId != null) {
            actor.requireBranch(branchId);
        }
        return ApiResponse.ok("OK", transactions.in(actor.tenant(), () -> {
            List<Order> open = reader.kitchen(actor, branchId);
            Map<UUID, java.time.Instant> accepted = reader.acceptedAt(open.stream().map(Order::id).toList());
            return open.stream().map(o -> ticket(o, accepted.get(o.id()))).toList();
        }));
    }

    @PostMapping("/kitchen/lines/{id}/prep")
    @PreAuthorize("hasAuthority('kitchen.advance')")
    ApiResponse<Ticket> prep(@PathVariable UUID id, @Valid @RequestBody OrderData.Prep body) {
        Actor actor = Actor.current();
        return ApiResponse.ok("Saved", transactions.in(actor.tenant(), () -> {
            UUID orderId = jdbc.sql("SELECT order_id FROM order_item WHERE tenant_id = current_tenant() AND id = ?").param(id).query(UUID.class).optional().orElseThrow(ApiException::notFound);
            jdbc.sql("SELECT id FROM orders WHERE tenant_id = current_tenant() AND id = ? FOR UPDATE").param(orderId).query(UUID.class).single();
            Order order = reader.one(actor, orderId);
            if (!Set.of("ACCEPTED", "PREPARING").contains(order.status())) {
                throw new ApiException(ErrorCode.ILLEGAL_TRANSITION, "CONFIRMED".equals(order.status()) ? "Accept the order first." : "This order is no longer being cooked.");
            }
            String now = jdbc.sql("SELECT prep FROM order_item WHERE tenant_id = current_tenant() AND id = ?").param(id).query(String.class).single();
            if ("CANCELLED".equals(now)) {
                throw new ApiException(ErrorCode.ILLEGAL_TRANSITION, "This dish was cancelled.");
            }
            if (!now.equals(body.prep())) {
                jdbc.sql("""
                        UPDATE order_item SET prep = :prep, prep_started_at = coalesce(prep_started_at, now()), prepared_at = CASE WHEN :prep = 'PREPARED' THEN now() END
                         WHERE tenant_id = current_tenant() AND id = :id""").param("prep", body.prep()).param("id", id).update();
            }
            String status = order.status();
            if ("ACCEPTED".equals(status)) {
                move(orderId, order.branchId(), "PREPARING");
                status = "PREPARING";
            }
            boolean allDone = jdbc.sql("SELECT NOT EXISTS (SELECT 1 FROM order_item WHERE tenant_id = current_tenant() AND order_id = ? AND prep IN ('WAITING','PREPARING'))").param(orderId).query(Boolean.class).single();
            if (allDone) {
                move(orderId, order.branchId(), "READY");
            } else if (!now.equals(body.prep())) {
                orders.publish("OrderDishChanged", actor.tenantId(), orderId, order.branchId(), status);
            }
            Order after = reader.one(actor, orderId);
            return ticket(after, reader.acceptedAt(List.of(orderId)).get(orderId));
        }));
    }

    private void move(UUID orderId, UUID branchId, String to) {
        jdbc.sql("UPDATE orders SET status = ?, status_reason = NULL WHERE tenant_id = current_tenant() AND id = ?").param(to).param(orderId).update();
        orders.dishes(orderId, to);
        orders.publish("READY".equals(to) ? "OrderReady" : "OrderPreparing", Actor.current().tenantId(), orderId, branchId, to);
    }

    /** Anyone who runs orders may push one to the front of the kitchen's queue. */
    @PutMapping("/orders/{id}/priority")
    @PreAuthorize("hasAnyAuthority('order.advance', 'kitchen.advance')")
    ApiResponse<Order> rush(@PathVariable UUID id, @Valid @RequestBody OrderData.Rush body) {
        Actor actor = Actor.current();
        return ApiResponse.ok("Saved", transactions.in(actor.tenant(), () -> {
            jdbc.sql("SELECT id FROM orders WHERE tenant_id = current_tenant() AND id = ? FOR UPDATE").param(id).query(UUID.class).optional().orElseThrow(ApiException::notFound);
            Order order = reader.one(actor, id);
            if (FINISHED.contains(order.status())) {
                throw new ApiException(ErrorCode.ILLEGAL_TRANSITION, "This order is finished.");
            }
            jdbc.sql("UPDATE orders SET priority = ?, updated_at = now() WHERE tenant_id = current_tenant() AND id = ?").param(body.rush() ? 1 : 0).param(id).update();
            orders.publish("OrderPriorityChanged", actor.tenantId(), id, order.branchId(), order.status());
            return reader.one(actor, id);
        }));
    }

    private static String appName(Order o) {
        return switch (o.source()) {
            case "ZOMATO" -> "Zomato";
            case "SWIGGY" -> "Swiggy";
            default -> o.collectedBy() == null ? "App" : o.collectedBy().replaceFirst(" rider$", "");
        };
    }

    private static Ticket ticket(Order o, java.time.Instant acceptedAt) {
        // A delivery app's order is called by the app and its own order ID, as the app's rider will ask for it.
        String place = o.externalRef() != null ? appName(o) + " " + o.externalRef()
                : o.tableLabel() != null ? "Table " + o.tableLabel() : ("TAKEAWAY".equals(o.fulfilment()) ? "Takeaway " : "Delivery ") + o.number();
        return new Ticket(o.id(), o.number(), place, o.tableLabel(), o.fulfilment(), o.status(), o.priority(), o.createdAt(), acceptedAt, o.notes(), o.lines(), o.version(), o.allowedNext());
    }
}
