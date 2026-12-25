package com.platform.storefront;

import static org.assertj.core.api.Assertions.assertThat;

import com.platform.common.payments.Razorpay;
import com.platform.support.Caller;
import com.platform.support.FakeRazorpay;
import com.platform.support.ShopTest;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

/** Phase 7: a restaurant's own page, ordering from its link, tracking, history across restaurants, reviews, addresses and paying online. */
class CustomerTest extends ShopTest {
    private final FakeRazorpay razorpay = FakeRazorpay.get();
    private String slug;
    private String dish;

    @BeforeEach
    void page() {
        slug = owner.sql("SELECT slug FROM tenant WHERE id = ?").param(tenant).query(String.class).single();
        dish = dish(category("Mains"), "Thali", 10000); // ₹105.00 with GST
    }

    @AfterEach
    void discoveryOff() {
        owner.sql("UPDATE feature_flag SET enabled = false WHERE key = 'discovery'").update();
    }

    private Caller.Reply takeaway(Caller c) {
        return order(c, Map.of("branchId", branch, "fulfilment", "TAKEAWAY", "lines", List.of(Map.of("menuItemId", dish, "quantity", 1))));
    }

    private Caller.Reply checkout(Caller c, String order, String key) {
        return c.send(HttpMethod.POST, "/orders/" + order + "/checkout", null, r -> r.header("Idempotency-Key", key));
    }

    private void finish(String order) {
        for (String to : List.of("CONFIRMED", "ACCEPTED", "PREPARING", "READY", "COMPLETED")) {
            int v = boss.get("/orders/" + order).ok().<Integer>read("$.data.version");
            move(boss, order, to, null, v).ok();
        }
    }

    private record Account(String publicId, String secret) {}

    private Account connect() {
        String url = boss.get("/gateway-account").ok().text("$.data.connectUrl");
        String state = URLDecoder.decode(url.substring(url.indexOf("state=") + 6), StandardCharsets.UTF_8);
        Caller.Reply r = boss.send(HttpMethod.PUT, "/gateway-account", Map.of("authorizationCode", "code-" + UUID.randomUUID(), "state", state), x -> {}).ok();
        String hook = r.text("$.data.webhookUrl");
        return new Account(hook.substring(hook.lastIndexOf('/') + 1), razorpay.webhookSecrets.get(r.text("$.data.accountRef")));
    }

    private void linkPaid(Account a, String paymentId, long amount) {
        String body = """
                {"entity":"event","event":"payment_link.paid","payload":{"payment_link":{"entity":{"id":"plink_c","reference_id":"%s","amount":%d,"amount_paid":%d}},
                 "payment":{"entity":{"id":"pay_c%s","amount":%d,"status":"captured","method":"upi"}}}}""".formatted(paymentId, amount, amount, UUID.randomUUID().toString().substring(0, 8), amount);
        browser().send(HttpMethod.POST, "/webhooks/razorpay/" + a.publicId(), null,
                r -> r.header("X-Razorpay-Signature", Razorpay.hex(a.secret(), body)).header("X-Razorpay-Event-Id", "evt-" + UUID.randomUUID()).contentType("application/json").content(body)).ok();
    }

    @Test
    void anyoneCanSeeARestaurantsOwnPageMenuAndReviews() {
        newBranch("Closed one", "CLOSED");
        Caller anyone = browser();
        Caller.Reply p = anyone.get("/public/restaurants/" + slug).ok().is("$.data.name", "Spice House").is("$.data.ratingCount", 0).is("$.data.payOnline", false)
                .is("$.data.branches.length()", 1).is("$.data.branches[0].id", branch).is("$.data.branches[0].open", true).is("$.data.branches[0].takeaway", true)
                .is("$.data.branches[0].delivery", false);
        assertThat(p.text("$.data.slug")).isEqualTo(slug);
        anyone.get("/public/restaurants/" + slug + "/menu?branchId=" + branch).ok().is("$.data.categories[0].items[0].name", "Thali").is("$.data.categories[0].items[0].price", 10000);
        anyone.get("/public/restaurants/" + slug + "/menu?branchId=" + UUID.randomUUID()).refused(404, "NOT_FOUND");
        anyone.get("/public/restaurants/no-such-place").refused(404, "NOT_FOUND");
        anyone.get("/public/restaurants/Bad_Slug").refused(404, "NOT_FOUND");

        // Another restaurant's branch is never found through this restaurant's address.
        UUID other = newRestaurant("Other", "ELITE");
        Caller otherBoss = signedIn(newMember(other, "OWNER"));
        String otherTax = otherBoss.post("/tax-registrations", Map.of("legalName", "Other LLP", "gstin", "29ABCDE1234F1Z5", "stateCode", "29", "scheme", "REGULAR")).ok().text("$.data.id");
        String otherBranch = otherBoss.post("/branches", Map.of("name", "Other", "address", ADDRESS, "taxRegistrationId", otherTax, "status", "OPEN")).ok().text("$.data.id");
        anyone.get("/public/restaurants/" + slug + "/menu?branchId=" + otherBranch).refused(404, "NOT_FOUND");

        // A suspended restaurant has no public page.
        owner.sql("UPDATE tenant SET status = 'SUSPENDED' WHERE id = ?").param(other).update();
        String otherSlug = owner.sql("SELECT slug FROM tenant WHERE id = ?").param(other).query(String.class).single();
        anyone.get("/public/restaurants/" + otherSlug).refused(404, "NOT_FOUND");
    }

    @Test
    void discoveryStaysOffUntilTheFlagIsOn() {
        browser().get("/public/restaurants?q=spice").refused(404, "NOT_FOUND");
        owner.sql("UPDATE feature_flag SET enabled = true WHERE key = 'discovery'").update();
        String unique = "Zaika" + UUID.randomUUID().toString().substring(0, 8);
        owner.sql("UPDATE tenant SET name = ? WHERE id = ?").param(unique).param(tenant).update();
        browser().get("/public/restaurants?q=" + unique + "&city=Bengaluru").ok().is("$.data.length()", 1).is("$.data[0].slug", slug).is("$.data[0].city", "Bengaluru");
        browser().get("/public/restaurants?q=" + unique + "&city=Mumbai").ok().is("$.data.length()", 0);
        browser().get("/public/restaurants?lat=12.97").refused(422, "VALIDATION_FAILED");
    }

    @Test
    void aCustomerOrdersFromTheLinkTracksItAndSeesItInTheirHistory() {
        Caller me = guest();
        String id = takeaway(me).ok().is("$.data.status", "CREATED").text("$.data.id");
        me.get("/orders/" + id + "/tracking").ok().is("$.data.restaurantName", "Spice House").is("$.data.branchName", "Indiranagar").is("$.data.total", 10500)
                .is("$.data.paid", 0).is("$.data.due", 10500).is("$.data.canPayOnline", false).is("$.data.canCancel", true).is("$.data.canReview", false)
                .is("$.data.lines[0].name", "Thali").is("$.data.steps[0].status", "CREATED");
        guest().get("/orders/" + id + "/tracking").refused(404, "NOT_FOUND");
        boss.get("/orders/" + id + "/tracking").refused(403, "FORBIDDEN");

        // History spans restaurants, newest first.
        UUID other = newRestaurant("Dosa Point", "BASIC");
        Caller otherBoss = signedIn(newMember(other, "OWNER"));
        String otherTax = otherBoss.post("/tax-registrations", Map.of("legalName", "Dosa LLP", "gstin", "29ABCDE1234F1Z5", "stateCode", "29", "scheme", "REGULAR")).ok().text("$.data.id");
        String otherBranch = otherBoss.post("/branches", Map.of("name", "Koramangala", "address", ADDRESS, "taxRegistrationId", otherTax, "status", "OPEN")).ok().text("$.data.id");
        String cat = otherBoss.post("/menu/categories", Map.of("name", "Dosa", "position", 1, "visible", true)).ok().text("$.data.id");
        Map<String, Object> dosa = item(cat, "Masala dosa", 8000);
        String dosaId = otherBoss.post("/menu/items", dosa).ok().text("$.data.id");
        order(me, Map.of("branchId", otherBranch, "fulfilment", "TAKEAWAY", "lines", List.of(Map.of("menuItemId", dosaId, "quantity", 2)))).ok();
        me.get("/me/orders").ok().is("$.data.length()", 2).is("$.data[0].restaurantName", "Dosa Point").is("$.data[0].items", 2).is("$.data[1].id", id).is("$.data[1].reviewed", false);
        me.get("/me/orders?limit=1").ok().is("$.data.length()", 1).is("$.data[0].restaurantName", "Dosa Point");
        guest().get("/me/orders").ok().is("$.data.length()", 0);
    }

    @Test
    void reviewsComeOnlyAfterAFinishedOrderAndOnlyOnce() {
        Caller me = guest();
        String id = takeaway(me).ok().text("$.data.id");
        me.post("/orders/" + id + "/review", Map.of("rating", 5, "body", "Lovely")).refused(422, "ILLEGAL_TRANSITION");
        finish(id);
        me.get("/orders/" + id + "/tracking").ok().is("$.data.canReview", true);
        me.post("/orders/" + id + "/review", Map.of("rating", 6)).refused(422, "VALIDATION_FAILED");
        me.post("/orders/" + id + "/review", Map.of("rating", 4, "body", "Good thali")).ok().is("$.data.rating", 4);
        me.post("/orders/" + id + "/review", Map.of("rating", 1)).refused(409, "CONFLICT");
        guest().post("/orders/" + id + "/review", Map.of("rating", 1)).refused(404, "NOT_FOUND");
        me.get("/orders/" + id + "/tracking").ok().is("$.data.canReview", false).is("$.data.review.rating", 4);
        me.get("/me/orders").ok().is("$.data[0].reviewed", true);

        Caller anyone = browser();
        anyone.get("/public/restaurants/" + slug + "/reviews").ok().is("$.data.length()", 1).is("$.data[0].body", "Good thali");
        anyone.get("/public/restaurants/" + slug).ok().is("$.data.rating", 4.0).is("$.data.ratingCount", 1);
        owner.sql("UPDATE review SET status = 'HIDDEN' WHERE tenant_id = ?").param(tenant).update();
        anyone.get("/public/restaurants/" + slug + "/reviews").ok().is("$.data.length()", 0);
    }

    @Test
    void savedAddressesBelongToThePersonAndFeedDeliveryOrders() {
        Caller me = guest();
        Map<String, Object> home = Map.of("line1", "4 Lake View", "city", "Bengaluru", "stateCode", "29", "pinCode", "560038");
        Map<String, Object> deliverTo = new HashMap<>(home);
        deliverTo.putAll(Map.of("name", "Meera", "phone", "+919876543210"));
        String a = me.post("/me/addresses", Map.of("label", "Home", "address", home)).ok().is("$.data.label", "Home").is("$.data.address.pinCode", "560038").text("$.data.id");
        me.post("/me/addresses", Map.of("address", Map.of("line1", "x", "city", "Bengaluru", "stateCode", "29", "pinCode", "012345"))).refused(422, "VALIDATION_FAILED");
        me.get("/me/addresses").ok().is("$.data.length()", 1).is("$.data[0].id", a);
        Caller someoneElse = guest();
        someoneElse.get("/me/addresses").ok().is("$.data.length()", 0);
        delete(someoneElse, "/me/addresses/" + a).refused(404, "NOT_FOUND");

        // Delivery from the restaurant's link: only where the plan and a zone allow it.
        Map<String, Object> in = new HashMap<>(Map.of("branchId", branch, "fulfilment", "DELIVERY", "deliveryAddress", deliverTo, "lines", List.of(Map.of("menuItemId", dish, "quantity", 1))));
        order(me, in).refused(422, "VALIDATION_FAILED");
        boss.post("/delivery-zones", Map.of("branchId", branch, "name", "Near", "pinCodes", List.of("560038"), "fee", 3000, "minimumOrder", 0, "etaMinutes", 30)).ok();
        browser().get("/public/restaurants/" + slug).ok().is("$.data.branches[0].delivery", true);
        order(me, in).ok().is("$.data.fulfilment", "DELIVERY").is("$.data.total", 13500);
        owner.sql("UPDATE subscription SET plan_code = 'BASIC' WHERE tenant_id = ?").param(tenant).update();
        order(me, in).refused(422, "VALIDATION_FAILED").is("$.fields[0].message", "This restaurant does not deliver. Choose takeaway.");

        delete(me, "/me/addresses/" + a).ok();
        me.get("/me/addresses").ok().is("$.data.length()", 0);
    }

    @Test
    void aCustomerPaysOnlineIntoTheRestaurantsRazorpayAndTheWebhookConfirmsIt() {
        Caller me = guest();
        String id = takeaway(me).ok().text("$.data.id");
        checkout(me, id, UUID.randomUUID().toString()).refused(409, "CONFLICT"); // Razorpay not connected yet
        Account a = connect();
        browser().get("/public/restaurants/" + slug).ok().is("$.data.payOnline", true);
        me.get("/orders/" + id + "/tracking").ok().is("$.data.canPayOnline", true);

        String key = UUID.randomUUID().toString();
        Caller.Reply pay = checkout(me, id, key).ok().is("$.data.amount", 10500);
        String payment = pay.text("$.data.paymentId");
        assertThat(pay.text("$.data.url")).startsWith("https://rzp.io/i/");
        FakeRazorpay.Call made = razorpay.last("/v1/payment_links");
        assertThat(made.authorization()).startsWith("Bearer access-");
        assertThat(made.body().path("reference_id").asString()).isEqualTo(payment);
        assertThat(made.body().path("callback_url").asString()).endsWith("/orders/" + id + "?paid=1");
        assertThat(made.body().has("customer")).isFalse();

        // Asking again, or reloading, opens the same Razorpay page rather than a second payment.
        checkout(me, id, key).ok().is("$.data.paymentId", payment);
        checkout(me, id, UUID.randomUUID().toString()).ok().is("$.data.paymentId", payment);
        guest().send(HttpMethod.POST, "/orders/" + id + "/checkout", null, r -> r.header("Idempotency-Key", UUID.randomUUID().toString())).refused(404, "NOT_FOUND");
        assertThat(owner.sql("SELECT count(*) FROM payment WHERE tenant_id = ?").param(tenant).query(Long.class).single()).isEqualTo(1);
        me.get("/orders/" + id + "/tracking").ok().is("$.data.paid", 0).is("$.data.due", 0).is("$.data.canPayOnline", false);

        // Coming back from Razorpay changes nothing: only the signed event does.
        linkPaid(a, payment, 10500);
        me.get("/orders/" + id + "/tracking").ok().is("$.data.paid", 10500).is("$.data.due", 0);
        assertThat(owner.sql("SELECT method || ':' || status || ':' || paid_by_customer FROM payment WHERE id = ?::uuid").param(payment).query(String.class).single())
                .isEqualTo("ONLINE:CAPTURED:true");
        assertThat(owner.sql("SELECT status FROM bill WHERE tenant_id = ?").param(tenant).query(String.class).single()).isEqualTo("SETTLED");
        checkout(me, id, UUID.randomUUID().toString()).refused(409, "CONFLICT").is("$.message", "This order is already paid.");
        assertThat(me.get("/orders/" + id + "/tracking").ok().text("$.data.receiptUrl")).startsWith("/api/v1/bills/");
        assertThat(owner.sql("SELECT count(*) FROM audit_log WHERE entity_id = ? AND action = 'Started paying online' AND actor_kind = 'CUSTOMER'").param(payment).query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void tableOrdersAndLowerPlansAreNotPaidOnline() {
        connect();
        Caller me = guest();
        String code = qr(Map.of("tableId", table("T1")));
        String session = me.post("/qr/" + code + "/sessions", null).ok().text("$.data.sessionId");
        String dineIn = order(me, Map.of("branchId", branch, "fulfilment", "DINE_IN", "tableSessionId", session, "lines", List.of(Map.of("menuItemId", dish, "quantity", 1)))).ok().text("$.data.id");
        me.get("/orders/" + dineIn + "/tracking").ok().is("$.data.canPayOnline", false).is("$.data.tableLabel", "T1");
        checkout(me, dineIn, UUID.randomUUID().toString()).refused(409, "CONFLICT");
        String take = takeaway(me).ok().text("$.data.id");
        owner.sql("UPDATE subscription SET plan_code = 'PRO' WHERE tenant_id = ?").param(tenant).update();
        checkout(me, take, UUID.randomUUID().toString()).refused(402, "FEATURE_NOT_IN_PLAN");
        me.get("/orders/" + take + "/tracking").ok().is("$.data.canPayOnline", false);
    }
}
