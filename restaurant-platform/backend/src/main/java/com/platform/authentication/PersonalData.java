package com.platform.authentication;

import com.platform.common.database.TenantTransactions;
import com.platform.common.security.Actor;
import com.platform.common.security.RevokedSessions;
import com.platform.common.web.ApiException;
import com.platform.common.web.ErrorCode;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** What a person may ask of us about their own data: see it, take it away, withdraw consent, erase it. */
@Service
class PersonalData {
    record Consent(String purpose, String noticeVersion, boolean granted, Instant recordedAt) {}

    private final JdbcClient jdbc;
    private final TenantTransactions transactions;
    private final RevokedSessions revoked;
    private final ObjectMapper json;

    PersonalData(JdbcClient jdbc, TenantTransactions transactions, RevokedSessions revoked, ObjectMapper json) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.revoked = revoked;
        this.json = json;
    }

    /** The newest answer for each purpose. Older ones stay as proof of what was agreed, and when. */
    List<Consent> consents(UUID userId) {
        return jdbc.sql("SELECT DISTINCT ON (purpose) purpose, notice_version, granted, recorded_at FROM consent_record WHERE user_id = ? ORDER BY purpose, recorded_at DESC")
                .param(userId).query((r, n) -> new Consent(r.getString(1), r.getString(2), r.getBoolean(3), r.getObject(4, OffsetDateTime.class).toInstant())).list();
    }

    Consent record(UUID userId, String purpose, String version, boolean granted) {
        jdbc.sql("INSERT INTO consent_record (user_id, purpose, notice_version, granted) VALUES (?, ?, ?, ?)").param(userId).param(purpose).param(version).param(granted).update();
        return new Consent(purpose, version, granted, Instant.now());
    }

    Map<String, JsonNode> export(Actor actor) {
        return transactions.in(actor.self(), () -> {
            Map<String, JsonNode> all = new LinkedHashMap<>();
            all.put("account", rows("SELECT full_name, phone_e164 AS phone, email, theme, created_at FROM user_account WHERE id = ?", actor.userId()));
            all.put("addresses", rows("SELECT label, line1, line2, city, state_code, pin_code FROM user_address WHERE user_id = ?", actor.userId()));
            all.put("consents", rows("SELECT purpose, notice_version, granted, recorded_at FROM consent_record WHERE user_id = ? ORDER BY recorded_at", actor.userId()));
            all.put("devices", rows("SELECT device_name, created_at, revoked_at FROM user_session WHERE user_id = ? ORDER BY created_at", actor.userId()));
            all.put("jobs", rows("SELECT t.name AS restaurant, m.status, m.created_at FROM membership m JOIN tenant t ON t.id = m.tenant_id WHERE m.user_id = ?", actor.userId()));
            all.put("orders", rows("""
                    SELECT t.name AS restaurant, o.number, o.status, o.total_paise, o.created_at, o.delivery_address FROM orders o
                      JOIN customer c ON c.tenant_id = o.tenant_id AND c.id = o.customer_id JOIN tenant t ON t.id = o.tenant_id
                     WHERE c.user_id = ? ORDER BY o.created_at""", actor.userId()));
            return all;
        });
    }

    private JsonNode rows(String sql, UUID userId) {
        return json.readTree(jdbc.sql("SELECT coalesce(json_agg(q), '[]')::text FROM (" + sql + ") q").param(userId).query(String.class).single());
    }

    void erase(Actor actor) {
        List<UUID> sessions;
        try {
            sessions = transactions.in(actor.self(), () -> {
                List<UUID> ids = jdbc.sql("SELECT id FROM user_session WHERE user_id = ? AND revoked_at IS NULL").param(actor.userId()).query(UUID.class).list();
                jdbc.sql("SELECT erase_current_user()").query((r, n) -> true).single();
                return ids;
            });
        } catch (DataIntegrityViolationException e) {
            throw new ApiException(ErrorCode.CONFLICT, "You are the only owner of a restaurant. Add another owner or close the restaurant first.");
        }
        revoked.add(sessions);
    }
}
