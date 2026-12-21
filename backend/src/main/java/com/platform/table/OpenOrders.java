package com.platform.table;

import java.util.UUID;

/** Asked before a visit ends. The order module answers, so tables need not know how orders are kept. */
public interface OpenOrders {
    /** Runs in the caller's tenant transaction. */
    boolean anyAt(UUID tableSessionId);
}
