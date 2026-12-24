package com.platform.order;

import com.platform.common.security.Actor;
import java.util.Set;
import java.util.UUID;

/**
 * Lets other modules take part in an order's life without this module knowing them: stock follows the kitchen,
 * deliveries follow the rider. Every method runs inside the order's own transaction, so a failure undoes the move.
 */
public interface OrderHooks {
    /** What a hook needs to know about the order. */
    record Moment(UUID tenantId, UUID orderId, UUID branchId, String fulfilment, String from, String to) {}

    /** Throws to refuse a move, after the order's own rules have allowed it. */
    default void check(Actor actor, Moment move) {}

    /** After the status has changed and before the transaction commits. */
    default void moved(Actor actor, Moment move) {}

    /** More people who should hear of an event, such as the rider when a delivery order is ready. */
    default Set<UUID> alsoTell(UUID orderId, String event) {
        return Set.of();
    }
}
