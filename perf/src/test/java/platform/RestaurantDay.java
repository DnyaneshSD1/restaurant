package platform;

import static io.gatling.javaapi.core.CoreDsl.StringBody;
import static io.gatling.javaapi.core.CoreDsl.csv;
import static io.gatling.javaapi.core.CoreDsl.details;
import static io.gatling.javaapi.core.CoreDsl.exec;
import static io.gatling.javaapi.core.CoreDsl.global;
import static io.gatling.javaapi.core.CoreDsl.jsonPath;
import static io.gatling.javaapi.core.CoreDsl.rampUsers;
import static io.gatling.javaapi.core.CoreDsl.scenario;
import static io.gatling.javaapi.http.HttpDsl.http;
import static io.gatling.javaapi.http.HttpDsl.status;

import io.gatling.javaapi.core.ChainBuilder;
import io.gatling.javaapi.core.FeederBuilder;
import io.gatling.javaapi.core.ScenarioBuilder;
import io.gatling.javaapi.core.Simulation;
import io.gatling.javaapi.http.HttpProtocolBuilder;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;

/**
 * Lunch rush across many restaurants at once: owners watch the dashboard and open reports and insights while waiters
 * take orders. Settings (system properties): baseUrl, accounts (from perf/seed.py), restaurants per account row
 * (scale), and seconds. The assertions are the brief's targets: the dashboard answers within 500 ms for 95 requests
 * in 100, and almost nothing fails. Reports, read from the summary tables, get a second.
 * (Gatling 3.17 calls these SLOs; the assertions here still work and say the same.)
 */
public class RestaurantDay extends Simulation {
    private static final String PASSWORD = "load test sentence, never a real one";
    private final int scale = Integer.getInteger("scale", 1);
    private final int restaurants = Integer.getInteger("restaurants", 20);
    private final Duration duration = Duration.ofSeconds(Long.getLong("seconds", 300));
    private final LocalDate today = LocalDate.now(ZoneId.of("Asia/Kolkata"));
    private final FeederBuilder<String> accounts = csv(System.getProperty("accounts", "target/accounts.csv")).circular();

    private final HttpProtocolBuilder protocol = http.baseUrl(System.getProperty("baseUrl", "http://localhost:8080/api/v1"))
            .acceptHeader("application/json").contentTypeHeader("application/json").header("X-Client", "app")
            .header("Authorization", session -> session.contains("token") ? "Bearer " + session.getString("token") : "");

    private ChainBuilder signIn(String who) {
        return exec(http("sign in").post("/auth/email").body(StringBody("{\"email\":\"#{" + who + "}\",\"password\":\"" + PASSWORD + "\"}"))
                .check(status().is(200), jsonPath("$.data.accessToken").saveAs("token")));
    }

    private final ScenarioBuilder owner = scenario("Owner reading figures").feed(accounts).exec(signIn("owner"))
            .during(duration).on(
                    exec(http("dashboard today").get("/dashboard").check(status().is(200)))
                            .pause(Duration.ofSeconds(3), Duration.ofSeconds(8))
                            .exec(http("dashboard last 7 days").get("/dashboard?from=" + today.minusDays(6) + "&to=" + today).check(status().is(200)))
                            .pause(Duration.ofSeconds(3), Duration.ofSeconds(8))
                            .exec(http("sales report, 30 days").get("/reports/sales?from=" + today.minusDays(29) + "&to=" + today).check(status().is(200)))
                            .exec(http("dishes report, 30 days").get("/reports/items?from=" + today.minusDays(29) + "&to=" + today).check(status().is(200)))
                            .pause(Duration.ofSeconds(3), Duration.ofSeconds(8))
                            .exec(http("busy times, 90 days").get("/reports/peaks?from=" + today.minusDays(89) + "&to=" + today).check(status().is(200)))
                            .exec(http("profitability").get("/insights/profitability").check(status().is(200)))
                            .exec(http("assistant: busiest day").post("/assistant/questions").body(StringBody("{\"questionId\":\"BUSIEST_DAY\"}")).check(status().is(200)))
                            .pause(Duration.ofSeconds(5), Duration.ofSeconds(15)));

    private final ScenarioBuilder waiter = scenario("Waiter taking orders").feed(accounts).exec(signIn("waiter"))
            .during(duration).on(
                    exec(http("tables").get("/tables?branchId=#{branch}").check(status().is(200)))
                            .exec(http("menu").get("/menu/items?limit=50").check(status().is(200)))
                            .pause(Duration.ofSeconds(1), Duration.ofSeconds(3))
                            .exec(http("place order").post("/orders").header("Idempotency-Key", "#{randomUuid()}")
                                    .body(StringBody("{\"branchId\":\"#{branch}\",\"fulfilment\":\"DINE_IN\",\"tableId\":\"#{table}\",\"lines\":["
                                            + "{\"menuItemId\":\"#{dishA}\",\"quantity\":2},{\"menuItemId\":\"#{dishB}\",\"quantity\":1},{\"menuItemId\":\"#{dishC}\",\"quantity\":1}]}"))
                                    .check(status().in(200, 201)))
                            .exec(http("open orders").get("/orders?branchId=#{branch}&live=true").check(status().is(200)))
                            .pause(Duration.ofSeconds(2), Duration.ofSeconds(6)));

    {
        int people = restaurants * scale;
        setUp(owner.injectOpen(rampUsers(people).during(Duration.ofSeconds(30))), waiter.injectOpen(rampUsers(people).during(Duration.ofSeconds(30))))
                .protocols(protocol)
                .assertions(
                        details("dashboard today").responseTime().percentile(95.0).lt(500),
                        details("dashboard last 7 days").responseTime().percentile(95.0).lt(500),
                        details("place order").responseTime().percentile(95.0).lt(800),
                        details("open orders").responseTime().percentile(95.0).lt(500),
                        details("tables").responseTime().percentile(95.0).lt(500),
                        details("menu").responseTime().percentile(95.0).lt(500),
                        details("sales report, 30 days").responseTime().percentile(95.0).lt(1000),
                        details("dishes report, 30 days").responseTime().percentile(95.0).lt(1000),
                        details("busy times, 90 days").responseTime().percentile(95.0).lt(1000),
                        details("profitability").responseTime().percentile(95.0).lt(1000),
                        details("assistant: busiest day").responseTime().percentile(95.0).lt(1000),
                        global().responseTime().percentile(99.0).lt(2000),
                        global().failedRequests().percent().lt(1.0));
    }
}
