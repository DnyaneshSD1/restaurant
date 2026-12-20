CREATE TABLE plan (
  code text PRIMARY KEY, name text NOT NULL, rank smallint NOT NULL UNIQUE,
  is_public boolean NOT NULL DEFAULT true
);
-- Price for EACH active branch (decision 3). New prices are new rows.
CREATE TABLE plan_price (
  plan_code text NOT NULL REFERENCES plan(code),
  cycle text NOT NULL CHECK (cycle IN ('MONTHLY','ANNUAL')),
  per_branch_paise bigint NOT NULL CHECK (per_branch_paise >= 0),
  valid_from date NOT NULL,
  PRIMARY KEY (plan_code, cycle, valid_from)
);
CREATE TABLE feature (
  code text PRIMARY KEY, name text NOT NULL, area text NOT NULL,
  is_metered boolean NOT NULL DEFAULT false
);
-- monthly_limit NULL means unlimited. No row means not included.
CREATE TABLE plan_feature (
  plan_code text NOT NULL REFERENCES plan(code),
  feature_code text NOT NULL REFERENCES feature(code),
  monthly_limit integer CHECK (monthly_limit > 0),
  PRIMARY KEY (plan_code, feature_code)
);
CREATE TABLE platform_setting (
  key text PRIMARY KEY, value jsonb NOT NULL, description text NOT NULL
);
CREATE TABLE subscription (
  id uuid NOT NULL DEFAULT gen_random_uuid(),
  tenant_id uuid NOT NULL REFERENCES tenant(id),
  plan_code text NOT NULL REFERENCES plan(code),
  next_plan_code text REFERENCES plan(code),
  cycle text NOT NULL CHECK (cycle IN ('MONTHLY','ANNUAL')),
  status text NOT NULL CHECK (status IN ('TRIAL','ACTIVE','GRACE','EXPIRED','CANCELLED')),
  period_start timestamptz NOT NULL, period_end timestamptz NOT NULL,
  grace_until timestamptz,
  auto_renew boolean NOT NULL DEFAULT false,
  gateway_subscription_ref text,
  PRIMARY KEY (tenant_id, id),
  CHECK (period_end > period_start),
  CHECK (status <> 'GRACE' OR grace_until IS NOT NULL)
);
CREATE UNIQUE INDEX one_live_subscription ON subscription (tenant_id) WHERE status <> 'CANCELLED';
CREATE INDEX subscription_due ON subscription (period_end) WHERE status IN ('TRIAL','ACTIVE','GRACE');
-- The branches being paid for. Count of live rows x plan price = the charge.
CREATE TABLE subscription_branch (
  tenant_id uuid NOT NULL, subscription_id uuid NOT NULL, branch_id uuid NOT NULL,
  added_at timestamptz NOT NULL DEFAULT now(), removed_at timestamptz,
  PRIMARY KEY (tenant_id, subscription_id, branch_id, added_at),
  FOREIGN KEY (tenant_id, subscription_id) REFERENCES subscription (tenant_id, id),
  FOREIGN KEY (tenant_id, branch_id) REFERENCES branch (tenant_id, id)
);
CREATE UNIQUE INDEX branch_billed_once ON subscription_branch (tenant_id, branch_id) WHERE removed_at IS NULL;
CREATE TABLE entitlement_override (
  id uuid NOT NULL DEFAULT gen_random_uuid(),
  tenant_id uuid NOT NULL REFERENCES tenant(id),
  feature_code text NOT NULL REFERENCES feature(code),
  granted boolean NOT NULL, monthly_limit integer,
  reason text NOT NULL, created_by uuid NOT NULL REFERENCES user_account(id),
  expires_at timestamptz,
  PRIMARY KEY (tenant_id, id),
  UNIQUE (tenant_id, feature_code)
);
CREATE TABLE usage_counter (
  tenant_id uuid NOT NULL REFERENCES tenant(id),
  feature_code text NOT NULL REFERENCES feature(code),
  month date NOT NULL CHECK (extract(day FROM month) = 1),
  used integer NOT NULL DEFAULT 0 CHECK (used >= 0),
  PRIMARY KEY (tenant_id, feature_code, month)
);
CREATE TABLE platform_invoice (
  id uuid NOT NULL DEFAULT gen_random_uuid(),
  tenant_id uuid NOT NULL REFERENCES tenant(id),
  subscription_id uuid NOT NULL,
  number text NOT NULL UNIQUE CHECK (length(number) <= 16),
  branch_count integer NOT NULL CHECK (branch_count > 0),
  subtotal_paise bigint NOT NULL, credit_paise bigint NOT NULL DEFAULT 0, tax_paise bigint NOT NULL,
  total_paise bigint GENERATED ALWAYS AS (subtotal_paise - credit_paise + tax_paise) STORED,
  status text NOT NULL CHECK (status IN ('OPEN','PAID','VOID')),
  issued_at timestamptz NOT NULL DEFAULT now(), paid_at timestamptz, pdf_key text,
  PRIMARY KEY (tenant_id, id),
  FOREIGN KEY (tenant_id, subscription_id) REFERENCES subscription (tenant_id, id)
);

-- The one answer to "may this restaurant use this feature?"
CREATE VIEW tenant_entitlement WITH (security_invoker = true) AS
SELECT s.tenant_id, f.code AS feature_code, s.status AS subscription_status,
       CASE WHEN o.id IS NOT NULL THEN o.granted ELSE pf.plan_code IS NOT NULL END AS included,
       CASE WHEN o.id IS NOT NULL THEN o.monthly_limit ELSE pf.monthly_limit END AS monthly_limit,
       (SELECT p2.code FROM plan_feature x JOIN plan p2 ON p2.code = x.plan_code
         WHERE x.feature_code = f.code ORDER BY p2.rank LIMIT 1) AS lowest_plan
FROM subscription s CROSS JOIN feature f
LEFT JOIN plan_feature pf ON pf.plan_code = s.plan_code AND pf.feature_code = f.code
LEFT JOIN entitlement_override o ON o.tenant_id = s.tenant_id AND o.feature_code = f.code
     AND (o.expires_at IS NULL OR o.expires_at > now())
WHERE s.status <> 'CANCELLED';
