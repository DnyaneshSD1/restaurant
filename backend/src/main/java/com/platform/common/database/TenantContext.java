package com.platform.common.database;

import java.util.UUID;

/**
 * Who is acting and for which restaurant, taken from a verified token or event envelope.
 * Either part may be absent: a customer browsing their orders has no tenant, a system job has no user.
 */
public record TenantContext(UUID tenantId, UUID userId) {
    public TenantContext {
        if (tenantId == null && userId == null) {
            throw new IllegalArgumentException("A context needs a restaurant or a user");
        }
    }

    public static TenantContext user(UUID userId) {
        return new TenantContext(null, userId);
    }
}
