package com.platform.integration;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * One delivery app, reached only through its officially authorised API. An adapter is added for an app once the app
 * has approved the platform and published its documents to us; until then the app has none, and its connections wait.
 * No adapter is installed today.
 */
public interface DeliveryPlatform {
    /** ZOMATO, SWIGGY or MIDDLEWARE. */
    String provider();

    /** What an adapter is given about one connection. The secret is the one the app issued for it. */
    record Connection(UUID id, UUID tenantId, UUID branchId, String outletRef, byte[] secret) {}

    /** One dish in an app's order, named by the app's own item ID. */
    record IncomingLine(String externalItemRef, int quantity, String instructions) {}

    record IncomingOrder(String externalRef, String notes, List<IncomingLine> lines) {}

    /** What an event from the app holds: its own ID, for keeping it once, and any orders in it. */
    record Event(String id, List<IncomingOrder> orders) {}

    /** True when the body is signed by the app for this connection. */
    boolean verified(Connection connection, byte[] body, Map<String, String> headers);

    /** Reads an event already verified. Throws IllegalArgumentException for a body that cannot be read. */
    Event read(byte[] body, Map<String, String> headers);

    /** Tells the app an order's new status: ACCEPTED, PREPARING, READY, COMPLETED, CANCELLED or REJECTED. */
    void sendStatus(Connection connection, String externalRef, String status, String reason) throws Failure;

    /** Tells the app a dish is sold out or back. */
    void sendStock(Connection connection, String externalItemRef, boolean available) throws Failure;

    /** The app refused or did not answer. {@code retry} false means trying again will not help. */
    class Failure extends Exception {
        private final boolean retry;

        public Failure(String message, boolean retry) {
            super(message);
            this.retry = retry;
        }

        public boolean retry() {
            return retry;
        }
    }
}
