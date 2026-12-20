package com.platform.onboarding;

import com.platform.authentication.PasswordResets;
import com.platform.common.audit.AuditLog;
import com.platform.common.audit.AuditLog.By;
import com.platform.common.database.PlatformDatabase;
import com.platform.common.database.TenantContext;
import com.platform.common.database.TenantTransactions;
import com.platform.common.events.Outbox;
import com.platform.common.security.Actor;
import com.platform.common.web.ApiException;
import com.platform.common.web.ApiResponse;
import com.platform.common.web.Cursor;
import com.platform.common.web.ErrorCode;
import com.platform.employee.Invitations;
import com.platform.employee.Memberships;
import com.platform.notification.Messages;
import com.platform.restaurant.Branches;
import com.platform.subscription.Subscriptions;
import com.platform.tenant.Tenants;
import com.platform.user.UserAccount;
import com.platform.user.Users;
import java.sql.Timestamp;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/** The two ways a restaurant joins: the owner registers and is approved, or Super Admin creates it and invites the owner. */
@Service
class Onboarding {
    private final JdbcClient jdbc;
    private final TenantTransactions transactions;
    private final PlatformDatabase platform;
    private final Tenants tenants;
    private final Branches branches;
    private final Memberships memberships;
    private final Invitations invitations;
    private final Subscriptions subscriptions;
    private final Users users;
    private final PasswordResets resets;
    private final Messages messages;
    private final Outbox outbox;
    private final AuditLog audit;
    private final ObjectMapper json;

    Onboarding(JdbcClient jdbc, TenantTransactions transactions, PlatformDatabase platform, Tenants tenants, Branches branches, Memberships memberships, Invitations invitations,
               Subscriptions subscriptions, Users users, PasswordResets resets, Messages messages, Outbox outbox, AuditLog audit, ObjectMapper json) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.platform = platform;
        this.tenants = tenants;
        this.branches = branches;
        this.memberships = memberships;
        this.invitations = invitations;
        this.subscriptions = subscriptions;
        this.users = users;
        this.resets = resets;
        this.messages = messages;
        this.outbox = outbox;
        this.audit = audit;
        this.json = json;
    }

    OnboardingCase register(Actor actor, Registration r) {
        UserAccount person = users.find(actor.userId()).orElseThrow();
        if (person.phone() == null || !person.phone().equals(r.ownerPhone())) {
            throw ApiException.field("ownerPhone", "Use the mobile number you signed in with.");
        }
        users.findByEmail(r.ownerEmail()).filter(u -> !u.id().equals(person.id())).ifPresent(u -> {
            throw ApiException.field("ownerEmail", "This email belongs to another account.");
        });
        UUID tenantId = UUID.randomUUID();
        // Pretend nothing is known about the tenant yet: this runs under its own new identity.
        OnboardingCase made = transactions.in(new TenantContext(tenantId, person.id()), () -> {
            long open = jdbc.sql("SELECT count(*) FROM onboarding_case WHERE applicant_user_id = ? AND status = 'SUBMITTED'").param(person.id()).query(Long.class).single();
            if (open >= 3) {
                throw new ApiException(ErrorCode.CONFLICT, "You already have three registrations waiting for approval.");
            }
            tenants.create(jdbc, tenantId, r.restaurantName().strip(), r.address().city(), r.cuisines());
            UUID id = saveCase(jdbc, tenantId, r, "SELF_SERVICE", "SUBMITTED", person.id(), null);
            branches.createFirst(jdbc, tenantId, r.restaurantName().strip(), place(r), r.gstin(), r.fssaiLicence());
            memberships.addOwner(jdbc, tenantId, person.id());
            users.completeProfile(person.id(), r.ownerName().strip(), r.ownerEmail());
            audit.write(jdbc, new AuditLog.Entry(tenantId, person.id(), By.MEMBER, "Registered the restaurant", "onboarding_case", id, null, Map.of("plan", r.plan()), null));
            return jdbc.sql(OnboardingCase.SELECT + " WHERE c.id = ?").param(id).query(OnboardingCase::row).single();
        });
        boolean needsApproval = jdbc.sql("SELECT value = 'true'::jsonb FROM platform_setting WHERE key = 'onboarding.needs_approval'").query(Boolean.class).single();
        return needsApproval ? made : decide(made.id(), true, null, null);
    }

    OnboardingCase find(Actor actor, UUID id) {
        return transactions.in(actor.self(), () -> jdbc.sql(OnboardingCase.SELECT + " WHERE c.id = ?").param(id).query(OnboardingCase::row).optional()).orElseThrow(ApiException::notFound);
    }

    ApiResponse<List<OnboardingCase>> list(String status, Cursor after, int limit) {
        List<OnboardingCase> rows = platform.in(db -> db.sql(OnboardingCase.SELECT + "\n" + """
                WHERE (:status::text IS NULL OR c.status = :status) AND (c.created_at, c.id) > (:at, :id) ORDER BY c.created_at, c.id LIMIT :limit""")
                .param("status", status).param("at", Timestamp.from(after.at())).param("id", after.id()).param("limit", limit + 1).query(OnboardingCase::row).list());
        return Cursor.page(rows, limit, c -> new Cursor(c.createdAt(), c.id()));
    }

    /** @param adminId null when the platform approves by itself */
    OnboardingCase decide(UUID id, boolean approve, String reason, UUID adminId) {
        OnboardingCase decided = platform.in(db -> {
            int changed = db.sql("UPDATE onboarding_case SET status = :status, reason = :reason, decided_by = :by::uuid, decided_at = now() WHERE id = :id AND status = 'SUBMITTED'")
                    .param("status", approve ? "APPROVED" : "REJECTED").param("reason", reason).param("by", adminId).param("id", id).update();
            OnboardingCase c = db.sql(OnboardingCase.SELECT + " WHERE c.id = ?").param(id).query(OnboardingCase::row).optional().orElseThrow(ApiException::notFound);
            if (changed == 0) {
                throw new ApiException(ErrorCode.CONFLICT, "This registration was already decided.");
            }
            tenants.changeStatus(db, c.tenantId(), approve ? Tenants.Status.ACTIVE : Tenants.Status.REJECTED);
            if (approve) {
                startTrading(db, c.tenantId(), c.plan(), db.sql("SELECT cycle FROM onboarding_case WHERE id = ?").param(id).query(String.class).single());
            }
            audit.write(db, new AuditLog.Entry(c.tenantId(), adminId, adminId == null ? By.SYSTEM : By.PLATFORM_ADMIN, approve ? "Approved the registration" : "Rejected the registration",
                    "onboarding_case", id, null, null, reason == null ? "Approved" : reason));
            return c;
        });
        messages.email(approve ? "registration.approved" : "registration.rejected", decided.ownerEmail(),
                Map.of("restaurant", decided.restaurantName(), "reason", reason == null ? "" : reason));
        if (approve) {
            // Registration proved the phone only. This link proves the email and sets the password for it.
            users.findByEmail(decided.ownerEmail()).filter(u -> !u.emailVerified()).ifPresent(resets::send);
        }
        return decided;
    }

    OnboardingCase create(Registration r, UUID adminId) {
        UUID tenantId = UUID.randomUUID();
        record Made(OnboardingCase c, String token) {}
        Made made = platform.in(db -> {
            tenants.create(db, tenantId, r.restaurantName().strip(), r.address().city(), r.cuisines());
            UUID id = saveCase(db, tenantId, r, "SUPER_ADMIN", "APPROVED", null, adminId);
            tenants.changeStatus(db, tenantId, Tenants.Status.ACTIVE);
            branches.createFirst(db, tenantId, r.restaurantName().strip(), place(r), r.gstin(), r.fssaiLicence());
            startTrading(db, tenantId, r.plan(), r.cycle());
            String token = invitations.inviteOwner(db, tenantId, r.ownerEmail());
            audit.write(db, new AuditLog.Entry(tenantId, adminId, By.PLATFORM_ADMIN, "Created the restaurant", "tenant", tenantId, null, Map.of("plan", r.plan()), "Created by Super Admin"));
            return new Made(db.sql(OnboardingCase.SELECT + " WHERE c.id = ?").param(id).query(OnboardingCase::row).single(), token);
        });
        messages.email("member.invited", r.ownerEmail(), Map.of("restaurant", r.restaurantName(), "link", messages.link("/invite", made.token())));
        return made.c();
    }

    private void startTrading(JdbcClient db, UUID tenantId, String plan, String cycle) {
        subscriptions.startTrial(db, tenantId, plan, cycle);
        outbox.publish(db, "tenant.events", "TenantActivated", tenantId, tenantId, Map.of("plan", plan));
    }

    private UUID saveCase(JdbcClient db, UUID tenantId, Registration r, String method, String status, UUID applicant, UUID admin) {
        UUID id = UUID.randomUUID();
        db.sql("""
                INSERT INTO onboarding_case (id, tenant_id, method, owner_name, owner_email, owner_phone, address, gstin, fssai_licence, status, applicant_user_id, plan_code, cycle, decided_by, decided_at)
                VALUES (:id, :tenant, :method, :name, :email, :phone, :address::jsonb, :gstin, :fssai, :status, :applicant::uuid, :plan, :cycle, :admin::uuid, CASE WHEN :status = 'SUBMITTED' THEN NULL ELSE now() END)""")
                .param("id", id).param("tenant", tenantId).param("method", method).param("name", r.ownerName().strip()).param("email", r.ownerEmail().toLowerCase(Locale.ROOT))
                .param("phone", r.ownerPhone()).param("address", json.writeValueAsString(r.address())).param("gstin", r.gstin()).param("fssai", r.fssaiLicence())
                .param("status", status).param("applicant", applicant).param("plan", r.plan()).param("cycle", r.cycle()).param("admin", admin).update();
        return id;
    }

    private static Branches.Place place(Registration r) {
        return new Branches.Place(r.address().line1(), r.address().line2(), r.address().city(), r.address().stateCode(), r.address().pinCode());
    }
}
