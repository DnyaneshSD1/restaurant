-- Phase 4: the kitchen display, live updates, notices, bills, invoices and the till.

-- Kitchen stations. A category belongs to at most one station in a branch; the app checks that.
GRANT DELETE ON kitchen_station, station_category TO app_user;
CREATE INDEX ON order_item (tenant_id, order_id, prep);
-- orders.priority: 0 normal, 1 rush. The kitchen sees rush orders first.
ALTER TABLE orders ADD CONSTRAINT priority_known CHECK (priority IN (0, 1));

-- A table asks for the bill; the till sees it at once.
ALTER TABLE table_session ADD COLUMN bill_requested_at timestamptz;

-- Bills come from a table's visit or from chosen orders, and remember the registration that issues their invoice.
ALTER TABLE bill
  ADD COLUMN table_session_id uuid, ADD COLUMN tax_registration_id uuid, ADD COLUMN label text NOT NULL DEFAULT '' CHECK (length(label) <= 60),
  ADD COLUMN created_by uuid, ADD COLUMN cancelled_at timestamptz,
  ADD FOREIGN KEY (tenant_id, table_session_id) REFERENCES table_session (tenant_id, id),
  ADD FOREIGN KEY (tenant_id, tax_registration_id) REFERENCES tax_registration (tenant_id, id),
  ADD FOREIGN KEY (tenant_id, created_by) REFERENCES membership (tenant_id, id);
-- A restaurant bill never needs integrated GST: food is served where it is sold.
ALTER TABLE bill ADD CONSTRAINT no_igst CHECK (igst_paise = 0), ADD CONSTRAINT halves_equal CHECK (cgst_paise = sgst_paise);
CREATE INDEX ON bill (tenant_id, branch_id, status, created_at DESC);
CREATE INDEX ON bill (tenant_id, table_session_id);
CREATE INDEX ON bill_line (tenant_id, order_item_id);
CREATE INDEX ON invoice (tenant_id, issued_at);

-- A bill that is settled or cancelled stays as it was.
CREATE FUNCTION guard_bill() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF OLD.status = 'CANCELLED' THEN
    RAISE EXCEPTION 'A cancelled bill cannot change' USING ERRCODE = 'check_violation';
  END IF;
  IF OLD.status = 'SETTLED' AND (NEW.status <> 'CANCELLED' OR NEW.subtotal_paise <> OLD.subtotal_paise OR NEW.discount_paise <> OLD.discount_paise
      OR NEW.cgst_paise <> OLD.cgst_paise OR NEW.round_off_paise <> OLD.round_off_paise) THEN
    RAISE EXCEPTION 'A settled bill can only be cancelled with a credit note' USING ERRCODE = 'check_violation';
  END IF;
  IF NEW.status = 'SETTLED' AND OLD.status = 'OPEN' THEN NEW.settled_at := now(); END IF;
  IF NEW.status = 'CANCELLED' THEN NEW.cancelled_at := now(); END IF;
  NEW.version := OLD.version + 1;
  RETURN NEW;
END $$;
CREATE TRIGGER guard_bill BEFORE UPDATE ON bill FOR EACH ROW EXECUTE FUNCTION guard_bill();

-- Lines are added only while the bill is open.
CREATE FUNCTION guard_bill_open() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF (SELECT status FROM bill WHERE tenant_id = NEW.tenant_id AND id = NEW.bill_id) <> 'OPEN' THEN
    RAISE EXCEPTION 'Lines go only on an open bill' USING ERRCODE = 'check_violation';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER guard_bill_open BEFORE INSERT ON bill_line FOR EACH ROW EXECUTE FUNCTION guard_bill_open();

-- One invoice per settled bill, and only for a settled bill.
CREATE FUNCTION guard_invoice() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF (SELECT status FROM bill WHERE tenant_id = NEW.tenant_id AND id = NEW.bill_id) <> 'SETTLED' THEN
    RAISE EXCEPTION 'Only a settled bill gets an invoice' USING ERRCODE = 'check_violation';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER guard_invoice BEFORE INSERT ON invoice FOR EACH ROW EXECUTE FUNCTION guard_invoice();
-- A credit note never exceeds its invoice, counting earlier notes.
CREATE FUNCTION guard_credit_note() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE billed bigint; noted bigint;
BEGIN
  SELECT b.total_paise INTO billed FROM invoice i JOIN bill b ON b.tenant_id = i.tenant_id AND b.id = i.bill_id
   WHERE i.tenant_id = NEW.tenant_id AND i.id = NEW.invoice_id FOR UPDATE OF b; -- invoices cannot be updated, so the bill holds the lock
  SELECT coalesce(sum(amount_paise), 0) INTO noted FROM credit_note WHERE tenant_id = NEW.tenant_id AND invoice_id = NEW.invoice_id;
  IF noted + NEW.amount_paise > billed THEN
    RAISE EXCEPTION 'Credit notes would exceed the invoice' USING ERRCODE = 'check_violation';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER guard_credit_note BEFORE INSERT ON credit_note FOR EACH ROW EXECUTE FUNCTION guard_credit_note();
ALTER TABLE credit_note ADD COLUMN tax_registration_id uuid, ADD COLUMN financial_year char(4),
  ADD FOREIGN KEY (tenant_id, tax_registration_id) REFERENCES tax_registration (tenant_id, id);

-- The till: one open register per branch, payments that never exceed what is owed.
CREATE UNIQUE INDEX one_open_register ON register_shift (tenant_id, branch_id) WHERE closed_at IS NULL;
ALTER TABLE register_shift ADD COLUMN closed_by uuid, ADD FOREIGN KEY (tenant_id, closed_by) REFERENCES membership (tenant_id, id),
  ADD CONSTRAINT amounts_sane CHECK (opening_paise >= 0 AND (counted_paise IS NULL OR counted_paise >= 0)),
  ADD CONSTRAINT difference_explained CHECK (closed_at IS NULL OR counted_paise = expected_paise OR coalesce(trim(difference_note), '') <> '');
ALTER TABLE payment ADD COLUMN taken_by uuid, ADD FOREIGN KEY (tenant_id, taken_by) REFERENCES membership (tenant_id, id),
  ADD CONSTRAINT cash_in_register CHECK (method <> 'CASH' OR gateway_account_id IS NOT NULL OR shift_id IS NOT NULL);
CREATE INDEX ON payment (tenant_id, bill_id);
CREATE INDEX ON payment (tenant_id, shift_id);
CREATE FUNCTION guard_payment() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE owed bigint; paid bigint; state text;
BEGIN
  SELECT total_paise, status INTO owed, state FROM bill WHERE tenant_id = NEW.tenant_id AND id = NEW.bill_id FOR UPDATE;
  IF state <> 'OPEN' AND TG_OP = 'INSERT' THEN
    RAISE EXCEPTION 'Payments go only on an open bill' USING ERRCODE = 'check_violation';
  END IF;
  SELECT coalesce(sum(amount_paise), 0) INTO paid FROM payment
   WHERE tenant_id = NEW.tenant_id AND bill_id = NEW.bill_id AND status = 'CAPTURED' AND id <> NEW.id;
  IF NEW.status = 'CAPTURED' AND TG_OP = 'INSERT' AND paid + NEW.amount_paise > owed THEN
    RAISE EXCEPTION 'Payments would exceed the bill' USING ERRCODE = 'check_violation';
  END IF;
  IF NEW.shift_id IS NOT NULL AND (SELECT closed_at FROM register_shift WHERE tenant_id = NEW.tenant_id AND id = NEW.shift_id) IS NOT NULL THEN
    RAISE EXCEPTION 'That register is closed' USING ERRCODE = 'check_violation';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER guard_payment BEFORE INSERT OR UPDATE ON payment FOR EACH ROW EXECUTE FUNCTION guard_payment();

-- Notices. In-app ones belong to one person at one restaurant. Email and text messages that failed wait here,
-- sealed with the data key because they hold sign-in links, and are cleared once sent or given up.
ALTER TABLE notification ALTER COLUMN user_id DROP NOT NULL,
  ADD COLUMN address text, ADD COLUMN sealed bytea, ADD COLUMN next_attempt_at timestamptz NOT NULL DEFAULT now(),
  ADD CONSTRAINT has_recipient CHECK (status <> 'QUEUED' OR user_id IS NOT NULL OR address IS NOT NULL);
CREATE INDEX ON notification (user_id, tenant_id, created_at DESC) WHERE channel = 'IN_APP';
CREATE INDEX ON notification (next_attempt_at) WHERE status = 'QUEUED' AND channel IN ('EMAIL', 'SMS');
-- A person may mark their own notices read, and nothing else.
REVOKE UPDATE ON notification FROM app_user;
GRANT UPDATE (read_at) ON notification TO app_user;

CREATE FUNCTION queue_message(p_channel text, p_address text, p_template text, p_sealed bytea) RETURNS uuid
LANGUAGE sql SECURITY DEFINER SET search_path = public, pg_temp AS $$
  INSERT INTO notification (event_id, channel, address, template_code, sealed, attempts, next_attempt_at)
  VALUES (gen_random_uuid(), p_channel, p_address, p_template, p_sealed, 1, now() + interval '30 seconds') RETURNING id
$$;
REVOKE EXECUTE ON FUNCTION queue_message FROM PUBLIC;
GRANT EXECUTE ON FUNCTION queue_message TO app_user;

-- The sender takes a few at a time and holds them for two minutes, so two servers never send one twice.
CREATE FUNCTION claim_messages(p_limit int) RETURNS TABLE (id uuid, channel text, address text, template_code text, sealed bytea, attempts smallint)
LANGUAGE sql SECURITY DEFINER SET search_path = public, pg_temp AS $$
  UPDATE notification n SET next_attempt_at = now() + interval '2 minutes'
   WHERE n.id IN (SELECT q.id FROM notification q WHERE q.status = 'QUEUED' AND q.channel IN ('EMAIL', 'SMS') AND q.next_attempt_at <= now()
                   ORDER BY q.next_attempt_at LIMIT p_limit FOR UPDATE SKIP LOCKED)
  RETURNING n.id, n.channel, n.address, n.template_code, n.sealed, n.attempts
$$;
CREATE FUNCTION finish_message(p_id uuid, p_sent boolean, p_error text) RETURNS void
LANGUAGE sql SECURITY DEFINER SET search_path = public, pg_temp AS $$
  UPDATE notification SET
    status = CASE WHEN p_sent THEN 'SENT' WHEN attempts >= 6 THEN 'FAILED' ELSE 'QUEUED' END,
    sent_at = CASE WHEN p_sent THEN now() END,
    attempts = CASE WHEN p_sent THEN attempts ELSE attempts + 1 END,
    last_error = left(p_error, 300),
    next_attempt_at = now() + make_interval(secs => 30 * power(2, least(attempts, 8))),
    sealed = CASE WHEN p_sent OR attempts >= 6 THEN NULL ELSE sealed END,
    address = CASE WHEN p_sent OR attempts >= 6 THEN NULL ELSE address END
   WHERE id = p_id
$$;
REVOKE EXECUTE ON FUNCTION claim_messages, finish_message FROM PUBLIC;
GRANT EXECUTE ON FUNCTION claim_messages, finish_message TO app_relay;

UPDATE notification_template SET body = 'New order at {place} is waiting for you to confirm it' WHERE code = 'order.new' AND channel = 'IN_APP';
UPDATE notification_template SET body = '{place}: order {number} is ready to serve' WHERE code = 'order.ready' AND channel IN ('IN_APP', 'PUSH');
INSERT INTO notification_template (code, channel, subject, body) VALUES ('bill.requested', 'IN_APP', NULL, '{place} asked for the bill');

-- A repeated request makes one bill; a split remembers where its parts came from.
ALTER TABLE bill ADD COLUMN idempotency_key text, ADD COLUMN split_from uuid,
  ADD CONSTRAINT bill_idempotency UNIQUE (tenant_id, idempotency_key),
  ADD FOREIGN KEY (tenant_id, split_from) REFERENCES bill (tenant_id, id);

-- A customer finds the restaurant of a bill that includes one of their own orders.
CREATE FUNCTION resolve_my_bill(p_bill uuid) RETURNS TABLE (tenant_id uuid)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = public, pg_temp AS $$
  SELECT DISTINCT b.tenant_id FROM bill b
    JOIN bill_line l ON l.tenant_id = b.tenant_id AND l.bill_id = b.id
    JOIN order_item i ON i.tenant_id = l.tenant_id AND i.id = l.order_item_id
    JOIN orders o ON o.tenant_id = i.tenant_id AND o.id = i.order_id
    JOIN customer c ON c.tenant_id = o.tenant_id AND c.id = o.customer_id
   WHERE b.id = p_bill AND c.user_id = current_app_user()
$$;
REVOKE EXECUTE ON FUNCTION resolve_my_bill FROM PUBLIC;
GRANT EXECUTE ON FUNCTION resolve_my_bill TO app_user;

-- Super Admin edits the wording of messages; which values a message holds stays fixed in code.
GRANT UPDATE (subject, body) ON notification_template TO app_admin;
