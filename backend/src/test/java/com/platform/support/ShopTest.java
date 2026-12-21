package com.platform.support;

import com.platform.support.Caller.Reply;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** A restaurant that is open for business, set up through the API as an owner would. */
public abstract class ShopTest extends IntegrationTest {
    protected static final Map<String, Object> ADDRESS = Map.of("line1", "12 MG Road", "city", "Bengaluru", "stateCode", "29", "pinCode", "560001");
    protected UUID tenant;
    protected Person ownerPerson;
    protected Caller boss;
    protected String tax;
    protected String branch;

    @BeforeEach
    void openTheShop() {
        tenant = newRestaurant("Spice House", "ELITE");
        ownerPerson = newMember(tenant, "OWNER");
        boss = signedIn(ownerPerson);
        tax = boss.post("/tax-registrations", Map.of("legalName", "Spice House LLP", "gstin", "29ABCDE1234F1Z5", "stateCode", "29", "scheme", "REGULAR")).ok().text("$.data.id");
        branch = newBranch("Indiranagar", "OPEN");
    }

    protected String newBranch(String name, String status) {
        return boss.post("/branches", Map.of("name", name, "address", ADDRESS, "taxRegistrationId", tax, "status", status)).ok().text("$.data.id");
    }

    protected Reply put(Caller c, String path, Object body) {
        return c.send(HttpMethod.PUT, path, body, r -> {});
    }

    protected Reply patch(Caller c, String path, Object body) {
        return c.send(HttpMethod.PATCH, path, body, r -> {});
    }

    protected Reply delete(Caller c, String path) {
        return c.send(HttpMethod.DELETE, path, null, r -> {});
    }

    /** An employee of the given role who works at the given branches. */
    protected Person employee(String role, String... branches) {
        Person p = newMember(tenant, role);
        for (String b : branches) {
            owner.sql("INSERT INTO membership_branch (tenant_id, membership_id, branch_id) SELECT tenant_id, id, ?::uuid FROM membership WHERE tenant_id = ? AND user_id = ?").param(b).param(tenant).param(p.id()).update();
        }
        return p;
    }

    protected String membership(Person p) {
        return owner.sql("SELECT id::text FROM membership WHERE tenant_id = ? AND user_id = ?").param(tenant).param(p.id()).query(String.class).single();
    }

    protected String category(String name) {
        return boss.post("/menu/categories", Map.of("name", name, "position", 1, "visible", true)).ok().text("$.data.id");
    }

    protected Map<String, Object> item(String category, String name, long price) {
        return new HashMap<>(Map.of("categoryId", category, "name", name, "diet", "VEG", "price", price, "taxCode", "RESTAURANT_5"));
    }

    protected String dish(String category, String name, long price) {
        return boss.post("/menu/items", item(category, name, price)).ok().text("$.data.id");
    }

    protected String table(String label) {
        return boss.post("/tables", Map.of("branchId", branch, "label", label, "seats", 4, "active", true)).ok().text("$.data.id");
    }

    /** The public ID at the end of a QR code's address. */
    protected String qr(Map<String, ?> input) {
        String url = boss.post("/qr-codes", input).ok().text("$.data.url");
        return url.substring(url.lastIndexOf('/') + 1);
    }

    protected Caller guest() {
        Caller c = browser();
        String phone = newPhone();
        c.post("/auth/codes", Map.of("phone", phone, "purpose", "SIGN_IN")).ok();
        c.post("/auth/codes/verify", Map.of("phone", phone, "code", sent.code(phone))).ok();
        return c;
    }

    protected Reply order(Caller c, Map<String, ?> input) {
        return order(c, UUID.randomUUID().toString(), input);
    }

    protected Reply order(Caller c, String key, Map<String, ?> input) {
        Consumer<MockHttpServletRequestBuilder> header = r -> r.header("Idempotency-Key", key);
        return c.send(HttpMethod.POST, "/orders", input, header);
    }

    protected Map<String, Object> dineIn(String table, String dish, int quantity) {
        return new HashMap<>(Map.of("branchId", branch, "fulfilment", "DINE_IN", "tableId", table, "lines", List.of(Map.of("menuItemId", dish, "quantity", quantity))));
    }

    protected Reply move(Caller c, String order, String to, String reason, int version) {
        Map<String, Object> body = new HashMap<>(Map.of("to", to, "version", version));
        if (reason != null) {
            body.put("reason", reason);
        }
        return c.post("/orders/" + order + "/transitions", body);
    }
}
