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
  inventory --> menu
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
  restaurant --> tenant
  restaurant --> subscription
  subscription --> tenant
  superadmin --> notification
  superadmin --> subscription
  superadmin --> tenant
  supplier --> inventory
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
- In Phase 4 every plan marks a bill paid only: the money is taken outside the app. Taking payments, refunds and the cash register are Phase 6.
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

Public pages render on the server. Signed-in areas render in the browser and are marked noindex. The brief puts public pages (`/restaurant/:slug`) and portal pages (`/restaurant/orders`) under one prefix, so the portal's page names cannot be used as slugs.
