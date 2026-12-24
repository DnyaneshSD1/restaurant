package com.platform.employee;

import com.platform.authentication.Experience;
import com.platform.authentication.StaffExperiences;
import com.platform.common.database.TenantContext;
import com.platform.common.database.TenantTransactions;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Who works where, and what they may do there. */
@Repository
public class Memberships implements StaffExperiences {
    private record Job(UUID tenantId, String restaurant, String status) {}

    private final JdbcClient jdbc;
    private final TenantTransactions transactions;

    Memberships(JdbcClient jdbc, TenantTransactions transactions) {
        this.jdbc = jdbc;
        this.transactions = transactions;
    }

    /**
     * Jobs at restaurants that are open to their staff. An owner can still enter while approval is
     * pending, or while suspended to settle the subscription, but with no other permission then.
     */
    @Override
    public List<Experience> of(UUID userId) {
        List<Job> jobs = transactions.in(TenantContext.user(userId), () -> jdbc.sql("""
                SELECT m.tenant_id, t.name AS restaurant, t.status FROM membership m JOIN tenant t ON t.id = m.tenant_id
                 WHERE m.user_id = ? AND m.status = 'ACTIVE' AND t.status IN ('ACTIVE','PENDING','SUSPENDED') ORDER BY t.name""")
                .param(userId).query(Job.class).list());
        return jobs.stream().map(job -> transactions.in(new TenantContext(job.tenantId(), userId), () -> experience(job, userId)))
                .filter(e -> e != null).toList();
    }

    private Experience experience(Job job, UUID userId) {
        boolean trading = "ACTIVE".equals(job.status());
        return jdbc.sql("""
                SELECT r.name, r.home_screen, r.code = 'OWNER' AND r.tenant_id IS NULL AS owner,
                       ARRAY(SELECT permission_code FROM role_permission WHERE role_id = r.id
                             UNION SELECT permission_code FROM membership_permission p WHERE p.membership_id = m.id AND p.granted
                             EXCEPT SELECT permission_code FROM membership_permission p WHERE p.membership_id = m.id AND NOT p.granted),
                       CASE WHEN r.all_branches THEN ARRAY(SELECT id FROM branch)
                            ELSE ARRAY(SELECT branch_id FROM membership_branch b WHERE b.membership_id = m.id) END, r.all_branches
                  FROM membership m JOIN role r ON r.id = m.role_id WHERE m.tenant_id = :tenant AND m.user_id = :user AND m.status = 'ACTIVE'""")
                .param("tenant", job.tenantId()).param("user", userId)
                .query((r, n) -> {
                    if (!trading && !r.getBoolean("owner")) {
                        return null;
                    }
                    Set<String> permissions = trading ? strings(r, 4) : Set.of("subscription.manage");
                    return Experience.staff(job.tenantId(), job.restaurant(), r.getString(1), r.getString(2), permissions, r.getBoolean("all_branches"),
                            strings(r, 5).stream().map(UUID::fromString).collect(Collectors.toSet()));
                }).optional().orElse(null);
    }

    private static Set<String> strings(ResultSet r, int column) throws SQLException {
        Array array = r.getArray(column);
        return Arrays.stream((Object[]) array.getArray()).map(String::valueOf).collect(Collectors.toSet());
    }

    public void addOwner(JdbcClient connection, UUID tenantId, UUID userId) {
        connection.sql("INSERT INTO membership (tenant_id, user_id, role_id) SELECT ?, ?, id FROM role WHERE code = 'OWNER' AND tenant_id IS NULL")
                .param(tenantId).param(userId).update();
    }

    /** The caller's own membership, recorded on what they create. */
    public UUID idOf(JdbcClient connection, UUID userId) {
        return connection.sql("SELECT id FROM membership WHERE tenant_id = current_tenant() AND user_id = ?").param(userId).query(UUID.class).single();
    }

    /** Everyone working at a branch today who holds a permission, counting their own grants and denials. */
    public List<UUID> usersWith(JdbcClient connection, UUID branchId, String permission) {
        return connection.sql("""
                SELECT m.user_id FROM membership m JOIN role r ON r.id = m.role_id
                 WHERE m.tenant_id = current_tenant() AND m.status = 'ACTIVE'
                   AND (r.all_branches OR EXISTS (SELECT 1 FROM membership_branch b WHERE b.membership_id = m.id AND b.branch_id = :branch))
                   AND (EXISTS (SELECT 1 FROM role_permission p WHERE p.role_id = r.id AND p.permission_code = :p)
                        OR EXISTS (SELECT 1 FROM membership_permission g WHERE g.membership_id = m.id AND g.permission_code = :p AND g.granted))
                   AND NOT EXISTS (SELECT 1 FROM membership_permission g WHERE g.membership_id = m.id AND g.permission_code = :p AND NOT g.granted)
                 ORDER BY m.user_id""").param("branch", branchId).param("p", permission).query(UUID.class).list();
    }

    /** Whether an active member has a permission, at a branch or (with branchId null) anywhere. Grants and removals on the person count. */
    public boolean has(JdbcClient connection, UUID membershipId, UUID branchId, String permission) {
        return connection.sql("""
                SELECT EXISTS (SELECT 1 FROM membership m JOIN role r ON r.id = m.role_id
                 WHERE m.tenant_id = current_tenant() AND m.id = :m AND m.status = 'ACTIVE'
                   AND (:branch::uuid IS NULL OR r.all_branches OR EXISTS (SELECT 1 FROM membership_branch b WHERE b.membership_id = m.id AND b.branch_id = :branch::uuid))
                   AND (EXISTS (SELECT 1 FROM role_permission p WHERE p.role_id = r.id AND p.permission_code = :p)
                        OR EXISTS (SELECT 1 FROM membership_permission g WHERE g.membership_id = m.id AND g.permission_code = :p AND g.granted))
                   AND NOT EXISTS (SELECT 1 FROM membership_permission g WHERE g.membership_id = m.id AND g.permission_code = :p AND NOT g.granted))""")
                .param("m", membershipId).param("branch", branchId).param("p", permission).query(Boolean.class).single();
    }
}
