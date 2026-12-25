package com.platform.analytics;

import com.platform.analytics.AnalyticsData.BranchLine;
import com.platform.analytics.AnalyticsData.BranchesReport;
import com.platform.analytics.AnalyticsData.ItemLine;
import com.platform.analytics.AnalyticsData.ItemsReport;
import com.platform.analytics.AnalyticsData.PeakCell;
import com.platform.analytics.AnalyticsData.PeakDay;
import com.platform.analytics.AnalyticsData.PeaksReport;
import com.platform.analytics.AnalyticsData.SalesPoint;
import com.platform.analytics.AnalyticsData.SalesReport;
import com.platform.analytics.AnalyticsData.StaffLine;
import com.platform.analytics.AnalyticsData.StaffReport;
import com.platform.common.database.TenantTransactions;
import com.platform.common.security.Actor;
import com.platform.common.web.ApiException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Reports for longer periods, read from the summary tables, which trail live orders by about a minute. */
@Service
class Reports {
    static final int MAX_DAYS = 366;
    static final int MAX_STAFF_DAYS = 93;
    private static final Map<String, String> STEPS = Map.of("HOUR", "hour", "DAY", "day", "WEEK", "week", "MONTH", "month");
    private final JdbcClient jdbc;
    private final TenantTransactions transactions;
    private final Rollups rollups;
    private final Dashboards dashboards;
    private final Clock clock;

    Reports(JdbcClient jdbc, TenantTransactions transactions, Rollups rollups, Dashboards dashboards, Clock clock) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.rollups = rollups;
        this.dashboards = dashboards;
        this.clock = clock;
    }

    private Instant asOf() {
        OffsetDateTime t = rollups.asOf();
        return t == null ? null : t.toInstant();
    }

    private static final String MONEY = """
            coalesce(sum(h.orders), 0) AS orders, coalesce(sum(h.cancelled), 0) AS cancelled, coalesce(sum(h.app_orders), 0) AS app_orders,
            coalesce(sum(h.gross_paise), 0) AS gross, coalesce(sum(h.discount_paise), 0) AS discount, coalesce(sum(h.tax_paise), 0) AS tax,
            coalesce(sum(h.delivery_paise), 0) AS delivery""";

    private static SalesPoint point(Instant at, ResultSet r) throws SQLException {
        long gross = r.getLong("gross");
        long discount = r.getLong("discount");
        long tax = r.getLong("tax");
        long delivery = r.getLong("delivery");
        return new SalesPoint(at, r.getLong("orders"), r.getLong("cancelled"), r.getLong("app_orders"), gross, discount, tax, delivery, gross - discount, gross - discount + tax + delivery);
    }

    SalesReport sales(Actor actor, LocalDate from, LocalDate to, UUID branchId, String by) {
        Period p = Period.of(from, to, MAX_DAYS, clock);
        String step = STEPS.get(by == null ? "DAY" : by);
        if (step == null) {
            throw ApiException.field("by", "Group by HOUR, DAY, WEEK or MONTH.");
        }
        if ("hour".equals(step) && p.days() > 2) {
            throw ApiException.field("by", "Group by hour for up to two days.");
        }
        Scope scope = Scope.of(actor, branchId);
        return transactions.in(actor.tenant(), () -> {
            // Weeks start on Monday and months on the 1st, in India time; the first and last may be cut by the period.
            List<SalesPoint> points = scope.bind(jdbc.sql("""
                    SELECT g.local AT TIME ZONE 'Asia/Kolkata' AS at,""" + MONEY + " " + """
                      FROM generate_series(date_trunc(:step, :start::timestamptz AT TIME ZONE 'Asia/Kolkata'),
                                           :end::timestamptz AT TIME ZONE 'Asia/Kolkata' - interval '1 second', ('1 ' || :step)::interval) AS g(local)
                      LEFT JOIN sales_hourly h ON h.tenant_id = current_tenant() AND h.hour >= greatest(g.local AT TIME ZONE 'Asia/Kolkata', :start)
                           AND h.hour < least((g.local + ('1 ' || :step)::interval) AT TIME ZONE 'Asia/Kolkata', :end) AND""" + scope.on("h.branch_id") + """
                     GROUP BY g.local ORDER BY g.local"""))
                    .param("step", step).param("start", p.start()).param("end", p.end())
                    .query((r, n) -> point(r.getObject("at", OffsetDateTime.class).toInstant(), r)).list();
            return new SalesReport(p.from(), p.to(), by == null ? "DAY" : by, points, total(p, scope), total(p.previous(), scope), asOf());
        });
    }

    private SalesPoint total(Period p, Scope scope) {
        return scope.bind(jdbc.sql("SELECT " + MONEY + " FROM sales_hourly h WHERE h.tenant_id = current_tenant() AND h.hour >= :start AND h.hour < :end AND" + scope.on("h.branch_id")))
                .param("start", p.start()).param("end", p.end()).query((r, n) -> point(null, r)).single();
    }

    ItemsReport items(Actor actor, LocalDate from, LocalDate to, UUID branchId) {
        Period p = Period.of(from, to, MAX_DAYS, clock);
        Period before = p.previous();
        Scope scope = Scope.of(actor, branchId);
        return transactions.in(actor.tenant(), () -> {
            record Row(UUID menuItemId, String name, String category, long quantity, long orders, long revenue, long previous) {}
            List<Row> rows = scope.bind(jdbc.sql("""
                    SELECT d.menu_item_id, m.name, c.name AS category,
                           coalesce(sum(d.quantity) FILTER (WHERE d.day >= :from), 0) AS quantity, coalesce(sum(d.orders) FILTER (WHERE d.day >= :from), 0) AS orders,
                           coalesce(sum(d.revenue_paise) FILTER (WHERE d.day >= :from), 0) AS revenue, coalesce(sum(d.quantity) FILTER (WHERE d.day < :from), 0) AS previous
                      FROM item_daily d JOIN menu_item m ON m.tenant_id = d.tenant_id AND m.id = d.menu_item_id
                      LEFT JOIN menu_category c ON c.tenant_id = m.tenant_id AND c.id = m.category_id
                     WHERE d.tenant_id = current_tenant() AND d.day >= :before AND d.day <= :to AND""" + scope.on("d.branch_id") + """
                     GROUP BY d.menu_item_id, m.name, c.name
                    HAVING sum(d.quantity) FILTER (WHERE d.day >= :from) > 0 ORDER BY revenue DESC, m.name"""))
                    .param("from", java.sql.Date.valueOf(p.from())).param("to", java.sql.Date.valueOf(p.to())).param("before", java.sql.Date.valueOf(before.from()))
                    .query(Row.class).list();
            long total = rows.stream().mapToLong(Row::revenue).sum();
            List<ItemLine> items = rows.stream().map(r -> new ItemLine(r.menuItemId(), r.name(), r.category(), r.quantity(), r.orders(), r.revenue(),
                    percent(r.revenue(), total), r.previous(), r.previous() == 0 ? null : percent(r.quantity() - r.previous(), r.previous()))).toList();
            return new ItemsReport(p.from(), p.to(), items, total, asOf());
        });
    }

    BranchesReport branches(Actor actor, LocalDate from, LocalDate to) {
        Period p = Period.of(from, to, MAX_DAYS, clock);
        Scope scope = Scope.of(actor, null);
        return transactions.in(actor.tenant(), () -> {
            List<BranchLine> rows = scope.bind(jdbc.sql("""
                    SELECT b.id, b.name, coalesce(sum(h.orders) FILTER (WHERE h.hour >= :start), 0) AS live, coalesce(sum(h.cancelled) FILTER (WHERE h.hour >= :start), 0) AS cancelled,
                           coalesce(sum(h.gross_paise - h.discount_paise + h.tax_paise + h.delivery_paise) FILTER (WHERE h.hour >= :start), 0) AS sales,
                           coalesce(sum(h.gross_paise - h.discount_paise + h.tax_paise + h.delivery_paise) FILTER (WHERE h.hour < :start), 0) AS previous
                      FROM branch b LEFT JOIN sales_hourly h ON h.tenant_id = b.tenant_id AND h.branch_id = b.id AND h.hour >= :before AND h.hour < :end
                     WHERE b.tenant_id = current_tenant() AND""" + scope.on("b.id") + " GROUP BY b.id, b.name ORDER BY sales DESC, b.name"))
                    .param("start", p.start()).param("end", p.end()).param("before", p.previous().start())
                    .query((r, n) -> {
                        long live = r.getLong("live");
                        long sales = r.getLong("sales");
                        return new BranchLine(r.getObject("id", UUID.class), r.getString("name"), live + r.getLong("cancelled"), r.getLong("cancelled"), sales,
                                live == 0 ? 0 : Math.round((double) sales / live), r.getLong("previous"));
                    }).list();
            return new BranchesReport(p.from(), p.to(), rows, asOf());
        });
    }

    StaffReport staff(Actor actor, LocalDate from, LocalDate to, UUID branchId) {
        Period p = Period.of(from, to, MAX_STAFF_DAYS, clock);
        Scope scope = Scope.of(actor, branchId);
        List<StaffLine> rows = transactions.in(actor.tenant(), () -> dashboards.staff(p, scope));
        return new StaffReport(p.from(), p.to(), rows);
    }

    /** When people order: averages per open day, so a period with five Saturdays and four Sundays still compares fairly. */
    PeaksReport peaks(Actor actor, LocalDate from, LocalDate to, UUID branchId) {
        Period p = Period.of(from, to, MAX_DAYS, clock);
        Scope scope = Scope.of(actor, branchId);
        return transactions.in(actor.tenant(), () -> {
            String base = """
                    WITH hours AS (SELECT (h.hour AT TIME ZONE 'Asia/Kolkata') AS local, h.orders, h.gross_paise - h.discount_paise + h.tax_paise + h.delivery_paise AS sales
                                     FROM sales_hourly h WHERE h.tenant_id = current_tenant() AND h.hour >= :start AND h.hour < :end AND""" + scope.on("h.branch_id") + """
                    ), open AS (SELECT extract(isodow FROM local)::int AS weekday, count(DISTINCT local::date) AS days FROM hours WHERE orders > 0 GROUP BY 1)
                    """;
            List<PeakCell> cells = scope.bind(jdbc.sql(base + """
                    SELECT extract(isodow FROM h.local)::int AS weekday, extract(hour FROM h.local)::int AS hour, sum(h.orders)::numeric / o.days AS orders, round(sum(h.sales) / o.days) AS sales
                      FROM hours h JOIN open o ON o.weekday = extract(isodow FROM h.local)::int GROUP BY 1, 2, o.days HAVING sum(h.orders) > 0 ORDER BY 1, 2"""))
                    .param("start", p.start()).param("end", p.end())
                    .query((r, n) -> new PeakCell(r.getInt(1), r.getInt(2), r.getBigDecimal(3).setScale(1, RoundingMode.HALF_UP), r.getLong(4))).list();
            List<PeakDay> days = scope.bind(jdbc.sql(base + """
                    SELECT o.weekday, o.days, sum(h.orders)::numeric / o.days AS orders, round(sum(h.sales) / o.days) AS sales
                      FROM open o JOIN hours h ON extract(isodow FROM h.local)::int = o.weekday GROUP BY o.weekday, o.days ORDER BY 3 DESC, 1"""))
                    .param("start", p.start()).param("end", p.end())
                    .query((r, n) -> new PeakDay(r.getInt(1), r.getInt(2), r.getBigDecimal(3).setScale(1, RoundingMode.HALF_UP), r.getLong(4))).list();
            return new PeaksReport(p.from(), p.to(), cells, days, asOf());
        });
    }

    static BigDecimal percent(long part, long whole) {
        return whole == 0 ? BigDecimal.ZERO : BigDecimal.valueOf(part * 100.0 / whole).setScale(1, RoundingMode.HALF_UP);
    }
}
