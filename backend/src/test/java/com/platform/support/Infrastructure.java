package com.platform.support;

import java.util.Map;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/**
 * Real PostgreSQL and Redis. Starts containers, or uses servers named by TEST_DATABASE_URL and
 * TEST_REDIS_URL where containers cannot run. The database must be empty and prepared by init-roles.sh.
 */
public class Infrastructure implements ApplicationContextInitializer<ConfigurableApplicationContext> {
    private static final Map<String, String> PLACES = start();

    private static Map<String, String> start() {
        String database = System.getenv("TEST_DATABASE_URL");
        if (database != null) {
            return Map.of("DB_URL", database, "REDIS_URL", System.getenv("TEST_REDIS_URL"));
        }
        PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:16-alpine").withUsername("postgres")
                .withEnv("OWNER_PASSWORD", "owner").withEnv("APP_PASSWORD", "app").withEnv("RELAY_PASSWORD", "relay").withEnv("ADMIN_PASSWORD", "admin").withEnv("FORECAST_PASSWORD", "forecast")
                .withCopyFileToContainer(MountableFile.forHostPath("../infra/postgres/init-roles.sh", 0755), "/docker-entrypoint-initdb.d/10-roles.sh");
        GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);
        postgres.start();
        redis.start();
        return Map.of("DB_URL", "jdbc:postgresql://" + postgres.getHost() + ":" + postgres.getMappedPort(5432) + "/platform",
                "REDIS_URL", "redis://" + redis.getHost() + ":" + redis.getMappedPort(6379));
    }

    @Override
    public void initialize(ConfigurableApplicationContext context) {
        TestPropertyValues.of(PLACES).and("OWNER_PASSWORD=owner", "APP_PASSWORD=app", "RELAY_PASSWORD=relay", "ADMIN_PASSWORD=admin",
                "JWT_SECRET=test-only-signing-key-0123456789abcdef", "DATA_KEY=test-only-data-key-0123456789abcdefgh",
                // Razorpay is the fake one in this JVM. The platform has its own account, a partner application and a GSTIN.
                "RAZORPAY_API_BASE=" + FakeRazorpay.get().url(), "RAZORPAY_AUTH_BASE=" + FakeRazorpay.get().url(), "RAZORPAY_KEY_ID=rzp_test_platform",
                "RAZORPAY_KEY_SECRET=platform-key-secret", "RAZORPAY_WEBHOOK_SECRET=platform-webhook-secret", "RAZORPAY_OAUTH_CLIENT_ID=partner-client",
                "RAZORPAY_OAUTH_CLIENT_SECRET=partner-secret", "PLATFORM_GSTIN=29AAACR5055K1Z5", "PLATFORM_LEGAL_NAME=Restaurant Platform Private Limited",
                "PLATFORM_ADDRESS=1 Residency Road, Bengaluru",
                // Borzo is the fake one in this JVM too.
                "BORZO_TEST_BASE=" + FakeBorzo.get().url(), "BORZO_LIVE_BASE=" + FakeBorzo.get().url()).applyTo(context);
    }
}
