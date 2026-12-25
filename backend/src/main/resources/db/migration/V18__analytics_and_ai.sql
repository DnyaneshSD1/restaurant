-- Phase 9: summary tables kept up to date, forecasts from the nightly Python job, recommendations, and the assistant.

-- ---- Summary tables -------------------------------------------------------------------------------

-- An hour row starts at an India hour; days are India days. Net sales are items less discounts, before GST and delivery.
-- Cancelled and rejected orders are counted, not summed; refunded orders are left out of both.
ALTER TABLE sales_hourly ADD COLUMN delivery_paise bigint NOT NULL DEFAULT 0, ADD COLUMN app_orders integer NOT NULL DEFAULT 0,
  ADD COLUMN refreshed_at timestamptz NOT NULL DEFAULT now();
ALTER TABLE item_daily ADD COLUMN orders integer NOT NULL DEFAULT 0, ADD COLUMN costed_quantity integer NOT NULL DEFAULT 0, ADD COLUMN refreshed_at timestamptz NOT NULL DEFAULT now();
COMMENT ON COLUMN item_daily.ingredient_cost_paise IS 'From the stock ledger: what the dishes sold actually used. costed_quantity says how many plates it covers; NULL when none.';
CREATE INDEX orders_changed ON orders (updated_at);
CREATE INDEX item_daily_by_day ON item_daily (tenant_id, day);
CREATE INDEX sales_hourly_by_hour ON sales_hourly (tenant_id, hour);
CREATE INDEX payment_captured ON payment (tenant_id, captured_at);
-- The summary job replaces a day's rows; nobody else writes them.
GRANT DELETE ON sales_hourly, item_daily TO app_user;

-- How far the summary job has read. One row.
CREATE TABLE rollup_state (id smallint PRIMARY KEY CHECK (id = 1), read_until timestamptz NOT NULL);
INSERT INTO rollup_state VALUES (1, '-infinity');
GRANT SELECT, UPDATE ON rollup_state TO app_user;

-- Which restaurant days changed since the job last read, across restaurants, without showing any order.
CREATE FUNCTION rollup_days_changed(p_since timestamptz, p_until timestamptz) RETURNS TABLE (tenant_id uuid, day date)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = public, pg_temp AS $$
  SELECT DISTINCT o.tenant_id, (o.created_at AT TIME ZONE 'Asia/Kolkata')::date FROM orders o
   WHERE o.updated_at > p_since AND o.updated_at <= p_until ORDER BY 1, 2 $$;
REVOKE EXECUTE ON FUNCTION rollup_days_changed FROM PUBLIC;
GRANT EXECUTE ON FUNCTION rollup_days_changed TO app_user;

-- ---- Forecasts ------------------------------------------------------------------------------------

-- The nightly job explains each forecast in words and says how much history it used.
ALTER TABLE forecast ADD COLUMN explanation text NOT NULL DEFAULT '' CHECK (length(explanation) <= 400),
  ADD COLUMN history_days integer NOT NULL DEFAULT 0 CHECK (history_days >= 0);
CREATE INDEX forecast_latest ON forecast (tenant_id, for_day, made_on DESC);

-- One row per run, for knowing when forecasts were last made and whether the job is healthy.
CREATE TABLE forecast_run (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(), started_at timestamptz NOT NULL DEFAULT now(), finished_at timestamptz,
  made_on date NOT NULL, restaurants integer NOT NULL DEFAULT 0, series integer NOT NULL DEFAULT 0, shown integer NOT NULL DEFAULT 0,
  outcome text CHECK (outcome IN ('OK','FAILED')), problem text CHECK (problem IS NULL OR length(problem) <= 500)
);

-- The job's own role: it reads daily item sales and writes forecasts, for Elite Plus restaurants only, and nothing else.
-- It logs in as app_forecast (created with the other roles) and never sees orders, customers or payments.
GRANT USAGE ON SCHEMA public TO app_forecast;
GRANT SELECT ON item_daily TO app_forecast;
GRANT SELECT, INSERT, DELETE ON forecast TO app_forecast;
GRANT SELECT, INSERT, UPDATE ON forecast_run TO app_forecast;
CREATE FUNCTION forecast_tenants() RETURNS TABLE (tenant_id uuid)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = public, pg_temp AS $$
  SELECT e.tenant_id FROM tenant_entitlement e JOIN tenant t ON t.id = e.tenant_id
   WHERE e.feature_code = 'ai.forecast' AND e.included AND t.status = 'ACTIVE' ORDER BY 1 $$;
REVOKE EXECUTE ON FUNCTION forecast_tenants FROM PUBLIC;
GRANT EXECUTE ON FUNCTION forecast_tenants TO app_forecast;
CREATE POLICY forecast_job ON item_daily FOR SELECT TO app_forecast USING (tenant_id IN (SELECT forecast_tenants()));
CREATE POLICY forecast_job ON forecast TO app_forecast USING (tenant_id IN (SELECT forecast_tenants())) WITH CHECK (tenant_id IN (SELECT forecast_tenants()));
GRANT SELECT ON forecast_run TO app_user;
-- Forecasts come only from the job.
REVOKE INSERT, UPDATE, DELETE ON forecast FROM app_user;

-- Restaurants whose plan includes a feature, for nightly work that goes restaurant by restaurant.
CREATE FUNCTION tenants_with(p_feature text) RETURNS TABLE (tenant_id uuid)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = public, pg_temp AS $$
  SELECT e.tenant_id FROM tenant_entitlement e JOIN tenant t ON t.id = e.tenant_id
   WHERE e.feature_code = p_feature AND e.included AND t.status = 'ACTIVE' ORDER BY 1 $$;
REVOKE EXECUTE ON FUNCTION tenants_with FROM PUBLIC;
GRANT EXECUTE ON FUNCTION tenants_with TO app_user;

-- ---- Recommendations ------------------------------------------------------------------------------

-- Remade each night from the restaurant's own data. The same finding is kept once while open, with its newest evidence.
ALTER TABLE recommendation ADD COLUMN dedupe_key text, ADD COLUMN refreshed_at timestamptz NOT NULL DEFAULT now(),
  ADD COLUMN acted_by uuid REFERENCES user_account(id),
  ADD CONSTRAINT headline_length CHECK (length(headline) <= 200),
  ADD CONSTRAINT one_outcome CHECK (dismissed_at IS NULL OR applied_at IS NULL),
  ADD CONSTRAINT known_kind CHECK (kind IN ('PRICE_UP','SLOW_ITEM','PROMOTE','COMBO','REDUCE_PURCHASE','WASTAGE','STAFFING','RESTOCK'));
UPDATE recommendation SET dedupe_key = kind || ':' || id WHERE dedupe_key IS NULL;
ALTER TABLE recommendation ALTER COLUMN dedupe_key SET NOT NULL;
CREATE UNIQUE INDEX recommendation_open ON recommendation (tenant_id, dedupe_key) WHERE dismissed_at IS NULL AND applied_at IS NULL;
-- What a restaurant may change: only whether it acted on one.
REVOKE UPDATE ON recommendation FROM app_user;
GRANT UPDATE (dismissed_at, applied_at, acted_by, evidence, headline, confidence, refreshed_at, branch_id) ON recommendation TO app_user;
GRANT DELETE ON recommendation TO app_user;

-- ---- The assistant --------------------------------------------------------------------------------

-- A set question is answered from the data by the platform itself; a free-text one needs an AI provider.
ALTER TABLE ai_message ADD COLUMN kind text NOT NULL DEFAULT 'MODEL' CHECK (kind IN ('SET','MODEL')),
  ADD CONSTRAINT question_length CHECK (length(question) BETWEEN 1 AND 500);
CREATE INDEX ai_message_month ON ai_message (tenant_id, kind, created_at);
REVOKE UPDATE, DELETE ON ai_message FROM app_user;

-- Super Admin reads the job's progress for platform totals.
GRANT SELECT ON rollup_state, forecast_run TO app_admin;
