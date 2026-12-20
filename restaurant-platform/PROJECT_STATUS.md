# Project status

Updated 20 December 2026. A feature is complete only when its backend, frontend, validation, authorization and tests exist.

| Phase | State |
|---|---|
| 1. Architecture and foundation | Complete. CI passed |
| 2. Sign-in, tenancy and entitlements | Built and tested. Closes when CI passes |
| 3. Core restaurant operations | Next |

## Phase 2

| Feature | Backend | Web | Apps |
|---|---|---|---|
| Sign-in by code, email, staff password and invitation | Done | Done | Code and staff password |
| Two-step sign-in and recovery codes | Done | Done | Sign-in only; set up on the web |
| Sessions: refresh, sign out, end other devices | Done | Done | Refresh and sign out |
| Password reset | Done | Done | On the web |
| Consent, data export, erasure | Done | Done | On the web |
| Registration and approval | Done | Done | Not planned |
| Super Admin: restaurants, status, access, audit, settings, flags | Done | Done | Not planned |
| Feature overrides for one restaurant | Done | **No screen yet** | Not planned |
| Restaurant audit log | Done | **No screen yet** | Not planned |
| Plan and permission checks on every endpoint | Done | Locked features shown | Arrives with the features |
| Trial, grace period and expiry | Done | Shown to the owner | Not planned |
| Outbox relay to Kafka | Done | Not needed | Not needed |

## Tests

| Where | Count | What |
|---|---|---|
| Database | 50 | Isolation, order rules, money, stock, erasure |
| Backend | 84 | Over HTTP with real PostgreSQL, Redis and Kafka |
| Web | 48 | Screens and client |
| Browser, end to end | 5 journeys at 2 sizes | Real website and API, with accessibility checks |
| Mobile | 38 | Client, session and screens |

## Needed from outside

1. **An SMS provider.** None is connected: `SmsGateway` has only a local version, so codes cannot be sent in production. It needs a registered sender and approved templates.
2. **An email provider** (SMTP settings) and a sending domain.
3. A chartered accountant's opinion on discovery and GST, and Zomato and Swiggy partner access.

## Next: Phase 3

Branches, tax registrations and the setup wizard; employees and invitations; menu; tables and QR codes; orders. JPA arrives here: Phase 2 is mostly single statements and row locks, which plain SQL states more clearly.

## Known limits and debt

- Opening a restaurant as Super Admin records the reason and the end time. There are no restaurant screens to open yet, so it gives no view of data until Phase 3.
- Emails are sent right after the change is saved. If the mail server is down the failure is logged and the link must be requested again. Retries arrive with the notification module in Phase 4.
- Super Admin cannot yet list or cancel open invitations.
- Docker images and the full compose setup have not been started by me; the configuration is validated.
- No content security policy on the website yet.
- The apps have not run on a phone or emulator yet.
- Password, lockout and privacy rules need a security review before a pilot.
