package com.platform.superadmin;

import com.platform.support.Caller;
import com.platform.support.IntegrationTest;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TemplateTest extends IntegrationTest {
    @Test
    void wordingChangesButTheValuesInBracesStay() {
        Caller admin = superAdmin();
        admin.get("/admin/templates").ok().is("$.data[?(@.code == 'order.ready' && @.channel == 'IN_APP')].body", java.util.List.of("{place}: order {number} is ready to serve"));
        put(admin, Map.of("channel", "IN_APP", "body", "Ready: {number}")).refused(422, "VALIDATION_FAILED");
        put(admin, Map.of("channel", "IN_APP", "body", "{place}: food for order {number} is ready")).ok().is("$.data.body", "{place}: food for order {number} is ready");
        put(admin, Map.of("channel", "IN_APP", "body", "{place}: order {number} is ready to serve")).ok();
        admin.send(org.springframework.http.HttpMethod.PUT, "/admin/templates/nothing", Map.of("channel", "IN_APP", "body", "x"), r -> {}).refused(404, "NOT_FOUND");
        signedIn(newMember(newRestaurant("Spice", "ELITE"), "OWNER")).send(org.springframework.http.HttpMethod.PUT, "/admin/templates/order.ready", Map.of("channel", "IN_APP", "body", "x"), r -> {}).refused(403, "FORBIDDEN");
    }

    private Caller.Reply put(Caller admin, Map<String, String> body) {
        return admin.send(org.springframework.http.HttpMethod.PUT, "/admin/templates/order.ready", body, r -> {});
    }
}
