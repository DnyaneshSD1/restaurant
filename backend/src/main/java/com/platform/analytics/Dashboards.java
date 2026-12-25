package com.platform.analytics;

import com.platform.analytics.AnalyticsData.BranchLine;
import com.platform.analytics.AnalyticsData.Compare;
import com.platform.analytics.AnalyticsData.Dashboard;
import com.platform.analytics.AnalyticsData.ItemSales;
import com.platform.analytics.AnalyticsData.LowStock;
import com.platform.analytics.AnalyticsData.PaymentLine;
import com.platform.analytics.AnalyticsData.Point;
import com.platform.analytics.AnalyticsData.StaffLine;
import com.platform.common.database.TenantTransactions;
import com.platform.common.security.Actor;
import com.platform.subscription.Entitlements;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * The dashboard reads live orders, so a sale shows the moment it is placed. It covers at most a month;
 * longer views are reports, which read the summary tables.
 */
@Service
class Dashboards {
    static final int MAX_DAYS = 31;
    /** Orders that still count as sales. */
    static final String LIVE = "o.status NOT IN ('CANCELLED','REJECTED','REFUNDED')";
    private final JdbcClient jdbc;
    private final TenantTransactions transactions;
    private final Entitlements entitlements;
    private final Clock clock;

    Dashboards(JdbcClient jdbc, TenantTransactions transactions, Entitlements entitlements, Clock clock) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.entitlements = entitlements;
        this.clock = clock;
    }

    private record Totals(long orders, long pending, long completed, long cancelled, long live, long sales, long net) {
        long average() {
            return live == 0 ? 0 : Math.round((double) sales / live);
        }
    }

    Dashboard dashboard(Actor actor, LocalDate from, LocalDate to, UUID branchId) {
        Period period = Period.of(from, to, MAX_DAYS, clock);
        Scope scope = Scope.of(actor, branchId);
        UUID tenant = actor.tenantId();
        return transactions.in(actor.tenant(), () -> {
            List<String> locked = new ArrayList<>();
            boolean stock = feature(tenant, "inventory.alerts", locked);
            boolean branches = feature(tenant, "analytics.branch", locked);
            boolean staff = feature(tenant, "analytics.staff", locked);
            Totals now = totals(period, scope);
            Totals before = totals(period.previous(), scope);
            boolean hourly = period.days() == 1;
            Settled settled = settled(period, scope);
            return new Dashboard(period.from(), period.to(), branchId, now.sales(), now.net(), settled.paid(), settled.bills(), now.orders(), now.pending(), now.completed(), now.cancelled(), now.average(),
                    new Compare(period.previous().from(), period.previous().to(), before.sales(), before.live(), before.average()),
                    hourly ? "HOUR" : "DAY", trend(period, scope, hourly), bestSellers(period, scope), payments(period, scope),
                    stock ? lowStock(scope) : null, branches ? branches(period, scope) : null, staff ? staff(period, scope) : null, List.copyOf(locked), clock.instant());
        });
    }

    private boolean feature(UUID tenant, String code, List<String> locked) {
        boolean has = entitlements.includes(jdbc, tenant, code);
        if (!has) {
            locked.add(code);
        }
        return has;
    }

    private JdbcClient.StatementSpec sql(String text, Period p, Scope scope) {
        return scope.bind(jdbc.sql(text)).param("start", p.start()).param("end", p.end());
    }

    private Totals totals(Period p, Scope scope) {
        return sql("""
                SELECT count(*) AS orders,
                       count(*) FILTER (WHERE o.status NOT IN ('COMPLETED','CANCELLED','REJECTED','REFUNDED','DELIVERED')) AS pending,
                       count(*) FILTER (WHERE o.status IN ('COMPLETED','DELIVERED')) AS completed,
                       count(*) FILTER (WHERE o.status IN ('CANCELLED','REJECTED')) AS cancelled,
                       count(*) FILTER (WHERE %1$s) AS live,
                       coalesce(sum(o.total_paise) FILTER (WHERE %1$s), 0) AS sales,
                       coalesce(sum(o.subtotal_paise - o.discount_paise) FILTER (WHERE %1$s), 0) AS net
                  FROM orders o WHERE o.tenant_id = current_tenant() AND o.created_at >= :start AND o.created_at < :end AND""".formatted(LIVE) + scope.on("o.branch_id"), p, scope)
                .query(Totals.class).single();
    }

    private record Settled(long paid, long bills) {}

    /** Bills settled in the period, after bill discounts and however they were paid (including marked paid at the counter). */
    private Settled settled(Period p, Scope scope) {
        return sql("SELECT coalesce(sum(b.total_paise), 0) AS paid, count(*) AS bills FROM bill b WHERE b.tenant_id = current_tenant() AND b.status = 'SETTLED'"
                + " AND b.settled_at >= :start AND b.settled_at < :end AND" + scope.on("b.branch_id"), p, scope).query(Settled.class).single();
    }

    /** Every hour of one day, or every day of a longer period, with zeros where nothing sold, so a chart has no gaps. */
    private List<Point> trend(Period p, Scope scope, boolean hourly) {
        String step = hourly ? "hour" : "day";
        return sql("""
                SELECT s.at, count(o.id) AS orders, coalesce(sum(o.total_paise), 0) AS sales
                  FROM generate_series(:start::timestamptz AT TIME ZONE 'Asia/Kolkata', :end::timestamptz AT TIME ZONE 'Asia/Kolkata' - interval '1 %1$s', interval '1 %1$s') AS g(local)
                 CROSS JOIN LATERAL (SELECT g.local AT TIME ZONE 'Asia/Kolkata' AS at) s
                  LEFT JOIN orders o ON o.tenant_id = current_tenant() AND o.created_at >= s.at AND o.created_at < s.at + interval '1 %1$s' AND %2$s AND""".formatted(step, LIVE)
                + scope.on("o.branch_id") + " GROUP BY s.at ORDER BY s.at", p, scope)
                .query((r, n) -> new Point(r.getObject(1, OffsetDateTime.class).toInstant(), r.getLong(2), r.getLong(3))).list();
    }

    private List<ItemSales> bestSellers(Period p, Scope scope) {
        return sql("""
                SELECT i.menu_item_id, min(i.name), sum(i.quantity), sum(coalesce(i.line_paise, i.unit_paise * i.quantity))
                  FROM order_item i JOIN orders o ON o.tenant_id = i.tenant_id AND o.id = i.order_id
                 WHERE o.tenant_id = current_tenant() AND o.created_at >= :start AND o.created_at < :end AND i.prep <> 'CANCELLED' AND""" + " " + LIVE + " AND" + scope.on("o.branch_id")
                + " GROUP BY i.menu_item_id ORDER BY sum(i.quantity) DESC, min(i.name) LIMIT 5", p, scope)
                .query((r, n) -> new ItemSales(r.getObject(1, UUID.class), r.getString(2), r.getLong(3), r.getLong(4))).list();
    }

    /** Money actually taken in the period, by method, whatever day the order was placed. */
    private List<PaymentLine> payments(Period p, Scope scope) {
        return sql("""
                SELECT p.method, count(*), sum(p.amount_paise), sum(p.refunded_paise)
                  FROM payment p JOIN bill b ON b.tenant_id = p.tenant_id AND b.id = p.bill_id
                 WHERE p.tenant_id = current_tenant() AND p.status = 'CAPTURED' AND p.captured_at >= :start AND p.captured_at < :end AND""" + scope.on("b.branch_id")
                + " GROUP BY p.method ORDER BY sum(p.amount_paise) DESC", p, scope)
                .query((r, n) -> new PaymentLine(r.getString(1), r.getLong(2), r.getLong(3), r.getLong(4))).list();
    }

    /** Stock is now, not for the period. */
    private List<LowStock> lowStock(Scope scope) {
        return scope.bind(jdbc.sql("""
                SELECT i.id, i.name, i.base_unit, s.quantity, s.reorder_level, b.id, b.name FROM stock_balance s
                  JOIN ingredient i ON i.tenant_id = s.tenant_id AND i.id = s.ingredient_id JOIN branch b ON b.tenant_id = s.tenant_id AND b.id = s.branch_id
                 WHERE s.tenant_id = current_tenant() AND s.low_since IS NOT NULL AND i.archived_at IS NULL AND""" + scope.on("s.branch_id")
                + " ORDER BY s.low_since, i.name LIMIT 10"))
                .query((r, n) -> new LowStock(r.getObject(1, UUID.class), r.getString(2), r.getString(3), r.getBigDecimal(4).stripTrailingZeros(),
                        r.getBigDecimal(5) == null ? null : r.getBigDecimal(5).stripTrailingZeros(), r.getObject(6, UUID.class), r.getString(7))).list();
    }

    List<BranchLine> branches(Period p, Scope scope) {
        Period before = p.previous();
        return sql("""
                SELECT b.id, b.name, count(o.id) FILTER (WHERE o.created_at >= :start) AS orders,
                       count(o.id) FILTER (WHERE o.created_at >= :start AND o.status IN ('CANCELLED','REJECTED')) AS cancelled,
                       coalesce(sum(o.total_paise) FILTER (WHERE o.created_at >= :start AND %1$s), 0) AS sales,
                       count(o.id) FILTER (WHERE o.created_at >= :start AND %1$s) AS live,
                       coalesce(sum(o.total_paise) FILTER (WHERE o.created_at < :start AND %1$s), 0) AS previous
                  FROM branch b LEFT JOIN orders o ON o.tenant_id = b.tenant_id AND o.branch_id = b.id AND o.created_at >= :before AND o.created_at < :end
                 WHERE b.tenant_id = current_tenant() AND""".formatted(LIVE) + scope.on("b.id") + " GROUP BY b.id, b.name ORDER BY sales DESC, b.name", p, scope)
                .param("before", before.start())
                .query((r, n) -> new BranchLine(r.getObject(1, UUID.class), r.getString(2), r.getLong(3), r.getLong(4), r.getLong(5),
                        r.getLong(6) == 0 ? 0 : Math.round((double) r.getLong(5) / r.getLong(6)), r.getLong(7))).list();
    }

    /** Orders each person entered, payments they took, and time clocked in during the period. */
    List<StaffLine> staff(Period p, Scope scope) {
        return sql("""
                WITH taken AS (SELECT o.submitted_by AS member, count(*) AS orders FROM orders o
                                WHERE o.tenant_id = current_tenant() AND o.submitted_by IS NOT NULL AND o.created_at >= :start AND o.created_at < :end AND""" + scope.on("o.branch_id") + """
                                GROUP BY 1),
                     paid AS (SELECT p.taken_by AS member, count(*) AS payments, sum(p.amount_paise) AS amount FROM payment p JOIN bill b ON b.tenant_id = p.tenant_id AND b.id = p.bill_id
                               WHERE p.tenant_id = current_tenant() AND p.taken_by IS NOT NULL AND p.status = 'CAPTURED' AND p.captured_at >= :start AND p.captured_at < :end AND""" + scope.on("b.branch_id") + """
                               GROUP BY 1),
                     worked AS (SELECT a.membership_id AS member,
                                       sum(extract(epoch FROM least(coalesce(a.clock_out, now()), :end) - greatest(a.clock_in, :start))) / 60 AS minutes
                                  FROM attendance a WHERE a.tenant_id = current_tenant() AND a.clock_in < :end AND coalesce(a.clock_out, now()) > :start AND""" + scope.on("a.branch_id") + """
                                 GROUP BY 1)
                SELECT m.id, u.full_name, coalesce(t.orders, 0), coalesce(d.payments, 0), coalesce(d.amount, 0), coalesce(round(w.minutes), 0)
                  FROM membership m JOIN user_account u ON u.id = m.user_id
                  LEFT JOIN taken t ON t.member = m.id LEFT JOIN paid d ON d.member = m.id LEFT JOIN worked w ON w.member = m.id
                 WHERE m.tenant_id = current_tenant() AND (t.member IS NOT NULL OR d.member IS NOT NULL OR w.member IS NOT NULL)
                 ORDER BY coalesce(t.orders, 0) DESC, coalesce(d.amount, 0) DESC, u.full_name LIMIT 50""", p, scope)
                .query((r, n) -> new StaffLine(r.getObject(1, UUID.class), r.getString(2), r.getLong(3), r.getLong(4), r.getLong(5), r.getLong(6))).list();
    }
}
