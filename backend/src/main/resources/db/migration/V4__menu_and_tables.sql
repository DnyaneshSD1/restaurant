CREATE TABLE tax_rate (
  code text NOT NULL, valid_from date NOT NULL,
  rate_bps integer NOT NULL CHECK (rate_bps BETWEEN 0 AND 10000),
  input_credit boolean NOT NULL, description text NOT NULL,
  PRIMARY KEY (code, valid_from)
);
CREATE TABLE menu_category (
  id uuid NOT NULL DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL REFERENCES tenant(id),
  name text NOT NULL, position integer NOT NULL DEFAULT 0, is_visible boolean NOT NULL DEFAULT true,
  PRIMARY KEY (tenant_id, id), UNIQUE (tenant_id, name)
);
CREATE TABLE menu_item (
  id uuid NOT NULL DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL, category_id uuid NOT NULL,
  name text NOT NULL, description text, image_key text,
  diet text NOT NULL CHECK (diet IN ('VEG','NON_VEG','EGG','VEGAN')),
  allergens text[] NOT NULL DEFAULT '{}',
  price_paise bigint NOT NULL CHECK (price_paise >= 0),
  tax_code text NOT NULL, is_combo boolean NOT NULL DEFAULT false,
  is_visible boolean NOT NULL DEFAULT true, archived_at timestamptz,
  version integer NOT NULL DEFAULT 0,
  PRIMARY KEY (tenant_id, id),
  FOREIGN KEY (tenant_id, category_id) REFERENCES menu_category (tenant_id, id)
);
CREATE INDEX ON menu_item (tenant_id, category_id) WHERE archived_at IS NULL;
CREATE TABLE menu_item_variant (
  id uuid NOT NULL DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL, menu_item_id uuid NOT NULL,
  name text NOT NULL, price_paise bigint NOT NULL CHECK (price_paise >= 0),
  PRIMARY KEY (tenant_id, id), UNIQUE (tenant_id, menu_item_id, name),
  FOREIGN KEY (tenant_id, menu_item_id) REFERENCES menu_item (tenant_id, id)
);
CREATE TABLE addon_group (
  id uuid NOT NULL DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL REFERENCES tenant(id),
  name text NOT NULL, min_choices smallint NOT NULL DEFAULT 0, max_choices smallint NOT NULL DEFAULT 1,
  PRIMARY KEY (tenant_id, id), CHECK (min_choices >= 0 AND max_choices >= greatest(min_choices, 1))
);
CREATE TABLE addon (
  id uuid NOT NULL DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL, addon_group_id uuid NOT NULL,
  name text NOT NULL, price_paise bigint NOT NULL DEFAULT 0 CHECK (price_paise >= 0),
  is_available boolean NOT NULL DEFAULT true,
  PRIMARY KEY (tenant_id, id),
  FOREIGN KEY (tenant_id, addon_group_id) REFERENCES addon_group (tenant_id, id)
);
CREATE TABLE menu_item_addon_group (
  tenant_id uuid NOT NULL, menu_item_id uuid NOT NULL, addon_group_id uuid NOT NULL,
  PRIMARY KEY (tenant_id, menu_item_id, addon_group_id),
  FOREIGN KEY (tenant_id, menu_item_id) REFERENCES menu_item (tenant_id, id),
  FOREIGN KEY (tenant_id, addon_group_id) REFERENCES addon_group (tenant_id, id)
);
CREATE TABLE combo_component (
  tenant_id uuid NOT NULL, combo_item_id uuid NOT NULL, component_item_id uuid NOT NULL,
  quantity smallint NOT NULL CHECK (quantity > 0),
  PRIMARY KEY (tenant_id, combo_item_id, component_item_id),
  FOREIGN KEY (tenant_id, combo_item_id) REFERENCES menu_item (tenant_id, id),
  FOREIGN KEY (tenant_id, component_item_id) REFERENCES menu_item (tenant_id, id),
  CHECK (combo_item_id <> component_item_id)
);
-- Branch price and availability. No row means the restaurant default applies.
CREATE TABLE branch_menu_item (
  tenant_id uuid NOT NULL, branch_id uuid NOT NULL, menu_item_id uuid NOT NULL,
  price_paise bigint CHECK (price_paise >= 0),
  is_available boolean NOT NULL DEFAULT true, sold_out_until timestamptz,
  PRIMARY KEY (tenant_id, branch_id, menu_item_id),
  FOREIGN KEY (tenant_id, branch_id) REFERENCES branch (tenant_id, id),
  FOREIGN KEY (tenant_id, menu_item_id) REFERENCES menu_item (tenant_id, id)
);
-- AVAILABILITY limits when an item is sold; PRICE is happy-hour pricing.
CREATE TABLE menu_item_schedule (
  id uuid NOT NULL DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL, menu_item_id uuid NOT NULL, branch_id uuid,
  kind text NOT NULL CHECK (kind IN ('AVAILABILITY','PRICE')),
  weekdays smallint[] NOT NULL, starts time NOT NULL, ends time NOT NULL,
  price_paise bigint CHECK (price_paise >= 0),
  PRIMARY KEY (tenant_id, id),
  FOREIGN KEY (tenant_id, menu_item_id) REFERENCES menu_item (tenant_id, id),
  FOREIGN KEY (tenant_id, branch_id) REFERENCES branch (tenant_id, id),
  CHECK ((kind = 'PRICE') = (price_paise IS NOT NULL))
);

CREATE TABLE dining_table (
  id uuid NOT NULL DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL, branch_id uuid NOT NULL,
  label text NOT NULL, seats smallint NOT NULL CHECK (seats > 0), area text,
  is_active boolean NOT NULL DEFAULT true,
  PRIMARY KEY (tenant_id, id), UNIQUE (tenant_id, branch_id, label),
  UNIQUE (tenant_id, branch_id, id),
  FOREIGN KEY (tenant_id, branch_id) REFERENCES branch (tenant_id, id)
);
CREATE TABLE table_assignment (
  tenant_id uuid NOT NULL, table_id uuid NOT NULL, membership_id uuid NOT NULL,
  assigned_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (tenant_id, table_id, membership_id),
  FOREIGN KEY (tenant_id, table_id) REFERENCES dining_table (tenant_id, id),
  FOREIGN KEY (tenant_id, membership_id) REFERENCES membership (tenant_id, id)
);
-- public_id is random and is all that the printed code reveals.
CREATE TABLE qr_code (
  id uuid NOT NULL DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL REFERENCES tenant(id),
  branch_id uuid, table_id uuid,
  public_id text NOT NULL UNIQUE CHECK (length(public_id) >= 22),
  design jsonb NOT NULL DEFAULT '{}',
  created_at timestamptz NOT NULL DEFAULT now(), revoked_at timestamptz,
  PRIMARY KEY (tenant_id, id),
  FOREIGN KEY (tenant_id, branch_id) REFERENCES branch (tenant_id, id),
  FOREIGN KEY (tenant_id, branch_id, table_id) REFERENCES dining_table (tenant_id, branch_id, id),
  CHECK (table_id IS NULL OR branch_id IS NOT NULL)
);
CREATE UNIQUE INDEX one_live_qr ON qr_code (tenant_id, branch_id, table_id) NULLS NOT DISTINCT WHERE revoked_at IS NULL;
CREATE TABLE table_session (
  id uuid NOT NULL DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL, branch_id uuid NOT NULL, table_id uuid NOT NULL,
  opened_at timestamptz NOT NULL DEFAULT now(), closed_at timestamptz,
  PRIMARY KEY (tenant_id, id),
  FOREIGN KEY (tenant_id, branch_id, table_id) REFERENCES dining_table (tenant_id, branch_id, id)
);
CREATE UNIQUE INDEX one_open_session ON table_session (tenant_id, table_id) WHERE closed_at IS NULL;
