package com.platform.authentication;

import static org.assertj.core.api.Assertions.assertThat;

import com.platform.support.Caller;
import com.platform.support.IntegrationTest;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

class PersonalDataTest extends IntegrationTest {

    @Test
    void theNewestConsentCountsAndOlderOnesAreKept() {
        Person p = newPerson();
        Caller c = signedIn(p);
        c.post("/me/consents", Map.of("purpose", "OFFERS", "noticeVersion", "2026-12", "granted", true)).ok();
        c.post("/me/consents", Map.of("purpose", "OFFERS", "noticeVersion", "2026-12", "granted", false)).ok();
        c.get("/me/consents").ok().is("$.data.length()", 1).is("$.data[0].granted", false);
        assertThat(owner.sql("SELECT count(*) FROM consent_record WHERE user_id = ?").param(p.id()).query(Long.class).single()).isEqualTo(2);
    }

    @Test
    void theExportHoldsMyDataAndNoOneElses() {
        UUID tenant = newRestaurant("Spice House", "BASIC");
        Person me = newMember(tenant, "WAITER");
        Person colleague = newMember(tenant, "CHEF");
        var reply = signedIn(me).get("/me/data-export").ok().is("$.data.account[0].phone", me.phone()).is("$.data.jobs[0].restaurant", "Spice House");
        assertThat(reply.body()).doesNotContain(colleague.phone()).doesNotContain("password");
    }

    @Test
    void erasingSignsOutEverywhereAndFreesTheNumber() {
        Person p = newPerson();
        Caller c = signedIn(p);
        Caller other = signedIn(p);
        c.send(HttpMethod.DELETE, "/me", null, r -> {}).ok();
        other.get("/me").refused(401, "UNAUTHENTICATED");
        browser().post("/auth/email", Map.of("email", p.email(), "password", PASSWORD)).refused(401, "UNAUTHENTICATED");
        assertThat(owner.sql("SELECT count(*) FROM user_account WHERE phone_e164 = ?").param(p.phone()).query(Long.class).single()).isZero();
    }

    @Test
    void theOnlyOwnerMustHandOverFirst() {
        UUID tenant = newRestaurant("Spice House", "BASIC");
        Caller c = signedIn(newMember(tenant, "OWNER"));
        c.send(HttpMethod.DELETE, "/me", null, r -> {}).refused(409, "CONFLICT");
        c.get("/me").ok();
        newMember(tenant, "OWNER");
        c.send(HttpMethod.DELETE, "/me", null, r -> {}).ok();
    }

    @Test
    void aNameCannotBeEmptied() {
        signedIn(newPerson()).send(HttpMethod.PATCH, "/me", Map.of("fullName", ""), r -> {}).refused(422, "VALIDATION_FAILED").is("$.fields[*].field", List.of("fullName"));
    }
}
