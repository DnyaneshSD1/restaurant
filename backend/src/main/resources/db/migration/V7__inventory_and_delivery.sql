CREATE TABLE unit (code text PRIMARY KEY, name text NOT NULL, base_code text NOT NULL, factor numeric(14,6) NOT NULL CHECK (factor > 0));
INSERT INTO unit VALUES ('g','gram','g',1),('kg','kilogram','g',1000),('ml','millilitre','ml',1),('l','litre','ml',1000),('pc','piece','pc',1),('dozen','dozen','pc',12);
CREATE TABLE ingredient (
  id uuid NOT NULL DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL REFERENCES tenant(id),
  name text NOT NULL, base_unit text NOT NULL REFERENCES unit(code), archived_at timestamptz,
  PRIMARY KEY (tenant_id, id), UNIQUE (tenant_id, name)
);
CREATE TABLE recipe (
  id uuid NOT NULL DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL, menu_item_id uuid NOT NULL, variant_id uuid,
  PRIMARY KEY (tenant_id, id),
  UNIQUE NULLS NOT DISTINCT (tenant_id, menu_item_id, variant_id),
  FOREIGN KEY (tenant_id, menu_item_id) REFERENCES menu_item (tenant_id, id),
  FOREIGN KEY (tenant_id, variant_id) REFERENCES menu_item_variant (tenant_id, id)
);
CREATE TABLE recipe_line (
  tenant_id uuid NOT NULL, recipe_id uuid NOT NULL, ingredient_id uuid NOT NULL,
  quantity numeric(14,3) NOT NULL CHECK (quantity > 0),
  PRIMARY KEY (tenant_id, recipe_id, ingredient_id),
  FOREIGN KEY (tenant_id, recipe_id) REFERENCES recipe (tenant_id, id),
  FOREIGN KEY (tenant_id, ingredient_id) REFERENCES ingredient (tenant_id, id)
);
CREATE TABLE stock_batch (
  id uuid NOT NULL DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL, branch_id uuid NOT NULL, ingredient_id uuid NOT NULL,
  batch_code text, expires_on date, unit_cost_paise numeric(14,4) NOT NULL CHECK (unit_cost_paise >= 0),
  PRIMARY KEY (tenant_id, id),
  FOREIGN KEY (tenant_id, branch_id) REFERENCES branch (tenant_id, id),
  FOREIGN KEY (tenant_id, ingredient_id) REFERENCES ingredient (tenant_id, id)
);
CREATE INDEX ON stock_batch (tenant_id, expires_on);
-- The ledger. source_id names the order line, receipt line, transfer or count behind it.
CREATE TABLE stock_movement (
  id uuid NOT NULL DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL, branch_id uuid NOT NULL,
  ingredient_id uuid NOT NULL, batch_id uuid,
  kind text NOT NULL CHECK (kind IN ('RECEIPT','CONSUME','REVERSE','WASTE','ADJUST','TRANSFER_IN','TRANSFER_OUT')),
  quantity numeric(14,3) NOT NULL,
  source_type text NOT NULL CHECK (source_type IN ('ORDER_ITEM','RECEIPT_LINE','TRANSFER','COUNT','WASTE')),
  source_id uuid NOT NULL, reason text, actor_user_id uuid,
  at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (tenant_id, id),
  UNIQUE NULLS NOT DISTINCT (tenant_id, source_type, source_id, ingredient_id, kind, batch_id),
  FOREIGN KEY (tenant_id, branch_id) REFERENCES branch (tenant_id, id),
  FOREIGN KEY (tenant_id, ingredient_id) REFERENCES ingredient (tenant_id, id),
  FOREIGN KEY (tenant_id, batch_id) REFERENCES stock_batch (tenant_id, id),
  CHECK (CASE kind WHEN 'ADJUST' THEN quantity <> 0
                   WHEN 'CONSUME' THEN quantity < 0 WHEN 'WASTE' THEN quantity < 0 WHEN 'TRANSFER_OUT' THEN quantity < 0
                   ELSE quantity > 0 END),
  CHECK (kind NOT IN ('ADJUST','WASTE') OR reason IS NOT NULL)
);
CREATE INDEX ON stock_movement (tenant_id, branch_id, ingredient_id, at DESC);
-- May go below zero: a sale is never blocked by a late stock entry.
CREATE TABLE stock_balance (
  tenant_id uuid NOT NULL, branch_id uuid NOT NULL, ingredient_id uuid NOT NULL,
  quantity numeric(14,3) NOT NULL DEFAULT 0, reorder_level numeric(14,3),
  PRIMARY KEY (tenant_id, branch_id, ingredient_id),
  FOREIGN KEY (tenant_id, branch_id) REFERENCES branch (tenant_id, id),
  FOREIGN KEY (tenant_id, ingredient_id) REFERENCES ingredient (tenant_id, id)
);
CREATE FUNCTION apply_stock_movement() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  INSERT INTO stock_balance (tenant_id, branch_id, ingredient_id, quantity)
  VALUES (NEW.tenant_id, NEW.branch_id, NEW.ingredient_id, NEW.quantity)
  ON CONFLICT (tenant_id, branch_id, ingredient_id) DO UPDATE SET quantity = stock_balance.quantity + EXCLUDED.quantity;
  RETURN NULL;
END $$;
CREATE TRIGGER stock_movement_apply AFTER INSERT ON stock_movement FOR EACH ROW EXECUTE FUNCTION apply_stock_movement();

CREATE TABLE supplier (
  id uuid NOT NULL DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL REFERENCES tenant(id),
  name text NOT NULL, phone text, email text, gstin char(15), address text, archived_at timestamptz,
  PRIMARY KEY (tenant_id, id), UNIQUE (tenant_id, name)
);
CREATE TABLE purchase_order (
  id uuid NOT NULL DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL, branch_id uuid NOT NULL, supplier_id uuid NOT NULL,
  status text NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT','SENT','PART_RECEIVED','RECEIVED','CANCELLED')),
  expected_on date, created_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (tenant_id, id),
  FOREIGN KEY (tenant_id, branch_id) REFERENCES branch (tenant_id, id),
  FOREIGN KEY (tenant_id, supplier_id) REFERENCES supplier (tenant_id, id)
);
CREATE TABLE purchase_order_line (
  id uuid NOT NULL DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL, purchase_order_id uuid NOT NULL, ingredient_id uuid NOT NULL,
  quantity numeric(14,3) NOT NULL CHECK (quantity > 0), unit_cost_paise numeric(14,4) NOT NULL CHECK (unit_cost_paise >= 0),
  PRIMARY KEY (tenant_id, id),
  FOREIGN KEY (tenant_id, purchase_order_id) REFERENCES purchase_order (tenant_id, id),
  FOREIGN KEY (tenant_id, ingredient_id) REFERENCES ingredient (tenant_id, id)
);
CREATE TABLE goods_receipt (
  id uuid NOT NULL DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL, purchase_order_id uuid NOT NULL,
  supplier_invoice_no text, received_at timestamptz NOT NULL DEFAULT now(), received_by uuid,
  PRIMARY KEY (tenant_id, id),
  FOREIGN KEY (tenant_id, purchase_order_id) REFERENCES purchase_order (tenant_id, id),
  FOREIGN KEY (tenant_id, received_by) REFERENCES membership (tenant_id, id)
);
CREATE TABLE goods_receipt_line (
  id uuid NOT NULL DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL, receipt_id uuid NOT NULL, purchase_order_line_id uuid NOT NULL,
  quantity numeric(14,3) NOT NULL CHECK (quantity > 0), expires_on date, over_receipt_approved_by uuid,
  PRIMARY KEY (tenant_id, id),
  FOREIGN KEY (tenant_id, receipt_id) REFERENCES goods_receipt (tenant_id, id),
  FOREIGN KEY (tenant_id, purchase_order_line_id) REFERENCES purchase_order_line (tenant_id, id),
  FOREIGN KEY (tenant_id, over_receipt_approved_by) REFERENCES membership (tenant_id, id)
);
CREATE TABLE stock_transfer (
  id uuid NOT NULL DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL, from_branch_id uuid NOT NULL, to_branch_id uuid NOT NULL,
  status text NOT NULL CHECK (status IN ('SENT','RECEIVED','CANCELLED')), created_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (tenant_id, id),
  FOREIGN KEY (tenant_id, from_branch_id) REFERENCES branch (tenant_id, id),
  FOREIGN KEY (tenant_id, to_branch_id) REFERENCES branch (tenant_id, id), CHECK (from_branch_id <> to_branch_id)
);

CREATE TABLE delivery_zone (
  id uuid NOT NULL DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL, branch_id uuid NOT NULL,
  name text NOT NULL, pin_codes char(6)[] NOT NULL DEFAULT '{}', radius_m integer,
  fee_paise bigint NOT NULL CHECK (fee_paise >= 0), minimum_order_paise bigint NOT NULL DEFAULT 0, eta_minutes smallint NOT NULL,
  PRIMARY KEY (tenant_id, id),
  FOREIGN KEY (tenant_id, branch_id) REFERENCES branch (tenant_id, id),
  CHECK (cardinality(pin_codes) > 0 OR radius_m > 0)
);
CREATE TABLE delivery_partner (
  id uuid NOT NULL DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL REFERENCES tenant(id),
  membership_id uuid, provider text, name text NOT NULL, phone text, is_active boolean NOT NULL DEFAULT true,
  PRIMARY KEY (tenant_id, id),
  FOREIGN KEY (tenant_id, membership_id) REFERENCES membership (tenant_id, id),
  CHECK ((membership_id IS NULL) <> (provider IS NULL))
);
CREATE TABLE delivery (
  id uuid NOT NULL DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL, order_id uuid NOT NULL, partner_id uuid,
  assigned_at timestamptz, picked_up_at timestamptz, delivered_at timestamptz, promised_at timestamptz, tracking_ref text,
  PRIMARY KEY (tenant_id, id), UNIQUE (tenant_id, order_id),
  FOREIGN KEY (tenant_id, order_id) REFERENCES orders (tenant_id, id),
  FOREIGN KEY (tenant_id, partner_id) REFERENCES delivery_partner (tenant_id, id)
);
