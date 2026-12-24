package com.platform.inventory;

import com.platform.common.security.Actor;
import com.platform.order.OrderFacts;
import com.platform.order.OrderHooks;
import com.platform.restaurant.Branches;
import com.platform.subscription.Entitlements;
import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Takes ingredients when the kitchen accepts an order, or when it is completed if the branch prefers that.
 * A cancelled order gives them back; if it was already being cooked, the same amount is recorded as waste.
 * Each step is keyed on the order line, so a repeat never takes stock twice.
 */
@Component
class StockFollowsOrders implements OrderHooks {
    private static final Set<String> COOKED = Set.of("PREPARING", "READY", "OUT_FOR_DELIVERY");

    private final JdbcClient jdbc;
    private final Ledger ledger;
    private final OrderFacts orders;
    private final Branches branches;
    private final Entitlements entitlements;

    StockFollowsOrders(JdbcClient jdbc, Ledger ledger, OrderFacts orders, Branches branches, Entitlements entitlements) {
        this.jdbc = jdbc;
        this.ledger = ledger;
        this.orders = orders;
        this.branches = branches;
        this.entitlements = entitlements;
    }

    @Override
    public void moved(Actor actor, Moment m) {
        boolean cancel = Set.of("CANCELLED", "REJECTED").contains(m.to());
        boolean take = m.to().equals(branches.stockConsumeOn(jdbc, m.branchId()));
        // Without the feature, stock is read-only: nothing taken, and nothing given back that was never taken.
        if (!(take || cancel) || !entitlements.includes(jdbc, m.tenantId(), "inventory.stock")) {
            return;
        }
        UUID who = actor == null ? null : actor.userId();
        for (OrderFacts.Dish dish : orders.dishes(m.orderId())) {
            if (take) {
                for (Use use : uses(dish)) {
                    ledger.record(new Ledger.Entry(m.tenantId(), m.branchId(), use.ingredientId(), null, "CONSUME", use.quantity().negate(), null, "ORDER_ITEM", dish.lineId(), null, who));
                }
            } else {
                giveBack(m, dish, who);
            }
        }
    }

    private void giveBack(Moment m, OrderFacts.Dish dish, UUID who) {
        record Taken(UUID ingredientId, BigDecimal quantity, BigDecimal cost) {}
        List<Taken> taken = jdbc.sql("""
                SELECT ingredient_id, -quantity AS quantity, unit_cost_paise AS cost FROM stock_movement WHERE tenant_id = current_tenant() AND source_type = 'ORDER_ITEM' AND source_id = ? AND kind = 'CONSUME'""")
                .param(dish.lineId()).query(Taken.class).list();
        for (Taken t : taken) {
            ledger.record(new Ledger.Entry(m.tenantId(), m.branchId(), t.ingredientId(), null, "REVERSE", t.quantity(), t.cost(), "ORDER_ITEM", dish.lineId(), null, who));
            if (COOKED.contains(m.from())) {
                ledger.record(new Ledger.Entry(m.tenantId(), m.branchId(), t.ingredientId(), null, "WASTE", t.quantity().negate(), t.cost(), "ORDER_ITEM", dish.lineId(),
                        "Cooked, then the order was " + m.to().toLowerCase(), who));
            }
        }
    }

    private record Use(UUID ingredientId, BigDecimal quantity) {}

    /** The size's own recipe if it has one, otherwise the dish's. A dish with no recipe uses nothing. */
    private List<Use> uses(OrderFacts.Dish dish) {
        return jdbc.sql("""
                SELECT l.ingredient_id, l.quantity * :qty FROM recipe r JOIN recipe_line l ON l.tenant_id = r.tenant_id AND l.recipe_id = r.id
                 WHERE r.tenant_id = current_tenant() AND r.menu_item_id = :item
                   AND r.variant_id IS NOT DISTINCT FROM (SELECT v.variant_id FROM recipe v WHERE v.tenant_id = r.tenant_id AND v.menu_item_id = :item
                                                            AND v.variant_id = :variant::uuid AND EXISTS (SELECT 1 FROM recipe_line x WHERE x.tenant_id = v.tenant_id AND x.recipe_id = v.id))""")
                .param("qty", dish.quantity()).param("item", dish.menuItemId()).param("variant", dish.variantId())
                .query((r, n) -> new Use(r.getObject(1, UUID.class), r.getBigDecimal(2))).list();
    }
}
