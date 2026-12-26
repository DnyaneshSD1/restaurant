package com.platform;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;

/**
 * Applies the database migrations and exits. Deployed environments run this once per release, as its own task, before
 * the new API tasks start; only this task holds the owner's password. Locally the API still migrates at start-up.
 *
 * <pre>java -Dloader.main=com.platform.Migrate -cp platform-api.jar org.springframework.boot.loader.launch.PropertiesLauncher</pre>
 *
 * Migrations must keep working with the release before them (add first, remove in a later release), because old tasks
 * keep serving until the new ones are healthy.
 */
public final class Migrate {
    private Migrate() {}

    public static void main(String[] args) {
        String url = System.getenv().getOrDefault("DB_URL", "jdbc:postgresql://localhost:5432/platform");
        String password = System.getenv("OWNER_PASSWORD");
        if (password == null || password.isBlank()) {
            System.err.println("Set OWNER_PASSWORD to the platform_owner role's password.");
            System.exit(2);
        }
        MigrateResult result = run(url, "platform_owner", password);
        System.out.println(result.migrationsExecuted == 0 ? "Database already up to date." : "Database at version " + result.targetSchemaVersion + "; applied " + result.migrationsExecuted + " migration(s).");
    }

    public static MigrateResult run(String url, String user, String password) {
        return Flyway.configure().dataSource(url, user, password).locations("classpath:db/migration").connectRetries(5).validateMigrationNaming(true).load().migrate();
    }
}
