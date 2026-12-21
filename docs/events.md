# Events and Kafka

Kafka runs from the start. The `outbox_event` table still matters: the business change and its event are saved in one transaction, then the relay sends the row to Kafka. Writing straight to Kafka could lose an event, or announce an order that was never saved.

```mermaid
sequenceDiagram
  participant API
  participant PG as PostgreSQL
  participant Relay
  participant Kafka
  participant Consumer
  API->>PG: save order and outbox row, commit
  Relay->>PG: read unpublished rows in order
  Relay->>Kafka: send, acks=all, idempotent producer
  Relay->>PG: mark as published
  Kafka->>Consumer: deliver, perhaps twice
  Consumer->>PG: insert consumed_event and do the work, one transaction
```

| Topic | Key | Main events | Used by |
|---|---|---|---|
| `tenant.events` | restaurant | TenantActivated, TenantSuspended, AccessChanged | sessions, caches |
| `subscription.events` | restaurant | EntitlementsChanged, GraceStarted | entitlement cache, email |
| `menu.events` | restaurant | MenuChanged, ItemSoldOut | menu cache, partners |
| `order.events` | order | OrderPlaced, OrderItemsAdded, OrderDishChanged, OrderPriorityChanged, then one for each new status: OrderConfirmed, OrderAccepted, OrderPreparing, OrderReady, OrderCompleted | live screens, notices, stock, reports |
| `billing.events` | bill (branch for a bill request) | BillOpened, BillChanged, BillSplit, BillSettled, BillCancelled, BillRequested | till, waiter, reports |
| `payment.events` | bill | PaymentCaptured, RefundSettled | billing, customer |
| `inventory.events` | branch and ingredient | StockLow, BatchExpiring | alerts |
| `delivery.events` | order | DeliveryAssigned, Delivered | customer, orders |
| `integration.events` | order | ExternalOrderReceived | orders |
| `notification.commands` | person | Send | SMS, push, email |

## Rules

- The envelope is the outbox row: `id`, `tenant_id`, `type`, `schema_version`, `correlation_id`, `created_at`, `payload`. Consumers set the tenant from it before touching data.
- Order is kept per key, not across a topic.
- Payloads hold IDs and changed values. No phone numbers, names or addresses. An order event may carry `notice: {template, users, data}`: who is told, as user IDs, and the place and order number for the wording.
- Two consumer groups read `order.events` and `billing.events` today: `live` (to screens, through Redis) and `notices` (in-app notification rows).
- New fields are optional. A breaking change gets a new `schema_version`, and both run until old messages expire.
- A failed message is tried 3 times with growing delays, then goes to `<topic>.dead` and raises an alert.
- If Kafka is down, orders are still saved. Live updates pause, screens refresh from the API every 10 seconds, and the relay catches up later.
