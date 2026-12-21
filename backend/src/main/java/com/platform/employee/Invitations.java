package com.platform.employee;

import com.platform.authentication.Client;
import com.platform.authentication.Passwords;
import com.platform.authentication.Proof;
import com.platform.authentication.SignInResult;
import com.platform.authentication.SignIns;
import com.platform.authentication.Sessions;
import com.platform.common.audit.AuditLog;
import com.platform.common.database.TenantContext;
import com.platform.common.database.TenantTransactions;
import com.platform.common.security.Secrets;
import com.platform.common.web.ApiException;
import com.platform.common.web.ErrorCode;
import com.platform.user.UserAccount;
import com.platform.user.Users;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** A single-use link through which a person joins a restaurant and sets their own password. */
@Service
public class Invitations {
    private record Target(UUID tenantId, UUID invitationId) {}

    private record Invitation(UUID roleId, String phone, String email, UUID[] branchIds) {}

    private final JdbcClient jdbc;
    private final TenantTransactions transactions;
    private final Users users;
    private final Passwords passwords;
    private final SignIns signIns;
    private final Sessions sessions;
    private final AuditLog audit;

    Invitations(JdbcClient jdbc, TenantTransactions transactions, Users users, Passwords passwords, SignIns signIns, Sessions sessions, AuditLog audit) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.users = users;
        this.passwords = passwords;
        this.signIns = signIns;
        this.sessions = sessions;
        this.audit = audit;
    }

    /** Returns the token for the link. Only its fingerprint is stored. */
    public String inviteOwner(JdbcClient connection, UUID tenantId, String email) {
        String token = Secrets.token();
        connection.sql("""
                INSERT INTO invitation (tenant_id, role_id, email, token_hash, expires_at)
                SELECT ?, id, lower(?), ?, now() + interval '7 days' FROM role WHERE code = 'OWNER' AND tenant_id IS NULL""")
                .param(tenantId).param(email).param(Secrets.sha256(token)).update();
        return token;
    }

    SignInResult accept(String token, String fullName, String password, Client client) {
        Target target = jdbc.sql("SELECT tenant_id, invitation_id FROM resolve_invitation(?)").param(Secrets.sha256(token)).query(Target.class).optional()
                .orElseThrow(Invitations::used);
        UserAccount user = transactions.in(new TenantContext(target.tenantId(), null), () -> {
            // Claimed first, so two clicks cannot both succeed. A refused password rolls this back.
            Invitation invitation = jdbc.sql("UPDATE invitation SET accepted_at = now() WHERE id = ? AND accepted_at IS NULL AND revoked_at IS NULL RETURNING role_id, phone_e164, email, branch_ids")
                    .param(target.invitationId()).query((r, n) -> new Invitation(r.getObject(1, UUID.class), r.getString(2), r.getString(3), (UUID[]) r.getArray(4).getArray())).optional().orElseThrow(Invitations::used);
            UserAccount person = invitation.email() != null ? users.findOrCreateByVerifiedEmail(invitation.email(), fullName.strip())
                    : users.findOrCreateByVerifiedPhone(invitation.phone());
            if (person.fullName() == null) {
                users.update(person.id(), fullName.strip(), null);
            }
            passwords.set(person.id(), "password", password);
            jdbc.sql("""
                    INSERT INTO membership (tenant_id, user_id, role_id) VALUES (:tenant, :user, :role)
                    ON CONFLICT (tenant_id, user_id) DO UPDATE SET role_id = EXCLUDED.role_id, status = 'ACTIVE'""")
                    .param("tenant", target.tenantId()).param("user", person.id()).param("role", invitation.roleId()).update();
            jdbc.sql("DELETE FROM membership_branch WHERE membership_id = (SELECT id FROM membership WHERE tenant_id = ? AND user_id = ?)").param(target.tenantId()).param(person.id()).update();
            jdbc.sql("INSERT INTO membership_branch (tenant_id, membership_id, branch_id) SELECT m.tenant_id, m.id, unnest(?::uuid[]) FROM membership m WHERE m.tenant_id = ? AND m.user_id = ?")
                    .param(Arrays.stream(invitation.branchIds()).map(UUID::toString).toArray(String[]::new)).param(target.tenantId()).param(person.id()).update();
            audit.write(jdbc, new AuditLog.Entry(target.tenantId(), person.id(), AuditLog.By.MEMBER, "Accepted an invitation", "invitation", target.invitationId(), null, Map.of("user", person.id()), null));
            return users.find(person.id()).orElseThrow();
        });
        sessions.endAll(user.id(), "PASSWORD_CHANGED");
        return signIns.proceed(user, user.email() != null ? Proof.PASSWORD : Proof.STAFF_PASSWORD, client);
    }

    private static ApiException used() {
        return new ApiException(ErrorCode.CONFLICT, "This invitation has expired or was already used. Ask for a new one.");
    }
}
