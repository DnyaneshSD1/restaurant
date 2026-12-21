# Project status

Updated 20 December 2026. A feature is complete only when its backend, frontend, validation, authorization and tests exist.

| Phase | State |
|---|---|
| 1. Architecture and foundation | Complete |
| 2. Sign-in, tenancy and entitlements | Complete |
| 3. Core restaurant operations | Built and tested. Closes when CI passes |
| 4. Kitchen, waiter and live updates | Next |

Phase 3's exit test, "an owner sets up a branch, menu, tables and QR codes, and places a test order", runs as a browser journey against the real API (`web/e2e/restaurant.spec.ts`).

## Phase 3

| Feature | Backend | Web | Apps |
|---|---|---|---|
| Restaurant profile, logo and cover | Done | Done | Not planned |
| Branches, opening hours, GST registrations | Done | Done | Not planned |
| Employees, invitations, roles and permissions | Done | Done | Not planned |
| Menu: categories, sizes, add-ons, combos, happy hours, pictures | Done | Done | Read by staff |
| Stock and price for one branch | Done | Done | Shown to staff |
| Menu import and export (CSV) | Done | Done | Not planned |
| Tables and waiter assignments | Done | Done | Tables; assignments on the web |
| QR codes as a picture or a card to print | Done | Done | Not planned |
| Guests order from a QR code | Done | Done | Phase 7; the QR opens the website |
| Employees take orders, add items, move and cancel them | Done | Done | Done in the staff app |
| Order history | Done | Done | On the web |
| Support tickets | Done | Done | Not planned |
| Audit log, feature overrides for one restaurant | Done | Done | Not planned |

Left for their own phases: delivery orders (5), bills, payments and refunds (6), live updates instead of asking every 5 seconds (4).

## Tests

| Where | Count | What |
|---|---|---|
| Database | 59 | Isolation, order rules, money, stock, erasure |
| Backend | 131 | Over HTTP with real PostgreSQL and Redis, and an in-process Kafka |
| Web | 75 | Screens and client |
| Browser, end to end | 7 journeys at 2 sizes | Real website and API, with accessibility checks |
| Mobile | 51 | Client, session, sign-in and work screens |

## Needed from outside

1. **An SMS provider**, before any guest can order: the menu opens only after a code. `SmsGateway` has only a local version. It needs a registered sender and approved templates.
2. **An email provider** (SMTP settings) and a sending domain.
3. **An S3 bucket** and, ideally, a CDN address for pictures.
4. A chartered accountant's opinion on discovery and GST, and Zomato and Swiggy partner access.

## Known limits and debt

- The staff app's screens are tested against a pretend server. The apps have not run on a phone or emulator yet.
- Pictures are tested with a pretend S3 server, not with a real bucket.
- Super Admin can record access to a restaurant through the API, but there is no screen to look inside one yet, so its button is gone until there is.
- The printed QR card uses the fonts built into PDF, which hold Latin letters only. A restaurant or table name in another script is left off the card.
- A guest's order waits for an employee to confirm it. There is no sound or push message yet; those arrive in Phase 4.
- The orders screen shows up to 100 open orders at once.
- Changed permissions reach a signed-in employee within 10 minutes. Switching someone off works at once.
- Emails are sent right after the change is saved. If the mail server is down the failure is logged and the link must be requested again. Retries arrive in Phase 4.
- Docker images and the full compose setup have not been started by me; the configuration is validated.
- No content security policy on the website yet.
- Password, lockout and privacy rules need a security review before a pilot.
