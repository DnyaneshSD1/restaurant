package com.platform.order;

import static org.assertj.core.api.Assertions.assertThat;

import com.platform.support.Caller;
import com.platform.support.ShopTest;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class KitchenTest extends ShopTest {
    private String dal;
    private String naan;
    private String table;
    private Person waiterPerson;
    private Caller waiter;
    private Caller chef;

    @BeforeEach
    void kitchen() {
        String mains = category("Mains");
        dal = dish(mains, "Dal", 18000);
        naan = dish(mains, "Naan", 4000);
        table = table("T1");
        waiterPerson = employee("WAITER", branch);
        waiter = signedIn(waiterPerson);
        chef = signedIn(employee("CHEF", branch));
    }

    private Caller.Reply twoDishes() {
        Map<String, Object> input = new HashMap<>(dineIn(table, dal, 1));
        input.put("lines", List.of(Map.of("menuItemId", dal, "quantity", 1, "instructions", "Less spicy"), Map.of("menuItemId", naan, "quantity", 2)));
        return order(waiter, input).ok();
    }

    private String payload(String order, String type) {
        return owner.sql("SELECT payload::text FROM outbox_event WHERE tenant_id = ? AND aggregate_id = ?::uuid AND type = ?").param(tenant).param(order).param(type).query(String.class).single();
    }

    @Test
    void dishesMoveTheOrderAndTheLastOneCallsTheWaiter() {
        Caller.Reply placed = twoDishes();
        String id = placed.text("$.data.id");
        String dalLine = placed.text("$.data.lines[0].id");
        String naanLine = placed.text("$.data.lines[1].id");
        chef.get("/kitchen/tickets").ok().is("$.data[0].place", "Table T1").is("$.data[0].status", "CONFIRMED").is("$.data[0].lines[0].instructions", "Less spicy")
                .is("$.data[0].allowedNext", List.of("ACCEPTED", "REJECTED"));
        chef.post("/kitchen/lines/" + dalLine + "/prep", Map.of("prep", "PREPARING")).refused(422, "ILLEGAL_TRANSITION");
        move(chef, id, "ACCEPTED", null, 1).ok();
        chef.post("/kitchen/lines/" + dalLine + "/prep", Map.of("prep", "PREPARING")).ok().is("$.data.status", "PREPARING").is("$.data.lines[0].prep", "PREPARING");
        chef.post("/kitchen/lines/" + dalLine + "/prep", Map.of("prep", "PREPARED")).ok().is("$.data.status", "PREPARING");
        Caller.Reply done = chef.post("/kitchen/lines/" + naanLine + "/prep", Map.of("prep", "PREPARED")).ok().is("$.data.status", "READY");
        assertThat(done.text("$.data.lines[1].preparedAt")).isNotBlank();
        assertThat(done.text("$.data.acceptedAt")).isNotBlank();
        waiter.get("/orders/" + id + "/events").ok().is("$.data.length()", 5).is("$.data[3].to", "PREPARING").is("$.data[4].to", "READY");
        // The waiter who took the order hears that it is ready.
        assertThat(payload(id, "OrderReady")).contains("\"template\": \"order.ready\"", waiterPerson.id().toString(), "\"place\": \"Table T1\"");
        chef.post("/kitchen/lines/" + naanLine + "/prep", Map.of("prep", "PREPARING")).refused(422, "ILLEGAL_TRANSITION");
    }

    @Test
    void onlyTheKitchenPreparesAndOnlyAtItsBranch() {
        Caller.Reply placed = twoDishes();
        move(chef, placed.text("$.data.id"), "ACCEPTED", null, 1).ok();
        waiter.post("/kitchen/lines/" + placed.text("$.data.lines[0].id") + "/prep", Map.of("prep", "PREPARED")).refused(403, "FORBIDDEN");
        waiter.get("/kitchen/tickets").refused(403, "FORBIDDEN");
        Caller elsewhere = signedIn(employee("CHEF", newBranch("Koramangala", "OPEN")));
        elsewhere.get("/kitchen/tickets").ok().is("$.data.length()", 0);
        elsewhere.post("/kitchen/lines/" + placed.text("$.data.lines[0].id") + "/prep", Map.of("prep", "PREPARED")).refused(404, "NOT_FOUND");
        signedIn(newMember(newRestaurant("Other", "BASIC"), "OWNER")).post("/kitchen/lines/" + placed.text("$.data.lines[0].id") + "/prep", Map.of("prep", "PREPARED")).refused(404, "NOT_FOUND");
        chef.post("/kitchen/lines/" + placed.text("$.data.lines[0].id") + "/prep", Map.of("prep", "BURNT")).refused(422, "VALIDATION_FAILED");
    }

    @Test
    void aGuestsUnconfirmedOrderStaysOutOfTheKitchenAndRushOrdersComeFirst() {
        String code = qr(Map.of("tableId", table));
        Caller guest = guest();
        String session = guest.post("/qr/" + code + "/sessions", null).ok().text("$.data.sessionId");
        String guestOrder = order(guest, Map.of("branchId", branch, "fulfilment", "DINE_IN", "tableSessionId", session, "lines", List.of(Map.of("menuItemId", dal, "quantity", 1)))).ok().text("$.data.id");
        chef.get("/kitchen/tickets").ok().is("$.data.length()", 0);
        // Nobody looks after T1 yet, so everyone who can confirm orders is told.
        assertThat(payload(guestOrder, "OrderPlaced")).contains("\"template\": \"order.new\"", waiterPerson.id().toString(), ownerPerson.id().toString());

        String first = twoDishes().text("$.data.id");
        String second = order(waiter, dineIn(table, naan, 1)).ok().text("$.data.id");
        chef.get("/kitchen/tickets").ok().is("$.data[0].orderId", first);
        put(waiter, "/orders/" + second + "/priority", Map.of("rush", true)).ok().is("$.data.priority", 1);
        chef.get("/kitchen/tickets").ok().is("$.data[0].orderId", second).is("$.data[0].priority", 1);
        put(signedIn(employee("CHEF", branch)), "/orders/" + second + "/priority", Map.of("rush", false)).ok();
        move(waiter, first, "CANCELLED", "Guest left", 1).ok();
        put(waiter, "/orders/" + first + "/priority", Map.of("rush", true)).refused(422, "ILLEGAL_TRANSITION");
        waiter.get("/orders/" + first).ok().is("$.data.lines[0].prep", "CANCELLED");
    }

    @Test
    void aWaiterAssignedToTheTableIsToldInsteadOfEveryone() {
        Person mine = employee("WAITER", branch);
        put(boss, "/tables/" + table + "/assignments", Map.of("membershipIds", List.of(membership(mine)))).ok();
        signedIn(mine).get("/tables").ok().is("$.data[0].mine", true);
        waiter.get("/tables").ok().is("$.data[0].mine", false);
        String code = qr(Map.of("tableId", table));
        Caller guest = guest();
        String session = guest.post("/qr/" + code + "/sessions", null).ok().text("$.data.sessionId");
        String id = order(guest, Map.of("branchId", branch, "fulfilment", "DINE_IN", "tableSessionId", session, "lines", List.of(Map.of("menuItemId", dal, "quantity", 1)))).ok().text("$.data.id");
        String placed = payload(id, "OrderPlaced");
        assertThat(placed).contains(mine.id().toString()).doesNotContain(waiterPerson.id().toString()).contains("customerUserId");
        move(waiter, id, "CONFIRMED", null, 0).ok();
        move(chef, id, "ACCEPTED", null, 1).ok();
        move(chef, id, "PREPARING", null, 2).ok();
        move(chef, id, "READY", null, 3).ok().is("$.data.lines[0].prep", "PREPARED");
        assertThat(payload(id, "OrderReady")).contains(mine.id().toString()).doesNotContain(waiterPerson.id().toString());
    }
}
