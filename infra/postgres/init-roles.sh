#!/bin/sh
# Creates the database roles and the database, as the PostgreSQL superuser (on Amazon RDS, the master user).
# Safe to run again: missing roles and the database are created, and every role's password is set to the one given,
# so running it after changing a password in the secrets manager puts the new one in force.
# Locally the postgres image runs it once; on AWS it is the db-setup task, run by every deploy before migrations,
# with POSTGRES_USER as the master user and PGHOST, PGPASSWORD and PGSSLMODE pointing at the database.
# The postgres image sources this file when its executable bit is missing, so the work happens in a subshell that
# cannot change the image's own shell settings.
#   platform_owner  owns the tables and runs migrations
#   app_user        web requests; row-level security applies
#   app_relay       publishes the outbox to Kafka; sees the outbox only
#   app_admin       Super Admin API; reads every tenant, always audited
#   app_forecast    the nightly forecasting job; reads daily item sales, writes forecasts
(
set -eu
: "${OWNER_PASSWORD:?}" "${APP_PASSWORD:?}" "${RELAY_PASSWORD:?}" "${ADMIN_PASSWORD:?}" "${FORECAST_PASSWORD:?}"
psql -v ON_ERROR_STOP=1 -U "${POSTGRES_USER:-postgres}" -d postgres \
  -v owner="$OWNER_PASSWORD" -v app="$APP_PASSWORD" -v relay="$RELAY_PASSWORD" -v admin="$ADMIN_PASSWORD" -v forecast="$FORECAST_PASSWORD" <<'SQL'
SELECT format('CREATE ROLE %I', r) FROM unnest(ARRAY['platform_owner', 'app_user', 'app_relay', 'app_admin', 'app_forecast']) AS r
 WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = r) \gexec
ALTER ROLE platform_owner LOGIN PASSWORD :'owner';
ALTER ROLE app_user LOGIN PASSWORD :'app';
ALTER ROLE app_relay LOGIN PASSWORD :'relay';
ALTER ROLE app_admin LOGIN PASSWORD :'admin';
ALTER ROLE app_forecast LOGIN PASSWORD :'forecast';
-- RDS's master user is not a true superuser, so it must belong to a role to create a database that role owns.
GRANT platform_owner TO CURRENT_USER;
SELECT 'CREATE DATABASE platform OWNER platform_owner' WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = 'platform') \gexec
REVOKE ALL ON DATABASE platform FROM PUBLIC;
GRANT CONNECT ON DATABASE platform TO app_user, app_relay, app_admin, app_forecast;
SQL
)
