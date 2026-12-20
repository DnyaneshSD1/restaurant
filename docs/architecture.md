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
  billing --> restaurant
  billing --> subscription
  billing --> employee
  employee --> authentication
  employee --> notification
  employee --> tenant
  employee --> user
  employee --> restaurant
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
  order --> subscription
  order --> employee
  payment --> billing
  payment --> subscription
  restaurant --> tenant
  restaurant --> subscription
  subscription --> tenant
  superadmin --> subscription
  superadmin --> tenant
  supplier --> inventory
  supplier --> subscription
  table --> restaurant
  table --> subscription
  table --> employee
  tenant --> user
```

Two modules sit on top of the rest: `onboarding` (registering and approving restaurants) and `superadmin` (the portal). Sign-in does not know about jobs: `employee` supplies them through the `StaffExperiences` interface.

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
