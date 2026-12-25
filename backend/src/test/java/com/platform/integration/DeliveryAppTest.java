package com.platform.integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.platform.common.payments.Razorpay;
import com.platform.common.security.Sealer;
import com.platform.support.Caller;
import com.platform.support.ShopTest;
import com.platform.support.TestPlatform;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;

/** Phase 8: orders from delivery apps, typed in or brought by an adapter, and what the apps are told. */
class DeliveryAppTest extends ShopTest {
    @Autowired TestPlatform platform;
    @Autowired Sealer sealer;
    @Autowired IntegrationWorker worker;
    @Autowired PlatformEvents events;
    private String dal;
    private String thali;

    @BeforeEach
    void menu() {
        String mains = category("Mains");
        dal = dish(mains, "Dal", 18000);
        Map<String, Object> t = item(mains, "Thali", 20000);
        t.put("variants", List.of(Map.of("name", "Half", "price", 15000), Map.of("name", "Full", "price", 25000)));
        thali = boss.post("/menu/items", t).ok().text("$.data.id");
    }

    @AfterEach
    void clean() {
        platform.sent.clear();
        platform.failNext.clear();
    }

    private Caller.Reply typed(Caller c, String provider, String ref) {
        Map<String, Object> in = new HashMap<>(Map.of("branchId", branch, "provider", provider, "externalRef", ref, "lines", List.of(Map.of("menuItemId", dal, "quantity", 2))));
        return c.post("/partner-orders", in);
    }

    @Test
    void anOrderFromAnAppsTabletIsTypedInOnceAndGoesToTheKitchenWithoutGst() {
        Caller.Reply r = typed(boss, "ZOMATO", "ZOM-5521").created().is("$.data.source", "ZOMATO").is("$.data.externalRef", "ZOM-5521").is("$.data.collectedBy", "Zomato rider")
                .is("$.data.fulfilment", "TAKEAWAY").is("$.data.status", "CONFIRMED").is("$.data.paymentStatus", "PAID").is("$.data.subtotal", 36000).is("$.data.tax", 0).is("$.data.total", 36000);
        String id = r.text("$.data.id");
        typed(boss, "ZOMATO", "ZOM-5521").ok().is("$.data.id", id).is("$.message", "This order was already typed in");
        typed(boss, "SWIGGY", "ZOM-5521").created(); // another app's numbers are its own
        typed(boss, "OTHER_PARTNER", "MP-1").refused(422, "VALIDATION_FAILED").is("$.fields[0].field", "platformName");
        Map<String, Object> magicpin = new HashMap<>(Map.of("branchId", branch, "provider", "OTHER_PARTNER", "platformName", "magicpin", "externalRef", "MP-1",
                "lines", List.of(Map.of("menuItemId", dal, "quantity", 1))));
        boss.post("/partner-orders", magicpin).created().is("$.data.collectedBy", "magicpin rider");
        typed(boss, "ZOMATO", " ").refused(422, "VALIDATION_FAILED");

        // Paid on the app, so it gets no bill here; the kitchen moves it to handed over.
        boss.send(HttpMethod.POST, "/bills", Map.of("branchId", branch, "orderIds", List.of(id)), x -> x.header("Idempotency-Key", UUID.randomUUID().toString()))
                .refused(422, "VALIDATION_FAILED").is("$.fields[0].message", "Order " + r.text("$.data.number") + " was paid on the delivery app, so it needs no bill here.");
        boss.get("/kitchen/tickets?branchId=" + branch).ok().is("$.data[0].place", "Zomato ZOM-5521");
        for (String to : List.of("ACCEPTED", "PREPARING", "READY", "COMPLETED")) {
            move(boss, id, to, null, boss.get("/orders/" + id).ok().<Integer>read("$.data.version")).ok();
        }
        assertThat(owner.sql("SELECT tax_treatment FROM orders WHERE id = ?::uuid").param(id).query(String.class).single()).isEqualTo("OPERATOR_PAYS");
        // Every plan may type orders in; it is not a connection to the app.
        owner.sql("UPDATE subscription SET plan_code = 'BASIC' WHERE tenant_id = ?").param(tenant).update();
        typed(boss, "SWIGGY", "SW-9").created();
        typed(signedIn(employee("DELIVERY", branch)), "SWIGGY", "SW-10").refused(403, "FORBIDDEN");
        assertThat(owner.sql("SELECT count(*) FROM audit_log WHERE tenant_id = ? AND action = 'Typed in an order from a delivery app'").param(tenant).query(Long.class).single()).isEqualTo(4);
    }

    @Test
    void zomatoAndSwiggyConnectionsWaitForApprovalAndNothingIsSent() throws Exception {
        owner.sql("UPDATE subscription SET plan_code = 'PRO' WHERE tenant_id = ?").param(tenant).update();
        boss.get("/integrations").refused(402, "FEATURE_NOT_IN_PLAN").is("$.requiredPlan", "ELITE");
        owner.sql("UPDATE subscription SET plan_code = 'ELITE' WHERE tenant_id = ?").param(tenant).update();
        String id = boss.post("/integrations", Map.of("branchId", branch, "provider", "ZOMATO", "outletRef", "Z-44120")).created()
                .is("$.data.status", "AWAITING_APPROVAL").is("$.data.adapterInstalled", false).is("$.data.mappedItems", 0).text("$.data.id");
        boss.post("/integrations", Map.of("branchId", branch, "provider", "ZOMATO", "outletRef", "Z-1")).refused(409, "CONFLICT");
        boss.get("/integrations").ok().is("$.data.length()", 1).is("$.data[0].branchName", "Indiranagar");
        assertThat(boss.get("/integrations").ok().raw.getContentAsString()).doesNotContain("webhookUrl");
        boss.get("/integrations/" + id + "/log").ok().is("$.data[0].operation", "REQUEST").is("$.data[0].detail", "Zomato has not approved the platform yet, so nothing is sent until it does.");

        put(boss, "/integrations/" + id + "/items", List.of(Map.of("externalItemRef", "z-thali", "menuItemId", thali))).refused(422, "VALIDATION_FAILED").is("$.fields[0].message", "Choose the size this app item is.");
        put(boss, "/integrations/" + id + "/items", List.of(Map.of("externalItemRef", "z-dal", "menuItemId", dal), Map.of("externalItemRef", "z-dal", "menuItemId", dal)))
                .refused(422, "VALIDATION_FAILED");
        String full = owner.sql("SELECT id::text FROM menu_item_variant WHERE menu_item_id = ?::uuid AND name = 'Full'").param(thali).query(String.class).single();
        put(boss, "/integrations/" + id + "/items", List.of(Map.of("externalItemRef", "z-dal", "menuItemId", dal), Map.of("externalItemRef", "z-thali", "menuItemId", thali, "variantId", full))).ok()
                .is("$.data.length()", 2).is("$.data[1].name", "Thali (Full)");
        boss.get("/integrations").ok().is("$.data[0].mappedItems", 2);

        // Nothing is queued for an app that is not connected, however orders and stock change.
        String order = typed(boss, "ZOMATO", "Z-1").created().text("$.data.id");
        move(boss, order, "ACCEPTED", null, boss.get("/orders/" + order).ok().<Integer>read("$.data.version")).ok();
        put(boss, "/branches/" + branch + "/menu-items/" + dal, Map.of("available", false, "price", 18000)).ok();
        assertThat(owner.sql("SELECT count(*) FROM provider_task WHERE tenant_id = ?").param(tenant).query(Long.class).single()).isZero();
        String publicId = owner.sql("SELECT public_id FROM provider_connection WHERE id = ?::uuid").param(id).query(String.class).single();
        browser().send(HttpMethod.POST, "/webhooks/delivery/" + publicId, null, x -> x.contentType("application/json").content("{}")).refused(404, "NOT_FOUND");

        Caller waiter = signedIn(employee("WAITER", branch));
        waiter.get("/integrations").refused(403, "FORBIDDEN");
        delete(boss, "/integrations/" + id).ok();
        boss.get("/integrations").ok().is("$.data.length()", 0);
        superAdmin().get("/admin/integrations").ok();
    }

    /** A connection through an app that has an adapter, made active as the app's approval would. */
    private String active() {
        String id = boss.post("/integrations", Map.of("branchId", branch, "provider", "MIDDLEWARE", "outletRef", "UP-77")).created().is("$.data.adapterInstalled", true).text("$.data.id");
        owner.sql("UPDATE provider_connection SET status = 'ACTIVE', sealed_secret = ? WHERE id = ?::uuid").param(sealer.seal("shh-secret".getBytes(StandardCharsets.UTF_8))).param(id).update();
        return id;
    }

    private Caller.Reply event(String publicId, String body, String secret) {
        return browser().send(HttpMethod.POST, "/webhooks/delivery/" + publicId, null,
                x -> x.header("X-Test-Signature", Razorpay.hex(secret, body)).contentType("application/json").content(body));
    }

    private static String order(String eventId, String ref, String item) {
        return """
                {"id":"%s","orders":[{"ref":"%s","notes":"No onion","lines":[{"item":"%s","qty":2}]}]}""".formatted(eventId, ref, item);
    }

    @Test
    void anAdaptersOrdersArriveOnceAndWaitUntilTheirDishesAreMatched() {
        String id = active();
        String publicId = owner.sql("SELECT public_id FROM provider_connection WHERE id = ?::uuid").param(id).query(String.class).single();
        boss.get("/integrations").ok().is("$.data[0].status", "ACTIVE");
        assertThat(boss.get("/integrations").ok().text("$.data[0].webhookUrl")).endsWith("/api/v1/webhooks/delivery/" + publicId);

        event(publicId, order("e1", "UP-1", "up-dal"), "guess").refused(400, "BAD_REQUEST");
        event(publicId, "{\"orders\":[]}", "shh-secret").refused(400, "BAD_REQUEST");
        event(publicId, order("e1", "UP-1", "up-dal"), "shh-secret").ok();
        // Not matched yet: kept, the people who manage connections are told, and it is tried again.
        assertThat(owner.sql("SELECT count(*) FROM orders WHERE tenant_id = ? AND external_ref = 'UP-1'").param(tenant).query(Long.class).single()).isZero();
        assertThat(owner.sql("SELECT count(*) FROM outbox_event WHERE tenant_id = ? AND type = 'ExternalOrderUnmapped' AND payload->'notice'->'data'->>'items' = 'up-dal'").param(tenant).query(Long.class).single()).isEqualTo(1);
        boss.get("/integrations/" + id + "/log").ok().is("$.data[0].outcome", "RETRY");

        put(boss, "/integrations/" + id + "/items", List.of(Map.of("externalItemRef", "up-dal", "menuItemId", dal))).ok();
        owner.sql("UPDATE provider_event SET received_at = now() - interval '1 minute' WHERE tenant_id = ?").param(tenant).update();
        worker.work();
        String order = owner.sql("SELECT id::text FROM orders WHERE tenant_id = ? AND external_ref = 'UP-1'").param(tenant).query(String.class).single();
        boss.get("/orders/" + order).ok().is("$.data.source", "OTHER_PARTNER").is("$.data.status", "CONFIRMED").is("$.data.notes", "No onion").is("$.data.lines[0].quantity", 2).is("$.data.tax", 0);
        boss.get("/integrations/" + id + "/log").ok().is("$.data[0].outcome", "OK").is("$.data[0].detail", "Received order UP-1");

        // Repeats change nothing: the same event, or the same order in another event.
        event(publicId, order("e1", "UP-1", "up-dal"), "shh-secret").ok();
        event(publicId, order("e2", "UP-1", "up-dal"), "shh-secret").ok();
        assertThat(owner.sql("SELECT count(*) FROM orders WHERE tenant_id = ? AND external_ref = 'UP-1'").param(tenant).query(Long.class).single()).isEqualTo(1);
        assertThat(owner.sql("SELECT count(*) FROM provider_event WHERE tenant_id = ?").param(tenant).query(Long.class).single()).isEqualTo(2);

        // A plan without the feature stops new orders from the app; they are closed with the reason.
        owner.sql("UPDATE subscription SET plan_code = 'PRO' WHERE tenant_id = ?").param(tenant).update();
        event(publicId, order("e3", "UP-2", "up-dal"), "shh-secret").ok();
        assertThat(owner.sql("SELECT last_error FROM provider_event WHERE tenant_id = ? AND external_event_id = 'e3' AND processed_at IS NOT NULL").param(tenant).query(String.class).single())
                .contains("Type the order in by hand");
    }

    @Test
    void theAppHearsStatusAndStockInOrderAndFailuresAreRetriedThenLogged() {
        String id = active();
        put(boss, "/integrations/" + id + "/items", List.of(Map.of("externalItemRef", "up-dal", "menuItemId", dal))).ok();
        String order = typed(boss, "SWIGGY", "SW-77").created().text("$.data.id");

        platform.failNext.add(new DeliveryPlatform.Failure("Timed out", true));
        move(boss, order, "ACCEPTED", null, 1).ok();
        move(boss, order, "PREPARING", null, 2).ok();
        worker.work();
        assertThat(platform.sent).isEmpty(); // the first failed, so the second waits behind it
        boss.get("/integrations/" + id + "/log").ok().is("$.data[0].outcome", "RETRY").is("$.data[0].detail", "SW-77 is accepted: Timed out");
        owner.sql("UPDATE provider_task SET next_at = now() WHERE tenant_id = ?").param(tenant).update();
        worker.work();
        worker.work();
        assertThat(platform.sent).containsExactly(new TestPlatform.Sent("status", "SW-77", "ACCEPTED"), new TestPlatform.Sent("status", "SW-77", "PREPARING"));

        // A refusal that will not change is closed, and what comes after still goes.
        platform.failNext.add(new DeliveryPlatform.Failure("Unknown item", false));
        put(boss, "/branches/" + branch + "/menu-items/" + dal, Map.of("available", false, "price", 18000)).ok();
        put(boss, "/branches/" + branch + "/menu-items/" + dal, Map.of("available", false, "price", 18000)).ok(); // no change, nothing queued
        put(boss, "/branches/" + branch + "/menu-items/" + dal, Map.of("available", true, "price", 18000)).ok();
        worker.work();
        worker.work();
        assertThat(platform.sent).endsWith(new TestPlatform.Sent("stock", "up-dal", "true"));
        assertThat(owner.sql("SELECT count(*) FROM provider_sync_log WHERE tenant_id = ? AND outcome = 'FAILED' AND detail = 'up-dal sold out: Unknown item'").param(tenant).query(Long.class).single()).isEqualTo(1);
        assertThat(owner.sql("SELECT count(*) FROM provider_task WHERE tenant_id = ? AND done_at IS NULL").param(tenant).query(Long.class).single()).isZero();

        // Another restaurant's connection address never reaches this one.
        browser().send(HttpMethod.POST, "/webhooks/delivery/not-a-real-address-0000000", null, x -> x.contentType("application/json").content("{}")).refused(404, "NOT_FOUND");
    }
}
