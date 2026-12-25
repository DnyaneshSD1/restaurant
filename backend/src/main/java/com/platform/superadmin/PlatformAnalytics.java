package com.platform.superadmin;

import com.platform.common.database.PlatformDatabase;
import com.platform.common.web.ApiException;
import com.platform.common.web.ApiResponse;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * How the platform as a whole is doing. Totals across restaurants only: no single restaurant's figures,
 * dishes or customers appear here.
 */
@RestController
@RequestMapping("/api/v1/admin")
class PlatformAnalytics {
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");

    record PlanCount(String plan, long restaurants) {}

    record Day(LocalDate day, long orders, long sales) {}

    record Run(Instant startedAt, Instant finishedAt, String outcome, long restaurants, long shown) {}

    record Analytics(LocalDate from, LocalDate to, long restaurants, long activeRestaurants, long orderingRestaurants, long orders, long sales, long averageOrder,
                     List<Day> days, List<PlanCount> plans, long setQuestions, long modelQuestions, long openRecommendations, Run lastForecastRun, Instant summariesAsOf) {}

    private final PlatformDatabase platform;
    private final Clock clock;

    PlatformAnalytics(PlatformDatabase platform, Clock clock) {
        this.platform = platform;
        this.clock = clock;
    }

    @GetMapping("/analytics")
    ApiResponse<Analytics> analytics(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                     @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        LocalDate today = LocalDate.now(clock.withZone(INDIA));
        LocalDate end = to == null ? today : to;
        LocalDate start = from == null ? end.minusDays(29) : from;
        if (start.isAfter(end) || end.isAfter(today)) {
            throw ApiException.field("from", "Choose dates up to today, with the start before the end.");
        }
        if (ChronoUnit.DAYS.between(start, end) >= 366) {
            throw ApiException.field("from", "Choose at most 366 days at a time.");
        }
        java.sql.Timestamp s = java.sql.Timestamp.from(start.atStartOfDay(INDIA).toInstant());
        java.sql.Timestamp e = java.sql.Timestamp.from(end.plusDays(1).atStartOfDay(INDIA).toInstant());
        return ApiResponse.ok("OK", platform.in(db -> {
            record Totals(long restaurants, long active, long ordering, long orders, long sales) {}
            Totals t = db.sql("""
                    SELECT (SELECT count(*) FROM tenant) AS restaurants, (SELECT count(*) FROM tenant WHERE status = 'ACTIVE') AS active,
                           (SELECT count(DISTINCT tenant_id) FROM sales_hourly WHERE hour >= :s AND hour < :e AND orders > 0) AS ordering,
                           (SELECT coalesce(sum(orders), 0) FROM sales_hourly WHERE hour >= :s AND hour < :e) AS orders,
                           (SELECT coalesce(sum(gross_paise - discount_paise + tax_paise + delivery_paise), 0) FROM sales_hourly WHERE hour >= :s AND hour < :e) AS sales""")
                    .param("s", s).param("e", e).query(Totals.class).single();
            List<Day> days = db.sql("""
                    SELECT g.day::date, coalesce(sum(h.orders), 0), coalesce(sum(h.gross_paise - h.discount_paise + h.tax_paise + h.delivery_paise), 0)
                      FROM generate_series(:from::date, :to::date, interval '1 day') g(day)
                      LEFT JOIN sales_hourly h ON h.hour >= :s AND h.hour < :e AND (h.hour AT TIME ZONE 'Asia/Kolkata')::date = g.day::date
                     GROUP BY g.day ORDER BY g.day""")
                    .param("from", java.sql.Date.valueOf(start)).param("to", java.sql.Date.valueOf(end)).param("s", s).param("e", e)
                    .query((r, n) -> new Day(r.getObject(1, LocalDate.class), r.getLong(2), r.getLong(3))).list();
            List<PlanCount> plans = db.sql("SELECT plan_code, count(*) FROM subscription WHERE status <> 'CANCELLED' GROUP BY 1 ORDER BY 2 DESC, 1")
                    .query((r, n) -> new PlanCount(r.getString(1), r.getLong(2))).list();
            record Ai(long set, long model, long open) {}
            Ai ai = db.sql("""
                    SELECT count(*) FILTER (WHERE kind = 'SET') AS set, count(*) FILTER (WHERE kind = 'MODEL') AS model,
                           (SELECT count(*) FROM recommendation WHERE dismissed_at IS NULL AND applied_at IS NULL) AS open
                      FROM ai_message WHERE created_at >= :s AND created_at < :e""").param("s", s).param("e", e).query(Ai.class).single();
            Run run = db.sql("SELECT started_at, finished_at, outcome, restaurants, shown FROM forecast_run ORDER BY started_at DESC LIMIT 1")
                    .query((r, n) -> new Run(r.getObject(1, OffsetDateTime.class).toInstant(),
                            r.getObject(2, OffsetDateTime.class) == null ? null : r.getObject(2, OffsetDateTime.class).toInstant(), r.getString(3), r.getLong(4), r.getLong(5)))
                    .optional().orElse(null);
            OffsetDateTime asOf = db.sql("SELECT CASE WHEN read_until = '-infinity' THEN NULL ELSE read_until END FROM rollup_state").query(OffsetDateTime.class).optional().orElse(null);
            return new Analytics(start, end, t.restaurants(), t.active(), t.ordering(), t.orders(), t.sales(), t.orders() == 0 ? 0 : Math.round((double) t.sales() / t.orders()),
                    days, plans, ai.set(), ai.model(), ai.open(), run, asOf == null ? null : asOf.toInstant());
        }));
    }
}
