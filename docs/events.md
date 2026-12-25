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
| `subscription.events` | restaurant | EntitlementsChanged, whenever the plan, its features or the subscription's status change | screens re-read the plan |
| `menu.events` | restaurant | MenuChanged, ItemSoldOut | menu cache, partners |
| `order.events` | order | OrderPlaced, OrderItemsAdded, OrderDishChanged, OrderPriorityChanged, OrderDeliveryAssigned, OrderDeliveryCancelled (Borzo cancelled the rider, with a notice for dispatch), then one for each new status: OrderConfirmed, OrderAccepted, OrderPreparing, OrderReady, OrderCompleted | live screens, notices, stock, reports |
| `billing.events` | bill (branch for a bill request) | BillOpened, BillChanged, BillSplit, BillSettled, BillCancelled, BillRequested; PaymentStarted (also when a customer starts paying online), PaymentCaptured (with a notice when a link or a customer's online payment is paid), PaymentFailed, RefundSettled, RefundFailed (with a notice) | till, waiter, payments, reports |
| `inventory.events` | ingredient | StockLow, with a notice for the branch's stock keepers | notices |
| `delivery.events` | order | DeliveryAssigned, Delivered | customer, orders |
| `integration.events` | order (connection when unmatched) | ExternalOrderReceived; ExternalOrderUnmapped, with a notice for the people who manage connections | orders, notices |
| `notification.commands` | person | Send | SMS, push, email |

## Rules

- The envelope is the outbox row: `id`, `tenant_id`, `type`, `schema_version`, `correlation_id`, `created_at`, `payload`. Consumers set the tenant from it before touching data.
- Order is kept per key, not across a topic.
- Payloads hold IDs and changed values. No phone numbers, names or addresses. An order event may carry `notice: {template, users, data}`: who is told, as user IDs, and the place and order number for the wording.
- Two consumer groups read `order.events` and `billing.events` today: `live` (to screens, through Redis) and `notices` (in-app notification rows), which also reads `inventory.events` and `integration.events`.
- New fields are optional. A breaking change gets a new `schema_version`, and both run until old messages expire.
- A failed message is tried 3 times with growing delays, then goes to `<topic>.dead` and raises an alert.
- Payments are not applied through Kafka either: a payment, the bill it settles and its invoice commit together, and Razorpay's own events arrive by signed webhook (see architecture.md).
- Stock is not moved by events: it follows the order in the same transaction (see architecture.md). Events only tell people.
- If Kafka is down, orders are still saved. Live updates pause, screens refresh from the API every 10 seconds, and the relay catches up later.
