package com.platform.employee;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.platform.authentication.PasswordResets;
import com.platform.authentication.Sessions;
import com.platform.common.audit.AuditLog;
import com.platform.common.audit.AuditLog.By;
import com.platform.common.database.TenantTransactions;
import com.platform.common.security.Actor;
import com.platform.common.security.Secrets;
import com.platform.common.web.ApiException;
import com.platform.common.web.ErrorCode;
import com.platform.notification.Messages;
import com.platform.user.Users;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Managing employees. One rule runs through all of it: nobody can hand out, or take away, more than they
 * hold themselves. An admin therefore cannot make or change an owner.
 */
@Service
class Team {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Member(UUID id, String fullName, String phone, String email, UUID roleId, String roleName, List<UUID> branchIds, String status, List<String> grants, List<String> denials, boolean isMe, int version) {}

    record Change(UUID roleId, List<UUID> branchIds, String status, List<String> grants, List<String> denials, int version) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Invitation(UUID id, UUID roleId, String roleName, String phone, String email, Instant expiresAt) {}

    record Role(UUID id, String code, String name, String homeScreen, boolean allBranches, List<String> permissions, boolean standard) {}

    record Permission(String code, String description) {}

    private static final String MEMBER = """
            SELECT m.id, u.full_name, u.phone_e164, u.email, m.role_id, r.name, ARRAY(SELECT branch_id FROM membership_branch b WHERE b.membership_id = m.id), m.status,
                   ARRAY(SELECT permission_code FROM membership_permission p WHERE p.membership_id = m.id AND p.granted ORDER BY 1),
                   ARRAY(SELECT permission_code FROM membership_permission p WHERE p.membership_id = m.id AND NOT p.granted ORDER BY 1), m.user_id, m.version
              FROM membership m JOIN user_account u ON u.id = m.user_id JOIN role r ON r.id = m.role_id WHERE m.tenant_id = current_tenant()""";
    private static final String ROLE = """
            SELECT r.id, r.code, r.name, r.home_screen, r.all_branches, ARRAY(SELECT permission_code FROM role_permission WHERE role_id = r.id ORDER BY 1), r.tenant_id IS NULL FROM role r""";

    private final JdbcClient jdbc;
    private final TenantTransactions transactions;
    private final Sessions sessions;
    private final PasswordResets resets;
    private final Users users;
    private final Messages messages;
    private final AuditLog audit;

    Team(JdbcClient jdbc, TenantTransactions transactions, Sessions sessions, PasswordResets resets, Users users, Messages messages, AuditLog audit) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.sessions = sessions;
        this.resets = resets;
        this.users = users;
        this.messages = messages;
        this.audit = audit;
    }

    /** Someone tied to certain branches sees the people who work there, and those who work everywhere. */
    List<Member> members(Actor actor) {
        return transactions.in(actor.tenant(), () -> jdbc.sql(MEMBER + """
                 AND (:all OR r.all_branches OR EXISTS (SELECT 1 FROM membership_branch b WHERE b.membership_id = m.id AND b.branch_id = ANY(:mine::uuid[])))
                 ORDER BY m.status, u.full_name, m.id""").param("all", actor.allBranches()).param("mine", actor.branchIds().stream().map(UUID::toString).toArray(String[]::new)).query((r, n) -> member(r, actor)).list());
    }

    Member update(Actor actor, UUID id, Change c) {
        record Done(Member member, UUID userId, boolean signOut) {}
        Done done = transactions.in(actor.tenant(), () -> {
            UUID userId = jdbc.sql("SELECT user_id FROM membership WHERE tenant_id = current_tenant() AND id = ? FOR UPDATE").param(id).query(UUID.class).optional().orElseThrow(ApiException::notFound);
            if (userId.equals(actor.userId())) {
                throw new ApiException(ErrorCode.FORBIDDEN, "You cannot change your own job. Ask another owner or admin.");
            }
            Member before = find(actor, id);
            Role oldRole = role(before.roleId());
            within(actor, oldRole.permissions(), "You cannot change someone who can do more than you.");
            if (before.version() != c.version()) {
                throw new ApiException(ErrorCode.CONFLICT, "Someone else changed this employee. Reload and try again.");
            }
            Role role = c.roleId() == null ? oldRole : role(c.roleId());
            within(actor, role.permissions(), "You cannot give a role that can do more than you.");
            List<UUID> branches = c.branchIds() == null ? before.branchIds() : c.branchIds();
            checkBranches(actor, role, branches);
            String status = c.status() == null ? before.status() : c.status();
            if (oldRole.standard() && "OWNER".equals(oldRole.code()) && (!role.id().equals(oldRole.id()) || !"ACTIVE".equals(status))
                    && jdbc.sql("SELECT count(*) FROM membership WHERE tenant_id = current_tenant() AND role_id = ? AND status = 'ACTIVE' AND id <> ?").param(oldRole.id()).param(id).query(Long.class).single() == 0) {
                throw new ApiException(ErrorCode.CONFLICT, "A restaurant needs at least one owner.");
            }
            jdbc.sql("UPDATE membership SET role_id = ?, status = ?, version = version + 1 WHERE tenant_id = current_tenant() AND id = ?").param(role.id()).param(status).param(id).update();
            jdbc.sql("DELETE FROM membership_branch WHERE membership_id = ?").param(id).update();
            jdbc.sql("INSERT INTO membership_branch (tenant_id, membership_id, branch_id) SELECT ?, ?, unnest(?::uuid[])").param(actor.tenantId()).param(id).param(branches.stream().map(UUID::toString).toArray(String[]::new)).update();
            replace(actor, id, before, c.grants(), true);
            replace(actor, id, before, c.denials(), false);
            Member after = find(actor, id);
            audit.write(jdbc, new AuditLog.Entry(actor.tenantId(), actor.userId(), By.MEMBER, "Changed an employee", "membership", id,
                    Map.of("role", before.roleName(), "status", before.status()), Map.of("role", after.roleName(), "status", after.status(), "grants", after.grants(), "denials", after.denials()), null));
            return new Done(after, userId, !"ACTIVE".equals(status));
        });
        if (done.signOut()) {
            sessions.endAtRestaurant(done.userId(), actor.tenantId());
        }
        return done.member();
    }

    private void replace(Actor actor, UUID id, Member before, List<String> wanted, boolean granted) {
        if (wanted == null) {
            return;
        }
        Set<String> changed = new HashSet<>(wanted);
        changed.addAll(granted ? before.grants() : before.denials());
        within(actor, changed, "You cannot give or remove a permission you do not have.");
        jdbc.sql("DELETE FROM membership_permission WHERE membership_id = ? AND granted = ?").param(id).param(granted).update();
        for (String code : Set.copyOf(wanted)) {
            jdbc.sql("INSERT INTO membership_permission (tenant_id, membership_id, permission_code, granted) VALUES (?, ?, ?, ?) ON CONFLICT (tenant_id, membership_id, permission_code) DO UPDATE SET granted = EXCLUDED.granted")
                    .param(actor.tenantId()).param(id).param(code).param(granted).update();
        }
    }

    void resetPassword(Actor actor, UUID id) {
        UUID userId = transactions.in(actor.tenant(), () -> {
            Member m = find(actor, id);
            within(actor, role(m.roleId()).permissions(), "You cannot reset the password of someone who can do more than you.");
            audit.write(jdbc, new AuditLog.Entry(actor.tenantId(), actor.userId(), By.MEMBER, "Sent a password link", "membership", id, null, null, null));
            return jdbc.sql("SELECT user_id FROM membership WHERE tenant_id = current_tenant() AND id = ?").param(id).query(UUID.class).single();
        });
        users.find(userId).ifPresent(resets::send);
    }

    List<Invitation> invitations(Actor actor) {
        return transactions.in(actor.tenant(), () -> jdbc.sql("""
                SELECT i.id, i.role_id, r.name, i.phone_e164, i.email, i.expires_at FROM invitation i JOIN role r ON r.id = i.role_id
                 WHERE i.accepted_at IS NULL AND i.revoked_at IS NULL AND i.expires_at > now() ORDER BY i.created_at DESC""").query(Team::invitation).list());
    }

    Invitation invite(Actor actor, String phone, String email, UUID roleId, List<UUID> branches) {
        if ((phone == null) == (email == null)) {
            throw ApiException.field("phone", "Enter a mobile number or an email address.");
        }
        record Made(Invitation invitation, String token, String restaurant) {}
        Made made = transactions.in(actor.tenant(), () -> {
            Role role = role(roleId);
            within(actor, role.permissions(), "You cannot give a role that can do more than you.");
            checkBranches(actor, role, branches);
            if (jdbc.sql("SELECT count(*) FROM membership m JOIN user_account u ON u.id = m.user_id WHERE m.tenant_id = current_tenant() AND m.status = 'ACTIVE' AND (u.phone_e164 = ? OR lower(u.email) = lower(?))").param(phone).param(email).query(Long.class).single() > 0) {
                throw ApiException.field(phone == null ? "email" : "phone", "This person already works here.");
            }
            // A new link replaces an older one, so a lost message cannot leave two open doors.
            jdbc.sql("UPDATE invitation SET revoked_at = now() WHERE accepted_at IS NULL AND revoked_at IS NULL AND (phone_e164 = ? OR email = lower(?))").param(phone).param(email).update();
            String token = Secrets.token();
            UUID id = UUID.randomUUID();
            jdbc.sql("INSERT INTO invitation (id, tenant_id, role_id, phone_e164, email, token_hash, expires_at, branch_ids) VALUES (?, ?, ?, ?, lower(?), ?, now() + interval '7 days', ?::uuid[])")
                    .param(id).param(actor.tenantId()).param(role.id()).param(phone).param(email).param(Secrets.sha256(token)).param(branches.stream().map(UUID::toString).toArray(String[]::new)).update();
            audit.write(jdbc, new AuditLog.Entry(actor.tenantId(), actor.userId(), By.MEMBER, "Invited an employee", "invitation", id, null, Map.of("role", role.name()), null));
            Invitation saved = jdbc.sql("SELECT i.id, i.role_id, r.name, i.phone_e164, i.email, i.expires_at FROM invitation i JOIN role r ON r.id = i.role_id WHERE i.id = ?").param(id).query(Team::invitation).single();
            return new Made(saved, token, jdbc.sql("SELECT name FROM tenant WHERE id = ?").param(actor.tenantId()).query(String.class).single());
        });
        Map<String, String> values = Map.of("restaurant", made.restaurant(), "link", messages.link("/invite", made.token()));
        if (email != null) {
            messages.email("member.invited", email, values);
        } else {
            messages.smsLink("member.invited", phone, values);
        }
        return made.invitation();
    }

    void revoke(Actor actor, UUID id) {
        transactions.in(actor.tenant(), () -> {
            if (jdbc.sql("UPDATE invitation SET revoked_at = now() WHERE id = ? AND accepted_at IS NULL AND revoked_at IS NULL").param(id).update() == 0) {
                throw ApiException.notFound();
            }
            audit.write(jdbc, new AuditLog.Entry(actor.tenantId(), actor.userId(), By.MEMBER, "Cancelled an invitation", "invitation", id, null, null, null));
            return null;
        });
    }

    List<Role> roles(Actor actor) {
        return transactions.in(actor.tenant(), () -> jdbc.sql(ROLE + " ORDER BY r.tenant_id IS NOT NULL, array_position(ARRAY['OWNER','ADMIN','MANAGER','CASHIER','WAITER','CHEF','DELIVERY'], r.code), r.name").query(Team::role).list());
    }

    Role saveRole(Actor actor, UUID id, String name, String homeScreen, boolean allBranches, List<String> permissions) {
        return transactions.in(actor.tenant(), () -> {
            within(actor, permissions, "You cannot give a permission you do not have.");
            UUID roleId = id == null ? UUID.randomUUID() : id;
            if (id == null) {
                String code = name.toUpperCase().replaceAll("[^A-Z0-9]+", "_");
                jdbc.sql("INSERT INTO role (id, tenant_id, code, name, home_screen, all_branches) VALUES (?, ?, ?, ?, ?, ?)").param(roleId).param(actor.tenantId())
                        .param(code.isBlank() || "_".equals(code) ? "ROLE_" + roleId.toString().substring(0, 8) : code).param(name).param(homeScreen).param(allBranches).update();
            } else {
                Role before = role(id);
                if (before.standard()) {
                    throw new ApiException(ErrorCode.FORBIDDEN, "Standard roles cannot be changed. Make your own instead.");
                }
                within(actor, before.permissions(), "You cannot change a role that can do more than you.");
                jdbc.sql("UPDATE role SET name = ?, home_screen = ?, all_branches = ? WHERE id = ?").param(name).param(homeScreen).param(allBranches).param(id).update();
                jdbc.sql("DELETE FROM role_permission WHERE role_id = ?").param(id).update();
            }
            Set.copyOf(permissions).forEach(p -> jdbc.sql("INSERT INTO role_permission (role_id, permission_code) VALUES (?, ?)").param(roleId).param(p).update());
            audit.write(jdbc, new AuditLog.Entry(actor.tenantId(), actor.userId(), By.MEMBER, id == null ? "Created a role" : "Changed a role", "role", roleId, null, Map.of("name", name, "permissions", permissions), null));
            return role(roleId);
        });
    }

    List<Permission> permissions() {
        return jdbc.sql("SELECT code, description FROM permission ORDER BY code").query(Permission.class).list();
    }

    private static void within(Actor actor, Collection<String> permissions, String refusal) {
        if (!actor.permissions().containsAll(permissions)) {
            throw new ApiException(ErrorCode.FORBIDDEN, refusal);
        }
    }

    private void checkBranches(Actor actor, Role role, List<UUID> branches) {
        if (!role.allBranches() && branches.isEmpty()) {
            throw ApiException.field("branchIds", "Choose at least one branch.");
        }
        long known = branches.isEmpty() ? 0 : jdbc.sql("SELECT count(*) FROM branch WHERE id = ANY(?::uuid[])").param(branches.stream().map(UUID::toString).toArray(String[]::new)).query(Long.class).single();
        if (known != Set.copyOf(branches).size() || !branches.stream().allMatch(actor::worksAt)) {
            throw ApiException.field("branchIds", "Choose from your own branches.");
        }
    }

    private Member find(Actor actor, UUID id) {
        return jdbc.sql(MEMBER + " AND m.id = ?").param(id).query((r, n) -> member(r, actor)).optional().orElseThrow(ApiException::notFound);
    }

    private Role role(UUID id) {
        return jdbc.sql(ROLE + " WHERE r.id = ?").param(id).query(Team::role).optional().orElseThrow(() -> ApiException.field("roleId", "Choose a role."));
    }

    private static Member member(ResultSet r, Actor actor) throws SQLException {
        return new Member(r.getObject(1, UUID.class), Objects.requireNonNullElse(r.getString(2), "No name yet"), r.getString(3), r.getString(4), r.getObject(5, UUID.class), r.getString(6),
                Arrays.asList((UUID[]) r.getArray(7).getArray()), r.getString(8), Arrays.asList((String[]) r.getArray(9).getArray()), Arrays.asList((String[]) r.getArray(10).getArray()),
                actor.userId().equals(r.getObject(11, UUID.class)), r.getInt(12));
    }

    private static Role role(ResultSet r, int n) throws SQLException {
        return new Role(r.getObject(1, UUID.class), r.getString(2), r.getString(3), r.getString(4), r.getBoolean(5), Arrays.asList((String[]) r.getArray(6).getArray()), r.getBoolean(7));
    }

    private static Invitation invitation(ResultSet r, int n) throws SQLException {
        return new Invitation(r.getObject(1, UUID.class), r.getObject(2, UUID.class), r.getString(3), r.getString(4), r.getString(5), r.getObject(6, OffsetDateTime.class).toInstant());
    }
}
