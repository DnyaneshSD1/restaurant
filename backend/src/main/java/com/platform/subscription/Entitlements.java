package com.platform.subscription;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.platform.common.database.TenantContext;
import com.platform.common.database.TenantTransactions;
import com.platform.common.web.ApiException;
import com.platform.common.web.ErrorCode;
import java.util.List;
import java.util.UUID;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * The one place that answers "may this restaurant use this?". Reads the database each time: the query is
 * a few indexed rows, and a cached answer could keep serving a feature that was just taken away.
 */
@Service
public class Entitlements {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Feature(String feature, boolean included, Integer monthlyLimit, Integer usedThisMonth, String lowestPlan) {}

    public record All(String subscriptionStatus, String plan, List<Feature> features) {}

    private record Answer(String name, String status, boolean included, String lowestPlan) {}

    private static final Map<String, String> PLAN_NAMES = Map.of("BASIC", "Basic", "PRO", "Pro", "ELITE", "Elite", "ELITE_PLUS", "Elite Plus");
    private final JdbcClient jdbc;
    private final TenantTransactions transactions;

    Entitlements(JdbcClient jdbc, TenantTransactions transactions) {
        this.jdbc = jdbc;
        this.transactions = transactions;
    }

    /** @param changes false for reading, which stays possible after expiry so nobody loses their own records */
    public void require(TenantContext tenant, String feature, boolean changes) {
        Answer answer = transactions.in(tenant, () -> jdbc.sql("""
                SELECT f.name, e.subscription_status AS status, e.included, e.lowest_plan FROM tenant_entitlement e JOIN feature f ON f.code = e.feature_code
                 WHERE e.tenant_id = ? AND e.feature_code = ?""").param(tenant.tenantId()).param(feature).query(Answer.class).optional())
                .orElseThrow(() -> new ApiException(ErrorCode.SUBSCRIPTION_EXPIRED, "This restaurant has no subscription yet."));
        if (!answer.included()) {
            throw ApiException.needsPlan(answer.name() + " needs the " + PLAN_NAMES.getOrDefault(answer.lowestPlan(), answer.lowestPlan()) + " plan.", answer.lowestPlan());
        }
        if (changes && "EXPIRED".equals(answer.status())) {
            throw new ApiException(ErrorCode.SUBSCRIPTION_EXPIRED, "The subscription has expired. Renew it to continue.");
        }
    }

    /** For work that happens by itself, such as stock following an order: true when the plan includes the feature. */
    public boolean includes(JdbcClient connection, UUID tenantId, String feature) {
        return connection.sql("SELECT coalesce(bool_or(included), false) FROM tenant_entitlement WHERE tenant_id = ? AND feature_code = ?").param(tenantId).param(feature).query(Boolean.class).single();
    }

    /**
     * Counts one use of a metered feature, such as a question to an AI model, inside the caller's transaction.
     * Refuses once this month's allowance is used; a refusal changes nothing.
     */
    public int consume(JdbcClient connection, UUID tenantId, String feature) {
        Integer limit = connection.sql("SELECT monthly_limit FROM tenant_entitlement WHERE tenant_id = ? AND feature_code = ? AND included").param(tenantId).param(feature)
                .query(Integer.class).optional().orElse(null);
        connection.sql("INSERT INTO usage_counter (tenant_id, feature_code, month, used) VALUES (?, ?, date_trunc('month', now())::date, 0) ON CONFLICT DO NOTHING")
                .param(tenantId).param(feature).update();
        return connection.sql("UPDATE usage_counter SET used = used + 1 WHERE tenant_id = ? AND feature_code = ? AND month = date_trunc('month', now())::date AND (?::int IS NULL OR used < ?::int) RETURNING used")
                .param(tenantId).param(feature).param(limit).param(limit).query(Integer.class).optional()
                .orElseThrow(() -> new ApiException(ErrorCode.USAGE_LIMIT_REACHED, "This month's allowance is used up. It starts again on the 1st."));
    }

    /** Uses left this month, or null when the feature has no limit. */
    public Integer left(JdbcClient connection, UUID tenantId, String feature) {
        return connection.sql("""
                SELECT e.monthly_limit - coalesce(u.used, 0) FROM tenant_entitlement e
                  LEFT JOIN usage_counter u ON u.tenant_id = e.tenant_id AND u.feature_code = e.feature_code AND u.month = date_trunc('month', now())::date
                 WHERE e.tenant_id = ? AND e.feature_code = ?""").param(tenantId).param(feature).query(Integer.class).optional().orElse(null);
    }

    public All all(JdbcClient connection, TenantContext tenant) {
        List<Feature> features = connection.sql("""
                SELECT e.feature_code AS feature, e.included, e.monthly_limit, CASE WHEN e.monthly_limit IS NOT NULL THEN coalesce(u.used, 0) END AS used_this_month, e.lowest_plan
                  FROM tenant_entitlement e LEFT JOIN usage_counter u ON u.tenant_id = e.tenant_id AND u.feature_code = e.feature_code AND u.month = date_trunc('month', now())::date
                 WHERE e.tenant_id = ? ORDER BY e.feature_code""").param(tenant.tenantId()).query(Feature.class).list();
        return connection.sql("SELECT status, plan_code FROM subscription WHERE tenant_id = ? AND status <> 'CANCELLED'").param(tenant.tenantId())
                .query((r, n) -> new All(r.getString(1), r.getString(2), features)).optional()
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "Your subscription starts when the restaurant is approved."));
    }
}
