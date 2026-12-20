# Project status

Updated 20 December 2026. A feature is complete only when its backend, frontend, validation, authorization and tests exist. By that rule no product feature is complete yet.

## Phase 1: architecture and foundation

| Item | State |
|---|---|
| Architecture, decisions, events and sign-in documents | Done |
| Database: 10 migrations, row-level security, reference data | Done. Tested on PostgreSQL 16 |
| API contract for all phases | Done. Linted, and its permissions and features match the database |
| Design tokens, kitchen ticket, table tile | Done. Both themes pass contrast checks |
| Website skeleton with server rendering | Done. Type-checked, tested, built and served |
| Docker Compose | Configuration validated. **Containers not started yet** |
| Backend skeleton | First CI run failed on one naming error, now fixed. **Waiting for the next run**, which also runs its tests for the first time |
| Flutter skeleton | First CI run failed on a deprecated import, now moved to `material_ui`. **Waiting for the next run** |
| CI pipeline | First run: web passed; database, backend and mobile failed. Fixes written, waiting for the next run |

## Do first

1. Push the fixes and let CI run again. Phase 1 closes when all four jobs pass.
2. Ask a chartered accountant about discovery and GST (decision 1).
3. Apply for Zomato and Swiggy partner access, and register SMS sender IDs and templates. Both take time we do not control.

## Next: Phase 2

Sign-in, memberships and roles, restaurant onboarding, Super Admin, entitlement checks, audit log, consent and erasure, and the outbox relay to Kafka.

## Known limits and debt

- Spring Boot 4.2.0 and Spring Modulith 2.2.0 are pinned from release notes. CI will show if a starter name needs a fix.
- The Maven wrapper is missing; run `mvn wrapper:wrapper` once.
- The local S3 image is a stand-in for development only.
- No content security policy on the website yet. It comes with sign-in in Phase 2.
- `psql` applies migrations in the rule tests; Flyway applies them everywhere else.
- Five features have no endpoint of their own in the contract (alerts, inventory reports and analytics, profitability, customer insights). Their endpoints are designed at the start of their phases.
- Tax rates, invoice layout and data-protection handling need professional review before a pilot.
