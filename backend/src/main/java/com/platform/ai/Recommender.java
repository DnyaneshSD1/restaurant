package com.platform.ai;

import com.platform.ai.AiData.Confidence;
import com.platform.ai.AiData.PlanLine;
import com.platform.ai.AiData.PurchasePlan;
import com.platform.ai.AiData.Recommendation;
import com.platform.analytics.Period;
import com.platform.common.database.TenantContext;
import com.platform.common.database.TenantTransactions;
import com.platform.common.security.Actor;
import com.platform.common.web.ApiException;
import com.platform.common.web.ErrorCode;
import com.platform.subscription.Entitlements;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * Suggestions worked out by fixed rules from the restaurant's own last four weeks, never by a language model.
 * Each one carries the figures it rests on and a confidence that grows with how many days of data back it.
 * Remade nightly; a finding that is no longer true disappears, and one the restaurant dismissed stays quiet for 30 days.
 */
@Service
class Recommender {
    private static final Logger log = LoggerFactory.getLogger(Recommender.class);
    static final int WINDOW = Insights.WINDOW_DAYS;
    /** Fewer open days than this and the item rules say nothing. */
    static final int MIN_DAYS = 14;
    private final JdbcClient jdbc;
    private final TenantTransactions transactions;
    private final Insights insights;
    private final Entitlements entitlements;
    private final ObjectMapper json;
    private final Clock clock;

    Recommender(JdbcClient jdbc, TenantTransactions transactions, Insights insights, Entitlements entitlements, ObjectMapper json, Clock clock) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.insights = insights;
        this.entitlements = entitlements;
        this.json = json;
        this.clock = clock;
    }

    record Finding(String kind, UUID branchId, String key, String headline, Map<String, Object> evidence, double confidence) {}

    @Scheduled(cron = "${platform.analytics.recommend-cron:0 40 2 * * *}", zone = "Asia/Kolkata")
    void nightly() {
        for (UUID tenant : jdbc.sql("SELECT tenant_id FROM tenants_with('ai.recommendations')").query(UUID.class).list()) {
            try {
                refresh(new TenantContext(tenant, null));
            } catch (RuntimeException e) {
                log.warn("Recommendations for one restaurant failed; the others carry on", e);
            }
        }
    }

    /** Owners may ask for a fresh look, at most every five minutes. */
    List<Recommendation> refreshNow(Actor actor) {
        boolean recent = transactions.in(actor.tenant(), () -> jdbc.sql("SELECT coalesce(max(refreshed_at) > now() - interval '5 minutes', false) FROM recommendation WHERE tenant_id = current_tenant()")
                .query(Boolean.class).single());
        if (!recent) {
            refresh(actor.tenant());
        }
        return list(actor, "OPEN");
    }

    void refresh(TenantContext tenant) {
        LocalDate today = Period.today(clock);
        transactions.in(tenant, () -> {
            List<Finding> found = new ArrayList<>();
            found.addAll(items(today));
            found.addAll(combos(today));
            found.addAll(staffing(today));
            found.addAll(stock(today));
            if (entitlements.includes(jdbc, tenant.tenantId(), "ai.forecast")) {
                found.addAll(restock(today));
            }
            save(found);
            return null;
        });
    }

    private void save(List<Finding> found) {
        List<String> keys = new ArrayList<>();
        for (Finding f : found) {
            boolean quiet = jdbc.sql("""
                    SELECT EXISTS (SELECT 1 FROM recommendation WHERE tenant_id = current_tenant() AND dedupe_key = ?
                                     AND (dismissed_at > now() - interval '30 days' OR applied_at > now() - interval '30 days'))""").param(f.key()).query(Boolean.class).single();
            if (quiet) {
                continue;
            }
            keys.add(f.key());
            jdbc.sql("""
                    INSERT INTO recommendation (tenant_id, branch_id, kind, headline, evidence, confidence, dedupe_key)
                    VALUES (current_tenant(), ?, ?, ?, ?::jsonb, ?, ?)
                    ON CONFLICT (tenant_id, dedupe_key) WHERE dismissed_at IS NULL AND applied_at IS NULL
                    DO UPDATE SET headline = EXCLUDED.headline, evidence = EXCLUDED.evidence, confidence = EXCLUDED.confidence, branch_id = EXCLUDED.branch_id, refreshed_at = now()""")
                    .param(f.branchId()).param(f.kind()).param(f.headline()).param(json.writeValueAsString(f.evidence()))
                    .param(BigDecimal.valueOf(f.confidence()).setScale(3, RoundingMode.HALF_UP)).param(f.key()).update();
        }
        jdbc.sql("DELETE FROM recommendation WHERE tenant_id = current_tenant() AND dismissed_at IS NULL AND applied_at IS NULL AND NOT (dedupe_key = ANY(?::text[]))")
                .param(keys.toArray(String[]::new)).update();
    }

    // ---- Rules ----

    private record Item(UUID id, String name, long quantity, long revenue, Long cost, long costed, int daysSold, long previous) {
        Long perPlate() {
            return cost == null || costed == 0 ? null : Math.round((double) cost / costed);
        }

        long price() {
            return quantity == 0 ? 0 : Math.round((double) revenue / quantity);
        }

        /** Null unless most plates have a known cost. */
        Double margin() {
            Long p = perPlate();
            return p == null || costed * 5 < quantity * 4 || price() == 0 ? null : (price() - p) * 100.0 / price();
        }
    }

    /** Confidence: steady sales on most open days and plenty of plates both count. */
    static double steady(int daysSold, int openDays, long plates) {
        return Math.min(0.95, 0.45 + 0.3 * daysSold / Math.max(1, openDays) + 0.2 * Math.min(1.0, plates / 200.0));
    }

    List<Finding> items(LocalDate today) {
        LocalDate start = today.minusDays(WINDOW);
        LocalDate before = start.minusDays(WINDOW);
        int open = jdbc.sql("SELECT count(DISTINCT day) FROM item_daily WHERE tenant_id = current_tenant() AND day >= ? AND day < ?")
                .param(Date.valueOf(start)).param(Date.valueOf(today)).query(Integer.class).single();
        if (open < MIN_DAYS) {
            return List.of();
        }
        List<Item> items = jdbc.sql("""
                SELECT m.id, m.name, coalesce(sum(d.quantity) FILTER (WHERE d.day >= :start), 0) AS quantity, coalesce(sum(d.revenue_paise) FILTER (WHERE d.day >= :start), 0) AS revenue,
                       sum(d.ingredient_cost_paise) FILTER (WHERE d.day >= :start) AS cost, coalesce(sum(d.costed_quantity) FILTER (WHERE d.day >= :start), 0) AS costed,
                       count(DISTINCT d.day) FILTER (WHERE d.day >= :start AND d.quantity > 0) AS days_sold, coalesce(sum(d.quantity) FILTER (WHERE d.day < :start), 0) AS previous
                  FROM menu_item m JOIN item_daily d ON d.tenant_id = m.tenant_id AND d.menu_item_id = m.id AND d.day >= :before AND d.day < :today
                 WHERE m.tenant_id = current_tenant() AND m.archived_at IS NULL AND m.is_visible AND NOT m.is_combo
                 GROUP BY m.id, m.name""")
                .param("start", Date.valueOf(start)).param("before", Date.valueOf(before)).param("today", Date.valueOf(today)).query(Item.class).list();
        List<Item> selling = items.stream().filter(i -> i.quantity() > 0).toList();
        List<Finding> out = new ArrayList<>();
        if (selling.size() >= 4) {
            double topVolume = quantile(selling.stream().mapToDouble(Item::quantity).toArray(), 0.75);
            double midVolume = quantile(selling.stream().mapToDouble(Item::quantity).toArray(), 0.5);
            List<Item> costed = selling.stream().filter(i -> i.margin() != null).toList();
            if (costed.size() >= 4) {
                double midMargin = quantile(costed.stream().mapToDouble(Item::margin).toArray(), 0.5);
                double topMargin = quantile(costed.stream().mapToDouble(Item::margin).toArray(), 0.75);
                for (Item i : costed) {
                    if (i.quantity() >= topVolume && i.margin() < midMargin) {
                        long rise = Math.max(500, Math.round(i.price() * 0.05 / 500.0) * 500);
                        out.add(new Finding("PRICE_UP", null, "PRICE_UP:" + i.id(),
                                i.name() + " is one of your best sellers but keeps only " + Words.percent(i.margin()) + " after ingredients. Try " + Words.rupees(rise) + " more.",
                                evidence("menuItemId", i.id(), "plates", i.quantity(), "averagePrice", i.price(), "costPerPlate", i.perPlate(), "marginPercent", round(i.margin()),
                                        "medianMarginPercent", round(midMargin), "suggestedIncrease", rise, "days", open,
                                        "basis", "Top quarter by plates sold, below the middle margin of your costed dishes, last " + WINDOW + " days."),
                                steady(i.daysSold(), open, i.quantity())));
                    } else if (i.margin() >= topMargin && i.quantity() <= midVolume) {
                        out.add(new Finding("PROMOTE", null, "PROMOTE:" + i.id(),
                                i.name() + " keeps " + Words.percent(i.margin()) + " after ingredients but sells less than most dishes. Feature it or suggest it with mains.",
                                evidence("menuItemId", i.id(), "plates", i.quantity(), "averagePrice", i.price(), "costPerPlate", i.perPlate(), "marginPercent", round(i.margin()),
                                        "medianPlates", Math.round(midVolume), "days", open,
                                        "basis", "Top quarter by margin, at or below the middle for plates sold, last " + WINDOW + " days."),
                                Math.min(0.9, 0.4 + 0.3 * Math.min(1.0, i.costed() / 20.0) + 0.2 * open / WINDOW)));
                    }
                }
            }
            for (Item i : items) {
                double perDay = (double) i.quantity() / open;
                if (perDay < 0.5 && i.previous() > i.quantity() && i.previous() >= 4) {
                    out.add(new Finding("SLOW_ITEM", null, "SLOW_ITEM:" + i.id(),
                            i.name() + " sold " + Words.count(i.quantity()) + " in the last four weeks, down from " + Words.count(i.previous()) + ". Consider changing it or taking it off the menu.",
                            evidence("menuItemId", i.id(), "plates", i.quantity(), "previousPlates", i.previous(), "days", open,
                                    "basis", "Under one plate every two open days, and fewer than the four weeks before."),
                            Math.min(0.9, 0.5 + 0.4 * (i.previous() - i.quantity()) / (double) i.previous())));
                }
            }
        }
        return out;
    }

    /** Dishes ordered together far more often than chance. */
    List<Finding> combos(LocalDate today) {
        Period w = new Period(today.minusDays(WINDOW), today.minusDays(1));
        record Pair(UUID a, String nameA, UUID b, String nameB, long together, long countA, long countB, long orders) {}
        List<Pair> pairs = jdbc.sql("""
                WITH lines AS (SELECT DISTINCT o.id AS order_id, i.menu_item_id FROM orders o JOIN order_item i ON i.tenant_id = o.tenant_id AND i.order_id = o.id
                                 JOIN menu_item m ON m.tenant_id = i.tenant_id AND m.id = i.menu_item_id
                                WHERE o.tenant_id = current_tenant() AND o.created_at >= :start AND o.created_at < :end AND o.status NOT IN ('CANCELLED','REJECTED','REFUNDED')
                                  AND i.prep <> 'CANCELLED' AND NOT m.is_combo AND m.archived_at IS NULL),
                     counts AS (SELECT menu_item_id, count(*) AS n FROM lines GROUP BY 1),
                     total AS (SELECT count(DISTINCT order_id) AS n FROM lines)
                SELECT x.menu_item_id AS a, ma.name AS name_a, y.menu_item_id AS b, mb.name AS name_b, count(*) AS together, ca.n AS count_a, cb.n AS count_b, t.n AS orders
                  FROM lines x JOIN lines y ON y.order_id = x.order_id AND x.menu_item_id <> y.menu_item_id
                  JOIN menu_item ma ON ma.tenant_id = current_tenant() AND ma.id = x.menu_item_id JOIN menu_item mb ON mb.tenant_id = current_tenant() AND mb.id = y.menu_item_id
                  JOIN counts ca ON ca.menu_item_id = x.menu_item_id JOIN counts cb ON cb.menu_item_id = y.menu_item_id CROSS JOIN total t
                 WHERE (ma.name, ma.id) < (mb.name, mb.id)
                 GROUP BY 1, 2, 3, 4, 6, 7, 8 HAVING count(*) >= 8 ORDER BY count(*) DESC, 2, 4 LIMIT 50""")
                .param("start", w.start()).param("end", w.end()).query(Pair.class).list();
        return pairs.stream().map(p -> new Object[] {p, (double) p.together() * p.orders() / ((double) p.countA() * p.countB())})
                .filter(x -> (double) x[1] >= 1.5).limit(3).map(x -> {
                    Pair p = (Pair) x[0];
                    double lift = (double) x[1];
                    return new Finding("COMBO", null, "COMBO:" + p.a() + ":" + p.b(),
                            p.nameA() + " and " + p.nameB() + " were ordered together " + Words.count(p.together()) + " times, " + BigDecimal.valueOf(lift).setScale(1, RoundingMode.HALF_UP)
                                    + "× more than chance. Offer them as a combo.",
                            evidence("menuItemIds", List.of(p.a(), p.b()), "together", p.together(), "ordersWithFirst", p.countA(), "ordersWithSecond", p.countB(), "orders", p.orders(),
                                    "lift", round(lift), "basis", "Lift = orders with both × all orders ÷ (orders with each). At least 8 orders together, last " + WINDOW + " days."),
                            Math.min(0.9, 0.4 + 0.25 * Math.min(1.0, (lift - 1.5) / 1.5) + 0.25 * Math.min(1.0, p.together() / 40.0)));
                }).toList();
    }

    /** Hours that run well above a branch's usual pace, averaged per open day of that weekday. */
    List<Finding> staffing(LocalDate today) {
        Period w = new Period(today.minusDays(WINDOW), today.minusDays(1));
        record Slot(UUID branchId, String branch, int weekday, int hour, BigDecimal orders, BigDecimal usual, int days) {}
        List<Slot> slots = jdbc.sql("""
                WITH hours AS (SELECT h.branch_id, h.hour AT TIME ZONE 'Asia/Kolkata' AS local, h.orders FROM sales_hourly h
                                WHERE h.tenant_id = current_tenant() AND h.hour >= :start AND h.hour < :end AND h.orders > 0),
                     open AS (SELECT branch_id, extract(isodow FROM local)::int AS weekday, count(DISTINCT local::date) AS days FROM hours GROUP BY 1, 2),
                     usual AS (SELECT branch_id, avg(orders) AS usual, count(DISTINCT local::date) AS days FROM hours GROUP BY 1)
                SELECT h.branch_id, b.name AS branch, extract(isodow FROM h.local)::int AS weekday, extract(hour FROM h.local)::int AS hour,
                       sum(h.orders)::numeric / o.days AS orders, u.usual, o.days::int AS days
                  FROM hours h JOIN open o ON o.branch_id = h.branch_id AND o.weekday = extract(isodow FROM h.local)::int JOIN usual u ON u.branch_id = h.branch_id
                  JOIN branch b ON b.tenant_id = current_tenant() AND b.id = h.branch_id
                 WHERE u.days >= :min GROUP BY 1, 2, 3, 4, o.days, u.usual
                HAVING sum(h.orders)::numeric / o.days >= greatest(3, 2 * u.usual) ORDER BY 1, 3, 4""")
                .param("start", w.start()).param("end", w.end()).param("min", MIN_DAYS).query(Slot.class).list();
        // Join neighbouring hours into one stretch per branch and weekday, then keep each branch's two busiest.
        List<Finding> out = new ArrayList<>();
        Map<UUID, List<List<Slot>>> stretches = new LinkedHashMap<>();
        for (Slot s : slots) {
            List<List<Slot>> list = stretches.computeIfAbsent(s.branchId(), k -> new ArrayList<>());
            List<Slot> last = list.isEmpty() ? null : list.get(list.size() - 1);
            Slot end = last == null ? null : last.get(last.size() - 1);
            if (end != null && end.weekday() == s.weekday() && end.hour() + 1 == s.hour()) {
                last.add(s);
            } else {
                list.add(new ArrayList<>(List.of(s)));
            }
        }
        for (List<List<Slot>> list : stretches.values()) {
            list.stream().sorted(Comparator.comparingDouble((List<Slot> l) -> -l.stream().mapToDouble(x -> x.orders().doubleValue()).sum())).limit(2).forEach(l -> {
                Slot first = l.get(0);
                int endHour = l.get(l.size() - 1).hour() + 1;
                double average = l.stream().mapToDouble(x -> x.orders().doubleValue()).average().orElse(0);
                double times = average / first.usual().doubleValue();
                out.add(new Finding("STAFFING", first.branchId(), "STAFFING:" + first.branchId() + ":" + first.weekday() + ":" + first.hour(),
                        Words.weekdays(first.weekday()) + " " + Words.hour(first.hour()) + "–" + Words.hour(endHour) + " at " + first.branch() + " average "
                                + BigDecimal.valueOf(average).setScale(0, RoundingMode.HALF_UP) + " orders an hour, " + BigDecimal.valueOf(times).setScale(1, RoundingMode.HALF_UP)
                                + "× a usual hour. Plan extra hands then.",
                        evidence("branchId", first.branchId(), "weekday", first.weekday(), "fromHour", first.hour(), "toHour", endHour, "ordersPerHour", round(average),
                                "usualOrdersPerHour", round(first.usual().doubleValue()), "weeks", first.days(),
                                "basis", "Hours averaging at least twice the branch's usual hour (and 3+ orders), per open day, last " + WINDOW + " days."),
                        Math.min(0.9, 0.4 + 0.12 * first.days())));
            });
        }
        return out;
    }

    /** Waste worth acting on, and stock bought faster than it is used. */
    List<Finding> stock(LocalDate today) {
        Period w = new Period(today.minusDays(WINDOW), today.minusDays(1));
        record Line(UUID branchId, String branch, UUID ingredientId, String name, String unit, BigDecimal used, BigDecimal usedValue, BigDecimal wasted, BigDecimal wastedValue,
                    BigDecimal received, BigDecimal onHand) {}
        List<Line> lines = jdbc.sql("""
                SELECT m.branch_id, b.name AS branch, g.id AS ingredient_id, g.name, g.base_unit AS unit,
                       coalesce(-sum(m.quantity) FILTER (WHERE m.kind IN ('CONSUME','REVERSE')), 0) AS used,
                       coalesce(-sum(m.quantity * coalesce(m.unit_cost_paise, 0)) FILTER (WHERE m.kind IN ('CONSUME','REVERSE')), 0) AS used_value,
                       coalesce(-sum(m.quantity) FILTER (WHERE m.kind = 'WASTE'), 0) AS wasted,
                       coalesce(-sum(m.quantity * coalesce(m.unit_cost_paise, 0)) FILTER (WHERE m.kind = 'WASTE'), 0) AS wasted_value,
                       coalesce(sum(m.quantity) FILTER (WHERE m.kind = 'RECEIPT'), 0) AS received, coalesce(max(s.quantity), 0) AS on_hand
                  FROM stock_movement m JOIN ingredient g ON g.tenant_id = m.tenant_id AND g.id = m.ingredient_id JOIN branch b ON b.tenant_id = m.tenant_id AND b.id = m.branch_id
                  LEFT JOIN stock_balance s ON s.tenant_id = m.tenant_id AND s.branch_id = m.branch_id AND s.ingredient_id = m.ingredient_id
                 WHERE m.tenant_id = current_tenant() AND m.at >= :start AND m.at < :end AND g.archived_at IS NULL
                 GROUP BY m.branch_id, b.name, g.id, g.name, g.base_unit""")
                .param("start", w.start()).param("end", w.end()).query(Line.class).list();
        List<Finding> out = new ArrayList<>();
        for (Line l : lines) {
            double usedValue = l.usedValue().doubleValue();
            double wastedValue = l.wastedValue().doubleValue();
            if (wastedValue >= 20000 && wastedValue > 0.05 * usedValue) {
                double share = usedValue == 0 ? 100 : wastedValue * 100 / usedValue;
                out.add(new Finding("WASTAGE", l.branchId(), "WASTAGE:" + l.branchId() + ":" + l.ingredientId(),
                        l.name() + " at " + l.branch() + ": " + Words.rupees(Math.round(wastedValue)) + " thrown away in four weeks"
                                + (usedValue == 0 ? ", with none used in dishes." : ", " + Words.percent(share) + " of what dishes used.") + " Check storage, portions and order size.",
                        evidence("branchId", l.branchId(), "ingredientId", l.ingredientId(), "wasted", l.wasted(), "wastedValue", Math.round(wastedValue), "used", l.used(),
                                "usedValue", Math.round(usedValue), "unit", l.unit(), "basis", "Waste over 5% of the value used and at least ₹200, last " + WINDOW + " days."),
                        Math.min(0.9, 0.55 + 0.35 * Math.min(1.0, wastedValue / Math.max(1, usedValue)))));
            }
            double daily = l.used().doubleValue() / WINDOW;
            double cover = daily <= 0 ? Double.POSITIVE_INFINITY : l.onHand().doubleValue() / daily;
            if (l.received().signum() > 0 && l.onHand().signum() > 0 && cover > 30) {
                String held = daily <= 0 ? "none of it was used in dishes" : "that is " + Math.round(cover) + " days at the current rate";
                out.add(new Finding("REDUCE_PURCHASE", l.branchId(), "REDUCE_PURCHASE:" + l.branchId() + ":" + l.ingredientId(),
                        l.branch() + " holds " + Words.amount(l.onHand(), l.unit()) + " of " + l.name() + " and bought " + Words.amount(l.received(), l.unit())
                                + " in four weeks; " + held + ". Buy less next time.",
                        evidence("branchId", l.branchId(), "ingredientId", l.ingredientId(), "onHand", l.onHand(), "received", l.received(), "used", l.used(), "unit", l.unit(),
                                "daysOfCover", daily <= 0 ? null : Math.round(cover), "basis", "Still being bought while stock covers over 30 days of use, last " + WINDOW + " days."),
                        daily <= 0 ? 0.6 : Math.min(0.9, 0.5 + 0.4 * Math.min(1.0, (cover - 30) / 60))));
            }
        }
        return out;
    }

    /** Tomorrow's shopping list per branch, from the forecasts. */
    List<Finding> restock(LocalDate today) {
        LocalDate tomorrow = today.plusDays(1);
        List<UUID> branches = jdbc.sql("SELECT DISTINCT branch_id FROM forecast WHERE tenant_id = current_tenant() AND for_day = ? AND is_shown").param(Date.valueOf(tomorrow))
                .query(UUID.class).list();
        List<Finding> out = new ArrayList<>();
        for (UUID branch : branches) {
            PurchasePlan plan = insights.purchasePlan(tomorrow, branch, today);
            List<PlanLine> buy = plan.ingredients().stream().filter(l -> l.buy().signum() > 0).toList();
            if (buy.isEmpty()) {
                continue;
            }
            String list = String.join(", ", buy.stream().limit(4).map(l -> l.name() + " " + Words.amount(l.buy(), l.unit())).toList());
            out.add(new Finding("RESTOCK", branch, "RESTOCK:" + branch + ":" + tomorrow,
                    "For tomorrow at " + plan.branch() + ", buy " + list + (buy.size() > 4 ? " and " + (buy.size() - 4) + " more" : "") + ".",
                    evidence("branchId", branch, "day", tomorrow.toString(), "ingredients", buy.stream().map(l -> evidence("ingredientId", l.ingredientId(), "name", l.name(), "unit", l.unit(),
                            "buy", l.buy(), "onHand", l.onHand(), "highUse", l.highUse())).toList(), "dishesCovered", plan.dishesCovered(), "basis", plan.basis()),
                    0.7));
        }
        return out;
    }

    // ---- Reading and acting ----

    List<Recommendation> list(Actor actor, String status) {
        String where = switch (status == null ? "OPEN" : status) {
            case "OPEN" -> "dismissed_at IS NULL AND applied_at IS NULL";
            case "DISMISSED" -> "dismissed_at IS NOT NULL";
            case "APPLIED" -> "applied_at IS NOT NULL";
            default -> throw ApiException.field("status", "Choose OPEN, DISMISSED or APPLIED.");
        };
        return transactions.in(actor.tenant(), () -> jdbc.sql("""
                SELECT id, kind, branch_id, headline, evidence::text AS evidence, confidence, created_at, refreshed_at, dismissed_at, applied_at FROM recommendation
                 WHERE tenant_id = current_tenant() AND (branch_id IS NULL OR :all OR branch_id = ANY(:mine::uuid[])) AND\s""" + where + " " + """
                 ORDER BY confidence DESC NULLS LAST, refreshed_at DESC LIMIT 100""")
                .param("all", actor.allBranches()).param("mine", actor.branchIds().stream().map(UUID::toString).toArray(String[]::new))
                .query((r, n) -> view(r)).list());
    }

    Recommendation act(Actor actor, UUID id, boolean applied) {
        return transactions.in(actor.tenant(), () -> jdbc.sql("UPDATE recommendation SET " + (applied ? "applied_at" : "dismissed_at") + """
                 = now(), acted_by = :user WHERE tenant_id = current_tenant() AND id = :id AND dismissed_at IS NULL AND applied_at IS NULL
                   AND (branch_id IS NULL OR :all OR branch_id = ANY(:mine::uuid[]))
                RETURNING id, kind, branch_id, headline, evidence::text AS evidence, confidence, created_at, refreshed_at, dismissed_at, applied_at""")
                .param("user", actor.userId()).param("id", id).param("all", actor.allBranches()).param("mine", actor.branchIds().stream().map(UUID::toString).toArray(String[]::new))
                .query((r, n) -> view(r)).optional()
                .orElseThrow(() -> new ApiException(ErrorCode.CONFLICT, "This suggestion has already been dealt with, or it is no longer current.")));
    }

    private Recommendation view(java.sql.ResultSet r) throws java.sql.SQLException {
        BigDecimal c = r.getBigDecimal("confidence");
        return new Recommendation(r.getObject("id", UUID.class), r.getString("kind"), r.getObject("branch_id", UUID.class), r.getString("headline"),
                json.readValue(r.getString("evidence"), new TypeReference<Map<String, Object>>() {}), c, c == null ? null : level(c.doubleValue()),
                instant(r, "created_at"), instant(r, "refreshed_at"), instant(r, "dismissed_at"), instant(r, "applied_at"));
    }

    static Confidence level(double c) {
        return c >= 0.75 ? Confidence.HIGH : c >= 0.55 ? Confidence.MEDIUM : Confidence.LOW;
    }

    private static java.time.Instant instant(java.sql.ResultSet r, String column) throws java.sql.SQLException {
        OffsetDateTime t = r.getObject(column, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }

    static Map<String, Object> evidence(Object... pairs) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            out.put((String) pairs[i], pairs[i + 1] instanceof UUID u ? u.toString() : pairs[i + 1]);
        }
        return out;
    }

    static double quantile(double[] values, double q) {
        double[] v = values.clone();
        java.util.Arrays.sort(v);
        double position = q * (v.length - 1);
        int low = (int) Math.floor(position);
        int high = (int) Math.ceil(position);
        return v[low] + (v[high] - v[low]) * (position - low);
    }

    static BigDecimal round(double value) {
        return BigDecimal.valueOf(value).setScale(1, RoundingMode.HALF_UP);
    }
}
