-- Phase 2. The applicant follows their own registration before it is approved.
ALTER TABLE onboarding_case
  ADD COLUMN applicant_user_id uuid REFERENCES user_account(id),
  ADD COLUMN plan_code text REFERENCES plan(code),
  ADD COLUMN cycle text CHECK (cycle IN ('MONTHLY','ANNUAL')),
  ADD COLUMN created_at timestamptz NOT NULL DEFAULT now();
CREATE INDEX ON onboarding_case (status, created_at);
CREATE POLICY own_case ON onboarding_case FOR SELECT TO app_user USING (applicant_user_id = current_app_user());

INSERT INTO platform_setting VALUES
  ('onboarding.needs_approval', 'true', 'Whether Super Admin approves each self-service registration');

-- A Super Admin opens one restaurant at a time, with a reason and an end time.
CREATE TABLE admin_access_grant (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  tenant_id uuid NOT NULL REFERENCES tenant(id),
  admin_user_id uuid NOT NULL REFERENCES user_account(id),
  reason text NOT NULL CHECK (length(trim(reason)) >= 10),
  created_at timestamptz NOT NULL DEFAULT now(),
  expires_at timestamptz NOT NULL CHECK (expires_at > created_at)
);
CREATE INDEX ON admin_access_grant (admin_user_id, tenant_id, expires_at);
ALTER TABLE admin_access_grant ENABLE ROW LEVEL SECURITY;
CREATE POLICY tenant_only ON admin_access_grant FOR SELECT TO app_user USING (tenant_id = current_tenant());
CREATE POLICY platform_write ON admin_access_grant TO app_admin USING (true) WITH CHECK (true);
GRANT SELECT ON admin_access_grant TO app_user;
GRANT SELECT, INSERT ON admin_access_grant TO app_admin;

-- Approving or creating a restaurant sets up its owner, first branch and subscription.
DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['branch','tax_registration','membership','subscription_branch'] LOOP
    EXECUTE format('GRANT INSERT ON %I TO app_admin', t);
    EXECUTE format('CREATE POLICY platform_insert ON %I FOR INSERT TO app_admin WITH CHECK (true)', t);
  END LOOP;
END $$;

-- Factors and sessions may be removed by their owner.
GRANT DELETE ON mfa_factor TO app_user;

-- Erasure reaches every restaurant at once, which the app role cannot do, so it runs
-- as the owner and acts only on the signed-in person. Orders and invoices stay, because
-- tax law needs them, but no longer lead back to anyone.
CREATE FUNCTION erase_current_user() RETURNS void
LANGUAGE plpgsql SECURITY DEFINER SET search_path = public, pg_temp AS $$
DECLARE me uuid := current_app_user();
BEGIN
  IF me IS NULL THEN RAISE EXCEPTION 'No signed-in user' USING ERRCODE = 'insufficient_privilege'; END IF;
  IF EXISTS (
    SELECT 1 FROM membership m JOIN role r ON r.id = m.role_id JOIN tenant t ON t.id = m.tenant_id
     WHERE m.user_id = me AND m.status = 'ACTIVE' AND r.code = 'OWNER' AND r.tenant_id IS NULL AND t.status <> 'CLOSED'
       AND NOT EXISTS (SELECT 1 FROM membership o WHERE o.tenant_id = m.tenant_id AND o.role_id = m.role_id
                        AND o.status = 'ACTIVE' AND o.user_id <> me)) THEN
    RAISE EXCEPTION 'Only owner of an open restaurant' USING ERRCODE = 'check_violation', CONSTRAINT = 'last_owner';
  END IF;
  UPDATE customer SET display_name = NULL, notes = NULL WHERE user_id = me;
  UPDATE orders o SET delivery_address = jsonb_build_object('erased', true) FROM customer c
   WHERE c.tenant_id = o.tenant_id AND c.id = o.customer_id AND c.user_id = me AND o.delivery_address IS NOT NULL;
  UPDATE membership SET status = 'DEACTIVATED' WHERE user_id = me;
  UPDATE onboarding_case SET owner_name = 'Erased', owner_email = 'erased', owner_phone = 'erased' WHERE applicant_user_id = me;
  UPDATE user_session SET revoked_at = now(), revoke_reason = 'ERASED', device_name = NULL WHERE user_id = me AND revoked_at IS NULL;
  DELETE FROM credential WHERE user_id = me;
  DELETE FROM mfa_factor WHERE user_id = me;
  DELETE FROM user_address WHERE user_id = me;
  DELETE FROM device_token WHERE user_id = me;
  DELETE FROM notification WHERE user_id = me;
  UPDATE user_account SET status = 'ERASED', phone_e164 = NULL, phone_verified_at = NULL, email = NULL,
         email_verified_at = NULL, full_name = NULL WHERE id = me;
END $$;
REVOKE EXECUTE ON FUNCTION erase_current_user FROM PUBLIC;
GRANT EXECUTE ON FUNCTION erase_current_user TO app_user;

INSERT INTO notification_template (code, channel, subject, body) VALUES
 ('auth.code','SMS',NULL,'{code} is your sign-in code. It is valid for 5 minutes. Do not share it with anyone.'),
 ('auth.reset','EMAIL','Set a new password','Use this link within 30 minutes to set a new password: {link}. If you did not ask for it, ignore this email.'),
 ('member.invited','EMAIL','You are invited to join {restaurant}','{restaurant} invited you. Accept within 7 days and choose your password: {link}'),
 ('registration.approved','EMAIL','{restaurant} is approved','You can now sign in and finish setting up {restaurant}.'),
 ('registration.rejected','EMAIL','About your registration for {restaurant}','We could not approve {restaurant}. Reason: {reason}');

-- What a session may do. CHOOSING and MFA_SETUP are half-way states with no access to data.
ALTER TABLE user_session
  ADD COLUMN kind text NOT NULL DEFAULT 'CUSTOMER' CHECK (kind IN ('CUSTOMER','STAFF','PLATFORM','CHOOSING','MFA_SETUP')),
  ADD COLUMN active_tenant_id uuid REFERENCES tenant(id),
  ADD COLUMN proof text NOT NULL DEFAULT 'CODE' CHECK (proof IN ('CODE','PASSWORD','STAFF_PASSWORD')),
  ADD COLUMN mfa_passed boolean NOT NULL DEFAULT false,
  ADD COLUMN rotated_at timestamptz NOT NULL DEFAULT now(),
  ADD CHECK ((kind = 'STAFF') = (active_tenant_id IS NOT NULL)),
  ADD CHECK (kind <> 'PLATFORM' OR (proof = 'PASSWORD' AND mfa_passed));
CREATE INDEX ON user_session (active_tenant_id) WHERE revoked_at IS NULL;
-- Suspending a restaurant ends its sessions. Super Admin never sees the token hashes.
GRANT SELECT (id, user_id, active_tenant_id, revoked_at), UPDATE (revoked_at, revoke_reason) ON user_session TO app_admin;
INSERT INTO feature_flag (key, enabled) VALUES ('discovery.enabled', false);
UPDATE platform_setting SET description = v.text FROM (VALUES
  ('subscription.trial_days', 'Length of a free trial, in days (at least 1)'),
  ('otp.ttl_seconds', 'How long a one-time code is valid, in seconds'),
  ('admin.access_minutes', 'How long Super Admin access to one restaurant lasts, in minutes')) v(key, text) WHERE platform_setting.key = v.key;
