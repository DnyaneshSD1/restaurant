package com.platform.authentication;

import com.platform.common.security.AccessTokens;
import com.platform.common.security.Actor;
import com.platform.common.security.RevokedSessions;
import com.platform.common.security.Secrets;
import com.platform.common.web.ApiException;
import com.platform.common.web.ErrorCode;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** One row per signed-in device. */
@Service
public class Sessions {
    static final Duration LIFETIME = Duration.ofDays(30);
    private static final Duration LEEWAY = Duration.ofSeconds(10);

    record Tokens(UUID sessionId, String access, String refresh) {}

    record Row(UUID id, UUID userId, Actor.Kind kind, UUID tenantId, Proof proof, boolean mfaPassed) {}

    record Device(UUID id, String deviceName, Instant createdAt, boolean current) {}

    /** The stored refresh token matched, or was replaced moments ago by a request running beside this one. */
    record Refreshed(Row row, String newRefresh) {}

    private final JdbcClient jdbc;
    private final AccessTokens tokens;
    private final RevokedSessions revoked;

    Sessions(JdbcClient jdbc, AccessTokens tokens, RevokedSessions revoked) {
        this.jdbc = jdbc;
        this.tokens = tokens;
        this.revoked = revoked;
    }

    Tokens open(UUID userId, Actor.Kind kind, Experience experience, Proof proof, boolean mfaPassed, String device) {
        UUID id = UUID.randomUUID();
        String refresh = Secrets.token();
        jdbc.sql("""
                INSERT INTO user_session (id, user_id, refresh_hash, device_name, expires_at, kind, active_tenant_id, proof, mfa_passed)
                VALUES (:id, :user, :hash, :device, now() + interval '30 days', :kind, :tenant::uuid, :proof, :mfa)""")
                .param("id", id).param("user", userId).param("hash", Secrets.sha256(refresh)).param("device", device).param("kind", kind.name())
                .param("tenant", experience == null ? null : experience.tenantId()).param("proof", proof.name()).param("mfa", mfaPassed).update();
        return new Tokens(id, access(id, userId, kind, experience), refresh);
    }

    /** Moves a session to another place and replaces its refresh token. */
    Tokens move(UUID id, UUID userId, Experience experience) {
        String refresh = Secrets.token();
        int changed = jdbc.sql("""
                UPDATE user_session SET kind = :kind, active_tenant_id = :tenant::uuid, refresh_hash = :hash, previous_refresh_hash = NULL, rotated_at = now()
                 WHERE id = :id AND revoked_at IS NULL""")
                .param("kind", experience.kind()).param("tenant", experience.tenantId()).param("hash", Secrets.sha256(refresh)).param("id", id).update();
        if (changed == 0) {
            throw signIn();
        }
        return new Tokens(id, access(id, userId, Actor.Kind.valueOf(experience.kind()), experience), refresh);
    }

    String access(UUID id, UUID userId, Actor.Kind kind, Experience e) {
        return tokens.issue(new Actor(userId, id, kind, e == null ? null : e.tenantId(), e == null ? null : e.restaurantName(), e == null ? null : e.role(),
                e == null ? null : e.homeScreen(), e == null ? Set.of() : e.permissions(), e != null && e.allBranches(), e == null ? Set.of() : e.branchIds()));
    }

    /**
     * Swaps the refresh token. A token that was already swapped means two parties hold it, so the session
     * ends. Two tabs refreshing at the same moment are not theft, hence the short leeway.
     */
    @Transactional(noRollbackFor = ApiException.class)
    public Refreshed refresh(String token) {
        byte[] hash = Secrets.sha256(token == null ? "" : token);
        Optional<Row> live = jdbc.sql("""
                SELECT id, user_id, kind, active_tenant_id, proof, mfa_passed FROM user_session
                 WHERE refresh_hash = ? AND revoked_at IS NULL AND expires_at > now() FOR UPDATE""").param(hash).query(Sessions::row).optional();
        if (live.isPresent()) {
            String next = Secrets.token();
            jdbc.sql("UPDATE user_session SET previous_refresh_hash = refresh_hash, refresh_hash = ?, rotated_at = now(), expires_at = now() + interval '30 days' WHERE id = ?")
                    .param(Secrets.sha256(next)).param(live.get().id()).update();
            return new Refreshed(live.get(), next);
        }
        Optional<Row> beside = jdbc.sql("""
                SELECT id, user_id, kind, active_tenant_id, proof, mfa_passed FROM user_session
                 WHERE previous_refresh_hash = ? AND revoked_at IS NULL AND expires_at > now() AND rotated_at > now() - make_interval(secs => ?)""")
                .param(hash).param(LEEWAY.toSeconds()).query(Sessions::row).optional();
        if (beside.isPresent()) {
            return new Refreshed(beside.get(), null);
        }
        revoked.add(jdbc.sql("UPDATE user_session SET revoked_at = now(), revoke_reason = 'TOKEN_REUSED' WHERE previous_refresh_hash = ? AND revoked_at IS NULL RETURNING id")
                .param(hash).query(UUID.class).list());
        throw signIn();
    }

    Row load(UUID id) {
        return jdbc.sql("SELECT id, user_id, kind, active_tenant_id, proof, mfa_passed FROM user_session WHERE id = ? AND revoked_at IS NULL AND expires_at > now()")
                .param(id).query(Sessions::row).optional().orElseThrow(Sessions::signIn);
    }

    void markMfaPassed(UUID id) {
        jdbc.sql("UPDATE user_session SET mfa_passed = true WHERE id = ?").param(id).update();
    }

    List<Device> devices(UUID userId, UUID current) {
        return jdbc.sql("SELECT id, device_name, created_at FROM user_session WHERE user_id = ? AND revoked_at IS NULL AND expires_at > now() ORDER BY created_at DESC")
                .param(userId).query((r, n) -> new Device(r.getObject(1, UUID.class), r.getString(2), r.getObject(3, OffsetDateTime.class).toInstant(),
                        current.equals(r.getObject(1, UUID.class)))).list();
    }

    void end(UUID userId, UUID sessionId) {
        if (revoke("id = :a AND user_id = :b", sessionId, userId, "SIGNED_OUT") == 0) {
            throw ApiException.notFound();
        }
    }

    void endByRefreshToken(String token) {
        revoke("refresh_hash = :a AND :b::text IS NULL", Secrets.sha256(token), null, "SIGNED_OUT");
    }

    public void endAll(UUID userId, String reason) {
        revoke("user_id = :a AND :b::text IS NULL", userId, null, reason);
    }

    /** For someone whose job at one restaurant ended. Their other sessions go on. */
    public void endAtRestaurant(UUID userId, UUID tenantId) {
        revoke("user_id = :a AND active_tenant_id = :b", userId, tenantId, "JOB_CHANGED");
    }

    private int revoke(String where, Object a, Object b, String reason) {
        List<UUID> ids = jdbc.sql("UPDATE user_session SET revoked_at = now(), revoke_reason = :reason WHERE revoked_at IS NULL AND " + where + " RETURNING id")
                .param("reason", reason).param("a", a).param("b", b).query(UUID.class).list();
        revoked.add(ids);
        return ids.size();
    }

    private static Row row(java.sql.ResultSet r, int n) throws java.sql.SQLException {
        return new Row(r.getObject(1, UUID.class), r.getObject(2, UUID.class), Actor.Kind.valueOf(r.getString(3)), r.getObject(4, UUID.class), Proof.valueOf(r.getString(5)), r.getBoolean(6));
    }

    static ApiException signIn() {
        return new ApiException(ErrorCode.UNAUTHENTICATED, "Please sign in again.");
    }
}
