# Operations

How to watch the platform, what each alarm means, and what to do. The alarms are the same in CloudWatch (production and staging, `infra/terraform/modules/monitoring`) and Prometheus (local, `infra/monitoring/alerts.yml`).

## Where to look

| What | Production and staging | Locally |
|---|---|---|
| Dashboard | CloudWatch dashboard `platform-<env>` | Grafana at http://localhost:3001 ("Restaurant platform"), after `docker compose --profile app --profile monitoring up` |
| Logs | CloudWatch Logs `/platform/<env>/api`, `/web`, `/jobs` (JSON, one line per event, with `correlationId`) | `docker compose logs api` |
| One request | Search the API log for the `correlationId` from the error the person saw (every error response carries it) | Same |
| Metrics | CloudWatch namespace `RestaurantPlatform`, plus `AWS/ApplicationELB`, `AWS/ECS`, `AWS/RDS`, `AWS/ElastiCache` | Prometheus at http://localhost:9091 |
| Blocked traffic | `aws-waf-logs-platform-<env>`, and the WAF console's sampled requests | nginx's 429s |
| Slow queries | RDS Performance Insights; statements over 500 ms are in the PostgreSQL log | `pg_stat_statements` |

Logs never contain passwords, tokens, card details or one-time codes; personal data in messages is sealed in the database.

## Figures the API reports

| Metric | Meaning |
|---|---|
| `http_server_requests_seconds` | Every request by endpoint and status, with latency buckets at 100, 250, 500 ms, 1 and 2 s |
| `platform_events_published_total{type}` | Business activity as it happens: `OrderPlaced`, `OrderCompleted`, `PaymentCaptured`, `PaymentFailed`, `BillSettled` and so on |
| `platform_outbox_waiting`, `platform_outbox_oldest_seconds` | Events saved but not yet in Kafka |
| `platform_webhooks_stuck` | Payment or delivery webhooks received over 5 minutes ago and not processed |
| `platform_notifications_failed_hour` | Emails and texts that failed in the last hour |
| `platform_provider_tasks_stuck` | Delivery-app work waiting over 15 minutes |
| `platform_rollup_lag_seconds` | How far reports trail live orders (-1: not run yet) |
| `platform_forecast_ok_hours`, `platform_forecast_last_failed` | The nightly forecast job's health |
| `hikaricp_connections_*`, `jvm_*` | Database pool and memory |

## Alarms and what to do

### api-down
No healthy API (or website) task behind the load balancer, or no figures from the API for 10 minutes.
1. ECS console, cluster `platform-<env>`, service `api`: are tasks starting and stopping? Open a stopped task's "Stopped reason".
2. `OutOfMemoryError` or exit code 137: memory. Raise `api.memory` in the tfvars, or look for a runaway query in Performance Insights.
3. Failing health checks: the readiness check needs the database and Redis. Check the `db-*` and `redis-memory` alarms and RDS events.
4. Right after a deploy: ECS rolls back by itself when new tasks keep failing. If it did, the old release is serving; read the new tasks' logs before trying again.

### api-errors
More than 2% of API requests fail with a server error, or over 50 errors in the log in 5 minutes.
1. In the API log, filter `{ $.log.level = "ERROR" }` and group by `message`: one cause usually dominates.
2. A payment or delivery provider failing shows its name in the message; the platform keeps working without it, and the provider's own status page says more.
3. Started with a release: roll back (docs/deployment.md, Rolling back).

### slow-responses (api-slow, dashboard target)
1 request in 20 takes over a second, or the dashboard over 500 ms, or requests wait for a database connection.
1. CloudWatch dashboard: is CPU high on API tasks (scaling should follow) or on RDS?
2. RDS Performance Insights, Top SQL: a new slow statement usually means a missing index; add it in a migration (`CREATE INDEX CONCURRENTLY` cannot run inside Flyway's transaction, so for large tables add it by hand first, then a migration with `IF NOT EXISTS`).
3. `database-pool-waiting`: tasks × pool is too small for the load, or something holds connections. Raise `db_pool` only if RDS has room.

### outbox-backlog
Events have waited over 5 minutes to reach Kafka. Orders are safe (each is saved with its event), but live screens, kitchen tickets and notifications are behind.
1. API log: `Outbox` warnings name the Kafka error.
2. MSK console: the cluster's status, and the IAM policy on the API's role if errors say "not authorized".
3. When Kafka is back the relay sends everything in order, by itself.

### webhooks-stuck
Webhooks are saved but not processed, so payments may not show as paid.
1. API log for `webhook` errors; most often a restaurant's Razorpay account was disconnected or its secret changed.
2. They are retried; once the cause is fixed they clear.

### summaries-behind
Reports trail live orders by over 10 minutes. The dashboard is live and unaffected.
1. API log: `Summary for one restaurant day failed` names the failure; the job retries that day each minute.
2. After a large import, catching up can take a few minutes. It is safe to wait.

### forecast-job (forecast-failed, forecast-stale)
The nightly forecast run failed or has not succeeded for 30 hours. Restaurants keep the last forecasts.
1. Logs `/platform/<env>/jobs`, stream prefix `jobs/forecast`.
2. Run it again now: `aws ecs run-task --cluster platform-<env> --task-definition platform-<env>-forecast --launch-type FARGATE --network-configuration ...` (the same network settings as the deploy workflow uses).

### notifications-failing
Over 20 emails or texts failed in an hour. Check the SMTP settings in `platform-<env>/integrations` and the provider's sending limits (SES starts in a sandbox that only sends to verified addresses).

### memory-high (api-cpu, api-memory, web-memory)
Tasks stay above 85% after scaling. Raise the maximum task count or the task size in the tfvars.

### database (db-cpu, db-storage, db-connections, redis-memory)
- CPU: see slow-responses.
- Storage: RDS grows storage by itself up to five times its size; this alarm means it is close to that limit. Raise `db_storage_gb`.
- Connections: too many tasks × pool. Lower `db_pool` or raise the instance class.
- Redis memory: Redis holds only rate-limit counters and ended sessions, which expire. A full Redis means something writes far too much; restart is safe (people stay signed in; a few rate limits reset).

## Backups and recovery

| Data | How it is kept | How to get it back |
|---|---|---|
| PostgreSQL | RDS point-in-time recovery (production: any second in the last 35 days), daily AWS Backup snapshots kept 90 days and copied to Hyderabad | See below |
| Menu photos and logos | S3 with versioning; replaced or deleted files are kept 30 days | Restore the earlier version in the S3 console |
| Redis | Nothing to keep: counters and ended sessions | A new cluster starts empty; people stay signed in |
| Kafka | Every event is first saved in PostgreSQL (the outbox) | Recovering PostgreSQL recovers the events |
| Secrets | Secrets Manager, recoverable for 30 days after deletion | `aws secretsmanager restore-secret` |
| Infrastructure | Terraform state in a versioned S3 bucket | `terraform apply` recreates anything missing |

**Restoring the database to a moment** (for example, just before a bad data change):
1. RDS console, the instance, Actions, "Restore to point in time": choose the time, name the new instance `platform-<env>-restored`, same subnet group, security group and parameter group.
2. Check the restored data (connect through the RDS query editor or a bastion).
3. To switch over: set the API's `DB_URL` to the new address (in Terraform, import the restored instance or rename it to the original identifier after renaming the old one), deploy, then keep the old instance stopped for a few days before deleting it.

**Losing the region**: restore the latest Hyderabad snapshot copy into a new environment there (`region = "ap-south-2"` in a copy of the tfvars), point DNS at it, and fill in the integrations secret again. Expect up to a day of data loss (the copy is daily) and a few hours of work.

**Practise once a quarter**: restore staging from production's latest snapshot, run the browser tests against it, and record how long it took. The first practice before launch is in PROJECT_STATUS.md's checklist.

## Rotating secrets

- RDS's master password is rotated by RDS itself.
- Database role passwords: change the value in `platform-<env>/platform`, run **Deploy** (database setup sets the new password), and the API picks it up on its new tasks. Old tasks keep their open connections until they are replaced, which the same deploy does.
- `JWT_SECRET`: changing it signs everyone out. `DATA_KEY`: never change it in place: it seals stored personal data. Rotating it needs a re-encryption migration.
