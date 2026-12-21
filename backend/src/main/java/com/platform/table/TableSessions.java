package com.platform.table;

import com.platform.common.web.ApiException;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** One visit to a table. Everyone who scans during it shares the session, so their orders meet on one bill. */
@Service
@Transactional(propagation = Propagation.MANDATORY)
public class TableSessions {
    /** A visit nobody ended. After this long the next scan starts a new one, unless orders are still open. */
    private static final Duration FORGOTTEN = Duration.ofHours(12);

    public record Visit(UUID id, UUID tableId, UUID branchId, String tableLabel) {}

    private final JdbcClient jdbc;
    private final OpenOrders orders;

    TableSessions(JdbcClient jdbc, OpenOrders orders) {
        this.jdbc = jdbc;
        this.orders = orders;
    }

    public Visit join(UUID tenantId, UUID tableId) {
        // The lock makes two phones scanning at once share one session.
        UUID branch = jdbc.sql("SELECT branch_id FROM dining_table WHERE id = ? AND is_active FOR UPDATE").param(tableId).query(UUID.class).optional().orElseThrow(ApiException::notFound);
        record Open(UUID id, boolean old) {}
        Optional<Open> open = jdbc.sql("SELECT id, opened_at < now() - make_interval(hours => ?) AS old FROM table_session WHERE table_id = ? AND closed_at IS NULL")
                .param((int) FORGOTTEN.toHours()).param(tableId).query(Open.class).optional();
        if (open.isPresent()) {
            if (!open.get().old() || orders.anyAt(open.get().id())) {
                return find(open.get().id()).orElseThrow();
            }
            close(open.get().id());
        }
        UUID id = UUID.randomUUID();
        jdbc.sql("INSERT INTO table_session (id, tenant_id, branch_id, table_id) VALUES (?, ?, ?, ?)").param(id).param(tenantId).param(branch).param(tableId).update();
        return find(id).orElseThrow();
    }

    /** Only a visit that is still going on. */
    public Optional<Visit> find(UUID sessionId) {
        return jdbc.sql("SELECT s.id, s.table_id, s.branch_id, t.label AS table_label FROM table_session s JOIN dining_table t ON t.id = s.table_id WHERE s.id = ? AND s.closed_at IS NULL")
                .param(sessionId).query(Visit.class).optional();
    }

    /** The people who look after a table. */
    public List<UUID> assignees(UUID tableId) {
        if (tableId == null) {
            return List.of();
        }
        return jdbc.sql("SELECT m.user_id FROM table_assignment a JOIN membership m ON m.tenant_id = a.tenant_id AND m.id = a.membership_id WHERE a.table_id = ? AND m.status = 'ACTIVE' ORDER BY m.user_id")
                .param(tableId).query(UUID.class).list();
    }

    /** Returns false when the visit had already ended. */
    public boolean requestBill(UUID sessionId) {
        return jdbc.sql("UPDATE table_session SET bill_requested_at = coalesce(bill_requested_at, now()) WHERE id = ? AND closed_at IS NULL").param(sessionId).update() > 0;
    }

    /** After a bill is paid: the guests may go once nothing is still on its way. */
    public void endIfDone(UUID sessionId) {
        if (sessionId != null && !orders.anyAt(sessionId)) {
            close(sessionId);
        }
    }

    void close(UUID sessionId) {
        jdbc.sql("UPDATE table_session SET closed_at = now() WHERE id = ? AND closed_at IS NULL").param(sessionId).update();
    }
}
