package com.platform.order;

import java.time.Instant;
import java.util.Collection;
import java.util.Map;
import java.util.UUID;

/** Delivery fees and details, answered by the delivery module. Without it, delivery orders are refused. */
public interface DeliveryDesk {
    /** The zone, fee and minimum for a PIN code at a branch. Throws a field error when nobody delivers there. */
    record Quote(UUID zoneId, String zone, long fee, long minimumOrder, int etaMinutes) {}

    Quote quote(UUID branchId, String pinCode);

    /** Called once the order is saved, inside its transaction. */
    void open(UUID tenantId, UUID orderId, Quote quote, Instant promisedAt);

    /** What screens show about each order's delivery. */
    Map<UUID, OrderDelivery> view(Collection<UUID> orderIds);

    record OrderDelivery(String zone, String area, String partnerName, Instant assignedAt, Instant pickedUpAt, Instant deliveredAt, Instant promisedAt) {}
}
