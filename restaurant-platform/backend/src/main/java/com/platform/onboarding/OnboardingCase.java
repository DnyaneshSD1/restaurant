package com.platform.onboarding;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.UUID;

@JsonInclude(JsonInclude.Include.NON_NULL)
record OnboardingCase(UUID id, UUID tenantId, String slug, String restaurantName, String ownerName, String ownerEmail, String city, String plan, String status, String reason, Instant createdAt) {
    static final String SELECT = """
            SELECT c.id, c.tenant_id, t.slug, t.name, c.owner_name, c.owner_email, c.address ->> 'city', c.plan_code, c.status, c.reason, c.created_at
              FROM onboarding_case c JOIN tenant t ON t.id = c.tenant_id """;

    static OnboardingCase row(ResultSet r, int n) throws SQLException {
        return new OnboardingCase(r.getObject(1, UUID.class), r.getObject(2, UUID.class), r.getString(3), r.getString(4), r.getString(5), r.getString(6), r.getString(7), r.getString(8),
                r.getString(9), r.getString(10), r.getObject(11, OffsetDateTime.class).toInstant());
    }
}
