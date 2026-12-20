CREATE TABLE provider_connection (
  id uuid NOT NULL DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL, branch_id uuid NOT NULL,
  provider text NOT NULL CHECK (provider IN ('ZOMATO','SWIGGY','MIDDLEWARE')),
  public_id text NOT NULL UNIQUE CHECK (length(public_id) >= 22),
  outlet_ref text NOT NULL, secret_ref text NOT NULL,
  status text NOT NULL CHECK (status IN ('AWAITING_APPROVAL','ACTIVE','PAUSED')),
  PRIMARY KEY (tenant_id, id), UNIQUE (tenant_id, branch_id, provider),
  FOREIGN KEY (tenant_id, branch_id) REFERENCES branch (tenant_id, id)
);
CREATE TABLE provider_item_mapping (
  tenant_id uuid NOT NULL, connection_id uuid NOT NULL, external_item_ref text NOT NULL,
  menu_item_id uuid NOT NULL, variant_id uuid,
  PRIMARY KEY (tenant_id, connection_id, external_item_ref),
  FOREIGN KEY (tenant_id, connection_id) REFERENCES provider_connection (tenant_id, id),
  FOREIGN KEY (tenant_id, menu_item_id) REFERENCES menu_item (tenant_id, id),
  FOREIGN KEY (tenant_id, variant_id) REFERENCES menu_item_variant (tenant_id, id)
);
CREATE TABLE provider_sync_log (
  id uuid NOT NULL DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL, connection_id uuid NOT NULL,
  operation text NOT NULL, outcome text NOT NULL CHECK (outcome IN ('OK','RETRY','FAILED')),
  detail text, at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (tenant_id, id),
  FOREIGN KEY (tenant_id, connection_id) REFERENCES provider_connection (tenant_id, id)
);

CREATE TABLE notification_template (
  code text NOT NULL, channel text NOT NULL CHECK (channel IN ('IN_APP','PUSH','EMAIL','SMS')),
  locale text NOT NULL DEFAULT 'en-IN', subject text, body text NOT NULL, dlt_template_ref text,
  PRIMARY KEY (code, channel, locale)
);
CREATE TABLE device_token (
  token text PRIMARY KEY, user_id uuid NOT NULL REFERENCES user_account(id),
  app text NOT NULL CHECK (app IN ('CUSTOMER','STAFF')), platform text NOT NULL CHECK (platform IN ('ANDROID','IOS','WEB')),
  last_seen_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ON device_token (user_id);
CREATE TABLE notification (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  tenant_id uuid REFERENCES tenant(id), user_id uuid NOT NULL REFERENCES user_account(id),
  event_id uuid NOT NULL, channel text NOT NULL CHECK (channel IN ('IN_APP','PUSH','EMAIL','SMS')),
  template_code text NOT NULL, data jsonb NOT NULL DEFAULT '{}',
  status text NOT NULL DEFAULT 'QUEUED' CHECK (status IN ('QUEUED','SENT','FAILED')),
  attempts smallint NOT NULL DEFAULT 0, last_error text,
  created_at timestamptz NOT NULL DEFAULT now(), sent_at timestamptz, read_at timestamptz,
  UNIQUE (event_id, user_id, channel)
);
CREATE INDEX ON notification (user_id, created_at DESC);

-- Written in the same transaction as the business change, then sent to Kafka.
CREATE TABLE outbox_event (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  position bigint GENERATED ALWAYS AS IDENTITY,
  tenant_id uuid REFERENCES tenant(id),
  topic text NOT NULL, aggregate_id uuid NOT NULL, type text NOT NULL, schema_version smallint NOT NULL DEFAULT 1,
  payload jsonb NOT NULL, correlation_id text NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(), published_at timestamptz
);
CREATE INDEX outbox_unpublished ON outbox_event (position) WHERE published_at IS NULL;
-- Kafka delivers at least once; each consumer records what it has finished.
CREATE TABLE consumed_event (
  consumer text NOT NULL, event_id uuid NOT NULL, at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (consumer, event_id)
);

CREATE TABLE audit_log (
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  tenant_id uuid REFERENCES tenant(id), actor_user_id uuid, actor_kind text NOT NULL CHECK (actor_kind IN ('MEMBER','CUSTOMER','PLATFORM_ADMIN','SYSTEM')),
  action text NOT NULL, entity text NOT NULL, entity_id text NOT NULL,
  before jsonb, after jsonb, reason text, ip inet, correlation_id text NOT NULL,
  at timestamptz NOT NULL DEFAULT now(),
  CHECK (actor_kind <> 'PLATFORM_ADMIN' OR tenant_id IS NULL OR reason IS NOT NULL)
);
CREATE INDEX ON audit_log (tenant_id, at DESC);
CREATE TABLE support_ticket (
  id uuid NOT NULL DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL REFERENCES tenant(id), opened_by uuid NOT NULL REFERENCES user_account(id),
  subject text NOT NULL, body text NOT NULL, status text NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN','WAITING','RESOLVED')),
  created_at timestamptz NOT NULL DEFAULT now(), PRIMARY KEY (tenant_id, id)
);
CREATE TABLE promotion (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(), code text NOT NULL UNIQUE, plan_code text REFERENCES plan(code),
  percent_off smallint NOT NULL CHECK (percent_off BETWEEN 1 AND 100), starts_at timestamptz NOT NULL, ends_at timestamptz NOT NULL,
  CHECK (ends_at > starts_at)
);
CREATE TABLE feature_flag (key text PRIMARY KEY, enabled boolean NOT NULL DEFAULT false, rollout_percent smallint NOT NULL DEFAULT 100 CHECK (rollout_percent BETWEEN 0 AND 100));

CREATE TABLE sales_hourly (
  tenant_id uuid NOT NULL, branch_id uuid NOT NULL, hour timestamptz NOT NULL,
  orders integer NOT NULL, cancelled integer NOT NULL, gross_paise bigint NOT NULL, discount_paise bigint NOT NULL, tax_paise bigint NOT NULL,
  PRIMARY KEY (tenant_id, branch_id, hour), FOREIGN KEY (tenant_id, branch_id) REFERENCES branch (tenant_id, id)
);
CREATE TABLE item_daily (
  tenant_id uuid NOT NULL, branch_id uuid NOT NULL, menu_item_id uuid NOT NULL, day date NOT NULL,
  quantity integer NOT NULL, revenue_paise bigint NOT NULL, ingredient_cost_paise bigint,
  PRIMARY KEY (tenant_id, branch_id, menu_item_id, day),
  FOREIGN KEY (tenant_id, branch_id) REFERENCES branch (tenant_id, id),
  FOREIGN KEY (tenant_id, menu_item_id) REFERENCES menu_item (tenant_id, id)
);
-- Written by the nightly Python job. baseline_error is "same weekday last week".
CREATE TABLE forecast (
  tenant_id uuid NOT NULL, branch_id uuid NOT NULL, menu_item_id uuid NOT NULL, for_day date NOT NULL, made_on date NOT NULL,
  expected numeric(12,2) NOT NULL, low numeric(12,2) NOT NULL, high numeric(12,2) NOT NULL,
  model text NOT NULL, model_error numeric(8,4) NOT NULL, baseline_error numeric(8,4) NOT NULL,
  is_shown boolean GENERATED ALWAYS AS (model_error < baseline_error) STORED,
  PRIMARY KEY (tenant_id, branch_id, menu_item_id, for_day, made_on),
  FOREIGN KEY (tenant_id, branch_id) REFERENCES branch (tenant_id, id),
  FOREIGN KEY (tenant_id, menu_item_id) REFERENCES menu_item (tenant_id, id),
  CHECK (low <= expected AND expected <= high)
);
CREATE TABLE recommendation (
  id uuid NOT NULL DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL REFERENCES tenant(id), branch_id uuid,
  kind text NOT NULL, headline text NOT NULL, evidence jsonb NOT NULL, confidence numeric(4,3) CHECK (confidence BETWEEN 0 AND 1),
  created_at timestamptz NOT NULL DEFAULT now(), dismissed_at timestamptz, applied_at timestamptz,
  PRIMARY KEY (tenant_id, id), FOREIGN KEY (tenant_id, branch_id) REFERENCES branch (tenant_id, id)
);
CREATE TABLE ai_message (
  id uuid NOT NULL DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL REFERENCES tenant(id), conversation_id uuid NOT NULL,
  user_id uuid NOT NULL REFERENCES user_account(id), question text NOT NULL, answer text, tool_calls jsonb NOT NULL DEFAULT '[]',
  model text, input_tokens integer, output_tokens integer, created_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (tenant_id, id)
);
CREATE INDEX ON ai_message (tenant_id, conversation_id, created_at);
