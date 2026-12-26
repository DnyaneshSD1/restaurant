# Performance

The brief's targets: a typical dashboard response under 500 ms under expected conditions, core pages usable within about 2 seconds, many restaurants and users at once, and horizontal scaling without giving up consistency.

## How it is built for that

- **Two read paths for figures.** The dashboard reads live orders for up to 31 days through indexes on restaurant and time; longer reports read summary tables (`sales_hourly`, `item_daily`) that a background job keeps current every minute.
- **Stateless API tasks.** Sessions are tokens; Redis holds only counters and ended sessions. Any task can serve any request, so ECS adds tasks on CPU.
- **Pooled connections** (HikariCP, 20 per task by default, 3-second wait), virtual threads for requests, and timeouts on every outside call (Kafka 5 s, mail 5 s, payment and delivery providers).
- **Work off the request path**: events through the outbox and Kafka, notifications, summaries, suggestions and forecasts in background jobs.
- **Pagination by cursor** on every list.
- **The website**: server-rendered pages, code split per route by React Router, images resized on upload and served through CloudFront, fonts self-hosted.

## Load test results

`perf/` (Gatling). The scenario is a lunch rush: each restaurant has an owner reading the dashboard, reports, profitability and the assistant every few seconds, and a waiter checking tables and the menu, placing a three-dish order and reading open orders about every five seconds. Twenty restaurants were seeded with two branches, a 24-dish menu and 60 days of history each (333,760 past orders).

Run on 26 December 2026 on one machine with **2 vCPUs and 8 GB** running the API, PostgreSQL, Redis, Kafka and Gatling together, so the API had well under the 2 vCPUs a production task gets.

| | Expected load | Four times that |
|---|---|---|
| People | 20 owners, 20 waiters | 80 owners, 80 waiters |
| Requests | 5,600 in 5 minutes, 17 a second | 13,582 in 3 minutes, 63 a second |
| Failed | 0 | 0 |
| All requests, p95 / p99 | 104 / 146 ms | 138 / 248 ms |
| **Dashboard today, p95** | **182 ms** | **325 ms** |
| Dashboard last 7 days, p95 | 147 ms | 284 ms |
| Place an order, p95 | 34 ms | 101 ms |
| Open orders, tables, menu, p95 | under 30 ms | 27–33 ms |
| Sales report (30 days), dishes report (30 days), busy times (90 days), p95 | under 100 ms | 80, 47, 58 ms |
| Assistant set question, p95 | under 200 ms | 200 ms |

Every target held at four times the expected load. The dashboard is the heaviest call, because it reads live orders; it is the one to watch as restaurants grow (the `DashboardSlow` alarm fires above 500 ms).

**What "expected" means.** A busy restaurant places about one order a minute at peak and has one or two people with the dashboard open. Twenty restaurants at that rate is the test above; production's minimum of two API tasks, each with 2 vCPUs, carries several times this before scaling adds tasks.

## Page speed

`web/e2e/performance.spec.ts` runs in CI with the browser tests. Measured here, from navigation to the page's main content being visible, with no network throttling:

| Page | Time |
|---|---|
| Sign in | 314 ms |
| Dashboard | 678 ms |
| Menu | 708 ms |
| Subscription | 395 ms |
| Script on a first visit | 179 KB compressed |

The test fails above 2 seconds for any of these pages or 200 KB of compressed script, which leaves room for a mid-range phone on 4G, where 179 KB takes about a second to arrive.

## Running the load test

1. Start PostgreSQL, Redis and Kafka (`docker compose up -d`), and an empty database (`sh infra/postgres/init-roles.sh`).
2. Build and start the API with a higher sign-in limit, because every simulated person signs in from this one address:
   ```sh
   cd backend && mvn -q package -DskipTests
   set -a; . ../.env; set +a
   SPRING_PROFILES_ACTIVE=local PLATFORM_SECURITY_SIGN_INS_PER_ADDRESS=1000 java -jar target/platform-api.jar
   ```
3. Seed restaurants (about 4 minutes for 20): `pip install psycopg[binary] argon2-cffi && OWNER_PASSWORD=... python3 perf/seed.py --restaurants 20 --days 60`. It refuses any database that is not on this machine, and waits for the summary job to catch up.
4. Run: `cd perf && mvn gatling:test -Dseconds=300 -Drestaurants=20` (add `-Dscale=4` for four times the load). The run fails if a target is missed; the HTML report is in `perf/target/gatling/`.

Against staging, pass `-DbaseUrl=https://<staging-domain>/api/v1` and seed through the API instead (the seed's direct database writes are for local runs only). Remember that AWS WAF limits each address to 300 sign-in calls and 3,000 requests in five minutes; run from several machines or raise `waf_rate_limits` for the test.

## When to grow

| Sign | First step |
|---|---|
| API CPU above 60% most of the day | Scaling handles it up to `api.max`; raise `api.max` |
| `DatabasePoolExhausted` or RDS CPU above 70% | A larger `db_instance_class`; then read replicas for reports |
| Dashboard p95 creeping towards 500 ms | Serve past days of a dashboard range from the summary tables and only today live |
| Many restaurants on one plan's nightly jobs | The forecast and suggestion jobs work restaurant by restaurant; give the forecast task more CPU |
