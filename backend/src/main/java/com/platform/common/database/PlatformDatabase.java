package com.platform.common.database;

import com.zaxxer.hikari.HikariDataSource;
import jakarta.annotation.PreDestroy;
import java.util.function.Function;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The app_admin connection: sees every restaurant, so only the Super Admin API, onboarding decisions
 * and subscription billing may use it. Not a DataSource bean, so nothing picks it up by accident.
 */
@Component
public class PlatformDatabase {
    private final HikariDataSource source = new HikariDataSource();
    private final JdbcClient jdbc;
    private final TransactionTemplate transaction;

    PlatformDatabase(@Value("${spring.datasource.url}") String url, @Value("${platform.admin-password}") String password) {
        source.setPoolName("platform-admin");
        source.setJdbcUrl(url);
        source.setUsername("app_admin");
        source.setPassword(password);
        source.setMaximumPoolSize(5);
        source.setInitializationFailTimeout(-1);
        jdbc = JdbcClient.create(source);
        transaction = new TransactionTemplate(new JdbcTransactionManager(source));
    }

    public <T> T in(Function<JdbcClient, T> work) {
        return transaction.execute(status -> work.apply(jdbc));
    }

    @PreDestroy
    void close() {
        source.close();
    }
}
