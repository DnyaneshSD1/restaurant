package com.platform.subscription;

import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Trials, which branches are charged, and the clock that renews, warns and expires. */
@Service
public class Subscriptions {
    private static final Logger log = LoggerFactory.getLogger(Subscriptions.class);

    private final PlatformBilling billing;

    Subscriptions(PlatformBilling billing) {
        this.billing = billing;
    }

    public void startTrial(JdbcClient jdbc, UUID tenantId, String plan, String cycle) {
        jdbc.sql("""
                INSERT INTO subscription (tenant_id, plan_code, cycle, status, period_start, period_end)
                SELECT ?, ?, ?, 'TRIAL', now(), now() + make_interval(days => greatest((value #>> '{}')::int, 1)) FROM platform_setting WHERE key = 'subscription.trial_days'""")
                .param(tenantId).param(plan).param(cycle).update();
    }

    /**
     * Opening a branch starts its charge and closing it ends it. Called inside the restaurant's transaction; the charge
     * for the rest of the term is worked out once that commits, through the platform connection.
     */
    public void setBilled(JdbcClient jdbc, UUID tenantId, UUID branchId, boolean billed) {
        int changed;
        if (billed) {
            changed = jdbc.sql("""
                    INSERT INTO subscription_branch (tenant_id, subscription_id, branch_id)
                    SELECT tenant_id, id, ? FROM subscription WHERE tenant_id = ? AND status <> 'CANCELLED'
                    ON CONFLICT (tenant_id, branch_id) WHERE removed_at IS NULL DO NOTHING""").param(branchId).param(tenantId).update();
        } else {
            changed = jdbc.sql("UPDATE subscription_branch SET removed_at = now() WHERE tenant_id = ? AND branch_id = ? AND removed_at IS NULL").param(tenantId).param(branchId).update();
        }
        if (changed > 0 && TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    try {
                        billing.refresh(tenantId);
                    } catch (RuntimeException e) {
                        log.warn("Could not update the charges for {} now; the clock will: {}", tenantId, e.toString());
                    }
                }
            });
        }
    }

    @Scheduled(fixedDelayString = "${platform.subscription.check-ms:300000}", initialDelayString = "${platform.subscription.check-ms:300000}")
    void onSchedule() {
        try {
            int changed = applyTime();
            if (changed > 0) {
                log.info("{} subscriptions changed status", changed);
            }
        } catch (RuntimeException e) {
            log.error("Could not check subscriptions; trying again later", e);
        }
    }

    /** Safe to run on several nodes: each subscription is claimed by the transaction that changes it. */
    public int applyTime() {
        return billing.applyTime();
    }
}
