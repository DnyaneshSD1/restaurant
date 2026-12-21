package com.platform.menu;

import static org.assertj.core.api.Assertions.assertThat;

import com.platform.support.Caller;
import com.platform.support.ShopTest;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

class MenuTest extends ShopTest {
    private static final List<Integer> EVERY_DAY = List.of(1, 2, 3, 4, 5, 6, 7);

    private Caller.Reply load(Caller c, String csv) {
        return c.send(HttpMethod.POST, "/menu/import", null, r -> r.contentType("text/csv").content(csv.getBytes(StandardCharsets.UTF_8)));
    }

    private Caller.Reply branchMenu() {
        return boss.get("/branches/" + branch + "/menu").ok();
    }

    @Test
    void anItemKeepsItsSizesAddOnsAndVersion() {
        String starters = category("Starters");
        Map<String, Object> cheese = new HashMap<>(Map.of("name", "Cheese", "price", 3000, "available", true));
        Caller.Reply group = boss.post("/menu/addon-groups", Map.of("name", "Extras", "minChoices", 0, "maxChoices", 2, "addons", List.of(cheese, Map.of("name", "Butter", "price", 1000, "available", true)))).ok();
        Map<String, Object> tikka = item(starters, "Paneer Tikka", 24000);
        tikka.put("variants", List.of(Map.of("name", "Half", "price", 14000), Map.of("name", "Full", "price", 24000)));
        tikka.put("addonGroupIds", List.of(group.text("$.data.id")));
        Caller.Reply saved = boss.post("/menu/items", tikka).ok().is("$.data.variants[0].name", "Half").is("$.data.addonGroups[0].addons[1].name", "Butter");
        String id = saved.text("$.data.id");
        int version = saved.read("$.data.version");

        tikka.put("variants", List.of(Map.of("id", saved.text("$.data.variants[1].id"), "name", "Full", "price", 26000), Map.of("name", "Half", "price", 15000)));
        tikka.put("version", version);
        Caller.Reply edited = put(boss, "/menu/items/" + id, tikka).ok().is("$.data.variants[0].price", 26000).is("$.data.variants.length()", 2);
        assertThat(edited.text("$.data.variants[1].id")).isNotEqualTo(saved.text("$.data.variants[0].id"));
        put(boss, "/menu/items/" + id, tikka).refused(409, "CONFLICT");
        tikka.put("version", edited.read("$.data.version"));
        put(boss, "/menu/items/" + id, tikka).ok();

        cheese.put("id", group.text("$.data.addons[0].id"));
        put(boss, "/menu/addon-groups/" + group.text("$.data.id"), Map.of("name", "Extras", "minChoices", 1, "maxChoices", 1, "addons", List.of(cheese))).ok().is("$.data.addons.length()", 1);
        boss.get("/menu/items").ok().is("$.data[0].addonGroups[0].minChoices", 1);
        boss.post("/menu/items", item(starters, "paneer tikka", 100)).refused(409, "CONFLICT");
    }

    @Test
    void onlyThoseWithThePermissionEditAndOthersSeeNothing() {
        String starters = category("Starters");
        String id = dish(starters, "Samosa", 4000);
        Caller waiter = signedIn(employee("WAITER", branch));
        waiter.get("/menu/items").ok().is("$.data.length()", 1);
        waiter.post("/menu/items", item(starters, "X", 1)).refused(403, "FORBIDDEN");
        Caller stranger = signedIn(newMember(newRestaurant("Other", "ELITE"), "OWNER"));
        stranger.get("/menu/items").ok().is("$.data.length()", 0);
        delete(stranger, "/menu/items/" + id).refused(404, "NOT_FOUND");
        stranger.post("/menu/items", item(starters, "X", 1)).refused(422, "VALIDATION_FAILED").is("$.fields[0].field", "categoryId");
        stranger.get("/branches/" + branch + "/menu").refused(404, "NOT_FOUND");
        Map<String, Object> bad = item(starters, "", -5);
        boss.post("/menu/items", bad).refused(422, "VALIDATION_FAILED").is("$.fields.length()", 2);
    }

    @Test
    void aBranchHasItsOwnPriceAndStock() {
        String id = dish(category("Mains"), "Dal", 18000);
        branchMenu().is("$.data.categories[0].items[0].price", 18000).is("$.data.categories[0].items[0].available", true);
        put(boss, "/branches/" + branch + "/menu-items/" + id, Map.of("menuItemId", id, "price", 20000, "available", true, "soldOutUntil", "2099-01-01T00:00:00Z")).ok();
        branchMenu().is("$.data.categories[0].items[0].price", 20000).is("$.data.categories[0].items[0].available", false);
        boss.get("/branches/" + branch + "/menu-items").ok().is("$.data[0].menuItemId", id);
        put(boss, "/branches/" + branch + "/menu-items/" + id, Map.of("menuItemId", id, "available", true, "soldOutUntil", "2020-01-01T00:00:00Z")).ok();
        branchMenu().is("$.data.categories[0].items[0].available", true).is("$.data.categories[0].items[0].price", 18000);
    }

    @Test
    void happyHourPricesAndServingTimesApply() {
        String drinks = category("Drinks");
        Map<String, Object> lassi = item(drinks, "Lassi", 9000);
        lassi.put("schedules", List.of(Map.of("kind", "PRICE", "weekdays", EVERY_DAY, "starts", "00:00", "ends", "23:59", "price", 6000)));
        boss.post("/menu/items", lassi).ok().is("$.data.schedules[0].price", 6000);
        Map<String, Object> never = item(drinks, "Tea", 2000);
        int today = ZonedDateTime.now(ZoneId.of("Asia/Kolkata")).getDayOfWeek().getValue();
        int far = (today + 2) % 7 + 1;
        never.put("schedules", List.of(Map.of("kind", "AVAILABILITY", "weekdays", List.of(far), "starts", "08:00", "ends", "11:00")));
        boss.post("/menu/items", never).ok();
        branchMenu().is("$.data.categories[0].items[0].price", 6000).is("$.data.categories[0].items[1].available", false);
        lassi.put("name", "Other");
        lassi.put("schedules", List.of(Map.of("kind", "PRICE", "weekdays", EVERY_DAY, "starts", "00:00", "ends", "23:59")));
        boss.post("/menu/items", lassi).refused(422, "VALIDATION_FAILED").is("$.fields[0].field", "schedules");
    }

    @Test
    void aComboSellsOutWithItsPartsAndProtectsThem() {
        String mains = category("Mains");
        String naan = dish(mains, "Naan", 4000);
        Map<String, Object> meal = item(mains, "Meal", 20000);
        meal.put("combo", List.of(Map.of("menuItemId", naan, "quantity", 2)));
        boss.post("/menu/items", meal).ok().is("$.data.combo[0].quantity", 2);
        delete(boss, "/menu/items/" + naan).refused(409, "CONFLICT");
        put(boss, "/branches/" + branch + "/menu-items/" + naan, Map.of("menuItemId", naan, "available", false)).ok();
        branchMenu().is("$.data.categories[0].items[0].name", "Meal").is("$.data.categories[0].items[0].available", false);
    }

    @Test
    void anImportSavesAllRowsOrNone() {
        load(boss, "category,name,description,diet,price,gst,visible\nMains,Dal,Yellow lentils,veg,180,,yes\nMains,Fish,,non-veg,\"320.50\",RESTAURANT_5,no\n").ok().is("$.data.created", 2);
        boss.get("/menu/items").ok().is("$.data[0].price", 18000).is("$.data[1].price", 32050).is("$.data[1].visible", false);
        load(boss, "\uFEFFcategory,name,diet,price\nmains,DAL,VEG,200\nMains,Roti,VEG,free\n").ok().is("$.data.created", 0).is("$.data.problems[0].row", 3);
        load(boss, "category,name,diet,price,gst\nMains,Roti,VEG,10,NOPE\n").ok().is("$.data.created", 0).is("$.data.problems[0].row", 2);
        boss.get("/menu/items").ok().is("$.data.length()", 2).is("$.data[0].price", 18000);
        load(boss, "category,name,diet,price\nmains,DAL,VEG,200\n").ok().is("$.data.updated", 1);
        load(boss, "nonsense").refused(422, "VALIDATION_FAILED");
        load(signedIn(employee("WAITER", branch)), "x").refused(403, "FORBIDDEN");
    }

    @Test
    void theExportCanBeImportedAgainAndHoldsNoFormulas() {
        String mains = category("Mains");
        dish(mains, "=HYPERLINK(1)", 100);
        dish(mains, "दाल", 12345);
        String csv = boss.get("/menu/export").ok().body();
        assertThat(csv).contains("'=HYPERLINK(1)").contains("दाल").contains("123.45");
        load(boss, csv).ok().is("$.data.updated", 2).is("$.data.created", 0);
    }

    @Test
    void anEveningThatRunsPastMidnightBelongsToTheDayItBegan() {
        MenuData.Schedule late = new MenuData.Schedule("PRICE", null, List.of(5), "22:00", "02:00", 1L);
        assertThat(MenuReader.covers(late, ZonedDateTime.parse("2026-12-18T23:00:00+05:30"))).isTrue(); // Friday
        assertThat(MenuReader.covers(late, ZonedDateTime.parse("2026-12-19T01:59:00+05:30"))).isTrue();
        assertThat(MenuReader.covers(late, ZonedDateTime.parse("2026-12-19T02:00:00+05:30"))).isFalse();
        assertThat(MenuReader.covers(late, ZonedDateTime.parse("2026-12-18T01:00:00+05:30"))).isFalse();
    }
}
