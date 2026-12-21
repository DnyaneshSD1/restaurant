package com.platform.authentication;

import static org.assertj.core.api.Assertions.assertThat;

import com.platform.support.Authenticator;
import com.platform.support.Caller;
import com.platform.support.IntegrationTest;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SignInTest extends IntegrationTest {

    private Caller.Reply withCode(Caller caller, String phone) {
        caller.post("/auth/codes", Map.of("phone", phone, "purpose", "SIGN_IN")).ok().is("$.data.resendInSeconds", 30);
        return caller.post("/auth/codes/verify", Map.of("phone", phone, "code", sent.code(phone)));
    }

    @Test
    void aNewCustomerSignsInWithACodeAndGetsAnAccount() {
        Caller caller = browser();
        String phone = newPhone();
        withCode(caller, phone).ok().is("$.data.next", "SIGNED_IN").is("$.data.experience.kind", "CUSTOMER");
        caller.get("/me").ok().is("$.data.phone", phone).is("$.data.permissions", List.of());
    }

    @Test
    void aCodeWorksOnce() {
        String phone = newPhone();
        withCode(browser(), phone).ok();
        browser().post("/auth/codes/verify", Map.of("phone", phone, "code", sent.code(phone))).refused(422, "VALIDATION_FAILED").is("$.fields[0].field", "code");
    }

    @Test
    void fiveWrongGuessesCancelTheCode() {
        String phone = newPhone();
        browser().post("/auth/codes", Map.of("phone", phone, "purpose", "SIGN_IN")).ok();
        String right = sent.code(phone);
        String wrong = right.equals("000000") ? "111111" : "000000";
        for (int i = 0; i < 5; i++) {
            browser().post("/auth/codes/verify", Map.of("phone", phone, "code", wrong)).refused(422, "VALIDATION_FAILED");
        }
        browser().post("/auth/codes/verify", Map.of("phone", phone, "code", right)).refused(422, "VALIDATION_FAILED");
    }

    @Test
    void codesCannotBeRequestedInARow() {
        String phone = newPhone();
        browser().post("/auth/codes", Map.of("phone", phone, "purpose", "SIGN_IN")).ok();
        browser().post("/auth/codes", Map.of("phone", phone, "purpose", "SIGN_IN")).refused(429, "TOO_MANY_ATTEMPTS");
    }

    @Test
    void aFullRestaurantOnOneWifiCanSignIn() {
        for (int i = 0; i < 70; i++) {
            withCode(browser(), newPhone()).ok();
        }
    }

    @Test
    void onlyIndianMobileNumbersAreAccepted() {
        browser().post("/auth/codes", Map.of("phone", "+14155550100", "purpose", "SIGN_IN")).refused(422, "VALIDATION_FAILED").is("$.fields[0].field", "phone");
    }

    @Test
    void anOwnerGoesStraightToTheRestaurant() {
        UUID tenant = newRestaurant("Spice House", "PRO");
        Caller caller = signedIn(newMember(tenant, "OWNER"));
        caller.get("/me").ok().is("$.data.experience.homeScreen", "PORTAL").is("$.data.experience.tenantId", tenant.toString()).is("$.data.experience.restaurantName", "Spice House");
        assertThat(caller.get("/me").<List<String>>read("$.data.permissions")).contains("subscription.manage", "audit.view");
    }

    @Test
    void aWrongPasswordAndAnUnknownAddressLookTheSame() {
        Person p = newPerson();
        var wrong = browser().post("/auth/email", Map.of("email", p.email(), "password", "not the password")).refused(401, "UNAUTHENTICATED");
        var unknown = browser().post("/auth/email", Map.of("email", newEmail(), "password", PASSWORD)).refused(401, "UNAUTHENTICATED");
        assertThat(wrong.text("$.message")).isEqualTo(unknown.text("$.message"));
    }

    @Test
    void guessingAPasswordIsStoppedEvenWhenTheGuessIsFinallyRight() {
        Person p = newPerson();
        for (int i = 0; i < 10; i++) {
            browser().post("/auth/email", Map.of("email", p.email(), "password", "guess number " + i)).refused(401, "UNAUTHENTICATED");
        }
        browser().post("/auth/email", Map.of("email", p.email(), "password", PASSWORD)).refused(429, "TOO_MANY_ATTEMPTS");
    }

    @Test
    void aWaiterOpensTheWaiterScreenWithNoChoice() {
        Person waiter = newMember(newRestaurant("Spice House", "BASIC"), "WAITER");
        Caller caller = browser();
        caller.post("/auth/staff", Map.of("phone", waiter.phone(), "password", PASSWORD)).ok().is("$.data.next", "SIGNED_IN").is("$.data.experience.homeScreen", "WAITER").is("$.data.experience.role", "Waiter");
        caller.get("/audit-log").refused(403, "FORBIDDEN");
    }

    @Test
    void staffSignInNeedsAJob() {
        Person customer = newPerson();
        browser().post("/auth/staff", Map.of("phone", customer.phone(), "password", PASSWORD)).refused(401, "UNAUTHENTICATED");
        Person left = newMember(newRestaurant("Spice House", "BASIC"), "WAITER");
        owner.sql("UPDATE membership SET status = 'DEACTIVATED' WHERE user_id = ?").param(left.id()).update();
        browser().post("/auth/staff", Map.of("phone", left.phone(), "password", PASSWORD)).refused(401, "UNAUTHENTICATED");
    }

    @Test
    void someoneWithTwoJobsChoosesARestaurantAndCannotChooseAnother() {
        UUID first = newRestaurant("Aroma", "BASIC");
        UUID second = newRestaurant("Biryani Point", "BASIC");
        UUID notMine = newRestaurant("Coastal", "BASIC");
        Person p = newMember(first, "WAITER");
        hire(second, p, "CHEF");
        Caller caller = browser();
        var reply = caller.post("/auth/staff", Map.of("phone", p.phone(), "password", PASSWORD)).ok().is("$.data.next", "CHOOSE_EXPERIENCE");
        assertThat(reply.<List<String>>read("$.data.experiences[*].restaurantName")).containsExactly("Aroma", "Biryani Point");
        caller.get("/me").refused(403, "FORBIDDEN");
        caller.post("/auth/experience", Map.of("kind", "STAFF", "tenantId", notMine)).refused(403, "FORBIDDEN");
        caller.post("/auth/experience", Map.of("kind", "PLATFORM")).refused(403, "FORBIDDEN");
        caller.post("/auth/experience", Map.of("kind", "STAFF", "tenantId", second)).ok().is("$.data.experience.homeScreen", "KITCHEN");
        caller.get("/me").ok().is("$.data.experience.restaurantName", "Biryani Point");
    }

    @Test
    void aCodeOffersOnlyThePlacesAPersonReallyHas() {
        Person p = newMember(newRestaurant("Spice House", "BASIC"), "WAITER");
        assertThat(withCode(browser(), p.phone()).ok().is("$.data.next", "CHOOSE_EXPERIENCE").<List<String>>read("$.data.experiences[*].kind")).containsExactly("STAFF", "CUSTOMER");
    }

    @Test
    void twoStepSignInGuardsTheRestaurantOnEveryRoute() {
        Person p = newMember(newRestaurant("Spice House", "BASIC"), "OWNER");
        Caller caller = signedIn(p);
        String secret = caller.post("/me/mfa", null).ok().text("$.data.secret");
        String used = Authenticator.code(secret, 0);
        List<String> recovery = caller.post("/me/mfa/confirm", Map.of("code", used)).ok().read("$.data.codes");
        assertThat(recovery).hasSize(8).doesNotHaveDuplicates();

        Caller next = browser();
        String challenge = next.post("/auth/email", Map.of("email", p.email(), "password", PASSWORD)).ok().is("$.data.next", "MFA").text("$.data.mfaChallengeId");
        next.get("/me").refused(401, "UNAUTHENTICATED");
        // The code that confirmed the setup was seen already, so it cannot be used again.
        next.post("/auth/mfa", Map.of("challengeId", challenge, "code", used)).refused(422, "VALIDATION_FAILED");
        next.post("/auth/mfa", Map.of("challengeId", challenge, "code", Authenticator.code(secret, 1))).ok().is("$.data.next", "SIGNED_IN");
        next.get("/me").ok().is("$.data.mfaEnabled", true);

        // A text message must not be a way round it.
        String byCode = withCode(browser(), p.phone()).ok().is("$.data.next", "MFA").text("$.data.mfaChallengeId");
        browser().post("/auth/mfa", Map.of("challengeId", byCode, "code", recovery.getFirst())).ok().is("$.data.next", "CHOOSE_EXPERIENCE");
        String again = withEmail(p);
        browser().post("/auth/mfa", Map.of("challengeId", again, "code", recovery.getFirst())).refused(422, "VALIDATION_FAILED");
    }

    private String withEmail(Person p) {
        return browser().post("/auth/email", Map.of("email", p.email(), "password", PASSWORD)).ok().text("$.data.mfaChallengeId");
    }

    @Test
    void aPasswordResetEndsOtherSessionsAndTheLinkWorksOnce() {
        Person p = newPerson();
        Caller old = signedIn(p);
        browser().post("/auth/password-reset", Map.of("email", p.email())).ok();
        String token = sent.linkToken(p.email());
        browser().post("/auth/password-reset/confirm", Map.of("token", token, "newPassword", "password123")).refused(422, "VALIDATION_FAILED").is("$.fields[0].field", "newPassword");
        browser().post("/auth/password-reset/confirm", Map.of("token", token, "newPassword", "a different sentence")).ok();
        old.get("/me").refused(401, "UNAUTHENTICATED");
        browser().post("/auth/email", Map.of("email", p.email(), "password", PASSWORD)).refused(401, "UNAUTHENTICATED");
        browser().post("/auth/email", Map.of("email", p.email(), "password", "a different sentence")).ok();
        browser().post("/auth/password-reset/confirm", Map.of("token", token, "newPassword", "a third sentence here")).refused(409, "CONFLICT");
    }

    @Test
    void aResetForAnUnknownAddressSaysNothing() {
        String nobody = newEmail();
        browser().post("/auth/password-reset", Map.of("email", nobody)).ok();
        assertThat(sent.nothingTo(nobody)).isTrue();
    }
}
