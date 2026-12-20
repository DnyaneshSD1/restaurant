CREATE TABLE bill (
  id uuid NOT NULL DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL, branch_id uuid NOT NULL,
  subtotal_paise bigint NOT NULL CHECK (subtotal_paise >= 0),
  discount_paise bigint NOT NULL DEFAULT 0 CHECK (discount_paise BETWEEN 0 AND subtotal_paise), discount_reason text,
  cgst_paise bigint NOT NULL DEFAULT 0, sgst_paise bigint NOT NULL DEFAULT 0, igst_paise bigint NOT NULL DEFAULT 0,
  charges_paise bigint NOT NULL DEFAULT 0, round_off_paise smallint NOT NULL DEFAULT 0 CHECK (round_off_paise BETWEEN -99 AND 99),
  total_paise bigint GENERATED ALWAYS AS
    (subtotal_paise - discount_paise + cgst_paise + sgst_paise + igst_paise + charges_paise + round_off_paise) STORED,
  status text NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN','SETTLED','CANCELLED')),
  settled_offline boolean NOT NULL DEFAULT false, settled_at timestamptz, cancel_reason text,
  version integer NOT NULL DEFAULT 0, created_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (tenant_id, id),
  FOREIGN KEY (tenant_id, branch_id) REFERENCES branch (tenant_id, id),
  CHECK (status <> 'CANCELLED' OR cancel_reason IS NOT NULL)
);
-- A split puts part of an order line on each bill; a merge puts many orders on one.
CREATE TABLE bill_line (
  tenant_id uuid NOT NULL, bill_id uuid NOT NULL, order_item_id uuid NOT NULL,
  quantity numeric(9,3) NOT NULL CHECK (quantity > 0), amount_paise bigint NOT NULL CHECK (amount_paise >= 0),
  PRIMARY KEY (tenant_id, bill_id, order_item_id),
  FOREIGN KEY (tenant_id, bill_id) REFERENCES bill (tenant_id, id),
  FOREIGN KEY (tenant_id, order_item_id) REFERENCES order_item (tenant_id, id)
);
CREATE FUNCTION guard_bill_line() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE ordered numeric; billed numeric;
BEGIN
  SELECT quantity INTO ordered FROM order_item WHERE tenant_id = NEW.tenant_id AND id = NEW.order_item_id FOR UPDATE;
  SELECT coalesce(sum(l.quantity), 0) INTO billed FROM bill_line l JOIN bill b ON b.tenant_id = l.tenant_id AND b.id = l.bill_id
   WHERE l.tenant_id = NEW.tenant_id AND l.order_item_id = NEW.order_item_id AND b.status <> 'CANCELLED';
  IF billed > ordered THEN
    RAISE EXCEPTION 'Order line is billed for % but only % were ordered', billed, ordered USING ERRCODE = 'check_violation';
  END IF;
  RETURN NULL;
END $$;
CREATE TRIGGER bill_line_guard AFTER INSERT OR UPDATE ON bill_line FOR EACH ROW EXECUTE FUNCTION guard_bill_line();

CREATE TABLE invoice_series (
  tenant_id uuid NOT NULL, tax_registration_id uuid NOT NULL,
  financial_year char(4) NOT NULL, kind text NOT NULL CHECK (kind IN ('INVOICE','CREDIT_NOTE')),
  prefix text NOT NULL CHECK (prefix ~ '^[A-Z0-9/-]{1,5}$'), last_no integer NOT NULL DEFAULT 0,
  PRIMARY KEY (tenant_id, tax_registration_id, financial_year, kind),
  FOREIGN KEY (tenant_id, tax_registration_id) REFERENCES tax_registration (tenant_id, id)
);
CREATE TABLE invoice (
  id uuid NOT NULL DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL, bill_id uuid NOT NULL,
  tax_registration_id uuid NOT NULL, financial_year char(4) NOT NULL,
  number text NOT NULL CHECK (length(number) <= 16),
  snapshot jsonb NOT NULL, pdf_key text, issued_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (tenant_id, id), UNIQUE (tenant_id, bill_id),
  UNIQUE (tenant_id, tax_registration_id, financial_year, number),
  FOREIGN KEY (tenant_id, bill_id) REFERENCES bill (tenant_id, id),
  FOREIGN KEY (tenant_id, tax_registration_id) REFERENCES tax_registration (tenant_id, id)
);
CREATE TABLE credit_note (
  id uuid NOT NULL DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL, invoice_id uuid NOT NULL,
  number text NOT NULL CHECK (length(number) <= 16), amount_paise bigint NOT NULL CHECK (amount_paise > 0),
  reason text NOT NULL, issued_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (tenant_id, id), UNIQUE (tenant_id, number),
  FOREIGN KEY (tenant_id, invoice_id) REFERENCES invoice (tenant_id, id)
);
CREATE TABLE register_shift (
  id uuid NOT NULL DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL, branch_id uuid NOT NULL, opened_by uuid NOT NULL,
  opening_paise bigint NOT NULL, expected_paise bigint, counted_paise bigint, difference_note text,
  opened_at timestamptz NOT NULL DEFAULT now(), closed_at timestamptz,
  PRIMARY KEY (tenant_id, id),
  FOREIGN KEY (tenant_id, branch_id) REFERENCES branch (tenant_id, id),
  FOREIGN KEY (tenant_id, opened_by) REFERENCES membership (tenant_id, id),
  CHECK (closed_at IS NULL OR (expected_paise IS NOT NULL AND counted_paise IS NOT NULL))
);

-- Each restaurant's own gateway account (decision 2). Keys stay in the secrets manager.
CREATE TABLE gateway_account (
  id uuid NOT NULL DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL REFERENCES tenant(id),
  provider text NOT NULL CHECK (provider IN ('RAZORPAY')),
  public_id text NOT NULL UNIQUE CHECK (length(public_id) >= 22),
  account_ref text NOT NULL, secret_ref text NOT NULL,
  status text NOT NULL CHECK (status IN ('PENDING','ACTIVE','DISABLED')),
  PRIMARY KEY (tenant_id, id), UNIQUE (tenant_id, provider)
);
CREATE TABLE payment (
  id uuid NOT NULL DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL, bill_id uuid NOT NULL,
  gateway_account_id uuid, shift_id uuid,
  method text NOT NULL CHECK (method IN ('CASH','UPI','CREDIT_CARD','DEBIT_CARD','NET_BANKING','WALLET','PAYMENT_LINK')),
  amount_paise bigint NOT NULL CHECK (amount_paise > 0),
  refunded_paise bigint NOT NULL DEFAULT 0 CHECK (refunded_paise BETWEEN 0 AND amount_paise),
  status text NOT NULL CHECK (status IN ('PENDING','CAPTURED','FAILED')),
  provider_payment_ref text, idempotency_key text NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(), captured_at timestamptz,
  PRIMARY KEY (tenant_id, id), UNIQUE (tenant_id, idempotency_key),
  FOREIGN KEY (tenant_id, bill_id) REFERENCES bill (tenant_id, id),
  FOREIGN KEY (tenant_id, gateway_account_id) REFERENCES gateway_account (tenant_id, id),
  FOREIGN KEY (tenant_id, shift_id) REFERENCES register_shift (tenant_id, id)
);
CREATE UNIQUE INDEX payment_provider_ref ON payment (tenant_id, gateway_account_id, provider_payment_ref) WHERE provider_payment_ref IS NOT NULL;
CREATE INDEX ON payment (tenant_id, bill_id);
CREATE TABLE refund (
  id uuid NOT NULL DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL, payment_id uuid NOT NULL,
  amount_paise bigint NOT NULL CHECK (amount_paise > 0), reason text NOT NULL,
  status text NOT NULL CHECK (status IN ('REQUESTED','SETTLED','FAILED')),
  provider_refund_ref text, idempotency_key text NOT NULL, requested_by uuid, created_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (tenant_id, id), UNIQUE (tenant_id, idempotency_key),
  FOREIGN KEY (tenant_id, payment_id) REFERENCES payment (tenant_id, id),
  FOREIGN KEY (tenant_id, requested_by) REFERENCES membership (tenant_id, id)
);
-- Reserves the amount on the payment row, so two refunds cannot pass together.
CREATE FUNCTION reserve_refund() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'INSERT' THEN
    UPDATE payment SET refunded_paise = refunded_paise + NEW.amount_paise
     WHERE tenant_id = NEW.tenant_id AND id = NEW.payment_id AND status = 'CAPTURED';
    IF NOT FOUND THEN RAISE EXCEPTION 'Only a captured payment can be refunded' USING ERRCODE = 'check_violation'; END IF;
  ELSIF NEW.status = 'FAILED' AND OLD.status <> 'FAILED' THEN
    UPDATE payment SET refunded_paise = refunded_paise - NEW.amount_paise
     WHERE tenant_id = NEW.tenant_id AND id = NEW.payment_id;
  END IF;
  RETURN NULL;
END $$;
CREATE TRIGGER refund_reserve AFTER INSERT OR UPDATE OF status ON refund FOR EACH ROW EXECUTE FUNCTION reserve_refund();
CREATE TABLE settlement (
  id uuid NOT NULL DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL, gateway_account_id uuid NOT NULL,
  provider_settlement_ref text NOT NULL, settled_on date NOT NULL,
  gross_paise bigint NOT NULL, fee_paise bigint NOT NULL, net_paise bigint NOT NULL,
  match_status text NOT NULL CHECK (match_status IN ('PENDING','MATCHED','MISMATCH')),
  PRIMARY KEY (tenant_id, id), UNIQUE (tenant_id, gateway_account_id, provider_settlement_ref),
  FOREIGN KEY (tenant_id, gateway_account_id) REFERENCES gateway_account (tenant_id, id),
  CHECK (net_paise = gross_paise - fee_paise)
);
-- tenant_id is NULL for the platform's own subscription payments.
CREATE TABLE webhook_event (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  tenant_id uuid REFERENCES tenant(id), provider text NOT NULL, provider_event_id text NOT NULL,
  payload jsonb NOT NULL, received_at timestamptz NOT NULL DEFAULT now(),
  processed_at timestamptz, attempts smallint NOT NULL DEFAULT 0, last_error text,
  UNIQUE NULLS NOT DISTINCT (tenant_id, provider, provider_event_id)
);
