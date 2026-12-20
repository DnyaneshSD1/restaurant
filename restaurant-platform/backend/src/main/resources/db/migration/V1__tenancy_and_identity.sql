-- Conventions
--   Money is bigint paise. Stock quantities are numeric(14,3) in the base unit.
--   Tenant-owned tables have PRIMARY KEY (tenant_id, id) and composite foreign keys.
--   Times are timestamptz in UTC; the branch timezone is applied for display.

CREATE FUNCTION current_tenant() RETURNS uuid LANGUAGE sql STABLE AS
  $$ SELECT nullif(current_setting('app.tenant_id', true), '')::uuid $$;
CREATE FUNCTION current_app_user() RETURNS uuid LANGUAGE sql STABLE AS
  $$ SELECT nullif(current_setting('app.user_id', true), '')::uuid $$;

-- Public facts only. Contact and verification details live in onboarding_case.
CREATE TABLE tenant (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  slug text NOT NULL UNIQUE CHECK (slug ~ '^[a-z0-9]+(-[a-z0-9]+)*$')
    -- Page names of the restaurant portal, which shares the /restaurant/ prefix.
    CHECK (slug NOT IN ('dashboard','orders','menu','inventory','billing','payments','employees','settings')),
  name text NOT NULL,
  cuisines text[] NOT NULL DEFAULT '{}',
  logo_key text,
  cover_key text,
  status text NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING','ACTIVE','SUSPENDED','CLOSED','REJECTED')),
  created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE user_account (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  phone_e164 text UNIQUE CHECK (phone_e164 ~ '^\+[1-9][0-9]{7,14}$'),
  phone_verified_at timestamptz,
  email text,
  email_verified_at timestamptz,
  full_name text,
  is_platform_admin boolean NOT NULL DEFAULT false,
  theme text NOT NULL DEFAULT 'SYSTEM' CHECK (theme IN ('LIGHT','DARK','SYSTEM')),
  status text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','LOCKED','ERASED')),
  created_at timestamptz NOT NULL DEFAULT now(),
  CHECK (status = 'ERASED' OR phone_e164 IS NOT NULL OR email IS NOT NULL)
);
CREATE UNIQUE INDEX user_account_email ON user_account (lower(email));

CREATE TABLE credential (
  user_id uuid PRIMARY KEY REFERENCES user_account(id),
  password_hash text NOT NULL,
  must_change boolean NOT NULL DEFAULT false,
  changed_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE mfa_factor (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id uuid NOT NULL REFERENCES user_account(id),
  kind text NOT NULL CHECK (kind IN ('TOTP','RECOVERY_CODE')),
  secret_encrypted bytea NOT NULL,
  confirmed_at timestamptz,
  used_at timestamptz
);
CREATE INDEX ON mfa_factor (user_id);
-- One row per device. A refresh token is stored only as a hash and swapped on use.
CREATE TABLE user_session (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id uuid NOT NULL REFERENCES user_account(id),
  refresh_hash bytea NOT NULL UNIQUE,
  previous_refresh_hash bytea,
  device_name text,
  expires_at timestamptz NOT NULL,
  revoked_at timestamptz,
  revoke_reason text,
  created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ON user_session (user_id) WHERE revoked_at IS NULL;
CREATE INDEX ON user_session (previous_refresh_hash);
CREATE TABLE consent_record (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id uuid NOT NULL REFERENCES user_account(id),
  purpose text NOT NULL,
  notice_version text NOT NULL,
  granted boolean NOT NULL,
  recorded_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ON consent_record (user_id, purpose, recorded_at DESC);
CREATE TABLE user_address (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id uuid NOT NULL REFERENCES user_account(id),
  label text, line1 text NOT NULL, line2 text, city text NOT NULL,
  state_code char(2) NOT NULL,
  pin_code char(6) NOT NULL CHECK (pin_code ~ '^[1-9][0-9]{5}$'),
  latitude numeric(9,6), longitude numeric(9,6)
);
CREATE INDEX ON user_address (user_id);

CREATE TABLE onboarding_case (
  id uuid NOT NULL DEFAULT gen_random_uuid(),
  tenant_id uuid NOT NULL REFERENCES tenant(id),
  method text NOT NULL CHECK (method IN ('SELF_SERVICE','SUPER_ADMIN')),
  owner_name text NOT NULL, owner_email text NOT NULL, owner_phone text NOT NULL,
  address jsonb NOT NULL,
  gstin text, fssai_licence text,
  status text NOT NULL DEFAULT 'SUBMITTED' CHECK (status IN ('SUBMITTED','APPROVED','REJECTED')),
  decided_by uuid REFERENCES user_account(id), decided_at timestamptz, reason text,
  PRIMARY KEY (tenant_id, id)
);

-- A GSTIN is issued per state, so it belongs here and not on the restaurant.
CREATE TABLE tax_registration (
  id uuid NOT NULL DEFAULT gen_random_uuid(),
  tenant_id uuid NOT NULL REFERENCES tenant(id),
  legal_name text NOT NULL,
  gstin char(15) CHECK (gstin ~ '^[0-9]{2}[A-Z]{5}[0-9]{4}[A-Z][1-9A-Z]Z[0-9A-Z]$'),
  state_code char(2) NOT NULL,
  scheme text NOT NULL CHECK (scheme IN ('REGULAR','COMPOSITION','UNREGISTERED')),
  PRIMARY KEY (tenant_id, id),
  UNIQUE (gstin),
  CHECK ((scheme = 'UNREGISTERED') = (gstin IS NULL)),
  CHECK (gstin IS NULL OR left(gstin, 2) = state_code)
);

CREATE TABLE branch (
  id uuid NOT NULL DEFAULT gen_random_uuid(),
  tenant_id uuid NOT NULL REFERENCES tenant(id),
  tax_registration_id uuid,
  name text NOT NULL,
  line1 text NOT NULL, line2 text, city text NOT NULL,
  state_code char(2) NOT NULL,
  pin_code char(6) NOT NULL CHECK (pin_code ~ '^[1-9][0-9]{5}$'),
  latitude numeric(9,6), longitude numeric(9,6),
  fssai_licence char(14) CHECK (fssai_licence ~ '^[0-9]{14}$'),
  timezone text NOT NULL DEFAULT 'Asia/Kolkata',
  stock_consume_on text NOT NULL DEFAULT 'ACCEPTED' CHECK (stock_consume_on IN ('ACCEPTED','COMPLETED')),
  status text NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT','OPEN','PAUSED','CLOSED')),
  PRIMARY KEY (tenant_id, id),
  UNIQUE (tenant_id, name),
  FOREIGN KEY (tenant_id, tax_registration_id) REFERENCES tax_registration (tenant_id, id)
);
CREATE TABLE operating_hours (
  tenant_id uuid NOT NULL, branch_id uuid NOT NULL,
  weekday smallint NOT NULL CHECK (weekday BETWEEN 1 AND 7),
  opens time NOT NULL, closes time NOT NULL,
  PRIMARY KEY (tenant_id, branch_id, weekday, opens),
  FOREIGN KEY (tenant_id, branch_id) REFERENCES branch (tenant_id, id)
);

-- What one restaurant knows about one customer. Created on their first order there.
CREATE TABLE customer (
  id uuid NOT NULL DEFAULT gen_random_uuid(),
  tenant_id uuid NOT NULL REFERENCES tenant(id),
  user_id uuid NOT NULL REFERENCES user_account(id),
  display_name text, notes text,
  first_order_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (tenant_id, id),
  UNIQUE (tenant_id, user_id)
);
