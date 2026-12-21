package com.platform.employee;

import static org.assertj.core.api.Assertions.assertThat;

import com.platform.support.Caller;
import com.platform.support.ShopTest;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TeamTest extends ShopTest {
    private String role(String code) {
        return owner.sql("SELECT id::text FROM role WHERE tenant_id IS NULL AND code = ?").param(code).query(String.class).single();
    }

    @Test
    void anInvitedWaiterJoinsAtTheChosenBranch() {
        newBranch("Koramangala", "OPEN");
        String email = newEmail();
        boss.post("/invitations", Map.of("email", email, "roleId", role("WAITER"), "branchIds", List.of())).refused(422, "VALIDATION_FAILED").is("$.fields[0].field", "branchIds");
        boss.post("/invitations", Map.of("email", email, "roleId", role("WAITER"), "branchIds", List.of(branch))).ok();
        String first = sent.linkToken(email);
        sent.clear();
        boss.post("/invitations", Map.of("email", email, "roleId", role("WAITER"), "branchIds", List.of(branch))).ok();
        boss.get("/invitations").ok().is("$.data.length()", 1).is("$.data[0].email", email);
        browser().post("/invitations/accept", Map.of("token", first, "fullName", "Ravi", "password", PASSWORD)).refused(409, "CONFLICT");
        browser().post("/invitations/accept", Map.of("token", sent.linkToken(email), "fullName", "Ravi", "password", PASSWORD)).ok();
        Caller waiter = signedIn(new Person(null, null, email));
        waiter.get("/branches").ok().is("$.data.length()", 1).is("$.data[0].id", branch);
        boss.get("/invitations").ok().is("$.data.length()", 0);
    }

    @Test
    void aPhoneInvitationGoesBySmsAndCanBeCancelled() {
        String phone = newPhone();
        String id = boss.post("/invitations", Map.of("phone", phone, "roleId", role("CHEF"), "branchIds", List.of(branch))).ok().text("$.data.id");
        String token = sent.linkToken(phone);
        delete(boss, "/invitations/" + id).ok();
        browser().post("/invitations/accept", Map.of("token", token, "fullName", "Ravi", "password", PASSWORD)).refused(409, "CONFLICT");
        boss.post("/invitations", Map.of("phone", ownerPerson.phone(), "roleId", role("CHEF"), "branchIds", List.of(branch))).refused(422, "VALIDATION_FAILED").is("$.fields[0].field", "phone");
    }

    @Test
    void nobodyHandsOutMoreThanTheyHold() {
        Caller admin = signedIn(employee("ADMIN"));
        admin.post("/invitations", Map.of("email", newEmail(), "roleId", role("OWNER"), "branchIds", List.of())).refused(403, "FORBIDDEN");
        Person cashier = employee("CASHIER", branch);
        patch(admin, "/members/" + membership(cashier), Map.of("roleId", role("OWNER"), "version", 0)).refused(403, "FORBIDDEN");
        patch(admin, "/members/" + membership(cashier), Map.of("grants", List.of("subscription.manage"), "version", 0)).refused(403, "FORBIDDEN");
        patch(admin, "/members/" + membership(ownerPerson), Map.of("status", "DEACTIVATED", "version", 0)).refused(403, "FORBIDDEN");
        admin.post("/roles", Map.of("name", "Boss", "homeScreen", "PORTAL", "allBranches", true, "permissions", List.of("subscription.manage"))).refused(403, "FORBIDDEN");
        Caller manager = signedIn(employee("MANAGER", branch));
        patch(manager, "/members/" + membership(cashier), Map.of("status", "DEACTIVATED", "version", 0)).refused(403, "FORBIDDEN");
    }

    @Test
    void changingAnEmployeeNeedsTheLatestVersionAndWorksAtOnce() {
        Person p = employee("WAITER", branch);
        String id = membership(p);
        patch(boss, "/members/" + id, Map.of("grants", List.of("menu.manage"), "denials", List.of("order.create"), "version", 0)).ok().is("$.data.version", 1).is("$.data.grants[0]", "menu.manage");
        patch(boss, "/members/" + id, Map.of("status", "ACTIVE", "version", 0)).refused(409, "CONFLICT");
        Caller waiter = signedIn(p);
        waiter.post("/menu/categories", Map.of("name", "Specials", "position", 1, "visible", true)).ok();
        order(waiter, Map.of("branchId", branch, "fulfilment", "TAKEAWAY", "lines", List.of(Map.of("menuItemId", branch, "quantity", 1)))).refused(403, "FORBIDDEN");

        patch(boss, "/members/" + id, Map.of("status", "DEACTIVATED", "version", 1)).ok();
        waiter.get("/tables").refused(401, "UNAUTHENTICATED");
        boss.get("/members").ok().is("$.data.length()", 2);
    }

    @Test
    void theLastOwnerStaysAndNobodyEditsThemselves() {
        patch(boss, "/members/" + membership(ownerPerson), Map.of("status", "DEACTIVATED", "version", 0)).refused(403, "FORBIDDEN");
        Person second = employee("OWNER");
        Caller other = signedIn(second);
        patch(other, "/members/" + membership(ownerPerson), Map.of("status", "DEACTIVATED", "version", 0)).ok();
        owner.sql("UPDATE membership SET status = 'ACTIVE' WHERE user_id = ?").param(ownerPerson.id()).update();
        owner.sql("UPDATE membership SET status = 'DEACTIVATED' WHERE user_id = ?").param(ownerPerson.id()).update();
        // An admin with every permission is still stopped by the last-owner rule.
        Person strong = employee("ADMIN");
        owner.sql("INSERT INTO membership_permission (tenant_id, membership_id, permission_code, granted) VALUES (?, ?::uuid, 'subscription.manage', true)").param(tenant).param(membership(strong)).update();
        patch(signedIn(strong), "/members/" + membership(second), Map.of("status", "DEACTIVATED", "version", 0)).refused(409, "CONFLICT");
    }

    @Test
    void aRestaurantMakesItsOwnRoles() {
        Map<String, Object> host = Map.of("name", "Host", "homeScreen", "WAITER", "allBranches", false, "permissions", List.of("table.view", "order.view"));
        String id = boss.post("/roles", host).ok().is("$.data.standard", false).text("$.data.id");
        boss.post("/roles", host).refused(409, "CONFLICT");
        put(boss, "/roles/" + id, Map.of("name", "Host", "homeScreen", "WAITER", "allBranches", false, "permissions", List.of("table.view"))).ok().is("$.data.permissions.length()", 1);
        put(boss, "/roles/" + role("WAITER"), host).refused(403, "FORBIDDEN");
        Caller stranger = signedIn(newMember(newRestaurant("Other", "ELITE"), "OWNER"));
        put(stranger, "/roles/" + id, host).refused(422, "VALIDATION_FAILED");
        assertThat(stranger.get("/roles").ok().body()).doesNotContain("\"Host\"");
        boss.get("/permissions").ok().is("$.data.length()", 37);
        boss.get("/members").ok().is("$.data[0].isMe", true);
    }

    @Test
    void aPasswordLinkGoesToTheEmployee() {
        Person p = employee("WAITER", branch);
        boss.post("/members/" + membership(p) + "/password-reset", null).ok();
        assertThat(sent.last(p.email())).contains("/reset-password#");
        signedIn(employee("MANAGER", branch)).post("/members/" + membership(p) + "/password-reset", null).refused(403, "FORBIDDEN");
    }
}
