package com.platform.order;

import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Moves made for an order by an outside service, inside the caller's tenant transaction. */
@Service
@Transactional(propagation = Propagation.MANDATORY)
public class OrderMoves {
    private final Orders orders;

    OrderMoves(Orders orders) {
        this.orders = orders;
    }

    /** False, with nothing changed, when the order cannot move there from where it is now. */
    public boolean move(UUID tenantId, UUID orderId, String to, String reason) {
        return orders.moveBySystem(tenantId, orderId, to, reason);
    }
}
