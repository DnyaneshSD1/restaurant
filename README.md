# Restaurant platform

Multi-tenant ordering, kitchen, billing, stock, payments, delivery and analytics for restaurants in India. All ten phases are built: the last added what running it for real needs (deployment to AWS with Terraform, a pipeline from staging to approved production, monitoring and alarms, load and security testing, and the runbooks). What still needs people, accounts and approvals before restaurants use it is in [PROJECT_STATUS.md](PROJECT_STATUS.md).

| Folder | What it holds |
|---|---|
| `api/openapi.yaml` | The contract for every phase. Server and clients follow it |
| `backend/` | Spring Boot application and the Flyway migrations |
| `web/` | React website and portals |
| `mobile/` | Flutter customer and staff apps |
| `tokens/` | Colours, sizes and spacing shared by web and mobile |
| `db/tests/` | Business rules tested against PostgreSQL |
| `tools/forecast/` | The nightly forecasting job (Python) |
| `infra/` | Terraform for AWS, PostgreSQL role setup, Kafka topics, nginx, Prometheus and Grafana, ZAP rules |
| `perf/` | Load tests (Gatling) and the data they need |
| `docs/` | [Architecture](docs/architecture.md), [decisions](docs/decisions.md), [events](docs/events.md), [sign-in](docs/sign-in.md), [deployment](docs/deployment.md), [operations and runbooks](docs/operations.md), [security](docs/security.md), [performance](docs/performance.md) |
| `docs/generated/` | [Database diagram](docs/generated/er-diagram.md), [feature matrix](docs/generated/feature-matrix.md), [permissions](docs/generated/permissions.md), [order status](docs/generated/order-status.md) |

Start with [DEVELOPMENT.md](DEVELOPMENT.md). Progress is in [PROJECT_STATUS.md](PROJECT_STATUS.md).
