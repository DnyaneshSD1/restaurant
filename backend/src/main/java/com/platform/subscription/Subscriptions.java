package com.platform.subscription;

import com.platform.common.audit.AuditLog;
import com.platform.common.database.PlatformDatabase;
import com.platform.common.events.Outbox;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** Trials and expiry. Payment, plan changes and renewal arrive in Phase 6. */
@Service
public class Subscriptions {
    private static final Logger log = LoggerFactory.getLogger(Subscriptions.class);

    private record Change(UUID tenantId, String status) {}

    private final PlatformDatabase platform;
    private final Outbox outbox;
    private final AuditLog audit;

    Subscriptions(PlatformDatabase platform, Outbox outbox, AuditLog audit) {
        this.platform = platform;
        this.outbox = outbox;
        this.audit = audit;
    }

    public void startTrial(JdbcClient jdbc, UUID tenantId, String plan, String cycle) {
        jdbc.sql("""
                INSERT INTO subscription (tenant_id, plan_code, cycle, status, period_start, period_end)
                SELECT ?, ?, ?, 'TRIAL', now(), now() + make_interval(days => greatest((value #>> '{}')::int, 1)) FROM platform_setting WHERE key = 'subscription.trial_days'""")
                .param(tenantId).param(plan).param(cycle).update();
    }

    /** Opening a branch starts its charge and closing it ends it. One plan covers every branch. */
    public void setBilled(JdbcClient jdbc, UUID tenantId, UUID branchId, boolean billed) {
        if (billed) {
            jdbc.sql("""
                    INSERT INTO subscription_branch (tenant_id, subscription_id, branch_id)
                    SELECT tenant_id, id, ? FROM subscription WHERE tenant_id = ? AND status <> 'CANCELLED'
                    ON CONFLICT (tenant_id, branch_id) WHERE removed_at IS NULL DO NOTHING""").param(branchId).param(tenantId).update();
        } else {
            jdbc.sql("UPDATE subscription_branch SET removed_at = now() WHERE tenant_id = ? AND branch_id = ? AND removed_at IS NULL").param(tenantId).param(branchId).update();
        }
    }

    @Scheduled(fixedDelayString = "${platform.subscription.check-ms:300000}", initialDelayString = "${platform.subscription.check-ms:300000}")
    void onSchedule() {
        try {
            int changed = applyTime();
            if (changed > 0) {
                log.info("{} subscriptions moved to grace or expired", changed);
            }
        } catch (RuntimeException e) {
            log.error("Could not check subscriptions; trying again later", e);
        }
    }

    /** Safe to run on several nodes: each row is claimed by the update that changes it. */
    int applyTime() {
        return platform.in(jdbc -> {
            List<Change> expired = jdbc.sql("UPDATE subscription SET status = 'EXPIRED' WHERE status = 'GRACE' AND grace_until <= now() RETURNING tenant_id, status").query(Change.class).list();
            List<Change> grace = jdbc.sql("""
                    UPDATE subscription SET status = 'GRACE', grace_until = period_end + make_interval(days => (SELECT (value #>> '{}')::int FROM platform_setting WHERE key = 'subscription.grace_days'))
                     WHERE status IN ('TRIAL','ACTIVE') AND period_end <= now() RETURNING tenant_id, status""").query(Change.class).list();
            for (List<Change> changes : List.of(expired, grace)) {
                for (Change c : changes) {
                    outbox.publish(jdbc, "subscription.events", "EntitlementsChanged", c.tenantId(), c.tenantId(), Map.of("status", c.status()));
                    audit.write(jdbc, new AuditLog.Entry(c.tenantId(), null, AuditLog.By.SYSTEM, "Subscription moved to " + c.status().toLowerCase(), "subscription", c.tenantId(), null, Map.of("status", c.status()), null));
                }
            }
            return expired.size() + grace.size();
        });
    }
}
