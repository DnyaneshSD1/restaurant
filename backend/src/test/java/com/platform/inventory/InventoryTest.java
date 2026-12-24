package com.platform.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import com.platform.support.Caller;
import com.platform.support.ShopTest;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

class InventoryTest extends ShopTest {
    private String paneer;
    private String butter;
    private String masala;
    private String table;
    private String chefOrder;
    private Caller chef;
    private Caller waiter;

    @BeforeEach
    void kitchenStores() {
        paneer = boss.post("/ingredients", Map.of("name", "Paneer", "baseUnit", "g")).ok().text("$.data.id");
        butter = boss.post("/ingredients", Map.of("name", "Butter", "baseUnit", "g")).ok().text("$.data.id");
        Map<String, Object> item = item(category("Mains"), "Paneer Butter Masala", 24000);
        item.put("variants", List.of(Map.of("name", "Half", "price", 14000), Map.of("name", "Full", "price", 24000)));
        masala = boss.post("/menu/items", item).ok().text("$.data.id");
        table = table("T1");
        chef = signedIn(employee("CHEF", branch));
        waiter = signedIn(employee("WAITER", branch));
    }

    private Caller.Reply keyed(Caller c, String path, Object body) {
        return c.send(HttpMethod.POST, path, body, r -> r.header("Idempotency-Key", UUID.randomUUID().toString()));
    }

    private String variant(String name) {
        return owner.sql("SELECT id::text FROM menu_item_variant WHERE menu_item_id = ?::uuid AND name = ?").param(masala).param(name).query(String.class).single();
    }

    private Map<String, Object> line(String ingredient, String quantity, String unit) {
        return Map.of("ingredientId", ingredient, "quantity", Double.valueOf(quantity), "unit", unit);
    }

    private void stockUp(String ingredient, String quantity, String unit) {
        keyed(boss, "/stock-movements", Map.of("branchId", branch, "ingredientId", ingredient, "kind", "ADJUST", "quantity", Double.valueOf(quantity), "unit", unit, "reason", "Opening count")).ok();
    }

    private Object held(String ingredient) {
        return boss.get("/branches/" + branch + "/stock").ok().read("$.data[?(@.ingredientId == '" + ingredient + "')].quantity");
    }

    private String placed(String variantName, int quantity) {
        Map<String, Object> in = new HashMap<>(dineIn(table, masala, quantity));
        in.put("lines", List.of(Map.of("menuItemId", masala, "variantId", variant(variantName), "quantity", quantity)));
        return order(waiter, in).ok().text("$.data.id");
    }

    @Test
    void ingredientsAreNamedOnceAndCountedOneWay() {
        boss.post("/ingredients", Map.of("name", "paneer", "baseUnit", "g")).refused(422, "VALIDATION_FAILED").is("$.fields[0].message", "There is already an ingredient called paneer.");
        boss.post("/ingredients", Map.of("name", "Milk", "baseUnit", "litre")).refused(422, "VALIDATION_FAILED");
        put(boss, "/ingredients/" + paneer, Map.of("name", "Fresh paneer", "baseUnit", "g")).ok().is("$.data.name", "Fresh paneer");
        stockUp(paneer, "1", "kg");
        put(boss, "/ingredients/" + paneer, Map.of("name", "Fresh paneer", "baseUnit", "pc")).refused(422, "VALIDATION_FAILED");
        put(boss, "/ingredients/" + butter, Map.of("name", "Butter", "baseUnit", "g", "archived", true)).ok().is("$.data.archived", true);
        boss.get("/ingredients").ok().is("$.data[1].name", "Butter").is("$.data[1].archived", true);
        boss.get("/branches/" + branch + "/stock").ok().is("$.data.length()", 1);
        keyed(boss, "/stock-movements", Map.of("branchId", branch, "ingredientId", paneer, "kind", "WASTE", "quantity", 1, "unit", "l", "reason", "x")).refused(422, "VALIDATION_FAILED")
                .is("$.fields[0].message", "Fresh paneer is measured by weight. Use g or kg.");
        chef.get("/ingredients").refused(403, "FORBIDDEN");
    }

    @Test
    void aSizeUsesItsOwnRecipeOrTheDishesAndTheKitchenTakesStockOnce() {
        put(boss, "/menu/items/" + masala + "/recipe", Map.of("lines", List.of(line(paneer, "100", "g"), line(butter, "20", "g")))).ok();
        put(boss, "/menu/items/" + masala + "/recipe", Map.of("variantId", variant("Full"), "lines", List.of(line(paneer, "0.2", "kg"), line(butter, "30", "g")))).ok()
                .is("$.data.variantName", "Full").is("$.data.lines[0].name", "Butter").is("$.data.lines[0].quantity", 30).is("$.data.lines[1].quantity", 200);
        put(boss, "/menu/items/" + masala + "/recipe", Map.of("lines", List.of(line(paneer, "1", "g"), line(paneer, "2", "g")))).refused(422, "VALIDATION_FAILED");
        boss.get("/menu/items/" + masala + "/recipe").ok().is("$.data.length()", 2).is("$.data[1].variantName", "Full");
        stockUp(paneer, "2", "kg");
        stockUp(butter, "500", "g");

        String half = placed("Half", 2);
        String full = placed("Full", 1);
        move(chef, half, "ACCEPTED", null, 1).ok();
        move(chef, full, "ACCEPTED", null, 1).ok();
        // Half uses the dish's recipe: 2 × 100 g; Full its own: 200 g. 2000 - 200 - 200 = 1600
        assertThat(held(paneer)).asString().isEqualTo("[1600]");
        assertThat(held(butter)).asString().isEqualTo("[430]");
        move(chef, half, "PREPARING", null, 2).ok();
        move(boss, half, "CANCELLED", "Guest left", 3).ok();
        // The paneer comes back, and goes out again as waste, because it was already cooking.
        assertThat(held(paneer)).asString().isEqualTo("[1600]");
        boss.get("/stock-movements?branchId=" + branch + "&ingredientId=" + paneer).ok().is("$.data[?(@.kind == 'WASTE')].quantity", List.of(-200))
                .is("$.data[?(@.kind == 'REVERSE')].quantity", List.of(200)).is("$.data[?(@.kind == 'WASTE')].reason", List.of("Cooked, then the order was cancelled"));
        move(chef, full, "REJECTED", "Burnt", 2).refused(422, "ILLEGAL_TRANSITION");
        move(boss, full, "CANCELLED", "Changed mind", 2).ok();
        assertThat(held(paneer)).asString().isEqualTo("[1800]"); // not yet cooked: simply returned
    }

    @Test
    void aBranchMayTakeStockOnlyWhenTheOrderIsCompleted() {
        put(boss, "/menu/items/" + masala + "/recipe", Map.of("lines", List.of(line(paneer, "100", "g")))).ok();
        put(boss, "/branches/" + branch, Map.of("name", "Indiranagar", "address", ADDRESS, "taxRegistrationId", tax, "status", "OPEN", "stockConsumeOn", "COMPLETED")).ok();
        String id = placed("Half", 1);
        move(chef, id, "ACCEPTED", null, 1).ok();
        move(chef, id, "PREPARING", null, 2).ok();
        move(chef, id, "READY", null, 3).ok();
        assertThat(held(paneer)).asString().isEqualTo("[0]");
        move(waiter, id, "COMPLETED", null, 4).ok();
        assertThat(held(paneer)).asString().isEqualTo("[-100]"); // a sale is never blocked by a late stock entry
    }

    @Test
    void onBasicNothingIsTakenAndTheScreensSayWhichPlanIsNeeded() {
        put(boss, "/menu/items/" + masala + "/recipe", Map.of("lines", List.of(line(paneer, "100", "g")))).ok();
        owner.sql("UPDATE subscription SET plan_code = 'BASIC' WHERE tenant_id = ?").param(tenant).update();
        String id = placed("Half", 1);
        move(chef, id, "ACCEPTED", null, 1).ok();
        assertThat(owner.sql("SELECT count(*) FROM stock_movement WHERE tenant_id = ?").param(tenant).query(Long.class).single()).isZero();
        boss.get("/ingredients").refused(402, "FEATURE_NOT_IN_PLAN").is("$.requiredPlan", "PRO");
    }

    @Test
    void wasteAndCountsNeedAReasonAndARepeatChangesNothing() {
        String key = UUID.randomUUID().toString();
        Map<String, Object> body = Map.of("branchId", branch, "ingredientId", paneer, "kind", "ADJUST", "quantity", 1.5, "unit", "kg", "reason", "Count");
        boss.send(HttpMethod.POST, "/stock-movements", body, r -> r.header("Idempotency-Key", key)).ok().is("$.data.quantity", 1500).is("$.data.sourceType", "COUNT");
        boss.send(HttpMethod.POST, "/stock-movements", body, r -> r.header("Idempotency-Key", key)).ok();
        assertThat(held(paneer)).asString().isEqualTo("[1500]");
        keyed(boss, "/stock-movements", Map.of("branchId", branch, "ingredientId", paneer, "kind", "WASTE", "quantity", 200, "unit", "g", "reason", "")).refused(422, "VALIDATION_FAILED");
        keyed(boss, "/stock-movements", Map.of("branchId", branch, "ingredientId", paneer, "kind", "WASTE", "quantity", -200, "unit", "g", "reason", "Dropped")).refused(422, "VALIDATION_FAILED");
        keyed(boss, "/stock-movements", Map.of("branchId", branch, "ingredientId", paneer, "kind", "WASTE", "quantity", 200, "unit", "g", "reason", "Dropped")).ok().is("$.data.quantity", -200);
        assertThat(owner.sql("SELECT count(*) FROM audit_log WHERE tenant_id = ? AND action = 'Recorded waste'").param(tenant).query(Long.class).single()).isEqualTo(1);
        Caller elsewhere = signedIn(employee("MANAGER", newBranch("Koramangala", "OPEN")));
        keyed(elsewhere, "/stock-movements", Map.of("branchId", branch, "ingredientId", paneer, "kind", "WASTE", "quantity", 1, "unit", "g", "reason", "x")).refused(404, "NOT_FOUND");
        signedIn(newMember(newRestaurant("Other", "ELITE"), "OWNER")).get("/branches/" + branch + "/stock").refused(404, "NOT_FOUND");
    }

    @Test
    void fallingToTheReorderLevelTellsTheStockKeepersOnce() {
        Person keeper = employee("MANAGER", branch);
        stockUp(paneer, "1", "kg");
        put(boss, "/branches/" + branch + "/stock/" + paneer, Map.of("reorderLevel", 500)).ok().is("$.data.reorderLevel", 500).is("$.data.low", false);
        keyed(boss, "/stock-movements", Map.of("branchId", branch, "ingredientId", paneer, "kind", "WASTE", "quantity", 600, "unit", "g", "reason", "Spoiled")).ok();
        keyed(boss, "/stock-movements", Map.of("branchId", branch, "ingredientId", paneer, "kind", "WASTE", "quantity", 100, "unit", "g", "reason", "Spoiled")).ok();
        List<String> alerts = owner.sql("SELECT payload::text FROM outbox_event WHERE tenant_id = ? AND type = 'StockLow'").param(tenant).query(String.class).list();
        assertThat(alerts).hasSize(1);
        assertThat(alerts.getFirst()).contains("stock.low", keeper.id().toString(), "Paneer", "400 g", "Indiranagar");
        boss.get("/inventory/alerts").ok().is("$.data.low[0].name", "Paneer").is("$.data.low[0].quantity", 300).is("$.data.low[0].branchName", "Indiranagar");
        stockUp(paneer, "1", "kg");
        boss.get("/inventory/alerts").ok().is("$.data.low.length()", 0);
    }

    @Test
    void stockSentToAnotherBranchArrivesWithItsValueOrComesBack() {
        String second = newBranch("Koramangala", "OPEN");
        // Bought at 30 paise a gram through a supplier would be usual; a count at zero cost then a receipt is simpler here.
        owner.sql("INSERT INTO stock_movement (tenant_id, branch_id, ingredient_id, kind, quantity, unit_cost_paise, source_type, source_id) VALUES (?, ?::uuid, ?::uuid, 'RECEIPT', 2000, 0.30, 'RECEIPT_LINE', gen_random_uuid())")
                .param(tenant).param(branch).param(paneer).update();
        Caller.Reply sent = keyed(boss, "/stock-transfers", Map.of("fromBranchId", branch, "toBranchId", second, "lines", List.of(line(paneer, "0.5", "kg")), "note", "Weekend rush"))
                .ok().is("$.data.status", "SENT").is("$.data.toBranch", "Koramangala").is("$.data.lines[0].quantity", 500);
        String id = sent.text("$.data.id");
        assertThat(held(paneer)).asString().isEqualTo("[1500]");
        Caller there = signedIn(employee("MANAGER", second));
        there.post("/stock-transfers/" + id + "/cancel", Map.of("reason", "Not mine")).refused(404, "NOT_FOUND");
        there.post("/stock-transfers/" + id + "/receive", null).ok().is("$.data.status", "RECEIVED");
        there.post("/stock-transfers/" + id + "/receive", null).ok();
        there.get("/branches/" + second + "/stock").ok().is("$.data[?(@.name == 'Paneer')].quantity", List.of(500)).is("$.data[?(@.name == 'Paneer')].value", List.of(150))
                .is("$.data[?(@.name == 'Paneer')].unitCost", List.of(0.3));
        boss.post("/stock-transfers/" + id + "/cancel", Map.of("reason", "Too late")).refused(422, "ILLEGAL_TRANSITION");

        String back = keyed(boss, "/stock-transfers", Map.of("fromBranchId", branch, "toBranchId", second, "lines", List.of(line(paneer, "100", "g")))).ok().text("$.data.id");
        boss.post("/stock-transfers/" + back + "/cancel", Map.of("reason", "Van broke down")).ok().is("$.data.status", "CANCELLED");
        assertThat(held(paneer)).asString().isEqualTo("[1500]");
        boss.get("/stock-transfers?branchId=" + second).ok().is("$.data.length()", 2);
        keyed(boss, "/stock-transfers", Map.of("fromBranchId", branch, "toBranchId", branch, "lines", List.of(line(paneer, "1", "g")))).refused(422, "VALIDATION_FAILED");
    }

    @Test
    void theReportAddsUpFromOpeningToClosing() {
        put(boss, "/menu/items/" + masala + "/recipe", Map.of("lines", List.of(line(paneer, "100", "g")))).ok();
        owner.sql("INSERT INTO stock_movement (tenant_id, branch_id, ingredient_id, kind, quantity, unit_cost_paise, source_type, source_id, at) VALUES (?, ?::uuid, ?::uuid, 'RECEIPT', 1000, 0.40, 'RECEIPT_LINE', gen_random_uuid(), now() - interval '3 days')")
                .param(tenant).param(branch).param(paneer).update();
        owner.sql("INSERT INTO stock_movement (tenant_id, branch_id, ingredient_id, kind, quantity, unit_cost_paise, source_type, source_id) VALUES (?, ?::uuid, ?::uuid, 'RECEIPT', 1000, 0.40, 'RECEIPT_LINE', gen_random_uuid())")
                .param(tenant).param(branch).param(paneer).update();
        String id = placed("Half", 3);
        move(chef, id, "ACCEPTED", null, 1).ok();
        keyed(boss, "/stock-movements", Map.of("branchId", branch, "ingredientId", paneer, "kind", "WASTE", "quantity", 50, "unit", "g", "reason", "Dropped")).ok();
        LocalDate today = LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"));
        boss.get("/inventory/report?branchId=" + branch + "&from=" + today + "&to=" + today).ok()
                .is("$.data.rows[?(@.name == 'Paneer')].opening", List.of(1000)).is("$.data.rows[?(@.name == 'Paneer')].received", List.of(1000))
                .is("$.data.rows[?(@.name == 'Paneer')].used", List.of(300)).is("$.data.rows[?(@.name == 'Paneer')].wasted", List.of(50))
                .is("$.data.rows[?(@.name == 'Paneer')].closing", List.of(1650))
                .is("$.data.usedValue", 120).is("$.data.wastedValue", 20).is("$.data.receivedValue", 400).is("$.data.stockValue", 660);
        boss.get("/inventory/report?branchId=" + branch + "&from=" + today + "&to=" + today.minusDays(1)).refused(422, "VALIDATION_FAILED");
        owner.sql("UPDATE subscription SET plan_code = 'PRO' WHERE tenant_id = ?").param(tenant).update();
        boss.get("/inventory/report?branchId=" + branch + "&from=" + today + "&to=" + today).ok();
    }

    @Test
    void batchesNearTheirDateAreListed() {
        owner.sql("INSERT INTO stock_batch (tenant_id, branch_id, ingredient_id, batch_code, expires_on, unit_cost_paise) VALUES (?, ?::uuid, ?::uuid, 'B7', current_date + 2, 0.3)")
                .param(tenant).param(branch).param(paneer).update();
        owner.sql("INSERT INTO stock_movement (tenant_id, branch_id, ingredient_id, batch_id, kind, quantity, unit_cost_paise, source_type, source_id) SELECT tenant_id, branch_id, ingredient_id, id, 'RECEIPT', 800, 0.3, 'RECEIPT_LINE', gen_random_uuid() FROM stock_batch WHERE tenant_id = ?")
                .param(tenant).update();
        boss.get("/inventory/alerts?branchId=" + branch).ok().is("$.data.expiring[0].batchCode", "B7").is("$.data.expiring[0].received", 800).is("$.data.expiring[0].name", "Paneer");
    }
}
