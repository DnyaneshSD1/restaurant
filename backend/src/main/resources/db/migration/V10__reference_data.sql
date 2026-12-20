INSERT INTO permission VALUES
 ('restaurant.manage','Edit the restaurant profile and tax registrations'),
 ('branch.manage','Add and edit branches'),
 ('member.view','See employees'),('member.invite','Invite, edit and deactivate employees'),
 ('role.manage','Create roles and change permissions'),
 ('subscription.manage','Change or renew the subscription'),
 ('menu.view','See the menu'),('menu.manage','Edit the menu and prices'),
 ('table.view','See tables'),('table.manage','Edit tables, assignments and QR codes'),
 ('order.view','See orders'),('order.create','Submit and edit an order'),
 ('order.advance','Confirm and complete an order'),('order.cancel','Cancel an order the kitchen has accepted'),
 ('kitchen.view','See the kitchen display'),('kitchen.advance','Accept, reject and prepare orders'),
 ('bill.view','See bills'),('bill.request','Ask for a bill'),('bill.create','Create, split and merge bills'),
 ('bill.close','Settle a bill'),('bill.discount','Apply a discount'),('bill.cancel','Cancel a bill'),
 ('payment.view','See payments and settlements'),('payment.collect','Take a payment'),('payment.refund','Refund a payment'),
 ('register.manage','Open and close the cash register'),('gateway.manage','Connect a payment account'),
 ('inventory.view','See stock'),('inventory.adjust','Change stock, recipes and ingredients'),
 ('purchase.manage','Manage suppliers, orders and receipts'),
 ('delivery.manage','Set zones and assign deliveries'),('delivery.perform','Pick up and deliver assigned orders'),
 ('integration.manage','Connect delivery platforms'),
 ('report.basic','See the basic dashboard'),('report.revenue','See revenue and performance reports'),
 ('ai.ask','Use AI insights and the assistant'),('audit.view','See the audit log');

INSERT INTO role (code, name, home_screen, all_branches) VALUES
 ('OWNER','Owner','PORTAL',true),('ADMIN','Admin','PORTAL',true),('MANAGER','Manager','PORTAL',false),
 ('WAITER','Waiter','WAITER',false),('CHEF','Chef','KITCHEN',false),('CASHIER','Cashier','TILL',false),
 ('DELIVERY','Delivery staff','DELIVERY',false);
INSERT INTO role_permission SELECT r.id, p.code FROM role r CROSS JOIN permission p WHERE r.code = 'OWNER';
INSERT INTO role_permission SELECT r.id, p.code FROM role r CROSS JOIN permission p WHERE r.code = 'ADMIN' AND p.code <> 'subscription.manage';
INSERT INTO role_permission SELECT r.id, unnest(g.perms) FROM role r JOIN (VALUES
 ('MANAGER', ARRAY['member.view','menu.view','menu.manage','table.view','table.manage','order.view','order.create','order.advance','order.cancel','kitchen.view','kitchen.advance','bill.view','bill.request','bill.create','bill.close','bill.discount','bill.cancel','payment.view','payment.collect','register.manage','inventory.view','inventory.adjust','purchase.manage','delivery.manage','report.basic']),
 ('WAITER', ARRAY['menu.view','table.view','order.view','order.create','order.advance','bill.request']),
 ('CHEF', ARRAY['menu.view','order.view','kitchen.view','kitchen.advance']),
 ('CASHIER', ARRAY['menu.view','table.view','order.view','order.create','order.advance','bill.view','bill.request','bill.create','bill.close','payment.view','payment.collect','register.manage']),
 ('DELIVERY', ARRAY['order.view','delivery.perform'])
) AS g(code, perms) ON g.code = r.code;

INSERT INTO plan (code, name, rank) VALUES ('BASIC','Basic',1),('PRO','Pro',2),('ELITE','Elite',3),('ELITE_PLUS','Elite Plus',4);
INSERT INTO plan_price VALUES
 ('BASIC','MONTHLY',19900,'2026-01-01'),('BASIC','ANNUAL',219900,'2026-01-01'),
 ('PRO','MONTHLY',39900,'2026-01-01'),('PRO','ANNUAL',459900,'2026-01-01'),
 ('ELITE','MONTHLY',59900,'2026-01-01'),('ELITE','ANNUAL',679900,'2026-01-01'),
 ('ELITE_PLUS','MONTHLY',79900,'2026-01-01'),('ELITE_PLUS','ANNUAL',909900,'2026-01-01');

-- first_plan is where a feature starts; higher plans include it.
CREATE TEMP TABLE seed (code text, name text, area text, first_plan smallint, metered boolean DEFAULT false) ON COMMIT DROP;
INSERT INTO seed VALUES
 ('restaurant.profile','Onboarding and restaurant profile','Run the restaurant',1),
 ('menu.core','Menu, categories and visibility','Run the restaurant',1),
 ('orders.core','Customer ordering and order management','Run the restaurant',1),
 ('tables.core','Table management','Run the restaurant',1),
 ('qr.ordering','QR ordering','Run the restaurant',1),
 ('kitchen.display','Kitchen display and waiter app','Run the restaurant',1),
 ('staff.roles','Employees, roles and permissions','Run the restaurant',1),
 ('billing.basic','Basic billing and GST invoices','Run the restaurant',1),
 ('dashboard.basic','Basic dashboard','Run the restaurant',1),
 ('billing.split','Split and merge bills','Run the restaurant',2),
 ('delivery.own','Own delivery and zones','Run the restaurant',2),
 ('inventory.stock','Ingredients, stock, recipes and adjustments','Inventory',2),
 ('inventory.purchasing','Suppliers and purchases','Inventory',2),
 ('inventory.alerts','Low-stock alerts','Inventory',2),
 ('inventory.reports','Basic inventory reports','Inventory',2),
 ('payments.online','Online payments and refunds','Payments and partners',3),
 ('payments.tracking','Payment tracking and reconciliation','Payments and partners',3),
 ('register.shifts','Shift closing and cash register','Payments and partners',3),
 ('integrations.delivery','Zomato, Swiggy and other platforms','Payments and partners',3),
 ('analytics.sales','Revenue, sales and order reports','Analytics',3),
 ('analytics.inventory','Inventory analytics','Analytics',3),
 ('analytics.staff','Employee performance','Analytics',3),
 ('analytics.branch','Branch-level reporting','Analytics',3),
 ('ai.forecast','Sales, demand and peak-hour forecasts','AI',4),
 ('ai.recommendations','Menu, pricing, stock and growth recommendations','AI',4),
 ('ai.profitability','Wastage and menu profitability analysis','AI',4),
 ('ai.customers','Customer behaviour insights','AI',4);
INSERT INTO seed VALUES ('ai.assistant','Business questions in plain language','AI',4,true);
INSERT INTO feature SELECT code, name, area, metered FROM seed;
INSERT INTO plan_feature SELECT p.code, s.code, CASE WHEN s.metered THEN 300 END FROM seed s JOIN plan p ON p.rank >= s.first_plan;

INSERT INTO platform_setting VALUES
 ('subscription.grace_days','7','Days a restaurant keeps working after a failed renewal'),
 ('subscription.trial_days','14','Length of a free trial; 0 turns trials off'),
 ('otp.ttl_seconds','300','How long a one-time code is valid'),
 ('otp.max_attempts','5','Wrong tries before a code is cancelled'),
 ('admin.access_minutes','30','How long Super Admin access to one restaurant lasts');

INSERT INTO tax_rate VALUES
 ('RESTAURANT_5','2022-01-01',500,false,'Restaurant service outside specified premises'),
 ('RESTAURANT_18','2022-01-01',1800,true,'Restaurant service in specified premises'),
 ('EXEMPT','2022-01-01',0,false,'No GST');

-- Single order status (decision 8). REFUNDED means fully refunded; a partial refund
-- changes payment_status only. The path taken before a refund stays in order_event.
INSERT INTO order_transition
SELECT f, a, b, perm, reason FROM unnest(ARRAY['DINE_IN','TAKEAWAY','DELIVERY']) f, (VALUES
  ('CREATED','CONFIRMED','order.advance',false),('CONFIRMED','ACCEPTED','kitchen.advance',false),
  ('ACCEPTED','PREPARING','kitchen.advance',false),('PREPARING','READY','kitchen.advance',false),
  ('CREATED','REJECTED','kitchen.advance',true),('CONFIRMED','REJECTED','kitchen.advance',true),
  ('CREATED','CANCELLED','order.create',true),('CONFIRMED','CANCELLED','order.create',true),
  ('ACCEPTED','CANCELLED','order.cancel',true),('PREPARING','CANCELLED','order.cancel',true),('READY','CANCELLED','order.cancel',true),
  ('COMPLETED','REFUNDED','payment.refund',true),('CANCELLED','REFUNDED','payment.refund',true),('REJECTED','REFUNDED','payment.refund',true)
) t(a, b, perm, reason);
INSERT INTO order_transition VALUES
 ('DINE_IN','READY','COMPLETED','order.advance',false),('TAKEAWAY','READY','COMPLETED','order.advance',false),
 ('DELIVERY','READY','OUT_FOR_DELIVERY','delivery.perform',false),('DELIVERY','OUT_FOR_DELIVERY','DELIVERED','delivery.perform',false),
 ('DELIVERY','DELIVERED','COMPLETED','order.advance',false),('DELIVERY','OUT_FOR_DELIVERY','CANCELLED','order.cancel',true),
 ('DELIVERY','DELIVERED','REFUNDED','payment.refund',true);
ALTER TABLE order_transition ADD FOREIGN KEY (permission_code) REFERENCES permission(code);

INSERT INTO notification_template (code, channel, subject, body) VALUES
 ('order.new','IN_APP',NULL,'New order {number}, {place}'),
 ('order.ready','IN_APP',NULL,'{number} is ready for {place}'),
 ('order.ready','PUSH','Order ready','{number} is ready for {place}'),
 ('stock.low','IN_APP',NULL,'{ingredient} is low: {quantity} left at {branch}'),
 ('subscription.grace','EMAIL','Your renewal payment did not go through','We could not renew {restaurant}. New orders stop on {date} unless you pay before then.');
