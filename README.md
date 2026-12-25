# Restaurant platform

Multi-tenant ordering, kitchen, billing and stock for restaurants in India. Phase 9 of 10: analytics and AI (a filtered dashboard, reports with CSV, nightly dish forecasts, explainable suggestions and an assistant that answers from the restaurant's own figures), on top of delivery apps and rider services, the customer experience, subscriptions and payments, stock, purchasing, delivery, the kitchen display, waiter floor, billing, live updates, menu, tables, QR codes and orders.

| Folder | What it holds |
|---|---|
| `api/openapi.yaml` | The contract for every phase. Server and clients follow it |
| `backend/` | Spring Boot application and the Flyway migrations |
| `web/` | React website and portals |
| `mobile/` | Flutter customer and staff apps |
| `tokens/` | Colours, sizes and spacing shared by web and mobile |
| `db/tests/` | Business rules tested against PostgreSQL |
| `docs/` | [Architecture](docs/architecture.md), [decisions](docs/decisions.md), [events](docs/events.md), [sign-in](docs/sign-in.md) |
| `docs/generated/` | [Database diagram](docs/generated/er-diagram.md), [feature matrix](docs/generated/feature-matrix.md), [permissions](docs/generated/permissions.md), [order status](docs/generated/order-status.md) |

Start with [DEVELOPMENT.md](DEVELOPMENT.md). Progress is in [PROJECT_STATUS.md](PROJECT_STATUS.md).
