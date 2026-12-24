# Project status

Updated 22 December 2026. A feature is complete only when its backend, frontend, validation, authorization and tests exist.

| Phase | State |
|---|---|
| 1. Architecture and foundation | Complete |
| 2. Sign-in, tenancy and entitlements | Complete |
| 3. Core restaurant operations | Complete |
| 4. Kitchen, waiter, billing and live updates | Complete |
| 5. Inventory, purchasing and delivery | Built and tested. Closes when CI passes |
| 6. Subscriptions and payments | Next |

Phase 5's exit test, "stock is bought, used by an order through its recipe, and a phone order is delivered", runs as a browser journey against the real API (`web/e2e/stock-and-delivery.spec.ts`). Phase 4's trading day (`trading-day.spec.ts`) still runs too.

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
- **Customers cannot order delivery yet**; that comes with the customer app in Phase 7.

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
| Database | 95 | Isolation, order rules, money, stock ledger and cost, purchasing, transfers, delivery, bills, invoices, message queue |
| Backend | 180 | Over HTTP with real PostgreSQL and Redis; the live path with an in-process Kafka and a real WebSocket |
| Web | 111 | Screens, the live connection and the client |
| Browser, end to end | 9 journeys at 2 sizes | Real website, API, Kafka and WebSocket, with accessibility checks |
| Mobile | 64 | Client, session, sign-in, work, kitchen, deliveries, stock and live screens |

## Needed from outside

1. **An SMS provider**, before any guest can order: the menu opens only after a code. `SmsGateway` has only a local version. It needs a registered sender and approved templates.
2. **An email provider** (SMTP settings) and a sending domain.
3. **An S3 bucket** and, ideally, a CDN address for pictures.
4. **A Firebase project** for phone notifications. The apps register devices (`PUT /me/devices`), but nothing is pushed until the project's keys are set; notices appear in the app and on the web meanwhile.
5. A chartered accountant's opinion on discovery and GST, the invoice layout, and GST on delivery fees. Zomato and Swiggy partner access.

## Known limits and debt

- The staff app's screens are tested against a pretend server. The apps have not run on a phone or emulator yet.
- Pictures are tested with a pretend S3 server, not with a real bucket.
- Super Admin can record access to a restaurant through the API, but there is no screen to look inside one yet.
- The printed QR card uses the fonts built into PDF, which hold Latin letters only. Receipts embed Noto Sans and print ₹ and Latin names; other Indian scripts on receipts need their own Noto fonts.
- A browser plays the kitchen chime only after someone taps "Turn on sound" once on that screen.
- A guest can download their receipt through the API, but the QR page does not link to it yet: an order does not carry its bill's id.
- The orders and kitchen screens show up to 100 open orders at once; the dispatch board up to 200 deliveries.
- A phone order's delivery address (a name and a phone number typed by staff) stays on the order. It is shown only to the restaurant and the rider, but it is not yet removed after a set time; a retention period needs deciding.
- A combo uses its own recipe; it does not add up the recipes of the dishes in it.
- Changed permissions reach a signed-in employee within 10 minutes; live connections are checked again at the same time. Switching someone off works at once.
- Docker images and the full compose setup have not been started by me; the configuration is validated.
- No content security policy on the website yet.
- Password, lockout and privacy rules need a security review before a pilot.
