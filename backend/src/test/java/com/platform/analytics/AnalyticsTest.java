package com.platform.analytics;

import static org.assertj.core.api.Assertions.assertThat;

import com.platform.support.Caller;
import com.platform.support.ShopTest;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;

class AnalyticsTest extends ShopTest {
    private static final LocalDate TODAY = LocalDate.now(ZoneId.of("Asia/Kolkata"));
    @Autowired Rollups rollups;
    private String dal;
    private String naan;
    private String table;
    private Caller waiter;
    private Caller cashier;
    private Caller chef;

    @BeforeEach
    void dinner() {
        String mains = category("Mains");
        dal = dish(mains, "Dal", 18050);
        naan = dish(mains, "Naan", 4000);
        table = table("T1");
        waiter = signedIn(employee("WAITER", branch));
        cashier = signedIn(employee("CASHIER", branch));
        chef = signedIn(employee("CHEF", branch));
    }

    private String served(int dals, int naans) {
        Map<String, Object> input = new HashMap<>(dineIn(table, dal, dals));
        List<Map<String, Object>> lines = new ArrayList<>(List.of(Map.of("menuItemId", dal, "quantity", dals)));
        if (naans > 0) {
            lines.add(Map.of("menuItemId", naan, "quantity", naans));
        }
        input.put("lines", lines);
        String id = order(waiter, input).ok().text("$.data.id");
        move(chef, id, "ACCEPTED", null, 1).ok();
        move(chef, id, "PREPARING", null, 2).ok();
        move(chef, id, "READY", null, 3).ok();
        return id;
    }

    /** Bills an order and takes the whole amount by UPI, which settles it. Returns the bill's total. */
    private long paid(String order) {
        Caller.Reply bill = cashier.send(HttpMethod.POST, "/bills", Map.of("branchId", branch, "orderIds", List.of(order)), r -> r.header("Idempotency-Key", UUID.randomUUID().toString())).ok();
        String id = bill.text("$.data.id");
        long total = owner.sql("SELECT total_paise FROM bill WHERE id = ?::uuid").param(id).query(Long.class).single();
        cashier.send(HttpMethod.POST, "/bills/" + id + "/payments", Map.of("method", "UPI", "amount", total), r -> r.header("Idempotency-Key", UUID.randomUUID().toString())).ok();
        return total;
    }

    private long sales() {
        return owner.sql("SELECT coalesce(sum(total_paise), 0) FROM orders WHERE tenant_id = ? AND status NOT IN ('CANCELLED','REJECTED','REFUNDED')").param(tenant).query(Long.class).single();
    }

    private String range(LocalDate from, LocalDate to) {
        return "?from=" + from + "&to=" + to;
    }

    @Test
    void theDashboardShowsLiveFiguresAndOnlyTheWidgetsThePlanIncludes() {
        String first = served(2, 1);
        long taken = paid(first);
        String cancelled = order(waiter, dineIn(table, naan, 1)).ok().text("$.data.id");
        move(waiter, cancelled, "CANCELLED", "Mistake", 1).ok();
        order(waiter, dineIn(table, naan, 3)).ok();
        long sales = sales();

        boss.get("/dashboard").ok().is("$.data.from", TODAY.toString()).is("$.data.to", TODAY.toString())
                .is("$.data.sales", (int) sales).is("$.data.paid", (int) taken).is("$.data.bills", 1).is("$.data.orders", 3).is("$.data.completed", 1).is("$.data.cancelled", 1).is("$.data.pending", 1)
                .is("$.data.averageOrder", (int) Math.round(sales / 2.0)).is("$.data.netSales", 18050 * 2 + 4000 * 4)
                .is("$.data.bestSellers[0].name", "Naan").is("$.data.bestSellers[0].quantity", 4).is("$.data.bestSellers[1].name", "Dal")
                .is("$.data.previous.sales", 0).is("$.data.previous.from", TODAY.minusDays(1).toString())
                .is("$.data.trendBy", "HOUR").is("$.data.trend.length()", 24)
                .is("$.data.payments[0].method", "UPI").is("$.data.payments[0].amount", (int) taken)
                .is("$.data.lowStock.length()", 0).is("$.data.branches[0].name", "Indiranagar").is("$.data.branches[0].orders", 3)
                .is("$.data.staff[0].ordersTaken", 3).is("$.data.staff[1].paymentsTaken", 1).is("$.data.locked.length()", 0);
        List<Integer> hourly = boss.get("/dashboard").ok().read("$.data.trend[*].orders");
        assertThat(hourly.stream().mapToInt(Integer::intValue).sum()).isEqualTo(2); // cancelled orders are not sales

        owner.sql("UPDATE subscription SET plan_code = 'BASIC' WHERE tenant_id = ?").param(tenant).update();
        boss.get("/dashboard").ok().is("$.data.orders", 3).is("$.data.lowStock", null).is("$.data.branches", null).is("$.data.staff", null)
                .is("$.data.locked", List.of("inventory.alerts", "analytics.branch", "analytics.staff"));
        waiter.get("/dashboard").refused(403, "FORBIDDEN");
    }

    @Test
    void datesAreCheckedAndAManagerSeesOnlyTheirBranches() {
        served(1, 0);
        boss.get("/dashboard" + range(TODAY.minusDays(6), TODAY)).ok().is("$.data.trendBy", "DAY").is("$.data.trend.length()", 7).is("$.data.trend[6].orders", 1)
                .is("$.data.previous.from", TODAY.minusDays(13).toString());
        boss.get("/dashboard" + range(TODAY, TODAY.minusDays(1))).refused(422, "VALIDATION_FAILED").is("$.fields[0].field", "from");
        boss.get("/dashboard?to=" + TODAY.plusDays(1)).refused(422, "VALIDATION_FAILED").is("$.message", "Choose dates up to today.");
        boss.get("/dashboard" + range(TODAY.minusDays(40), TODAY)).refused(422, "VALIDATION_FAILED").is("$.message", "Choose at most 31 days at a time.");

        String other = newBranch("Koramangala", "OPEN");
        Caller manager = signedIn(employee("MANAGER", other));
        manager.get("/dashboard").ok().is("$.data.orders", 0).is("$.data.branches.length()", 1).is("$.data.branches[0].name", "Koramangala");
        manager.get("/dashboard?branchId=" + branch).refused(404, "NOT_FOUND");
        boss.get("/dashboard").ok().is("$.data.orders", 1).is("$.data.branches.length()", 2);
        boss.get("/dashboard?branchId=" + other).ok().is("$.data.orders", 0);
    }

    @Test
    void theSummaryJobFollowsOrdersIncludingLateChanges() {
        String o = order(waiter, dineIn(table, naan, 2)).ok().text("$.data.id");
        rollups.catchUp();
        Map<String, Object> row = owner.sql("SELECT sum(orders) AS orders, sum(cancelled) AS cancelled, sum(gross_paise)::bigint AS gross FROM sales_hourly WHERE tenant_id = ?")
                .param(tenant).query().singleRow();
        assertThat(row).containsEntry("orders", 1L).containsEntry("cancelled", 0L).containsEntry("gross", 8000L);
        assertThat(owner.sql("SELECT quantity FROM item_daily WHERE tenant_id = ? AND day = ?").param(tenant).param(TODAY).query(Integer.class).single()).isEqualTo(2);

        move(waiter, o, "CANCELLED", "Guest left", 1).ok();
        rollups.catchUp();
        row = owner.sql("SELECT sum(orders) AS orders, sum(cancelled) AS cancelled FROM sales_hourly WHERE tenant_id = ?").param(tenant).query().singleRow();
        assertThat(row).containsEntry("orders", 0L).containsEntry("cancelled", 1L);
        assertThat(owner.sql("SELECT count(*) FROM item_daily WHERE tenant_id = ?").param(tenant).query(Long.class).single()).isZero();
        assertThat(rollups.asOf()).isNotNull();
    }

    @Test
    void reportsCoverLongerPeriodsFromTheSummaryTables() {
        String trouble = dish(category("Sides"), "=Trouble, the dish", 5000);
        String lastWeek = served(1, 2);
        served(2, 1);
        order(waiter, dineIn(table, trouble, 1)).ok();
        owner.sql("UPDATE orders SET created_at = created_at - interval '7 days' WHERE id = ?::uuid").param(lastWeek).update();
        rollups.refresh(tenant, TODAY);
        rollups.refresh(tenant, TODAY.minusDays(7));

        String week = range(TODAY.minusDays(6), TODAY);
        boss.get("/reports/sales" + week).ok().is("$.data.by", "DAY").is("$.data.points.length()", 7).is("$.data.points[6].orders", 2)
                .is("$.data.total.orders", 2).is("$.data.total.gross", 18050 * 2 + 4000 + 5000).is("$.data.previousTotal.orders", 1);
        boss.get("/reports/sales" + range(TODAY, TODAY) + "&by=HOUR").ok().is("$.data.points.length()", 24);
        boss.get("/reports/sales" + week + "&by=HOUR").refused(422, "VALIDATION_FAILED").is("$.message", "Group by hour for up to two days.");
        boss.get("/reports/sales" + week + "&by=YEAR").refused(422, "VALIDATION_FAILED");

        boss.get("/reports/items" + week).ok().is("$.data.items[0].name", "Dal").is("$.data.items[0].quantity", 2).is("$.data.items[0].previousQuantity", 1)
                .is("$.data.items[0].change", 100.0).is("$.data.items.length()", 3).is("$.data.revenue", 18050 * 2 + 4000 + 5000);
        boss.get("/reports/branches" + week).ok().is("$.data.branches[0].name", "Indiranagar").is("$.data.branches[0].orders", 2);
        boss.get("/reports/peaks" + range(TODAY, TODAY)).ok().is("$.data.weekdays[0].weekday", TODAY.getDayOfWeek().getValue()).is("$.data.weekdays[0].days", 1);
        boss.get("/reports/staff" + week).ok().is("$.data.staff[0].ordersTaken", 2);
        boss.get("/reports/staff" + range(TODAY.minusDays(100), TODAY)).refused(422, "VALIDATION_FAILED");

        Caller.Reply file = boss.get("/reports/items/export" + week).ok();
        assertThat(file.raw.getContentType()).startsWith("text/csv");
        assertThat(file.raw.getHeader("Content-Disposition")).contains("dishes-" + TODAY.minusDays(6) + "-to-" + TODAY + ".csv");
        assertThat(file.body()).startsWith("\uFEFFDish,Category,Quantity").contains("Dal,Mains,2,1,361.00").contains("\"'=Trouble, the dish\",Sides,1");
        assertThat(boss.get("/reports/sales/export" + week).ok().body()).contains("Sales (₹)");

        Caller manager = signedIn(employee("MANAGER", branch));
        manager.get("/reports/sales" + week).refused(403, "FORBIDDEN");
        owner.sql("UPDATE subscription SET plan_code = 'PRO' WHERE tenant_id = ?").param(tenant).update();
        boss.get("/reports/sales" + week).refused(402, "FEATURE_NOT_IN_PLAN");
        boss.get("/reports/staff/export" + week).refused(402, "FEATURE_NOT_IN_PLAN");
    }

    @Test
    void csvCellsAreQuotedAndCannotRunAsFormulas() {
        assertThat(Csv.cell("=1+1")).isEqualTo("'=1+1");
        assertThat(Csv.cell("@cmd")).isEqualTo("'@cmd");
        assertThat(Csv.cell("Say \"hi\", please")).isEqualTo("\"Say \"\"hi\"\", please\"");
        assertThat(Csv.cell(null)).isEmpty();
        assertThat(Csv.cell(new java.math.BigDecimal("12.50"))).isEqualTo("12.50");
        assertThat(Csv.cell(-5)).isEqualTo("-5");
    }
}
