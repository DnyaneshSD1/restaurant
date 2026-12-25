-- Phase 8: delivery apps (Zomato, Swiggy and others) and third-party riders (Borzo).

-- ---- Orders from delivery apps --------------------------------------------------------------------

-- An order from a delivery app is collected by the app's own rider, so it is kept as a takeaway with the app as its
-- source. The app collects the customer's money and, as an e-commerce operator, pays the GST (section 9(5)).
ALTER TABLE orders ADD COLUMN collected_by text CHECK (collected_by IS NULL OR length(collected_by) <= 80),
  ADD CONSTRAINT partner_reference CHECK (source NOT IN ('ZOMATO','SWIGGY','OTHER_PARTNER') OR (external_ref IS NOT NULL AND length(external_ref) BETWEEN 1 AND 64)),
  ADD CONSTRAINT partner_gst CHECK (source NOT IN ('ZOMATO','SWIGGY','OTHER_PARTNER') OR (tax_treatment = 'OPERATOR_PAYS' AND tax_paise = 0));

-- ---- Connections to delivery apps -----------------------------------------------------------------

-- A connection waits for approval until an adapter for its app is installed and the app has approved the platform.
-- Its secret exists only once the app issues one.
ALTER TABLE provider_connection ALTER COLUMN secret_ref DROP NOT NULL,
  ADD COLUMN sealed_secret bytea,
  ADD COLUMN requested_by uuid, ADD COLUMN requested_at timestamptz NOT NULL DEFAULT now(), ADD COLUMN problem text,
  ADD CONSTRAINT outlet_ref_length CHECK (length(outlet_ref) BETWEEN 1 AND 64),
  ADD CONSTRAINT active_has_secret CHECK (status <> 'ACTIVE' OR sealed_secret IS NOT NULL),
  ADD FOREIGN KEY (tenant_id, requested_by) REFERENCES membership (tenant_id, id);
UPDATE provider_connection SET secret_ref = NULL WHERE secret_ref = '';
ALTER TABLE provider_connection DROP CONSTRAINT IF EXISTS provider_connection_provider_check;
ALTER TABLE provider_connection ADD CONSTRAINT provider_connection_provider_check CHECK (provider IN ('ZOMATO','SWIGGY','MIDDLEWARE'));
REVOKE SELECT ON provider_connection FROM app_admin;
GRANT SELECT (id, tenant_id, branch_id, provider, outlet_ref, status, requested_at, problem) ON provider_connection TO app_admin;
GRANT DELETE ON provider_connection TO app_user;
ALTER TABLE provider_item_mapping ADD CONSTRAINT external_item_ref_length CHECK (length(external_item_ref) BETWEEN 1 AND 64);
ALTER TABLE provider_sync_log ADD CONSTRAINT detail_length CHECK (detail IS NULL OR length(detail) <= 500);
CREATE INDEX ON provider_sync_log (tenant_id, connection_id, at DESC);

-- Each event from a delivery app is kept once, by the app's own event ID, and retried until it applies.
CREATE TABLE provider_event (
  id uuid NOT NULL DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL, connection_id uuid NOT NULL,
  external_event_id text NOT NULL CHECK (length(external_event_id) BETWEEN 1 AND 128),
  payload bytea NOT NULL, received_at timestamptz NOT NULL DEFAULT now(),
  processed_at timestamptz, attempts smallint NOT NULL DEFAULT 0, last_error text,
  PRIMARY KEY (tenant_id, id), UNIQUE (tenant_id, connection_id, external_event_id),
  FOREIGN KEY (tenant_id, connection_id) REFERENCES provider_connection (tenant_id, id) ON DELETE CASCADE
);
-- What the app must be told: an order's new status, or a dish sold out or back. Sent in order, retried with a wait.
CREATE TABLE provider_task (
  id uuid NOT NULL DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL, connection_id uuid NOT NULL,
  kind text NOT NULL CHECK (kind IN ('ORDER_STATUS','ITEM_STOCK')), payload jsonb NOT NULL,
  created_at timestamptz NOT NULL DEFAULT clock_timestamp(), next_at timestamptz NOT NULL DEFAULT now(),
  attempts smallint NOT NULL DEFAULT 0, done_at timestamptz, last_error text,
  PRIMARY KEY (tenant_id, id),
  FOREIGN KEY (tenant_id, connection_id) REFERENCES provider_connection (tenant_id, id) ON DELETE CASCADE
);
CREATE INDEX provider_task_due ON provider_task (next_at) WHERE done_at IS NULL;
ALTER TABLE provider_item_mapping DROP CONSTRAINT provider_item_mapping_tenant_id_connection_id_fkey,
  ADD FOREIGN KEY (tenant_id, connection_id) REFERENCES provider_connection (tenant_id, id) ON DELETE CASCADE;
ALTER TABLE provider_sync_log DROP CONSTRAINT provider_sync_log_tenant_id_connection_id_fkey,
  ADD FOREIGN KEY (tenant_id, connection_id) REFERENCES provider_connection (tenant_id, id) ON DELETE CASCADE;

-- ---- Third-party riders ---------------------------------------------------------------------------

-- The restaurant's own account with a rider service. Its token and callback key are sealed with the data key;
-- Super Admin's role cannot read them.
CREATE TABLE logistics_account (
  id uuid NOT NULL DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL REFERENCES tenant(id),
  provider text NOT NULL CHECK (provider IN ('BORZO')),
  public_id text NOT NULL UNIQUE CHECK (length(public_id) >= 22),
  mode text NOT NULL CHECK (mode IN ('test','live')),
  sealed_token bytea NOT NULL, sealed_callback_secret bytea NOT NULL,
  status text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','DISABLED')),
  connected_by uuid, connected_at timestamptz NOT NULL DEFAULT now(), problem text,
  PRIMARY KEY (tenant_id, id), UNIQUE (tenant_id, provider),
  FOREIGN KEY (tenant_id, connected_by) REFERENCES membership (tenant_id, id)
);
-- A delivery booked with a rider service: its reference there, the price it charged, its tracking page and courier.
ALTER TABLE delivery ADD COLUMN logistics_account_id uuid, ADD COLUMN provider_order_ref text, ADD COLUMN provider_status text,
  ADD COLUMN provider_fee_paise bigint CHECK (provider_fee_paise IS NULL OR provider_fee_paise >= 0),
  ADD COLUMN tracking_url text CHECK (tracking_url IS NULL OR tracking_url ~ '^https://'),
  ADD COLUMN courier_name text, ADD COLUMN courier_phone text, ADD COLUMN booking_key text,
  ADD CONSTRAINT booked_with_ref CHECK ((logistics_account_id IS NULL) = (provider_order_ref IS NULL)),
  ADD FOREIGN KEY (tenant_id, logistics_account_id) REFERENCES logistics_account (tenant_id, id);
CREATE UNIQUE INDEX delivery_provider_ref ON delivery (tenant_id, logistics_account_id, provider_order_ref) WHERE provider_order_ref IS NOT NULL;
CREATE UNIQUE INDEX delivery_booking_key ON delivery (tenant_id, booking_key) WHERE booking_key IS NOT NULL;
-- Bookings made and cancelled, kept for the record and for checking the rider service's bills.
CREATE TABLE logistics_booking (
  id uuid NOT NULL DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL, logistics_account_id uuid NOT NULL, order_id uuid NOT NULL,
  provider_order_ref text NOT NULL, fee_paise bigint NOT NULL CHECK (fee_paise >= 0),
  booked_by uuid, booked_at timestamptz NOT NULL DEFAULT now(), ended_at timestamptz, outcome text CHECK (outcome IN ('DELIVERED','CANCELLED')),
  PRIMARY KEY (tenant_id, id), UNIQUE (tenant_id, logistics_account_id, provider_order_ref),
  FOREIGN KEY (tenant_id, logistics_account_id) REFERENCES logistics_account (tenant_id, id),
  FOREIGN KEY (tenant_id, order_id) REFERENCES orders (tenant_id, id),
  FOREIGN KEY (tenant_id, booked_by) REFERENCES membership (tenant_id, id)
);
-- Callbacks carry no ID of their own, so each is kept once by the hash of its body.
CREATE TABLE logistics_event (
  id uuid NOT NULL DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL, logistics_account_id uuid NOT NULL,
  body_sha256 text NOT NULL CHECK (body_sha256 ~ '^[0-9a-f]{64}$'), payload jsonb NOT NULL,
  received_at timestamptz NOT NULL DEFAULT now(), processed_at timestamptz, attempts smallint NOT NULL DEFAULT 0, last_error text,
  PRIMARY KEY (tenant_id, id), UNIQUE (tenant_id, logistics_account_id, body_sha256),
  FOREIGN KEY (tenant_id, logistics_account_id) REFERENCES logistics_account (tenant_id, id)
);

DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['provider_event','provider_task','logistics_account','logistics_booking','logistics_event'] LOOP
    EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
    EXECUTE format('CREATE POLICY tenant_only ON %I TO app_user USING (tenant_id = current_tenant()) WITH CHECK (tenant_id = current_tenant())', t);
    EXECUTE format('GRANT SELECT, INSERT, UPDATE ON %I TO app_user', t);
  END LOOP;
END $$;
GRANT DELETE ON logistics_account TO app_user;
-- Super Admin sees which restaurants use which services, never their keys or their customers' events.
CREATE POLICY platform_read ON logistics_account FOR SELECT TO app_admin USING (true);
GRANT SELECT (id, tenant_id, provider, mode, status, connected_at) ON logistics_account TO app_admin;
REVOKE UPDATE ON logistics_booking FROM app_user;
GRANT UPDATE (ended_at, outcome) ON logistics_booking TO app_user;

-- An event arrives at a public address; these find whose it is before any restaurant is chosen.
CREATE FUNCTION resolve_logistics(p_public_id text) RETURNS TABLE (tenant_id uuid, account_id uuid)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = public, pg_temp AS $$
  SELECT a.tenant_id, a.id FROM logistics_account a JOIN tenant t ON t.id = a.tenant_id
   WHERE a.public_id = p_public_id AND a.status = 'ACTIVE' AND t.status = 'ACTIVE' $$;
DROP FUNCTION resolve_provider(text);
CREATE FUNCTION resolve_provider(p_public_id text) RETURNS TABLE (tenant_id uuid, connection_id uuid, provider text)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = public, pg_temp AS $$
  SELECT c.tenant_id, c.id, c.provider FROM provider_connection c JOIN tenant t ON t.id = c.tenant_id
   WHERE c.public_id = p_public_id AND c.status = 'ACTIVE' AND t.status = 'ACTIVE' $$;
-- The retry jobs look across restaurants for work left over.
CREATE FUNCTION pending_integration_work(p_limit int) RETURNS TABLE (kind text, id uuid, tenant_id uuid)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = public, pg_temp AS $$
  (SELECT 'LOGISTICS_EVENT', e.id, e.tenant_id FROM logistics_event e
    WHERE e.processed_at IS NULL AND e.attempts < 20 AND e.received_at < now() - interval '20 seconds' ORDER BY e.received_at LIMIT p_limit)
  UNION ALL
  (SELECT 'PROVIDER_EVENT', e.id, e.tenant_id FROM provider_event e
    WHERE e.processed_at IS NULL AND e.attempts < 20 AND e.received_at < now() - interval '20 seconds' ORDER BY e.received_at LIMIT p_limit)
  UNION ALL
  (SELECT 'PROVIDER_TASK', k.id, k.tenant_id FROM provider_task k
    WHERE k.done_at IS NULL AND k.attempts < 20 AND k.next_at <= now() ORDER BY k.next_at LIMIT p_limit) $$;
REVOKE EXECUTE ON FUNCTION resolve_logistics, resolve_provider, pending_integration_work FROM PUBLIC;
GRANT EXECUTE ON FUNCTION resolve_logistics, resolve_provider, pending_integration_work TO app_user;
CREATE INDEX logistics_event_retry ON logistics_event (received_at) WHERE processed_at IS NULL;
CREATE INDEX provider_event_retry ON provider_event (received_at) WHERE processed_at IS NULL;

-- ---- Notices --------------------------------------------------------------------------------------

INSERT INTO notification_template (code, channel, subject, body) VALUES
  ('logistics.cancelled', 'IN_APP', 'Rider cancelled', 'Borzo cancelled the rider for order {number}. Book again or deliver it yourselves.'),
  ('logistics.problem', 'IN_APP', 'Rider service problem', '{provider} could not take order {number}: {reason}'),
  ('integration.unmapped', 'IN_APP', 'Order needs attention', 'An order from {provider} has dishes that are not matched to your menu: {items}.')
ON CONFLICT DO NOTHING;
