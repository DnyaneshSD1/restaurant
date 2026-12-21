-- Business rules checked against a real PostgreSQL. Everything is rolled back.
\set QUIET on
SET client_min_messages = notice;
\o /dev/null
BEGIN;
CREATE SCHEMA t; GRANT USAGE ON SCHEMA t TO app_user, app_relay, app_admin;
CREATE FUNCTION t.ok(name text, pass boolean) RETURNS void LANGUAGE plpgsql AS $$
BEGIN IF pass IS NOT TRUE THEN RAISE EXCEPTION 'FAILED: %', name; END IF; RAISE NOTICE 'ok   %', name; END $$;
CREATE FUNCTION t.refused(name text, q text) RETURNS void LANGUAGE plpgsql AS $$
BEGIN
  BEGIN EXECUTE q; EXCEPTION WHEN insufficient_privilege OR check_violation OR unique_violation OR foreign_key_violation THEN
    RAISE NOTICE 'ok   % (%)', name, SQLERRM; RETURN; END;
  RAISE EXCEPTION 'FAILED: % was allowed', name;
END $$;
GRANT EXECUTE ON ALL FUNCTIONS IN SCHEMA t TO PUBLIC;

\set A '''aaaaaaaa-0000-4000-8000-000000000001'''
\set B '''bbbbbbbb-0000-4000-8000-000000000002'''
\set U '''cccccccc-0000-4000-8000-000000000003'''
INSERT INTO user_account (id, phone_e164) VALUES (:U, '+919876543210');
INSERT INTO tenant (id, slug, name, status) VALUES (:A,'spice-house','Spice House','ACTIVE'),(:B,'dosa-corner','Dosa Corner','ACTIVE');
INSERT INTO branch (id, tenant_id, name, line1, city, state_code, pin_code)
  SELECT id, id, 'Main', '1 MG Road', 'Bengaluru', '29', '560001' FROM tenant;
INSERT INTO subscription (id, tenant_id, plan_code, cycle, status, period_start, period_end)
  VALUES (:A,:A,'BASIC','MONTHLY','ACTIVE',now(),now()+'1 month'),(:B,:B,'ELITE_PLUS','ANNUAL','ACTIVE',now(),now()+'1 year');
INSERT INTO menu_category (id, tenant_id, name) SELECT id, id, 'Mains' FROM tenant;
INSERT INTO menu_item (id, tenant_id, category_id, name, diet, price_paise, tax_code) SELECT id, id, id, 'Paneer Butter Masala', 'VEG', 14000, 'RESTAURANT_5' FROM tenant;
INSERT INTO customer (id, tenant_id, user_id) SELECT id, id, :U FROM tenant;
INSERT INTO ingredient (id, tenant_id, name, base_unit) SELECT id, id, 'Paneer', 'g' FROM tenant;
INSERT INTO dining_table (id, tenant_id, branch_id, label, seats) SELECT id, id, id, '7', 4 FROM tenant;
INSERT INTO qr_code (tenant_id, branch_id, table_id, public_id) VALUES (:A,:A,:A,'qr-aaaaaaaaaaaaaaaaaaaaaa'),(:B,:B,:B,'qr-bbbbbbbbbbbbbbbbbbbbbb');
INSERT INTO role (id, tenant_id, code, name, home_screen) VALUES (:B,:B,'SOMMELIER','Sommelier','WAITER');
INSERT INTO orders (id, tenant_id, branch_id, customer_id, number, fulfilment, source, tax_treatment, subtotal_paise, tax_paise, idempotency_key)
  SELECT id, id, id, id, 'A-1', 'DINE_IN', 'QR', 'RESTAURANT_PAYS', 28000, 1400, 'k1' FROM tenant;
INSERT INTO order_item (id, tenant_id, order_id, menu_item_id, name, quantity, unit_paise, tax_bps) SELECT id, id, id, id, 'Paneer Butter Masala', 2, 14000, 500 FROM tenant;

SELECT t.ok('every table with a tenant has row-level security', NOT EXISTS (
  SELECT 1 FROM pg_class c JOIN pg_attribute a ON a.attrelid = c.oid AND a.attname = 'tenant_id' AND NOT a.attisdropped
   WHERE c.relkind = 'r' AND c.relnamespace = 'public'::regnamespace AND NOT c.relrowsecurity));
SELECT t.ok('the app role cannot bypass it', (SELECT NOT (rolbypassrls OR rolsuper) FROM pg_roles WHERE rolname = 'app_user'));

SELECT t.refused('a restaurant taking a portal page name', 'INSERT INTO tenant (slug, name) VALUES (''orders'', ''x'')');
SET LOCAL ROLE app_user;
SELECT t.ok('no tenant set shows no orders', (SELECT count(*) = 0 FROM orders));
SELECT set_config('app.tenant_id', :A, true);
SELECT t.ok('restaurant A sees only its own order', (SELECT count(*) = 1 AND bool_and(tenant_id = :A) FROM orders));
SELECT t.refused('A writing an order for B', format('INSERT INTO orders (tenant_id, branch_id, number, fulfilment, source, tax_treatment, subtotal_paise, tax_paise, idempotency_key) VALUES (%L,%L,''X'',''DINE_IN'',''POS'',''RESTAURANT_PAYS'',1,0,''x'')', :B, :B));
SELECT t.refused('A using B''s branch', format('INSERT INTO orders (tenant_id, branch_id, number, fulfilment, source, tax_treatment, subtotal_paise, tax_paise, idempotency_key) VALUES (%L,%L,''X'',''DINE_IN'',''POS'',''RESTAURANT_PAYS'',1,0,''x'')', :A, :B));
SELECT t.refused('A using B''s custom role', format('INSERT INTO membership (tenant_id, user_id, role_id) VALUES (%L,%L,%L)', :A, :U, :B));
SELECT t.refused('the same order submitted twice', format('INSERT INTO orders (tenant_id, branch_id, number, fulfilment, source, tax_treatment, subtotal_paise, tax_paise, idempotency_key) VALUES (%L,%L,''A-2'',''DINE_IN'',''POS'',''RESTAURANT_PAYS'',1,0,''k1'')', :A, :A));
SELECT t.ok('a QR code resolves to its own restaurant and table', (SELECT tenant_id = :B AND table_id = :B FROM resolve_qr('qr-bbbbbbbbbbbbbbbbbbbbbb')));
SELECT t.refused('a restaurant changing its own status', 'UPDATE tenant SET status = ''ACTIVE''');
SELECT t.refused('a restaurant changing its own plan', 'UPDATE subscription SET plan_code = ''ELITE_PLUS''');
SELECT t.refused('making yourself platform admin', 'UPDATE user_account SET is_platform_admin = true');

SELECT t.ok('Basic excludes inventory and names Pro', (SELECT NOT included AND lowest_plan = 'PRO' FROM tenant_entitlement WHERE feature_code = 'inventory.stock'));
SELECT t.ok('Basic includes the kitchen display', (SELECT included FROM tenant_entitlement WHERE feature_code = 'kitchen.display'));

SELECT t.refused('skipping from CREATED to READY', 'UPDATE orders SET status = ''READY''');
UPDATE orders SET status = 'CONFIRMED'; UPDATE orders SET status = 'ACCEPTED'; UPDATE orders SET status = 'PREPARING'; UPDATE orders SET status = 'READY';
SELECT t.refused('sending a dine-in order out for delivery', 'UPDATE orders SET status = ''OUT_FOR_DELIVERY''');
SELECT t.refused('cancelling without a reason', 'UPDATE orders SET status = ''CANCELLED''');
UPDATE orders SET status = 'COMPLETED';
SELECT t.refused('reopening a completed order', 'UPDATE orders SET status = ''PREPARING''');
UPDATE orders SET status = 'REFUNDED', status_reason = 'Wrong dish served';
SELECT t.ok('history keeps every step after a refund', (SELECT string_agg(to_status, '>' ORDER BY seq) = 'CREATED>CONFIRMED>ACCEPTED>PREPARING>READY>COMPLETED>REFUNDED' FROM order_event));
SELECT t.refused('editing order history', 'UPDATE order_event SET to_status = ''CREATED''');
SELECT t.refused('deleting order history', 'DELETE FROM order_event');

INSERT INTO stock_movement (tenant_id, branch_id, ingredient_id, kind, quantity, source_type, source_id) VALUES (:A,:A,:A,'CONSUME',-400,'ORDER_ITEM',:A);
SELECT t.refused('deducting the same order line twice', format('INSERT INTO stock_movement (tenant_id, branch_id, ingredient_id, kind, quantity, source_type, source_id) VALUES (%L,%L,%L,''CONSUME'',-400,''ORDER_ITEM'',%L)', :A, :A, :A, :A));
SELECT t.ok('balance follows the ledger', (SELECT quantity = -400 FROM stock_balance));

INSERT INTO bill (id, tenant_id, branch_id, subtotal_paise, cgst_paise, sgst_paise) VALUES (:A,:A,:A,28000,700,700);
INSERT INTO bill_line VALUES (:A,:A,:A,2,28000);
SELECT t.ok('bill total is 294.00 rupees', (SELECT total_paise = 29400 FROM bill));
INSERT INTO bill (id, tenant_id, branch_id, subtotal_paise) VALUES (:U,:A,:A,14000);
SELECT t.refused('billing more than was ordered', format('INSERT INTO bill_line VALUES (%L,%L,%L,1,14000)', :A, :U, :A));
INSERT INTO payment (id, tenant_id, bill_id, method, amount_paise, status, idempotency_key) VALUES (:A,:A,:A,'UPI',29400,'CAPTURED','p1');
SELECT t.refused('the same payment twice', format('INSERT INTO payment (tenant_id, bill_id, method, amount_paise, status, idempotency_key) VALUES (%L,%L,''UPI'',29400,''CAPTURED'',''p1'')', :A, :A));
INSERT INTO refund (tenant_id, payment_id, amount_paise, reason, status, idempotency_key) VALUES (:A,:A,20000,'Wrong dish','REQUESTED','r1');
SELECT t.refused('refunding more than was paid', format('INSERT INTO refund (tenant_id, payment_id, amount_paise, reason, status, idempotency_key) VALUES (%L,%L,20000,''Again'',''REQUESTED'',''r2'')', :A, :A));
INSERT INTO webhook_event (tenant_id, provider, provider_event_id, payload) VALUES (:A,'RAZORPAY','evt_1','{}');
SELECT t.refused('the same webhook twice', format('INSERT INTO webhook_event (tenant_id, provider, provider_event_id, payload) VALUES (%L,''RAZORPAY'',''evt_1'',''{}'')', :A));
INSERT INTO outbox_event (tenant_id, topic, aggregate_id, type, payload, correlation_id) VALUES (:A,'order.events',:A,'OrderPlaced','{}','c1');

SELECT set_config('app.tenant_id', '', true), set_config('app.user_id', :U, true);
SELECT t.ok('a customer sees their orders at both restaurants', (SELECT count(*) = 2 FROM orders));
SELECT t.ok('but not bills or stock', (SELECT (SELECT count(*) FROM bill) + (SELECT count(*) FROM stock_movement) = 0));
UPDATE orders SET notes = 'changed';
SELECT t.ok('and cannot change an order directly', (SELECT count(*) = 0 FROM orders WHERE notes = 'changed'));

SET LOCAL ROLE app_relay;
SELECT t.ok('the relay sees the outbox', (SELECT count(*) = 1 FROM outbox_event));
SELECT t.refused('the relay reading orders', 'SELECT * FROM orders');
SET LOCAL ROLE app_admin;
SELECT t.ok('Super Admin sees both restaurants', (SELECT count(*) = 2 FROM orders));
SELECT t.refused('Super Admin reading passwords', 'SELECT * FROM credential');
SELECT t.refused('Super Admin editing an order', 'UPDATE orders SET notes = ''x''');
SELECT t.refused('Super Admin action with no reason', format('INSERT INTO audit_log (tenant_id, actor_kind, action, entity, entity_id, correlation_id) VALUES (%L,''PLATFORM_ADMIN'',''view'',''orders'',''1'',''c'')', :A));

-- Phase 2: registration, Super Admin access and erasure
RESET ROLE;
\set C '''dddddddd-0000-4000-8000-000000000004'''
INSERT INTO user_account (id, phone_e164, full_name) VALUES (:C, '+919800000001', 'New Owner');
INSERT INTO user_address (user_id, line1, city, state_code, pin_code) VALUES (:U, '2 Park Street', 'Kolkata', '19', '700016');
SET LOCAL ROLE app_user;
SELECT set_config('app.tenant_id', :C, true), set_config('app.user_id', :C, true);
SELECT t.refused('registering as already active', format('INSERT INTO tenant (id, slug, name, status) VALUES (%L,''new-place'',''New Place'',''ACTIVE'')', :C));
INSERT INTO tenant (id, slug, name) VALUES (:C, 'new-place', 'New Place');
INSERT INTO onboarding_case (tenant_id, method, owner_name, owner_email, owner_phone, address, applicant_user_id) VALUES (:C, 'SELF_SERVICE', 'New Owner', 'n@example.com', '+919800000001', '{}', :C);
INSERT INTO membership (tenant_id, user_id, role_id) SELECT :C, :C, id FROM role WHERE code = 'OWNER' AND tenant_id IS NULL;
SELECT t.refused('approving your own registration', 'UPDATE onboarding_case SET status = ''APPROVED''');
SELECT set_config('app.tenant_id', '', true);
SELECT t.ok('an applicant can follow their registration', (SELECT count(*) = 1 FROM onboarding_case));
SELECT t.refused('the only owner erasing their account', 'SELECT erase_current_user()');
SELECT set_config('app.user_id', :U, true);
SELECT t.ok('other people cannot see it', (SELECT count(*) = 0 FROM onboarding_case));
SELECT erase_current_user();
RESET ROLE;
SELECT t.ok('erasure removes the person', (SELECT status = 'ERASED' AND phone_e164 IS NULL AND full_name IS NULL FROM user_account WHERE id = :U));
SELECT t.ok('and their addresses', (SELECT count(*) = 0 FROM user_address));
SELECT t.ok('but keeps orders for tax records', (SELECT count(*) = 2 FROM orders));
SELECT t.ok('and leaves other people alone', (SELECT full_name = 'New Owner' FROM user_account WHERE id = :C));
SET LOCAL ROLE app_admin;
SELECT t.refused('Super Admin opening a restaurant with no real reason', format('INSERT INTO admin_access_grant (tenant_id, admin_user_id, reason, expires_at) VALUES (%L,%L,''look'',now() + interval ''30 minutes'')', :A, :C));
UPDATE tenant SET status = 'ACTIVE' WHERE id = :C;
INSERT INTO subscription (tenant_id, plan_code, cycle, status, period_start, period_end) VALUES (:C,'BASIC','MONTHLY','TRIAL',now(),now()+interval '14 days');
SELECT t.ok('Super Admin can approve and start a trial', (SELECT status = 'ACTIVE' FROM tenant WHERE id = :C));

-- Phase 3: branches, QR codes and customer lookups
RESET ROLE;
UPDATE branch SET status = 'OPEN' WHERE id = :A;
SET LOCAL ROLE app_user;
SELECT set_config('app.tenant_id', '', true), set_config('app.user_id', :C, true);
SELECT t.ok('an open branch resolves to its restaurant', (SELECT tenant_id = :A FROM resolve_branch(:A)));
SELECT t.ok('a closed one resolves to nothing', (SELECT count(*) = 0 FROM resolve_branch(:B)));
SELECT t.ok('nobody can look up another person''s order', (SELECT count(*) = 0 FROM resolve_my_order(:A)));
SELECT set_config('app.tenant_id', :A, true);
SELECT t.refused('a picture filed under another restaurant', format('INSERT INTO upload (tenant_id, object_key, width, height, bytes, created_by) VALUES (%L,''k'',1,1,1,%L)', :B, :C));
INSERT INTO menu_item_variant (tenant_id, menu_item_id, name, price_paise) VALUES (:A,:A,'Half',8000);
SELECT t.refused('two sizes with one name', format('INSERT INTO menu_item_variant (tenant_id, menu_item_id, name, price_paise) VALUES (%L,%L,''half'',9000)', :A, :A));
UPDATE menu_item_variant SET archived_at = now();
INSERT INTO menu_item_variant (tenant_id, menu_item_id, name, price_paise) VALUES (:A,:A,'Half',9000);
SELECT t.ok('a removed size can be added again', (SELECT count(*) = 2 FROM menu_item_variant));
SELECT t.refused('two live QR codes for one table', format('INSERT INTO qr_code (tenant_id, branch_id, table_id, public_id) VALUES (%L,%L,%L,''qr-cccccccccccccccccccccc'')', :A, :A, :A));
INSERT INTO tax_registration (tenant_id, legal_name, gstin, state_code, scheme) VALUES (:A, 'One Company', '29ZZZZZ9999Z1Z9', '29', 'REGULAR');
SELECT t.refused('one GSTIN twice at one restaurant', format('INSERT INTO tax_registration (tenant_id, legal_name, gstin, state_code, scheme) VALUES (%L, ''Again'', ''29ZZZZZ9999Z1Z9'', ''29'', ''REGULAR'')', :A));
SELECT set_config('app.tenant_id', :B, true);
INSERT INTO tax_registration (tenant_id, legal_name, gstin, state_code, scheme) VALUES (:B, 'One Company', '29ZZZZZ9999Z1Z9', '29', 'REGULAR');
SELECT t.ok('two brands of one company share a GSTIN', (SELECT count(*) = 1 FROM tax_registration WHERE gstin = '29ZZZZZ9999Z1Z9'));

-- Phase 4: bills, invoices, the till and notices (still as the app, at restaurant B)
\set M '''dddddddd-0000-4000-8000-000000000004'''
INSERT INTO membership (id, tenant_id, user_id, role_id) VALUES (:M, :B, :U, :B);
INSERT INTO bill (id, tenant_id, branch_id, subtotal_paise, cgst_paise, sgst_paise) VALUES (:M, :B, :B, 28000, 700, 700);
SELECT t.refused('a bill with unequal GST halves', format('INSERT INTO bill (tenant_id, branch_id, subtotal_paise, cgst_paise, sgst_paise) VALUES (%L,%L,100,5,4)', :B, :B));
SELECT t.refused('an invoice for a bill not yet settled', format('INSERT INTO invoice (tenant_id, bill_id, tax_registration_id, financial_year, number, snapshot) SELECT %L,%L,id,''2627'',''INV2627-1'',''{}'' FROM tax_registration', :B, :M));
SELECT t.refused('cash with no register open', format('INSERT INTO payment (tenant_id, bill_id, method, amount_paise, status, idempotency_key) VALUES (%L,%L,''CASH'',100,''CAPTURED'',''c0'')', :B, :M));
INSERT INTO register_shift (id, tenant_id, branch_id, opened_by, opening_paise) VALUES (:M, :B, :B, :M, 50000);
SELECT t.refused('two open registers at one branch', format('INSERT INTO register_shift (tenant_id, branch_id, opened_by, opening_paise) VALUES (%L,%L,%L,0)', :B, :B, :M));
INSERT INTO payment (tenant_id, bill_id, shift_id, method, amount_paise, status, idempotency_key) VALUES (:B, :M, :M, 'CASH', 20000, 'CAPTURED', 'c1');
SELECT t.refused('paying more than the bill', format('INSERT INTO payment (tenant_id, bill_id, method, amount_paise, status, idempotency_key) VALUES (%L,%L,''UPI'',9401,''CAPTURED'',''u1'')', :B, :M));
INSERT INTO payment (tenant_id, bill_id, method, amount_paise, status, idempotency_key) VALUES (:B, :M, 'UPI', 9400, 'CAPTURED', 'u2');
UPDATE bill SET status = 'SETTLED' WHERE id = :M;
SELECT t.ok('settling stamps the time and moves the version', (SELECT settled_at IS NOT NULL AND version = 1 FROM bill WHERE id = :M));
SELECT t.refused('changing a settled bill', format('UPDATE bill SET discount_paise = 100 WHERE id = %L', :M));
SELECT t.refused('a payment on a settled bill', format('INSERT INTO payment (tenant_id, bill_id, method, amount_paise, status, idempotency_key) VALUES (%L,%L,''UPI'',1,''CAPTURED'',''u3'')', :B, :M));
INSERT INTO invoice (id, tenant_id, bill_id, tax_registration_id, financial_year, number, snapshot) SELECT :M, :B, :M, id, '2627', 'INV2627-1', '{}' FROM tax_registration;
SELECT t.refused('editing an invoice', format('UPDATE invoice SET number = ''X'' WHERE id = %L', :M));
SELECT t.refused('a credit note larger than its invoice', format('INSERT INTO credit_note (tenant_id, invoice_id, number, amount_paise, reason) VALUES (%L,%L,''CN2627-1'',29401,''x'')', :B, :M));
INSERT INTO credit_note (tenant_id, invoice_id, number, amount_paise, reason) VALUES (:B, :M, 'CN2627-1', 29400, 'Guest complaint');
UPDATE bill SET status = 'CANCELLED', cancel_reason = 'Guest complaint' WHERE id = :M;
SELECT t.refused('changing a cancelled bill', format('UPDATE bill SET label = ''x'' WHERE id = %L', :M));
SELECT t.refused('closing a register with an unexplained difference', format('UPDATE register_shift SET closed_at = now(), expected_paise = 70000, counted_paise = 69000 WHERE id = %L', :M));
UPDATE register_shift SET closed_at = now(), expected_paise = 70000, counted_paise = 69000, difference_note = 'Change given twice' WHERE id = :M;
INSERT INTO bill (id, tenant_id, branch_id, subtotal_paise) VALUES (:U, :B, :B, 500);
SELECT t.refused('cash into a closed register', format('INSERT INTO payment (tenant_id, bill_id, shift_id, method, amount_paise, status, idempotency_key) VALUES (%L,%L,%L,''CASH'',500,''CAPTURED'',''c2'')', :B, :U, :M));
INSERT INTO notification (tenant_id, user_id, event_id, channel, template_code) VALUES (:B, :U, :M, 'IN_APP', 'order.ready');
UPDATE notification SET read_at = now();
SELECT t.refused('rewriting a notice', 'UPDATE notification SET data = ''{"x":1}''');
SELECT t.refused('the app reading the message queue', 'SELECT * FROM claim_messages(1)');
SELECT t.refused('a rush flag other than 0 or 1', format('UPDATE orders SET priority = 5 WHERE id = %L', :B));
SELECT queue_message('EMAIL', 'a@example.com', 'auth.reset', '\x00');
SET LOCAL ROLE app_relay;
SELECT t.ok('a failed email waits 30 seconds before its retry', (SELECT count(*) = 0 FROM claim_messages(10)));
RESET ROLE;
UPDATE notification SET next_attempt_at = now() WHERE channel = 'EMAIL';
SET LOCAL ROLE app_relay;
SELECT t.ok('then the sender takes it once', (SELECT count(*) = 1 FROM claim_messages(10)) AND (SELECT count(*) = 0 FROM claim_messages(10)));
RESET ROLE;
UPDATE notification SET next_attempt_at = now() WHERE channel = 'EMAIL';
SET LOCAL ROLE app_relay;
SELECT finish_message(c.id, true, NULL) FROM claim_messages(10) c;
RESET ROLE;
SELECT t.ok('a sent message keeps no address or link', (SELECT status = 'SENT' AND address IS NULL AND sealed IS NULL FROM notification WHERE channel = 'EMAIL'));
RESET ROLE;
SELECT t.ok('yearly savings: 189, 189, 389, 489 rupees', (SELECT array_agg((m.per_branch_paise*12 - a.per_branch_paise)/100 ORDER BY p.rank) = ARRAY[189,189,389,489]::bigint[]
  FROM plan p JOIN plan_price m ON m.plan_code = p.code AND m.cycle='MONTHLY' JOIN plan_price a ON a.plan_code = p.code AND a.cycle='ANNUAL'));
ROLLBACK;
