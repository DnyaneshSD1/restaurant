-- Phase 3. Pictures are checked and re-encoded by the API before they are stored.
CREATE TABLE upload (
  id uuid NOT NULL DEFAULT gen_random_uuid(), tenant_id uuid NOT NULL REFERENCES tenant(id),
  object_key text NOT NULL UNIQUE, width integer NOT NULL, height integer NOT NULL, bytes integer NOT NULL,
  created_by uuid NOT NULL REFERENCES user_account(id), created_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (tenant_id, id)
);
ALTER TABLE upload ENABLE ROW LEVEL SECURITY;
CREATE POLICY tenant_only ON upload TO app_user USING (tenant_id = current_tenant()) WITH CHECK (tenant_id = current_tenant());
GRANT SELECT, INSERT ON upload TO app_user;

-- A variant that was sold stays for the record and leaves the menu.
ALTER TABLE menu_item_variant ADD COLUMN archived_at timestamptz, ADD COLUMN position smallint NOT NULL DEFAULT 0;
ALTER TABLE menu_item_variant DROP CONSTRAINT menu_item_variant_tenant_id_menu_item_id_name_key;
CREATE UNIQUE INDEX one_live_variant_name ON menu_item_variant (tenant_id, menu_item_id, lower(name)) WHERE archived_at IS NULL;
CREATE UNIQUE INDEX one_live_item_name ON menu_item (tenant_id, category_id, lower(name)) WHERE archived_at IS NULL;
ALTER TABLE addon ADD COLUMN position smallint NOT NULL DEFAULT 0;
GRANT DELETE ON addon TO app_user;

ALTER TABLE invitation ADD COLUMN branch_ids uuid[] NOT NULL DEFAULT '{}', ADD COLUMN created_at timestamptz NOT NULL DEFAULT now();
ALTER TABLE membership ADD COLUMN version integer NOT NULL DEFAULT 0;
CREATE INDEX ON orders (tenant_id, table_session_id);
ALTER TABLE order_item ADD COLUMN position smallint NOT NULL DEFAULT 0; -- lines stay in the order they were asked for
ALTER TABLE support_ticket ADD COLUMN resolved_at timestamptz;

-- A customer names a branch before any restaurant is known. Closed branches resolve to nothing.
CREATE FUNCTION resolve_branch(p_branch_id uuid) RETURNS TABLE (tenant_id uuid)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = public, pg_temp AS $$
  SELECT b.tenant_id FROM branch b JOIN tenant t ON t.id = b.tenant_id
   WHERE b.id = p_branch_id AND b.status = 'OPEN' AND t.status = 'ACTIVE' $$;
-- Lets a customer open their own order without naming the restaurant.
CREATE FUNCTION resolve_my_order(p_order_id uuid) RETURNS TABLE (tenant_id uuid)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = public, pg_temp AS $$
  SELECT o.tenant_id FROM orders o JOIN customer c ON c.tenant_id = o.tenant_id AND c.id = o.customer_id
   WHERE o.id = p_order_id AND c.user_id = current_app_user() $$;
REVOKE EXECUTE ON FUNCTION resolve_branch, resolve_my_order FROM PUBLIC;
GRANT EXECUTE ON FUNCTION resolve_branch, resolve_my_order TO app_user;

-- A customer may take back an order nobody has confirmed. Staff rules stay in order_transition.
-- Refunds need the payment module, so nothing can reach REFUNDED before Phase 6 through the API.

INSERT INTO notification_template (code, channel, subject, body) VALUES
 ('member.invited','SMS',NULL,'{restaurant} invited you to join the team. Accept within 7 days: {link}'),
 ('auth.reset','SMS',NULL,'Set a new password within 30 minutes: {link}');

-- One company may run two brands on one GSTIN, and nobody may block a number by typing it first.
ALTER TABLE tax_registration DROP CONSTRAINT tax_registration_gstin_key, ADD UNIQUE (tenant_id, gstin);
