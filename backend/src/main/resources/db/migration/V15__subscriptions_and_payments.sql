-- Phase 6: the subscription engine, platform invoices, and each restaurant's own payments.

-- ---- Subscriptions -----------------------------------------------------------------------------

-- A change of cycle waits for the renewal, like a downgrade.
ALTER TABLE subscription ADD COLUMN next_cycle text CHECK (next_cycle IN ('MONTHLY','ANNUAL')),
  ADD COLUMN updated_at timestamptz NOT NULL DEFAULT now(),
  ADD COLUMN promotion_id uuid REFERENCES promotion(id); -- an offer waiting for the next invoice

-- A branch opened mid-term is charged once, for the rest of the term.
ALTER TABLE subscription_branch ADD COLUMN charged_invoice_id uuid;
GRANT UPDATE (charged_invoice_id) ON subscription_branch TO app_admin;
CREATE POLICY platform_write ON subscription_branch FOR UPDATE TO app_admin USING (true) WITH CHECK (true);

INSERT INTO platform_setting VALUES
 ('subscription.renewal_notice_days', '7', 'Days before the end of a term that its renewal invoice is issued');

-- Platform invoices say what they are for, so paying one knows what to change.
--   RENEWAL: the next term. UPGRADE: a better plan, or a year instead of a month, from now. BRANCH: a branch opened mid-term.
ALTER TABLE platform_invoice
  ADD COLUMN kind text NOT NULL DEFAULT 'RENEWAL' CHECK (kind IN ('RENEWAL','UPGRADE','BRANCH')),
  ADD COLUMN plan_code text REFERENCES plan(code),
  ADD COLUMN cycle text CHECK (cycle IN ('MONTHLY','ANNUAL')),
  ADD COLUMN covers_from timestamptz,
  ADD COLUMN covers_to timestamptz,
  ADD COLUMN due_at timestamptz,
  ADD COLUMN discount_paise bigint NOT NULL DEFAULT 0 CHECK (discount_paise >= 0),
  ADD COLUMN intra_state boolean NOT NULL DEFAULT true,
  ADD COLUMN snapshot jsonb,
  ADD COLUMN provider_order_ref text,
  ADD COLUMN provider_payment_ref text,
  ADD COLUMN paid_note text,
  ADD COLUMN void_reason text;
-- total = subtotal - credit - discount + tax. The Phase 1 column is replaced to include the offer.
ALTER TABLE platform_invoice DROP COLUMN total_paise;
ALTER TABLE platform_invoice ADD COLUMN total_paise bigint GENERATED ALWAYS AS (subtotal_paise - credit_paise - discount_paise + tax_paise) STORED;
UPDATE platform_invoice SET paid_at = issued_at WHERE status = 'PAID' AND paid_at IS NULL;
ALTER TABLE platform_invoice
  ADD CONSTRAINT money_sane CHECK (subtotal_paise >= 0 AND credit_paise >= 0 AND tax_paise >= 0 AND credit_paise + discount_paise <= subtotal_paise),
  ADD CONSTRAINT covers_a_term CHECK (covers_from IS NULL OR covers_to > covers_from),
  ADD CONSTRAINT paid_when_paid CHECK ((status = 'PAID') = (paid_at IS NOT NULL)),
  ADD CONSTRAINT void_has_reason CHECK (status <> 'VOID' OR void_reason IS NOT NULL);
CREATE UNIQUE INDEX platform_invoice_order ON platform_invoice (provider_order_ref) WHERE provider_order_ref IS NOT NULL;
CREATE UNIQUE INDEX platform_invoice_payment ON platform_invoice (provider_payment_ref) WHERE provider_payment_ref IS NOT NULL;
-- One renewal per term, and one open upgrade at a time.
CREATE UNIQUE INDEX one_renewal_per_term ON platform_invoice (tenant_id, subscription_id, covers_from) WHERE kind = 'RENEWAL' AND status <> 'VOID';
CREATE UNIQUE INDEX one_open_upgrade ON platform_invoice (tenant_id, subscription_id) WHERE kind = 'UPGRADE' AND status = 'OPEN';
CREATE INDEX ON platform_invoice (tenant_id, issued_at DESC);
CREATE INDEX ON platform_invoice (issued_at DESC, id DESC);

-- A paid or void invoice never changes again.
CREATE FUNCTION guard_platform_invoice() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF OLD.status <> 'OPEN' THEN
    RAISE EXCEPTION 'A % invoice cannot change', lower(OLD.status) USING ERRCODE = 'check_violation';
  END IF;
  IF NEW.subtotal_paise <> OLD.subtotal_paise OR NEW.credit_paise <> OLD.credit_paise OR NEW.tax_paise <> OLD.tax_paise
     OR NEW.discount_paise <> OLD.discount_paise OR NEW.number <> OLD.number THEN
    RAISE EXCEPTION 'An issued invoice keeps its amounts; void it and issue another' USING ERRCODE = 'check_violation';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER guard_platform_invoice BEFORE UPDATE ON platform_invoice FOR EACH ROW EXECUTE FUNCTION guard_platform_invoice();

-- Numbers run without gaps within India's financial year: PL2627-1, PL2627-2 and so on.
CREATE TABLE platform_invoice_series (financial_year char(4) PRIMARY KEY, last_no integer NOT NULL);
GRANT SELECT, INSERT, UPDATE ON platform_invoice_series TO app_admin;

-- An offer is used once per restaurant.
ALTER TABLE promotion ADD COLUMN created_by uuid REFERENCES user_account(id), ADD COLUMN created_at timestamptz NOT NULL DEFAULT now(),
  ADD CONSTRAINT code_shape CHECK (code ~ '^[A-Z0-9]{3,20}$');
CREATE TABLE promotion_redemption (
  tenant_id uuid NOT NULL REFERENCES tenant(id), promotion_id uuid NOT NULL REFERENCES promotion(id),
  invoice_id uuid NOT NULL, redeemed_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (tenant_id, promotion_id),
  FOREIGN KEY (tenant_id, invoice_id) REFERENCES platform_invoice (tenant_id, id)
);
ALTER TABLE promotion_redemption ENABLE ROW LEVEL SECURITY;
CREATE POLICY tenant_only ON promotion_redemption TO app_user USING (tenant_id = current_tenant()) WITH CHECK (tenant_id = current_tenant());
CREATE POLICY platform_read ON promotion_redemption FOR SELECT TO app_admin USING (true);
CREATE POLICY platform_write ON promotion_redemption TO app_admin USING (true) WITH CHECK (true);
GRANT SELECT ON promotion_redemption TO app_user;
GRANT SELECT, INSERT, DELETE ON promotion_redemption TO app_admin;
GRANT SELECT ON platform_invoice_series TO app_user;

-- Prices are added with a start date and never edited, so old invoices stay explainable.
REVOKE UPDATE ON plan_price FROM app_admin;

-- ---- The restaurant's own Razorpay account --------------------------------------------------------

-- Tokens from Razorpay's sign-in are sealed with the data key. Nobody but the restaurant's own requests reads them,
-- and Super Admin never does.
CREATE TABLE gateway_credential (
  tenant_id uuid NOT NULL, gateway_account_id uuid NOT NULL,
  sealed_access bytea NOT NULL, sealed_refresh bytea NOT NULL, sealed_webhook_secret bytea NOT NULL,
  public_token text NOT NULL, webhook_ref text,
  access_expires_at timestamptz NOT NULL, refreshed_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (tenant_id, gateway_account_id),
  FOREIGN KEY (tenant_id, gateway_account_id) REFERENCES gateway_account (tenant_id, id)
);
ALTER TABLE gateway_credential ENABLE ROW LEVEL SECURITY;
CREATE POLICY tenant_only ON gateway_credential TO app_user USING (tenant_id = current_tenant()) WITH CHECK (tenant_id = current_tenant());
GRANT SELECT, INSERT, UPDATE ON gateway_credential TO app_user;
REVOKE ALL ON gateway_credential FROM app_admin;

ALTER TABLE gateway_account ADD COLUMN mode text NOT NULL DEFAULT 'test' CHECK (mode IN ('test','live')),
  ADD COLUMN connected_by uuid, ADD COLUMN connected_at timestamptz NOT NULL DEFAULT now(), ADD COLUMN problem text,
  ADD FOREIGN KEY (tenant_id, connected_by) REFERENCES membership (tenant_id, id);
-- The nightly token refresh and settlement fetch run for every restaurant, so they list accounts through this.
CREATE FUNCTION active_gateways() RETURNS TABLE (tenant_id uuid, gateway_account_id uuid)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = public, pg_temp AS $$
  SELECT g.tenant_id, g.id FROM gateway_account g JOIN tenant t ON t.id = g.tenant_id WHERE g.status = 'ACTIVE' AND t.status = 'ACTIVE' $$;
REVOKE EXECUTE ON FUNCTION active_gateways FROM PUBLIC;
GRANT EXECUTE ON FUNCTION active_gateways TO app_user;

-- ---- Payments -----------------------------------------------------------------------------------

-- A payment link waits for Razorpay; counter payments (cash, a card machine, the restaurant's own UPI code) are taken at once.
UPDATE payment SET captured_at = created_at WHERE status = 'CAPTURED' AND captured_at IS NULL;
UPDATE payment SET captured_at = NULL WHERE status <> 'CAPTURED';
ALTER TABLE payment ADD COLUMN provider_link_ref text, ADD COLUMN link_url text, ADD COLUMN failure_reason text,
  ADD COLUMN guest_phone text CHECK (guest_phone ~ '^\+91[6-9][0-9]{9}$'),
  ADD CONSTRAINT link_through_gateway CHECK (method <> 'PAYMENT_LINK' OR gateway_account_id IS NOT NULL),
  ADD CONSTRAINT captured_when_captured CHECK ((status = 'CAPTURED') = (captured_at IS NOT NULL));
CREATE UNIQUE INDEX payment_link_ref ON payment (tenant_id, provider_link_ref) WHERE provider_link_ref IS NOT NULL;
CREATE INDEX ON payment (tenant_id, created_at DESC, id DESC);

-- Waiting links hold their share of the bill, so cash taken meanwhile can never make the total too much.
-- A refund on a bill that is still open frees its share again.
-- Status only moves forward: PENDING to CAPTURED or FAILED.
CREATE OR REPLACE FUNCTION guard_payment() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE owed bigint; held bigint; state text;
BEGIN
  IF NEW.status = 'CAPTURED' AND NEW.captured_at IS NULL THEN NEW.captured_at := now(); END IF;
  SELECT total_paise, status INTO owed, state FROM bill WHERE tenant_id = NEW.tenant_id AND id = NEW.bill_id FOR UPDATE;
  IF TG_OP = 'INSERT' THEN
    IF state <> 'OPEN' THEN
      RAISE EXCEPTION 'Payments go only on an open bill' USING ERRCODE = 'check_violation';
    END IF;
    IF NEW.status = 'FAILED' THEN
      RAISE EXCEPTION 'A payment starts pending or captured' USING ERRCODE = 'check_violation';
    END IF;
    -- What is still held against the bill: payments less their refunds, and links still waiting.
    SELECT coalesce(sum(CASE status WHEN 'CAPTURED' THEN amount_paise - refunded_paise ELSE amount_paise END), 0) INTO held FROM payment
     WHERE tenant_id = NEW.tenant_id AND bill_id = NEW.bill_id AND status IN ('CAPTURED','PENDING');
    IF held + NEW.amount_paise > owed THEN
      RAISE EXCEPTION 'Payments would exceed the bill' USING ERRCODE = 'check_violation';
    END IF;
  ELSE
    IF OLD.status <> NEW.status AND OLD.status <> 'PENDING' THEN
      RAISE EXCEPTION 'A % payment cannot become %', lower(OLD.status), lower(NEW.status) USING ERRCODE = 'check_violation';
    END IF;
    IF NEW.amount_paise <> OLD.amount_paise OR NEW.bill_id <> OLD.bill_id OR NEW.method <> OLD.method THEN
      RAISE EXCEPTION 'A payment keeps its amount, bill and method' USING ERRCODE = 'check_violation';
    END IF;
  END IF;
  IF NEW.shift_id IS NOT NULL AND (TG_OP = 'INSERT' OR NEW.shift_id IS DISTINCT FROM OLD.shift_id)
     AND (SELECT closed_at FROM register_shift WHERE tenant_id = NEW.tenant_id AND id = NEW.shift_id) IS NOT NULL THEN
    RAISE EXCEPTION 'That register is closed' USING ERRCODE = 'check_violation';
  END IF;
  RETURN NEW;
END $$;

-- Cash refunds come out of a register; a refund after the invoice is issued gets a credit note.
ALTER TABLE refund ADD COLUMN shift_id uuid, ADD COLUMN credit_note_id uuid, ADD COLUMN failure_reason text, ADD COLUMN settled_at timestamptz,
  ADD FOREIGN KEY (tenant_id, shift_id) REFERENCES register_shift (tenant_id, id),
  ADD FOREIGN KEY (tenant_id, credit_note_id) REFERENCES credit_note (tenant_id, id),
  ADD CONSTRAINT reason_given CHECK (length(trim(reason)) >= 3);
CREATE UNIQUE INDEX refund_provider_ref ON refund (tenant_id, provider_refund_ref) WHERE provider_refund_ref IS NOT NULL;
CREATE INDEX ON refund (tenant_id, payment_id);
CREATE INDEX ON refund (tenant_id, shift_id);
-- A refund only settles or fails once.
CREATE FUNCTION guard_refund() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF OLD.status <> NEW.status AND OLD.status <> 'REQUESTED' THEN
    RAISE EXCEPTION 'A % refund cannot change', lower(OLD.status) USING ERRCODE = 'check_violation';
  END IF;
  IF NEW.amount_paise <> OLD.amount_paise OR NEW.payment_id <> OLD.payment_id THEN
    RAISE EXCEPTION 'A refund keeps its amount and payment' USING ERRCODE = 'check_violation';
  END IF;
  IF NEW.status = 'SETTLED' AND NEW.settled_at IS NULL THEN NEW.settled_at := now(); END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER guard_refund BEFORE UPDATE ON refund FOR EACH ROW EXECUTE FUNCTION guard_refund();
REVOKE DELETE ON payment, refund FROM app_user;

-- ---- Webhooks ------------------------------------------------------------------------------------

ALTER TABLE webhook_event ADD COLUMN event_type text, ADD COLUMN gateway_account_id uuid;
CREATE INDEX webhook_retry ON webhook_event (received_at) WHERE processed_at IS NULL;
-- The retry job looks across restaurants for events that have not been processed.
CREATE FUNCTION unprocessed_webhooks(p_limit int) RETURNS TABLE (id uuid, tenant_id uuid)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = public, pg_temp AS $$
  SELECT w.id, w.tenant_id FROM webhook_event w
   WHERE w.processed_at IS NULL AND w.tenant_id IS NOT NULL AND w.attempts < 10 AND w.received_at < now() - interval '20 seconds'
   ORDER BY w.received_at LIMIT p_limit $$;
REVOKE EXECUTE ON FUNCTION unprocessed_webhooks FROM PUBLIC;
GRANT EXECUTE ON FUNCTION unprocessed_webhooks TO app_user;

-- ---- Settlements and reconciliation ---------------------------------------------------------------

ALTER TABLE settlement ADD COLUMN utr text, ADD COLUMN item_count integer NOT NULL DEFAULT 0, ADD COLUMN problem_count integer NOT NULL DEFAULT 0,
  ADD COLUMN checked_at timestamptz NOT NULL DEFAULT now();
CREATE INDEX ON settlement (tenant_id, settled_on DESC, id DESC);
CREATE TABLE settlement_item (
  tenant_id uuid NOT NULL, settlement_id uuid NOT NULL,
  provider_entity_id text NOT NULL, kind text NOT NULL CHECK (kind IN ('payment','refund','adjustment','transfer')),
  amount_paise bigint NOT NULL, fee_paise bigint NOT NULL DEFAULT 0, tax_paise bigint NOT NULL DEFAULT 0,
  payment_id uuid, refund_id uuid, problem text,
  PRIMARY KEY (tenant_id, settlement_id, provider_entity_id),
  FOREIGN KEY (tenant_id, settlement_id) REFERENCES settlement (tenant_id, id),
  FOREIGN KEY (tenant_id, payment_id) REFERENCES payment (tenant_id, id),
  FOREIGN KEY (tenant_id, refund_id) REFERENCES refund (tenant_id, id)
);
ALTER TABLE settlement_item ENABLE ROW LEVEL SECURITY;
CREATE POLICY tenant_only ON settlement_item TO app_user USING (tenant_id = current_tenant()) WITH CHECK (tenant_id = current_tenant());
CREATE POLICY platform_read ON settlement_item FOR SELECT TO app_admin USING (true);
GRANT SELECT, INSERT, UPDATE ON settlement_item TO app_user;
GRANT SELECT ON settlement_item TO app_admin;

-- ---- The register --------------------------------------------------------------------------------

-- Cash expected at the close: the float, plus cash taken, less cash given back.
CREATE FUNCTION expected_cash(p_tenant uuid, p_shift uuid) RETURNS bigint LANGUAGE sql STABLE AS $$
  SELECT s.opening_paise
       + coalesce((SELECT sum(p.amount_paise) FROM payment p WHERE p.tenant_id = s.tenant_id AND p.shift_id = s.id AND p.method = 'CASH' AND p.status = 'CAPTURED'), 0)
       - coalesce((SELECT sum(r.amount_paise) FROM refund r WHERE r.tenant_id = s.tenant_id AND r.shift_id = s.id AND r.status = 'SETTLED'), 0)
    FROM register_shift s WHERE s.tenant_id = p_tenant AND s.id = p_shift $$;
-- A closed register never reopens or changes.
CREATE FUNCTION guard_shift() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF OLD.closed_at IS NOT NULL THEN
    RAISE EXCEPTION 'This register is closed' USING ERRCODE = 'check_violation';
  END IF;
  IF NEW.opening_paise <> OLD.opening_paise OR NEW.branch_id <> OLD.branch_id THEN
    RAISE EXCEPTION 'A register keeps its float and branch' USING ERRCODE = 'check_violation';
  END IF;
  IF NEW.closed_at IS NOT NULL THEN
    NEW.expected_paise := expected_cash(NEW.tenant_id, NEW.id);
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER guard_shift BEFORE UPDATE ON register_shift FOR EACH ROW EXECUTE FUNCTION guard_shift();
CREATE INDEX ON register_shift (tenant_id, branch_id, opened_at DESC);

-- ---- Messages ------------------------------------------------------------------------------------

INSERT INTO notification_template (code, channel, subject, body) VALUES
 ('payment.received','IN_APP',NULL,'{amount} received online for {place}'),
 ('refund.failed','IN_APP',NULL,'A refund of {amount} for {place} did not go through: {reason}'),
 ('gateway.problem','IN_APP',NULL,'Razorpay needs attention: {reason}'),
 ('subscription.invoice','EMAIL','Invoice {number} for {restaurant}','Invoice {number} for {amount} is ready. Pay it by {date} in Subscription, under your restaurant''s settings.'),
 ('subscription.paid','EMAIL','Payment received for {restaurant}','Thank you. We received {amount} for invoice {number}.'),
 ('subscription.expired','EMAIL','{restaurant}''s subscription has ended','New orders have stopped. Your staff can still finish open orders and close bills. Pay the open invoice to carry on.'),
 ('subscription.grace','IN_APP',NULL,'The subscription renewal is unpaid. New orders stop on {date} unless it is paid.');
