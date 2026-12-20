package com.platform.common.audit;

import com.platform.common.web.ApiException;
import com.platform.common.web.ApiResponse;
import com.platform.common.web.ErrorCode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** One query for both readers: a restaurant sees its own rows through row-level security, Super Admin sees all. */
@Component
public class AuditReader {
    public record Row(String id, Instant at, String actorName, String actorKind, String restaurantName, String action,
                      String entity, String entityId, String reason) {}

    public ApiResponse<List<Row>> page(JdbcClient jdbc, String cursor, int limit) {
        List<Row> rows = jdbc.sql("""
                SELECT a.id, a.at, u.full_name, a.actor_kind, t.name, a.action, a.entity, a.entity_id, a.reason
                  FROM audit_log a LEFT JOIN user_account u ON u.id = a.actor_user_id LEFT JOIN tenant t ON t.id = a.tenant_id
                 WHERE a.id < :before ORDER BY a.id DESC LIMIT :limit""")
                .param("before", before(cursor)).param("limit", limit + 1).query(AuditReader::row).list();
        boolean more = rows.size() > limit;
        List<Row> page = more ? rows.subList(0, limit) : rows;
        return ApiResponse.page("OK", page, more ? page.getLast().id() : null);
    }

    private static long before(String cursor) {
        try {
            return cursor == null || cursor.isBlank() ? Long.MAX_VALUE : Long.parseLong(cursor);
        } catch (NumberFormatException e) {
            throw new ApiException(ErrorCode.BAD_REQUEST, "That page link is not valid.");
        }
    }

    private static Row row(ResultSet r, int n) throws SQLException {
        return new Row(r.getString(1), r.getObject(2, OffsetDateTime.class).toInstant(), r.getString(3), r.getString(4),
                r.getString(5), r.getString(6), r.getString(7), r.getString(8), r.getString(9));
    }
}
