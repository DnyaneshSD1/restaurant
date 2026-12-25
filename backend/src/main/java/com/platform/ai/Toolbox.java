package com.platform.ai;

import com.platform.ai.AiData.ProfitLine;
import com.platform.ai.AiData.PurchasePlan;
import com.platform.analytics.Period;
import com.platform.analytics.Scope;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The only ways the assistant reads data, for set questions and for any model alike. Every method runs inside the
 * caller's tenant transaction and returns totals, never a customer, phone number or payment detail.
 */
@Component
class Toolbox {
    private final JdbcClient jdbc;
    private final Insights insights;

    Toolbox(JdbcClient jdbc, Insights insights) {
        this.jdbc = jdbc;
        this.insights = insights;
    }

    record Totals(long orders, long cancelled, long sales) {
        long average() {
            return orders == 0 ? 0 : Math.round((double) sales / orders);
        }
    }

    Totals totals(Period p, Scope scope) {
        return scope.bind(jdbc.sql("""
                SELECT coalesce(sum(h.orders), 0) AS orders, coalesce(sum(h.cancelled), 0) AS cancelled,
                       coalesce(sum(h.gross_paise - h.discount_paise + h.tax_paise + h.delivery_paise), 0) AS sales
                  FROM sales_hourly h WHERE h.tenant_id = current_tenant() AND h.hour >= :start AND h.hour < :end AND""" + scope.on("h.branch_id")))
                .param("start", p.start()).param("end", p.end()).query(Totals.class).single();
    }

    /** Dishes by plates sold, with revenue before discounts. */
    List<Map<String, Object>> bestSellers(Period p, Scope scope, int limit) {
        return scope.bind(jdbc.sql("""
                SELECT m.name, sum(d.quantity) AS plates, sum(d.revenue_paise) AS revenue FROM item_daily d JOIN menu_item m ON m.tenant_id = d.tenant_id AND m.id = d.menu_item_id
                 WHERE d.tenant_id = current_tenant() AND d.day >= :from AND d.day <= :to AND""" + scope.on("d.branch_id") + """
                 GROUP BY m.name ORDER BY plates DESC, revenue DESC, m.name LIMIT :limit"""))
                .param("from", Date.valueOf(p.from())).param("to", Date.valueOf(p.to())).param("limit", limit)
                .query((r, n) -> row("dish", r.getString(1), "plates", r.getLong(2), "revenue", r.getLong(3))).list();
    }

    /** Change in each dish's revenue between two periods, biggest move first in the direction asked. */
    List<Map<String, Object>> dishChanges(Period now, Period before, Scope scope, boolean falls, int limit) {
        return scope.bind(jdbc.sql("""
                SELECT m.name, coalesce(sum(d.revenue_paise) FILTER (WHERE d.day >= :from), 0) - coalesce(sum(d.revenue_paise) FILTER (WHERE d.day < :from), 0) AS change,
                       coalesce(sum(d.quantity) FILTER (WHERE d.day >= :from), 0) - coalesce(sum(d.quantity) FILTER (WHERE d.day < :from), 0) AS plates
                  FROM item_daily d JOIN menu_item m ON m.tenant_id = d.tenant_id AND m.id = d.menu_item_id
                 WHERE d.tenant_id = current_tenant() AND d.day >= :before AND d.day <= :to AND""" + scope.on("d.branch_id") + """
                 GROUP BY m.name HAVING coalesce(sum(d.revenue_paise) FILTER (WHERE d.day >= :from), 0) - coalesce(sum(d.revenue_paise) FILTER (WHERE d.day < :from), 0) <> 0
                 ORDER BY 2\s""" + (falls ? "ASC" : "DESC") + " LIMIT :limit"))
                .param("from", Date.valueOf(now.from())).param("to", Date.valueOf(now.to())).param("before", Date.valueOf(before.from())).param("limit", limit)
                .query((r, n) -> row("dish", r.getString(1), "revenueChange", r.getLong(2), "platesChange", r.getLong(3))).list();
    }

    /** Sales per India day, including days with none. */
    List<Map<String, Object>> salesByDay(Period p, Scope scope) {
        return scope.bind(jdbc.sql("""
                SELECT g.day::date AS day, coalesce(sum(h.orders), 0) AS orders, coalesce(sum(h.gross_paise - h.discount_paise + h.tax_paise + h.delivery_paise), 0) AS sales
                  FROM generate_series(:from::date, :to::date, interval '1 day') AS g(day)
                  LEFT JOIN sales_hourly h ON h.tenant_id = current_tenant() AND h.hour >= :start AND h.hour < :end AND (h.hour AT TIME ZONE 'Asia/Kolkata')::date = g.day::date AND""" + scope.on("h.branch_id") + """
                 GROUP BY g.day ORDER BY g.day"""))
                .param("from", Date.valueOf(p.from())).param("to", Date.valueOf(p.to())).param("start", p.start()).param("end", p.end())
                .query((r, n) -> row("day", r.getObject(1, LocalDate.class).toString(), "orders", r.getLong(2), "sales", r.getLong(3))).list();
    }

    /** Average orders and sales per open day for each weekday, busiest first. */
    List<Map<String, Object>> weekdays(Period p, Scope scope) {
        return scope.bind(jdbc.sql("""
                WITH days AS (SELECT (h.hour AT TIME ZONE 'Asia/Kolkata')::date AS day, sum(h.orders) AS orders,
                                     sum(h.gross_paise - h.discount_paise + h.tax_paise + h.delivery_paise) AS sales
                                FROM sales_hourly h WHERE h.tenant_id = current_tenant() AND h.hour >= :start AND h.hour < :end AND""" + scope.on("h.branch_id") + """
                               GROUP BY 1 HAVING sum(h.orders) > 0)
                SELECT extract(isodow FROM day)::int, count(*), avg(orders), round(avg(sales)) FROM days GROUP BY 1 ORDER BY 4 DESC"""))
                .param("start", p.start()).param("end", p.end())
                .query((r, n) -> row("weekday", r.getInt(1), "days", r.getInt(2), "orders", r.getBigDecimal(3).setScale(1, RoundingMode.HALF_UP), "sales", r.getLong(4))).list();
    }

    /** The busiest India hours across the period, by average orders per open day. */
    List<Map<String, Object>> hours(Period p, Scope scope, int limit) {
        return scope.bind(jdbc.sql("""
                WITH open AS (SELECT count(DISTINCT (h.hour AT TIME ZONE 'Asia/Kolkata')::date) AS days FROM sales_hourly h
                               WHERE h.tenant_id = current_tenant() AND h.hour >= :start AND h.hour < :end AND h.orders > 0 AND""" + scope.on("h.branch_id") + """
                )
                SELECT extract(hour FROM h.hour AT TIME ZONE 'Asia/Kolkata')::int, sum(h.orders)::numeric / max(o.days) FROM sales_hourly h CROSS JOIN open o
                 WHERE h.tenant_id = current_tenant() AND h.hour >= :start AND h.hour < :end AND o.days > 0 AND""" + scope.on("h.branch_id") + """
                 GROUP BY 1 ORDER BY 2 DESC, 1 LIMIT :limit"""))
                .param("start", p.start()).param("end", p.end()).param("limit", limit)
                .query((r, n) -> row("hour", r.getInt(1), "orders", r.getBigDecimal(2).setScale(1, RoundingMode.HALF_UP))).list();
    }

    List<Map<String, Object>> branchChanges(Period now, Period before, Scope scope) {
        return scope.bind(jdbc.sql("""
                SELECT name, now, before FROM (
                  SELECT b.name, coalesce(sum(h.gross_paise - h.discount_paise + h.tax_paise + h.delivery_paise) FILTER (WHERE h.hour >= :start), 0) AS now,
                         coalesce(sum(h.gross_paise - h.discount_paise + h.tax_paise + h.delivery_paise) FILTER (WHERE h.hour < :start), 0) AS before
                    FROM branch b LEFT JOIN sales_hourly h ON h.tenant_id = b.tenant_id AND h.branch_id = b.id AND h.hour >= :old AND h.hour < :end
                   WHERE b.tenant_id = current_tenant() AND""" + scope.on("b.id") + " GROUP BY b.name) x ORDER BY now - before, name"))
                .param("start", now.start()).param("end", now.end()).param("old", before.start())
                .query((r, n) -> row("branch", r.getString(1), "sales", r.getLong(2), "previousSales", r.getLong(3))).list();
    }

    List<Map<String, Object>> profitability(Period p, Scope scope) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (ProfitLine l : insights.profitability(p, scope).items()) {
            out.add(row("dish", l.name(), "plates", l.quantity(), "averagePrice", l.averagePrice(), "costPerPlate", l.costPerPlate(), "marginPerPlate", l.marginPerPlate(),
                    "marginPercent", l.marginPercent()));
        }
        return out;
    }

    List<PurchasePlan> purchasePlans(LocalDate day, LocalDate today, Scope scope) {
        List<UUID> branches = scope.bind(jdbc.sql("SELECT DISTINCT f.branch_id FROM forecast f WHERE f.tenant_id = current_tenant() AND f.for_day = :day AND f.is_shown AND" + scope.on("f.branch_id")))
                .param("day", Date.valueOf(day)).query(UUID.class).list();
        return branches.stream().map(b -> insights.purchasePlan(day, b, today)).toList();
    }

    List<Map<String, Object>> openRecommendations(String kind) {
        return jdbc.sql("SELECT headline, confidence FROM recommendation WHERE tenant_id = current_tenant() AND kind = ? AND dismissed_at IS NULL AND applied_at IS NULL ORDER BY confidence DESC LIMIT 5")
                .param(kind).query((r, n) -> row("suggestion", r.getString(1), "confidence", r.getBigDecimal(2))).list();
    }

    static Map<String, Object> row(Object... pairs) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            out.put((String) pairs[i], pairs[i + 1]);
        }
        return out;
    }

    static BigDecimal change(long now, long before) {
        return before == 0 ? null : BigDecimal.valueOf((now - before) * 100.0 / before).setScale(0, RoundingMode.HALF_UP);
    }
}
