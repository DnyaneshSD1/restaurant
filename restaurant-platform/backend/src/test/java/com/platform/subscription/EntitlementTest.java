package com.platform.subscription;

import static org.assertj.core.api.Assertions.assertThat;

import com.platform.support.Caller;
import com.platform.support.IntegrationTest;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@Import(EntitlementTest.ProbeController.class)
class EntitlementTest extends IntegrationTest {
    @Autowired Subscriptions subscriptions;

    /** Stands in for the inventory and billing endpoints of later phases. */
    @RestController
    @RequiresFeature("inventory.stock")
    static class ProbeController {
        @GetMapping("/api/v1/probe")
        @PreAuthorize("hasAuthority('inventory.view')")
        String read() {
            return "{}";
        }

        @PostMapping("/api/v1/probe")
        @PreAuthorize("hasAuthority('inventory.adjust')")
        String change() {
            return "{}";
        }

        @PostMapping("/api/v1/probe/finish")
        @RequiresFeature(value = "orders.core", finishesOpenWork = true)
        String finish() {
            return "{}";
        }
    }

    private Caller ownerOf(String plan, String status) {
        UUID tenant = newRestaurant("Spice House", plan);
        owner.sql("UPDATE subscription SET status = ?, grace_until = now() + interval '1 day' WHERE tenant_id = ?").param(status).param(tenant).update();
        return signedIn(newMember(tenant, "OWNER"));
    }

    @Test
    void basicCannotUseAProFeatureThroughTheApi() {
        ownerOf("BASIC", "ACTIVE").get("/probe").refused(402, "FEATURE_NOT_IN_PLAN").is("$.requiredPlan", "PRO");
        ownerOf("PRO", "ACTIVE").get("/probe").ok();
        ownerOf("ELITE_PLUS", "ACTIVE").get("/probe").ok();
    }

    @Test
    void permissionIsCheckedBeforeThePlan() {
        signedIn(newMember(newRestaurant("Spice House", "BASIC"), "WAITER")).get("/probe").refused(403, "FORBIDDEN");
    }

    @Test
    void customersHaveNoRestaurantToActFor() {
        signedIn(newPerson()).post("/probe/finish", null).refused(403, "FORBIDDEN");
    }

    @Test
    void afterExpiryPeopleCanReadAndFinishButNotStart() {
        Caller c = ownerOf("PRO", "EXPIRED");
        c.get("/probe").ok();
        c.post("/probe/finish", null).ok();
        c.post("/probe", null).refused(402, "SUBSCRIPTION_EXPIRED");
        ownerOf("PRO", "GRACE").post("/probe", null).ok();
    }

    @Test
    void timeMovesATrialToGraceAndThenToExpired() {
        UUID tenant = newRestaurant("Spice House", "PRO");
        owner.sql("UPDATE subscription SET status = 'TRIAL', period_start = now() - interval '14 days', period_end = now() - interval '1 minute' WHERE tenant_id = ?").param(tenant).update();
        subscriptions.applyTime();
        assertThat(status(tenant)).isEqualTo("GRACE");
        subscriptions.applyTime();
        assertThat(status(tenant)).as("grace lasts seven days").isEqualTo("GRACE");
        owner.sql("UPDATE subscription SET grace_until = now() WHERE tenant_id = ?").param(tenant).update();
        subscriptions.applyTime();
        assertThat(status(tenant)).isEqualTo("EXPIRED");
        assertThat(owner.sql("SELECT count(*) FROM outbox_event WHERE tenant_id = ? AND type = 'EntitlementsChanged'").param(tenant).query(Long.class).single()).isEqualTo(2);
    }

    @Test
    void theListNamesThePlanThatOpensEachLockedFeature() {
        Caller c = ownerOf("BASIC", "ACTIVE");
        c.get("/me/entitlements").ok().is("$.data.plan", "BASIC").is("$.data.features.length()", 28)
                .is("$.data.features[?(@.feature == 'payments.online')].lowestPlan", java.util.List.of("ELITE"));
    }

    private String status(UUID tenant) {
        return owner.sql("SELECT status FROM subscription WHERE tenant_id = ?").param(tenant).query(String.class).single();
    }
}
