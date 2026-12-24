package com.platform.logistics;

import static org.assertj.core.api.Assertions.assertThat;

import com.platform.support.Caller;
import com.platform.support.ShopTest;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

class DeliveryTest extends ShopTest {
    private static final Map<String, Object> HOME = Map.of("name", "Asha Rao", "phone", "+919876500001", "line1", "4 Lake View Road", "landmark", "Near the temple", "city", "Bengaluru", "pinCode", "560038");
    private String dal;
    private Person riderPerson;
    private Caller rider;
    private Caller chef;
    private String partner;

    @BeforeEach
    void deliveries() {
        dal = dish(category("Mains"), "Dal", 18000);
        boss.post("/delivery-zones", Map.of("branchId", branch, "name", "Near", "pinCodes", List.of("560038", "560008"), "fee", 3000, "minimumOrder", 15000, "etaMinutes", 30)).ok();
        riderPerson = employee("DELIVERY", branch);
        rider = signedIn(riderPerson);
        chef = signedIn(employee("CHEF", branch));
        partner = boss.post("/delivery-partners", Map.of("name", "Ravi on bike", "membershipId", membership(riderPerson), "active", true)).ok().text("$.data.id");
    }

    private Caller.Reply phoneOrder(int dals, Map<String, Object> address) {
        Map<String, Object> in = new HashMap<>(Map.of("branchId", branch, "fulfilment", "DELIVERY", "lines", List.of(Map.of("menuItemId", dal, "quantity", dals))));
        if (address != null) {
            in.put("deliveryAddress", address);
        }
        return order(boss, in);
    }

    private void cook(String id) {
        move(chef, id, "ACCEPTED", null, 1).ok();
        move(chef, id, "PREPARING", null, 2).ok();
        move(chef, id, "READY", null, 3).ok();
    }

    @Test
    void aPhoneOrderGetsItsZonesFeeAndMinimum() {
        Map<String, Object> quote = new HashMap<>(Map.of("branchId", branch, "fulfilment", "DELIVERY", "lines", List.of(Map.of("menuItemId", dal, "quantity", 1)), "deliveryAddress", HOME));
        boss.post("/orders/quote", quote).ok().is("$.data.delivery", 3000).is("$.data.total", 18000 + 900 + 3000);
        Caller.Reply o = phoneOrder(1, HOME).ok().is("$.data.delivery", 3000).is("$.data.total", 21900).is("$.data.status", "CONFIRMED")
                .is("$.data.deliveryDetails.zone", "Near").is("$.data.deliveryDetails.area", "Bengaluru 560038");
        assertThat(o.text("$.data.deliveryDetails.promisedAt")).isNotBlank();
        Map<String, Object> far = new HashMap<>(HOME);
        far.put("pinCode", "560100");
        phoneOrder(1, far).refused(422, "VALIDATION_FAILED").is("$.fields[0].field", "deliveryAddress.pinCode").is("$.fields[0].message", "This branch does not deliver to 560100.");
        phoneOrder(1, null).refused(422, "VALIDATION_FAILED");
        Map<String, Object> badPhone = new HashMap<>(HOME);
        badPhone.put("phone", "12345");
        phoneOrder(1, badPhone).refused(422, "VALIDATION_FAILED");
        boss.post("/delivery-zones", Map.of("branchId", branch, "name", "Cheap", "pinCodes", List.of("560038"), "fee", 1000, "minimumOrder", 40000, "etaMinutes", 45)).ok();
        phoneOrder(1, HOME).refused(422, "VALIDATION_FAILED").is("$.fields[0].message", "Delivery to Cheap needs an order of at least ₹400.");
        phoneOrder(3, HOME).ok().is("$.data.delivery", 1000);
    }

    @Test
    void zonesNeedPinCodesAndOnBasicThereIsNoDelivery() {
        boss.post("/delivery-zones", Map.of("branchId", branch, "name", "Ring", "radiusMetres", 3000, "fee", 0, "etaMinutes", 30)).refused(422, "VALIDATION_FAILED");
        boss.post("/delivery-zones", Map.of("branchId", branch, "name", "near", "pinCodes", List.of("560001"), "fee", 0, "etaMinutes", 30)).refused(422, "VALIDATION_FAILED");
        String zone = boss.get("/delivery-zones").ok().text("$.data[0].id");
        put(boss, "/delivery-zones/" + zone, Map.of("branchId", branch, "name", "Near", "pinCodes", List.of("560038"), "fee", 3000, "etaMinutes", 30, "active", false)).ok().is("$.data.active", false);
        phoneOrder(1, HOME).refused(422, "VALIDATION_FAILED");
        owner.sql("UPDATE subscription SET plan_code = 'BASIC' WHERE tenant_id = ?").param(tenant).update();
        phoneOrder(1, HOME).refused(402, "FEATURE_NOT_IN_PLAN");
        boss.get("/delivery-zones").refused(402, "FEATURE_NOT_IN_PLAN");
    }

    @Test
    void partnersAreRidersOnStaffOrOutsideServices() {
        Person waiter = employee("WAITER", branch);
        boss.post("/delivery-partners", Map.of("name", "Waiter", "membershipId", membership(waiter), "active", true)).refused(422, "VALIDATION_FAILED");
        boss.post("/delivery-partners", Map.of("name", "Again", "membershipId", membership(riderPerson), "active", true)).refused(422, "VALIDATION_FAILED");
        boss.post("/delivery-partners", Map.of("name", "Both", "membershipId", membership(riderPerson), "provider", "Porter", "active", true)).refused(422, "VALIDATION_FAILED");
        boss.post("/delivery-partners", Map.of("name", "Porter", "provider", "Porter", "phone", "+919800011111", "active", true)).ok().is("$.data.provider", "Porter");
        boss.get("/delivery-partners").ok().is("$.data.length()", 2);
        rider.get("/delivery-partners").refused(403, "FORBIDDEN");
    }

    @Test
    void theRiderIsToldTakesTheOrderAndHandsItOver() {
        String id = phoneOrder(1, HOME).ok().text("$.data.id");
        cook(id);
        move(rider, id, "OUT_FOR_DELIVERY", null, 4).refused(422, "ILLEGAL_TRANSITION"); // nobody assigned yet
        put(boss, "/orders/" + id + "/delivery", Map.of("partnerId", partner)).ok().is("$.data.partnerName", "Ravi on bike").is("$.data.cashToCollect", 21900);
        String assigned = owner.sql("SELECT payload::text FROM outbox_event WHERE tenant_id = ? AND type = 'OrderDeliveryAssigned'").param(tenant).query(String.class).single();
        assertThat(assigned).contains("delivery.assigned", riderPerson.id().toString(), "Bengaluru 560038").doesNotContain("Asha", "+91");
        rider.get("/deliveries/mine").ok().is("$.data.length()", 1).is("$.data[0].customerName", "Asha Rao").is("$.data[0].phone", "+919876500001").is("$.data[0].landmark", "Near the temple")
                .is("$.data[0].items[0].name", "Dal").is("$.data[0].allowedNext", List.of("OUT_FOR_DELIVERY")).is("$.data[0].zone", "Near");
        Caller other = signedIn(employee("DELIVERY", branch));
        move(other, id, "OUT_FOR_DELIVERY", null, 4).refused(403, "FORBIDDEN");
        other.get("/deliveries/mine").ok().is("$.data.length()", 0);
        move(rider, id, "OUT_FOR_DELIVERY", null, 4).ok().is("$.data.deliveryDetails.pickedUpAt", rider.get("/orders/" + id).text("$.data.deliveryDetails.pickedUpAt"));
        put(boss, "/orders/" + id + "/delivery", Map.of("partnerId", partner)).refused(422, "ILLEGAL_TRANSITION");
        move(rider, id, "DELIVERED", null, 5).ok().is("$.data.status", "DELIVERED");
        // Unpaid: it stays on the rider's list until the cash is handed in at the till.
        rider.get("/deliveries/mine").ok().is("$.data[0].status", "DELIVERED").is("$.data[0].cashToCollect", 21900);
        String number = rider.get("/deliveries/mine").text("$.data[0].number");
        // ₹180 + ₹9 GST + ₹30 delivery: the bill matches what the rider collects.
        String bill = boss.send(HttpMethod.POST, "/bills", Map.of("branchId", branch, "orderIds", List.of(id)), r -> r.header("Idempotency-Key", UUID.randomUUID().toString())).ok()
                .is("$.data.label", "Delivery " + number).is("$.data.charges", 3000).is("$.data.total", 21900).text("$.data.id");
        boss.post("/bills/" + bill + "/split", Map.of("ways", 2, "version", 0)).ok().is("$.data[0].charges", 1500).is("$.data[1].charges", 1500);
        String whole = boss.send(HttpMethod.POST, "/bills", Map.of("branchId", branch, "orderIds", List.of(id)), r -> r.header("Idempotency-Key", UUID.randomUUID().toString())).ok()
                .is("$.data.total", 21900).text("$.data.id");
        assertThat(whole).isNotEqualTo(bill);
        bill = whole;
        boss.post("/bills/" + bill + "/settle", Map.of("version", 0)).ok();
        boss.get("/orders/" + id).ok().is("$.data.status", "COMPLETED");
        rider.get("/deliveries/mine").ok().is("$.data.length()", 0);
    }

    @Test
    void anOrderPaidBeforeItLeavesIsFinishedAtTheDoorAndTheRiderHearsWhenItIsReady() {
        String id = phoneOrder(1, HOME).ok().text("$.data.id");
        put(boss, "/orders/" + id + "/delivery", Map.of("partnerId", partner)).ok();
        String bill = boss.send(HttpMethod.POST, "/bills", Map.of("branchId", branch, "orderIds", List.of(id)), r -> r.header("Idempotency-Key", UUID.randomUUID().toString())).ok().text("$.data.id");
        boss.post("/bills/" + bill + "/settle", Map.of("version", 0)).ok();
        rider.get("/deliveries/mine").ok().is("$.data[0].cashToCollect", 0);
        cook(id);
        String ready = owner.sql("SELECT payload::text FROM outbox_event WHERE tenant_id = ? AND aggregate_id = ?::uuid AND type = 'OrderReady'").param(tenant).param(id).query(String.class).single();
        assertThat(ready).contains(riderPerson.id().toString(), "order.ready");
        move(rider, id, "OUT_FOR_DELIVERY", null, 4).ok();
        move(rider, id, "DELIVERED", null, 5).ok().is("$.data.status", "COMPLETED");
        boss.get("/deliveries").ok().is("$.data.length()", 0);
    }

    @Test
    void dispatchSeesEveryOpenDeliveryAtItsBranchesOnly() {
        String id = phoneOrder(1, HOME).ok().text("$.data.id");
        boss.get("/deliveries").ok().is("$.data.length()", 1).is("$.data[0].orderId", id).is("$.data[0].status", "CONFIRMED");
        Caller elsewhere = signedIn(employee("MANAGER", newBranch("Koramangala", "OPEN")));
        elsewhere.get("/deliveries").ok().is("$.data.length()", 0);
        put(elsewhere, "/orders/" + id + "/delivery", Map.of("partnerId", partner)).refused(404, "NOT_FOUND");
        String dineIn = order(boss, dineIn(table("T1"), dal, 1)).ok().text("$.data.id");
        put(boss, "/orders/" + dineIn + "/delivery", Map.of("partnerId", partner)).refused(422, "VALIDATION_FAILED");
        // A manager may move an outside service's delivery by hand.
        String porter = boss.post("/delivery-partners", Map.of("name", "Porter", "provider", "Porter", "active", true)).ok().text("$.data.id");
        put(boss, "/orders/" + id + "/delivery", Map.of("partnerId", porter)).ok();
        cook(id);
        Caller manager = signedIn(employee("MANAGER", branch));
        move(manager, id, "OUT_FOR_DELIVERY", null, 4).ok();
    }
}
