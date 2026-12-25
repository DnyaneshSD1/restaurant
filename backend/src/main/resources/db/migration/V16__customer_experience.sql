-- Phase 7: ordering through a restaurant's own link, tracking, reviews, saved addresses and paying online.

-- ---- Finding a restaurant from its link -------------------------------------------------------------

-- Only restaurants open for business can be found. Called without a tenant; returns the tenant to work in.
CREATE FUNCTION resolve_slug(p_slug text) RETURNS TABLE (tenant_id uuid)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = public, pg_temp AS $$
  SELECT t.id FROM tenant t WHERE t.slug = p_slug AND t.status = 'ACTIVE' $$;
REVOKE EXECUTE ON FUNCTION resolve_slug FROM PUBLIC;
GRANT EXECUTE ON FUNCTION resolve_slug TO app_user;

-- Discovery stays off until the CA's opinion on decision 1. Turning this flag on is the only switch.
INSERT INTO feature_flag (key, enabled) VALUES ('discovery', false) ON CONFLICT (key) DO NOTHING;

-- Every listable restaurant, for discovery: published reviews only, open branches only. Distance when a point is given.
CREATE FUNCTION public_restaurants(p_query text, p_city text, p_cuisine text, p_lat numeric, p_lng numeric, p_after text, p_limit int)
RETURNS TABLE (slug text, name text, city text, cuisines text[], logo_key text, rating numeric, rating_count bigint, distance_metres int)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = public, pg_temp AS $$
  SELECT t.slug, t.name, b.city, t.cuisines, t.logo_key,
         (SELECT round(avg(r.rating), 1) FROM review r WHERE r.tenant_id = t.id AND r.status = 'PUBLISHED'),
         (SELECT count(*) FROM review r WHERE r.tenant_id = t.id AND r.status = 'PUBLISHED'),
         CASE WHEN p_lat IS NULL OR b.latitude IS NULL THEN NULL
              ELSE round(6371000 * 2 * asin(sqrt(power(sin(radians(b.latitude - p_lat) / 2), 2)
                   + cos(radians(p_lat)) * cos(radians(b.latitude)) * power(sin(radians(b.longitude - p_lng) / 2), 2))))::int END
    FROM tenant t
    JOIN LATERAL (SELECT x.city, x.latitude, x.longitude FROM branch x WHERE x.tenant_id = t.id AND x.status = 'OPEN'
                   AND (p_city IS NULL OR lower(x.city) = lower(p_city)) ORDER BY x.name LIMIT 1) b ON true
   WHERE t.status = 'ACTIVE'
     AND EXISTS (SELECT 1 FROM tenant_entitlement e WHERE e.tenant_id = t.id AND e.feature_code = 'orders.core' AND e.included)
     AND (p_query IS NULL OR t.name ILIKE '%' || p_query || '%' OR EXISTS (SELECT 1 FROM unnest(t.cuisines) c WHERE c ILIKE p_query || '%'))
     AND (p_cuisine IS NULL OR p_cuisine ILIKE ANY (t.cuisines))
     AND (p_after IS NULL OR t.slug > p_after)
   ORDER BY t.slug LIMIT p_limit $$;
REVOKE EXECUTE ON FUNCTION public_restaurants FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public_restaurants TO app_user;

-- ---- A customer's orders at every restaurant ------------------------------------------------------

-- Customers are kept per restaurant, so their history crosses tenants. This reads only the caller's own rows.
CREATE FUNCTION my_orders(p_user uuid, p_before timestamptz, p_before_id uuid, p_limit int)
RETURNS TABLE (tenant_id uuid, id uuid, number text, status text, fulfilment text, total_paise bigint, created_at timestamptz,
               restaurant text, slug text, branch text, reviewed boolean, item_count bigint)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = public, pg_temp AS $$
  SELECT o.tenant_id, o.id, o.number, o.status, o.fulfilment, o.subtotal_paise + o.tax_paise + coalesce(o.delivery_paise, 0), o.created_at,
         t.name, t.slug, b.name, EXISTS (SELECT 1 FROM review r WHERE r.tenant_id = o.tenant_id AND r.order_id = o.id),
         (SELECT coalesce(sum(i.quantity), 0) FROM order_item i WHERE i.tenant_id = o.tenant_id AND i.order_id = o.id)
    FROM customer c
    JOIN orders o ON o.tenant_id = c.tenant_id AND o.customer_id = c.id
    JOIN tenant t ON t.id = o.tenant_id
    JOIN branch b ON b.tenant_id = o.tenant_id AND b.id = o.branch_id
   WHERE c.user_id = p_user AND (o.created_at, o.id) < (p_before, p_before_id)
   ORDER BY o.created_at DESC, o.id DESC LIMIT p_limit $$;
REVOKE EXECUTE ON FUNCTION my_orders FROM PUBLIC;
GRANT EXECUTE ON FUNCTION my_orders TO app_user;

-- ---- Reviews -------------------------------------------------------------------------------------

-- A review is the customer's own words about their own finished order; restaurants cannot edit it.
ALTER TABLE review ADD CONSTRAINT body_length CHECK (body IS NULL OR length(body) <= 1000);
CREATE INDEX ON review (tenant_id, created_at DESC, id DESC) WHERE status = 'PUBLISHED';
CREATE FUNCTION guard_review() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE s text;
BEGIN
  SELECT status INTO s FROM orders WHERE tenant_id = NEW.tenant_id AND id = NEW.order_id;
  IF s NOT IN ('COMPLETED','DELIVERED') THEN
    RAISE EXCEPTION 'Only a finished order can be reviewed' USING ERRCODE = 'check_violation';
  END IF;
  IF NOT EXISTS (SELECT 1 FROM orders WHERE tenant_id = NEW.tenant_id AND id = NEW.order_id AND customer_id = NEW.customer_id) THEN
    RAISE EXCEPTION 'A review comes from the customer who ordered' USING ERRCODE = 'check_violation';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER guard_review BEFORE INSERT ON review FOR EACH ROW EXECUTE FUNCTION guard_review();
REVOKE UPDATE, DELETE ON review FROM app_user;

-- ---- Saved addresses -----------------------------------------------------------------------------

ALTER TABLE user_address ADD COLUMN created_at timestamptz NOT NULL DEFAULT now(),
  ADD CONSTRAINT label_length CHECK (label IS NULL OR length(label) <= 40);
-- Addresses belong to a person, not a restaurant: each person sees and changes only their own.
ALTER TABLE user_address ENABLE ROW LEVEL SECURITY;
CREATE POLICY own_addresses ON user_address USING (user_id = current_app_user()) WITH CHECK (user_id = current_app_user());

-- ---- Paying online ---------------------------------------------------------------------------------

-- A customer pays a takeaway or delivery order online, into the restaurant's own Razorpay account.
-- The guest picks UPI, card or net banking on Razorpay's page; card details never reach us.
ALTER TABLE payment DROP CONSTRAINT payment_method_check;
ALTER TABLE payment ADD CONSTRAINT payment_method_check CHECK (method IN ('CASH','UPI','CREDIT_CARD','DEBIT_CARD','NET_BANKING','WALLET','PAYMENT_LINK','ONLINE')),
  ADD COLUMN paid_by_customer boolean NOT NULL DEFAULT false,
  -- A customer pays online on Razorpay's hosted page, made as a payment link on the restaurant's own account.
  ADD CONSTRAINT online_through_gateway CHECK (method <> 'ONLINE' OR (gateway_account_id IS NOT NULL AND paid_by_customer));

-- ---- Public addresses ----------------------------------------------------------------------------

-- A restaurant's page is /restaurant/{slug}, beside the portal's own pages. Every portal page name is reserved,
-- or its page would hide the restaurant's. A restaurant already holding one (none should) keeps a working link.
UPDATE tenant SET slug = slug || '-restaurant'
 WHERE slug IN ('tables','branches','audit-log','support','kitchen','reports','delivery','deliveries','integrations','insights','floor','purchasing','subscription');
ALTER TABLE tenant ADD CONSTRAINT reserved_page_names CHECK (slug NOT IN ('dashboard','orders','menu','inventory','billing','payments','employees','settings',
  'tables','branches','audit-log','support','kitchen','reports','delivery','deliveries','integrations','insights','floor','purchasing','subscription'));
