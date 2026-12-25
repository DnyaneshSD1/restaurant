package com.platform.order;

import com.platform.common.database.TenantContext;
import com.platform.order.OrderData.LineInput;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** What the integration module may do with orders: record one that a delivery app's adapter has read. */
@Service
public class PartnerOrders {
    public record Line(UUID menuItemId, UUID variantId, List<UUID> addonIds, int quantity, String instructions) {}

    public record Incoming(UUID branchId, String source, String externalRef, String collectedBy, String notes, List<Line> lines) {}

    public record Recorded(UUID orderId, boolean created) {}

    private final Orders orders;

    PartnerOrders(Orders orders) {
        this.orders = orders;
    }

    /** Runs in its own transaction for the restaurant given. The app's order ID makes a repeat return the first order. */
    public Recorded record(TenantContext shop, Incoming in) {
        Orders.Recorded r = orders.recordPartner(shop, null, new Orders.PartnerInput(in.branchId(), in.source(), in.externalRef(), in.collectedBy(), in.notes(),
                in.lines().stream().map(l -> new LineInput(l.menuItemId(), l.variantId(), l.addonIds() == null ? List.of() : l.addonIds(), l.quantity(), l.instructions())).toList()));
        return new Recorded(r.id(), r.created());
    }
}
