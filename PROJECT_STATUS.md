# Project status

Updated 26 December 2026. A feature is complete only when its backend, frontend, validation, authorization and tests exist.

| Phase | State |
|---|---|
| 1. Architecture and foundation | Complete |
| 2. Sign-in, tenancy and entitlements | Complete |
| 3. Core restaurant operations | Complete |
| 4. Kitchen, waiter, billing and live updates | Complete |
| 5. Inventory, purchasing and delivery | Complete |
| 6. Subscriptions and payments | Complete |
| 7. Customer experience | Complete, except the store listings, which need your developer accounts |
| 8. Third-party integrations | Complete, with no Zomato or Swiggy adapter until they approve the platform |
| 9. Analytics and AI | Complete. Typed questions wait for an AI provider |
| 10. Production readiness | Built and tested here. Closes when CI passes and the first staging deploy succeeds on your AWS account |

Phase 10's list in the brief: performance testing, security testing, end-to-end testing, deployment, monitoring and documentation. Section 21 adds health checks, readiness and liveness probes, centralised logging, backup and recovery, and a migration strategy.

## Phase 10

| Item | What exists | Checked by |
|---|---|---|
| Deployment | Terraform for AWS (Mumbai): VPC over two or three zones, ALB with WAF and TLS 1.2+, ECS Fargate for the API, website and jobs, RDS PostgreSQL, ElastiCache Redis, MSK Serverless, S3 and CloudFront for media, Secrets Manager, EventBridge Scheduler for forecasts. Staging and production from one stack with two settings files; permissions boundary and role path supported for locked-down accounts | `terraform validate` in CI; a wiring check here. Not yet applied to an AWS account |
| Pipeline | After CI on master: images built once per commit, then staging, then production after approval on GitHub. Database setup and migrations run as one-off tasks before new code starts; ECS rolls back failing releases; smoke test after each deploy; rollback by redeploying an earlier commit. GitHub OIDC, no stored AWS keys | Workflows written; first run needs your AWS account |
| Migrations | `com.platform.Migrate` runs Flyway as its own task; API tasks never hold the owner's password; migrations must stay compatible with the release before | `ProductionReadinessTest`; run here against a fresh and an up-to-date database |
| Health and probes | Liveness (process) and readiness (database and Redis), on a private management port; the load balancer returns 404 for `/actuator` | `ProductionReadinessTest`, deploy smoke test |
| Monitoring | Prometheus metrics: requests with latency buckets, business events, outbox backlog, stuck webhooks, failed notifications, summary and forecast job health, memory and database pool. Prometheus, Grafana dashboard and 12 alert rules locally; CloudWatch dashboard and matching alarms on AWS, by email | `ProductionReadinessTest`; `promtool` in CI |
| Logging | JSON logs (ECS format) with correlation IDs to CloudWatch Logs, retention 14 or 90 days; WAF blocks and load balancer access logs kept; an alarm on bursts of errors | Format checked here |
| Backup and recovery | RDS point-in-time recovery (35 days in production), daily snapshots kept 90 days and copied to Hyderabad, S3 versioning, a runbook for restoring to a moment and for losing the region | Written; the first restore drill is on the launch checklist |
| Performance testing | Gatling lunch-rush scenario with a seed of 20 restaurants and 333,760 past orders; page-speed journey in CI | Dashboard p95 182 ms at expected load and 325 ms at four times, no errors; pages usable in 0.3–0.7 s. docs/performance.md |
| Security testing | Backend security tests (forged and unsigned tokens, headers, CORS, error contents, metrics privacy); database rules; CodeQL, Trivy (dependencies and infrastructure) and an OWASP ZAP baseline in a Security workflow; ECR image scans | `ProductionReadinessTest` and the rules here; the scans run on GitHub |
| End-to-end testing | 14 journeys at desktop and phone size plus the page-speed check, all passing here; every container image built in CI | CI |
| Documentation | Deployment, operations and runbooks for every alarm, security, performance, and this file | |

Decisions in this phase:

- **Terraform on AWS**, as you chose, with **Prometheus locally and CloudWatch on AWS** (one set of alarm rules for both) and **staging deployed automatically, production after approval**.
- **Kafka is MSK Serverless** with IAM sign-in, so there are no brokers to size or patch. The API declares its topics there, because MSK Serverless does not create them.
- **The database setup task runs on every deploy** and is safe to repeat; it also applies changed role passwords from Secrets Manager.
- **Security scans report rather than block** until their first findings are sorted; the tests that block merges are listed in docs/security.md.

Phase 9 had no exit test of its own in the brief. Its requirements were taken from section A (the dashboard) and section 12 (AI): sales and order figures with date and branch filters that respect the plan, business analytics, forecasting, recommendations based on the restaurant's own data with explanations and confidence, the six example questions answered, no data from another restaurant, and no sensitive customer or payment data sent to an AI provider. They are covered in `analytics/AnalyticsTest`, `ai/InsightsTest`, `superadmin/SuperAdminTest`, the Python job's tests (one against PostgreSQL) and the browser journey `insights.spec.ts`.

## Phase 9

| Feature | Backend | Web | Apps |
|---|---|---|---|
| Dashboard: sales, net sales, bills settled, orders by state, average order, comparison with the period before, hourly or daily chart, best sellers, payments taken | Done, live, up to 31 days | Done, with date and branch filters | Today at one branch |
| Dashboard widgets by plan: low stock (Pro), branches and employee activity (Elite) | Done | Done, says which plan | Low stock |
| Summary tables kept up to date every minute, late changes corrected | Done | Shows "figures up to" | Not planned |
| Reports: sales by hour, day, week or month; dishes; busy days and hours; branches; staff; CSV for each | Done, up to a year (staff 93 days) | Done | Not planned |
| Forecasts per dish and branch for the next seven days, with a range, an explanation and how sure, shown only when better than "same day last week" | Nightly Python job | Done | Not planned |
| What to have in stock tomorrow, from the forecasts and what each plate really used | Done | Done | Not planned |
| Suggestions: raise a price, promote, slow sellers, combos, staffing, wastage, buying less, tomorrow's buying; each with its figures and a confidence | Done, nightly and on request | Done, with done and dismiss | Not planned |
| Profitability per dish after ingredients | Done | Done | Not planned |
| Customer ordering patterns, in totals | Done | Done | Not planned |
| Assistant: the six example questions answered from the restaurant's figures, with sources | Done | Done | Not planned |
| Assistant: typed questions | Ready for a model; refused until one is connected | Says so | Not planned |
| Super Admin analytics: totals across restaurants, plans, AI use, nightly job health | Done | Done | Not planned |

Decisions in this phase:

- **No AI model is connected**, as you chose. The six questions from the brief are answered by the platform itself, from the same tenant-scoped reads a model would get, so owners get answers now. Typed questions return a clear "not connected yet". When a provider is chosen (Claude on Amazon Bedrock in Mumbai or Hyderabad keeps data in India), one class implementing `AssistantModel` is added; the tools, monthly allowance (300 typed questions on Elite Plus), logging and tests are already in place.
- **Suggestions come from fixed rules, not a language model**, so each one can show the figures and the rule behind it. Its confidence grows with the days and plates that back it. A dismissed suggestion stays quiet for 30 days; one that stops being true disappears at the next refresh.
- **Forecasts are made by a small Python job** (weekday-seasonal smoothing), tested each night on the last 14 open days against "same day last week"; a forecast that does not beat that rule is not shown. It needs about six weeks of a dish's sales. The job logs in as its own database role, which reads only daily dish totals of Elite Plus restaurants and writes forecasts.
- **Dish cost is what the stock ledger says each plate used**, at the price paid, so variants, add-ons and price changes count. Dishes without recipes show "cost not known" rather than a guess.
- **The dashboard reads live orders; reports read summary tables** that trail by about a minute and say how current they are. Sales are what customers were charged on orders that still stand (GST and delivery included); net sales are items less discounts.
- **Super Admin sees totals only**: no restaurant's name, dishes or customers appear in platform analytics.

## Phase 8

| Feature | Backend | Web | Apps |
|---|---|---|---|
| Typing in an order from Zomato, Swiggy or another app's tablet: once per order ID, no GST, paid, collected by the app's rider | Done | Done | Shown by app and order ID |
| Connecting a branch to Zomato, Swiggy or a middleware | Waits for approval: no adapter yet | Done, says so | Not planned |
| Matching the app's items to dishes and sizes | Done | Done | Not planned |
| Receiving an app's orders: signed, kept once, retried until items are matched, staff told | Done, through an adapter | Shown in history | Shown |
| Telling the app an order's status and a dish sold out or back, in order, retried | Done, through an adapter | Shown in history | Not planned |
| Connection history | Done | Done | Not planned |
| Super Admin: which restaurants asked for which app, and who uses Borzo | Done | Done | Not planned |
| Borzo: connecting the restaurant's own account | Done | Done | Not planned |
| Borzo: quote and book a rider for a paid order, cancel it | Done | Done | Not planned |
| Borzo: courier, tracking page, and the order moved by Borzo's signed callbacks | Done | Done | Not planned |

Decisions in this phase:

- **No Zomato or Swiggy adapter yet**, as you chose. Their POS APIs are given only to approved partners and their documents are not public, so writing one now would be guessing. The framework, connections, menu matching and logs are ready; an adapter is added when an app approves the platform and shares its documents. UrbanPiper's public POS API was the other option (decision 10's fallback) and remains available if approval is slow.
- **Orders from an app are typed in meanwhile**, on every plan, because it is order entry rather than a connection. They are takeaways collected by the app's rider, carry no GST (the app pays it under section 9(5)) and count as paid, so they get no bill here.
- **Borzo was chosen as the first rider service** because its API is publicly documented. Each restaurant uses its own Borzo account, as with Razorpay (decision 2).
- **Borzo riders carry only paid orders.** Cash collected by a Borzo rider would be paid out by Borzo later and need matching; that is left for when someone needs it.
- **The person who books is the pickup contact**: branches have no phone number of their own, so the rider calls the person who booked.
- **The Borzo partner on the dispatch list cannot be assigned by hand**, so Borzo always knows about a Borzo delivery.

## Phase 7

Phase 7's exit test was "the customer app is in both stores; QR scan to placed order takes under a minute". The second half runs in the browser journey `customer.spec.ts`, which times a new guest from opening the table code to a placed order, including the code sent to their phone: about 5 to 9 seconds here, and the test fails above a minute. The first half needs Apple and Google developer accounts and signing keys, which only the business can create (see "Needed from outside"). The apps are built and tested, and the store configuration is in place, but they have not been submitted.

## Phase 7

| Feature | Backend | Web | Apps |
|---|---|---|---|
| A restaurant's own page: branches, menu, rating and reviews, rendered on the server | Done | Done | Done |
| Ordering from the restaurant's link: pick-up, or delivery where the plan and a zone allow | Done | Done | Done |
| Ordering from the table code, phone verified before the menu | Done (Phase 3) | Done | Done: camera scan, or the code typed |
| Saved addresses, used at checkout | Done | Done | Done |
| Following an order: steps, expected time, rider, what is paid | Done | Done, live | Done, live |
| Cancelling while the restaurant has not confirmed | Done | Done | Done |
| Paying online, on Elite, into the restaurant's Razorpay | Done | Done | Opens Razorpay's page |
| Receipt for a settled bill | Done | Done | On the website |
| Order history across restaurants | Done | Done | Done |
| Reviews of finished orders, shown on the restaurant's page | Done | Done | Done |
| Discovery: search by name, cuisine, city, distance | Done, switched off | Done, switched off | Not planned until it is on |
| Links that open the customer app | Configured | Published once store details are set | Configured |

Decisions in this phase:

- **Online payment uses Razorpay's hosted page** (a payment link on the restaurant's account) rather than Checkout in the page. It reuses the path already proved for staff links: one signed event settles it, and no key of the restaurant's is needed in the browser. The customer comes back to the order page, which shows paid only once Razorpay's event arrives.
- **A customer paying online opens the bill themselves.** If staff have not billed the order, the system opens a bill for it, with no member as its author. If staff are already billing it together with other orders, the customer is told to pay at the counter.
- **Table orders are paid at the counter or by a staff link**, because a table's bill usually covers several orders and people.
- **A restaurant's page is public; the phone is asked for at checkout.** Table codes still ask first (decision 6).
- **Every portal page name is reserved as a slug**, so a restaurant's page can never be hidden by one. A restaurant already holding such a slug would get "-restaurant" added; none should exist yet.
- **Public pages are cached by shared caches only**, for a minute; browsers check each time.
- **The customer app opens Razorpay in the browser**, with no payment library inside the app.
- **Reviews cannot be edited or deleted by the restaurant.** Hiding one (status HIDDEN) is possible in the database and removes it from the page and the rating; there is no screen for it yet.

## Phase 6

| Feature | Backend | Web | Apps |
|---|---|---|---|
| Plans and prices per branch, monthly or yearly | Done | Done | Not planned |
| Trials, changes during a trial free and immediate | Done | Done | Not planned |
| Upgrades once paid, credit for unused days by the day | Done | Done | Not planned |
| Downgrades and a change to monthly at the renewal | Done | Done | Not planned |
| Renewal invoice a week ahead, grace, expiry, paying after expiry | Done | Done | Banner |
| Branches opened mid-term charged for the rest of it | Done | Shown on the invoice | Not planned |
| Subscription invoices: numbered, 18% GST split by state, PDF | Done | Done | Not planned |
| Paying in Razorpay Checkout, confirmed at once and by webhook | Done | Done | Not planned |
| Offers: a percentage off one invoice | Done | Super Admin | Not planned |
| Super Admin: invoices, recording bank transfers, voiding, plans and prices, changing a subscription by hand | Done | Done | Not planned |
| Connecting the restaurant's own Razorpay account | Done | Done | Not planned |
| Payments at the counter: cash, UPI to the restaurant's code, card machine; part payments | Done | Done | Bills tab |
| Payment links, confirmed by Razorpay's signed event | Done | Done | Bills tab |
| Refunds, online and at the counter, with credit notes | Done | Done | Not planned |
| Transaction history | Done | Done | Not planned |
| The cash register: open, count and close | Done | Done | Not planned |
| Reconciliation with Razorpay's settlements, line by line | Done | Done | Not planned |
| Customers paying online themselves | Done in Phase 7 | Done in Phase 7 | Done in Phase 7 |

Decisions in this phase:

- **Upgrades start once paid.** The credit is worked out from the day of the quote, so an unpaid upgrade invoice is voided after two days.
- **Automatic renewal is not built.** It needs a Razorpay mandate (UPI Autopay or card recurring). Renewals are invoiced a week ahead and paid from the invoice; the contract accepts only `autoRenew: false`.
- **The first branch is in the price.** A term is always charged for at least one branch, so a restaurant's first branch never gets a mid-term charge.
- **A changed plan or branch count replaces the open renewal invoice** rather than adding a second one.
- **On Elite the till records how a bill was paid** and no longer offers "Mark as paid". A bill with payments cannot be discounted, split or cancelled until they are refunded; a paid bill is reversed by refunding its payments, each with a credit note.
- **Refunds of counter payments are recorded, not made**: cash comes out of the register, and a card or UPI refund is done on the machine or app.
- **Reconciliation only reports.** Lines that do not match are listed; nothing is corrected automatically.
- **Settlements are shown only to people who work at every branch**, because a settlement covers the whole account.
- **Without Razorpay keys, nothing pretends.** No platform account: invoices are paid by bank transfer and Super Admin records them. No partner application: connecting is shown as not available yet.

## Phase 5

| Feature | Backend | Web | Apps |
|---|---|---|---|
| Ingredients counted in grams, millilitres or pieces; typed in kg, litres or dozens | Done | Done | Shown |
| Recipes per dish, and per size where it differs | Done | Done | On the web |
| Stock taken when the kitchen accepts an order (or on completion), returned or recorded as waste on cancellation | Done | Shown in history | Shown |
| Counts and waste with a reason, kept in the audit log | Done | Done | Stock tab |
| Stock value at average cost | Done | Done | Shown |
| Reorder levels and a low-stock notice | Done | Done | Shown |
| Batches with use-by dates, listed as they near the date | Done | Done | Not planned |
| Transfers between branches | Done | Done | On the web |
| Period report: opening, received, used, wasted, closing, with values | Done | Done | Not planned |
| Suppliers, purchase orders, receiving goods into stock | Done | Done | On the web |
| Delivery zones by PIN code, with fee, minimum order and time | Done | Done | On the web |
| Phone orders for delivery, fee on the bill | Done | Done | On the web |
| Delivery partners: own riders or an outside service | Done | Done | On the web |
| Assigning, picked up, delivered; the rider is told | Done | Done | Deliveries tab, with call and map |

Decisions in this phase:

- **Stock follows the order in the order's own transaction**, not through Kafka, so the two never disagree. Events only tell people.
- **The delivery fee is charged without GST** until the CA says otherwise. It is a separate line on the bill and the receipt, so changing this later is small.
- **Zones are by PIN code.** Zones by distance need the guest's map position, which comes with the customer app in Phase 7.
- **Batches are not drawn down one by one.** A batch is listed near its date while the branch still holds some of that ingredient.
- **Managers may mark deliveries picked up and delivered**, for outside services moved by hand (V14 adds this to the Manager role).
- Customers order delivery from Phase 7.

## Phase 4

## Phase 4

| Feature | Backend | Web | Apps |
|---|---|---|---|
| Kitchen display: new, cooking, ready; rush first, then oldest; late after 20 minutes | Done | Done, with a chime | Kitchen tab |
| Dishes marked started and done; the last one makes the order ready | Done | Done | Done |
| Rush orders | Done | Done | Shown |
| Waiter floor: tables, own tables first, food ready to serve, find a dish | Done | Done | Done |
| Ask the till for the bill | Done | Done | Done |
| Live updates over WebSocket, with polling when disconnected | Done | Done | Done |
| In-app notices: new guest order, food ready, bill requested | Done | The bell | The bell |
| Bills for a table or an order; merge (Pro) | Done | Done | On the web |
| Discounts with a reason, split equally or by dishes (Pro) | Done | Done | On the web |
| Mark a bill paid, invoice numbers without gaps, financial year | Done | Done | On the web |
| Cancel a bill; a paid one gets a credit note | Done | Done | On the web |
| 80 mm receipt PDF, for the till and for the guest | Done | Print button | Not planned |
| Today's takings, orders and best sellers | Done | Overview | Not planned |
| Super Admin rewords notification messages | Done | Messages | Not planned |
| Failed emails and invitation texts retried, sealed while waiting | Done | Not needed | Not needed |

Decisions in this phase:

- **Taking payments, refunds and the cash register are Phase 6**, as the contract says. Until then every plan marks a bill paid, and the money is taken outside the app.
- **On Basic a bill holds one order.** Joining several orders on one bill counts as a merge, which is Pro with splitting.
- **Kitchen stations are left for later.** Every kitchen screen shows every dish of its branch.
- **No automatic service charge.** The bill has a `charges` field for it, always zero for now.

## Tests

| Where | Count | What |
|---|---|---|
| Database | 167 | Isolation, order rules, money, stock ledger and cost, purchasing, transfers, delivery, bills, invoices, payments and links, refunds, the register, subscription invoices, Razorpay tokens, message queue, saved addresses, order history, reviews, reserved slugs, delivery-app orders and connections, Borzo accounts and bookings, summaries, forecasts and the forecast job's role, suggestions, assistant records, monitoring figures |
| Backend | 245 | Over HTTP with real PostgreSQL and Redis; the live path with an in-process Kafka and a real WebSocket; Razorpay and Borzo through stand-in servers; delivery apps through a test-only adapter; the assistant's model path through a stand-in; production readiness (tokens, headers, metrics, migrations) |
| Web | 171 | Screens, charts, the live connection, the client, server reads and app-link files |
| Browser, end to end | 14 journeys at 2 sizes, and page speed | Real website, API, Kafka and WebSocket, with accessibility checks; the QR journey and core pages are timed |
| Load test | 13 targets | Gatling against a seeded local stack, on demand (docs/performance.md) |
| Forecast job | 10 | The model, the backtest and the job against PostgreSQL |
| Mobile | 84 | Client, session, sign-in, work, today, kitchen, deliveries, stock, bills, live and customer screens, with large text in both themes |

## Needed from outside

1. **An SMS provider**, before any guest can order: the menu opens only after a code. `SmsGateway` has only a local version. It needs a registered sender and approved templates.
2. **An email provider** (SMTP settings, for example Amazon SES) and a verified sending domain.
3. **An AWS account** (or one each for staging and production) with a Route 53 zone for the domain, a Terraform state bucket, and the GitHub settings in docs/deployment.md. The S3 bucket and CDN for pictures come with it.
4. **A Firebase project** for phone notifications. The apps register devices (`PUT /me/devices`), but nothing is pushed until the project's keys are set; notices appear in the app and on the web meanwhile.
5. A chartered accountant's opinion on discovery and GST, the invoice layout, GST on delivery fees, the SAC code and wording of subscription invoices (997331 for now), and the treatment of delivery-app orders (no GST charged by the restaurant, section 9(5)).
6. **The platform's own Razorpay account**, for subscription payments: its key, secret and a webhook to `/api/v1/webhooks/platform/razorpay`. Until then invoices are paid by bank transfer.
7. **Razorpay partner registration** (a Technology Partner application), so restaurants can connect their own accounts. Once it exists, check in Razorpay's test mode that a partner token may create the per-restaurant webhook (`POST /v2/accounts/{id}/webhooks`); the documentation implies it, and the app says so plainly if it cannot.
8. **The platform's GSTIN, legal name and address** for subscription invoices.
9. **An Apple Developer account and a Google Play developer account**, with the app names, icons, privacy details and screenshots the stores ask for. Then an Android upload key, the Play app signing fingerprint (`ANDROID_APP_CERT_SHA256`) and the Apple team ID (`APPLE_APP_ID`), and the website's final address for app links.
10. **Zomato and Swiggy approval as integration partners**, and their API documents. An adapter is written for each once they arrive. Alternatively, an UrbanPiper agreement, whose API is public.
11. **A Borzo business account** in Borzo's test environment, to watch the first real quote, booking and callbacks before restaurants use it live.
12. **A choice of AI provider** for typed questions, with an account in an Indian region (for example Amazon Bedrock in ap-south-1), so an `AssistantModel` can be added.

## Known limits and debt

- The apps' screens are tested against a pretend server. Neither app has run on a phone or emulator yet, so the camera scanner and app links are untested on a device.
- Pictures are tested with a pretend S3 server, not with a real bucket.
- Super Admin can record access to a restaurant through the API, but there is no screen to look inside one yet.
- The printed QR card uses the fonts built into PDF, which hold Latin letters only. Receipts embed Noto Sans and print ₹ and Latin names; other Indian scripts on receipts need their own Noto fonts.
- A browser plays the kitchen chime only after someone taps "Turn on sound" once on that screen.
- The order page links the receipt once the bill is settled. The customer app does not show it, because the receipt needs a signed-in browser.
- The orders and kitchen screens show up to 100 open orders at once; the dispatch board up to 200 deliveries.
- A phone order's delivery address (a name and a phone number typed by staff) stays on the order. It is shown only to the restaurant and the rider, but it is not yet removed after a set time; a retention period needs deciding.
- A combo uses its own recipe; it does not add up the recipes of the dishes in it.
- Changed permissions reach a signed-in employee within 10 minutes; live connections are checked again at the same time. Switching someone off works at once.
- Docker images and the full compose setup have not been started by me (no Docker here); the configuration is validated and CI now builds every image.
- The Terraform has not been applied to an AWS account. It was written without Terraform's own tools here: syntax and wiring were checked, and CI runs `terraform validate`. Expect the first staging apply to need small fixes, and run `terraform fmt` once (docs/deployment.md, step 9).
- The Security workflow (CodeQL, Trivy, ZAP) and the deploy workflows have not run yet; they need GitHub and, for deploys, your AWS account.
- Load and page-speed numbers come from one 2-vCPU machine running everything; repeat the load test against staging before launch.
- No content security policy on the website yet. When one is added it must allow Razorpay Checkout (`checkout.razorpay.com`).
- Razorpay has been reached only through the stand-in, which follows its documented API. The first run against Razorpay's test mode should be watched.
- Customer online payment has run only against the Razorpay stand-in. The first payment in Razorpay's test mode should be watched, including the return to the order page.
- On iOS, the staff app needs `APP_BUNDLE_ID` set in `Local.xcconfig`; there is no separate Xcode scheme for it.
- There is no screen for hiding a review; it can be done in the database.
- Discovery is off, as agreed. Distance search uses a branch's map position, which no screen sets yet.
- Borzo has been reached only through the stand-in, built from its public documentation. Its documentation does not say whether one callback address serves a whole account; the app assumes it does.
- A Borzo rider cannot collect cash here, and Borzo's charges are recorded per booking but not yet matched against Borzo's invoices.
- Delivery-app orders are priced from the restaurant's own menu; the app's own price and commission are not recorded, so reports show menu prices for them.
- Proration counts whole days left and ignores the hours, in the restaurant's favour.
- Password, lockout and privacy rules need a security review before a pilot; docs/security.md lists what needs a person.
- Forecasts need about six weeks of a dish's sales, and suggestions at least two weeks; a new restaurant sees none at first, and the screens say so.
- The forecast job runs once a night in its own container; if it fails, the last forecasts stay and Super Admin analytics shows the failure. It has run only here and in CI.
- Item revenue in reports is before order-level discounts, which are not split across dishes. Sales come from orders, so a discount given on the bill shows only in the dashboard's "Paid" figure, not in sales or reports.
- The heatmap of busy hours is read by mouse or as a table; it has no arrow-key reading of its own.
- Customer patterns count only orders tied to a customer account; walk-ins appear as a total.

## Launch checklist

In order; each needs you or someone with access.

1. Fill in `staging.tfvars` and `prod.tfvars`, create the state bucket and run `envs/shared` (docs/deployment.md, steps 1 to 4).
2. Push to master and watch the first staging deploy; fill in the integrations secret (email first).
3. Create the first Super Admin on staging and run the browser journeys against it by hand once.
4. Repeat the load test against staging (docs/performance.md).
5. Restore staging from a snapshot and time it (docs/operations.md, Practise once a quarter).
6. Sort the first CodeQL, Trivy and ZAP findings; book an external penetration test (docs/security.md).
7. Subscribe the on-call people to the alarm emails, and walk through one runbook on staging.
8. Get the outside items above that the launch needs: SMS provider, Razorpay accounts, GST details, CA opinion, store listings.
9. Approve the first production deploy on GitHub.
