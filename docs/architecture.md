# Architecture

One Spring Boot application with strict module walls, PostgreSQL as the source of truth, and Kafka for events between modules.

```mermaid
flowchart TB
  subgraph Clients
    C[Customer app and web] & W[Waiter app] & K[Kitchen display] & P[Restaurant portal] & S[Super Admin portal]
  end
  Clients -->|HTTPS, WebSocket| G[Access checks: tenant, permission, branch, subscription, plan]
  G --> M[Modules in one Spring Boot application]
  M -->|change + outbox row, one transaction| DB[(PostgreSQL)]
  M --> R[(Redis: codes, cache, locks)]
  M --> O[(Object storage)]
  DB -->|unpublished rows, in order| L[Outbox relay]
  L --> Q{{Kafka}}
  Q --> N[Notifications and live updates] & A[Summary tables] & I[Stock deduction] & X[Partner adapters]
  X --> E[Razorpay, Zomato, Swiggy, SMS, push]
```

## Modules

Arrows mean "may call". The build fails on any other dependency (`ModularityTest`). Everything may use `common`.

```mermaid
flowchart LR
  storefront --> restaurant
  storefront --> menu
  storefront --> subscription
  ai --> analytics
  ai --> subscription
  analytics --> subscription
  authentication --> user
  authentication --> notification
  billing --> order
  billing --> table
  billing --> restaurant
  billing --> subscription
  billing --> employee
  employee --> authentication
  employee --> notification
  employee --> tenant
  employee --> user
  employee --> restaurant
  employee --> subscription
  integration --> order
  integration --> menu
  integration --> subscription
  integration --> employee
  inventory --> menu
  inventory --> order
  inventory --> employee
  inventory --> restaurant
  inventory --> subscription
  kitchen --> order
  kitchen --> menu
  kitchen --> subscription
  logistics --> order
  logistics --> restaurant
  logistics --> subscription
  logistics --> employee
  menu --> restaurant
  menu --> subscription
  notification --> user
  onboarding --> authentication
  onboarding --> employee
  onboarding --> notification
  onboarding --> restaurant
  onboarding --> subscription
  onboarding --> tenant
  onboarding --> user
  order --> menu
  order --> table
  order --> restaurant
  order --> subscription
  order --> employee
  payment --> billing
  payment --> subscription
  payment --> employee
  restaurant --> tenant
  restaurant --> subscription
  subscription --> tenant
  subscription --> notification
  superadmin --> notification
  superadmin --> subscription
  superadmin --> tenant
  supplier --> inventory
  supplier --> employee
  supplier --> restaurant
  supplier --> subscription
  table --> menu
  table --> restaurant
  table --> subscription
  table --> employee
  table --> tenant
  tenant --> user
```

Two modules sit on top of the rest: `onboarding` (registering and approving restaurants) and `superadmin` (the portal). Sign-in does not know about jobs: `employee` supplies them through the `StaffExperiences` interface.

`table` asks "are orders still open at this table?" through its own `OpenOrders` interface, which `order` answers, so neither needs to know how the other stores its data.

`order` publishes two interfaces that other modules implement, so it never depends on them. `OrderHooks` runs inside an order's own transaction at each move: `inventory` takes and returns stock, and `logistics` checks that only the assigned rider moves a delivery and stamps its times. `DeliveryDesk` is answered by `logistics`: the zone, fee and minimum for a PIN code, and the delivery details an order shows. Other modules read orders only through `OrderFacts` and `BillableOrders`.

The kitchen display lives in `order` for now (`KitchenController`), because a ticket is an order seen by the cook. The empty `kitchen` module is kept for kitchen stations, which come later.

## Live updates and notices

```mermaid
flowchart LR
  API -->|same transaction| Outbox[(outbox_event)]
  Outbox --> Relay --> K[Kafka: order.events, billing.events]
  K -->|group live| Hub[EventConsumers]
  K -->|group notices| Notices
  Hub -->|Redis channel live| S1[API server 1] & S2[API server 2]
  S1 & S2 -->|WebSocket /api/v1/live| Screens[Kitchen, floor, till, guest]
  Notices -->|in-app rows| PG[(notification)]
  Notices -->|push to the person| S1
```

- A screen first asks `POST /api/v1/live/tickets` for a ticket that works once, within 30 seconds, and opens `wss://…/api/v1/live?ticket=…`. The session cookie or token never goes into a URL.
- Messages only say what changed (`type`, `event`, `orderId` or `billId`, `branchId`, `status`). Screens then ask the API again, so every rule and permission still applies.
- Who hears a message is decided on the server: staff at that restaurant and branch with the right permission, and the guest whose order it is.
- The server pings every 15 seconds, closes each connection after 10 minutes (code 4000) to check the session again, and at once when the session ends (4401). Clients reconnect with a growing delay. While disconnected, screens ask every few seconds; while connected, once a minute as a safety net.
- Each Kafka message is handled once per consumer group (`consumed_event`), so a repeated message makes no second notice.
- Who is told is worked out when the event is saved, in the order module: a guest's new order goes to the waiters of that table, or else to everyone at the branch who may confirm orders; ready food goes to the person who took the order and the table's waiters; a bill request goes to the till.

## Bills

- A bill holds orders of one table visit, or one takeaway or delivery order. On Basic a bill holds one order; joining several is Pro (`billing.split`), as is splitting.
- A discount is taken before tax and shared across dishes by value, with leftover paise going to the largest shares. GST is then worked out once per rate, with CGST and SGST always equal, and the total is rounded to the rupee.
- Marking a bill paid issues the invoice. Numbers have no gaps: one series per GST registration, financial year and kind (`INV2627-1` tax invoice, `BOS2627-1` bill of supply on the composition scheme, `RCT2627-1` receipt when unregistered), taken under a row lock.
- A paid bill is never changed. Cancelling it issues a full credit note (`CN2627-1`) and the orders are owed again.
- Basic and Pro mark a bill paid; the money is taken outside the app (decision 5). From Elite the till records how each part was paid, and the bill settles itself once its payments cover it.
- The receipt is an 80 mm PDF with an embedded Noto Sans font, so ₹ and Indian names print.

## Messages that must arrive

Emails and invitation texts are sent at once. If sending fails, the message is sealed (AES-GCM, a key derived from `DATA_KEY`) and queued; `MessageSender` tries again after 30 seconds, doubling each time, up to 6 tries. Once sent or given up, the address and the sealed copy are deleted. Sign-in codes are never queued: a late code is useless.

## Reading and writing data

The menu editor uses JPA: it loads and saves whole objects with version checks, which is what JPA is good at. Orders, tables, employees and sign-in use plain SQL through `JdbcClient`, because they depend on locks, counters and conditional updates that are clearer when written out. Both run in the same transaction and under the same row-level security. Flyway alone changes the tables.

## How an order is made

1. The client sends dishes, sizes and quantities. Any price it sends is ignored.
2. `Pricing` reads the branch's menu as it is at that moment: branch price, happy hour, serving times and stock.
3. GST follows the branch's registration: charged on a regular one, never on composition or unregistered. It is worked out once per rate, and the two halves (CGST and SGST) are always equal.
4. An `Idempotency-Key` makes a repeat safe. Copies that arrive together wait for each other and get the same order.
5. The order, its number and its event are saved in one transaction.
6. Each later move is checked three times: the permission and branch in the API, the version the person was looking at, and the allowed moves in a database trigger.

Anyone may also read their own orders at other restaurants, so **every query on orders must name the tenant** as well as rely on row-level security. A test covers an employee who eats elsewhere.

## Pictures

An upload is decoded, turned upright, made smaller and saved again as new pixels, so hidden data such as a photo's location is gone and a file that only pretends to be a picture is refused. The database keeps the key; the files are public under unguessable names.

## Keeping restaurants apart

1. The restaurant comes from the verified token. `TenantTransactions` is the only way into restaurant data.
2. PostgreSQL row-level security filters every table that has a `tenant_id`. A test fails if a new table lacks it.
3. Composite foreign keys stop a row from pointing at another restaurant's branch, item or role.

| Database user | Used by | Can do |
|---|---|---|
| `platform_owner` | Flyway only | Own and change tables |
| `app_user` | Web requests | One restaurant at a time. Cannot change its own plan or status, or edit history |
| `app_relay` | Outbox relay | Read and mark the outbox, nothing else |
| `app_admin` | Super Admin API and subscription billing | Read all restaurants except secrets; change platform records |

## Web rendering

Public pages render on the server. Signed-in areas render in the browser and are marked noindex. The brief puts public pages (`/restaurant/:slug`) and portal pages (`/restaurant/orders`) under one prefix, so the portal's page names cannot be used as slugs: the database refuses every one of them, and a static portal page always wins over a slug. `/r/:slug` is a short form for printed codes.

A server-rendered page reads only public API data, without the visitor's cookies, so it never holds anyone's personal data. It carries a canonical address, Open Graph tags and a schema.org `Restaurant` description. Public pages and menus may be kept for a minute by a shared cache such as a CDN (`s-maxage`), but browsers check each time, so a customer sees their own review or a sold-out dish at once.

## Customers

- **Two ways in** (decision 1): the code on a table (`/q/{id}`, dine-in, phone verified before the menu, decision 6) and the restaurant's own link (`/restaurant/{slug}`, pick-up or delivery). The menu on a restaurant's page is public; the phone is verified at checkout.
- **Discovery** (`/restaurants`, `GET /public/restaurants`) is built and switched off by the `discovery` feature flag until the CA's opinion. While off, the API answers 404, the page says how to order instead, and the sitemap lists no restaurants.
- **A customer's history crosses restaurants.** Customers are kept per restaurant, so the history comes from one SECURITY DEFINER function that reads only the caller's own rows (`my_orders`). Tracking an order and reviewing it first find its restaurant the same way (`resolve_my_order`), then work inside that restaurant only.
- **Reviews**: one per finished order, by its own customer, at most 1,000 characters, 1 to 5 stars. The database checks all of it; restaurants cannot edit or delete one. Only the first name is shown.
- **Saved addresses** belong to the person, not to a restaurant, and row-level security keeps each person to their own. A delivery order copies the address it uses, with a name and number for the door.
- **The customer app** (`lib/main_customer.dart`) scans the table code with the camera or takes the code typed, opens restaurant links, and follows orders. Table codes and restaurant links open the app once the website publishes `/.well-known/assetlinks.json` and `/.well-known/apple-app-site-association`; both answer 404 until the store signing details are set (`ANDROID_APP_CERT_SHA256`, `APPLE_APP_ID`). Android builds two apps from one project with flavours (`customer`, `staff`); iOS takes its bundle ID from `ios/Flutter/App.xcconfig`.

## Stock

- Every change is a row in `stock_movement`, which nothing can change or delete; a mistake is put right with another movement. A trigger keeps `stock_balance` and its average cost; the app role may change only the reorder level.
- Stock coming in (a receipt, a transfer arriving) carries its cost per base unit, and the average is weighted by what was held. Stock going out records the average at that moment, so reports value it without guessing. Stock below zero has no value; a sale is never blocked by a late entry.
- An order takes ingredients when the kitchen accepts it, or when it is completed if the branch chooses that (`stock_consume_on`). The size's own recipe is used if it has one, otherwise the dish's. A cancelled order gives them back; if it was already being cooked, the same amount is then recorded as waste. Each step is keyed on the order line, so a repeat changes nothing. This happens in the order's transaction, not through Kafka, so stock and status never disagree.
- Without the `inventory.stock` feature nothing is taken, and nothing is given back that was never taken.
- Falling to the reorder level raises one `StockLow` event on `inventory.events`, which becomes a notice for everyone at that branch who may see stock. It is raised again only after stock has risen above the level.
- Purchase orders are written in the supplier's units (kg at ₹320 a kg) and stored in base units. Once sent, their lines are fixed. Each receipt line becomes a batch, with its use-by date, at the order's price. More than was ordered needs `inventory.adjust` as well, and the approver's name is kept. The database refuses goods on a draft or cancelled order and any unapproved excess.
- Transfers leave at once with the sending branch's average cost and arrive when the other branch says so; a cancelled transfer returns at the same cost.

## Delivery

- A delivery order is taken by staff with an address typed in. The branch's active zone that lists the PIN code sets the fee, the minimum order and the promised time; the cheapest wins if two match. Zones by distance need the guest's map position and wait for the customer app.
- The fee is charged on the bill after tax (`charges`), rounded with the rest, and shared across split bills. Whether GST applies to it is a question for the CA.
- A partner is either an employee whose role may deliver, or an outside service moved by hand. Only the assigned rider, or someone who runs dispatch, may mark an order picked up or delivered.
- The rider is told when an order is assigned and when it is ready. Screens that do not need the address see only the area: city and PIN code.
- A delivered order stays on the rider's list until its bill is paid; a paid one is completed at the door.

## Subscriptions

- Plans, prices and features are rows. Code asks for a feature, never a plan. A price is added with a start date and never edited, so every invoice can be explained later.
- The price is per open branch (decision 3); a term is always charged for at least one.
- A trial ends like a term. Changes during it are free and immediate.
- **Upgrade**, or a year instead of a month: an invoice is issued and the change happens only once it is paid. The unused part of the current term is credited by whole days. The quote holds for two days.
- **Downgrade**, or a month instead of a year: chosen for the next term. Nothing changes until the renewal, and nothing is deleted.
- **Renewal**: the invoice for the next term is issued a week before the term ends (`subscription.renewal_notice_days`) and emailed to the owner. Paid early, the term rolls over on time. Unpaid at the end, the restaurant gets a grace period (`subscription.grace_days`, 7), then expires: new orders stop, open orders and bills can be finished, everything can be read, and paying starts a fresh term from that day.
- **A branch opened mid-term** is charged for the rest of the term, and for the next term too if that is already paid. Closing one replaces the open renewal with one for fewer branches; nothing is refunded.
- **Offers** take a percentage off one invoice, once per restaurant. One chosen with a downgrade waits for the renewal.
- **Automatic renewal is not built.** It needs a Razorpay mandate (UPI Autopay or card recurring); the field is in the contract and only false is accepted.
- **Paying**: the platform's own Razorpay account. The browser opens Razorpay Checkout; its signed answer is checked at once, and the signed webhook does the same later. Either may come first, twice, or alone: an invoice is marked paid once, and a payment that does not match the invoice's total is not taken as payment. Without the platform's keys, invoices are paid by bank transfer and Super Admin records them.
- **Invoices** are numbered PL2627-1, PL2627-2 and so on through India's financial year, with no gaps. GST is 18%, split CGST and SGST in the platform's state and IGST elsewhere; the SAC code and wording are for the CA to confirm. A paid or void invoice never changes.
- Everything here writes through the platform connection. Restaurant requests may read their subscription but never write it.
- One clock, on every node, every five minutes: each subscription is claimed with `SKIP LOCKED`, so two nodes never handle one twice.

## Delivery apps and rider services

- **Delivery apps** (Zomato, Swiggy, or a middleware that relays them) are reached only through an adapter, one per app, behind one interface (`DeliveryPlatform`). An adapter is written only from an app's officially authorised API, once the app has approved the platform. **No adapter is installed today**: Zomato and Swiggy give their POS API only to approved partners, and the decision for Phase 8 was to build the framework and wait rather than go through a middleware.
- **A connection** is per branch and app. It waits for approval (`AWAITING_APPROVAL`) until the app's adapter exists and the app issues a secret for it; only then can it be active. Nothing is queued or sent for a connection that is not active, so the restaurant works the same when an app is unavailable.
- **Orders from an app**, typed in from the app's tablet or brought by an adapter, go through one path (`PartnerOrders`): a takeaway collected by the app's rider, with no GST (the app pays it as an e-commerce operator, section 9(5)), counted as paid, and kept once per app by the app's own order ID (`orders.source` and `external_ref` are unique together). They get no bill here, and the kitchen calls them by the app and its order ID.
- **Inbound events** are checked by the adapter, stored once by the app's event ID (`provider_event`), and applied. An order whose items are not all matched to the menu (`provider_item_mapping`) waits and is retried for about ten minutes, and the people who manage connections are told, so matching the items in time still brings the order in.
- **Outbound**: an order's new status, and a dish sold out or back at the branch, are queued (`provider_task`) in the same transaction as the change, sent in order per connection, and retried with a growing wait. A refusal that will not change is closed and logged, and what comes after still goes. Every exchange is written to `provider_sync_log`, which the restaurant reads as the connection's history.
- **Borzo** (third-party riders) is reached through its public Business API 1.8 for India, on **the restaurant's own Borzo account** (the token and callback key are sealed with the data key; Super Admin cannot read them). From the dispatch board: a quote (`calculate-order`), then a booking (`create-order`) for a paid order only, since these riders do not collect cash here. The delivery is marked as being booked before Borzo is asked, so a second click cannot book a second rider. Borzo's callbacks, signed with the account's callback key (HMAC-SHA256 hex in `X-DV-Signature`) and kept once by the hash of the body, move the order: picked up becomes out for delivery, the customer's stop finished becomes delivered, and a cancellation by Borzo frees the order for another rider and tells dispatch.

## Analytics and AI

- **Two read paths.** The dashboard reads live orders (at most 31 days), so a sale shows at once. Reports and insights read summary tables, `sales_hourly` (by India hour and branch) and `item_daily` (by dish, branch and India day), which a job in the API (`Rollups`) keeps up to date every minute: it asks the database which restaurant days had orders change since its last mark (`rollup_days_changed`, which shows days, never orders) and works each day out again from scratch. Late changes, such as a cancellation or stock used when a dish is cooked, therefore correct the figures. It is safe to run twice or on several servers.
- **Dish cost** in `item_daily` comes from the stock ledger: what each plate's `CONSUME` rows used, less `REVERSE`, at the cost stock had then. `costed_quantity` says how many plates that covers, so a margin is shown only where it is known.
- **Forecasts** are made by a Python job (`tools/forecast`) once a night, as the database role `app_forecast`, which can read `item_daily` and write `forecast` only for restaurants whose plan includes forecasting (row-level security through `forecast_tenants()`), and nothing else. It tests each dish's model on the last 14 open days against "same day last week"; the generated `forecast.is_shown` keeps a forecast that did worse off every screen.
- **Suggestions** (`Recommender`) are fixed rules over the last four weeks of the restaurant's own summaries, orders and stock ledger, run nightly per restaurant and on request. Each carries its evidence and the rule in words. One open suggestion per finding (`dedupe_key`); dismissed ones stay quiet for 30 days.
- **The assistant** reads only through `Toolbox`, whose methods run inside the asking restaurant's transaction and return totals. Set questions are worked out from those reads by the platform. A model, when one is installed (`AssistantModel`), gets the same reads as tools, is called outside any database transaction, counts against the plan's monthly allowance, and never sees customer names, phone numbers, addresses or payment details. Every question and answer is kept in `ai_message`, which the restaurant cannot change.
- **Super Admin analytics** add up the summary tables across restaurants and show no restaurant by name.

## Running in production

- **Shape on AWS** (Mumbai): an Application Load Balancer behind AWS WAF sends `/api/*` to the API and everything else to the website's server, both on ECS Fargate in private subnets. PostgreSQL (RDS), Redis (ElastiCache) and Kafka (MSK Serverless) sit in subnets with no route out. Terraform in `infra/terraform`; docs/deployment.md has the details.
- **Releases**: images are built once per commit. Each deploy runs database setup and then migrations (`com.platform.Migrate`) as one-off tasks with the new image, before the new API tasks start; API tasks have Flyway off and never hold the owner's password. Migrations only add, so the release before keeps working during the switch and a rollback is just deploying the earlier commit.
- **Health**: liveness is the process; readiness needs the database and Redis, not Kafka (the outbox holds events). Health and metrics are served on a separate management port (8081) that only health checks and the metrics collector reach.
- **Metrics**: Micrometer, read as Prometheus locally and sent to CloudWatch on AWS by a collector beside each API task. Besides requests, memory and the database pool, the API reports business events as they are published and, from `platform_health()` (counts and ages only, across restaurants), the outbox backlog, stuck webhooks, failed notifications and the summary and forecast jobs' health. The same alarm rules exist for both; docs/operations.md is the runbook.
- **Kafka on MSK Serverless** signs in with the task's IAM role (`aws` Spring profile) and does not create topics on demand, so the API declares its topics at start-up there.

## Payments

- **Each restaurant's own Razorpay account** (decision 2), connected through Razorpay's partner sign-in. The platform never holds a restaurant's money or its Razorpay password. It keeps the tokens Razorpay issues, sealed with the data key; Super Admin's database role cannot read them. Tokens are refreshed every night, well inside their 90 days.
- On connecting, a webhook is created on the restaurant's account, pointing at its own address (`/webhooks/razorpay/{publicId}`) and signed with a secret made for it. An event is checked against that restaurant's secret, so one restaurant's address and secret can never touch another's payments.
- **Counter payments** (cash into the register, a card machine, the restaurant's own UPI code) are recorded at once. Cash needs an open register.
- **Payment links** go through Razorpay. The link's row is saved before Razorpay is asked, and it holds its share of the bill, so cash taken meanwhile can never overpay it. It counts only when Razorpay's signed `payment_link.paid` event arrives.
- **Repeats are harmless.** Every payment and refund has a request key. Every webhook is stored once by Razorpay's event ID. An event that cannot be applied yet, such as a refund's result before our record of it, waits and is retried for ten minutes.
- **Refunds** never exceed what was paid, which the database guards. An online refund settles when Razorpay says so; a refund on a settled bill gets a credit note in the GST registration's series. If Razorpay's answer is lost, the refund waits, and its event, which carries our ID in its notes, settles it.
- A bill with payments no longer changes: no discount, split or cancellation until they are refunded.
- **The register**: one open at a time per branch. At closing, the database works out the cash expected (float, plus cash taken, less cash refunded); a difference needs a note.
- **Reconciliation**: every morning, the last three days of Razorpay's settlements are fetched for each connected account and matched line by line with payments and refunds here. A line that does not match, or that was never recorded here, is listed for someone to look at. Nothing is changed automatically.
- **Customers pay online themselves** for their own pick-up and delivery orders, on Elite with the restaurant's Razorpay connected. `POST /orders/{id}/checkout` opens a bill for the order if staff have not (made by the system, `created_by` empty), holds a pending payment for what is left, and makes a Razorpay payment link on the restaurant's account that returns the customer to the order page. Asking again within 25 minutes, or with the same request key, gives the same Razorpay page. Coming back changes nothing; the payment counts only when the signed `payment_link.paid` event arrives, exactly as for staff links. Table orders are paid at the counter or by a link from staff.
- Card and UPI details are typed only into Razorpay's own pages. Tokens, keys and secrets are never logged.
