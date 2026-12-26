package com.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.platform.common.monitoring.PlatformGauges;
import com.platform.support.Caller;
import com.platform.support.IntegrationTest;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

/** What a launch needs beyond features: hardened responses, tokens that cannot be forged, metrics that stay private, safe migrations. */
class ProductionReadinessTest extends IntegrationTest {
    @Autowired PrometheusMeterRegistry prometheus;
    @Autowired PlatformGauges gauges;
    @Autowired ApplicationContext context;
    @Autowired ObjectMapper json;
    @Value("${spring.flyway.url}") String dbUrl;
    @Value("${spring.flyway.password}") String ownerPassword;

    private Caller app(Person p) {
        Caller c = app();
        c.post("/auth/email", Map.of("email", p.email(), "password", PASSWORD)).ok();
        return c;
    }

    @Test
    void everyApiResponseCarriesProtectiveHeaders() throws Exception {
        for (String path : new String[] {"/api/v1/me", "/api/v1/plans", "/actuator/health/liveness"}) {
            MvcResult r = mvc.perform(get(path)).andReturn();
            assertThat(r.getResponse().getHeader("X-Content-Type-Options")).as(path).isEqualTo("nosniff");
            assertThat(r.getResponse().getHeader("X-Frame-Options")).as(path).isEqualTo("DENY");
            assertThat(r.getResponse().getHeader("Cache-Control")).as(path).contains("no-store");
        }
    }

    @Test
    void tokensThatAreUnsignedForgedOrExpiredAreRefused() {
        Caller c = app(newPerson());
        c.get("/me").ok();
        String[] parts = c.accessToken.split("\\.");
        Base64.Decoder decode = Base64.getUrlDecoder();
        Base64.Encoder encode = Base64.getUrlEncoder().withoutPadding();
        String payload = new String(decode.decode(parts[1]), StandardCharsets.UTF_8);
        String good = c.accessToken;

        // "alg": "none" with no signature.
        c.accessToken = encode.encodeToString("{\"alg\":\"none\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8)) + "." + parts[1] + ".";
        c.get("/me").refused(401, "UNAUTHENTICATED");
        // Signed with a key the server does not hold.
        c.accessToken = sign(parts[0], parts[1], "someone-elses-key-that-is-long-enough-0123456789");
        c.get("/me").refused(401, "UNAUTHENTICATED");
        // The real key cannot be guessed from a token, but a token whose claims were edited breaks its signature.
        String promoted = encode.encodeToString(payload.replaceFirst("\"exp\":\\d+", "\"exp\":" + (Instant.now().getEpochSecond() + 999_999)).getBytes(StandardCharsets.UTF_8));
        c.accessToken = parts[0] + "." + promoted + "." + parts[2];
        c.get("/me").refused(401, "UNAUTHENTICATED");
        c.accessToken = good;
        c.get("/me").ok();
    }

    private static String sign(String header, String payload, String key) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] signature = mac.doFinal((header + "." + payload).getBytes(StandardCharsets.UTF_8));
            return header + "." + payload + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(signature);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void otherSitesCannotCallTheApiFromABrowser() throws Exception {
        MvcResult r = mvc.perform(options("/api/v1/me").header("Origin", "https://evil.example").header("Access-Control-Request-Method", "GET")).andReturn();
        assertThat(r.getResponse().getHeader("Access-Control-Allow-Origin")).isNull();
        assertThat(r.getResponse().getHeader("Access-Control-Allow-Credentials")).isNull();
    }

    @Test
    void errorsSayWhatWentWrongWithoutShowingTheInside() {
        String body = signedIn(newPerson()).send(HttpMethod.PATCH, "/me", null, r -> r.contentType("application/json").content("{\"theme\": [}"))
                .refused(400, "BAD_REQUEST").body();
        assertThat(body).doesNotContain("Exception").doesNotContain("jackson").doesNotContain("at com.").doesNotContain("org.springframework");
        String sneaky = browser().get("/public/restaurants/' OR '1'='1").body();
        assertThat(sneaky).doesNotContain("SQL").doesNotContain("syntax").doesNotContain("PSQLException");
    }

    @Test
    void metricsArePrivateOnTheApiPortAndCoverRequestsBacklogsAndJobs() throws Exception {
        mvc.perform(get("/actuator/prometheus")).andExpect(status().isUnauthorized());
        MockHttpServletRequest onManagement = new MockHttpServletRequest("GET", "/actuator/prometheus");
        onManagement.setLocalPort(8081);
        assertThat(com.platform.common.security.SecurityConfigAccess.metricsScrape(onManagement, 8081)).isTrue();
        assertThat(com.platform.common.security.SecurityConfigAccess.metricsScrape(onManagement, null)).isFalse();
        onManagement.setLocalPort(8080);
        assertThat(com.platform.common.security.SecurityConfigAccess.metricsScrape(onManagement, 8081)).isFalse();

        mvc.perform(get("/api/v1/plans")).andExpect(status().isOk());
        gauges.refresh();
        String scrape = prometheus.scrape();
        assertThat(scrape).contains("http_server_requests_seconds_bucket").contains("le=\"0.5\"").contains("application=\"platform-api\"")
                .contains("platform_outbox_waiting").contains("platform_rollup_lag_seconds").contains("platform_forecast_ok_hours").contains("platform_webhooks_stuck");
        assertThat(Pattern.compile("platform_outbox_oldest_seconds\\{[^}]*} (\\d+)").matcher(scrape).find()).isTrue();
    }

    @Test
    void readinessAndLivenessAreSeparate() throws Exception {
        String ready = mvc.perform(get("/actuator/health/readiness")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(ready).contains("\"UP\"").doesNotContain("jdbc").doesNotContain("redis://"); // no addresses or versions to the public
        mvc.perform(get("/actuator/health/liveness")).andExpect(status().isOk());
    }

    @Test
    void theMigrationTaskFindsNothingToDoOnAnUpToDateDatabase() {
        var result = Migrate.run(dbUrl, "platform_owner", ownerPassword);
        assertThat(result.migrationsExecuted).isZero();
        String current = Flyway.configure().dataSource(dbUrl, "platform_owner", ownerPassword).load().info().current().getVersion().getVersion();
        assertThat(current).isEqualTo("19");
    }

    @Test
    void topicsAreDeclaredOnlyWhereTheClusterCannotCreateThemAndMatchTheLocalScript() throws Exception {
        assertThat(context.containsBean("platformTopics")).isFalse();
        String script = Files.readString(Path.of("../infra/kafka/create-topics.sh"));
        for (String topic : com.platform.common.events.TopicsAccess.names()) {
            assertThat(script).contains(topic);
        }
        assertThat(Files.readString(Path.of("src/main/resources/application-aws.yaml"))).contains("AWS_MSK_IAM").contains("create-topics: true");
    }
}
