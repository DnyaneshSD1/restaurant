#!/bin/sh
# Creates the first Super Admin. Run by an operator with the owner password.
#   OWNER_PASSWORD=... sh tools/create-platform-admin.sh person@example.com "Full Name"
# No password is set here: the person uses "Forgot password" and then must turn on MFA.
set -eu
[ $# -eq 2 ] || { echo "usage: $0 email name" >&2; exit 2; }
PGPASSWORD="${OWNER_PASSWORD:?}" psql -h "${PGHOST:-localhost}" -U platform_owner -d platform -v ON_ERROR_STOP=1 -v email="$1" -v name="$2" <<'SQL'
INSERT INTO user_account (email, email_verified_at, full_name, is_platform_admin) VALUES (lower(:'email'), now(), :'name', true);
SQL
