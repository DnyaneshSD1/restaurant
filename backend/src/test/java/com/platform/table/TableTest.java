package com.platform.table;

import static org.assertj.core.api.Assertions.assertThat;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.client.j2se.BufferedImageLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import com.platform.support.Caller;
import com.platform.support.ShopTest;
import java.io.ByteArrayInputStream;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

class TableTest extends ShopTest {
    @Test
    void tablesBelongToABranchAndHaveUniqueLabels() {
        String id = table("T1");
        boss.post("/tables", Map.of("branchId", branch, "label", "t1", "seats", 2, "active", true)).refused(422, "VALIDATION_FAILED").is("$.fields[0].field", "label");
        put(boss, "/tables/" + id, Map.of("branchId", branch, "label", "T1", "seats", 6, "area", "Terrace", "active", true)).ok().is("$.data.seats", 6).is("$.data.area", "Terrace");
        String second = newBranch("Koramangala", "OPEN");
        put(boss, "/tables/" + id, Map.of("branchId", second, "label", "T1", "seats", 6, "active", true)).refused(422, "VALIDATION_FAILED");
        Caller waiter = signedIn(employee("WAITER", second));
        waiter.get("/tables").ok().is("$.data.length()", 0);
        waiter.get("/tables?branchId=" + branch).refused(404, "NOT_FOUND");
        waiter.post("/tables", Map.of("branchId", second, "label", "T9", "seats", 2, "active", true)).refused(403, "FORBIDDEN");
    }

    @Test
    void onlyPeopleWhoWorkThereAreAssigned() {
        String id = table("T1");
        Person here = employee("WAITER", branch);
        Person elsewhere = employee("WAITER", newBranch("Koramangala", "OPEN"));
        put(boss, "/tables/" + id + "/assignments", Map.of("membershipIds", List.of(membership(elsewhere)))).refused(422, "VALIDATION_FAILED");
        put(boss, "/tables/" + id + "/assignments", Map.of("membershipIds", List.of(membership(here)))).ok();
        boss.get("/tables").ok().is("$.data[0].assignedTo[0]", membership(here));
    }

    @Test
    void theGuestSeesTheMenuOnlyAfterVerifyingTheirPhone() {
        dish(category("Mains"), "Dal", 18000);
        String code = qr(Map.of("tableId", table("T1")));
        Caller.Reply greeting = browser().get("/qr/" + code).ok().is("$.data.restaurantName", "Spice House").is("$.data.branchName", "Indiranagar").is("$.data.signInRequired", true);
        assertThat(greeting.body()).doesNotContain("Dal");
        browser().post("/qr/" + code + "/sessions", null).refused(401, "UNAUTHENTICATED");
        Caller.Reply first = guest().post("/qr/" + code + "/sessions", null).ok().is("$.data.tableLabel", "T1").is("$.data.menu.categories[0].items[0].name", "Dal");
        guest().post("/qr/" + code + "/sessions", null).ok().is("$.data.sessionId", first.text("$.data.sessionId"));
        boss.post("/qr/" + code + "/sessions", null).refused(403, "FORBIDDEN");
        boss.get("/tables").ok().is("$.data[0].openSessionId", first.text("$.data.sessionId"));
    }

    @Test
    void aNewCodeReplacesTheOldPrint() {
        String table = table("T1");
        String old = qr(Map.of("tableId", table));
        String fresh = qr(Map.of("tableId", table));
        browser().get("/qr/" + old).refused(404, "NOT_FOUND");
        browser().get("/qr/" + fresh).ok();
        browser().get("/qr/nonsense").refused(404, "NOT_FOUND");
        boss.get("/qr-codes").ok().is("$.data.length()", 1);
    }

    @Test
    void aCodeForTheWholeRestaurantAsksForTheBranch() {
        newBranch("Koramangala", "DRAFT");
        String code = qr(Map.of());
        browser().get("/qr/" + code).ok().is("$.data.branches.length()", 1).is("$.data.branches[0].name", "Indiranagar");
        Caller guest = guest();
        guest.post("/qr/" + code + "/sessions", null).refused(422, "VALIDATION_FAILED");
        Caller.Reply r = guest.post("/qr/" + code + "/sessions", Map.of("branchId", branch)).ok().is("$.data.branchId", branch);
        assertThat(r.body()).doesNotContain("sessionId");
        guest.post("/qr/" + code + "/sessions", Map.of("branchId", "00000000-0000-0000-0000-000000000001")).refused(404, "NOT_FOUND");
    }

    @Test
    void thePictureScansAndTheCardNamesTheTable() throws Exception {
        Caller.Reply made = boss.post("/qr-codes", Map.of("tableId", table("T7"), "foreground", "#7a1f3d")).ok();
        Caller.Reply png = boss.send(HttpMethod.GET, made.text("$.data.pngUrl").replace("/api/v1", ""), null, r -> {}).ok();
        assertThat(png.raw.getContentType()).isEqualTo("image/png");
        var bitmap = new BinaryBitmap(new HybridBinarizer(new BufferedImageLuminanceSource(ImageIO.read(new ByteArrayInputStream(png.raw.getContentAsByteArray())))));
        assertThat(new QRCodeReader().decode(bitmap).getText()).isEqualTo(made.text("$.data.url"));
        Caller.Reply pdf = boss.get(made.text("$.data.pdfUrl").replace("/api/v1", "")).ok();
        try (var document = Loader.loadPDF(pdf.raw.getContentAsByteArray())) {
            assertThat(new PDFTextStripper().getText(document)).contains("Spice House", "Table T7");
        }
        boss.post("/qr-codes", Map.of("foreground", "#ffe08a")).refused(422, "VALIDATION_FAILED").is("$.fields[0].field", "foreground");
        signedIn(newMember(newRestaurant("Other", "ELITE"), "OWNER")).get(made.text("$.data.pngUrl").replace("/api/v1", "")).refused(404, "NOT_FOUND");
    }

    @Test
    void aNameInAnotherScriptStillPrintsACard() {
        owner.sql("UPDATE tenant SET name = 'मसाला घर' WHERE id = ?").param(tenant).update();
        boss.get("/qr-codes/" + boss.post("/qr-codes", Map.of()).ok().text("$.data.id") + "/image.pdf").ok();
    }

    @Test
    void aPausedBranchOrExpiredPlanTakesNoGuests() {
        String code = qr(Map.of("tableId", table("T1")));
        put(boss, "/branches/" + branch, Map.of("name", "Indiranagar", "address", ADDRESS, "taxRegistrationId", tax, "status", "PAUSED")).ok();
        guest().post("/qr/" + code + "/sessions", null).refused(422, "VALIDATION_FAILED");
        owner.sql("UPDATE subscription SET status = 'EXPIRED' WHERE tenant_id = ?").param(tenant).update();
        assertThat(browser().get("/qr/" + code).refused(409, "CONFLICT").body()).doesNotContain("subscription");
    }
}
