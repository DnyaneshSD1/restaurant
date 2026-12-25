package com.platform.ai;

import static org.assertj.core.api.Assertions.assertThat;

import com.platform.analytics.Rollups;
import com.platform.support.Caller;
import com.platform.support.ScriptedModel;
import com.platform.support.ShopTest;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;

/**
 * Elite Plus insights over four weeks of history. History is written straight into the summary tables and the stock
 * ledger, as the summary job and the kitchen would have left them, two or more days back so nothing today disturbs it.
 */
class InsightsTest extends ShopTest {
    private static final LocalDate TODAY = LocalDate.now(ZoneId.of("Asia/Kolkata"));
    @Autowired Rollups rollups;
    @Autowired ScriptedModel model;
    private String biryani;
    private String thali;
    private String paneer;
    private String kulfi;
    private String soup;
    private String naan;
    private String dal;
    private String table;
    private Caller waiter;

    @BeforeEach
    void eliteRestaurantWithHistory() {
        owner.sql("UPDATE subscription SET plan_code = 'ELITE_PLUS' WHERE tenant_id = ?").param(tenant).update();
        String mains = category("Mains");
        biryani = dish(mains, "Biryani", 30000);
        thali = dish(mains, "Thali", 20000);
        paneer = dish(mains, "Paneer Tikka", 25000);
        kulfi = dish(mains, "Kulfi", 8000);
        soup = dish(mains, "Tomato Soup", 10000);
        naan = dish(mains, "Naan", 4000);
        dal = dish(mains, "Dal", 18000);
        table = table("T1");
        waiter = signedIn(employee("WAITER", branch));
        for (int back = 2; back <= 56; back++) {
            boolean recent = back <= 29;
            LocalDate day = TODAY.minusDays(back);
            if (recent) {
                sold(biryani, day, 40, 30000, 21000);
                sold(thali, day, 20, 20000, 8000);
                sold(paneer, day, 15, 25000, 10000);
                sold(kulfi, day, 3, 8000, 1600);
                if (back % 4 == 0) {
                    sold(soup, day, 1, 10000, null);
                }
                for (int hour = 12; hour <= 22; hour++) {
                    boolean rush = day.getDayOfWeek().getValue() == 6 && hour >= 19 && hour <= 21;
                    busy(day, hour, rush ? 15 : 4);
                }
            } else {
                sold(soup, day, 1, 10000, null);
            }
        }
    }

    @AfterEach
    void modelOff() {
        model.on = false;
    }

    private void sold(String item, LocalDate day, int plates, long price, Integer cost) {
        owner.sql("""
                INSERT INTO item_daily (tenant_id, branch_id, menu_item_id, day, quantity, revenue_paise, ingredient_cost_paise, costed_quantity, orders)
                VALUES (?, ?::uuid, ?::uuid, ?, ?, ?, ?, ?, ?)""")
                .param(tenant).param(branch).param(item).param(day).param(plates).param(plates * price).param(cost == null ? null : (long) plates * cost)
                .param(cost == null ? 0 : plates).param(plates).update();
    }

    private void busy(LocalDate day, int hour, int orders) {
        owner.sql("""
                INSERT INTO sales_hourly (tenant_id, branch_id, hour, orders, cancelled, gross_paise, discount_paise, tax_paise)
                VALUES (?, ?::uuid, (?::date + make_interval(hours => ?)) AT TIME ZONE 'Asia/Kolkata', ?, 0, ?, 0, 0)""")
                .param(tenant).param(branch).param(day).param(hour).param(orders).param(orders * 50000L).update();
    }

    private String ingredient(String name, String unit) {
        return boss.post("/ingredients", Map.of("name", name, "baseUnit", unit)).ok().text("$.data.id");
    }

    private void moved(String ingredient, String kind, double quantity, double unitCost, int daysBack, UUID source) {
        String sourceType = switch (kind) {
            case "RECEIPT" -> "RECEIPT_LINE";
            case "WASTE" -> "WASTE";
            default -> "ORDER_ITEM";
        };
        owner.sql("""
                INSERT INTO stock_movement (tenant_id, branch_id, ingredient_id, kind, quantity, source_type, source_id, reason, at, unit_cost_paise)
                VALUES (?, ?::uuid, ?::uuid, ?, ?, ?, ?, ?, now() - make_interval(days => ?), ?)""")
                .param(tenant).param(branch).param(ingredient).param(kind).param(quantity).param(sourceType).param(source == null ? UUID.randomUUID() : source)
                .param("WASTE".equals(kind) ? "Went off" : null).param(daysBack).param(unitCost).update();
    }

    private String ordered(String... dishes) {
        Map<String, Object> input = new java.util.HashMap<>(dineIn(table, dishes[0], 1));
        input.put("lines", java.util.Arrays.stream(dishes).map(d -> Map.of("menuItemId", d, "quantity", 1)).toList());
        return order(waiter, input).ok().text("$.data.id");
    }

    private List<Map<String, Object>> open() {
        return boss.post("/insights/recommendations/refresh", null).ok().read("$.data");
    }

    private Map<String, Object> find(List<Map<String, Object>> list, String kind) {
        return list.stream().filter(r -> kind.equals(r.get("kind"))).findFirst().orElseThrow(() -> new AssertionError("No " + kind + " in " + list));
    }

    @Test
    @SuppressWarnings("unchecked")
    void suggestionsComeFromTheRestaurantsOwnFiguresWithTheirEvidence() {
        String tomato = ingredient("Tomato", "g");
        String rice = ingredient("Basmati Rice", "g");
        moved(tomato, "RECEIPT", 20000, 4, 20, null);
        moved(tomato, "CONSUME", -10000, 4, 10, null);
        moved(tomato, "WASTE", -6000, 4, 5, null);
        moved(rice, "RECEIPT", 50000, 1.2, 10, null);
        moved(rice, "CONSUME", -1000, 1.2, 3, null);
        for (int i = 0; i < 10; i++) {
            ordered(naan, dal);
            ordered(thali);
            ordered(paneer);
        }
        owner.sql("UPDATE orders SET created_at = now() - interval '1 day' WHERE tenant_id = ?").param(tenant).update();

        List<Map<String, Object>> found = open();
        Map<String, Object> price = find(found, "PRICE_UP");
        assertThat(price.get("headline")).isEqualTo("Biryani is one of your best sellers but keeps only 30% after ingredients. Try ₹15 more.");
        Map<String, Object> evidence = (Map<String, Object>) price.get("evidence");
        assertThat(evidence).containsEntry("menuItemId", biryani).containsEntry("costPerPlate", 21000).containsEntry("marginPercent", 30.0).containsEntry("medianMarginPercent", 60.0);
        assertThat((String) evidence.get("basis")).contains("Top quarter by plates sold");
        assertThat(price.get("level")).isEqualTo("HIGH");
        assertThat(find(found, "PROMOTE").get("headline")).isEqualTo("Kulfi keeps 80% after ingredients but sells less than most dishes. Feature it or suggest it with mains.");
        assertThat(find(found, "SLOW_ITEM").get("headline")).isEqualTo("Tomato Soup sold 7 in the last four weeks, down from 27. Consider changing it or taking it off the menu.");
        assertThat((String) find(found, "COMBO").get("headline")).startsWith("Dal and Naan were ordered together 10 times, 3.0× more than chance.").doesNotContain("Thali");
        assertThat((String) find(found, "STAFFING").get("headline")).startsWith("Saturdays 7 pm–10 pm at Indiranagar average 15 orders an hour");
        assertThat((String) find(found, "WASTAGE").get("headline")).isEqualTo("Tomato at Indiranagar: ₹240 thrown away in four weeks, 60% of what dishes used. Check storage, portions and order size.");
        assertThat((String) find(found, "REDUCE_PURCHASE").get("headline")).isEqualTo("Indiranagar holds 49 kg of Basmati Rice and bought 50 kg in four weeks; that is 1372 days at the current rate. Buy less next time.");
        assertThat(found).noneMatch(r -> "PRICE_UP".equals(r.get("kind")) && ((String) r.get("headline")).startsWith("Thali"));

        // Dismissed suggestions stay away for 30 days; done ones move to their own list.
        String combo = (String) find(found, "COMBO").get("id");
        boss.post("/insights/recommendations/" + combo + "/dismiss", null).ok().is("$.data.kind", "COMBO");
        boss.get("/insights/recommendations?status=DISMISSED").ok().is("$.data.length()", 1).is("$.data[0].id", combo);
        boss.post("/insights/recommendations/" + combo + "/apply", null).refused(409, "CONFLICT");
        String staffing = (String) find(found, "STAFFING").get("id");
        boss.post("/insights/recommendations/" + staffing + "/apply", null).ok();
        owner.sql("UPDATE recommendation SET refreshed_at = now() - interval '10 minutes' WHERE tenant_id = ?").param(tenant).update();
        List<Map<String, Object>> again = open();
        assertThat(again).noneMatch(r -> "COMBO".equals(r.get("kind")) || "STAFFING".equals(r.get("kind"))).anyMatch(r -> "PRICE_UP".equals(r.get("kind")));
        assertThat(again.stream().filter(r -> "PRICE_UP".equals(r.get("kind"))).count()).isEqualTo(1); // remade, not doubled
        boss.get("/insights/recommendations?status=APPLIED").ok().is("$.data.length()", 1).is("$.data[0].kind", "STAFFING");
        boss.get("/insights/recommendations?status=ANY").refused(422, "VALIDATION_FAILED");

        // A finding that stops being true goes away at the next refresh.
        owner.sql("DELETE FROM item_daily WHERE tenant_id = ? AND menu_item_id = ?::uuid").param(tenant).param(soup).update();
        owner.sql("UPDATE recommendation SET refreshed_at = now() - interval '10 minutes' WHERE tenant_id = ?").param(tenant).update();
        assertThat(open()).noneMatch(r -> "SLOW_ITEM".equals(r.get("kind")));

        // Another restaurant cannot see or touch them.
        UUID other = newRestaurant("Elsewhere", "ELITE_PLUS");
        Caller stranger = signedIn(newMember(other, "OWNER"));
        stranger.get("/insights/recommendations").ok().is("$.data.length()", 0);
        String price2 = (String) find(again, "PRICE_UP").get("id");
        stranger.post("/insights/recommendations/" + price2 + "/dismiss", null).refused(409, "CONFLICT");
    }

    @Test
    void forecastsShowOnlyWhenTheyBeatLastWeekAndDriveThePurchasePlan() {
        String paneerCheese = ingredient("Paneer", "g");
        String oil = ingredient("Oil", "ml");
        // Ten plates of Biryani over the last weeks used 150 g paneer and 20 ml oil each.
        for (int i = 0; i < 10; i++) {
            String o = ordered(biryani);
            owner.sql("UPDATE orders SET created_at = now() - make_interval(days => ?) WHERE id = ?::uuid").param(2 + i).param(o).update();
            UUID line = owner.sql("SELECT id FROM order_item WHERE order_id = ?::uuid").param(o).query(UUID.class).single();
            moved(paneerCheese, "CONSUME", -150, 3, 2 + i, line);
            moved(oil, "CONSUME", -20, 0.2, 2 + i, line);
        }
        moved(paneerCheese, "RECEIPT", 3000, 3, 15, null);
        LocalDate tomorrow = TODAY.plusDays(1);
        forecast(biryani, tomorrow, 40, 34, 46, 3.1, 5.2);
        forecast(thali, tomorrow, 20, 15, 25, 6.0, 4.0); // worse than last week: held back
        forecast(biryani, tomorrow.plusDays(1), 42, 36, 48, 3.1, 5.2);

        boss.get("/insights/forecasts").ok().is("$.data.day", tomorrow.toString()).is("$.data.items.length()", 1).is("$.data.held", 1)
                .is("$.data.items[0].name", "Biryani").is("$.data.items[0].expected", 40.0).is("$.data.items[0].confidence", "HIGH")
                .is("$.data.items[0].explanation", "Based on 56 open days of sales.").is("$.data.lastRun", null);
        boss.get("/insights/forecasts?day=" + TODAY.plusDays(2)).ok().is("$.data.items[0].expected", 42.0);
        boss.get("/insights/forecasts?day=" + TODAY.plusDays(9)).refused(422, "VALIDATION_FAILED");

        // 46 plates at the high end × 150 g = 6.9 kg paneer, less 1.5 kg left; oil 920 ml with none in stock.
        boss.get("/insights/purchase-plan?branchId=" + branch).ok().is("$.data.branch", "Indiranagar").is("$.data.dishesCovered", 1)
                .is("$.data.ingredients[0].name", "Paneer").is("$.data.ingredients[0].highUse", 6900).is("$.data.ingredients[0].onHand", 1500)
                .is("$.data.ingredients[0].buy", 5400).is("$.data.ingredients[0].expectedUse", 6000)
                .is("$.data.ingredients[1].name", "Oil").is("$.data.ingredients[1].buy", 920)
                .is("$.data.uncovered[0]", "Thali");

        // The restock suggestion lists tomorrow's buying.
        List<Map<String, Object>> found = open();
        assertThat((String) find(found, "RESTOCK").get("headline")).isEqualTo("For tomorrow at Indiranagar, buy Paneer 5.4 kg, Oil 920 ml.");

        // The assistant uses the same plan.
        boss.post("/assistant/questions", Map.of("questionId", "BUY_TOMORROW")).ok()
                .is("$.data.text", "Indiranagar, " + tomorrow.format(java.time.format.DateTimeFormatter.ofPattern("d MMM", java.util.Locale.ENGLISH)) + ":"
                        + "\n• Paneer: buy 5.4 kg (have 1.5 kg, may use up to 6.9 kg)\n• Oil: buy 920 ml (have 0 ml, may use up to 920 ml)"
                        + "\nNot counted, as they have no reliable forecast: Thali, Paneer Tikka, Kulfi, Tomato Soup.\nAmounts cover the high end of each dish's forecast range.")
                .is("$.data.sources[0].tool", "purchase_plan");
    }

    private void forecast(String item, LocalDate day, double expected, double low, double high, double error, double baseline) {
        owner.sql("""
                INSERT INTO forecast (tenant_id, branch_id, menu_item_id, for_day, made_on, expected, low, high, model, model_error, baseline_error, explanation, history_days)
                VALUES (?, ?::uuid, ?::uuid, ?, ?, ?, ?, ?, 'weekday-smoothing-v1', ?, ?, 'Based on 56 open days of sales.', 56)""")
                .param(tenant).param(branch).param(item).param(day).param(TODAY).param(expected).param(low).param(high).param(error).param(baseline).update();
    }

    @Test
    void theSetQuestionsAreAnsweredFromTheData() {
        boss.get("/assistant/questions").ok().is("$.data.modelConnected", false).is("$.data.questionsLeft", 300).is("$.data.questions.length()", 6)
                .is("$.data.questions[5].text", "Why did sales decrease this week?");

        Caller.Reply best = boss.post("/assistant/questions", Map.of("questionId", "BEST_SELLERS_MONTH")).ok().is("$.data.answeredBy", "platform").is("$.data.questionsLeft", 300);
        if (TODAY.getDayOfMonth() > 2) {
            assertThat(best.text("$.data.text")).contains("1. Biryani: ").contains(" plates, ₹");
        } else {
            assertThat(best.text("$.data.text")).startsWith("No dishes have sold yet this month");
        }
        Caller.Reply margin = boss.post("/assistant/questions", Map.of("questionId", "LOWEST_MARGIN")).ok().is("$.data.rows[0].dish", "Biryani").is("$.data.rows[0].marginPercent", 30.0);
        assertThat(margin.text("$.data.text"))
                .startsWith("Lowest margin after ingredients").contains("• Biryani: sells for ₹300, ingredients ₹210, keeps 30%").contains("1 dish has no known cost");
        assertThat(boss.post("/assistant/questions", Map.of("questionId", "BUSIEST_DAY")).ok().text("$.data.text")).startsWith("Saturday is your busiest day")
                .contains("The busiest hours are 7 pm–8 pm, 8 pm–9 pm, 9 pm–10 pm.");
        assertThat(boss.post("/assistant/questions", Map.of("questionId", "WHAT_TO_PROMOTE")).ok().text("$.data.text")).contains("Kulfi");
        assertThat(boss.post("/assistant/questions", Map.of("questionId", "BUY_TOMORROW")).ok().text("$.data.text")).startsWith("There is no forecast for tomorrow yet.");

        // Last week fell: two days had no Biryani at all.
        owner.sql("UPDATE item_daily SET quantity = 0, revenue_paise = 0, ingredient_cost_paise = 0, costed_quantity = 0 WHERE tenant_id = ? AND menu_item_id = ?::uuid AND day IN (?, ?)")
                .param(tenant).param(biryani).param(TODAY.minusDays(3)).param(TODAY.minusDays(4)).update();
        owner.sql("UPDATE sales_hourly SET orders = 1, gross_paise = 1000 WHERE tenant_id = ? AND (hour AT TIME ZONE 'Asia/Kolkata')::date IN (?, ?)")
                .param(tenant).param(TODAY.minusDays(3)).param(TODAY.minusDays(4)).update();
        String why = boss.post("/assistant/questions", Map.of("questionId", "WHY_SALES_CHANGED")).ok().text("$.data.text");
        assertThat(why).contains(", down ").contains("Fewer orders explain most of the change.").contains("Biggest falls: Biryani -₹36,000 (-120 plates)");
        assertThat(owner.sql("SELECT count(*) FROM ai_message WHERE tenant_id = ? AND kind = 'SET' AND model IS NULL").param(tenant).query(Long.class).single()).isEqualTo(6);

        boss.post("/assistant/questions", Map.of("questionId", "NOPE")).refused(422, "VALIDATION_FAILED");
        boss.post("/assistant/questions", Map.of()).refused(422, "VALIDATION_FAILED");
    }

    @Test
    void typedQuestionsNeedAModelAndCountAgainstTheAllowance() {
        boss.post("/assistant/questions", Map.of("question", "How did Biryani do?")).refused(503, "UNAVAILABLE")
                .is("$.message", "Typed questions need an AI model, and none is connected yet. Choose one of the set questions: they are answered from your own figures.");

        model.on = true;
        boss.get("/assistant/questions").ok().is("$.data.modelConnected", true);
        String conversation = boss.post("/assistant/questions", Map.of("question", "  How did Biryani do?  ")).ok().is("$.data.answeredBy", "scripted-test-model")
                .is("$.data.questionsLeft", 299).is("$.data.sources[0].tool", "best_sellers").text("$.data.conversationId");
        assertThat(model.offered).containsExactly("sales_by_day", "best_sellers", "weekdays", "profitability");
        Map<String, Object> saved = owner.sql("SELECT question, model, input_tokens, kind FROM ai_message WHERE tenant_id = ? AND conversation_id = ?::uuid").param(tenant).param(conversation)
                .query().singleRow();
        assertThat(saved).containsEntry("question", "How did Biryani do?").containsEntry("model", "scripted-test-model").containsEntry("input_tokens", 120).containsEntry("kind", "MODEL");

        // Tools run inside the asking restaurant: another restaurant's model call sees none of these dishes.
        UUID other = newRestaurant("Elsewhere", "ELITE_PLUS");
        Caller stranger = signedIn(newMember(other, "OWNER"));
        assertThat(stranger.post("/assistant/questions", Map.of("question", "Best sellers?")).ok().text("$.data.text")).contains("I found 0 dishes");

        owner.sql("UPDATE usage_counter SET used = 300 WHERE tenant_id = ? AND feature_code = 'ai.assistant'").param(tenant).update();
        boss.post("/assistant/questions", Map.of("question", "One more?")).refused(402, "USAGE_LIMIT_REACHED");
        boss.post("/assistant/questions", Map.of("questionId", "BUSIEST_DAY")).ok().is("$.data.questionsLeft", 0); // set questions stay free
    }

    @Test
    void insightsNeedEliteAndRevenueAccess() {
        boss.get("/insights/profitability").ok().is("$.data.items[0].name", "Biryani").is("$.data.items[0].costPerPlate", 21000).is("$.data.items[0].marginPercent", 30.0)
                .is("$.data.items[4].name", "Tomato Soup").is("$.data.items[4].costPerPlate", null);
        String customers = boss.get("/insights/customers").ok().body();
        assertThat(customers).contains("\"customers\":0").doesNotContain("phone");
        ordered(thali);
        boss.get("/insights/customers").ok().is("$.data.guestOrders", 1).is("$.data.byFulfilment[0].key", "DINE_IN");

        Caller manager = signedIn(employee("MANAGER", branch));
        manager.get("/insights/recommendations").refused(403, "FORBIDDEN");
        manager.post("/assistant/questions", Map.of("questionId", "BUSIEST_DAY")).refused(403, "FORBIDDEN");
        owner.sql("UPDATE subscription SET plan_code = 'ELITE' WHERE tenant_id = ?").param(tenant).update();
        boss.get("/insights/forecasts").refused(402, "FEATURE_NOT_IN_PLAN").is("$.requiredPlan", "ELITE_PLUS");
        boss.get("/assistant/questions").refused(402, "FEATURE_NOT_IN_PLAN");
        boss.get("/reports/sales?from=" + TODAY.minusDays(6) + "&to=" + TODAY).ok();
    }

    @Test
    void wordsReadAsAnIndianOwnerWouldSayThem() {
        assertThat(Words.rupees(10000000)).isEqualTo("₹1,00,000");
        assertThat(Words.rupees(123456789)).isEqualTo("₹12,34,567.89");
        assertThat(Words.count(999)).isEqualTo("999");
        assertThat(Words.rupees(124050)).isEqualTo("₹1,240.50");
        assertThat(Words.rupees(-2400000)).isEqualTo("-₹24,000");
        assertThat(Words.amount(new java.math.BigDecimal("2400"), "g")).isEqualTo("2.4 kg");
        assertThat(Words.amount(new java.math.BigDecimal("750"), "ml")).isEqualTo("750 ml");
        assertThat(Words.amount(new java.math.BigDecimal("2.2"), "pc")).isEqualTo("3 pc");
        assertThat(Words.hour(0)).isEqualTo("12 am");
        assertThat(Words.hour(12)).isEqualTo("12 pm");
        assertThat(Words.hour(22)).isEqualTo("10 pm");
        assertThat(Recommender.quantile(new double[] {6, 84, 420, 560, 1120}, 0.75)).isEqualTo(560.0);
        assertThat(Insights.confidence(new java.math.BigDecimal("3"), new java.math.BigDecimal("40"))).isEqualTo(AiData.Confidence.HIGH);
        assertThat(Insights.confidence(new java.math.BigDecimal("15"), new java.math.BigDecimal("20"))).isEqualTo(AiData.Confidence.LOW);
    }
}
