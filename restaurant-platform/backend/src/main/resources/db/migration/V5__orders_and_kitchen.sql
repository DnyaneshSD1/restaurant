CREATE TABLE order_status (code text PRIMARY KEY, position smallint NOT NULL UNIQUE, leaves_queue boolean NOT NULL);
INSERT INTO order_status VALUES
 ('CREATED',1,false),('CONFIRMED',2,false),('ACCEPTED',3,false),('PREPARING',4,false),('READY',5,false),
 ('OUT_FOR_DELIVERY',6,false),('DELIVERED',7,false),('COMPLETED',8,true),
 ('CANCELLED',9,true),('REJECTED',10,true),('REFUNDED',11,true);
-- The only allowed moves. The API reads this table; a trigger enforces it.
CREATE TABLE order_transition (
  fulfilment text NOT NULL CHECK (fulfilment IN ('DINE_IN','TAKEAWAY','DELIVERY')),
  from_status text NOT NULL REFERENCES order_status(code),
  to_status text NOT NULL REFERENCES order_status(code),
  permission_code text NOT NULL,
  needs_reason boolean NOT NULL DEFAULT false,
  PRIMARY KEY (fulfilment, from_status, to_status)
);

CREATE TABLE orders (
  id uuid NOT NULL DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL, branch_id uuid NOT NULL,
  customer_id uuid, table_session_id uuid, submitted_by uuid,
  number text NOT NULL,
  fulfilment text NOT NULL CHECK (fulfilment IN ('DINE_IN','TAKEAWAY','DELIVERY')),
  source text NOT NULL CHECK (source IN ('QR','CUSTOMER_APP','CUSTOMER_WEB','WAITER','POS','ZOMATO','SWIGGY','OTHER_PARTNER')),
  external_ref text,
  status text NOT NULL DEFAULT 'CREATED' REFERENCES order_status(code),
  status_reason text,
  payment_status text NOT NULL DEFAULT 'UNPAID'
    CHECK (payment_status IN ('UNPAID','SETTLED_OFFLINE','PARTIALLY_PAID','PAID','PARTIALLY_REFUNDED','REFUNDED')),
  tax_treatment text NOT NULL CHECK (tax_treatment IN ('RESTAURANT_PAYS','OPERATOR_PAYS','COMPOSITION','UNREGISTERED')),
  priority smallint NOT NULL DEFAULT 0, delivery_address jsonb, notes text,
  subtotal_paise bigint NOT NULL CHECK (subtotal_paise >= 0),
  discount_paise bigint NOT NULL DEFAULT 0 CHECK (discount_paise BETWEEN 0 AND subtotal_paise),
  tax_paise bigint NOT NULL CHECK (tax_paise >= 0),
  delivery_paise bigint NOT NULL DEFAULT 0 CHECK (delivery_paise >= 0),
  total_paise bigint GENERATED ALWAYS AS (subtotal_paise - discount_paise + tax_paise + delivery_paise) STORED,
  idempotency_key text NOT NULL,
  version integer NOT NULL DEFAULT 0,
  created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (tenant_id, id),
  UNIQUE (tenant_id, branch_id, number), UNIQUE (tenant_id, idempotency_key),
  FOREIGN KEY (tenant_id, branch_id) REFERENCES branch (tenant_id, id),
  FOREIGN KEY (tenant_id, customer_id) REFERENCES customer (tenant_id, id),
  FOREIGN KEY (tenant_id, table_session_id) REFERENCES table_session (tenant_id, id),
  FOREIGN KEY (tenant_id, submitted_by) REFERENCES membership (tenant_id, id),
  CHECK (fulfilment <> 'DELIVERY' OR source IN ('ZOMATO','SWIGGY','OTHER_PARTNER') OR delivery_address IS NOT NULL)
);
CREATE UNIQUE INDEX orders_external ON orders (tenant_id, source, external_ref) WHERE external_ref IS NOT NULL;
CREATE INDEX orders_live ON orders (tenant_id, branch_id, created_at) WHERE status NOT IN ('COMPLETED','CANCELLED','REJECTED','REFUNDED');
CREATE INDEX orders_by_day ON orders (tenant_id, branch_id, created_at DESC);
CREATE INDEX orders_by_customer ON orders (tenant_id, customer_id, created_at DESC);

CREATE TABLE order_item (
  id uuid NOT NULL DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL, order_id uuid NOT NULL,
  menu_item_id uuid NOT NULL, variant_id uuid,
  name text NOT NULL, quantity smallint NOT NULL CHECK (quantity > 0),
  unit_paise bigint NOT NULL CHECK (unit_paise >= 0), tax_bps integer NOT NULL,
  choices jsonb NOT NULL DEFAULT '[]', instructions text,
  line_paise bigint GENERATED ALWAYS AS (unit_paise * quantity) STORED,
  -- Progress of one dish. The order itself keeps the single status field.
  prep text NOT NULL DEFAULT 'WAITING' CHECK (prep IN ('WAITING','PREPARING','PREPARED','CANCELLED')),
  prep_started_at timestamptz, prepared_at timestamptz,
  PRIMARY KEY (tenant_id, id),
  FOREIGN KEY (tenant_id, order_id) REFERENCES orders (tenant_id, id),
  FOREIGN KEY (tenant_id, menu_item_id) REFERENCES menu_item (tenant_id, id),
  FOREIGN KEY (tenant_id, variant_id) REFERENCES menu_item_variant (tenant_id, id)
);
CREATE INDEX ON order_item (tenant_id, order_id);
CREATE INDEX ON order_item (tenant_id, menu_item_id);

-- Written by trigger only; nobody can update or delete it.
CREATE TABLE order_event (
  tenant_id uuid NOT NULL, order_id uuid NOT NULL, seq integer NOT NULL,
  from_status text, to_status text NOT NULL, reason text, actor_user_id uuid,
  at timestamptz NOT NULL DEFAULT clock_timestamp(),
  PRIMARY KEY (tenant_id, order_id, seq),
  FOREIGN KEY (tenant_id, order_id) REFERENCES orders (tenant_id, id)
);

CREATE FUNCTION guard_order_status() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE t order_transition;
BEGIN
  IF TG_OP = 'INSERT' THEN
    IF NEW.status <> 'CREATED' THEN
      RAISE EXCEPTION 'A new order must start as CREATED' USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
  END IF;
  IF NEW.status = OLD.status THEN RETURN NEW; END IF;
  SELECT * INTO t FROM order_transition
   WHERE fulfilment = OLD.fulfilment AND from_status = OLD.status AND to_status = NEW.status;
  IF NOT FOUND THEN
    RAISE EXCEPTION 'A % order cannot move from % to %', OLD.fulfilment, OLD.status, NEW.status USING ERRCODE = 'check_violation';
  END IF;
  IF t.needs_reason AND coalesce(trim(NEW.status_reason), '') = '' THEN
    RAISE EXCEPTION 'Moving to % needs a reason', NEW.status USING ERRCODE = 'check_violation';
  END IF;
  NEW.version := OLD.version + 1;
  NEW.updated_at := now();
  RETURN NEW;
END $$;
CREATE TRIGGER orders_guard BEFORE INSERT OR UPDATE OF status ON orders FOR EACH ROW EXECUTE FUNCTION guard_order_status();

-- Runs as the table owner so the app role needs no INSERT right on the history.
CREATE FUNCTION record_order_event() RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER SET search_path = public, pg_temp AS $$
BEGIN
  IF TG_OP = 'UPDATE' AND NEW.status = OLD.status THEN RETURN NULL; END IF;
  INSERT INTO order_event (tenant_id, order_id, seq, from_status, to_status, reason, actor_user_id)
  SELECT NEW.tenant_id, NEW.id, coalesce(max(e.seq), 0) + 1,
         CASE WHEN TG_OP = 'UPDATE' THEN OLD.status END, NEW.status, NEW.status_reason, current_app_user()
    FROM order_event e WHERE e.tenant_id = NEW.tenant_id AND e.order_id = NEW.id;
  RETURN NULL;
END $$;
CREATE TRIGGER orders_history AFTER INSERT OR UPDATE OF status ON orders FOR EACH ROW EXECUTE FUNCTION record_order_event();

CREATE TABLE kitchen_station (
  id uuid NOT NULL DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL, branch_id uuid NOT NULL, name text NOT NULL,
  PRIMARY KEY (tenant_id, id), UNIQUE (tenant_id, branch_id, name),
  FOREIGN KEY (tenant_id, branch_id) REFERENCES branch (tenant_id, id)
);
CREATE TABLE station_category (
  tenant_id uuid NOT NULL, station_id uuid NOT NULL, category_id uuid NOT NULL,
  PRIMARY KEY (tenant_id, station_id, category_id),
  FOREIGN KEY (tenant_id, station_id) REFERENCES kitchen_station (tenant_id, id),
  FOREIGN KEY (tenant_id, category_id) REFERENCES menu_category (tenant_id, id)
);
CREATE TABLE order_number_counter (
  tenant_id uuid NOT NULL, branch_id uuid NOT NULL, business_date date NOT NULL, last_no integer NOT NULL,
  PRIMARY KEY (tenant_id, branch_id, business_date),
  FOREIGN KEY (tenant_id, branch_id) REFERENCES branch (tenant_id, id)
);
CREATE TABLE review (
  id uuid NOT NULL DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL, order_id uuid NOT NULL, customer_id uuid NOT NULL,
  rating smallint NOT NULL CHECK (rating BETWEEN 1 AND 5), body text,
  status text NOT NULL DEFAULT 'PUBLISHED' CHECK (status IN ('PUBLISHED','HIDDEN')),
  created_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (tenant_id, id), UNIQUE (tenant_id, order_id),
  FOREIGN KEY (tenant_id, order_id) REFERENCES orders (tenant_id, id),
  FOREIGN KEY (tenant_id, customer_id) REFERENCES customer (tenant_id, id)
);
