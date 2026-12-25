package com.platform.logistics;

import static org.assertj.core.api.Assertions.assertThat;

import com.platform.common.payments.Razorpay;
import com.platform.support.Caller;
import com.platform.support.FakeBorzo;
import com.platform.support.ShopTest;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;

/** Phase 8: riders from Borzo, booked on the restaurant's own account, moved by Borzo's signed callbacks. */
class BorzoTest extends ShopTest {
    private static final Map<String, Object> HOME = Map.of("name", "Asha Rao", "phone", "+919876500001", "line1", "4 Lake View Road", "landmark", "Near the temple", "city", "Bengaluru", "pinCode", "560038");
    private final FakeBorzo borzo = FakeBorzo.get();
    @Autowired Riders riders;
    private String dal;
    private Caller chef;

    @BeforeEach
    void deliveries() {
        dal = dish(category("Mains"), "Dal", 18000);
        boss.post("/delivery-zones", Map.of("branchId", branch, "name", "Near", "pinCodes", List.of("560038"), "fee", 3000, "minimumOrder", 0, "etaMinutes", 30)).ok();
        chef = signedIn(employee("CHEF", branch));
        borzo.price = "149.00";
    }

    private String paidOrder() {
        String id = order(boss, new HashMap<>(Map.of("branchId", branch, "fulfilment", "DELIVERY", "deliveryAddress", HOME, "lines", List.of(Map.of("menuItemId", dal, "quantity", 1))))).ok().text("$.data.id");
        owner.sql("UPDATE orders SET payment_status = 'PAID' WHERE id = ?::uuid").param(id).update();
        return id;
    }

    private String connect() {
        return put(boss, "/logistics/accounts/borzo", Map.of("token", "token-of-spice-house", "callbackSecret", "callback-key-123", "mode", "test")).ok()
                .is("$.data.provider", "BORZO").is("$.data.status", "ACTIVE").is("$.data.mode", "test").text("$.data.callbackUrl");
    }

    private Caller.Reply book(String order, String key) {
        return boss.send(HttpMethod.POST, "/deliveries/" + order + "/borzo", null, r -> r.header("Idempotency-Key", key));
    }

    private Caller.Reply callback(String url, String body, String secret) {
        String publicId = url.substring(url.lastIndexOf('/') + 1);
        return browser().send(HttpMethod.POST, "/webhooks/borzo/" + publicId, null, r -> r.header("X-DV-Signature", Razorpay.hex(secret, body)).contentType("application/json").content(body));
    }

    private static String deliveryEvent(String borzoOrder, String clientOrderId, String status) {
        return """
                {"event_datetime":"2026-12-25T13:10:00+05:30","event_type":"delivery_changed","delivery":{"delivery_id":11712,"order_id":%s,"client_order_id":%s,"status":"%s","status_datetime":"2026-12-25T13:10:00+05:30"}}"""
                .formatted(borzoOrder, clientOrderId == null ? "null" : "\"" + clientOrderId + "\"", status);
    }

    private static String orderEvent(String borzoOrder, String status, boolean courier) {
        return """
                {"event_datetime":"2026-12-25T13:05:00+05:30","event_type":"order_changed","order":{"order_id":%s,"status":"%s","courier":%s}}"""
                .formatted(borzoOrder, status, courier ? "{\"courier_id\":7,\"name\":\"Ravi\",\"surname\":\"K\",\"phone\":\"919811112222\"}" : "null");
    }

    @Test
    void theRestaurantConnectsItsOwnAccountAndTheKeysAreNeverShownOrReadByTheOffice() throws Exception {
        owner.sql("UPDATE subscription SET plan_code = 'BASIC' WHERE tenant_id = ?").param(tenant).update();
        put(boss, "/logistics/accounts/borzo", Map.of("token", "token-of-spice-house", "callbackSecret", "callback-key-123", "mode", "test")).refused(402, "FEATURE_NOT_IN_PLAN");
        owner.sql("UPDATE subscription SET plan_code = 'PRO' WHERE tenant_id = ?").param(tenant).update();
        put(boss, "/logistics/accounts/borzo", Map.of("token", "short", "callbackSecret", "callback-key-123")).refused(422, "VALIDATION_FAILED");
        String url = connect();
        assertThat(url).matches(".*/api/v1/webhooks/borzo/[\\w-]{32}");
        String listed = boss.get("/logistics/accounts").ok().is("$.data.length()", 1).raw.getContentAsString();
        assertThat(listed).doesNotContain("token-of-spice-house").doesNotContain("callback-key-123");
        assertThat(owner.sql("SELECT position('token-of' in encode(sealed_token, 'escape')) FROM logistics_account WHERE tenant_id = ?").param(tenant).query(Integer.class).single()).isZero();
        signedIn(employee("WAITER", branch)).get("/logistics/accounts").refused(403, "FORBIDDEN");
        superAdmin().get("/admin/integrations").ok().is("$.data.riders[0].provider", "BORZO");
        delete(boss, "/logistics/accounts/borzo").ok();
        boss.get("/logistics/accounts").ok().is("$.data[0].status", "DISABLED");
    }

    @Test
    void aPaidOrderGetsABorzoRiderAndBorzosCallbacksMoveIt() throws Exception {
        String order = paidOrder();
        boss.send(HttpMethod.POST, "/deliveries/" + order + "/borzo/quote", null, r -> {}).refused(409, "CONFLICT");
        boss.get("/deliveries?branchId=" + branch).ok().is("$.data[0].canBookRider", false);
        String url = connect();
        boss.get("/deliveries?branchId=" + branch).ok().is("$.data[0].canBookRider", true);

        boss.send(HttpMethod.POST, "/deliveries/" + order + "/borzo/quote", null, r -> {}).ok().is("$.data.fee", 14900).is("$.data.provider", "BORZO");
        FakeBorzo.Call q = borzo.last("/calculate-order");
        assertThat(q.token()).isEqualTo("token-of-spice-house");
        assertThat(q.body().path("vehicle_type_id").asInt()).isEqualTo(8);
        assertThat(q.body().path("points").get(0).path("contact_person").path("phone").asString()).isEqualTo(ownerPerson.phone().substring(1));
        assertThat(q.body().path("points").get(0).path("address").asString()).isEqualTo("12 MG Road, Bengaluru, 560001");
        assertThat(q.body().path("points").get(1).path("contact_person").path("phone").asString()).isEqualTo("919876500001");
        assertThat(q.body().path("points").get(1).path("client_order_id").asString()).isEqualTo(order.replace("-", ""));
        assertThat(q.body().path("points").get(1).path("note").asString()).isEqualTo("Near the temple");

        long before = borzo.calls.stream().filter(c -> c.path().equals("/create-order")).count();
        String key = UUID.randomUUID().toString();
        Caller.Reply booked = book(order, key).ok().is("$.data.provider", "BORZO").is("$.data.partnerName", "Borzo").is("$.data.providerStatus", "available")
                .is("$.data.providerFee", 14900).is("$.data.canBookRider", false);
        assertThat(booked.text("$.data.trackingUrl")).startsWith("https://borzodelivery.com/in/track/");
        String ref = owner.sql("SELECT provider_order_ref FROM delivery WHERE order_id = ?::uuid").param(order).query(String.class).single();
        book(order, key).ok().is("$.data.provider", "BORZO"); // the same click again: the same booking
        book(order, UUID.randomUUID().toString()).refused(409, "CONFLICT");
        assertThat(borzo.calls.stream().filter(c -> c.path().equals("/create-order")).count()).isEqualTo(before + 1);
        put(boss, "/orders/" + order + "/delivery", Map.of("partnerId", booked.text("$.data.partnerId"))).refused(422, "VALIDATION_FAILED").is("$.fields[0].message", "Book a Borzo rider with the Borzo button, so Borzo knows.");

        // Callbacks: a wrong signature is refused; the courier is named; picking up and finishing move the order.
        callback(url, orderEvent(ref, "active", true), "guess").refused(400, "BAD_REQUEST");
        callback(url, orderEvent(ref, "active", true), "callback-key-123").ok();
        boss.get("/deliveries?branchId=" + branch).ok().is("$.data[0].courierName", "Ravi K").is("$.data[0].courierPhone", "+919811112222").is("$.data[0].providerStatus", "active");
        move(chef, order, "ACCEPTED", null, 1).ok();
        move(chef, order, "PREPARING", null, 2).ok();
        callback(url, deliveryEvent(ref, null, "active"), "callback-key-123").ok(); // the pickup stop: nothing moves
        boss.get("/orders/" + order).ok().is("$.data.status", "PREPARING");
        callback(url, deliveryEvent(ref, order.replace("-", ""), "parcel_picked_up"), "callback-key-123").ok();
        boss.get("/orders/" + order).ok().is("$.data.status", "OUT_FOR_DELIVERY");
        String finished = deliveryEvent(ref, order.replace("-", ""), "finished");
        callback(url, finished, "callback-key-123").ok();
        callback(url, finished, "callback-key-123").ok(); // Borzo retries: kept once
        boss.get("/orders/" + order).ok().is("$.data.status", "COMPLETED"); // paid, so finished at the door
        assertThat(owner.sql("SELECT count(*) FROM logistics_event WHERE tenant_id = ?").param(tenant).query(Long.class).single()).isEqualTo(4);
        assertThat(owner.sql("SELECT outcome FROM logistics_booking WHERE order_id = ?::uuid").param(order).query(String.class).single()).isEqualTo("DELIVERED");
        assertThat(owner.sql("SELECT string_agg(to_status, ',' ORDER BY seq) FROM order_event WHERE order_id = ?::uuid").param(order).query(String.class).single())
                .isEqualTo("CREATED,CONFIRMED,ACCEPTED,PREPARING,READY,OUT_FOR_DELIVERY,DELIVERED,COMPLETED");
        delete(boss, "/logistics/accounts/borzo").ok(); // nothing left on the way
    }

    @Test
    void unpaidOrdersAreNotBookedAndBorzosRefusalsAndOutagesChangeNothing() {
        connect();
        String unpaid = order(boss, new HashMap<>(Map.of("branchId", branch, "fulfilment", "DELIVERY", "deliveryAddress", HOME, "lines", List.of(Map.of("menuItemId", dal, "quantity", 1))))).ok().text("$.data.id");
        book(unpaid, UUID.randomUUID().toString()).refused(409, "CONFLICT").is("$.message", "Borzo riders here carry only paid orders. Take the payment first, or deliver it with your own staff.");
        String order = paidOrder();
        borzo.failNext(503);
        book(order, UUID.randomUUID().toString()).refused(503, "UNAVAILABLE");
        assertThat(owner.sql("SELECT booking_key IS NULL AND provider_order_ref IS NULL FROM delivery WHERE order_id = ?::uuid").param(order).query(Boolean.class).single()).isTrue();
        put(boss, "/logistics/accounts/borzo", Map.of("token", "bad-token-xyz", "callbackSecret", "callback-key-123", "mode", "live")).ok();
        book(order, UUID.randomUUID().toString()).refused(409, "CONFLICT").is("$.message", "Borzo refused this: invalid_auth_token");
        connect();
        String takeaway = order(boss, Map.of("branchId", branch, "fulfilment", "TAKEAWAY", "lines", List.of(Map.of("menuItemId", dal, "quantity", 1)))).ok().text("$.data.id");
        book(takeaway, UUID.randomUUID().toString()).refused(422, "VALIDATION_FAILED");
        book(order, UUID.randomUUID().toString()).ok();
        boss.send(HttpMethod.POST, "/deliveries/" + order + "/borzo", null, r -> r.header("Idempotency-Key", "short")).refused(400, "BAD_REQUEST");
    }

    @Test
    void aRiderCancelledByUsOrByBorzoFreesTheOrderForAnother() throws Exception {
        String url = connect();
        String order = paidOrder();
        book(order, UUID.randomUUID().toString()).ok();
        String ref = owner.sql("SELECT provider_order_ref FROM delivery WHERE order_id = ?::uuid").param(order).query(String.class).single();
        delete(boss, "/deliveries/" + order + "/borzo").ok().is("$.data.canBookRider", true);
        assertThat(boss.get("/deliveries?branchId=" + branch).ok().raw.getContentAsString()).doesNotContain("\"provider\"");
        assertThat(owner.sql("SELECT outcome FROM logistics_booking WHERE provider_order_ref = ?").param(ref).query(String.class).single()).isEqualTo("CANCELLED");
        delete(boss, "/deliveries/" + order + "/borzo").refused(409, "CONFLICT");

        book(order, UUID.randomUUID().toString()).ok();
        String second = owner.sql("SELECT provider_order_ref FROM delivery WHERE order_id = ?::uuid").param(order).query(String.class).single();
        borzo.visited.add(Long.parseLong(second));
        delete(boss, "/deliveries/" + order + "/borzo").refused(409, "CONFLICT").is("$.message", "Borzo refused this: order_cannot_be_canceled");
        delete(boss, "/logistics/accounts/borzo").refused(409, "CONFLICT");
        borzo.visited.clear();

        // Borzo cancels: the order is free again and dispatch is told.
        callback(url, orderEvent(second, "canceled", false), "callback-key-123").ok();
        boss.get("/deliveries?branchId=" + branch).ok().is("$.data[0].canBookRider", true);
        assertThat(owner.sql("SELECT count(*) FROM outbox_event WHERE tenant_id = ? AND type = 'OrderDeliveryCancelled' AND payload->'notice'->>'template' = 'logistics.cancelled'").param(tenant)
                .query(Long.class).single()).isEqualTo(1);
        // A callback for a booking that is no longer ours changes nothing.
        callback(url, deliveryEvent(second, order.replace("-", ""), "finished"), "callback-key-123").ok();
        boss.get("/orders/" + order).ok().is("$.data.status", "CONFIRMED");
        browser().send(HttpMethod.POST, "/webhooks/borzo/nobody-has-this-address-000000", null, r -> r.contentType("application/json").content("{}")).refused(404, "NOT_FOUND");
    }
}
