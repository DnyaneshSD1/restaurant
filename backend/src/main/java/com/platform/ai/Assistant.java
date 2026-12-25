package com.platform.ai;

import com.platform.ai.AiData.Answer;
import com.platform.ai.AiData.Catalog;
import com.platform.ai.AiData.PlanLine;
import com.platform.ai.AiData.PurchasePlan;
import com.platform.ai.AiData.Question;
import com.platform.ai.AiData.Source;
import com.platform.analytics.Period;
import com.platform.analytics.Scope;
import com.platform.common.database.TenantTransactions;
import com.platform.common.security.Actor;
import com.platform.common.web.ApiException;
import com.platform.common.web.ErrorCode;
import com.platform.subscription.Entitlements;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/**
 * Answers the owner's questions from the restaurant's own figures. The set questions are worked out by the platform,
 * with every number traceable to a source; typed questions go to an {@link AssistantModel} if one is installed and ready.
 */
@Service
class Assistant {
    static final String FEATURE = "ai.assistant";
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH);

    /** The set questions; the brief's examples, in the owner's words. */
    static final List<Question> QUESTIONS = List.of(
            new Question("BEST_SELLERS_MONTH", "What were my best-selling dishes this month?", FEATURE),
            new Question("LOWEST_MARGIN", "Which items have the lowest profitability?", "ai.profitability"),
            new Question("BUY_TOMORROW", "How much inventory should I buy tomorrow?", "ai.forecast"),
            new Question("WHAT_TO_PROMOTE", "Which items should I promote?", "ai.recommendations"),
            new Question("BUSIEST_DAY", "What is my busiest day?", FEATURE),
            new Question("WHY_SALES_CHANGED", "Why did sales decrease this week?", FEATURE));

    private final JdbcClient jdbc;
    private final TenantTransactions transactions;
    private final Toolbox tools;
    private final Entitlements entitlements;
    private final ObjectProvider<AssistantModel> models;
    private final ObjectMapper json;
    private final Clock clock;

    Assistant(JdbcClient jdbc, TenantTransactions transactions, Toolbox tools, Entitlements entitlements, ObjectProvider<AssistantModel> models, ObjectMapper json, Clock clock) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.tools = tools;
        this.entitlements = entitlements;
        this.models = models;
        this.json = json;
        this.clock = clock;
    }

    private Optional<AssistantModel> model() {
        return Optional.ofNullable(models.getIfAvailable()).filter(AssistantModel::ready);
    }

    Catalog catalog(Actor actor) {
        Integer left = transactions.in(actor.tenant(), () -> entitlements.left(jdbc, actor.tenantId(), FEATURE));
        return new Catalog(QUESTIONS, model().isPresent(), left);
    }

    /** A partly built answer: the words, the figures behind them, and where each came from. */
    private record Worked(String text, List<Source> sources, List<Map<String, Object>> rows) {}

    Answer ask(Actor actor, UUID conversationId, String questionId, String question, UUID branchId) {
        Scope scope = Scope.of(actor, branchId);
        UUID conversation = conversationId == null ? UUID.randomUUID() : conversationId;
        if (questionId != null) {
            Question q = QUESTIONS.stream().filter(x -> x.id().equals(questionId)).findFirst()
                    .orElseThrow(() -> ApiException.field("questionId", "Choose one of the listed questions."));
            entitlements.require(actor.tenant(), q.feature(), false);
            return transactions.in(actor.tenant(), () -> {
                Worked w = answer(q.id(), scope);
                save(actor, conversation, q.text(), w.text(), w.sources(), "SET", null, null, null);
                return new Answer(conversation, q.id(), w.text(), w.sources(), w.rows(), entitlements.left(jdbc, actor.tenantId(), FEATURE), "platform");
            });
        }
        if (question == null || question.isBlank()) {
            throw ApiException.field("question", "Choose a question, or type one.");
        }
        AssistantModel m = model().orElseThrow(() -> new ApiException(ErrorCode.UNAVAILABLE,
                "Typed questions need an AI model, and none is connected yet. Choose one of the set questions: they are answered from your own figures."));
        // The model call can take seconds, so it holds no database connection; each tool opens its own tenant transaction.
        transactions.in(actor.tenant(), () -> entitlements.consume(jdbc, actor.tenantId(), FEATURE));
        List<Source> used = new ArrayList<>();
        AssistantModel.Reply reply = m.answer(question.strip(), modelTools(actor, scope, used));
        return transactions.in(actor.tenant(), () -> {
            save(actor, conversation, question.strip(), reply.text(), used, "MODEL", m.name(), reply.inputTokens(), reply.outputTokens());
            return new Answer(conversation, null, reply.text(), List.copyOf(used), List.of(), entitlements.left(jdbc, actor.tenantId(), FEATURE), m.name());
        });
    }

    private void save(Actor actor, UUID conversation, String question, String answer, List<Source> sources, String kind, String model, Integer in, Integer out) {
        jdbc.sql("""
                INSERT INTO ai_message (tenant_id, conversation_id, user_id, question, answer, tool_calls, model, input_tokens, output_tokens, kind)
                VALUES (current_tenant(), ?, ?, ?, ?, ?::jsonb, ?, ?, ?, ?)""")
                .param(conversation).param(actor.userId()).param(question).param(answer).param(json.writeValueAsString(sources)).param(model).param(in).param(out).param(kind).update();
    }

    /** What a model may call: the same tenant-scoped reads the set questions use, recording each call for the answer's sources. */
    private List<AssistantModel.Tool> modelTools(Actor actor, Scope scope, List<Source> used) {
        Map<String, Object> range = Map.of("type", "object", "required", List.of("from", "to"),
                "properties", Map.of("from", Map.of("type", "string", "format", "date"), "to", Map.of("type", "string", "format", "date")));
        return List.of(
                new AssistantModel.Tool("sales_by_day", "Orders and sales (paise) per day, at most 92 days.", range,
                        a -> record(used, "sales_by_day", a, transactions.in(actor.tenant(), () -> tools.salesByDay(period(a, 92), scope)))),
                new AssistantModel.Tool("best_sellers", "Dishes by plates sold, at most 366 days.", range,
                        a -> record(used, "best_sellers", a, transactions.in(actor.tenant(), () -> tools.bestSellers(period(a, 366), scope, 20)))),
                new AssistantModel.Tool("weekdays", "Average orders and sales per open day for each weekday (1 = Monday).", range,
                        a -> record(used, "weekdays", a, transactions.in(actor.tenant(), () -> tools.weekdays(period(a, 366), scope)))),
                new AssistantModel.Tool("profitability", "Margin after ingredients for each dish, lowest first.", range,
                        a -> record(used, "profitability", a, transactions.in(actor.tenant(), () -> tools.profitability(period(a, 366), scope)))));
    }

    private Period period(Map<String, Object> a, int maxDays) {
        return Period.of(LocalDate.parse(String.valueOf(a.get("from"))), LocalDate.parse(String.valueOf(a.get("to"))), maxDays, clock);
    }

    private static List<Map<String, Object>> record(List<Source> used, String tool, Map<String, Object> arguments, List<Map<String, Object>> rows) {
        used.add(new Source(tool, arguments, rows.size()));
        return rows;
    }

    // ---- The set questions ----

    Worked answer(String id, Scope scope) {
        LocalDate today = Period.today(clock);
        return switch (id) {
            case "BEST_SELLERS_MONTH" -> bestSellers(today, scope);
            case "LOWEST_MARGIN" -> lowestMargin(today, scope);
            case "BUY_TOMORROW" -> buyTomorrow(today, scope);
            case "WHAT_TO_PROMOTE" -> promote(today, scope);
            case "BUSIEST_DAY" -> busiest(today, scope);
            case "WHY_SALES_CHANGED" -> whySalesChanged(today, scope);
            default -> throw ApiException.field("questionId", "Choose one of the listed questions.");
        };
    }

    private static Source source(String tool, Period p, int rows) {
        return new Source(tool, Map.of("from", p.from().toString(), "to", p.to().toString()), rows);
    }

    private static String span(Period p) {
        return p.days() == 1 ? DAY.format(p.from()) : DAY.format(p.from()) + "–" + DAY.format(p.to());
    }

    private Worked bestSellers(LocalDate today, Scope scope) {
        Period month = new Period(today.withDayOfMonth(1), today);
        List<Map<String, Object>> rows = tools.bestSellers(month, scope, 5);
        if (rows.isEmpty()) {
            return new Worked("No dishes have sold yet this month (" + span(month) + ").", List.of(source("best_sellers", month, 0)), rows);
        }
        StringBuilder text = new StringBuilder("Your best sellers for " + span(month) + ", by plates sold:");
        int i = 1;
        for (Map<String, Object> r : rows) {
            text.append("\n").append(i++).append(". ").append(r.get("dish")).append(": ").append(Words.count((long) r.get("plates"))).append(" plates, ")
                    .append(Words.rupees((long) r.get("revenue")));
        }
        text.append("\nRevenue is before order discounts. Today's sales appear within about a minute.");
        return new Worked(text.toString(), List.of(source("best_sellers", month, rows.size())), rows);
    }

    private Worked lowestMargin(LocalDate today, Scope scope) {
        Period p = new Period(today.minusDays(Insights.WINDOW_DAYS), today.minusDays(1));
        List<Map<String, Object>> all = tools.profitability(p, scope);
        List<Map<String, Object>> costed = all.stream().filter(r -> r.get("marginPercent") != null).limit(5).toList();
        long unknown = all.stream().filter(r -> r.get("marginPercent") == null).count();
        if (costed.isEmpty()) {
            return new Worked(all.isEmpty() ? "There were no sales in the last four weeks (" + span(p) + ") to work out margins from."
                    : "None of the dishes sold in " + span(p) + " has a known ingredient cost yet. Add recipes and record stock purchases, and margins will follow.",
                    List.of(source("profitability", p, all.size())), List.of());
        }
        StringBuilder text = new StringBuilder("Lowest margin after ingredients, " + span(p) + ":");
        for (Map<String, Object> r : costed) {
            text.append("\n• ").append(r.get("dish")).append(": sells for ").append(Words.rupees((long) r.get("averagePrice"))).append(", ingredients ")
                    .append(Words.rupees((long) r.get("costPerPlate"))).append(", keeps ").append(Words.percent(((BigDecimal) r.get("marginPercent")).doubleValue()));
        }
        text.append("\nCost per plate is what the stock ledger says each plate used, at the price you paid.");
        if (unknown > 0) {
            text.append(" ").append(unknown).append(unknown == 1 ? " dish has" : " dishes have").append(" no known cost and are left out.");
        }
        return new Worked(text.toString(), List.of(source("profitability", p, all.size())), costed);
    }

    private Worked buyTomorrow(LocalDate today, Scope scope) {
        LocalDate tomorrow = today.plusDays(1);
        List<PurchasePlan> plans = tools.purchasePlans(tomorrow, today, scope);
        List<Source> sources = List.of(new Source("purchase_plan", Map.of("day", tomorrow.toString()), plans.stream().mapToInt(p -> p.ingredients().size()).sum()));
        if (plans.isEmpty()) {
            return new Worked("There is no forecast for tomorrow yet. Forecasts are made each night for dishes with about six weeks of sales, and are shown only when "
                    + "they beat \"same day last week\".", sources, List.of());
        }
        StringBuilder text = new StringBuilder();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (PurchasePlan plan : plans) {
            List<PlanLine> buy = plan.ingredients().stream().filter(l -> l.buy().signum() > 0).toList();
            text.append(text.isEmpty() ? "" : "\n\n").append(plan.branch()).append(", ").append(DAY.format(tomorrow)).append(":");
            if (buy.isEmpty()) {
                text.append(" stock on hand covers the forecast.");
            }
            for (PlanLine l : buy) {
                text.append("\n• ").append(l.name()).append(": buy ").append(Words.amount(l.buy(), l.unit())).append(" (have ").append(Words.amount(l.onHand(), l.unit()))
                        .append(", may use up to ").append(Words.amount(l.highUse(), l.unit())).append(")");
                rows.add(Toolbox.row("branch", plan.branch(), "ingredient", l.name(), "unit", l.unit(), "buy", l.buy(), "onHand", l.onHand(), "highUse", l.highUse()));
            }
            if (!plan.uncovered().isEmpty()) {
                text.append("\nNot counted, as they have no reliable forecast: ").append(String.join(", ", plan.uncovered().stream().limit(5).toList()))
                        .append(plan.uncovered().size() > 5 ? " and more" : "").append(".");
            }
        }
        text.append("\nAmounts cover the high end of each dish's forecast range.");
        return new Worked(text.toString(), sources, rows);
    }

    private Worked promote(LocalDate today, Scope scope) {
        List<Map<String, Object>> rows = tools.openRecommendations("PROMOTE");
        Source s = new Source("recommendations", Map.of("kind", "PROMOTE"), rows.size());
        if (!rows.isEmpty()) {
            StringBuilder text = new StringBuilder("Dishes that earn well but sell less than most:");
            rows.forEach(r -> text.append("\n• ").append(r.get("suggestion")));
            return new Worked(text.toString(), List.of(s), rows);
        }
        // No standing suggestion: fall back to the best margins among dishes selling below the middle.
        Period p = new Period(today.minusDays(Insights.WINDOW_DAYS), today.minusDays(1));
        List<Map<String, Object>> costed = tools.profitability(p, scope).stream().filter(r -> r.get("marginPercent") != null).toList();
        if (costed.size() < 4) {
            return new Worked("There isn't enough costed sales data yet to say. Suggestions need at least four dishes with known ingredient costs over the last four weeks.",
                    List.of(s, source("profitability", p, costed.size())), List.of());
        }
        double midPlates = Recommender.quantile(costed.stream().mapToDouble(r -> ((Number) r.get("plates")).doubleValue()).toArray(), 0.5);
        List<Map<String, Object>> picks = costed.stream().filter(r -> ((Number) r.get("plates")).doubleValue() <= midPlates)
                .sorted((a, b) -> ((BigDecimal) b.get("marginPercent")).compareTo((BigDecimal) a.get("marginPercent"))).limit(3).toList();
        StringBuilder text = new StringBuilder("Best margins among dishes selling less than most, " + span(p) + ":");
        picks.forEach(r -> text.append("\n• ").append(r.get("dish")).append(": keeps ").append(Words.percent(((BigDecimal) r.get("marginPercent")).doubleValue()))
                .append(", ").append(Words.count(((Number) r.get("plates")).longValue())).append(" plates"));
        text.append("\nFeature these on the menu or suggest them with popular mains.");
        return new Worked(text.toString(), List.of(s, source("profitability", p, costed.size())), picks);
    }

    private Worked busiest(LocalDate today, Scope scope) {
        Period p = new Period(today.minusDays(56), today.minusDays(1));
        List<Map<String, Object>> days = tools.weekdays(p, scope);
        List<Map<String, Object>> hours = tools.hours(p, scope, 3);
        List<Source> sources = List.of(source("weekdays", p, days.size()), source("hours", p, hours.size()));
        if (days.isEmpty()) {
            return new Worked("There were no sales in the last eight weeks (" + span(p) + ") to compare.", sources, days);
        }
        Map<String, Object> top = days.get(0);
        Map<String, Object> low = days.get(days.size() - 1);
        StringBuilder text = new StringBuilder(Words.weekday((int) top.get("weekday")) + " is your busiest day: on average " + Words.rupees((long) top.get("sales"))
                + " from " + Words.count((BigDecimal) top.get("orders")) + " orders, over the last eight weeks (" + span(p) + ").");
        if (days.size() > 1) {
            text.append(" The quietest is ").append(Words.weekday((int) low.get("weekday"))).append(" at ").append(Words.rupees((long) low.get("sales"))).append(".");
        }
        if (!hours.isEmpty()) {
            text.append(" The busiest hours are ").append(String.join(", ", hours.stream().map(h -> Words.hour((int) h.get("hour")) + "–" + Words.hour((int) h.get("hour") + 1)).toList()))
                    .append(".");
        }
        return new Worked(text.toString(), sources, days);
    }

    /** Last seven full days against the seven before, split into fewer orders versus smaller orders, then by dish, branch and day. */
    private Worked whySalesChanged(LocalDate today, Scope scope) {
        Period now = new Period(today.minusDays(7), today.minusDays(1));
        Period before = now.previous();
        Toolbox.Totals a = tools.totals(now, scope);
        Toolbox.Totals b = tools.totals(before, scope);
        List<Source> sources = new ArrayList<>(List.of(source("sales_totals", now, 1), source("sales_totals", before, 1)));
        if (a.sales() == 0 && b.sales() == 0) {
            return new Worked("There were no sales in the last two weeks to compare.", sources, List.of());
        }
        boolean down = a.sales() < b.sales();
        StringBuilder text = new StringBuilder("Sales for " + span(now) + " were " + Words.rupees(a.sales()));
        BigDecimal change = Toolbox.change(a.sales(), b.sales());
        if (a.sales() == b.sales()) {
            text.append(", the same as the week before.");
        } else {
            text.append(", ").append(down ? "down" : "up").append(change == null ? "" : " " + change.abs() + "%").append(" from ").append(Words.rupees(b.sales()))
                    .append(" the week before (").append(span(before)).append(").");
        }
        BigDecimal orders = Toolbox.change(a.orders(), b.orders());
        BigDecimal average = Toolbox.change(a.average(), b.average());
        text.append(" Orders went from ").append(Words.count(b.orders())).append(" to ").append(Words.count(a.orders()))
                .append(orders == null ? "" : " (" + signed(orders) + ")").append(" and the average order from ").append(Words.rupees(b.average())).append(" to ")
                .append(Words.rupees(a.average())).append(average == null ? "" : " (" + signed(average) + ")").append(".");
        if (orders != null && average != null && a.sales() != b.sales()) {
            boolean count = orders.abs().compareTo(average.abs()) >= 0;
            text.append(count ? (down ? " Fewer orders" : " More orders") : (down ? " Smaller orders" : " Bigger orders")).append(" explain most of the change.");
        }
        List<Map<String, Object>> dishes = tools.dishChanges(now, before, scope, down, 3);
        sources.add(new Source("dish_changes", Map.of("from", now.from().toString(), "to", now.to().toString(), "compareFrom", before.from().toString()), dishes.size()));
        if (!dishes.isEmpty()) {
            text.append(down ? "\nBiggest falls: " : "\nBiggest rises: ").append(String.join("; ", dishes.stream().map(d -> d.get("dish") + " " + signedRupees((long) d.get("revenueChange"))
                    + " (" + signedCount((long) d.get("platesChange")) + " plates)").toList())).append(".");
        }
        List<Map<String, Object>> branches = tools.branchChanges(now, before, scope);
        if (branches.size() > 1) {
            sources.add(source("branch_changes", now, branches.size()));
            Map<String, Object> mover = down ? branches.get(0) : branches.get(branches.size() - 1);
            long delta = (long) mover.get("sales") - (long) mover.get("previousSales");
            if (delta != 0) {
                text.append("\n").append(mover.get("branch")).append(" moved most: ").append(signedRupees(delta)).append(".");
            }
        }
        List<Map<String, Object>> daysNow = tools.salesByDay(now, scope);
        List<Map<String, Object>> daysBefore = tools.salesByDay(before, scope);
        sources.add(source("sales_by_day", new Period(before.from(), now.to()), daysNow.size() + daysBefore.size()));
        int worst = -1;
        long worstDelta = 0;
        for (int i = 0; i < Math.min(daysNow.size(), daysBefore.size()); i++) {
            long delta = (long) daysNow.get(i).get("sales") - (long) daysBefore.get(i).get("sales");
            if (down ? delta < worstDelta : delta > worstDelta) {
                worstDelta = delta;
                worst = i;
            }
        }
        if (worst >= 0) {
            LocalDate d = LocalDate.parse((String) daysNow.get(worst).get("day"));
            text.append("\n").append(d.getDayOfWeek().getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH)).append(" ").append(DAY.format(d)).append(down ? " fell most: " : " rose most: ")
                    .append(Words.rupees((long) daysNow.get(worst).get("sales"))).append(" against ").append(Words.rupees((long) daysBefore.get(worst).get("sales"))).append(".");
        }
        if (a.cancelled() != b.cancelled()) {
            text.append("\nCancelled orders went from ").append(Words.count(b.cancelled())).append(" to ").append(Words.count(a.cancelled())).append(".");
        }
        List<Map<String, Object>> rows = new ArrayList<>(daysNow);
        return new Worked(text.toString(), sources, rows);
    }

    private static String signed(BigDecimal percent) {
        return (percent.signum() > 0 ? "+" : "") + percent + "%";
    }

    private static String signedRupees(long paise) {
        return (paise > 0 ? "+" : "") + Words.rupees(paise);
    }

    private static String signedCount(long n) {
        return (n > 0 ? "+" : "") + n;
    }
}
