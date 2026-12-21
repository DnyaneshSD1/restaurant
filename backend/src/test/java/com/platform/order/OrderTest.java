package com.platform.order;

import static org.assertj.core.api.Assertions.assertThat;

import com.platform.support.Caller;
import com.platform.support.ShopTest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

class OrderTest extends ShopTest {
    private String mains;
    private String dal;
    private String table;
    private Caller waiter;

    @BeforeEach
    void setTheTable() {
        mains = category("Mains");
        dal = dish(mains, "Dal", 18050);
        table = table("T1");
        waiter = signedIn(employee("WAITER", branch));
    }

    private Map<String, Object> guestOrder(Caller guest, String code) {
        String session = guest.post("/qr/" + code + "/sessions", null).ok().text("$.data.sessionId");
        return new HashMap<>(Map.of("branchId", branch, "fulfilment", "DINE_IN", "tableSessionId", session, "lines", List.of(Map.of("menuItemId", dal, "quantity", 1))));
    }

    private long count(String sql) {
        return owner.sql(sql).param(tenant).query(Long.class).single();
    }

    @Test
    void theServerPricesTheOrderAndAddsGst() {
        Map<String, Object> tikka = item(mains, "Tikka", 1);
        String group = boss.post("/menu/addon-groups", Map.of("name", "Bread", "minChoices", 1, "maxChoices", 1, "addons", List.of(Map.of("name", "Naan", "price", 4000, "available", true), Map.of("name", "Roti", "price", 0, "available", false)))).ok().text("$.data.id");
        tikka.put("variants", List.of(Map.of("name", "Half", "price", 14000), Map.of("name", "Full", "price", 24000)));
        tikka.put("addonGroupIds", List.of(group));
        Caller.Reply made = boss.post("/menu/items", tikka).ok();
        Map<String, Object> line = new HashMap<>(Map.of("menuItemId", made.text("$.data.id"), "quantity", 2, "price", 1));
        Map<String, Object> input = new HashMap<>(Map.of("branchId", branch, "fulfilment", "TAKEAWAY", "total", 1, "lines", List.of(line, Map.of("menuItemId", dal, "quantity", 1))));
        waiter.post("/orders/quote", input).refused(422, "VALIDATION_FAILED").is("$.fields[0].field", "lines[0].variantId");
        line.put("variantId", made.text("$.data.variants[1].id"));
        waiter.post("/orders/quote", input).refused(422, "VALIDATION_FAILED").is("$.fields[0].field", "lines[0].addonIds");
        line.put("addonIds", List.of(made.text("$.data.addonGroups[0].addons[1].id")));
        waiter.post("/orders/quote", input).refused(422, "VALIDATION_FAILED");
        line.put("addonIds", List.of(made.text("$.data.addonGroups[0].addons[0].id")));
        // 2 × (24000 + 4000) + 18050 = 74050; half of 5% is 1851.25, rounded to 1851, twice
        waiter.post("/orders/quote", input).ok().is("$.data.subtotal", 74050).is("$.data.tax", 3702).is("$.data.total", 77752);
        order(waiter, input).ok().is("$.data.total", 77752).is("$.data.lines[0].name", "Tikka (Full)").is("$.data.lines[0].unitPrice", 28000).is("$.data.lines[0].choices[0]", "Naan").is("$.data.source", "WAITER");
    }

    @Test
    void aRestaurantOnTheCompositionSchemeChargesNoGst() {
        String registration = boss.post("/tax-registrations", Map.of("legalName", "Spice", "gstin", "29ABCDE1234F2Z4", "stateCode", "29", "scheme", "COMPOSITION")).ok().text("$.data.id");
        put(boss, "/branches/" + branch, Map.of("name", "Indiranagar", "address", ADDRESS, "taxRegistrationId", registration, "status", "OPEN")).ok();
        order(waiter, dineIn(table, dal, 1)).ok().is("$.data.tax", 0).is("$.data.total", 18050);
    }

    @Test
    void aRepeatedRequestReturnsTheFirstOrder() throws Exception {
        String key = UUID.randomUUID().toString();
        List<Callable<String>> same = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            same.add(() -> order(waiter, key, dineIn(table, dal, 1)).ok().text("$.data.id"));
        }
        try (var pool = Executors.newFixedThreadPool(6)) {
            List<String> ids = new ArrayList<>();
            for (Future<String> f : pool.invokeAll(same)) {
                ids.add(f.get());
            }
            assertThat(ids).hasSize(6).containsOnly(ids.getFirst());
        }
        assertThat(count("SELECT count(*) FROM orders WHERE tenant_id = ?")).isEqualTo(1);
        // Another person using the same key gets their own order, not a look at this one.
        order(boss, key, dineIn(table, dal, 2)).ok().is("$.data.lines[0].quantity", 2);
        order(waiter, "short", dineIn(table, dal, 1)).refused(400, "BAD_REQUEST");
        waiter.post("/orders", dineIn(table, dal, 1)).refused(400, "BAD_REQUEST");
    }

    @Test
    void numbersCountUpWithoutGapsWhenManyOrderAtOnce() throws Exception {
        List<Callable<String>> many = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            many.add(() -> order(waiter, dineIn(table, dal, 1)).ok().text("$.data.number"));
        }
        try (var pool = Executors.newFixedThreadPool(6)) {
            List<Integer> numbers = new ArrayList<>();
            for (Future<String> f : pool.invokeAll(many)) {
                numbers.add(Integer.parseInt(f.get().split("-")[1]));
            }
            assertThat(numbers).containsExactlyInAnyOrder(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12);
        }
    }

    @Test
    void anOrderMovesThroughTheHouseByPermission() {
        Caller chef = signedIn(employee("CHEF", branch));
        String id = order(waiter, dineIn(table, dal, 1)).ok().is("$.data.status", "CONFIRMED").is("$.data.version", 1).is("$.data.allowedNext", List.of("CANCELLED")).text("$.data.id");
        move(waiter, id, "ACCEPTED", null, 1).refused(403, "FORBIDDEN");
        move(chef, id, "READY", null, 1).refused(422, "ILLEGAL_TRANSITION");
        move(chef, id, "ACCEPTED", null, 0).refused(409, "CONFLICT");
        move(chef, id, "ACCEPTED", null, 1).ok().is("$.data.allowedNext", List.of("PREPARING"));
        move(waiter, id, "CANCELLED", "Guest left", 2).refused(403, "FORBIDDEN");
        move(chef, id, "PREPARING", null, 2).ok();
        move(chef, id, "READY", null, 3).ok();
        boss.post("/tables/" + table + "/clear", null).refused(409, "CONFLICT");
        move(waiter, id, "COMPLETED", null, 4).ok().is("$.data.allowedNext", List.of());
        boss.post("/tables/" + table + "/clear", null).ok();
        boss.get("/tables").ok().is("$.data[0].active", true);
        waiter.get("/orders/" + id + "/events").ok().is("$.data.length()", 6).is("$.data[5].to", "COMPLETED").is("$.data[5].actorName", "Asha Rao");
        assertThat(count("SELECT count(*) FROM outbox_event WHERE tenant_id = ? AND topic = 'order.events'")).isEqualTo(6);
        move(boss, id, "REFUNDED", "x", 5).refused(422, "ILLEGAL_TRANSITION");
    }

    @Test
    void cancellingNeedsAReasonAndIsAudited() {
        String id = order(waiter, dineIn(table, dal, 1)).ok().text("$.data.id");
        move(waiter, id, "CANCELLED", "  ", 1).refused(422, "VALIDATION_FAILED").is("$.fields[0].field", "reason");
        move(waiter, id, "CANCELLED", "Wrong table", 1).ok().is("$.data.statusReason", "Wrong table");
        assertThat(count("SELECT count(*) FROM audit_log WHERE tenant_id = ? AND action = 'Cancelled an order' AND reason = 'Wrong table'")).isEqualTo(1);
    }

    @Test
    void itemsAreAddedUntilTheKitchenAccepts() {
        String id = order(waiter, dineIn(table, dal, 1)).ok().text("$.data.id");
        Map<String, Object> more = Map.of("version", 1, "lines", List.of(Map.of("menuItemId", dal, "quantity", 1, "instructions", "No onion")));
        waiter.post("/orders/" + id + "/lines", more).ok().is("$.data.subtotal", 36100).is("$.data.tax", 1806).is("$.data.version", 2).is("$.data.lines[1].instructions", "No onion");
        waiter.post("/orders/" + id + "/lines", more).refused(409, "CONFLICT"); // the repeat of a lost reply adds nothing
        move(boss, id, "ACCEPTED", null, 2).ok();
        waiter.post("/orders/" + id + "/lines", Map.of("version", 3, "lines", List.of(Map.of("menuItemId", dal, "quantity", 1)))).refused(422, "ILLEGAL_TRANSITION");
    }

    @Test
    void aGuestOrdersFromTheTableAndWaitsForConfirmation() {
        String code = qr(Map.of("tableId", table));
        Caller guest = guest();
        Map<String, Object> input = guestOrder(guest, code);
        String id = order(guest, input).ok().is("$.data.status", "CREATED").is("$.data.source", "QR").is("$.data.tableLabel", "T1").is("$.data.allowedNext", List.of("CANCELLED")).text("$.data.id");
        guest.get("/orders/" + id).ok();
        guest().get("/orders/" + id).refused(404, "NOT_FOUND");
        move(guest, id, "CONFIRMED", null, 0).refused(403, "FORBIDDEN");
        guest.get("/orders").refused(403, "FORBIDDEN");
        waiter.get("/orders?live=true").ok().is("$.data[0].id", id);
        move(waiter, id, "CONFIRMED", null, 0).ok();
        move(guest, id, "CANCELLED", null, 1).refused(403, "FORBIDDEN");
        String second = order(guest, input).ok().text("$.data.id");
        move(guest, second, "CANCELLED", null, 0).ok().is("$.data.status", "CANCELLED");
    }

    @Test
    void aGuestCannotFloodTheKitchenOrReachAClosedVisit() {
        String code = qr(Map.of("tableId", table));
        Caller guest = guest();
        Map<String, Object> input = guestOrder(guest, code);
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            ids.add(order(guest, input).ok().text("$.data.id"));
        }
        order(guest, input).refused(409, "CONFLICT");
        ids.forEach(id -> move(guest, id, "CANCELLED", null, 0).ok());
        boss.post("/tables/" + table + "/clear", null).ok();
        order(guest, input).refused(422, "VALIDATION_FAILED").is("$.fields[0].field", "tableSessionId");
        input.put("fulfilment", "DELIVERY");
        order(guest, input).refused(422, "VALIDATION_FAILED");
    }

    @Test
    void soldOutItemsAreNamedInTheQuoteAndRefusedInTheOrder() {
        put(boss, "/branches/" + branch + "/menu-items/" + dal, Map.of("menuItemId", dal, "available", false)).ok();
        waiter.post("/orders/quote", dineIn(table, dal, 1)).ok().is("$.data.unavailable[0]", dal).is("$.data.total", 0);
        order(waiter, dineIn(table, dal, 1)).refused(422, "VALIDATION_FAILED").is("$.fields[0].field", "lines");
    }

    @Test
    void ordersStayInTheirBranchAndRestaurant() {
        String id = order(waiter, dineIn(table, dal, 1)).ok().text("$.data.id");
        Caller elsewhere = signedIn(employee("WAITER", newBranch("Koramangala", "OPEN")));
        elsewhere.get("/orders").ok().is("$.data.length()", 0);
        elsewhere.get("/orders/" + id).refused(404, "NOT_FOUND");
        order(elsewhere, dineIn(table, dal, 1)).refused(404, "NOT_FOUND");
        Caller stranger = signedIn(newMember(newRestaurant("Other", "ELITE"), "OWNER"));
        stranger.get("/orders/" + id).refused(404, "NOT_FOUND");
        move(stranger, id, "CANCELLED", "x", 1).refused(404, "NOT_FOUND");
    }

    @Test
    void anEmployeesOwnMealElsewhereNeverShowsAtWork() {
        // The same phone orders as a guest here and works at another restaurant.
        Person person = newPerson();
        UUID job = newRestaurant("Other", "ELITE");
        Caller guest = app();
        guest.post("/auth/codes", Map.of("phone", person.phone(), "purpose", "SIGN_IN")).ok();
        guest.post("/auth/codes/verify", Map.of("phone", person.phone(), "code", sent.code(person.phone()))).ok();
        String id = order(guest, guestOrder(guest, qr(Map.of("tableId", table)))).ok().text("$.data.id");
        hire(job, person, "OWNER");
        Caller atWork = browser();
        atWork.post("/auth/email", Map.of("email", person.email(), "password", PASSWORD)).ok();
        if (atWork.get("/orders").raw.getStatus() != 200) {
            String membership = owner.sql("SELECT id::text FROM membership WHERE tenant_id = ?").param(job).query(String.class).single();
            atWork.post("/auth/experience", Map.of("kind", "STAFF", "membershipId", membership)).ok();
        }
        atWork.get("/orders").ok().is("$.data.length()", 0);
        atWork.get("/orders/" + id).refused(404, "NOT_FOUND");
    }

    @Test
    void theListPagesFiltersAndKeepsTheNewestFirst() {
        for (int i = 0; i < 3; i++) {
            order(waiter, dineIn(table, dal, i + 1)).ok();
        }
        Caller.Reply first = waiter.get("/orders?limit=2").ok().is("$.data.length()", 2).is("$.data[0].lines[0].quantity", 3);
        waiter.get("/orders?limit=2&cursor=" + first.text("$.nextCursor")).ok().is("$.data.length()", 1).is("$.data[0].lines[0].quantity", 1);
        move(waiter, first.text("$.data[0].id"), "CANCELLED", "Mistake", 1).ok();
        waiter.get("/orders?live=true").ok().is("$.data.length()", 2);
        waiter.get("/orders?status=CANCELLED&branchId=" + branch).ok().is("$.data.length()", 1);
    }

    @Test
    void afterExpiryOpenOrdersFinishButNewOnesStop() {
        String id = order(boss, dineIn(table, dal, 1)).ok().text("$.data.id");
        owner.sql("UPDATE subscription SET status = 'EXPIRED' WHERE tenant_id = ?").param(tenant).update();
        order(boss, dineIn(table, dal, 1)).refused(402, "SUBSCRIPTION_EXPIRED");
        boss.get("/orders/" + id).ok();
        move(boss, id, "ACCEPTED", null, 1).ok();
        boss.send(HttpMethod.GET, "/orders", null, r -> {}).ok();
    }
}
