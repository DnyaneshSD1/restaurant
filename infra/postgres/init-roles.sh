#!/bin/sh
# Runs once, as the PostgreSQL superuser, before Flyway.
# The postgres image sources this file when its executable bit is missing, so the
# work happens in a subshell that cannot change the image's own shell settings.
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
CREATE ROLE platform_owner LOGIN PASSWORD :'owner';
CREATE ROLE app_user  LOGIN PASSWORD :'app';
CREATE ROLE app_relay LOGIN PASSWORD :'relay';
CREATE ROLE app_admin LOGIN PASSWORD :'admin';
CREATE ROLE app_forecast LOGIN PASSWORD :'forecast';
CREATE DATABASE platform OWNER platform_owner;
REVOKE ALL ON DATABASE platform FROM PUBLIC;
GRANT CONNECT ON DATABASE platform TO app_user, app_relay, app_admin, app_forecast;
SQL
)
