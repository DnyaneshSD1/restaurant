package com.platform.subscription;

import static org.assertj.core.api.Assertions.assertThat;

import com.platform.common.payments.Razorpay;
import com.platform.support.Caller;
import com.platform.support.FakeRazorpay;
import com.platform.support.IntegrationTest;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;

/** The platform charging restaurants: plans, upgrades with credit, renewals, grace, expiry, branches, offers and Super Admin. */
class BillingTest extends IntegrationTest {
    @Autowired Subscriptions subscriptions;
    private final FakeRazorpay razorpay = FakeRazorpay.get();

    private record Shop(UUID tenant, Caller owner) {}

    /** A paying restaurant {@code daysIn} days into a monthly term of 30 days. */
    private Shop paying(String plan, int daysIn) {
        UUID tenant = newRestaurant("Spice House", plan);
        // An hour over, so the days left are whole however long the test takes.
        owner.sql("UPDATE subscription SET period_start = now() - make_interval(days => ?), period_end = now() + make_interval(days => ?) + interval '1 hour' WHERE tenant_id = ?")
                .param(daysIn).param(30 - daysIn).param(tenant).update();
        return new Shop(tenant, signedIn(newMember(tenant, "OWNER")));
    }

    private Shop trial(String plan) {
        UUID tenant = newRestaurant("Spice House", plan);
        owner.sql("UPDATE subscription SET status = 'TRIAL', period_end = now() + interval '14 days' WHERE tenant_id = ?").param(tenant).update();
        return new Shop(tenant, signedIn(newMember(tenant, "OWNER")));
    }

    private Caller.Reply change(Caller c, Map<String, ?> body) {
        return c.send(HttpMethod.POST, "/subscription/change", body, r -> r.header("Idempotency-Key", UUID.randomUUID().toString()));
    }

    private String status(UUID tenant) {
        return owner.sql("SELECT status FROM subscription WHERE tenant_id = ?").param(tenant).query(String.class).single();
    }

    private String plan(UUID tenant) {
        return owner.sql("SELECT plan_code FROM subscription WHERE tenant_id = ?").param(tenant).query(String.class).single();
    }

    private long open(UUID tenant, String kind) {
        return owner.sql("SELECT count(*) FROM platform_invoice WHERE tenant_id = ? AND kind = ? AND status = 'OPEN'").param(tenant).param(kind).query(Long.class).single();
    }

    /** Pays through Checkout as the browser would: order, then the signed answer. */
    private Caller.Reply payByCheckout(Caller c, String invoice) {
        Caller.Reply session = c.send(HttpMethod.POST, "/subscription/checkout", Map.of("invoiceId", invoice), r -> r.header("Idempotency-Key", UUID.randomUUID().toString())).ok()
                .is("$.data.publicKey", "rzp_test_platform");
        String order = session.text("$.data.providerOrderId");
        String payment = "pay_" + UUID.randomUUID().toString().substring(0, 8);
        return c.post("/subscription/checkout/verify", Map.of("providerOrderId", order, "providerPaymentId", payment, "signature", Razorpay.hex("platform-key-secret", order + "|" + payment)));
    }

    /** Moves a subscription's term end into the past, with its renewal invoice, as time would. */
    private void endTerm(UUID tenant) {
        owner.sql("""
                UPDATE platform_invoice SET covers_from = now() - interval '1 minute', covers_to = now() - interval '1 minute' + interval '1 month', due_at = now() - interval '1 minute'
                 WHERE tenant_id = ? AND kind = 'RENEWAL' AND covers_from = (SELECT period_end FROM subscription WHERE tenant_id = ?)""").param(tenant).param(tenant).update();
        owner.sql("UPDATE subscription SET period_end = now() - interval '1 minute' WHERE tenant_id = ?").param(tenant).update();
    }

    @Test
    void plansAndPricesArePublic() {
        browser().get("/plans").ok().is("$.data.length()", 4).is("$.data[0].code", "BASIC").is("$.data[0].monthlyPerBranch", 19900)
                .is("$.data[2].annualPerBranch", 679900).is("$.data[0].features[?(@.feature == 'inventory.stock')].included", List.of(false));
    }

    @Test
    void onlyTheOwnerSeesAndChangesTheSubscription() {
        UUID tenant = newRestaurant("Spice House", "PRO");
        signedIn(newMember(tenant, "MANAGER")).get("/subscription").refused(403, "FORBIDDEN");
        signedIn(newMember(tenant, "OWNER")).get("/subscription").ok().is("$.data.plan", "PRO").is("$.data.canPayOnline", true).is("$.data.autoRenew", false);
    }

    @Test
    void changesDuringATrialAreFreeAndImmediate() {
        Shop s = trial("BASIC");
        s.owner().post("/subscription/quote", Map.of("plan", "ELITE", "cycle", "ANNUAL")).ok().is("$.data.when", "NOW").is("$.data.chargeNow", 0)
                .is("$.data.nextRenewal", 802282); // 6,799 + 18% GST
        change(s.owner(), Map.of("plan", "ELITE", "cycle", "ANNUAL")).ok().is("$.data.plan", "ELITE").is("$.data.cycle", "ANNUAL").is("$.data.openInvoices.length()", 0);
        s.owner().get("/me/entitlements").ok().is("$.data.features[?(@.feature == 'payments.online')].included", List.of(true));
    }

    @Test
    void anUpgradeStartsOncePaidWithCreditForTheUnusedDays() {
        Shop s = paying("PRO", 10);
        // 20 days of 30 left: Elite for them is 599 × 20/30 = 399.33; Pro's unused part 399 × 20/30 = 266.00. GST 18% of 133.33 = 24.00.
        s.owner().post("/subscription/quote", Map.of("plan", "ELITE")).ok().is("$.data.when", "NOW").is("$.data.subtotal", 39933).is("$.data.credit", 26600)
                .is("$.data.tax", 2400).is("$.data.chargeNow", 15733);
        Caller.Reply after = change(s.owner(), Map.of("plan", "ELITE")).ok().is("$.data.plan", "PRO").is("$.data.openInvoices[0].kind", "UPGRADE")
                .is("$.data.openInvoices[0].total", 15733);
        assertThat(plan(s.tenant())).as("nothing changes before payment").isEqualTo("PRO");
        String invoice = after.text("$.data.openInvoices[0].id");
        payByCheckout(s.owner(), invoice).ok().is("$.data.plan", "ELITE").is("$.data.openInvoices.length()", 0);
        assertThat(razorpay.last("/v1/orders").body().path("amount").asLong()).isEqualTo(15733);
        assertThat(razorpay.last("/v1/orders").authorization()).startsWith("Basic ");
        s.owner().get("/me/entitlements").ok().is("$.data.features[?(@.feature == 'payments.online')].included", List.of(true));
        assertThat(sent.last(owner.sql("SELECT u.email FROM user_account u JOIN membership m ON m.user_id = u.id WHERE m.tenant_id = ?").param(s.tenant()).query(String.class).single()))
                .contains("We received ₹157.33");

        // Paying again, by Checkout or webhook, changes nothing.
        String order = owner.sql("SELECT provider_order_ref FROM platform_invoice WHERE id = ?").param(UUID.fromString(invoice)).query(String.class).single();
        String body = "{\"event\":\"order.paid\",\"payload\":{\"payment\":{\"entity\":{\"id\":\"pay_x\",\"order_id\":\"" + order + "\",\"amount\":15733}}}}";
        webhook(body, "evt-" + UUID.randomUUID()).ok();
        assertThat(owner.sql("SELECT count(*) FROM audit_log WHERE entity_id = ? AND action = 'Invoice paid'").param(invoice).query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void aDowngradeWaitsForTheRenewal() {
        Shop s = paying("ELITE", 5);
        s.owner().post("/subscription/quote", Map.of("plan", "BASIC")).ok().is("$.data.when", "AT_RENEWAL").is("$.data.chargeNow", 0).is("$.data.nextRenewal", 23482);
        change(s.owner(), Map.of("plan", "BASIC")).ok().is("$.data.plan", "ELITE").is("$.data.nextPlan", "BASIC").is("$.data.renewalTotal", 23482);
        // Choosing the current plan again cancels the downgrade.
        assertThat(change(s.owner(), Map.of("plan", "ELITE")).ok().body()).doesNotContain("nextPlan");
        s.owner().post("/subscription/quote", Map.of("plan", "PRO", "cycle", "MONTHLY", "autoRenew", true)).refused(422, "VALIDATION_FAILED");
    }

    @Test
    void anUnpaidRenewalMeansGraceThenExpiryAndPayingStartsAFreshTerm() {
        Shop s = paying("PRO", 25);
        subscriptions.applyTime();
        assertThat(open(s.tenant(), "RENEWAL")).as("issued five days before the end").isEqualTo(1);
        Caller.Reply view = s.owner().get("/subscription").ok().is("$.data.openInvoices[0].kind", "RENEWAL").is("$.data.openInvoices[0].total", 47082);
        String invoice = view.text("$.data.openInvoices[0].id");
        endTerm(s.tenant());
        subscriptions.applyTime();
        assertThat(status(s.tenant())).isEqualTo("GRACE");
        s.owner().post("/menu/categories", Map.of("name", "Mains", "position", 0, "visible", true)).ok();
        owner.sql("UPDATE subscription SET grace_until = now() - interval '1 second' WHERE tenant_id = ?").param(s.tenant()).update();
        subscriptions.applyTime();
        assertThat(status(s.tenant())).isEqualTo("EXPIRED");
        s.owner().post("/menu/categories", Map.of("name", "Drinks", "position", 1, "visible", true)).refused(402, "SUBSCRIPTION_EXPIRED");

        payByCheckout(s.owner(), invoice).ok().is("$.data.status", "ACTIVE");
        Instant end = owner.sql("SELECT period_end FROM subscription WHERE tenant_id = ?").param(s.tenant()).query(java.sql.Timestamp.class).single().toInstant();
        assertThat(end).as("a month from payment, not from the old end").isAfter(Instant.now().plus(27, ChronoUnit.DAYS));
        s.owner().post("/menu/categories", Map.of("name", "Drinks", "position", 1, "visible", true)).ok();
    }

    @Test
    void aRenewalPaidEarlyStartsTheNextTermOnTime() throws InterruptedException {
        Shop s = paying("PRO", 25);
        owner.sql("UPDATE subscription SET period_end = now() + interval '3 seconds' WHERE tenant_id = ?").param(s.tenant()).update();
        subscriptions.applyTime();
        String invoice = s.owner().get("/subscription").ok().text("$.data.openInvoices[0].id");
        Caller admin = superAdmin();
        admin.post("/admin/invoices/" + invoice + "/payments", Map.of("note", "Bank transfer UTR 1234")).ok().is("$.data.status", "PAID").is("$.data.paidNote", "Bank transfer UTR 1234");
        Thread.sleep(3500);
        subscriptions.applyTime();
        assertThat(status(s.tenant())).isEqualTo("ACTIVE");
        assertThat(open(s.tenant(), "RENEWAL")).isZero();
        s.owner().get("/subscription").ok().is("$.data.status", "ACTIVE");
    }

    @Test
    void theRenewalCarriesAWaitingDowngradeAndOffer() {
        Shop s = paying("ELITE", 20);
        Caller admin = superAdmin();
        String code = "DIWALI" + (System.nanoTime() % 100000);
        admin.post("/admin/promotions", Map.of("code", code, "percentOff", 10, "startsAt", Instant.now().minusSeconds(60).toString(), "endsAt", Instant.now().plusSeconds(3600).toString()))
                .ok().is("$.data.code", code);
        change(s.owner(), Map.of("plan", "PRO", "promotionCode", code.toLowerCase())).ok().is("$.data.nextPlan", "PRO");
        owner.sql("UPDATE subscription SET period_end = now() + interval '3 days' WHERE tenant_id = ?").param(s.tenant()).update();
        subscriptions.applyTime();
        // Pro 399, less 10% = 359.10, GST 64.64.
        s.owner().get("/subscription").ok().is("$.data.openInvoices[0].plan", "PRO").is("$.data.openInvoices[0].discount", 3990).is("$.data.openInvoices[0].total", 42374);
        s.owner().post("/subscription/quote", Map.of("plan", "PRO", "promotionCode", code)).refused(422, "VALIDATION_FAILED");
        admin.get("/admin/promotions").ok().is("$.data[?(@.code == '" + code + "')].redeemed", List.of(1));
    }

    @Test
    void aBranchOpenedMidTermIsChargedForTheRestOfIt() {
        Shop s = paying("PRO", 10);
        String tax = s.owner().post("/tax-registrations", Map.of("legalName", "Spice House LLP", "gstin", "29ABCDE1234F1Z5", "stateCode", "29", "scheme", "REGULAR"))
                .ok().text("$.data.id");
        Map<String, Object> address = Map.of("line1", "12 MG Road", "city", "Bengaluru", "stateCode", "29", "pinCode", "560001");
        s.owner().post("/branches", Map.of("name", "First", "address", address, "taxRegistrationId", tax, "status", "OPEN")).ok();
        assertThat(open(s.tenant(), "BRANCH")).as("the first branch is in the price").isZero();
        String second = s.owner().post("/branches", Map.of("name", "Second", "address", address, "taxRegistrationId", tax, "status", "OPEN")).ok().text("$.data.id");
        // 20 of 30 days: 399 × 20/30 = 266.00, GST 47.88.
        s.owner().get("/subscription").ok().is("$.data.branchCount", 2).is("$.data.openInvoices[0].kind", "BRANCH").is("$.data.openInvoices[0].total", 31388)
                .is("$.data.openInvoices[0].description", "Branch Second from " + PlatformBilling.date(Instant.now()) + " to "
                        + PlatformBilling.date(owner.sql("SELECT period_end FROM subscription WHERE tenant_id = ?").param(s.tenant()).query(java.sql.Timestamp.class).single().toInstant()));
        owner.sql("UPDATE subscription SET period_end = now() + interval '2 days' WHERE tenant_id = ?").param(s.tenant()).update();
        subscriptions.applyTime();
        assertThat(owner.sql("SELECT branch_count FROM platform_invoice WHERE tenant_id = ? AND kind = 'RENEWAL' AND status = 'OPEN'").param(s.tenant()).query(Integer.class).single()).isEqualTo(2);
        // Closing a branch replaces the open renewal with one for fewer branches.
        s.owner().send(HttpMethod.PUT, "/branches/" + second, Map.of("name", "Second", "address", address, "taxRegistrationId", tax, "status", "CLOSED"), r -> {}).ok();
        assertThat(owner.sql("SELECT branch_count FROM platform_invoice WHERE tenant_id = ? AND kind = 'RENEWAL' AND status = 'OPEN'").param(s.tenant()).query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void thePlatformWebhookIsSignedAndAppliedOnce() {
        Shop s = paying("PRO", 25);
        subscriptions.applyTime();
        String invoice = s.owner().get("/subscription").ok().text("$.data.openInvoices[0].id");
        String order = s.owner().send(HttpMethod.POST, "/subscription/checkout", Map.of("invoiceId", invoice), r -> r.header("Idempotency-Key", "k")).ok().text("$.data.providerOrderId");
        String wrong = "{\"event\":\"order.paid\",\"payload\":{\"payment\":{\"entity\":{\"id\":\"pay_w\",\"order_id\":\"" + order + "\",\"amount\":100}}}}";
        webhook(wrong, "evt-" + UUID.randomUUID()).ok();
        assertThat(open(s.tenant(), "RENEWAL")).as("a payment that does not match is not taken as payment").isEqualTo(1);
        String body = "{\"event\":\"order.paid\",\"payload\":{\"payment\":{\"entity\":{\"id\":\"pay_r\",\"order_id\":\"" + order + "\",\"amount\":47082}}}}";
        browser().send(HttpMethod.POST, "/webhooks/platform/razorpay", null, r -> r.header("X-Razorpay-Signature", "forged").header("X-Razorpay-Event-Id", "e1")
                .contentType("application/json").content(body)).refused(400, "BAD_REQUEST");
        assertThat(open(s.tenant(), "RENEWAL")).isEqualTo(1);
        String event = "evt-" + UUID.randomUUID();
        webhook(body, event).ok();
        webhook(body, event).ok();
        assertThat(open(s.tenant(), "RENEWAL")).isZero();
        assertThat(owner.sql("SELECT count(*) FROM webhook_event WHERE provider_event_id = ?").param(event).query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void invoicesAreNumberedAndPrintGstSplitByState() throws Exception {
        Shop s = paying("PRO", 25);
        subscriptions.applyTime();
        Caller.Reply list = s.owner().get("/subscription/invoices").ok().is("$.data[0].tax", 7182).is("$.data[0].subtotal", 39900);
        assertThat(list.text("$.data[0].number")).matches("PL\\d{4}-\\d+");
        byte[] pdf = s.owner().get(list.text("$.data[0].pdfUrl").replace("/api/v1", "")).raw.getContentAsByteArray();
        try (var doc = Loader.loadPDF(pdf)) {
            String text = new PDFTextStripper().getText(doc);
            assertThat(text).contains("Tax invoice", "29AAACR5055K1Z5", "CGST 9%", "SGST 9%", "₹470.82", "997331");
        }
        UUID other = newRestaurant("Other", "PRO");
        signedIn(newMember(other, "OWNER")).get(list.text("$.data[0].pdfUrl").replace("/api/v1", "")).refused(404, "NOT_FOUND");
    }

    @Test
    void superAdminOverridesExtendsAndVoids() {
        Shop s = paying("PRO", 25);
        subscriptions.applyTime();
        Caller admin = superAdmin();
        String invoice = admin.get("/admin/invoices?status=OPEN&restaurantId=" + s.tenant()).ok().is("$.data[0].restaurantName", "Spice House").text("$.data[0].id");
        admin.post("/admin/invoices/" + invoice + "/void", Map.of("reason", "Wrong branch count")).ok().is("$.data.status", "VOID");
        admin.post("/admin/invoices/" + invoice + "/void", Map.of("reason", "Again")).refused(409, "CONFLICT");
        Instant later = Instant.now().plus(60, ChronoUnit.DAYS);
        admin.send(HttpMethod.PUT, "/admin/restaurants/" + s.tenant() + "/subscription", Map.of("plan", "ELITE", "periodEnd", later.toString(), "reason", "Goodwill after an outage"), r -> {})
                .ok().is("$.data.plan", "ELITE");
        assertThat(owner.sql("SELECT count(*) FROM audit_log WHERE tenant_id = ? AND action = 'Changed the subscription by hand' AND reason = 'Goodwill after an outage'")
                .param(s.tenant()).query(Long.class).single()).isEqualTo(1);
        s.owner().send(HttpMethod.PUT, "/subscription", Map.of(), r -> {}).refused(405, "METHOD_NOT_ALLOWED");
    }

    @Test
    void superAdminChangesAPlanAndAddsAPriceForLater() {
        Caller admin = superAdmin();
        List<String> pro = admin.get("/plans").ok().read("$.data[1].features[?(@.included == true)].feature");
        String from = java.time.LocalDate.now().plusDays(30).toString();
        admin.send(HttpMethod.PUT, "/admin/plans/PRO", Map.of("features", pro, "monthlyPerBranch", 44900, "validFrom", from, "reason", "New prices"), r -> {}).ok()
                .is("$.data.monthlyPerBranch", 39900).is("$.data.nextPrices[0].perBranch", 44900).is("$.data.nextPrices[0].validFrom", from);
        admin.send(HttpMethod.PUT, "/admin/plans/PRO", Map.of("features", List.of("nothing.like.this")), r -> {}).refused(422, "VALIDATION_FAILED");
        admin.send(HttpMethod.PUT, "/admin/plans/PRO", Map.of("features", pro, "monthlyPerBranch", 1, "validFrom", "2020-01-01"), r -> {}).refused(422, "VALIDATION_FAILED");
        owner.sql("DELETE FROM plan_price WHERE plan_code = 'PRO' AND valid_from > current_date").update();
    }

    private Caller.Reply webhook(String body, String eventId) {
        // The raw bytes, exactly as signed.
        return browser().send(HttpMethod.POST, "/webhooks/platform/razorpay", null,
                r -> r.header("X-Razorpay-Signature", Razorpay.hex("platform-webhook-secret", body)).header("X-Razorpay-Event-Id", eventId).contentType("application/json").content(body));
    }
}
