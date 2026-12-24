package com.platform.supplier;

import static org.assertj.core.api.Assertions.assertThat;

import com.platform.support.Caller;
import com.platform.support.ShopTest;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

class PurchasingTest extends ShopTest {
    private String paneer;
    private String eggs;
    private String dairy;

    @BeforeEach
    void suppliers() {
        paneer = boss.post("/ingredients", Map.of("name", "Paneer", "baseUnit", "g")).ok().text("$.data.id");
        eggs = boss.post("/ingredients", Map.of("name", "Eggs", "baseUnit", "pc")).ok().text("$.data.id");
        dairy = boss.post("/suppliers", Map.of("name", "Fresh Dairy", "phone", "+919812345678", "gstin", "29AAACF1234K1Z5")).ok().text("$.data.id");
    }

    private Caller.Reply draft() {
        return boss.post("/purchase-orders", Map.of("branchId", branch, "supplierId", dairy, "expectedOn", LocalDate.now().plusDays(1).toString(),
                "lines", List.of(Map.of("ingredientId", paneer, "quantity", 5, "unit", "kg", "unitCost", 32000), Map.of("ingredientId", eggs, "quantity", 10, "unit", "dozen", "unitCost", 8400))));
    }

    private Caller.Reply receive(Caller c, String po, String key, Map<String, Object> body) {
        return c.send(HttpMethod.POST, "/purchase-orders/" + po + "/receipts", body, r -> r.header("Idempotency-Key", key));
    }

    private String line(Caller.Reply po, String name) {
        return po.text("$.data.lines[?(@.name == '" + name + "')].id").replaceAll("[\\[\\]\"]", "");
    }

    @Test
    void suppliersHaveOneNameEachAndCanBeArchived() {
        boss.post("/suppliers", Map.of("name", "fresh dairy")).refused(422, "VALIDATION_FAILED");
        boss.post("/suppliers", Map.of("name", "Veg Mart", "gstin", "29ABC")).refused(422, "VALIDATION_FAILED");
        put(boss, "/suppliers/" + dairy, Map.of("name", "Fresh Dairy", "archived", true)).ok().is("$.data.archived", true);
        draft().refused(422, "VALIDATION_FAILED").is("$.fields[0].message", "This supplier is archived.");
        boss.get("/suppliers").ok().is("$.data[0].name", "Fresh Dairy");
        signedIn(employee("CHEF", branch)).get("/suppliers").refused(403, "FORBIDDEN");
    }

    @Test
    void anOrderIsWrittenInTheSuppliersUnitsAndFixedOnceSent() {
        Caller.Reply po = draft().ok().is("$.data.status", "DRAFT").is("$.data.total", 160000 + 84000).is("$.data.lines[?(@.name == 'Paneer')].unit", List.of("kg"))
                .is("$.data.lines[?(@.name == 'Paneer')].unitCost", List.of(32000)).is("$.data.supplierName", "Fresh Dairy");
        String id = po.text("$.data.id");
        put(boss, "/purchase-orders/" + id, Map.of("branchId", branch, "supplierId", dairy, "version", 0,
                "lines", List.of(Map.of("ingredientId", paneer, "quantity", 4, "unit", "kg", "unitCost", 32000)))).ok().is("$.data.total", 128000).is("$.data.lines.length()", 1);
        boss.post("/purchase-orders/" + id + "/send", Map.of("version", 0)).refused(409, "CONFLICT");
        boss.post("/purchase-orders/" + id + "/send", Map.of("version", 1)).ok().is("$.data.status", "SENT");
        put(boss, "/purchase-orders/" + id, Map.of("branchId", branch, "supplierId", dairy, "version", 2, "lines", List.of(Map.of("ingredientId", paneer, "quantity", 1, "unit", "kg", "unitCost", 1))))
                .refused(422, "ILLEGAL_TRANSITION");
        boss.post("/purchase-orders", Map.of("branchId", branch, "supplierId", dairy, "lines", List.of(Map.of("ingredientId", eggs, "quantity", 1, "unit", "kg", "unitCost", 100))))
                .refused(422, "VALIDATION_FAILED").is("$.fields[0].message", "Eggs is measured by pieces. Use pieces or dozens.");
        boss.get("/purchase-orders?status=SENT").ok().is("$.data.length()", 1).is("$.data[0].id", id);
    }

    @Test
    void goodsArriveAsBatchesAtTheOrdersPriceAndExtraNeedsApproval() {
        Caller.Reply po = draft().ok();
        String id = po.text("$.data.id");
        receive(boss, id, UUID.randomUUID().toString(), Map.of("lines", List.of(Map.of("purchaseLineId", line(po, "Paneer"), "quantity", 1)))).refused(422, "ILLEGAL_TRANSITION");
        boss.post("/purchase-orders/" + id + "/send", Map.of("version", 0)).ok();
        String key = UUID.randomUUID().toString();
        Map<String, Object> first = Map.of("supplierInvoiceNo", "FD-881", "lines", List.of(Map.of("purchaseLineId", line(po, "Paneer"), "quantity", 3, "expiresOn", LocalDate.now().plusDays(5).toString(), "batchCode", "P-12")));
        String receipt = receive(boss, id, key, first).ok().is("$.data.lines[0].quantity", 3).is("$.data.lines[0].batchCode", "P-12").text("$.data.id");
        receive(boss, id, key, first).ok().is("$.data.id", receipt); // a second tap returns the same receipt
        boss.get("/purchase-orders/" + id).ok().is("$.data.status", "PART_RECEIVED").is("$.data.lines[?(@.name == 'Paneer')].received", List.of(3));
        // 3 kg at ₹320 a kg is 32 paise a gram, ₹960 in all
        boss.get("/branches/" + branch + "/stock").ok().is("$.data[?(@.name == 'Paneer')].quantity", List.of(3000)).is("$.data[?(@.name == 'Paneer')].value", List.of(96000))
                .is("$.data[?(@.name == 'Paneer')].unitCost", List.of(32));
        Map<String, Object> tooMuch = Map.of("lines", List.of(Map.of("purchaseLineId", line(po, "Paneer"), "quantity", 2.5)));
        receive(boss, id, UUID.randomUUID().toString(), tooMuch).refused(422, "VALIDATION_FAILED")
                .is("$.fields[0].message", "Only 2 kg of Paneer is still expected. Tick “Accept more than ordered” to take the extra.");
        Caller buyer = signedIn(employee("MANAGER", branch));
        Person clerk = employee("MANAGER", branch);
        owner.sql("INSERT INTO membership_permission (tenant_id, membership_id, permission_code, granted) VALUES (?, ?::uuid, 'inventory.adjust', false)").param(tenant).param(membership(clerk)).update();
        Map<String, Object> approved = Map.of("approveOverReceipt", true, "lines", List.of(Map.of("purchaseLineId", line(po, "Paneer"), "quantity", 2.5), Map.of("purchaseLineId", line(po, "Eggs"), "quantity", 10)));
        receive(signedIn(clerk), id, UUID.randomUUID().toString(), approved).refused(403, "FORBIDDEN");
        receive(buyer, id, UUID.randomUUID().toString(), approved).ok();
        boss.get("/purchase-orders/" + id).ok().is("$.data.status", "RECEIVED");
        assertThat(owner.sql("SELECT count(*) FROM goods_receipt_line WHERE tenant_id = ? AND over_receipt_approved_by IS NOT NULL").param(tenant).query(Long.class).single()).isEqualTo(1);
        boss.get("/branches/" + branch + "/stock").ok().is("$.data[?(@.name == 'Eggs')].quantity", List.of(120));
        boss.post("/purchase-orders/" + id + "/cancel", Map.of("reason", "Wrong supplier")).refused(422, "ILLEGAL_TRANSITION");
    }

    @Test
    void anOrderIsClosedShortOrCancelledBeforeAnythingArrives() {
        Caller.Reply po = draft().ok();
        String id = po.text("$.data.id");
        boss.post("/purchase-orders/" + id + "/close", Map.of("version", 0)).refused(422, "ILLEGAL_TRANSITION");
        boss.post("/purchase-orders/" + id + "/cancel", Map.of("reason", "x")).refused(422, "VALIDATION_FAILED");
        boss.post("/purchase-orders/" + id + "/cancel", Map.of("reason", "Ordered twice")).ok().is("$.data.status", "CANCELLED").is("$.data.cancelReason", "Ordered twice");
        Caller.Reply second = draft().ok();
        String other = second.text("$.data.id");
        boss.post("/purchase-orders/" + other + "/send", Map.of("version", 0)).ok();
        boss.post("/purchase-orders/" + other + "/close", Map.of("version", 1)).refused(422, "ILLEGAL_TRANSITION");
        receive(boss, other, UUID.randomUUID().toString(), Map.of("lines", List.of(Map.of("purchaseLineId", line(second, "Eggs"), "quantity", 5)))).ok();
        boss.post("/purchase-orders/" + other + "/close", Map.of("version", 2)).ok().is("$.data.status", "RECEIVED");
        String elsewhere = newBranch("Koramangala", "OPEN");
        signedIn(employee("MANAGER", elsewhere)).get("/purchase-orders/" + other).refused(404, "NOT_FOUND");
        signedIn(newMember(newRestaurant("Other", "ELITE"), "OWNER")).get("/purchase-orders/" + other).refused(404, "NOT_FOUND");
    }
}
