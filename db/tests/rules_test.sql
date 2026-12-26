-- Business rules checked against a real PostgreSQL. Everything is rolled back.
\set QUIET on
SET client_min_messages = notice;
\o /dev/null
BEGIN;
CREATE SCHEMA t; GRANT USAGE ON SCHEMA t TO app_user, app_relay, app_admin, app_forecast;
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
-- Phase 5: stock value, transfers, purchasing and delivery (as the app, at restaurant B)
SET LOCAL ROLE app_user;
SELECT set_config('app.tenant_id', :B, true), set_config('app.user_id', :U, true);
\set N '''eeeeeeee-0000-4000-8000-000000000005'''
\set S '''eeeeeeee-0000-4000-8000-000000000006'''
INSERT INTO branch (id, tenant_id, name, line1, city, state_code, pin_code) VALUES (:N, :B, 'Second', '2 MG Road', 'Bengaluru', '29', '560002');
INSERT INTO stock_batch (id, tenant_id, branch_id, ingredient_id, unit_cost_paise) VALUES (:N, :B, :B, :B, 0.30);
SELECT t.refused('stock arriving without a cost', format('INSERT INTO stock_movement (tenant_id, branch_id, ingredient_id, kind, quantity, source_type, source_id) VALUES (%L,%L,%L,''RECEIPT'',1000,''RECEIPT_LINE'',%L)', :B, :B, :B, :N));
INSERT INTO stock_movement (tenant_id, branch_id, ingredient_id, batch_id, kind, quantity, unit_cost_paise, source_type, source_id) VALUES (:B, :B, :B, :N, 'RECEIPT', 1000, 0.30, 'RECEIPT_LINE', :N);
INSERT INTO stock_movement (tenant_id, branch_id, ingredient_id, kind, quantity, unit_cost_paise, source_type, source_id) VALUES (:B, :B, :B, 'TRANSFER_IN', 1000, 0.50, 'TRANSFER', :N);
SELECT t.ok('the cost is averaged over what came in: 30 and 50 paise make 40', (SELECT quantity = 2000 AND average_cost_paise = 0.40 FROM stock_balance WHERE branch_id = :B AND ingredient_id = :B));
INSERT INTO stock_movement (tenant_id, branch_id, ingredient_id, kind, quantity, source_type, source_id, reason) VALUES (:B, :B, :B, 'WASTE', -500, 'WASTE', :S, 'Spoiled');
SELECT t.ok('stock going out keeps the average', (SELECT quantity = 1500 AND average_cost_paise = 0.40 FROM stock_balance WHERE branch_id = :B AND ingredient_id = :B));
SELECT t.refused('changing a stock movement', 'UPDATE stock_movement SET quantity = 1');
SELECT t.refused('deleting a stock movement', 'DELETE FROM stock_movement');
SELECT t.refused('setting a balance by hand', 'UPDATE stock_balance SET quantity = 99999');
UPDATE stock_balance SET reorder_level = 2000 WHERE branch_id = :B AND ingredient_id = :B;
INSERT INTO stock_movement (tenant_id, branch_id, ingredient_id, kind, quantity, source_type, source_id, reason) VALUES (:B, :B, :B, 'ADJUST', -1, 'COUNT', :S, 'Count');
SELECT t.ok('falling to the reorder level marks the time once', (SELECT low_since IS NOT NULL FROM stock_balance WHERE branch_id = :B AND ingredient_id = :B));
INSERT INTO stock_transfer (id, tenant_id, from_branch_id, to_branch_id, status) VALUES (:N, :B, :B, :N, 'SENT');
INSERT INTO stock_transfer_line (tenant_id, transfer_id, ingredient_id, quantity, unit_cost_paise) VALUES (:B, :N, :B, 100, 0.40);
SELECT t.refused('a transfer received with no time', format('UPDATE stock_transfer SET status = ''RECEIVED'' WHERE id = %L', :N));
UPDATE stock_transfer SET status = 'RECEIVED', received_at = now() WHERE id = :N;
SELECT t.refused('reopening a received transfer', format('UPDATE stock_transfer SET status = ''SENT'', received_at = NULL WHERE id = %L', :N));
INSERT INTO supplier (id, tenant_id, name) VALUES (:S, :B, 'Fresh Dairy');
INSERT INTO purchase_order (id, tenant_id, branch_id, supplier_id) VALUES (:S, :B, :B, :S);
INSERT INTO purchase_order_line (id, tenant_id, purchase_order_id, ingredient_id, quantity, unit_cost_paise) VALUES (:S, :B, :S, :B, 5000, 0.35);
INSERT INTO goods_receipt (id, tenant_id, purchase_order_id) VALUES (:S, :B, :S);
SELECT t.refused('goods arriving on a draft order', format('INSERT INTO goods_receipt_line (tenant_id, receipt_id, purchase_order_line_id, quantity) VALUES (%L,%L,%L,1)', :B, :S, :S));
UPDATE purchase_order SET status = 'SENT' WHERE id = :S;
SELECT t.refused('changing the lines of a sent order', format('UPDATE purchase_order_line SET quantity = 1 WHERE id = %L', :S));
INSERT INTO goods_receipt_line (tenant_id, receipt_id, purchase_order_line_id, quantity) VALUES (:B, :S, :S, 4000);
SELECT t.refused('more arriving than was ordered, unapproved', format('INSERT INTO goods_receipt_line (tenant_id, receipt_id, purchase_order_line_id, quantity) VALUES (%L,%L,%L,1001)', :B, :S, :S));
INSERT INTO goods_receipt_line (tenant_id, receipt_id, purchase_order_line_id, quantity, over_receipt_approved_by) VALUES (:B, :S, :S, 1001, :M);
SELECT t.refused('cancelling an order after goods arrived', format('UPDATE purchase_order SET status = ''CANCELLED'', cancel_reason = ''x'' WHERE id = %L', :S));
SELECT t.refused('a purchase order going back to draft', format('UPDATE purchase_order SET status = ''DRAFT'' WHERE id = %L', :S));
INSERT INTO delivery_zone (id, tenant_id, branch_id, name, pin_codes, fee_paise, eta_minutes) VALUES (:S, :B, :B, 'Near', '{560001}', 3000, 30);
SELECT t.refused('deleting a delivery zone', format('DELETE FROM delivery_zone WHERE id = %L', :S));
SELECT t.refused('a delivery order with a phone that is not Indian', format('INSERT INTO orders (tenant_id, branch_id, number, fulfilment, source, tax_treatment, subtotal_paise, tax_paise, idempotency_key, delivery_address) VALUES (%L,%L,''D-1'',''DELIVERY'',''POS'',''RESTAURANT_PAYS'',1,0,''d1'',''{"name":"Asha","phone":"12345","line1":"1 Road","city":"Bengaluru","pinCode":"560001"}'')', :B, :B));
SELECT t.refused('two partner records for one employee', format('INSERT INTO delivery_partner (tenant_id, membership_id, name) VALUES (%L,%L,''a''),(%L,%L,''b'')', :B, :M, :B, :M));
RESET ROLE;
-- Phase 6: payment links, refunds, the register, subscriptions and Razorpay tokens (as the app, at restaurant B)
SET LOCAL ROLE app_user;
SELECT set_config('app.tenant_id', :B, true), set_config('app.user_id', :U, true);
\set G '''ffffffff-0000-4000-8000-000000000007'''
\set P '''ffffffff-0000-4000-8000-000000000008'''
INSERT INTO gateway_account (id, tenant_id, provider, public_id, account_ref, secret_ref, status) VALUES (:G, :B, 'RAZORPAY', 'abcdefghijklmnopqrstuvwxyz012345', 'acc_1', 'gateway_credential', 'ACTIVE');
INSERT INTO gateway_credential (tenant_id, gateway_account_id, sealed_access, sealed_refresh, sealed_webhook_secret, public_token, access_expires_at) VALUES (:B, :G, '\x01', '\x02', '\x03', 'rzp_test_oauth_1', now() + interval '90 days');
INSERT INTO payment (id, tenant_id, bill_id, gateway_account_id, method, amount_paise, status, idempotency_key) VALUES (:P, :B, :U, :G, 'PAYMENT_LINK', 400, 'PENDING', 'l1');
SELECT t.refused('cash beyond what a waiting payment link leaves', format('INSERT INTO payment (tenant_id, bill_id, method, amount_paise, status, idempotency_key) VALUES (%L,%L,''UPI'',200,''CAPTURED'',''u9'')', :B, :U));
SELECT t.refused('a payment link without the restaurant''s account', format('INSERT INTO payment (tenant_id, bill_id, method, amount_paise, status, idempotency_key) VALUES (%L,%L,''PAYMENT_LINK'',1,''PENDING'',''l2'')', :B, :U));
UPDATE payment SET status = 'CAPTURED', provider_payment_ref = 'pay_1' WHERE id = :P;
SELECT t.ok('a paid link is captured with its time', (SELECT captured_at IS NOT NULL FROM payment WHERE id = :P));
SELECT t.refused('a captured payment failing later', format('UPDATE payment SET status = ''FAILED'' WHERE id = %L', :P));
SELECT t.refused('changing a payment''s amount', format('UPDATE payment SET amount_paise = 1 WHERE id = %L', :P));
INSERT INTO refund (id, tenant_id, payment_id, amount_paise, reason, status, idempotency_key) VALUES (:P, :B, :P, 300, 'Cold food', 'REQUESTED', 'r9');
INSERT INTO payment (tenant_id, bill_id, method, amount_paise, status, idempotency_key) VALUES (:B, :U, 'UPI', 300, 'CAPTURED', 'u10');
SELECT t.ok('a refund on an open bill frees its share', (SELECT count(*) = 2 FROM payment WHERE bill_id = :U AND status = 'CAPTURED'));
UPDATE refund SET status = 'SETTLED' WHERE id = :P;
SELECT t.ok('a settled refund has its time', (SELECT settled_at IS NOT NULL FROM refund WHERE id = :P));
SELECT t.refused('a settled refund failing later', format('UPDATE refund SET status = ''FAILED'' WHERE id = %L', :P));
SELECT t.refused('a refund without a reason', format('INSERT INTO refund (tenant_id, payment_id, amount_paise, reason, status, idempotency_key) VALUES (%L,%L,1,'' '',''REQUESTED'',''r10'')', :B, :P));
INSERT INTO register_shift (id, tenant_id, branch_id, opened_by, opening_paise) VALUES (:G, :B, :B, :M, 1000);
INSERT INTO payment (id, tenant_id, bill_id, shift_id, method, amount_paise, status, idempotency_key) VALUES (:G, :B, :U, :G, 'CASH', 100, 'CAPTURED', 'c9');
INSERT INTO refund (tenant_id, payment_id, shift_id, amount_paise, reason, status, idempotency_key) VALUES (:B, :G, :G, 30, 'Change short', 'SETTLED', 'r11');
UPDATE register_shift SET closed_at = now(), counted_paise = 1070, closed_by = :M WHERE id = :G;
SELECT t.ok('closing works out the cash expected: 1000 + 100 - 30', (SELECT expected_paise = 1070 FROM register_shift WHERE id = :G));
SELECT t.refused('reopening a closed register', format('UPDATE register_shift SET closed_at = NULL WHERE id = %L', :G));
SELECT t.refused('a restaurant changing its own plan', format('UPDATE subscription SET plan_code = ''ELITE_PLUS'' WHERE tenant_id = %L', :B));
SELECT t.refused('a restaurant writing its own invoice', format('INSERT INTO platform_invoice (tenant_id, subscription_id, number, branch_count, subtotal_paise, tax_paise, status) SELECT tenant_id, id, ''X1'', 1, 0, 0, ''PAID'' FROM subscription WHERE tenant_id = %L', :B));
SELECT set_config('app.tenant_id', :A, true);
SELECT t.ok('another restaurant sees none of these tokens', (SELECT count(*) = 0 FROM gateway_credential));
SELECT t.ok('or its payment link', (SELECT count(*) = 0 FROM payment WHERE id = :P));
RESET ROLE;
SET LOCAL ROLE app_admin;
SELECT t.refused('Super Admin reading a restaurant''s Razorpay tokens', 'SELECT count(*) FROM gateway_credential');
INSERT INTO platform_invoice (id, tenant_id, subscription_id, number, branch_count, subtotal_paise, tax_paise, status, kind, covers_from, covers_to)
SELECT :P, tenant_id, id, 'PL2627-900', 1, 39900, 7182, 'OPEN', 'RENEWAL', period_end, period_end + interval '1 month' FROM subscription WHERE tenant_id = :B;
SELECT t.ok('an invoice totals subtotal, less credit and offer, plus tax', (SELECT total_paise = 47082 FROM platform_invoice WHERE id = :P));
SELECT t.refused('a second renewal for the same term', format('INSERT INTO platform_invoice (tenant_id, subscription_id, number, branch_count, subtotal_paise, tax_paise, status, kind, covers_from, covers_to) SELECT tenant_id, id, ''PL2627-901'', 1, 1, 0, ''OPEN'', ''RENEWAL'', period_end, period_end + interval ''1 month'' FROM subscription WHERE tenant_id = %L', :B));
SELECT t.refused('changing an issued invoice''s amount', format('UPDATE platform_invoice SET subtotal_paise = 1 WHERE id = %L', :P));
SELECT t.refused('marking an invoice paid with no time', format('UPDATE platform_invoice SET status = ''PAID'' WHERE id = %L', :P));
UPDATE platform_invoice SET status = 'PAID', paid_at = now() WHERE id = :P;
SELECT t.refused('voiding a paid invoice', format('UPDATE platform_invoice SET status = ''VOID'', void_reason = ''x'' WHERE id = %L', :P));
SELECT t.refused('editing a price instead of adding one', 'UPDATE plan_price SET per_branch_paise = 1');
RESET ROLE;
RESET ROLE;
SELECT t.ok('yearly savings: 189, 189, 389, 489 rupees', (SELECT array_agg((m.per_branch_paise*12 - a.per_branch_paise)/100 ORDER BY p.rank) = ARRAY[189,189,389,489]::bigint[]
  FROM plan p JOIN plan_price m ON m.plan_code = p.code AND m.cycle='MONTHLY' JOIN plan_price a ON a.plan_code = p.code AND a.cycle='ANNUAL'));
-- ---- Phase 7: customers ---------------------------------------------------------------------------
RESET ROLE;
\set V '''abababab-0000-4000-8000-000000000009'''
INSERT INTO user_account (id, phone_e164) VALUES (:V, '+919811111111');
INSERT INTO user_address (user_id, line1, city, state_code, pin_code) VALUES (:U, '4 Lake View', 'Bengaluru', '29', '560038');
SET LOCAL ROLE app_user;
SELECT set_config('app.tenant_id', '', true), set_config('app.user_id', :V, true);
SELECT t.ok('a person sees no one else''s saved addresses', (SELECT count(*) = 0 FROM user_address));
SELECT t.refused('saving an address for someone else', format('INSERT INTO user_address (user_id, line1, city, state_code, pin_code) VALUES (%L, ''x'', ''y'', ''29'', ''560001'')', :U));
SELECT t.ok('a person''s order history holds only their own orders', (SELECT count(*) = 0 FROM my_orders(:V, now() + interval '1 day', 'ffffffff-ffff-4fff-8fff-ffffffffffff', 10)));
SELECT set_config('app.user_id', :U, true);
SELECT t.ok('their own addresses are there', (SELECT count(*) = 1 FROM user_address));
SELECT t.ok('and their history crosses restaurants', (SELECT count(DISTINCT tenant_id) = 2 FROM my_orders(:U, now() + interval '1 day', 'ffffffff-ffff-4fff-8fff-ffffffffffff', 10)));
SELECT t.ok('a restaurant link finds only an active restaurant', (SELECT count(*) = 1 FROM resolve_slug('spice-house')) AND (SELECT count(*) = 0 FROM resolve_slug('nowhere')));
RESET ROLE;
\set W '''abababab-0000-4000-8000-00000000000a'''
INSERT INTO customer (id, tenant_id, user_id) VALUES (:V, :A, :V);
INSERT INTO orders (id, tenant_id, branch_id, customer_id, number, fulfilment, source, tax_treatment, subtotal_paise, tax_paise, idempotency_key)
  VALUES (:W, :A, :A, :A, 'A-70', 'TAKEAWAY', 'CUSTOMER_WEB', 'RESTAURANT_PAYS', 100, 5, 'k70');
SELECT t.refused('a review of an order that is not finished', format('INSERT INTO review (tenant_id, order_id, customer_id, rating) VALUES (%L, %L, %L, 5)', :A, :W, :A));
UPDATE orders SET status = 'CONFIRMED' WHERE id = :W; UPDATE orders SET status = 'ACCEPTED' WHERE id = :W; UPDATE orders SET status = 'PREPARING' WHERE id = :W;
UPDATE orders SET status = 'READY' WHERE id = :W; UPDATE orders SET status = 'COMPLETED' WHERE id = :W;
SET LOCAL ROLE app_user;
SELECT set_config('app.tenant_id', :A, true);
SELECT t.refused('a review in another customer''s name', format('INSERT INTO review (tenant_id, order_id, customer_id, rating) VALUES (%L, %L, %L, 5)', :A, :W, :V));
SELECT t.refused('a review longer than 1000 characters', format('INSERT INTO review (tenant_id, order_id, customer_id, rating, body) VALUES (%L, %L, %L, 5, repeat(''a'', 1001))', :A, :W, :A));
INSERT INTO review (tenant_id, order_id, customer_id, rating, body) VALUES (:A, :W, :A, 5, 'Lovely');
SELECT t.refused('a second review of the same order', format('INSERT INTO review (tenant_id, order_id, customer_id, rating) VALUES (%L, %L, %L, 4)', :A, :W, :A));
SELECT t.refused('a restaurant rewriting a review', format('UPDATE review SET rating = 1 WHERE tenant_id = %L', :A));
SELECT t.refused('a restaurant deleting a review', format('DELETE FROM review WHERE tenant_id = %L', :A));
SELECT t.refused('an online payment outside the restaurant''s Razorpay', format('INSERT INTO payment (tenant_id, bill_id, method, amount_paise, status, idempotency_key, paid_by_customer) SELECT %L, id, ''ONLINE'', 1, ''PENDING'', ''o1'', true FROM bill WHERE tenant_id = %L LIMIT 1', :A, :A));
RESET ROLE;
SELECT t.refused('a restaurant named after a portal page', 'INSERT INTO tenant (slug, name) VALUES (''purchasing'', ''Purchasing'')');
SELECT t.ok('discovery starts switched off', (SELECT NOT enabled FROM feature_flag WHERE key = 'discovery'));
-- ---- Phase 8: delivery apps and riders -------------------------------------------------------------
RESET ROLE;
SET LOCAL ROLE app_user;
SELECT set_config('app.tenant_id', :A, true), set_config('app.user_id', '', true);
SELECT t.refused('a delivery app''s order without its order ID', format('INSERT INTO orders (tenant_id, branch_id, number, fulfilment, source, tax_treatment, subtotal_paise, tax_paise, idempotency_key) VALUES (%L,%L,''Z-1'',''TAKEAWAY'',''ZOMATO'',''OPERATOR_PAYS'',100,0,''z1'')', :A, :A));
SELECT t.refused('a delivery app''s order charged GST by the restaurant', format('INSERT INTO orders (tenant_id, branch_id, number, fulfilment, source, external_ref, tax_treatment, subtotal_paise, tax_paise, idempotency_key) VALUES (%L,%L,''Z-2'',''TAKEAWAY'',''SWIGGY'',''S-1'',''RESTAURANT_PAYS'',100,5,''z2'')', :A, :A));
INSERT INTO orders (tenant_id, branch_id, number, fulfilment, source, external_ref, tax_treatment, subtotal_paise, tax_paise, idempotency_key) VALUES (:A, :A, 'Z-3', 'TAKEAWAY', 'ZOMATO', 'ZOM-1', 'OPERATOR_PAYS', 100, 0, 'z3');
SELECT t.refused('the same app order twice', format('INSERT INTO orders (tenant_id, branch_id, number, fulfilment, source, external_ref, tax_treatment, subtotal_paise, tax_paise, idempotency_key) VALUES (%L,%L,''Z-4'',''TAKEAWAY'',''ZOMATO'',''ZOM-1'',''OPERATOR_PAYS'',100,0,''z4'')', :A, :A));
INSERT INTO provider_connection (tenant_id, branch_id, provider, public_id, outlet_ref, status) VALUES (:A, :A, 'ZOMATO', 'pc-aaaaaaaaaaaaaaaaaaaaaa', 'Z-44', 'AWAITING_APPROVAL');
SELECT t.refused('an app connection made active without the app''s secret', format('UPDATE provider_connection SET status = ''ACTIVE'' WHERE tenant_id = %L', :A));
INSERT INTO logistics_account (tenant_id, provider, public_id, mode, sealed_token, sealed_callback_secret) VALUES (:A, 'BORZO', 'la-aaaaaaaaaaaaaaaaaaaaaa', 'test', '\x01', '\x02');
SELECT t.refused('a second Borzo account', format('INSERT INTO logistics_account (tenant_id, provider, public_id, mode, sealed_token, sealed_callback_secret) VALUES (%L, ''BORZO'', ''la-bbbbbbbbbbbbbbbbbbbbbb'', ''live'', ''\x01'', ''\x02'')', :A));
INSERT INTO delivery (tenant_id, order_id) SELECT :A, id FROM orders WHERE tenant_id = :A AND external_ref = 'ZOM-1';
SELECT t.refused('a delivery with a rider service but no booking', format('UPDATE delivery SET logistics_account_id = (SELECT id FROM logistics_account WHERE tenant_id = %L) WHERE tenant_id = %L', :A, :A));
INSERT INTO logistics_booking (tenant_id, logistics_account_id, order_id, provider_order_ref, fee_paise) SELECT :A, id, :A, '1250001', 14900 FROM logistics_account WHERE tenant_id = :A;
SELECT t.refused('changing what a booking cost', format('UPDATE logistics_booking SET fee_paise = 1 WHERE tenant_id = %L', :A));
SELECT t.ok('a rider service''s callback finds its restaurant', (SELECT count(*) = 1 FROM resolve_logistics('la-aaaaaaaaaaaaaaaaaaaaaa')));
SELECT t.ok('a connection that waits for approval takes no events', (SELECT count(*) = 0 FROM resolve_provider('pc-aaaaaaaaaaaaaaaaaaaaaa')));
SELECT set_config('app.tenant_id', :B, true);
SELECT t.ok('another restaurant sees none of these accounts', (SELECT count(*) = 0 FROM logistics_account) AND (SELECT count(*) = 0 FROM provider_connection) AND (SELECT count(*) = 0 FROM logistics_booking));
RESET ROLE;
SET LOCAL ROLE app_admin;
SELECT t.refused('Super Admin reading a restaurant''s Borzo token', 'SELECT sealed_token FROM logistics_account');
SELECT t.refused('Super Admin reading a delivery app''s secret', 'SELECT sealed_secret FROM provider_connection');
SELECT t.ok('Super Admin sees who asked for which app', (SELECT count(*) = 1 FROM (SELECT provider, status FROM provider_connection) x));
RESET ROLE;
-- ---- Phase 9: summaries, forecasts, suggestions and the assistant ------------------------------------
RESET ROLE;
INSERT INTO item_daily (tenant_id, branch_id, menu_item_id, day, quantity, revenue_paise) VALUES (:A, :A, :A, current_date - 1, 5, 70000), (:B, :B, :B, current_date - 1, 2, 28000);
INSERT INTO ai_message (tenant_id, conversation_id, user_id, question, answer, kind) VALUES (:A, :A, :U, 'What is my busiest day?', 'Saturday', 'SET');
SET LOCAL ROLE app_user;
SELECT set_config('app.tenant_id', :A, true), set_config('app.user_id', '', true);
SELECT t.ok('a restaurant sees only its own dish summaries', (SELECT count(*) = 1 FROM item_daily));
SELECT t.refused('a restaurant writing its own forecast', format('INSERT INTO forecast (tenant_id, branch_id, menu_item_id, for_day, made_on, expected, low, high, model, model_error, baseline_error) VALUES (%L,%L,%L,current_date+1,current_date,1,0,2,''x'',1,2)', :A, :A, :A));
SELECT t.refused('rewriting an assistant answer', format('UPDATE ai_message SET answer = ''Monday'' WHERE tenant_id = %L', :A));
SELECT t.refused('deleting an assistant answer', format('DELETE FROM ai_message WHERE tenant_id = %L', :A));
SELECT t.refused('an empty question', format('INSERT INTO ai_message (tenant_id, conversation_id, user_id, question, kind) VALUES (%L, %L, %L, '''', ''SET'')', :A, :A, :U));
SELECT t.ok('the summary job finds a restaurant''s changed day without a tenant set', EXISTS (SELECT 1 FROM rollup_days_changed('-infinity', now()) WHERE tenant_id = :A));
INSERT INTO recommendation (tenant_id, kind, headline, evidence, dedupe_key) VALUES (:A, 'PROMOTE', 'Feature Kulfi', '{}', 'PROMOTE:kulfi');
SELECT t.refused('the same open suggestion twice', format('INSERT INTO recommendation (tenant_id, kind, headline, evidence, dedupe_key) VALUES (%L, ''PROMOTE'', ''Again'', ''{}'', ''PROMOTE:kulfi'')', :A));
SELECT t.refused('a suggestion of an unknown kind', format('INSERT INTO recommendation (tenant_id, kind, headline, evidence, dedupe_key) VALUES (%L, ''GUESS'', ''x'', ''{}'', ''GUESS:1'')', :A));
SELECT t.refused('changing what a suggestion is about', format('UPDATE recommendation SET kind = ''PRICE_UP'' WHERE tenant_id = %L', :A));
SELECT t.refused('a suggestion both dismissed and done', format('UPDATE recommendation SET dismissed_at = now(), applied_at = now() WHERE tenant_id = %L', :A));
UPDATE recommendation SET dismissed_at = now() WHERE tenant_id = :A;
INSERT INTO recommendation (tenant_id, kind, headline, evidence, dedupe_key) VALUES (:A, 'PROMOTE', 'Feature Kulfi', '{}', 'PROMOTE:kulfi');
SELECT t.ok('a dismissed suggestion can be found again later', (SELECT count(*) = 2 FROM recommendation));
SELECT set_config('app.tenant_id', :B, true);
SELECT t.ok('another restaurant sees none of the suggestions or answers', (SELECT count(*) = 0 FROM recommendation) AND (SELECT count(*) = 0 FROM ai_message));
RESET ROLE;
SET LOCAL ROLE app_forecast;
SELECT t.refused('the forecast job reading orders', 'SELECT 1 FROM orders');
SELECT t.refused('the forecast job reading customers', 'SELECT 1 FROM customer');
SELECT t.refused('the forecast job reading payments', 'SELECT 1 FROM payment');
SELECT t.ok('the forecast job sees only Elite Plus restaurants'' sales', (SELECT array_agg(DISTINCT tenant_id) FROM item_daily) = ARRAY[:B::uuid]);
SELECT t.refused('the forecast job writing for a restaurant without the plan', format('INSERT INTO forecast (tenant_id, branch_id, menu_item_id, for_day, made_on, expected, low, high, model, model_error, baseline_error) VALUES (%L,%L,%L,current_date+1,current_date,1,0,2,''x'',1,2)', :A, :A, :A));
INSERT INTO forecast (tenant_id, branch_id, menu_item_id, for_day, made_on, expected, low, high, model, model_error, baseline_error) VALUES (:B, :B, :B, current_date + 1, current_date, 3, 1, 5, 'weekday-smoothing-v1', 1, 2);
SELECT t.refused('a forecast outside its own range', format('INSERT INTO forecast (tenant_id, branch_id, menu_item_id, for_day, made_on, expected, low, high, model, model_error, baseline_error) VALUES (%L,%L,%L,current_date+2,current_date,9,1,5,''x'',1,2)', :B, :B, :B));
RESET ROLE;
SELECT t.ok('a forecast is shown only when it beat last week', (SELECT is_shown FROM forecast WHERE tenant_id = :B));
-- ---- Phase 10: monitoring figures ---------------------------------------------------------------------
SET LOCAL ROLE app_user;
SELECT set_config('app.tenant_id', '', true);
SELECT t.ok('monitoring reads backlogs across restaurants without a tenant set', (SELECT outbox_waiting >= 0 AND rollup_lag_seconds >= -1 FROM platform_health()));
SELECT t.ok('without a tenant, the outbox itself shows nothing', (SELECT count(*) = 0 FROM outbox_event));
RESET ROLE;
SET LOCAL ROLE app_relay;
SELECT t.refused('the relay cannot call the monitoring function', 'SELECT * FROM platform_health()');
RESET ROLE;
ROLLBACK;
