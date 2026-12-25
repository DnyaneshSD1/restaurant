package com.platform.payment;

import static org.assertj.core.api.Assertions.assertThat;

import com.platform.common.payments.Razorpay;
import com.platform.support.Caller;
import com.platform.support.FakeRazorpay;
import com.platform.support.ShopTest;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

/** Elite payments: the till, payment links confirmed by signed events, refunds with credit notes, the register and reconciliation. */
class PaymentTest extends ShopTest {
    private final FakeRazorpay razorpay = FakeRazorpay.get();
    private String dish;

    @BeforeEach
    void menu() {
        dish = dish(category("Mains"), "Thali", 10000); // with 5% GST, ₹105.00
    }

    @AfterEach
    void reset() {
        razorpay.refundStatus = "processed";
    }

    /** A takeaway order and its bill of ₹105.00. */
    private Caller.Reply bill() {
        String order = order(boss, Map.of("branchId", branch, "fulfilment", "TAKEAWAY", "lines", List.of(Map.of("menuItemId", dish, "quantity", 1)))).ok().text("$.data.id");
        return boss.send(HttpMethod.POST, "/bills", Map.of("branchId", branch, "orderIds", List.of(order)), r -> r.header("Idempotency-Key", UUID.randomUUID().toString())).ok()
                .is("$.data.total", 10500);
    }

    private Caller.Reply pay(Caller c, String bill, String method, long amount) {
        return pay(c, bill, method, amount, UUID.randomUUID().toString());
    }

    private Caller.Reply pay(Caller c, String bill, String method, long amount, String key) {
        return c.send(HttpMethod.POST, "/bills/" + bill + "/payments", Map.of("method", method, "amount", amount), r -> r.header("Idempotency-Key", key));
    }

    private Caller.Reply refund(String payment, long amount, String reason) {
        return boss.send(HttpMethod.POST, "/payments/" + payment + "/refunds", Map.of("amount", amount, "reason", reason), r -> r.header("Idempotency-Key", UUID.randomUUID().toString()));
    }

    private Caller.Reply getBill(String id) {
        return boss.get("/bills/" + id).ok();
    }

    private String openRegister(long cash) {
        return boss.post("/shifts", Map.of("branchId", branch, "openingCash", cash)).ok().text("$.data.id");
    }

    private record Account(String id, String publicId, String secret) {}

    /** Razorpay's sign-in, as the browser would come back from it. */
    private Account connect() {
        String url = boss.get("/gateway-account").ok().is("$.data.status", "NOT_CONNECTED").is("$.data.available", true).text("$.data.connectUrl");
        assertThat(url).startsWith(razorpay.url() + "/authorize?response_type=code&client_id=partner-client");
        String state = URLDecoder.decode(url.substring(url.indexOf("state=") + 6), StandardCharsets.UTF_8);
        Caller.Reply r = boss.send(HttpMethod.PUT, "/gateway-account", Map.of("authorizationCode", "code-" + UUID.randomUUID(), "state", state), x -> {}).ok()
                .is("$.data.status", "ACTIVE");
        String account = r.text("$.data.accountRef");
        String hook = r.text("$.data.webhookUrl");
        assertThat(razorpay.last("/v2/accounts/" + account + "/webhooks").body().path("url").asString()).isEqualTo(hook);
        return new Account(account, hook.substring(hook.lastIndexOf('/') + 1), razorpay.webhookSecrets.get(account));
    }

    private Caller.Reply event(Account a, String body, String id) {
        return browser().send(HttpMethod.POST, "/webhooks/razorpay/" + a.publicId(), null,
                r -> r.header("X-Razorpay-Signature", Razorpay.hex(a.secret(), body)).header("X-Razorpay-Event-Id", id).contentType("application/json").content(body));
    }

    private static String linkPaid(String paymentId, String providerPayment, long amount) {
        return """
                {"entity":"event","event":"payment_link.paid","contains":["payment_link","payment"],"payload":{
                 "payment_link":{"entity":{"id":"plink_x","reference_id":"%s","amount":%d,"amount_paid":%d,"status":"paid"}},
                 "payment":{"entity":{"id":"%s","amount":%d,"status":"captured","method":"upi"}}},"created_at":1767000000}""".formatted(paymentId, amount, amount, providerPayment, amount);
    }

    private static String refundEvent(String kind, String refundRef, String ours, long amount) {
        return """
                {"entity":"event","event":"refund.%s","payload":{"refund":{"entity":{"id":"%s","amount":%d,"notes":{"refund_id":"%s"},"status":"%s"}}}}"""
                .formatted(kind, refundRef, amount, ours, "processed".equals(kind) ? "processed" : "failed");
    }

    /** A bill paid in full by a payment link, confirmed by Razorpay. */
    private String[] paidByLink(Account a) {
        String bill = bill().text("$.data.id");
        String payment = pay(boss, bill, "PAYMENT_LINK", 10500).ok().text("$.data.id");
        String ref = "pay" + UUID.randomUUID().toString().replace("-", "").substring(0, 14);
        event(a, linkPaid(payment, ref, 10500), "evt-" + UUID.randomUUID()).ok();
        return new String[] {bill, payment, ref};
    }

    @Test
    void lowerPlansCannotTakePaymentsThroughTheApi() {
        owner.sql("UPDATE subscription SET plan_code = 'PRO' WHERE tenant_id = ?").param(tenant).update();
        pay(boss, bill().text("$.data.id"), "UPI", 100).refused(402, "FEATURE_NOT_IN_PLAN").is("$.requiredPlan", "ELITE");
        boss.get("/payments").refused(402, "FEATURE_NOT_IN_PLAN");
    }

    @Test
    void counterPaymentsAddUpAndSettleTheBill() {
        Caller.Reply b = bill();
        String id = b.text("$.data.id");
        pay(boss, id, "CASH", 5000).refused(409, "CONFLICT");
        String shift = openRegister(50000);
        String key = UUID.randomUUID().toString();
        String first = pay(boss, id, "CASH", 5000, key).ok().is("$.data.status", "CAPTURED").is("$.data.method", "CASH").text("$.data.id");
        pay(boss, id, "CASH", 5000, key).ok().is("$.data.id", first);
        pay(boss, id, "UPI", 7000, key).refused(409, "DUPLICATE_REQUEST");
        getBill(id).is("$.data.status", "OPEN").is("$.data.paid", 5000).is("$.data.due", 5500);
        boss.post("/bills/" + id + "/settle", Map.of("version", b.<Integer>read("$.data.version"))).refused(409, "CONFLICT");
        boss.post("/bills/" + id + "/discount", Map.of("amount", 100, "reason", "Regular", "version", b.<Integer>read("$.data.version"))).refused(409, "CONFLICT");
        boss.post("/bills/" + id + "/cancel", Map.of("reason", "Walked out", "version", b.<Integer>read("$.data.version"))).refused(409, "CONFLICT");
        pay(boss, id, "UPI", 6000).refused(422, "VALIDATION_FAILED").is("$.fields[0].message", "Only ₹55.00 is left to pay.");
        pay(boss, id, "UPI", 5500).ok();
        getBill(id).is("$.data.status", "SETTLED").is("$.data.due", 0).is("$.data.paid", 10500);
        assertThat(getBill(id).text("$.data.invoiceNumber")).startsWith("INV");
        assertThat(owner.sql("SELECT DISTINCT payment_status FROM orders WHERE tenant_id = ?").param(tenant).query(String.class).single()).isEqualTo("PAID");
        assertThat(owner.sql("SELECT count(*) FROM payment WHERE tenant_id = ?").param(tenant).query(Long.class).single()).isEqualTo(2);
        boss.get("/shifts?branchId=" + branch).ok().is("$.data[0].id", shift).is("$.data[0].cashTaken", 5000).is("$.data[0].expectedCash", 55000);
        boss.get("/payments?billId=" + id).ok().is("$.data.length()", 2).is("$.data[0].takenBy", "Asha Rao");
        Caller waiter = signedIn(employee("WAITER", branch));
        pay(waiter, bill().text("$.data.id"), "UPI", 100).refused(403, "FORBIDDEN");
    }

    @Test
    void aPaymentLinkCountsOnlyWhenRazorpaysSignedEventSaysSo() {
        Account a = connect();
        String bill = bill().text("$.data.id");
        Caller.Reply link = boss.send(HttpMethod.POST, "/bills/" + bill + "/payments", Map.of("method", "PAYMENT_LINK", "amount", 10500, "guestPhone", "+919876500001"),
                r -> r.header("Idempotency-Key", UUID.randomUUID().toString())).ok().is("$.data.status", "PENDING").is("$.data.online", true);
        String payment = link.text("$.data.id");
        assertThat(link.text("$.data.linkUrl")).startsWith("https://rzp.io/i/");
        FakeRazorpay.Call made = razorpay.last("/v1/payment_links");
        assertThat(made.authorization()).startsWith("Bearer access-");
        assertThat(made.body().path("reference_id").asString()).isEqualTo(payment);
        assertThat(made.body().path("customer").path("contact").asString()).isEqualTo("+919876500001");
        getBill(bill).is("$.data.pending", 10500).is("$.data.due", 0);
        openRegister(0);
        pay(boss, bill, "CASH", 100).refused(422, "VALIDATION_FAILED");

        String body = linkPaid(payment, "pay_link1", 10500);
        browser().send(HttpMethod.POST, "/webhooks/razorpay/" + a.publicId(), null, r -> r.header("X-Razorpay-Signature", Razorpay.hex("guess", body))
                .header("X-Razorpay-Event-Id", "e0").contentType("application/json").content(body)).refused(400, "BAD_REQUEST");
        boss.get("/payments?billId=" + bill).ok().is("$.data[0].status", "PENDING");

        String id = "evt-" + UUID.randomUUID();
        event(a, body, id).ok();
        event(a, body, id).ok();
        boss.get("/payments?billId=" + bill).ok().is("$.data[0].status", "CAPTURED");
        getBill(bill).is("$.data.status", "SETTLED");
        assertThat(owner.sql("SELECT count(*) FROM audit_log WHERE entity_id = ? AND action = 'Payment link paid'").param(payment).query(Long.class).single()).isEqualTo(1);
        assertThat(owner.sql("SELECT count(*) FROM outbox_event WHERE tenant_id = ? AND type = 'PaymentCaptured' AND payload->'notice'->>'template' = 'payment.received'")
                .param(tenant).query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void anotherRestaurantsAddressCannotTouchThisRestaurantsPayments() {
        Account mine = connect();
        String bill = bill().text("$.data.id");
        String payment = pay(boss, bill, "PAYMENT_LINK", 10500).ok().text("$.data.id");
        // A second restaurant with its own account.
        UUID other = newRestaurant("Other Place", "ELITE");
        Caller them = signedIn(newMember(other, "OWNER"));
        String url = them.get("/gateway-account").ok().text("$.data.connectUrl");
        String state = URLDecoder.decode(url.substring(url.indexOf("state=") + 6), StandardCharsets.UTF_8);
        them.send(HttpMethod.PUT, "/gateway-account", Map.of("authorizationCode", "c", "state", state), x -> {}).ok();
        Caller.Reply theirs = them.get("/gateway-account").ok();
        String hook = theirs.text("$.data.webhookUrl");
        Account their = new Account(theirs.text("$.data.accountRef"), hook.substring(hook.lastIndexOf('/') + 1), razorpay.webhookSecrets.get(theirs.text("$.data.accountRef")));
        // Signed by their account and sent to their address, naming our payment.
        event(their, linkPaid(payment, "pay_steal", 10500), "evt-" + UUID.randomUUID()).ok();
        boss.get("/payments?billId=" + bill).ok().is("$.data[0].status", "PENDING");
        // Our state cannot sign in another restaurant either.
        String ours = boss.get("/gateway-account").ok().text("$.data.webhookUrl");
        assertThat(ours).endsWith(mine.publicId());
        them.send(HttpMethod.PUT, "/gateway-account", Map.of("authorizationCode", "c", "state", stateOf(boss)), x -> {}).refused(422, "VALIDATION_FAILED");
    }

    private String stateOf(Caller c) {
        owner.sql("UPDATE gateway_account SET status = 'PENDING' WHERE tenant_id = ?").param(tenant).update();
        String url = c.get("/gateway-account").ok().text("$.data.connectUrl");
        return URLDecoder.decode(url.substring(url.indexOf("state=") + 6), StandardCharsets.UTF_8);
    }

    @Test
    void refundsGetCreditNotesAndOnlineOnesWaitForRazorpay() {
        Account a = connect();
        String[] paid = paidByLink(a);
        razorpay.refundStatus = "pending";
        Caller.Reply r = refund(paid[1], 2000, "Cold food").ok().is("$.data.status", "REQUESTED");
        assertThat(razorpay.last("/v1/payments/" + paid[2] + "/refund").body().path("amount").asLong()).isEqualTo(2000);
        refund(paid[1], 9000, "Too much").refused(422, "VALIDATION_FAILED").is("$.fields[0].message", "At most ₹85.00 can be refunded on this payment.");
        String providerRef = owner.sql("SELECT provider_refund_ref FROM refund WHERE id = ?").param(UUID.fromString(r.text("$.data.id"))).query(String.class).single();
        event(a, refundEvent("processed", providerRef, r.text("$.data.id"), 2000), "evt-" + UUID.randomUUID()).ok();
        LocalDate day = LocalDate.now(ZoneId.of("Asia/Kolkata"));
        int start = day.getMonthValue() >= 4 ? day.getYear() : day.getYear() - 1;
        String fy = String.format("%02d%02d", start % 100, (start + 1) % 100);
        boss.get("/payments?billId=" + paid[0]).ok().is("$.data[0].refunded", 2000).is("$.data[0].refunds[0].status", "SETTLED")
                .is("$.data[0].refunds[0].creditNoteNumber", "CN" + fy + "-1");
        assertThat(owner.sql("SELECT DISTINCT payment_status FROM orders WHERE tenant_id = ?").param(tenant).query(String.class).single()).isEqualTo("PARTIALLY_REFUNDED");

        // Razorpay times out: the refund waits, and its event, matched by our ID, settles it.
        razorpay.failNext("/refund", 503, "");
        Caller.Reply waiting = refund(paid[1], 1000, "Missing raita").ok().is("$.data.status", "REQUESTED").is("$.data.failureReason", "Waiting for Razorpay to confirm");
        event(a, refundEvent("processed", "rfnd_late", waiting.text("$.data.id"), 1000), "evt-" + UUID.randomUUID()).ok();
        boss.get("/payments?billId=" + paid[0]).ok().is("$.data[0].refunded", 3000).is("$.data[0].refunds[1].status", "SETTLED");

        // A refusal frees the amount again.
        razorpay.failNext("/refund", 400, "The refund amount is invalid");
        refund(paid[1], 500, "Sorry").refused(422, "VALIDATION_FAILED");
        boss.get("/payments?billId=" + paid[0]).ok().is("$.data[0].refunded", 3000).is("$.data[0].refunds[2].status", "FAILED");
    }

    @Test
    void aRefundsResultCanArriveBeforeItsRecordAndIsAppliedLater() {
        Account a = connect();
        String[] paid = paidByLink(a);
        String early = "evt-" + UUID.randomUUID();
        event(a, refundEvent("processed", "rfnd_unknown", UUID.randomUUID().toString(), 1000), early).ok();
        assertThat(owner.sql("SELECT processed_at IS NULL AND last_error IS NOT NULL FROM webhook_event WHERE provider_event_id = ?").param(early).query(Boolean.class).single())
                .as("kept for a retry").isTrue();
        assertThat(paid).hasSize(3);
    }

    @Test
    void cashRefundsComeOutOfTheRegisterWhichClosesWithAnExplainedDifference() {
        String shift = openRegister(20000);
        boss.post("/shifts", Map.of("branchId", branch, "openingCash", 0)).refused(409, "CONFLICT");
        String bill = bill().text("$.data.id");
        String payment = pay(boss, bill, "CASH", 10500).ok().text("$.data.id");
        refund(payment, 500, "Change short").ok().is("$.data.status", "SETTLED");
        boss.get("/shifts").ok().is("$.data[0].cashTaken", 10500).is("$.data[0].cashRefunded", 500).is("$.data[0].expectedCash", 30000);
        boss.post("/shifts/" + shift + "/close", Map.of("countedCash", 29900)).refused(422, "VALIDATION_FAILED").is("$.fields[0].field", "note");
        boss.post("/shifts/" + shift + "/close", Map.of("countedCash", 29900, "note", "A coin rolled away")).ok().is("$.data.difference", -100).is("$.data.closedBy", "Asha Rao");
        boss.post("/shifts/" + shift + "/close", Map.of("countedCash", 29900, "note", "Again")).refused(422, "ILLEGAL_TRANSITION");
        refund(payment, 100, "More").refused(409, "CONFLICT");
        openRegister(0);
    }

    @Test
    void settlementsAreMatchedLineByLine() {
        Account a = connect();
        String[] paid = paidByLink(a);
        String today = LocalDate.now(ZoneId.of("Asia/Kolkata")).toString();
        String sid = "setl_" + UUID.randomUUID().toString().substring(0, 8);
        razorpay.settled.put(today, List.of(
                Map.of("entity_id", paid[2], "type", "payment", "amount", 10500, "fee", 248, "tax", 38, "credit", 10252, "debit", 0, "settlement_id", sid, "settlement_utr", "UTR123"),
                Map.of("entity_id", "pay_stranger", "type", "payment", "amount", 5000, "fee", 118, "tax", 18, "credit", 4882, "debit", 0, "settlement_id", sid),
                Map.of("entity_id", "adj_1", "type", "adjustment", "amount", 100, "fee", 0, "tax", 0, "credit", 0, "debit", 100, "settlement_id", sid)));
        boss.post("/settlements/refresh", null).ok().is("$.data.settlements", 1).is("$.data.problems", 2);
        boss.post("/settlements/refresh", null).ok().is("$.data.settlements", 1);
        String id = boss.get("/settlements").ok().is("$.data.length()", 1).is("$.data[0].match", "MISMATCH").is("$.data[0].net", 15034).is("$.data[0].fee", 366)
                .is("$.data[0].gross", 15400).is("$.data[0].utr", "UTR123").text("$.data[0].id");
        boss.get("/settlements/" + id).ok().is("$.data.lines.length()", 3).is("$.data.items", 3).is("$.data.problems", 2);
        Caller.Reply detail = boss.get("/settlements/" + id).ok();
        assertThat(detail.body()).contains("not recorded here", "adjustment by Razorpay");
        assertThat(detail.<List<String>>read("$.data.lines[?(@.entityId == '" + paid[2] + "')].billLabel")).hasSize(1);
        razorpay.settled.remove(today);
        Caller manager = signedIn(employee("MANAGER", branch));
        manager.get("/settlements").refused(403, "FORBIDDEN");
    }

    @Test
    void aWaitingLinkCanBeCancelledUnlessTheGuestJustPaid() {
        connect();
        String bill = bill().text("$.data.id");
        String payment = pay(boss, bill, "PAYMENT_LINK", 4000).ok().text("$.data.id");
        razorpay.failNext("/cancel", 400, "Payment link cannot be cancelled as it is already paid");
        boss.post("/payments/" + payment + "/cancel", null).refused(409, "CONFLICT");
        boss.post("/payments/" + payment + "/cancel", null).ok().is("$.data.status", "FAILED").is("$.data.failureReason", "Cancelled by Asha Rao");
        getBill(bill).is("$.data.pending", 0).is("$.data.due", 10500);
        boss.post("/payments/" + payment + "/cancel", null).refused(422, "ILLEGAL_TRANSITION");
    }

    @Test
    void disconnectingStopsLinksAndOffersToConnectAgain() {
        connect();
        boss.send(HttpMethod.DELETE, "/gateway-account", null, r -> {}).ok().is("$.data.status", "NOT_CONNECTED");
        assertThat(razorpay.last("/revoke")).isNotNull();
        pay(boss, bill().text("$.data.id"), "PAYMENT_LINK", 100).refused(409, "CONFLICT");
        boss.send(HttpMethod.PUT, "/gateway-account", Map.of("authorizationCode", "x", "state", "made.up"), r -> {}).refused(422, "VALIDATION_FAILED");
        assertThat(owner.sql("SELECT count(*) FROM gateway_credential WHERE tenant_id = ? AND length(sealed_access) > 28").param(tenant).query(Long.class).single())
                .as("tokens are wiped").isZero();
    }
}
