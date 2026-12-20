package com.platform.authentication;

import static org.assertj.core.api.Assertions.assertThat;

import com.platform.support.Caller;
import com.platform.support.IntegrationTest;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;

class SessionTest extends IntegrationTest {
    private static final String ACCESS = "__Host-access";
    private static final String REFRESH = "__Secure-refresh";

    private Caller signedInApp(Person p) {
        Caller c = app();
        c.post("/auth/email", Map.of("email", p.email(), "password", PASSWORD)).ok();
        return c;
    }

    @Test
    void browserTokensAreOutOfReachOfScripts() {
        Person p = newPerson();
        var reply = browser().post("/auth/email", Map.of("email", p.email(), "password", PASSWORD)).ok();
        assertThat(reply.body()).doesNotContain("accessToken").doesNotContain("refreshToken");
        assertThat(reply.raw.getHeaders(HttpHeaders.SET_COOKIE)).hasSize(2).allMatch(c -> c.contains("HttpOnly") && c.contains("Secure") && c.contains("SameSite=Strict"));
    }

    @Test
    void aBrowserChangeNeedsTheCsrfTokenAndAnAppChangeDoesNot() {
        Person p = newPerson();
        Caller web = signedIn(p);
        web.csrf = null;
        web.send(HttpMethod.PATCH, "/me", Map.of("theme", "DARK"), r -> {}).refused(403, "FORBIDDEN");
        web.csrf = "wrong";
        web.send(HttpMethod.PATCH, "/me", Map.of("theme", "DARK"), r -> {}).refused(403, "FORBIDDEN");
        web.get("/me").ok(); // reading hands out the right one again
        web.send(HttpMethod.PATCH, "/me", Map.of("theme", "DARK"), r -> {}).ok().is("$.data.theme", "DARK");
        signedInApp(p).send(HttpMethod.PATCH, "/me", Map.of("theme", "LIGHT"), r -> {}).ok().is("$.data.theme", "LIGHT");
    }

    @Test
    void aForgedTokenIsRefused() {
        Caller c = signedInApp(newPerson());
        c.accessToken = c.accessToken.substring(0, c.accessToken.length() - 4) + "AAAA";
        c.get("/me").refused(401, "UNAUTHENTICATED");
    }

    @Test
    void refreshingSwapsTheToken() {
        Caller c = signedInApp(newPerson());
        String first = c.refreshToken;
        c.post("/auth/refresh", Map.of("refreshToken", first)).ok();
        assertThat(c.refreshToken).isNotEqualTo(first);
        c.get("/me").ok();
    }

    @Test
    void twoTabsRefreshingTogetherBothStaySignedIn() {
        Caller tab = signedIn(newPerson());
        String shared = tab.cookies.get(REFRESH);
        tab.post("/auth/refresh", Map.of()).ok();
        Caller other = browser();
        other.cookies.put(REFRESH, shared);
        other.post("/auth/refresh", Map.of()).ok();
        assertThat(other.cookies.get(REFRESH)).as("the first tab's new token stays the only one").isEqualTo(shared);
        tab.get("/me").ok();
        other.get("/me").ok();
    }

    @Test
    void aStolenRefreshTokenEndsTheSessionForEveryone() {
        Person p = newPerson();
        Caller c = signedInApp(p);
        String stolen = c.refreshToken;
        c.post("/auth/refresh", Map.of("refreshToken", stolen)).ok();
        owner.sql("UPDATE user_session SET rotated_at = now() - interval '1 minute' WHERE user_id = ?").param(p.id()).update();
        app().post("/auth/refresh", Map.of("refreshToken", stolen)).refused(401, "UNAUTHENTICATED");
        c.get("/me").refused(401, "UNAUTHENTICATED");
        c.post("/auth/refresh", Map.of("refreshToken", c.refreshToken)).refused(401, "UNAUTHENTICATED");
        assertThat(owner.sql("SELECT revoke_reason FROM user_session WHERE user_id = ?").param(p.id()).query(String.class).single()).isEqualTo("TOKEN_REUSED");
    }

    @Test
    void signingOutWorksAtOnceEvenWithAnExpiredAccessToken() {
        Caller c = signedIn(newPerson());
        String access = c.cookies.get(ACCESS);
        c.cookies.put(ACCESS, "expired-or-broken");
        c.post("/auth/sign-out", null).ok();
        assertThat(c.cookies).isEmpty();
        c.cookies.put(ACCESS, access);
        c.get("/me").refused(401, "UNAUTHENTICATED");
    }

    @Test
    void aBrokenCookieDoesNotBlockSigningInAgain() {
        Person p = newPerson();
        Caller c = browser();
        c.cookies.put(ACCESS, "broken");
        c.post("/auth/email", Map.of("email", p.email(), "password", PASSWORD)).ok();
    }

    @Test
    void aChangedRoleTakesEffectAtTheNextRefresh() {
        UUID tenant = newRestaurant("Spice House", "BASIC");
        Person p = newMember(tenant, "WAITER");
        Caller c = signedInApp(p);
        owner.sql("UPDATE membership SET role_id = (SELECT id FROM role WHERE code = 'MANAGER') WHERE user_id = ?").param(p.id()).update();
        c.post("/auth/refresh", Map.of("refreshToken", c.refreshToken)).ok();
        c.get("/me").ok().is("$.data.experience.role", "Manager");
        owner.sql("UPDATE membership SET status = 'DEACTIVATED' WHERE user_id = ?").param(p.id()).update();
        c.post("/auth/refresh", Map.of("refreshToken", c.refreshToken)).refused(401, "UNAUTHENTICATED");
    }

    @Test
    void peopleSeeAndEndOnlyTheirOwnDevices() {
        Person p = newPerson();
        Caller here = signedIn(p);
        Caller phone = signedInApp(p);
        Caller stranger = signedIn(newPerson());
        List<String> others = here.get("/me/sessions").ok().read("$.data[?(@.current == false)].id");
        assertThat(others).hasSize(1);
        stranger.send(HttpMethod.DELETE, "/me/sessions/" + others.getFirst(), null, r -> {}).refused(404, "NOT_FOUND");
        phone.get("/me").ok();
        here.send(HttpMethod.DELETE, "/me/sessions/" + others.getFirst(), null, r -> {}).ok();
        phone.get("/me").refused(401, "UNAUTHENTICATED");
    }
}
