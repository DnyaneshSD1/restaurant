#!/bin/sh
# Applies every migration to a throwaway database, then runs db/tests.
# For tests only. Real databases are migrated by Flyway.
set -eu
cd "$(dirname "$0")/.."
export PGHOST="${PGHOST:-localhost}" PGDATABASE=platform PGUSER=platform_owner PGPASSWORD="${OWNER_PASSWORD:?}"
for f in $(ls backend/src/main/resources/db/migration/V*.sql | sort -t V -k 2 -V); do
  psql -q -v ON_ERROR_STOP=1 --single-transaction -f "$f"
  echo "applied $(basename "$f")"
done
if [ -n "${SUPERUSER_PASSWORD:-}" ]; then export PGUSER=postgres PGPASSWORD="$SUPERUSER_PASSWORD"; else export PGUSER=postgres; unset PGPASSWORD; fi
psql -q -v ON_ERROR_STOP=1 -f db/tests/rules_test.sql
