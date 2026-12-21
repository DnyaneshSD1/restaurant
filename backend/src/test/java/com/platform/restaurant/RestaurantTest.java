package com.platform.restaurant;

import static org.assertj.core.api.Assertions.assertThat;

import com.platform.support.Caller;
import com.platform.support.MemoryStore;
import com.platform.support.ShopTest;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;

class RestaurantTest extends ShopTest {
    @Autowired MemoryStore store;

    private int billed() {
        return owner.sql("SELECT count(*) FROM subscription_branch WHERE tenant_id = ? AND removed_at IS NULL").param(tenant).query(Integer.class).single();
    }

    private Caller.Reply upload(Caller c, byte[] bytes, String type) {
        return c.send(HttpMethod.POST, "/uploads", null, r -> r.contentType(type).content(bytes));
    }

    private static byte[] picture(int w, int h, String format) throws Exception {
        BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, Color.RED.getRGB());
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, format, out);
        return out.toByteArray();
    }

    @Test
    void openingABranchStartsItsChargeAndClosingEndsIt() {
        assertThat(billed()).isEqualTo(1);
        String second = newBranch("Koramangala", "DRAFT");
        assertThat(billed()).isEqualTo(1);
        Map<String, Object> body = new HashMap<>(Map.of("name", "Koramangala", "address", ADDRESS, "taxRegistrationId", tax, "status", "OPEN", "hours", List.of(Map.of("weekday", 1, "opens", "11:00", "closes", "23:00"))));
        put(boss, "/branches/" + second, body).ok().is("$.data.status", "OPEN").is("$.data.hours[0].opens", "11:00");
        put(boss, "/branches/" + second, body).ok(); // saving again must not charge twice
        assertThat(billed()).isEqualTo(2);
        body.put("status", "PAUSED");
        put(boss, "/branches/" + second, body).ok();
        assertThat(billed()).isEqualTo(2);
        body.put("status", "CLOSED");
        put(boss, "/branches/" + second, body).ok();
        assertThat(billed()).isEqualTo(1);
        body.put("status", "OPEN");
        put(boss, "/branches/" + second, body).refused(422, "ILLEGAL_TRANSITION");
    }

    @Test
    void aBranchOpensOnlyWithARegistrationForItsOwnState() {
        boss.post("/branches", Map.of("name", "A", "address", ADDRESS, "status", "OPEN")).refused(422, "VALIDATION_FAILED").is("$.fields[0].field", "taxRegistrationId");
        Map<String, Object> mumbai = new HashMap<>(ADDRESS);
        mumbai.put("stateCode", "27");
        boss.post("/branches", Map.of("name", "B", "address", mumbai, "taxRegistrationId", tax, "status", "OPEN")).refused(422, "VALIDATION_FAILED");
        boss.post("/tax-registrations", Map.of("legalName", "X", "gstin", "27ABCDE1234F1Z5", "stateCode", "29", "scheme", "REGULAR")).refused(422, "VALIDATION_FAILED").is("$.fields[0].field", "gstin");
        boss.post("/tax-registrations", Map.of("legalName", "X", "stateCode", "29", "scheme", "REGULAR")).refused(422, "VALIDATION_FAILED");
        boss.post("/tax-registrations", Map.of("legalName", "X", "stateCode", "29", "scheme", "UNREGISTERED")).ok();
    }

    @Test
    void employeesSeeOnlyTheirOwnBranchesAndOthersSeeNone() {
        newBranch("Koramangala", "OPEN");
        Caller waiter = signedIn(employee("WAITER", branch));
        waiter.get("/branches").ok().is("$.data.length()", 1).is("$.data[0].id", branch);
        waiter.post("/branches", Map.of("name", "Mine", "address", ADDRESS)).refused(403, "FORBIDDEN");
        waiter.get("/tax-registrations").refused(403, "FORBIDDEN");
        UUID other = newRestaurant("Other", "ELITE");
        Caller stranger = signedIn(newMember(other, "OWNER"));
        stranger.get("/branches").ok().is("$.data.length()", 0);
        put(stranger, "/branches/" + branch, Map.of("name", "Stolen", "address", ADDRESS)).refused(404, "NOT_FOUND");
    }

    @Test
    void aPictureIsRedrawnSmallerAndBecomesTheLogo() throws Exception {
        Caller.Reply saved = upload(boss, picture(3200, 1000, "jpeg"), "image/jpeg").ok();
        String url = saved.text("$.data.url");
        byte[] kept = store.files.get(url.substring(url.indexOf(tenant.toString())));
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(kept));
        assertThat(image.getWidth()).isEqualTo(1600);
        assertThat(image.getHeight()).isEqualTo(500);
        patch(boss, "/restaurant", Map.of("name", "Spice Garden", "logoUploadId", saved.text("$.data.id"))).ok().is("$.data.name", "Spice Garden").is("$.data.logoUrl", url);
        boss.get("/restaurant").ok().is("$.data.logoUrl", url);

        Caller stranger = signedIn(newMember(newRestaurant("Other", "ELITE"), "OWNER"));
        patch(stranger, "/restaurant", Map.of("logoUploadId", saved.text("$.data.id"))).refused(422, "VALIDATION_FAILED");
    }

    @Test
    void whatIsNotAPictureIsRefused() throws Exception {
        upload(boss, "<script>alert(1)</script>".getBytes(), "image/png").refused(422, "VALIDATION_FAILED");
        upload(boss, picture(10, 10, "gif"), "image/png").refused(422, "VALIDATION_FAILED");
        upload(boss, new byte[5 * 1024 * 1024 + 1], "image/jpeg").refused(422, "VALIDATION_FAILED");
        upload(signedIn(employee("WAITER", branch)), picture(10, 10, "png"), "image/png").refused(403, "FORBIDDEN");
    }

    @Test
    void supportTicketsReachTheSuperAdminAndBack() {
        String id = boss.post("/support-tickets", Map.of("subject", "Printer", "body", "It prints twice")).ok().is("$.data.status", "OPEN").text("$.data.id");
        signedIn(newMember(newRestaurant("Other", "PRO"), "OWNER")).get("/support-tickets").ok().is("$.data.length()", 0);
        Caller admin = superAdmin();
        admin.get("/admin/support-tickets").ok().is("$.data[0].id", id).is("$.data[0].restaurantName", "Spice House");
        admin.post("/admin/support-tickets/" + id + "/status", Map.of("status", "RESOLVED")).ok();
        boss.get("/support-tickets").ok().is("$.data[0].status", "RESOLVED");
        boss.post("/admin/support-tickets/" + id + "/status", Map.of("status", "OPEN")).refused(403, "FORBIDDEN");
        admin.get("/admin/restaurants/" + tenant + "/entitlements").ok().is("$.data.plan", "ELITE");
    }
}
