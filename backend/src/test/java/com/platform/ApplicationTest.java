package com.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.platform.common.tenancy.TenantContext;
import com.platform.common.tenancy.TenantTransactions;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/** Starts the real application against a real PostgreSQL, migrated by Flyway. Needs Docker. */
@SpringBootTest
@AutoConfigureMockMvc
class ApplicationTest {
    static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:16-alpine")
            .withUsername("postgres")
            .withEnv("OWNER_PASSWORD", "owner").withEnv("APP_PASSWORD", "app")
            .withEnv("RELAY_PASSWORD", "relay").withEnv("ADMIN_PASSWORD", "admin")
            .withCopyFileToContainer(MountableFile.forHostPath("../infra/postgres/init-roles.sh", 0755),
                    "/docker-entrypoint-initdb.d/10-roles.sh");

    static {
        postgres.start();
    }

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry r) {
        r.add("DB_URL", () -> "jdbc:postgresql://" + postgres.getHost() + ":" + postgres.getMappedPort(5432) + "/platform");
        r.add("APP_PASSWORD", () -> "app");
        r.add("OWNER_PASSWORD", () -> "owner");
    }

    @Autowired MockMvc mvc;
    @Autowired TenantTransactions tenants;
    @Autowired JdbcTemplate jdbc;

    @Test
    void unknownCallersGetTheStandardProblemShape() throws Exception {
        mvc.perform(get("/api/v1/orders"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"))
                .andExpect(jsonPath("$.correlationId").isNotEmpty());
    }

    @Test
    void healthIsPublic() throws Exception {
        mvc.perform(get("/actuator/health/liveness")).andExpect(status().isOk());
    }

    @Test
    void theTenantIsSetInsideAndGoneAfterwards() {
        UUID tenant = UUID.randomUUID();
        String inside = tenants.in(new TenantContext(tenant, null),
                () -> jdbc.queryForObject("SELECT current_tenant()::text", String.class));
        assertThat(inside).isEqualTo(tenant.toString());
        assertThat(jdbc.queryForObject("SELECT current_tenant()::text", String.class)).isNull();
    }

    @Test
    void tenantTransactionsCannotBeNested() {
        TenantContext context = new TenantContext(UUID.randomUUID(), null);
        assertThatThrownBy(() -> tenants.in(context, () -> tenants.in(context, () -> null)))
                .isInstanceOf(IllegalStateException.class);
    }
}
