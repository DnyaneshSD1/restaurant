package com.platform.analytics;

import com.platform.common.database.TenantContext;
import com.platform.common.database.TenantTransactions;
import java.sql.Date;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Keeps the summary tables in step with orders. Every minute it finds the restaurant days whose orders changed and
 * works each day out again from scratch, so a late change (a cancellation, a refund, stock used when a dish is cooked)
 * corrects the figures instead of piling up. Running twice, or on two servers at once, gives the same rows.
 */
@Component
public class Rollups {
    private static final Logger log = LoggerFactory.getLogger(Rollups.class);
    private final JdbcClient jdbc;
    private final TenantTransactions transactions;

    Rollups(JdbcClient jdbc, TenantTransactions transactions) {
        this.jdbc = jdbc;
        this.transactions = transactions;
    }

    private record Changed(UUID tenantId, LocalDate day) {}

    @Scheduled(fixedDelayString = "${platform.analytics.rollup-ms:60000}", initialDelayString = "${platform.analytics.rollup-ms:60000}")
    public void catchUp() {
        OffsetDateTime until = jdbc.sql("SELECT now()").query(OffsetDateTime.class).single();
        // Looking back ten minutes picks up orders whose transaction committed after the last run read past them.
        List<Changed> days = jdbc.sql("SELECT tenant_id, day FROM rollup_days_changed((SELECT read_until - interval '10 minutes' FROM rollup_state), ?)")
                .param(until).query(Changed.class).list();
        boolean all = true;
        for (Changed c : days) {
            try {
                refresh(c.tenantId(), c.day());
            } catch (RuntimeException e) {
                log.warn("Summary for one restaurant day failed and will be tried on the next run", e);
                all = false; // the mark stays put, so this day comes round again
            }
        }
        if (all) {
            jdbc.sql("UPDATE rollup_state SET read_until = greatest(read_until, ?)").param(until).update();
        }
    }

    /** Works out one restaurant's India day again: sales by hour and dishes by day. */
    public void refresh(UUID tenantId, LocalDate day) {
        Period p = new Period(day, day);
        transactions.in(new TenantContext(tenantId, null), () -> {
            jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(current_tenant()::text || ?, 0))").param(day.toString()).query().singleRow();
            jdbc.sql("DELETE FROM sales_hourly WHERE tenant_id = current_tenant() AND hour >= ? AND hour < ?").param(p.start()).param(p.end()).update();
            jdbc.sql("""
                    INSERT INTO sales_hourly (tenant_id, branch_id, hour, orders, cancelled, gross_paise, discount_paise, tax_paise, delivery_paise, app_orders)
                    SELECT tenant_id, branch_id, date_trunc('hour', created_at AT TIME ZONE 'Asia/Kolkata') AT TIME ZONE 'Asia/Kolkata',
                           count(*) FILTER (WHERE status NOT IN ('CANCELLED','REJECTED','REFUNDED')),
                           count(*) FILTER (WHERE status IN ('CANCELLED','REJECTED')),
                           coalesce(sum(subtotal_paise) FILTER (WHERE status NOT IN ('CANCELLED','REJECTED','REFUNDED')), 0),
                           coalesce(sum(discount_paise) FILTER (WHERE status NOT IN ('CANCELLED','REJECTED','REFUNDED')), 0),
                           coalesce(sum(tax_paise) FILTER (WHERE status NOT IN ('CANCELLED','REJECTED','REFUNDED')), 0),
                           coalesce(sum(delivery_paise) FILTER (WHERE status NOT IN ('CANCELLED','REJECTED','REFUNDED')), 0),
                           count(*) FILTER (WHERE status NOT IN ('CANCELLED','REJECTED','REFUNDED') AND source IN ('ZOMATO','SWIGGY','OTHER_PARTNER'))
                      FROM orders WHERE tenant_id = current_tenant() AND created_at >= ? AND created_at < ? GROUP BY 1, 2, 3""")
                    .param(p.start()).param(p.end()).update();
            jdbc.sql("DELETE FROM item_daily WHERE tenant_id = current_tenant() AND day = ?").param(Date.valueOf(day)).update();
            // A dish's cost is what the stock ledger says its plates used (consumed less reversed), at the cost stock had then.
            jdbc.sql("""
                    INSERT INTO item_daily (tenant_id, branch_id, menu_item_id, day, quantity, revenue_paise, ingredient_cost_paise, costed_quantity, orders)
                    SELECT o.tenant_id, o.branch_id, i.menu_item_id, ?, sum(i.quantity), sum(coalesce(i.line_paise, i.unit_paise * i.quantity)),
                           round(sum(c.cost)), coalesce(sum(i.quantity) FILTER (WHERE c.cost IS NOT NULL), 0), count(DISTINCT o.id)
                      FROM order_item i JOIN orders o ON o.tenant_id = i.tenant_id AND o.id = i.order_id
                      LEFT JOIN LATERAL (SELECT sum(-m.quantity * coalesce(m.unit_cost_paise, 0)) AS cost FROM stock_movement m
                                          WHERE m.tenant_id = i.tenant_id AND m.source_type = 'ORDER_ITEM' AND m.source_id = i.id AND m.kind IN ('CONSUME','REVERSE')) c ON true
                     WHERE o.tenant_id = current_tenant() AND o.created_at >= ? AND o.created_at < ?
                       AND o.status NOT IN ('CANCELLED','REJECTED','REFUNDED') AND i.prep <> 'CANCELLED'
                     GROUP BY o.tenant_id, o.branch_id, i.menu_item_id""")
                    .param(Date.valueOf(day)).param(p.start()).param(p.end()).update();
            return null;
        });
    }

    /** When the summary tables last caught up, or null before the first run. */
    public OffsetDateTime asOf() {
        return jdbc.sql("SELECT CASE WHEN read_until = '-infinity' THEN NULL ELSE read_until END FROM rollup_state").query(OffsetDateTime.class).optional().orElse(null);
    }
}
