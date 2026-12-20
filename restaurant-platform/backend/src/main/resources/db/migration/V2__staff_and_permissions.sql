CREATE TABLE permission (
  code text PRIMARY KEY CHECK (code ~ '^[a-z_]+\.[a-z_]+$'),
  description text NOT NULL
);
-- Standard roles have tenant_id NULL. A restaurant may add its own.
CREATE TABLE role (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  tenant_id uuid REFERENCES tenant(id),
  code text NOT NULL,
  name text NOT NULL,
  home_screen text NOT NULL CHECK (home_screen IN ('PORTAL','WAITER','KITCHEN','TILL','DELIVERY')),
  all_branches boolean NOT NULL DEFAULT false,
  UNIQUE NULLS NOT DISTINCT (tenant_id, code)
);
CREATE TABLE role_permission (
  role_id uuid NOT NULL REFERENCES role(id) ON DELETE CASCADE,
  permission_code text NOT NULL REFERENCES permission(code),
  PRIMARY KEY (role_id, permission_code)
);
CREATE TABLE membership (
  id uuid NOT NULL DEFAULT gen_random_uuid(),
  tenant_id uuid NOT NULL REFERENCES tenant(id),
  user_id uuid NOT NULL REFERENCES user_account(id),
  role_id uuid NOT NULL REFERENCES role(id),
  status text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('INVITED','ACTIVE','DEACTIVATED')),
  created_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (tenant_id, id),
  UNIQUE (tenant_id, user_id)
);
CREATE INDEX ON membership (user_id);
CREATE TABLE membership_branch (
  tenant_id uuid NOT NULL, membership_id uuid NOT NULL, branch_id uuid NOT NULL,
  PRIMARY KEY (tenant_id, membership_id, branch_id),
  FOREIGN KEY (tenant_id, membership_id) REFERENCES membership (tenant_id, id) ON DELETE CASCADE,
  FOREIGN KEY (tenant_id, branch_id) REFERENCES branch (tenant_id, id)
);
-- A grant or denial for one person, on top of the role.
CREATE TABLE membership_permission (
  tenant_id uuid NOT NULL, membership_id uuid NOT NULL,
  permission_code text NOT NULL REFERENCES permission(code),
  granted boolean NOT NULL,
  PRIMARY KEY (tenant_id, membership_id, permission_code),
  FOREIGN KEY (tenant_id, membership_id) REFERENCES membership (tenant_id, id) ON DELETE CASCADE
);
CREATE TABLE invitation (
  id uuid NOT NULL DEFAULT gen_random_uuid(),
  tenant_id uuid NOT NULL REFERENCES tenant(id),
  role_id uuid NOT NULL REFERENCES role(id),
  phone_e164 text, email text,
  token_hash bytea NOT NULL UNIQUE,
  expires_at timestamptz NOT NULL, accepted_at timestamptz, revoked_at timestamptz,
  PRIMARY KEY (tenant_id, id),
  CHECK (phone_e164 IS NOT NULL OR email IS NOT NULL)
);
CREATE TABLE attendance (
  id uuid NOT NULL DEFAULT gen_random_uuid(),
  tenant_id uuid NOT NULL, membership_id uuid NOT NULL, branch_id uuid NOT NULL,
  clock_in timestamptz NOT NULL, clock_out timestamptz,
  PRIMARY KEY (tenant_id, id),
  FOREIGN KEY (tenant_id, membership_id) REFERENCES membership (tenant_id, id),
  FOREIGN KEY (tenant_id, branch_id) REFERENCES branch (tenant_id, id),
  CHECK (clock_out > clock_in)
);
CREATE UNIQUE INDEX one_open_attendance ON attendance (tenant_id, membership_id) WHERE clock_out IS NULL;
