# Project status

Updated 21 December 2026. A feature is complete only when its backend, frontend, validation, authorization and tests exist.

| Phase | State |
|---|---|
| 1. Architecture and foundation | Complete |
| 2. Sign-in, tenancy and entitlements | Complete |
| 3. Core restaurant operations | Complete |
| 4. Kitchen, waiter, billing and live updates | Built and tested. Closes when CI passes |
| 5. Delivery | Next |

Phase 4's exit test, "an order goes from the floor through the kitchen to a paid, printed bill", runs as a browser journey against the real API, Kafka and WebSocket (`web/e2e/trading-day.spec.ts`). The kitchen screen in it is never reloaded.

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
| Database | 78 | Isolation, order rules, money, stock, erasure, bills, invoices, message queue |
| Backend | 160 | Over HTTP with real PostgreSQL and Redis; the live path with an in-process Kafka and a real WebSocket |
| Web | 97 | Screens, the live connection and the client |
| Browser, end to end | 8 journeys at 2 sizes | Real website, API, Kafka and WebSocket, with accessibility checks |
| Mobile | 60 | Client, session, sign-in, work, kitchen and live screens |

## Needed from outside

1. **An SMS provider**, before any guest can order: the menu opens only after a code. `SmsGateway` has only a local version. It needs a registered sender and approved templates.
2. **An email provider** (SMTP settings) and a sending domain.
3. **An S3 bucket** and, ideally, a CDN address for pictures.
4. **A Firebase project** for phone notifications. The apps register devices (`PUT /me/devices`), but nothing is pushed until the project's keys are set; notices appear in the app and on the web meanwhile.
5. A chartered accountant's opinion on discovery and GST, and on the invoice layout. Zomato and Swiggy partner access.

## Known limits and debt

- The staff app's screens are tested against a pretend server. The apps have not run on a phone or emulator yet.
- Pictures are tested with a pretend S3 server, not with a real bucket.
- Super Admin can record access to a restaurant through the API, but there is no screen to look inside one yet.
- The printed QR card uses the fonts built into PDF, which hold Latin letters only. Receipts embed Noto Sans and print ₹ and Latin names; other Indian scripts on receipts need their own Noto fonts.
- A browser plays the kitchen chime only after someone taps "Turn on sound" once on that screen.
- A guest can download their receipt through the API, but the QR page does not link to it yet: an order does not carry its bill's id.
- The orders and kitchen screens show up to 100 open orders at once.
- Changed permissions reach a signed-in employee within 10 minutes; live connections are checked again at the same time. Switching someone off works at once.
- Docker images and the full compose setup have not been started by me; the configuration is validated.
- No content security policy on the website yet.
- Password, lockout and privacy rules need a security review before a pilot.
