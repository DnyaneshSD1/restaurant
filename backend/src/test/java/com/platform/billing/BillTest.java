package com.platform.billing;

import static org.assertj.core.api.Assertions.assertThat;

import com.platform.support.Caller;
import com.platform.support.ShopTest;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

class BillTest extends ShopTest {
    private String dal;
    private String naan;
    private String table;
    private Caller waiter;
    private Caller cashier;
    private Caller chef;
    private final String fy = Bills.financialYear(LocalDate.now(java.time.ZoneId.of("Asia/Kolkata")));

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

    private Caller.Reply bill(Caller c, String... orders) {
        return keyed(c, UUID.randomUUID().toString(), orders);
    }

    private Caller.Reply keyed(Caller c, String key, String... orders) {
        return c.send(HttpMethod.POST, "/bills", Map.of("branchId", branch, "orderIds", List.of(orders)), r -> r.header("Idempotency-Key", key));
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

    private Caller.Reply settle(Caller c, Caller.Reply bill) {
        return c.post("/bills/" + bill.text("$.data.id") + "/settle", Map.of("version", bill.read("$.data.version")));
    }

    private long openVisits() {
        return owner.sql("SELECT count(*) FROM table_session WHERE tenant_id = ? AND closed_at IS NULL").param(tenant).query(Long.class).single();
    }

    @Test
    void aTablesBillHasGstInEqualHalvesAndRoundsToTheRupee() {
        String order = served(2, 1);
        // 2 × 180.50 + 40 = 401.00; GST 5% = 20.05, so 10.025 each, rounded to 10.03; 421.06 rounds to 421
        bill(cashier, order).ok().is("$.data.label", "Table T1").is("$.data.subtotal", 40100).is("$.data.cgst", 1003).is("$.data.sgst", 1003)
                .is("$.data.roundOff", -6).is("$.data.total", 42100).is("$.data.due", 42100).is("$.data.status", "OPEN").is("$.data.lines.length()", 2).is("$.data.lines[0].taxRate", 500);
        bill(waiter, order).refused(403, "FORBIDDEN");
        signedIn(newMember(newRestaurant("Other", "ELITE"), "OWNER")).send(HttpMethod.POST, "/bills", Map.of("branchId", branch, "orderIds", List.of(order)), r -> r.header("Idempotency-Key", UUID.randomUUID().toString())).refused(404, "NOT_FOUND");
    }

    @Test
    void askingTwiceGivesOneBill() throws Exception {
        String order = served(1, 0);
        String key = UUID.randomUUID().toString();
        List<Callable<String>> same = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            same.add(() -> keyed(cashier, key, order).ok().text("$.data.id"));
        }
        try (var pool = Executors.newFixedThreadPool(5)) {
            Set<String> ids = new HashSet<>();
            for (Future<String> f : pool.invokeAll(same)) {
                ids.add(f.get());
            }
            assertThat(ids).hasSize(1);
        }
        bill(cashier, order).ok().is("$.data.id", bill(cashier, order).text("$.data.id"));
        assertThat(owner.sql("SELECT count(*) FROM bill WHERE tenant_id = ?").param(tenant).query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void settlingIssuesConsecutiveInvoicesAndFinishesTheVisit() {
        Caller.Reply first = bill(cashier, served(1, 0)).ok();
        String invoice = settle(cashier, first).ok().is("$.data.status", "SETTLED").is("$.data.due", 0).is("$.data.invoiceKind", "TAX_INVOICE").text("$.data.invoiceNumber");
        assertThat(invoice).isEqualTo("INV" + fy + "-1");
        settle(cashier, first).ok().is("$.data.invoiceNumber", invoice); // a repeat changes nothing
        String order = first.text("$.data.orderIds[0]");
        waiter.get("/orders/" + order).ok().is("$.data.status", "COMPLETED").is("$.data.paymentStatus", "SETTLED_OFFLINE");
        assertThat(openVisits()).isZero();
        Caller.Reply second = bill(cashier, served(1, 0)).ok();
        settle(cashier, second).ok().is("$.data.invoiceNumber", "INV" + fy + "-2");
        boss.post("/bills/" + first.text("$.data.id") + "/discount", Map.of("amount", 100, "reason", "Late", "version", 2)).refused(422, "ILLEGAL_TRANSITION");
        settle(waiter, second).refused(403, "FORBIDDEN");
    }

    @Test
    void manyBillsSettledAtOnceGetNumbersWithoutGaps() throws Exception {
        List<Caller.Reply> bills = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            String o = order(waiter, Map.of("branchId", branch, "fulfilment", "TAKEAWAY", "lines", List.of(Map.of("menuItemId", naan, "quantity", 1)))).ok().text("$.data.id");
            bills.add(bill(cashier, o).ok());
        }
        List<Callable<String>> all = bills.stream().map(b -> (Callable<String>) () -> settle(cashier, b).ok().text("$.data.invoiceNumber")).toList();
        try (var pool = Executors.newFixedThreadPool(4)) {
            Set<String> numbers = new HashSet<>();
            for (Future<String> f : pool.invokeAll(all)) {
                numbers.add(f.get());
            }
            assertThat(numbers).containsExactlyInAnyOrder("INV" + fy + "-1", "INV" + fy + "-2", "INV" + fy + "-3", "INV" + fy + "-4", "INV" + fy + "-5", "INV" + fy + "-6", "INV" + fy + "-7", "INV" + fy + "-8");
        }
    }

    @Test
    void aDiscountComesBeforeTaxAndNeedsAReasonAndTheLatestVersion() {
        Caller.Reply b = bill(cashier, served(2, 1)).ok();
        String id = b.text("$.data.id");
        cashier.post("/bills/" + id + "/discount", Map.of("percent", 10, "reason", "Regular", "version", 0)).refused(403, "FORBIDDEN");
        boss.post("/bills/" + id + "/discount", Map.of("percent", 10, "reason", "", "version", 0)).refused(422, "VALIDATION_FAILED");
        boss.post("/bills/" + id + "/discount", Map.of("percent", 10, "amount", 5, "reason", "Regular", "version", 0)).refused(422, "VALIDATION_FAILED");
        // 10% of 401.00 is 40.10; GST on 360.90 is 18.045, so 9.02 and 9.02 rounded; 378.94 rounds to 379
        boss.post("/bills/" + id + "/discount", Map.of("percent", 10, "reason", "Regular guest", "version", 0)).ok().is("$.data.discount", 4010).is("$.data.cgst", 902)
                .is("$.data.total", 37900).is("$.data.discountReason", "Regular guest").is("$.data.version", 1);
        boss.post("/bills/" + id + "/discount", Map.of("amount", 1000, "reason", "x again", "version", 0)).refused(409, "CONFLICT");
        boss.post("/bills/" + id + "/discount", Map.of("amount", 40101, "reason", "Too much", "version", 1)).refused(422, "VALIDATION_FAILED");
        assertThat(owner.sql("SELECT count(*) FROM audit_log WHERE tenant_id = ? AND action = 'Gave a discount'").param(tenant).query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void anEqualSplitAddsUpToThePaisaAndCannotBeRepeated() {
        Caller.Reply b = bill(cashier, served(1, 0)).ok(); // 180.50 + 9.03 GST, 190
        boss.post("/bills/" + b.text("$.data.id") + "/discount", Map.of("amount", 50, "reason", "Coupon", "version", 0)).ok();
        Caller.Reply parts = cashier.post("/bills/" + b.text("$.data.id") + "/split", Map.of("ways", 3, "version", 1)).ok().is("$.data.length()", 3)
                .is("$.data[0].label", "Table T1 (1 of 3)").is("$.data[0].lines[0].quantity", 0.333).is("$.data[2].lines[0].quantity", 0.334);
        long subtotal = 0;
        long discount = 0;
        for (int i = 0; i < 3; i++) {
            subtotal += ((Number) parts.read("$.data[" + i + "].subtotal")).longValue();
            discount += ((Number) parts.read("$.data[" + i + "].discount")).longValue();
        }
        assertThat(subtotal).isEqualTo(18050);
        assertThat(discount).isEqualTo(50);
        cashier.get("/bills/" + b.text("$.data.id")).ok().is("$.data.status", "CANCELLED").is("$.data.cancelReason", "Split into 3 bills");
        cashier.post("/bills/" + b.text("$.data.id") + "/split", Map.of("ways", 3, "version", 1)).ok().is("$.data[0].id", parts.text("$.data[0].id"));
        for (int i = 0; i < 3; i++) {
            settle(cashier, cashier.get("/bills/" + parts.text("$.data[" + i + "].id")).ok()).ok();
        }
        assertThat(openVisits()).isZero();
    }

    @Test
    void aSplitByDishesMustShareOutEveryDish() {
        Caller.Reply b = bill(cashier, served(2, 1)).ok();
        String id = b.text("$.data.id");
        String dalLine = b.text("$.data.lines[?(@.name == 'Dal')].orderItemId").replaceAll("[\\[\\]\"]", "");
        String naanLine = b.text("$.data.lines[?(@.name == 'Naan')].orderItemId").replaceAll("[\\[\\]\"]", "");
        List<Map<String, Object>> incomplete = List.of(Map.of("lines", List.of(Map.of("orderLineId", dalLine, "quantity", 1))), Map.of("lines", List.of(Map.of("orderLineId", naanLine, "quantity", 1))));
        cashier.post("/bills/" + id + "/split", Map.of("parts", incomplete, "version", 0)).refused(422, "VALIDATION_FAILED");
        List<Map<String, Object>> parts = List.of(Map.of("lines", List.of(Map.of("orderLineId", dalLine, "quantity", 1))),
                Map.of("lines", List.of(Map.of("orderLineId", dalLine, "quantity", 1), Map.of("orderLineId", naanLine, "quantity", 1))));
        cashier.post("/bills/" + id + "/split", Map.of("parts", parts, "version", 0)).ok().is("$.data[0].subtotal", 18050).is("$.data[1].subtotal", 22050);
    }

    @Test
    void ordersOfOneTableAreMergedOnPro() {
        String first = served(1, 0);
        String second = served(0 + 1, 1);
        Caller.Reply alone = bill(cashier, first).ok();
        Caller.Reply both = bill(cashier, first, second).ok().is("$.data.orderIds.length()", 2).is("$.data.subtotal", 18050 + 18050 + 4000);
        cashier.get("/bills/" + alone.text("$.data.id")).ok().is("$.data.status", "CANCELLED").is("$.data.cancelReason", "Merged into a new bill");
        settle(cashier, both).ok();
        bill(cashier, first).refused(409, "CONFLICT");

        owner.sql("UPDATE subscription SET plan_code = 'BASIC' WHERE tenant_id = ?").param(tenant).update();
        String third = served(1, 0);
        String fourth = served(1, 0);
        bill(cashier, third, fourth).refused(402, "FEATURE_NOT_IN_PLAN");
        Caller.Reply one = bill(cashier, third).ok();
        cashier.post("/bills/" + one.text("$.data.id") + "/split", Map.of("ways", 2, "version", 0)).refused(402, "FEATURE_NOT_IN_PLAN");
    }

    @Test
    void cancellingAPaidBillIssuesACreditNoteAndTheOrdersAreOwedAgain() {
        Caller.Reply b = bill(cashier, served(1, 0)).ok();
        Caller.Reply paid = settle(cashier, b).ok();
        String id = b.text("$.data.id");
        cashier.post("/bills/" + id + "/cancel", Map.of("reason", "Wrong table", "version", 1)).refused(403, "FORBIDDEN");
        boss.post("/bills/" + id + "/cancel", Map.of("reason", "Wrong table", "version", 0)).refused(409, "CONFLICT");
        boss.post("/bills/" + id + "/cancel", Map.of("reason", "Wrong table", "version", (Integer) paid.read("$.data.version"))).ok().is("$.data.status", "CANCELLED")
                .is("$.data.creditNoteNumber", "CN" + fy + "-1").is("$.data.invoiceNumber", "INV" + fy + "-1");
        waiter.get("/orders/" + b.text("$.data.orderIds[0]")).ok().is("$.data.paymentStatus", "UNPAID");
        assertThat(owner.sql("SELECT amount_paise FROM credit_note WHERE tenant_id = ?").param(tenant).query(Long.class).single()).isEqualTo(19000L);
        // The dishes can be billed again, correctly this time.
        bill(cashier, b.text("$.data.orderIds[0]")).ok().is("$.data.total", 19000);
        Caller.Reply open = bill(cashier, served(1, 0)).ok();
        boss.post("/bills/" + open.text("$.data.id") + "/cancel", Map.of("reason", "Mistake", "version", 0)).ok().is("$.data.status", "CANCELLED");
    }

    @Test
    void theCompositionSchemeGivesABillOfSupplyWithoutGst() {
        String registration = boss.post("/tax-registrations", Map.of("legalName", "Spice", "gstin", "29ABCDE1234F2Z4", "stateCode", "29", "scheme", "COMPOSITION")).ok().text("$.data.id");
        put(boss, "/branches/" + branch, Map.of("name", "Indiranagar", "address", ADDRESS, "taxRegistrationId", registration, "status", "OPEN")).ok();
        Caller.Reply b = bill(cashier, served(1, 0)).ok().is("$.data.cgst", 0).is("$.data.total", 18100).is("$.data.roundOff", 50);
        settle(cashier, b).ok().is("$.data.invoiceKind", "BILL_OF_SUPPLY").is("$.data.invoiceNumber", "BOS" + fy + "-1");
    }

    @Test
    void theReceiptShowsTheInvoiceAndOnlyItsGuestMayDownloadIt() throws Exception {
        String code = qr(Map.of("tableId", table));
        Caller guest = guest();
        String session = guest.post("/qr/" + code + "/sessions", null).ok().text("$.data.sessionId");
        String order = order(guest, Map.of("branchId", branch, "fulfilment", "DINE_IN", "tableSessionId", session, "lines", List.of(Map.of("menuItemId", dal, "quantity", 1)))).ok().text("$.data.id");
        move(waiter, order, "CONFIRMED", null, 0).ok();
        Caller.Reply b = bill(cashier, order).ok();
        settle(cashier, b).ok();
        Caller.Reply pdf = cashier.get("/bills/" + b.text("$.data.id") + "/receipt.pdf").ok();
        assertThat(pdf.raw.getContentType()).isEqualTo("application/pdf");
        try (var doc = Loader.loadPDF(pdf.raw.getContentAsByteArray())) {
            assertThat(new PDFTextStripper().getText(doc)).contains("TAX INVOICE", "INV" + fy + "-1", "29ABCDE1234F1Z5", "₹190.00", "CGST", "Dal", "Table T1");
        }
        guest.get("/bills/" + b.text("$.data.id") + "/receipt.pdf").ok();
        guest().get("/bills/" + b.text("$.data.id") + "/receipt.pdf").refused(404, "NOT_FOUND");
        waiter.get("/bills/" + b.text("$.data.id") + "/receipt.pdf").refused(403, "FORBIDDEN");
    }

    @Test
    void askingForTheBillMarksTheTableAndTellsTheTill() {
        String order = served(1, 0);
        Person till = employee("CASHIER", branch);
        waiter.post("/orders/" + order + "/bill-request", null).ok();
        boss.get("/tables").ok().is("$.data[0].billRequestedAt", boss.get("/tables").text("$.data[0].billRequestedAt"));
        assertThat(boss.get("/tables").text("$.data[0].billRequestedAt")).isNotBlank();
        String payload = owner.sql("SELECT payload::text FROM outbox_event WHERE tenant_id = ? AND type = 'BillRequested'").param(tenant).query(String.class).single();
        assertThat(payload).contains("bill.requested", till.id().toString(), "Table T1");
        chef.post("/orders/" + order + "/bill-request", null).refused(403, "FORBIDDEN");
    }

    @Test
    void theDashboardCountsTodaysBillsAndBestSellers() {
        settle(cashier, bill(cashier, served(2, 1)).ok()).ok();
        String cancelled = order(waiter, dineIn(table, naan, 1)).ok().text("$.data.id");
        move(waiter, cancelled, "CANCELLED", "Mistake", 1).ok();
        order(waiter, dineIn(table, naan, 3)).ok();
        boss.get("/dashboard").ok().is("$.data.revenueToday", 42100).is("$.data.orders", 3).is("$.data.completed", 1).is("$.data.cancelled", 1).is("$.data.pending", 1)
                .is("$.data.averageOrder", 42100).is("$.data.bestSellers[0].name", "Naan").is("$.data.bestSellers[0].quantity", 4).is("$.data.bestSellers[1].name", "Dal");
        waiter.get("/dashboard").refused(403, "FORBIDDEN");
    }

    @Test
    void afterExpiryOpenTablesCanStillBeBilledAndPaid() {
        String order = served(1, 0);
        owner.sql("UPDATE subscription SET status = 'EXPIRED' WHERE tenant_id = ?").param(tenant).update();
        settle(cashier, bill(cashier, order).ok()).ok().is("$.data.status", "SETTLED");
    }
}
