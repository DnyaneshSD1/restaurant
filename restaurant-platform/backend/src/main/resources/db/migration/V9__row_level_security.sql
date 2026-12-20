-- Every table with a tenant_id gets the tenant policy. db/tests fails if one is missed.
GRANT USAGE ON SCHEMA public TO app_user, app_relay, app_admin;

DO $$
DECLARE t text;
BEGIN
  FOR t IN SELECT c.table_name FROM information_schema.columns c
             JOIN information_schema.tables b USING (table_schema, table_name)
            WHERE c.table_schema = 'public' AND c.column_name = 'tenant_id' AND b.table_type = 'BASE TABLE'
  LOOP
    EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
    EXECUTE format('CREATE POLICY tenant_only ON %I TO app_user USING (tenant_id = current_tenant()) WITH CHECK (tenant_id = current_tenant())', t);
    EXECUTE format('CREATE POLICY platform_read ON %I FOR SELECT TO app_admin USING (true)', t);
  END LOOP;
END $$;

GRANT SELECT, INSERT, UPDATE ON ALL TABLES IN SCHEMA public TO app_user;
GRANT USAGE ON ALL SEQUENCES IN SCHEMA public TO app_user, app_admin;
GRANT DELETE ON membership_branch, membership_permission, role_permission, operating_hours, table_assignment,
  menu_item_addon_group, combo_component, branch_menu_item, menu_item_schedule, station_category, recipe_line,
  purchase_order_line, bill_line, provider_item_mapping, device_token, user_address, delivery_zone TO app_user;

-- Append-only or read-only for the app.
REVOKE INSERT, UPDATE ON order_event FROM app_user;
REVOKE UPDATE ON stock_movement, audit_log, invoice, credit_note, outbox_event, consumed_event, consent_record FROM app_user;
REVOKE INSERT, UPDATE ON permission, plan, plan_price, feature, plan_feature, platform_setting, order_status, order_transition,
  tax_rate, unit, notification_template, promotion, feature_flag, entitlement_override FROM app_user;

-- Restaurant names and slugs are public; only the restaurant changes its own.
ALTER TABLE tenant ENABLE ROW LEVEL SECURITY;
CREATE POLICY public_read ON tenant FOR SELECT TO app_user USING (true);
CREATE POLICY own_insert ON tenant FOR INSERT TO app_user WITH CHECK (id = current_tenant() AND status = 'PENDING');
CREATE POLICY own_update ON tenant FOR UPDATE TO app_user USING (id = current_tenant()) WITH CHECK (id = current_tenant());
-- A restaurant cannot approve or unsuspend itself.
REVOKE UPDATE ON tenant FROM app_user;
GRANT UPDATE (name, cuisines, logo_key, cover_key) ON tenant TO app_user;
REVOKE UPDATE ON onboarding_case FROM app_user;

-- Nobody becomes a platform admin through the app role.
REVOKE INSERT, UPDATE ON user_account FROM app_user;
GRANT INSERT (id, phone_e164, phone_verified_at, email, email_verified_at, full_name, theme),
      UPDATE (phone_e164, phone_verified_at, email, email_verified_at, full_name, theme, status) ON user_account TO app_user;

-- Standard roles are visible to all but belong to no restaurant.
CREATE POLICY standard_roles ON role FOR SELECT TO app_user USING (tenant_id IS NULL);
ALTER TABLE role_permission ENABLE ROW LEVEL SECURITY;
CREATE POLICY read_visible ON role_permission FOR SELECT TO app_user USING (EXISTS (SELECT 1 FROM role r WHERE r.id = role_id));
CREATE POLICY insert_own ON role_permission FOR INSERT TO app_user WITH CHECK (EXISTS (SELECT 1 FROM role r WHERE r.id = role_id AND r.tenant_id = current_tenant()));
CREATE POLICY delete_own ON role_permission FOR DELETE TO app_user USING (EXISTS (SELECT 1 FROM role r WHERE r.id = role_id AND r.tenant_id = current_tenant()));
REVOKE UPDATE ON role_permission FROM app_user;

-- A signed-in person sees their own records across restaurants, read-only.
CREATE POLICY own_membership ON membership FOR SELECT TO app_user USING (user_id = current_app_user());
CREATE POLICY own_customer ON customer FOR SELECT TO app_user USING (user_id = current_app_user());
CREATE POLICY own_notification ON notification FOR SELECT TO app_user USING (user_id = current_app_user());
CREATE POLICY own_orders ON orders FOR SELECT TO app_user USING (EXISTS
  (SELECT 1 FROM customer c WHERE c.tenant_id = orders.tenant_id AND c.id = orders.customer_id AND c.user_id = current_app_user()));
CREATE POLICY own_order_items ON order_item FOR SELECT TO app_user USING (EXISTS
  (SELECT 1 FROM orders o JOIN customer c ON c.tenant_id = o.tenant_id AND c.id = o.customer_id
    WHERE o.tenant_id = order_item.tenant_id AND o.id = order_item.order_id AND c.user_id = current_app_user()));

-- The relay reads and marks the outbox, and nothing else.
GRANT SELECT, UPDATE (published_at) ON outbox_event TO app_relay;
CREATE POLICY relay_all ON outbox_event TO app_relay USING (true) WITH CHECK (true);

-- Super Admin reads everything except secrets, and changes only platform records.
GRANT SELECT ON ALL TABLES IN SCHEMA public TO app_admin;
REVOKE SELECT ON credential, mfa_factor, user_session FROM app_admin;
CREATE POLICY platform_read ON tenant FOR SELECT TO app_admin USING (true);
CREATE POLICY platform_read ON role_permission FOR SELECT TO app_admin USING (true);
GRANT UPDATE (status) ON tenant TO app_admin;
CREATE POLICY platform_status ON tenant FOR UPDATE TO app_admin USING (true) WITH CHECK (true);
GRANT INSERT ON tenant, onboarding_case TO app_admin;
CREATE POLICY platform_create ON tenant FOR INSERT TO app_admin WITH CHECK (true);
GRANT INSERT, UPDATE ON plan, plan_price, plan_feature, platform_setting, promotion, feature_flag, notification_template, tax_rate TO app_admin;
GRANT DELETE ON plan_feature TO app_admin;
DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['onboarding_case','subscription','entitlement_override','support_ticket','platform_invoice'] LOOP
    EXECUTE format('GRANT INSERT, UPDATE ON %I TO app_admin', t);
    EXECUTE format('CREATE POLICY platform_write ON %I TO app_admin USING (true) WITH CHECK (true)', t);
  END LOOP;
  FOREACH t IN ARRAY ARRAY['audit_log','outbox_event','invitation'] LOOP
    EXECUTE format('GRANT INSERT ON %I TO app_admin', t);
    EXECUTE format('CREATE POLICY platform_insert ON %I FOR INSERT TO app_admin WITH CHECK (true)', t);
  END LOOP;
END $$;

-- Lookups that must run before the tenant is known. Each returns one match or nothing.
CREATE FUNCTION resolve_qr(p_public_id text) RETURNS TABLE (tenant_id uuid, branch_id uuid, table_id uuid)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = public, pg_temp AS $$
  SELECT q.tenant_id, q.branch_id, q.table_id FROM qr_code q JOIN tenant t ON t.id = q.tenant_id
   WHERE q.public_id = p_public_id AND q.revoked_at IS NULL AND t.status = 'ACTIVE' $$;
CREATE FUNCTION resolve_gateway(p_public_id text) RETURNS TABLE (tenant_id uuid, gateway_account_id uuid)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = public, pg_temp AS $$
  SELECT g.tenant_id, g.id FROM gateway_account g WHERE g.public_id = p_public_id AND g.status <> 'DISABLED' $$;
CREATE FUNCTION resolve_provider(p_public_id text) RETURNS TABLE (tenant_id uuid, connection_id uuid)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = public, pg_temp AS $$
  SELECT c.tenant_id, c.id FROM provider_connection c WHERE c.public_id = p_public_id AND c.status = 'ACTIVE' $$;
CREATE FUNCTION resolve_invitation(p_token_hash bytea) RETURNS TABLE (tenant_id uuid, invitation_id uuid)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = public, pg_temp AS $$
  SELECT i.tenant_id, i.id FROM invitation i WHERE i.token_hash = p_token_hash
     AND i.accepted_at IS NULL AND i.revoked_at IS NULL AND i.expires_at > now() $$;
REVOKE EXECUTE ON FUNCTION resolve_qr, resolve_gateway, resolve_provider, resolve_invitation FROM PUBLIC;
GRANT EXECUTE ON FUNCTION resolve_qr, resolve_gateway, resolve_provider, resolve_invitation TO app_user;

-- Platform-level events and audit rows have no tenant.
CREATE POLICY platform_rows ON outbox_event FOR INSERT TO app_user WITH CHECK (tenant_id IS NULL);
CREATE POLICY platform_rows ON audit_log FOR INSERT TO app_user WITH CHECK (tenant_id IS NULL);
GRANT INSERT, UPDATE ON webhook_event TO app_admin;
CREATE POLICY platform_write ON webhook_event TO app_admin USING (tenant_id IS NULL) WITH CHECK (tenant_id IS NULL);

-- Restaurant requests can read their subscription but never write it, so a bug
-- there cannot grant a plan. The subscription module writes through app_admin.
REVOKE INSERT, UPDATE ON subscription, platform_invoice FROM app_user;

-- role.id is global because standard roles are shared, so check the owner here.
CREATE FUNCTION guard_role_owner() RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER SET search_path = public, pg_temp AS $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM role r WHERE r.id = NEW.role_id AND (r.tenant_id IS NULL OR r.tenant_id = NEW.tenant_id)) THEN
    RAISE EXCEPTION 'Role does not belong to this restaurant' USING ERRCODE = 'check_violation';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER membership_role BEFORE INSERT OR UPDATE OF role_id ON membership FOR EACH ROW EXECUTE FUNCTION guard_role_owner();
CREATE TRIGGER invitation_role BEFORE INSERT OR UPDATE OF role_id ON invitation FOR EACH ROW EXECUTE FUNCTION guard_role_owner();
