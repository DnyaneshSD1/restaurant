package com.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.platform.common.database.TenantContext;
import com.platform.common.database.TenantTransactions;
import com.platform.support.IntegrationTest;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;

class ApplicationTest extends IntegrationTest {
    @Autowired TenantTransactions tenants;
    @Autowired JdbcTemplate jdbc;

    @Test
    void unknownCallersGetTheStandardProblemShape() {
        assertThat(browser().get("/orders").refused(401, "UNAUTHENTICATED").text("$.correlationId")).isNotBlank();
    }

    @Test
    void healthIsPublic() throws Exception {
        mvc.perform(get("/actuator/health/liveness")).andExpect(status().isOk());
    }

    @Test
    void mistakesInARequestAreTheCallersFaultNotOurs() {
        var caller = signedIn(newPerson());
        caller.get("/nothing-here").refused(404, "NOT_FOUND");
        caller.get("/registrations/not-an-id").refused(404, "NOT_FOUND");
        caller.send(HttpMethod.PUT, "/me", Map.of(), r -> {}).refused(405, "METHOD_NOT_ALLOWED");
        caller.send(HttpMethod.PATCH, "/me", null, r -> r.contentType("application/json").content("{broken")).refused(400, "BAD_REQUEST");
        caller.send(HttpMethod.DELETE, "/me/mfa", null, r -> {}).refused(400, "BAD_REQUEST");
    }

    @Test
    void theTenantIsSetInsideAndGoneAfterwards() {
        UUID tenant = UUID.randomUUID();
        String inside = tenants.in(new TenantContext(tenant, null), () -> jdbc.queryForObject("SELECT current_tenant()::text", String.class));
        assertThat(inside).isEqualTo(tenant.toString());
        assertThat(jdbc.queryForObject("SELECT current_tenant()::text", String.class)).isNull();
    }

    @Test
    void tenantTransactionsCannotBeNested() {
        TenantContext context = new TenantContext(UUID.randomUUID(), null);
        assertThatThrownBy(() -> tenants.in(context, () -> tenants.in(context, () -> null))).isInstanceOf(IllegalStateException.class);
    }
}
