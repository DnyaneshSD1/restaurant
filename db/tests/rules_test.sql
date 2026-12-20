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
RESET ROLE;
SELECT t.ok('yearly savings: 189, 189, 389, 489 rupees', (SELECT array_agg((m.per_branch_paise*12 - a.per_branch_paise)/100 ORDER BY p.rank) = ARRAY[189,189,389,489]::bigint[]
  FROM plan p JOIN plan_price m ON m.plan_code = p.code AND m.cycle='MONTHLY' JOIN plan_price a ON a.plan_code = p.code AND a.cycle='ANNUAL'));
ROLLBACK;
