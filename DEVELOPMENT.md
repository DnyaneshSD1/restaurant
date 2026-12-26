# Development

You need Docker, Java 21, Maven 3.9, Node 22 and, for the apps, Flutter 3.50. The document generator also needs Python 3 with PyYAML, and `psql`.

## Run it

```sh
cp .env.example .env                      # then change the passwords and keys
docker compose --profile app up --build   # everything, at http://localhost:8000
```

Pictures go to a stand-in for S3 at http://localhost:9090. On AWS, set `STORAGE_BUCKET`, `STORAGE_REGION` and `MEDIA_ORIGIN` (the address browsers load pictures from, such as a CDN) and give the API's role access to the bucket; no keys are configured.

Every email and text message lands in the local inbox at http://localhost:8025. Sign-in codes go to `<number>@sms.local`.

The first Super Admin is created by an operator, then sets a password through **Forgot password**:

```sh
set -a; . ./.env; set +a
sh tools/create-platform-admin.sh you@example.com "Your Name"
```

They sign in at http://localhost:8000/super-admin/login and must set up two-step sign-in.

To work on one part, start the rest with `docker compose up -d` and run that part yourself:

```sh
set -a; . ./.env; set +a
cd backend && SPRING_PROFILES_ACTIVE=local PUBLIC_ORIGIN=http://localhost:5173 mvn spring-boot:run
cd web && npm ci && npm run dev           # http://localhost:5173, design reference at /design
```

### Apps

The Android and iOS folders are in the repository. Android builds two apps from one project, chosen by flavour:

```sh
cd mobile
flutter run --flavor customer -t lib/main_customer.dart --dart-define=API_ORIGIN=http://10.0.2.2:8000
flutter run --flavor staff -t lib/main_staff.dart --dart-define=API_ORIGIN=http://10.0.2.2:8000
```

On iOS, run with `-t lib/main_customer.dart` or `-t lib/main_staff.dart`; the bundle ID comes from `ios/Flutter/App.xcconfig` (the customer app's by default). For the staff app, put `APP_BUNDLE_ID = com.platform.staff` in `ios/Flutter/Local.xcconfig`, which is not committed.

For a store build:

- **Android**: create an upload key, and put its details in `mobile/android/key.properties` (never committed): `storeFile`, `storePassword`, `keyAlias`, `keyPassword`. Without that file a release build stops instead of signing with a debug key. Build with `flutter build appbundle --flavor customer -t lib/main_customer.dart --dart-define=API_ORIGIN=https://your.site -PappLinkHost=your.site`.
- **iOS**: set your team in Xcode and `APP_LINK_HOST = your.site` in `Local.xcconfig`, then `flutter build ipa -t lib/main_customer.dart --dart-define=API_ORIGIN=https://your.site`.
- **Links that open the app**: once the stores have the app, set `ANDROID_APP_CERT_SHA256` (Play Console, App signing) and `APPLE_APP_ID` (team ID, a dot, bundle ID) for the website. Until then table codes and restaurant links open in the browser, which works the same.

`10.0.2.2` is your machine as the Android emulator sees it; use `localhost` on the iOS simulator. Android blocks plain HTTP, so for local work add `android:usesCleartextTraffic="true"` to `android/app/src/debug/AndroidManifest.xml` only.

## Change something

| To change | Do this |
|---|---|
| The database | Add a new `V20__...sql`; never edit one that has been released. Add a rule to `db/tests`. Run `python3 tools/generate_docs.py` |
| A plan, feature or permission | Same: these are rows, so they need a migration |
| The API | Edit `api/openapi.yaml` first, then `cd web && npm run api:types`. `ContractTest` fails if code and contract differ |
| A restaurant endpoint | Reach data through `TenantTransactions`. Add `@PreAuthorize` for the permission and `@RequiresFeature` for the plan feature |
| A query on orders, or on people | Add `tenant_id = current_tenant()`. Row-level security also lets a person read their own records elsewhere |
| A colour or size | Edit `tokens/tokens.json`, then `cd web && npm run tokens`. Poor contrast fails the build |

## Test it

| What | Command |
|---|---|
| Database rules | `sh db/migrate-local.sh` against an empty server prepared by `sh infra/postgres/init-roles.sh` |
| Backend | `cd backend && mvn verify` (Docker must be running) |
| Web, unit and component | `cd web && npm run typecheck && npm test` |
| Web, real browser and real API | Needs PostgreSQL and Redis on their usual ports, Kafka (below), ports 1025, 3000, 8000 and 8080 free, and the passwords from `playwright.config.ts`. Build the jar and the website, then `cd web && npm run e2e`. CI shows each step |
| Mobile | `cd mobile && flutter analyze && flutter test` |
| Forecast job | `pip install -r tools/forecast/requirements.txt -r tools/forecast/requirements-test.txt && python3 -m pytest tools/forecast`; add `FORECAST_DB_TEST=1` with a superuser `PGUSER` to include the run against PostgreSQL |
| Contract | `npx @redocly/cli@2 lint api/openapi.yaml` |

Where containers cannot run, the backend tests accept prepared servers through `TEST_DATABASE_URL` and `TEST_REDIS_URL`.

The browser tests follow live updates through Kafka. `docker compose up -d kafka` gives one on `localhost:9092`. Without Docker, start a one-node broker from the test classpath and pass its address on:

```sh
cd backend && mvn -q test-compile dependency:build-classpath -Dmdep.outputFile=target/cp.txt -Dmdep.includeScope=test
java -cp target/test-classes:target/classes:$(cat target/cp.txt) com.platform.support.LocalKafka &
cd ../web && KAFKA_SERVERS=$(cat ../backend/target/kafka-servers.txt) npm run e2e
```

## Screens by job

| Who | Web | Staff app |
|---|---|---|
| Kitchen | `/restaurant/kitchen` (also `/chef/kitchen`): columns for new, cooking and ready; tap a dish to start it, then again when done; sound after one tap | Kitchen tab |
| Waiter | `/restaurant/floor` (also `/waiter/dashboard`): tables, food ready to serve, ask for the bill, find a dish | Tables and Menu tabs |
| Till | `/restaurant/billing`: bills, discounts, splits, marking paid, receipts | On the web |
| Stock | `/restaurant/inventory`: stock and value, counts and waste, ingredients, recipes, transfers, history, report | Stock tab: look and record counts or waste |
| Buying | `/restaurant/purchasing`: suppliers, purchase orders, receiving goods | On the web |
| Dispatch | `/restaurant/deliveries`: open deliveries, assigning riders, zones, partners | On the web |
| Rider | `/restaurant/deliveries`: my deliveries, call, map, picked up, delivered | Deliveries tab |
| Payments | `/restaurant/payments`: transactions and refunds, the register, settlements, the Razorpay account | Bills tab (Elite): take a payment or send a link |
| Subscription | `/restaurant/subscription`: the plan, invoices to pay, changing plan | A banner when unpaid or ended |
| Super Admin billing | `/super-admin/billing`: invoices, plans and prices, offers; a restaurant's subscription on its page | Not in the apps |
| Owner and manager | `/restaurant/dashboard`: sales and orders for a day or up to 31 days, by branch | Today tab |
| Owner | `/restaurant/reports` (Elite): sales, dishes, busy times, branches, staff, CSV files. `/restaurant/insights` (Elite Plus): suggestions, forecasts and buying, profitability, customers, the assistant | On the web |
| Super Admin analytics | `/super-admin/analytics`: totals across restaurants, plans, AI use, nightly jobs | Not in the apps |
| Everyone | The bell: new orders, ready food and bill requests | The bell |

Messages Super Admin can reword are at `/super-admin/messages`.

## Forecasts and suggestions locally

Forecasts come from the nightly job in `tools/forecast`, which `docker compose --profile app up` runs at 02:15 India time. To run it now against a local database (it needs about six weeks of a dish's sales, in `item_daily`, for an Elite Plus restaurant):

```sh
set -a; . ./.env; set +a
pip install -r tools/forecast/requirements.txt
PGHOST=localhost python3 tools/forecast/forecast.py
```

The API's summary job fills `item_daily` and `sales_hourly` from orders every minute (`platform.analytics.rollup-ms`). Suggestions are remade at 02:40 India time (`platform.analytics.recommend-cron`) and by **Check again now** on the Insights page.

The assistant answers its set questions without any AI provider. Typed questions need one bean implementing `com.platform.ai.AssistantModel`; read its rules before writing one.

## Monitoring locally

`docker compose --profile app --profile monitoring up` adds Prometheus (http://localhost:9091) and Grafana (http://localhost:3001, dashboard "Restaurant platform") with the same alert rules as production. The API serves its metrics on port 8081 in Compose; on the API's own port `/actuator/prometheus` needs signing in. docs/operations.md explains each figure and alarm.

## Load tests

`perf/` holds Gatling load tests. They need a seeded local stack and take about ten minutes; docs/performance.md has the steps and the latest results.

## Deploying

docs/deployment.md: one-time AWS and GitHub setup, how releases go out, and rolling back.

## Environments

`local`, `dev`, `staging` and `prod` are Spring profiles. Deployed ones log as JSON, require TLS for mail and take every password and key from the secrets manager. Only `local` may use plain HTTP or the local inbox. Put the API behind a proxy that overwrites `X-Forwarded-For`, as `infra/nginx/default.conf` does: attempt limits rely on it.

## Razorpay locally

Payments work without Razorpay: counter payments, the register and refunds of them need nothing. The backend tests run against a stand-in (`FakeRazorpay`) that answers as Razorpay's documented API does, so online payments, webhooks and settlements are tested without network access.

To try the real thing in test mode, set the keys in `.env` (see `.env.example`):

- `RAZORPAY_KEY_ID`, `RAZORPAY_KEY_SECRET` and `RAZORPAY_WEBHOOK_SECRET`: the platform's own test account. Point its webhook at `PUBLIC_ORIGIN/api/v1/webhooks/platform/razorpay` for `order.paid` and `payment.captured`. Razorpay must be able to reach that address; for a laptop, use a tunnel.
- `RAZORPAY_OAUTH_CLIENT_ID` and `RAZORPAY_OAUTH_CLIENT_SECRET`: a partner application on Razorpay's Partner Dashboard, with the redirect URL `PUBLIC_ORIGIN/restaurant/payments/connect`.
- To see the clock at work, shorten `platform.subscription.check-ms` and the settings `subscription.renewal_notice_days` and `subscription.grace_days`.
