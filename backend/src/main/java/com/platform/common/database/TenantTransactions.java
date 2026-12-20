package com.platform.common.database;

import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The only way to reach restaurant data. Sets the tenant for one transaction; PostgreSQL clears it at
 * commit, so a pooled connection never carries it to the next request.
 */
@Component
public class TenantTransactions {
    private final TransactionTemplate transaction;
    private final JdbcTemplate jdbc;

    public TenantTransactions(PlatformTransactionManager manager, JdbcTemplate jdbc) {
        this.transaction = new TransactionTemplate(manager);
        this.jdbc = jdbc;
    }

    public <T> T in(TenantContext context, Supplier<T> work) {
        // Joining an open transaction would switch its tenant halfway through.
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("A tenant transaction must be the outermost one");
        }
        return transaction.execute(status -> {
            jdbc.queryForList("SELECT set_config('app.tenant_id', ?, true), set_config('app.user_id', ?, true)",
                    text(context.tenantId()), text(context.userId()));
            return work.get();
        });
    }

    private static String text(UUID id) {
        return id == null ? "" : id.toString();
    }
}
