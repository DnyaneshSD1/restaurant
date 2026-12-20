package com.platform.onboarding;

import static org.assertj.core.api.Assertions.assertThat;

import com.platform.support.Caller;
import com.platform.support.IntegrationTest;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class OnboardingTest extends IntegrationTest {

    private static Map<String, Object> form(String name, String phone, String email) {
        return new HashMap<>(Map.of("restaurantName", name, "ownerName", "Asha Rao", "ownerEmail", email, "ownerPhone", phone,
                "address", Map.of("line1", "1 MG Road", "city", "Pune", "stateCode", "27", "pinCode", "411001"),
                "cuisines", List.of("Tandoor"), "plan", "PRO", "cycle", "MONTHLY"));
    }

    private Caller verified(String phone) {
        Caller c = browser();
        c.post("/auth/codes", Map.of("phone", phone, "purpose", "SIGN_IN")).ok();
        c.post("/auth/codes/verify", Map.of("phone", phone, "code", sent.code(phone))).ok();
        return c;
    }

    private static String unique(String name) {
        return name + " " + UUID.randomUUID().toString().substring(0, 8);
    }

    @Test
    void anOwnerRegistersIsApprovedAndStartsATrial() {
        String phone = newPhone();
        String email = newEmail();
        String name = unique("Spice House");
        Caller applicant = verified(phone);
        var made = applicant.post("/registrations", form(name, phone, email)).ok().is("$.data.status", "SUBMITTED").is("$.data.restaurantName", name);
        String id = made.text("$.data.id");
        String tenant = made.text("$.data.tenantId");

        // Until then the owner can look in, but do nothing.
        applicant.post("/auth/experience", Map.of("kind", "STAFF", "tenantId", tenant)).ok();
        applicant.get("/me").ok().is("$.data.permissions", List.of("subscription.manage"));
        applicant.get("/me/entitlements").refused(404, "NOT_FOUND");

        Caller admin = superAdmin();
        admin.post("/admin/registrations/" + id + "/decision", Map.of("approve", true)).ok().is("$.data.status", "APPROVED");
        admin.post("/admin/registrations/" + id + "/decision", Map.of("approve", true)).refused(409, "CONFLICT");

        applicant.post("/auth/refresh", Map.of()).ok();
        applicant.get("/me/entitlements").ok().is("$.data.plan", "PRO").is("$.data.subscriptionStatus", "TRIAL");
        assertThat(owner.sql("SELECT type FROM outbox_event WHERE aggregate_id = ?::uuid").param(tenant).query(String.class).list()).containsExactly("TenantActivated");

        // The emailed link proves the address and gives the owner a password for it.
        browser().post("/auth/password-reset/confirm", Map.of("token", sent.linkToken(email), "newPassword", "spices from the coast")).ok();
        browser().post("/auth/email", Map.of("email", email, "password", "spices from the coast")).ok().is("$.data.experience.restaurantName", name);
    }

    @Test
    void aRejectedOwnerIsToldWhy() {
        String phone = newPhone();
        String email = newEmail();
        Caller applicant = verified(phone);
        String id = applicant.post("/registrations", form(unique("Spice House"), phone, email)).ok().text("$.data.id");
        Caller admin = superAdmin();
        admin.post("/admin/registrations/" + id + "/decision", Map.of("approve", false)).refused(422, "VALIDATION_FAILED").is("$.fields[0].field", "reason");
        admin.post("/admin/registrations/" + id + "/decision", Map.of("approve", false, "reason", "The FSSAI number is missing")).ok();
        applicant.get("/registrations/" + id).ok().is("$.data.status", "REJECTED").is("$.data.reason", "The FSSAI number is missing");
        assertThat(sent.last(email)).contains("The FSSAI number is missing");
    }

    @Test
    void otherPeopleCannotSeeARegistration() {
        String phone = newPhone();
        String id = verified(phone).post("/registrations", form(unique("Spice House"), phone, newEmail())).ok().text("$.data.id");
        verified(newPhone()).get("/registrations/" + id).refused(404, "NOT_FOUND");
    }

    @Test
    void theServerChecksTheFormAgain() {
        String phone = newPhone();
        Caller c = verified(phone);
        Map<String, Object> bad = form("Spice House", phone, newEmail());
        bad.put("gstin", "29ABCDE1234F1Z5");
        c.post("/registrations", bad).refused(422, "VALIDATION_FAILED").is("$.fields[0].field", "gstin");
        Map<String, Object> other = form("Spice House", newPhone(), newEmail());
        c.post("/registrations", other).refused(422, "VALIDATION_FAILED").is("$.fields[0].field", "ownerPhone");
        Map<String, Object> pin = form("Spice House", phone, newEmail());
        pin.put("address", Map.of("line1", "1 MG Road", "city", "Pune", "stateCode", "27", "pinCode", "01"));
        c.post("/registrations", pin).refused(422, "VALIDATION_FAILED").is("$.fields[0].field", "address.pinCode");
    }

    @Test
    void sameNamesGetDifferentAddresses() {
        String name = unique("Ravi & Sons’ Dhaba");
        String first = register(name);
        assertThat(first).startsWith("ravi-and-sons-dhaba-");
        assertThat(register(name)).isEqualTo(first + "-pune");
        assertThat(register(name)).isEqualTo(first + "-pune-2");
        assertThat(register("Orders")).startsWith("orders-pune");
    }

    private String register(String name) {
        String phone = newPhone();
        redis.delete(redis.keys("rate:*"));
        return verified(phone).post("/registrations", form(name, phone, newEmail())).ok().text("$.data.slug");
    }

    @Test
    void superAdminCreatesARestaurantAndTheOwnerJoinsByInvitation() {
        String email = newEmail();
        String name = unique("Coastal Kitchen");
        superAdmin().post("/admin/restaurants", form(name, newPhone(), email)).ok().is("$.data.status", "APPROVED");
        String token = sent.linkToken(email);

        Caller person = browser();
        person.post("/invitations/accept", Map.of("token", token, "fullName", "Asha Rao", "password", "short")).refused(422, "VALIDATION_FAILED").is("$.fields[0].field", "password");
        person.post("/invitations/accept", Map.of("token", token, "fullName", "Asha Rao", "password", "a sentence of my own")).ok()
                .is("$.data.next", "SIGNED_IN").is("$.data.experience.role", "Owner").is("$.data.experience.restaurantName", name);
        person.get("/me/entitlements").ok().is("$.data.subscriptionStatus", "TRIAL");
        browser().post("/invitations/accept", Map.of("token", token, "fullName", "Someone", "password", "a sentence of my own")).refused(409, "CONFLICT");
    }

    @Test
    void claimingSomeoneElsesEmailDoesNotLeadIntoTheirRestaurant() {
        String victim = newEmail();
        String attackerPhone = newPhone();
        Caller attacker = verified(attackerPhone);
        attacker.post("/registrations", form(unique("Fake"), attackerPhone, victim)).ok();

        String name = unique("Real Place");
        superAdmin().post("/admin/restaurants", form(name, newPhone(), victim)).ok();
        browser().post("/invitations/accept", Map.of("token", sent.linkToken(victim), "fullName", "Real Owner", "password", "a sentence of my own")).ok();

        redis.delete(redis.keys("rate:*"));
        Caller again = browser();
        again.post("/auth/codes", Map.of("phone", attackerPhone, "purpose", "SIGN_IN")).ok();
        var reply = again.post("/auth/codes/verify", Map.of("phone", attackerPhone, "code", sent.code(attackerPhone))).ok();
        assertThat(reply.body()).doesNotContain(name);
    }
}
