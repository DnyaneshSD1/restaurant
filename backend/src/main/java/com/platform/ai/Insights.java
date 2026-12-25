package com.platform.ai;

import com.platform.ai.AiData.Confidence;
import com.platform.ai.AiData.Customers;
import com.platform.ai.AiData.ForecastLine;
import com.platform.ai.AiData.Forecasts;
import com.platform.ai.AiData.PlanLine;
import com.platform.ai.AiData.ProfitLine;
import com.platform.ai.AiData.Profitability;
import com.platform.ai.AiData.PurchasePlan;
import com.platform.ai.AiData.Run;
import com.platform.ai.AiData.Split;
import com.platform.analytics.Period;
import com.platform.analytics.Scope;
import com.platform.common.web.ApiException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Figures behind the insights, each read inside the asking restaurant's transaction, so row-level security keeps
 * every other restaurant out. The assistant and the recommendations use these same methods.
 */
@Component
class Insights {
    /** How far back stock use per plate and profitability look by default. */
    static final int WINDOW_DAYS = 28;
    private final JdbcClient jdbc;

    Insights(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The newest shown forecast for each dish on {@code day}. Call inside a tenant transaction. */
    Forecasts forecasts(LocalDate day, Scope scope) {
        List<ForecastLine> items = scope.bind(jdbc.sql("""
                SELECT DISTINCT ON (f.branch_id, f.menu_item_id) f.branch_id, b.name AS branch, f.menu_item_id, m.name, f.expected, f.low, f.high, f.model_error, f.baseline_error,
                       f.explanation, f.history_days, f.made_on, f.is_shown
                  FROM forecast f JOIN branch b ON b.tenant_id = f.tenant_id AND b.id = f.branch_id JOIN menu_item m ON m.tenant_id = f.tenant_id AND m.id = f.menu_item_id
                 WHERE f.tenant_id = current_tenant() AND f.for_day = :day AND m.archived_at IS NULL AND""" + scope.on("f.branch_id") + """
                 ORDER BY f.branch_id, f.menu_item_id, f.made_on DESC"""))
                .param("day", Date.valueOf(day))
                .query((r, n) -> r.getBoolean("is_shown") ? new ForecastLine(r.getObject("branch_id", UUID.class), r.getString("branch"), r.getObject("menu_item_id", UUID.class),
                        r.getString("name"), r.getBigDecimal("expected"), r.getBigDecimal("low"), r.getBigDecimal("high"), r.getBigDecimal("model_error"),
                        r.getBigDecimal("baseline_error"), confidence(r.getBigDecimal("model_error"), r.getBigDecimal("expected")), r.getString("explanation"),
                        r.getInt("history_days"), r.getObject("made_on", LocalDate.class)) : null)
                .list();
        int held = (int) items.stream().filter(java.util.Objects::isNull).count();
        List<ForecastLine> shown = items.stream().filter(java.util.Objects::nonNull)
                .sorted(java.util.Comparator.comparing(ForecastLine::branch).thenComparing(ForecastLine::expected, java.util.Comparator.reverseOrder())).toList();
        return new Forecasts(day, shown, held, lastRun());
    }

    Run lastRun() {
        return jdbc.sql("SELECT started_at, finished_at, outcome FROM forecast_run ORDER BY started_at DESC LIMIT 1")
                .query((r, n) -> new Run(r.getObject(1, OffsetDateTime.class).toInstant(), r.getObject(2, OffsetDateTime.class) == null ? null : r.getObject(2, OffsetDateTime.class).toInstant(),
                        r.getString(3))).optional().orElse(null);
    }

    /** Typical error as a share of the forecast: within a quarter is high, within a half medium. */
    static Confidence confidence(BigDecimal error, BigDecimal expected) {
        double relative = error.doubleValue() / Math.max(1.0, expected.doubleValue());
        return relative <= 0.25 ? Confidence.HIGH : relative <= 0.5 ? Confidence.MEDIUM : Confidence.LOW;
    }

    /**
     * Ingredients one branch should have for {@code day}: each forecast dish times what one plate of it really used
     * over the last four weeks, according to the stock ledger (so variants and add-ons count), less what is in stock.
     * Buying covers the high end of the forecast range.
     */
    PurchasePlan purchasePlan(LocalDate day, UUID branchId, LocalDate today) {
        String branch = jdbc.sql("SELECT name FROM branch WHERE tenant_id = current_tenant() AND id = ?").param(branchId).query(String.class).optional().orElseThrow(ApiException::notFound);
        Forecasts f = forecasts(day, new Scope(true, new String[0], branchId));
        String[] dishes = f.items().stream().map(i -> i.menuItemId().toString()).toArray(String[]::new);
        Period window = new Period(today.minusDays(WINDOW_DAYS), today.minusDays(1));
        List<PlanLine> lines = jdbc.sql("""
                WITH plates AS (SELECT i.id AS line, i.menu_item_id, i.quantity FROM order_item i JOIN orders o ON o.tenant_id = i.tenant_id AND o.id = i.order_id
                                 WHERE o.tenant_id = current_tenant() AND o.branch_id = :branch AND o.created_at >= :start AND o.created_at < :end
                                   AND o.status NOT IN ('CANCELLED','REJECTED','REFUNDED') AND i.prep <> 'CANCELLED' AND i.menu_item_id = ANY(:dishes::uuid[])),
                     used AS (SELECT p.menu_item_id, m.ingredient_id, sum(-m.quantity) AS amount, p.line, p.quantity FROM plates p
                                JOIN stock_movement m ON m.tenant_id = current_tenant() AND m.source_type = 'ORDER_ITEM' AND m.source_id = p.line AND m.kind IN ('CONSUME','REVERSE')
                               GROUP BY p.menu_item_id, m.ingredient_id, p.line, p.quantity),
                     per_plate AS (SELECT menu_item_id, ingredient_id, sum(amount) / nullif(sum(quantity), 0) AS amount FROM used GROUP BY 1, 2),
                     wanted AS (SELECT u.ingredient_id, sum(u.amount * f.expected) AS expected_use, sum(u.amount * f.high) AS high_use
                                  FROM per_plate u JOIN unnest(:dishes::uuid[], :expected::numeric[], :high::numeric[]) AS f(menu_item_id, expected, high) ON f.menu_item_id = u.menu_item_id
                                 GROUP BY 1)
                SELECT g.id, g.name, g.base_unit, round(w.expected_use, 2), round(w.high_use, 2), round(greatest(coalesce(s.quantity, 0), 0), 2),
                       round(greatest(w.high_use - greatest(coalesce(s.quantity, 0), 0), 0), 2)
                  FROM wanted w JOIN ingredient g ON g.tenant_id = current_tenant() AND g.id = w.ingredient_id
                  LEFT JOIN stock_balance s ON s.tenant_id = g.tenant_id AND s.branch_id = :branch AND s.ingredient_id = g.id
                 WHERE w.high_use > 0 ORDER BY 7 DESC, g.name""")
                .param("branch", branchId).param("start", window.start()).param("end", window.end()).param("dishes", dishes)
                .param("expected", f.items().stream().map(i -> i.expected().toPlainString()).toArray(String[]::new))
                .param("high", f.items().stream().map(i -> i.high().toPlainString()).toArray(String[]::new))
                .query((r, n) -> new PlanLine(r.getObject(1, UUID.class), r.getString(2), r.getString(3), plain(r.getBigDecimal(4)), plain(r.getBigDecimal(5)),
                        plain(r.getBigDecimal(6)), plain(r.getBigDecimal(7)))).list();
        List<String> uncovered = jdbc.sql("""
                SELECT m.name FROM item_daily d JOIN menu_item m ON m.tenant_id = d.tenant_id AND m.id = d.menu_item_id
                 WHERE d.tenant_id = current_tenant() AND d.branch_id = ? AND d.day >= ? AND m.archived_at IS NULL AND NOT (d.menu_item_id = ANY(?::uuid[]))
                 GROUP BY m.name ORDER BY sum(d.quantity) DESC LIMIT 20""")
                .param(branchId).param(Date.valueOf(window.from())).param(dishes).query(String.class).list();
        return new PurchasePlan(day, branchId, branch, lines, f.items().size(), uncovered,
                "Forecast dishes × what one plate used over the last " + WINDOW_DAYS + " days in the stock ledger, at the high end of each forecast, less stock on hand.");
    }

    /** Margin after ingredients, from what the stock ledger says each dish used. Lowest margin first. */
    Profitability profitability(Period p, Scope scope) {
        List<ProfitLine> items = scope.bind(jdbc.sql("""
                SELECT d.menu_item_id, m.name, sum(d.quantity) AS quantity, sum(d.revenue_paise) AS revenue, sum(d.ingredient_cost_paise) AS cost, sum(d.costed_quantity) AS costed
                  FROM item_daily d JOIN menu_item m ON m.tenant_id = d.tenant_id AND m.id = d.menu_item_id
                 WHERE d.tenant_id = current_tenant() AND d.day >= :from AND d.day <= :to AND""" + scope.on("d.branch_id") + """
                 GROUP BY d.menu_item_id, m.name HAVING sum(d.quantity) > 0"""))
                .param("from", Date.valueOf(p.from())).param("to", Date.valueOf(p.to()))
                .query((r, n) -> {
                    long quantity = r.getLong("quantity");
                    long revenue = r.getLong("revenue");
                    long costed = r.getLong("costed");
                    long price = Math.round((double) revenue / quantity);
                    if (costed == 0) {
                        return new ProfitLine(r.getObject("menu_item_id", UUID.class), r.getString("name"), quantity, revenue, price, null, null, null, null, BigDecimal.ZERO);
                    }
                    long perPlate = Math.round(r.getDouble("cost") / costed);
                    long margin = price - perPlate;
                    return new ProfitLine(r.getObject("menu_item_id", UUID.class), r.getString("name"), quantity, revenue, price, perPlate, margin,
                            price == 0 ? BigDecimal.ZERO : BigDecimal.valueOf(margin * 100.0 / price).setScale(1, RoundingMode.HALF_UP), margin * quantity,
                            BigDecimal.valueOf(costed * 100.0 / quantity).setScale(0, RoundingMode.HALF_UP));
                }).list();
        List<ProfitLine> sorted = items.stream().sorted(java.util.Comparator.comparing((ProfitLine i) -> i.marginPercent() == null)
                .thenComparing(i -> i.marginPercent() == null ? BigDecimal.ZERO : i.marginPercent()).thenComparing(ProfitLine::name)).toList();
        long revenue = items.stream().mapToLong(ProfitLine::revenue).sum();
        List<ProfitLine> costed = items.stream().filter(i -> i.costPerPlate() != null).toList();
        Long cost = costed.isEmpty() ? null : costed.stream().mapToLong(i -> i.costPerPlate() * i.quantity()).sum();
        long costedRevenue = costed.stream().mapToLong(i -> i.averagePrice() * i.quantity()).sum();
        BigDecimal margin = cost == null || costedRevenue == 0 ? null : BigDecimal.valueOf((costedRevenue - cost) * 100.0 / costedRevenue).setScale(1, RoundingMode.HALF_UP);
        return new Profitability(p.from(), p.to(), sorted, revenue, cost, margin);
    }

    /** Ordering patterns in totals only; no customer is named. */
    Customers customers(Period p, Scope scope) {
        record Counts(long customers, long fresh, long guestOrders, long orders) {}
        Counts c = scope.bind(jdbc.sql("""
                WITH period AS (SELECT o.customer_id FROM orders o WHERE o.tenant_id = current_tenant() AND o.created_at >= :start AND o.created_at < :end
                                   AND o.status NOT IN ('CANCELLED','REJECTED','REFUNDED') AND""" + scope.on("o.branch_id") + """
                )
                SELECT count(DISTINCT customer_id) AS customers,
                       count(DISTINCT customer_id) FILTER (WHERE NOT EXISTS (SELECT 1 FROM orders e WHERE e.tenant_id = current_tenant() AND e.customer_id = period.customer_id
                                                                              AND e.created_at < :start AND e.status NOT IN ('CANCELLED','REJECTED','REFUNDED'))) AS fresh,
                       count(*) FILTER (WHERE customer_id IS NULL) AS guest_orders, count(*) FILTER (WHERE customer_id IS NOT NULL) AS orders
                  FROM period"""))
                .param("start", p.start()).param("end", p.end()).query(Counts.class).single();
        BigDecimal gap = scope.bind(jdbc.sql("""
                SELECT avg(gap) FROM (SELECT extract(epoch FROM o.created_at - lag(o.created_at) OVER (PARTITION BY o.customer_id ORDER BY o.created_at)) / 86400 AS gap
                                        FROM orders o WHERE o.tenant_id = current_tenant() AND o.customer_id IS NOT NULL AND o.created_at >= :start AND o.created_at < :end
                                         AND o.status NOT IN ('CANCELLED','REJECTED','REFUNDED') AND""" + scope.on("o.branch_id") + ") g WHERE gap IS NOT NULL"))
                .param("start", p.start()).param("end", p.end()).query(BigDecimal.class).optional().orElse(null);
        return new Customers(p.from(), p.to(), c.customers(), c.fresh(), c.customers() - c.fresh(),
                c.customers() == 0 ? BigDecimal.ZERO : BigDecimal.valueOf((c.customers() - c.fresh()) * 100.0 / c.customers()).setScale(1, RoundingMode.HALF_UP),
                c.customers() == 0 ? BigDecimal.ZERO : BigDecimal.valueOf((double) c.orders() / c.customers()).setScale(2, RoundingMode.HALF_UP),
                gap == null ? null : gap.setScale(1, RoundingMode.HALF_UP), c.guestOrders(), split("o.source", p, scope), split("o.fulfilment", p, scope));
    }

    private List<Split> split(String column, Period p, Scope scope) {
        return scope.bind(jdbc.sql("SELECT " + column + ", count(*), coalesce(sum(o.total_paise), 0) FROM orders o WHERE o.tenant_id = current_tenant() AND o.created_at >= :start AND o.created_at < :end"
                        + " AND o.status NOT IN ('CANCELLED','REJECTED','REFUNDED') AND" + scope.on("o.branch_id") + " GROUP BY 1 ORDER BY 2 DESC"))
                .param("start", p.start()).param("end", p.end()).query((r, n) -> new Split(r.getString(1), r.getLong(2), r.getLong(3))).list();
    }

    static BigDecimal plain(BigDecimal value) {
        return value == null ? null : value.stripTrailingZeros().scale() < 0 ? value.setScale(0) : value.stripTrailingZeros();
    }
}
