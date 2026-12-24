-- Phase 5: stock value, transfers, purchasing rules and delivery details.

-- What a unit of stock cost, averaged over what came in. Paise per base unit (a gram, a millilitre, a piece).
ALTER TABLE stock_balance ADD COLUMN average_cost_paise numeric(16,6) NOT NULL DEFAULT 0 CHECK (average_cost_paise >= 0);
-- When it last fell to its reorder level, so one dip raises one alert.
ALTER TABLE stock_balance ADD COLUMN low_since timestamptz;
ALTER TABLE stock_balance ADD CONSTRAINT reorder_sane CHECK (reorder_level IS NULL OR reorder_level >= 0);
-- Stock that arrives carries its cost; everything else moves at the average.
ALTER TABLE stock_movement ADD COLUMN unit_cost_paise numeric(16,6) CHECK (unit_cost_paise >= 0);
ALTER TABLE stock_movement ADD CONSTRAINT cost_on_arrival CHECK (kind NOT IN ('RECEIPT','TRANSFER_IN') OR unit_cost_paise IS NOT NULL);

-- Runs as the table owner: the app role may not change quantities or costs itself. It touches only the row the movement names.
CREATE OR REPLACE FUNCTION apply_stock_movement() RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER SET search_path = public AS $$
DECLARE
  held numeric;
  cost numeric;
BEGIN
  INSERT INTO stock_balance (tenant_id, branch_id, ingredient_id, quantity)
  VALUES (NEW.tenant_id, NEW.branch_id, NEW.ingredient_id, 0)
  ON CONFLICT (tenant_id, branch_id, ingredient_id) DO NOTHING;
  SELECT quantity, average_cost_paise INTO held, cost FROM stock_balance
   WHERE tenant_id = NEW.tenant_id AND branch_id = NEW.branch_id AND ingredient_id = NEW.ingredient_id FOR UPDATE;
  IF NEW.unit_cost_paise IS NOT NULL AND NEW.quantity > 0 THEN
    -- Stock below zero has no value to average with: a late receipt sets the cost.
    cost := (greatest(held, 0) * cost + NEW.quantity * NEW.unit_cost_paise) / (greatest(held, 0) + NEW.quantity);
  END IF;
  UPDATE stock_balance SET quantity = held + NEW.quantity, average_cost_paise = cost,
         low_since = CASE WHEN reorder_level IS NULL OR held + NEW.quantity > reorder_level THEN NULL ELSE coalesce(low_since, now()) END
   WHERE tenant_id = NEW.tenant_id AND branch_id = NEW.branch_id AND ingredient_id = NEW.ingredient_id;
  RETURN NULL;
END $$;

-- The ledger is append-only, also for the owner of the tables.
CREATE FUNCTION stock_movement_is_final() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN RAISE EXCEPTION 'stock movements cannot be changed or deleted; add a correcting movement' USING ERRCODE = 'check_violation'; END $$;
CREATE TRIGGER stock_movement_final BEFORE UPDATE OR DELETE ON stock_movement FOR EACH ROW EXECUTE FUNCTION stock_movement_is_final();

-- Balances change only through movements, except the reorder level.
REVOKE UPDATE ON stock_balance FROM app_user;
GRANT UPDATE (reorder_level, low_since) ON stock_balance TO app_user;

ALTER TABLE ingredient ADD CONSTRAINT name_given CHECK (length(btrim(name)) > 0);

-- Transfers
ALTER TABLE stock_transfer ADD COLUMN note text, ADD COLUMN created_by uuid, ADD COLUMN received_at timestamptz, ADD COLUMN received_by uuid,
  ADD COLUMN cancel_reason text, ADD CHECK ((status = 'RECEIVED') = (received_at IS NOT NULL)), ADD CHECK (status <> 'CANCELLED' OR cancel_reason IS NOT NULL);
CREATE TABLE stock_transfer_line (
  tenant_id uuid NOT NULL, transfer_id uuid NOT NULL, ingredient_id uuid NOT NULL,
  quantity numeric(14,3) NOT NULL CHECK (quantity > 0),
  -- The sending branch's average cost when it left, so value moves with the stock.
  unit_cost_paise numeric(16,6) NOT NULL CHECK (unit_cost_paise >= 0),
  PRIMARY KEY (tenant_id, transfer_id, ingredient_id),
  FOREIGN KEY (tenant_id, transfer_id) REFERENCES stock_transfer (tenant_id, id),
  FOREIGN KEY (tenant_id, ingredient_id) REFERENCES ingredient (tenant_id, id)
);
ALTER TABLE stock_transfer_line ENABLE ROW LEVEL SECURITY;
CREATE POLICY tenant_only ON stock_transfer_line TO app_user USING (tenant_id = current_tenant()) WITH CHECK (tenant_id = current_tenant());
CREATE POLICY platform_read ON stock_transfer_line FOR SELECT TO app_admin USING (true);
GRANT SELECT, INSERT ON stock_transfer_line TO app_user;

CREATE FUNCTION guard_transfer() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF OLD.status <> 'SENT' THEN RAISE EXCEPTION 'a % transfer cannot change', lower(OLD.status) USING ERRCODE = 'check_violation'; END IF;
  IF NEW.from_branch_id <> OLD.from_branch_id OR NEW.to_branch_id <> OLD.to_branch_id THEN RAISE EXCEPTION 'a transfer keeps its branches' USING ERRCODE = 'check_violation'; END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER stock_transfer_guard BEFORE UPDATE ON stock_transfer FOR EACH ROW EXECUTE FUNCTION guard_transfer();

-- Purchasing
ALTER TABLE supplier ADD CONSTRAINT name_given CHECK (length(btrim(name)) > 0);
ALTER TABLE purchase_order ADD COLUMN notes text, ADD COLUMN created_by uuid, ADD COLUMN cancel_reason text, ADD COLUMN version integer NOT NULL DEFAULT 0,
  ADD COLUMN updated_at timestamptz NOT NULL DEFAULT now(), ADD CHECK (status <> 'CANCELLED' OR cancel_reason IS NOT NULL);
-- The unit the order was written in, so it reads back the way it was written; quantity and cost are in base units.
ALTER TABLE purchase_order_line ADD COLUMN unit text NOT NULL DEFAULT 'g' REFERENCES unit(code);
ALTER TABLE goods_receipt_line ADD COLUMN batch_id uuid, ADD FOREIGN KEY (tenant_id, batch_id) REFERENCES stock_batch (tenant_id, id);
ALTER TABLE goods_receipt ADD COLUMN idempotency_key text, ADD CONSTRAINT one_receipt_per_key UNIQUE (tenant_id, idempotency_key);

CREATE FUNCTION guard_purchase_order() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF NOT ((OLD.status, NEW.status) IN (('DRAFT','DRAFT'),('DRAFT','SENT'),('DRAFT','CANCELLED'),('SENT','PART_RECEIVED'),('SENT','RECEIVED'),
      ('SENT','CANCELLED'),('PART_RECEIVED','PART_RECEIVED'),('PART_RECEIVED','RECEIVED'))) THEN
    RAISE EXCEPTION 'a purchase order cannot go from % to %', OLD.status, NEW.status USING ERRCODE = 'check_violation';
  END IF;
  IF NEW.status = 'CANCELLED' AND EXISTS (SELECT 1 FROM goods_receipt WHERE tenant_id = OLD.tenant_id AND purchase_order_id = OLD.id) THEN
    RAISE EXCEPTION 'goods have arrived on this order; close it instead' USING ERRCODE = 'check_violation';
  END IF;
  IF OLD.status <> 'DRAFT' AND (NEW.supplier_id <> OLD.supplier_id OR NEW.branch_id <> OLD.branch_id) THEN
    RAISE EXCEPTION 'a sent order keeps its supplier and branch' USING ERRCODE = 'check_violation';
  END IF;
  NEW.version := OLD.version + 1;
  NEW.updated_at := now();
  RETURN NEW;
END $$;
CREATE TRIGGER purchase_order_guard BEFORE UPDATE ON purchase_order FOR EACH ROW EXECUTE FUNCTION guard_purchase_order();

-- Lines change only while the order is a draft.
CREATE FUNCTION guard_purchase_line() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE s text;
BEGIN
  SELECT status INTO s FROM purchase_order WHERE tenant_id = coalesce(NEW.tenant_id, OLD.tenant_id) AND id = coalesce(NEW.purchase_order_id, OLD.purchase_order_id);
  IF s <> 'DRAFT' THEN RAISE EXCEPTION 'the lines of a sent order are fixed' USING ERRCODE = 'check_violation'; END IF;
  RETURN coalesce(NEW, OLD);
END $$;
CREATE TRIGGER purchase_line_guard BEFORE INSERT OR UPDATE OR DELETE ON purchase_order_line FOR EACH ROW EXECUTE FUNCTION guard_purchase_line();

-- Goods arrive only on a sent order, and never beyond what was ordered unless someone approved it.
CREATE FUNCTION guard_receipt_line() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  s text;
  ordered numeric;
  got numeric;
BEGIN
  SELECT p.status, l.quantity INTO s, ordered FROM purchase_order_line l JOIN purchase_order p ON p.tenant_id = l.tenant_id AND p.id = l.purchase_order_id
   WHERE l.tenant_id = NEW.tenant_id AND l.id = NEW.purchase_order_line_id FOR UPDATE OF p;
  IF s NOT IN ('SENT','PART_RECEIVED') THEN RAISE EXCEPTION 'goods can only arrive on a sent order' USING ERRCODE = 'check_violation'; END IF;
  SELECT coalesce(sum(quantity), 0) INTO got FROM goods_receipt_line WHERE tenant_id = NEW.tenant_id AND purchase_order_line_id = NEW.purchase_order_line_id;
  IF got + NEW.quantity > ordered AND NEW.over_receipt_approved_by IS NULL THEN
    RAISE EXCEPTION 'more arrived than was ordered; it needs approval' USING ERRCODE = 'check_violation';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER receipt_line_guard BEFORE INSERT ON goods_receipt_line FOR EACH ROW EXECUTE FUNCTION guard_receipt_line();
REVOKE UPDATE ON goods_receipt, goods_receipt_line FROM app_user;

-- Delivery
ALTER TABLE delivery_zone ADD COLUMN is_active boolean NOT NULL DEFAULT true, ADD CONSTRAINT zone_name UNIQUE (tenant_id, branch_id, name),
  ADD CONSTRAINT minimum_sane CHECK (minimum_order_paise >= 0), ADD CONSTRAINT eta_sane CHECK (eta_minutes BETWEEN 5 AND 240);
-- Zones are switched off, never deleted: old orders name them.
REVOKE DELETE ON delivery_zone FROM app_user;
-- One partner record per employee.
CREATE UNIQUE INDEX one_partner_per_member ON delivery_partner (tenant_id, membership_id) WHERE membership_id IS NOT NULL;
ALTER TABLE delivery ADD COLUMN zone_id uuid, ADD COLUMN cash_collected_paise bigint CHECK (cash_collected_paise >= 0),
  ADD FOREIGN KEY (tenant_id, zone_id) REFERENCES delivery_zone (tenant_id, id),
  ADD CHECK (picked_up_at IS NULL OR assigned_at IS NOT NULL), ADD CHECK (delivered_at IS NULL OR picked_up_at IS NOT NULL);

-- A delivery order says where it goes. Partner orders arrive with their own address in Phase 8.
CREATE FUNCTION delivery_address_complete(a jsonb) RETURNS boolean LANGUAGE sql IMMUTABLE AS
$$ SELECT a IS NULL OR (coalesce(a->>'name','') <> '' AND coalesce(a->>'phone','') ~ '^\+91[6-9][0-9]{9}$' AND coalesce(a->>'line1','') <> ''
   AND coalesce(a->>'city','') <> '' AND coalesce(a->>'pinCode','') ~ '^[1-9][0-9]{5}$') $$;
ALTER TABLE orders ADD CONSTRAINT delivery_address_complete CHECK (delivery_address_complete(delivery_address));

INSERT INTO notification_template (code, channel, subject, body) VALUES
 ('delivery.assigned', 'IN_APP', NULL, 'Order {number} is yours to deliver, to {area}'),
 ('delivery.ready', 'IN_APP', NULL, 'Order {number} for {area} is ready to pick up');
UPDATE notification_template SET body = '{ingredient} is low at {branch}: {quantity} left' WHERE code = 'stock.low' AND channel = 'IN_APP';

-- Managers run dispatch, which includes marking an outside service's delivery as picked up and delivered.
INSERT INTO role_permission (role_id, permission_code) SELECT id, 'delivery.perform' FROM role WHERE code = 'MANAGER' AND tenant_id IS NULL ON CONFLICT DO NOTHING;
