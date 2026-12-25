package com.platform.superadmin;

import static org.assertj.core.api.Assertions.assertThat;

import com.platform.support.Caller;
import com.platform.support.IntegrationTest;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

class SuperAdminTest extends IntegrationTest {

    @Test
    void nobodyElseReachesTheAdminApi() {
        Caller restaurantOwner = signedIn(newMember(newRestaurant("Spice House", "ELITE_PLUS"), "OWNER"));
        for (String path : List.of("/admin/overview", "/admin/restaurants", "/admin/registrations", "/admin/audit-log", "/admin/settings", "/admin/feature-flags", "/admin/analytics")) {
            restaurantOwner.get(path).refused(403, "FORBIDDEN");
            browser().get(path).refused(401, "UNAUTHENTICATED");
        }
    }

    @Test
    void platformAnalyticsShowTotalsAcrossRestaurantsOnly() {
        UUID tenant = newRestaurant("Spice House", "ELITE_PLUS");
        UUID branch = UUID.randomUUID();
        owner.sql("INSERT INTO branch (id, tenant_id, name, line1, city, state_code, pin_code) VALUES (?, ?, 'Main', '1 MG Road', 'Bengaluru', '29', '560001')").param(branch).param(tenant).update();
        owner.sql("INSERT INTO sales_hourly (tenant_id, branch_id, hour, orders, cancelled, gross_paise, discount_paise, tax_paise) VALUES (?, ?, date_trunc('hour', now()) - interval '1 day', 7, 1, 70000, 0, 3500)")
                .param(tenant).param(branch).update();
        Caller admin = superAdmin();
        java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"));
        Caller.Reply r = admin.get("/admin/analytics").ok().is("$.data.to", today.toString()).is("$.data.from", today.minusDays(29).toString()).is("$.data.days.length()", 30);
        assertThat((Integer) r.read("$.data.orders")).isGreaterThanOrEqualTo(7);
        assertThat((Integer) r.read("$.data.orderingRestaurants")).isGreaterThanOrEqualTo(1);
        assertThat(r.body()).doesNotContain("Spice House").doesNotContain(tenant.toString());
        admin.get("/admin/analytics?from=" + today.minusDays(400) + "&to=" + today).refused(422, "VALIDATION_FAILED");
        admin.get("/admin/analytics?to=" + today.plusDays(1)).refused(422, "VALIDATION_FAILED");
    }

    @Test
    void aSuperAdminGetsNowhereBeforeSettingUpTwoStepSignIn() {
        Person p = newPerson();
        owner.sql("UPDATE user_account SET is_platform_admin = true WHERE id = ?").param(p.id()).update();
        Caller c = browser();
        c.post("/auth/email", Map.of("email", p.email(), "password", PASSWORD)).ok().is("$.data.next", "MFA_SETUP");
        c.get("/admin/overview").refused(403, "FORBIDDEN");
        c.post("/auth/experience", Map.of("kind", "PLATFORM")).refused(403, "FORBIDDEN");
        // Nor does a text message lead there.
        Caller sms = browser();
        sms.post("/auth/codes", Map.of("phone", p.phone(), "purpose", "SIGN_IN")).ok();
        sms.post("/auth/codes/verify", Map.of("phone", p.phone(), "code", sent.code(p.phone()))).ok().is("$.data.experience.kind", "CUSTOMER");
        sms.get("/admin/overview").refused(403, "FORBIDDEN");
    }

    @Test
    void suspendingSignsEveryoneOutAtOnceAndReactivatingLetsThemBack() {
        UUID tenant = newRestaurant("Spice House", "BASIC");
        Person waiter = newMember(tenant, "WAITER");
        Person boss = newMember(tenant, "OWNER");
        Caller working = signedIn(waiter);
        Caller admin = superAdmin();
        admin.post("/admin/restaurants/" + tenant + "/status", Map.of("status", "SUSPENDED", "reason", "")).refused(422, "VALIDATION_FAILED");
        admin.post("/admin/restaurants/" + tenant + "/status", Map.of("status", "SUSPENDED", "reason", "Licence expired")).ok().is("$.data.status", "SUSPENDED");
        working.get("/me").refused(401, "UNAUTHENTICATED");
        browser().post("/auth/staff", Map.of("phone", waiter.phone(), "password", PASSWORD)).refused(401, "UNAUTHENTICATED");
        signedIn(boss).get("/me").ok().is("$.data.permissions", List.of("subscription.manage"));
        admin.post("/admin/restaurants/" + tenant + "/status", Map.of("status", "ACTIVE", "reason", "Licence renewed")).ok();
        signedIn(waiter);
    }

    @Test
    void aClosedRestaurantStaysClosed() {
        UUID tenant = newRestaurant("Spice House", "BASIC");
        Caller admin = superAdmin();
        admin.post("/admin/restaurants/" + tenant + "/status", Map.of("status", "CLOSED", "reason", "Owner asked")).ok();
        admin.post("/admin/restaurants/" + tenant + "/status", Map.of("status", "ACTIVE", "reason", "Mistake")).refused(422, "ILLEGAL_TRANSITION");
        admin.post("/admin/restaurants/" + UUID.randomUUID() + "/status", Map.of("status", "ACTIVE", "reason", "Mistake")).refused(404, "NOT_FOUND");
    }

    @Test
    void theRestaurantSeesWhoOpenedItsDataAndOtherRestaurantsDoNot() {
        UUID tenant = newRestaurant("Spice House", "BASIC");
        UUID neighbour = newRestaurant("Dosa Corner", "BASIC");
        Caller admin = superAdmin();
        admin.post("/admin/access-grants", Map.of("tenantId", tenant, "reason", "look")).refused(422, "VALIDATION_FAILED");
        admin.post("/admin/access-grants", Map.of("tenantId", tenant, "reason", "Ticket 41: totals look wrong")).ok();
        signedIn(newMember(tenant, "OWNER")).get("/audit-log").ok().is("$.data[0].action", "Opened restaurant data").is("$.data[0].reason", "Ticket 41: totals look wrong").is("$.data[0].actorKind", "PLATFORM_ADMIN");
        signedIn(newMember(neighbour, "OWNER")).get("/audit-log").ok().is("$.data.length()", 0);
    }

    @Test
    void anOverrideOpensAFeatureForOneRestaurant() {
        UUID tenant = newRestaurant("Spice House", "BASIC");
        Caller admin = superAdmin();
        var put = admin.send(HttpMethod.PUT, "/admin/restaurants/" + tenant + "/entitlements", Map.of("feature", "ai.assistant", "granted", true, "monthlyLimit", 50, "reason", "Pilot"), r -> {}).ok();
        assertThat(put.<List<Integer>>read("$.data.features[?(@.feature == 'ai.assistant' && @.included == true)].monthlyLimit")).containsExactly(50);
        admin.send(HttpMethod.PUT, "/admin/restaurants/" + tenant + "/entitlements", Map.of("feature", "made.up", "granted", true, "reason", "Pilot"), r -> {}).refused(422, "VALIDATION_FAILED");
    }

    @Test
    void settingsKeepTheirType() {
        Caller admin = superAdmin();
        admin.send(HttpMethod.PUT, "/admin/settings/subscription.grace_days", Map.of("value", "many"), r -> {}).refused(422, "VALIDATION_FAILED");
        admin.send(HttpMethod.PUT, "/admin/settings/onboarding.needs_approval", Map.of("value", 3), r -> {}).refused(422, "VALIDATION_FAILED");
        admin.send(HttpMethod.PUT, "/admin/settings/no.such", Map.of("value", 3), r -> {}).refused(404, "NOT_FOUND");
        admin.send(HttpMethod.PUT, "/admin/settings/subscription.grace_days", Map.of("value", 7), r -> {}).ok().is("$.data.value", 7);
        admin.get("/admin/audit-log?limit=1").ok().is("$.data[0].action", "Changed a setting");
    }

    @Test
    void longListsComeInPagesWithoutGapsOrRepeats() {
        for (int i = 0; i < 5; i++) {
            newRestaurant("Paged " + i, "BASIC");
        }
        Caller admin = superAdmin();
        List<String> seen = new java.util.ArrayList<>();
        String next = "";
        for (int page = 0; page < 3; page++) {
            var reply = admin.get("/admin/restaurants?limit=2" + (next.isEmpty() ? "" : "&cursor=" + next)).ok();
            seen.addAll(reply.<List<String>>read("$.data[*].name"));
            next = page < 2 ? reply.text("$.nextCursor") : "";
        }
        assertThat(seen.subList(0, 5)).containsExactly("Paged 4", "Paged 3", "Paged 2", "Paged 1", "Paged 0");
        admin.get("/admin/restaurants?cursor=nonsense").refused(400, "BAD_REQUEST");
    }

    @Test
    void revenueCountsPayingBranchesOnly() {
        Caller admin = superAdmin();
        int before = admin.get("/admin/overview").ok().read("$.data.monthlyRecurring");
        UUID tenant = newRestaurant("Spice House", "PRO");
        for (String name : List.of("One", "Two")) {
            UUID branch = UUID.randomUUID();
            owner.sql("INSERT INTO branch (id, tenant_id, name, line1, city, state_code, pin_code) VALUES (?, ?, ?, 'x', 'Pune', '27', '411001')").param(branch).param(tenant).param(name).update();
            owner.sql("INSERT INTO subscription_branch (tenant_id, subscription_id, branch_id) SELECT ?, id, ? FROM subscription WHERE tenant_id = ?").param(tenant).param(branch).param(tenant).update();
        }
        admin.get("/admin/overview").ok().is("$.data.monthlyRecurring", before + 2 * 39900);
    }
}
