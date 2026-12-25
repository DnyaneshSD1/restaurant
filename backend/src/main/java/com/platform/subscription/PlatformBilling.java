package com.platform.subscription;

import com.platform.common.audit.AuditLog;
import com.platform.common.database.PlatformDatabase;
import com.platform.common.events.Outbox;
import com.platform.common.payments.Razorpay;
import com.platform.common.payments.RazorpayProperties;
import com.platform.common.web.ApiException;
import com.platform.common.web.ErrorCode;
import com.platform.notification.Messages;
import com.platform.subscription.SubscriptionData.Change;
import com.platform.subscription.SubscriptionData.Checkout;
import com.platform.subscription.SubscriptionData.Invoice;
import com.platform.subscription.SubscriptionData.Quote;
import com.platform.subscription.SubscriptionData.View;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/**
 * The platform charging restaurants: quotes, plan changes, invoices, renewals, payment and the clock. Everything here
 * writes through the platform connection, because restaurant requests may read their subscription but never change it.
 *
 * <p>Rules: the price is per open branch. An upgrade, or a year instead of a month, starts once its invoice is paid, and
 * the unused part of the current term is credited by the day. A downgrade, or a month instead of a year, waits for the
 * renewal. The renewal invoice is issued a few days before the term ends; unpaid at the end, the restaurant gets a grace
 * period and then expires. A branch opened mid-term is charged for the rest of the term.
 */
@Service
public class PlatformBilling {
    private static final Logger log = LoggerFactory.getLogger(PlatformBilling.class);
    static final Map<String, String> PLAN_NAMES = Map.of("BASIC", "Basic", "PRO", "Pro", "ELITE", "Elite", "ELITE_PLUS", "Elite Plus");
    private static final Map<String, Integer> RANK = Map.of("BASIC", 1, "PRO", 2, "ELITE", 3, "ELITE_PLUS", 4);
    /** An upgrade's price holds this long, because its credit is worked out from today. */
    private static final long UPGRADE_HOLD_DAYS = 2;

    record Sub(UUID id, UUID tenantId, String plan, String nextPlan, String cycle, String nextCycle, String status, Instant periodStart, Instant periodEnd,
               Instant graceUntil, UUID promotionId, Instant now) {}

    /** Something to do after the transaction commits, such as an email: nobody hears of a change that did not happen. */
    private record Mail(String template, UUID tenantId, Map<String, String> values) {}

    private record Promo(UUID id, String code, int percentOff) {}

    private final PlatformDatabase platform;
    private final Outbox outbox;
    private final AuditLog audit;
    private final Messages messages;
    private final Razorpay razorpay;
    private final SellerProperties seller;
    private final ObjectMapper json;

    PlatformBilling(PlatformDatabase platform, Outbox outbox, AuditLog audit, Messages messages, Razorpay razorpay, SellerProperties seller, ObjectMapper json) {
        this.platform = platform;
        this.outbox = outbox;
        this.audit = audit;
        this.messages = messages;
        this.razorpay = razorpay;
        this.seller = seller;
        this.json = json;
    }

    public boolean canPayOnline() {
        return razorpay.properties().platformAccount();
    }

    // ---------------------------------------------------------------- reading

    public List<SubscriptionData.Plan> plans() {
        return platform.in(db -> db.sql("SELECT code, name FROM plan WHERE is_public ORDER BY rank").query((r, n) -> r.getString(1) + "|" + r.getString(2)).list()
                .stream().map(s -> plan(db, s.split("\\|")[0], s.split("\\|")[1])).toList());
    }

    SubscriptionData.Plan plan(JdbcClient db, String code, String name) {
        List<SubscriptionData.Feature> features = db.sql("""
                SELECT f.code, pf.plan_code IS NOT NULL AS included,
                       (SELECT x.plan_code FROM plan_feature x JOIN plan p ON p.code = x.plan_code WHERE x.feature_code = f.code ORDER BY p.rank LIMIT 1) AS lowest
                  FROM feature f LEFT JOIN plan_feature pf ON pf.feature_code = f.code AND pf.plan_code = ? ORDER BY f.code""")
                .param(code).query((r, n) -> new SubscriptionData.Feature(r.getString(1), r.getBoolean(2), r.getString(3))).list();
        List<SubscriptionData.Price> later = db.sql("SELECT cycle, per_branch_paise, valid_from FROM plan_price WHERE plan_code = ? AND valid_from > current_date ORDER BY valid_from, cycle")
                .param(code).query((r, n) -> new SubscriptionData.Price(r.getString(1), r.getLong(2), r.getObject(3, java.time.LocalDate.class))).list();
        return new SubscriptionData.Plan(code, name, price(db, code, "MONTHLY", Instant.now()), price(db, code, "ANNUAL", Instant.now()), features, later);
    }

    public View view(UUID tenantId) {
        return platform.in(db -> view(db, sub(db, tenantId, false)));
    }

    View view(JdbcClient db, Sub s) {
        int branches = branches(db, s);
        String plan = s.nextPlan() != null ? s.nextPlan() : s.plan();
        String cycle = s.nextCycle() != null ? s.nextCycle() : s.cycle();
        long term = price(db, plan, cycle, s.periodEnd()) * branches;
        List<Invoice> open = db.sql(INVOICE + " WHERE i.tenant_id = ? AND i.status = 'OPEN' ORDER BY i.issued_at").param(s.tenantId()).query(this::invoice).list();
        return new View(s.id(), s.plan(), PLAN_NAMES.get(s.plan()), s.nextPlan(), s.cycle(), s.nextCycle(), s.status(), branches, term + Pricing.tax(term, seller.gstBps()),
                s.periodStart(), s.periodEnd(), s.graceUntil(), false, canPayOnline(), open);
    }

    public List<Invoice> invoices(UUID tenantId, Instant before, UUID beforeId, int limit) {
        return platform.in(db -> db.sql(INVOICE + " WHERE i.tenant_id = :tenant AND (i.issued_at, i.id) < (:at, :id) ORDER BY i.issued_at DESC, i.id DESC LIMIT :limit")
                .param("tenant", tenantId).param("at", Timestamp.from(before)).param("id", beforeId).param("limit", limit + 1).query(this::invoice).list());
    }

    /** For Super Admin: every restaurant's invoices, with names. */
    public List<Invoice> allInvoices(String status, UUID tenantId, Instant before, UUID beforeId, int limit) {
        return platform.in(db -> db.sql(INVOICE + """
                 WHERE (:status::text IS NULL OR i.status = :status::text) AND (:tenant::uuid IS NULL OR i.tenant_id = :tenant::uuid)
                   AND (i.issued_at, i.id) < (:at, :id) ORDER BY i.issued_at DESC, i.id DESC LIMIT :limit""")
                .param("status", status).param("tenant", tenantId).param("at", Timestamp.from(before)).param("id", beforeId).param("limit", limit + 1)
                .query((r, n) -> withName(invoice(r, n), r)).list());
    }

    /** What the PDF prints. {@code tenantId} null means Super Admin, who may read any. */
    public Paper paper(UUID tenantId, UUID invoiceId) {
        return platform.in(db -> db.sql("SELECT number, status, snapshot::text, issued_at, paid_at, subtotal_paise, credit_paise, discount_paise, tax_paise, total_paise, intra_state FROM platform_invoice WHERE id = ? AND (?::uuid IS NULL OR tenant_id = ?::uuid)")
                .param(invoiceId).param(tenantId).param(tenantId)
                .query((r, n) -> new Paper(r.getString(1), r.getString(2), json.readTree(r.getString(3)), r.getObject(4, OffsetDateTime.class).toInstant(),
                        r.getObject(5, OffsetDateTime.class) == null ? null : r.getObject(5, OffsetDateTime.class).toInstant(), r.getLong(6), r.getLong(7), r.getLong(8), r.getLong(9), r.getLong(10), r.getBoolean(11)))
                .optional().orElseThrow(ApiException::notFound));
    }

    public record Document(String number, byte[] pdf) {}

    /** The invoice as a PDF. {@code tenantId} null means Super Admin. */
    public Document document(UUID tenantId, UUID invoiceId) {
        Paper p = paper(tenantId, invoiceId);
        return new Document(p.number(), InvoicePdf.pdf(p));
    }

    public record Paper(String number, String status, tools.jackson.databind.JsonNode snapshot, Instant issuedAt, Instant paidAt, long subtotal, long credit, long discount, long tax,
                        long total, boolean intraState) {}

    // ---------------------------------------------------------------- changing the plan

    public Quote quote(UUID tenantId, Change change) {
        return platform.in(db -> decide(db, sub(db, tenantId, false), change).quote());
    }

    /** What a change would do, and the invoice it needs. */
    private record Decision(Quote quote, boolean now, boolean free, Promo promo, Instant coversFrom, Instant coversTo, int branches) {}

    private Decision decide(JdbcClient db, Sub s, Change c) {
        if (Boolean.TRUE.equals(c.autoRenew())) {
            throw ApiException.field("autoRenew", "Automatic renewal is not available yet. The renewal invoice is emailed a week before the term ends.");
        }
        String plan = c.plan() != null ? c.plan() : s.plan();
        String cycle = c.cycle() != null ? c.cycle() : s.cycle();
        Promo promo = c.promotionCode() == null ? null : promotion(db, s.tenantId(), c.promotionCode().toUpperCase(), plan);
        int branches = branches(db, s);
        int bps = seller.gstBps();
        if ("CANCELLED".equals(s.status())) {
            throw new ApiException(ErrorCode.CONFLICT, "This subscription has been closed. Contact support to open it again.");
        }
        boolean up = RANK.get(plan) > RANK.get(s.plan());
        boolean down = RANK.get(plan) < RANK.get(s.plan());
        boolean toAnnual = "ANNUAL".equals(cycle) && "MONTHLY".equals(s.cycle());
        boolean toMonthly = "MONTHLY".equals(cycle) && "ANNUAL".equals(s.cycle());

        if ("TRIAL".equals(s.status())) {
            // Free and at once; the first invoice follows the trial.
            long next = price(db, plan, cycle, s.periodEnd()) * branches;
            long discount = promo == null ? 0 : Pricing.discount(next, 0, promo.percentOff());
            long tax = Pricing.tax(next - discount, bps);
            return new Decision(new Quote("NOW", plan, cycle, 0, 0, 0, 0, 0, next - discount + tax, s.now(),
                    "Changes during the trial are free. Your first invoice, for " + money(next - discount + tax) + ", comes before the trial ends."), true, true, promo, null, null, branches);
        }
        if (up && toMonthly) {
            throw ApiException.field("cycle", "Upgrade first. You can switch to monthly at the renewal.");
        }
        long followingTerm = price(db, plan, cycle, s.periodEnd()) * branches;
        long following = followingTerm + Pricing.tax(followingTerm, bps);
        if (up || toAnnual) {
            if (!"ACTIVE".equals(s.status())) {
                throw new ApiException(ErrorCode.CONFLICT, "Pay the open renewal first, then change the plan.");
            }
            if (renewalPaid(db, s)) {
                throw new ApiException(ErrorCode.CONFLICT, "Your next term is already paid. You can change the plan once it starts.");
            }
            long termDays = Pricing.termDays(s.periodStart(), s.periodEnd());
            long left = Pricing.wholeDays(s.now(), s.periodEnd());
            long paid = price(db, s.plan(), s.cycle(), s.periodStart()) * branches;
            long credit = Pricing.share(paid, left, termDays);
            long subtotal;
            Instant from;
            Instant to;
            String explanation;
            if (toAnnual) {
                from = s.now();
                to = Pricing.termEnd(from, cycle);
                subtotal = price(db, plan, cycle, from) * branches;
                explanation = "A year of " + PLAN_NAMES.get(plan) + " starts when you pay, less " + left + " unused days of this term.";
            } else {
                from = s.now();
                to = s.periodEnd();
                subtotal = Pricing.share(price(db, plan, cycle, s.periodStart()) * branches, left, termDays);
                explanation = PLAN_NAMES.get(plan) + " starts when you pay. You pay the difference for the " + left + " days left in this term.";
            }
            long discount = promo == null ? 0 : Pricing.discount(subtotal, credit, promo.percentOff());
            credit = Math.min(credit, subtotal);
            long tax = Pricing.tax(subtotal - credit - discount, bps);
            return new Decision(new Quote("NOW", plan, cycle, subtotal, credit, discount, tax, subtotal - credit - discount + tax, following, s.now(), explanation),
                    true, false, promo, from, to, branches);
        }
        if (down || toMonthly) {
            long discount = promo == null ? 0 : Pricing.discount(followingTerm, 0, promo.percentOff());
            long tax = Pricing.tax(followingTerm - discount, bps);
            return new Decision(new Quote("AT_RENEWAL", plan, cycle, 0, 0, discount, 0, 0, followingTerm - discount + tax, s.periodEnd(),
                    PLAN_NAMES.get(plan) + (toMonthly ? " monthly" : "") + " starts at the renewal on " + date(s.periodEnd()) + ". Nothing changes until then, and nothing is deleted."),
                    false, false, promo, null, null, branches);
        }
        long term = price(db, s.plan(), s.cycle(), s.periodEnd()) * branches;
        long discount = promo == null ? 0 : Pricing.discount(term, 0, promo.percentOff());
        return new Decision(new Quote("AT_RENEWAL", plan, cycle, 0, 0, discount, 0, 0, term - discount + Pricing.tax(term - discount, bps), s.periodEnd(),
                s.nextPlan() != null || s.nextCycle() != null ? "Your plan stays as it is at the renewal." : "This is your current plan."), false, false, promo, null, null, branches);
    }

    public View change(UUID tenantId, UUID userId, Change change) {
        List<Mail> mail = new ArrayList<>();
        View v = platform.in(db -> {
            Sub s = sub(db, tenantId, true);
            Decision d = decide(db, s, change);
            Quote q = d.quote();
            Map<String, Object> before = Map.of("plan", s.plan(), "cycle", s.cycle());
            if (d.free()) {
                db.sql("UPDATE subscription SET plan_code = ?, cycle = ?, next_plan_code = NULL, next_cycle = NULL, promotion_id = coalesce(?, promotion_id), updated_at = now() WHERE tenant_id = ? AND id = ?")
                        .param(q.plan()).param(q.cycle()).param(d.promo() == null ? null : d.promo().id()).param(tenantId).param(s.id()).update();
                voidOpenRenewal(db, s, "The plan changed during the trial");
                changed(db, tenantId);
            } else if (d.now()) {
                db.sql("UPDATE platform_invoice SET status = 'VOID', void_reason = 'Replaced by a newer quote' WHERE tenant_id = ? AND subscription_id = ? AND kind = 'UPGRADE' AND status = 'OPEN'")
                        .param(tenantId).param(s.id()).update();
                Invoice inv = issue(db, s, "UPGRADE", q.plan(), q.cycle(), d.coversFrom(), d.coversTo(), s.now().plus(java.time.Duration.ofDays(UPGRADE_HOLD_DAYS)), d.branches(),
                        q.subtotal(), q.credit(), d.promo(), upgradeText(s, q));
                mail.add(invoiceMail(inv, tenantId));
            } else {
                String nextPlan = q.plan().equals(s.plan()) ? null : q.plan();
                String nextCycle = q.cycle().equals(s.cycle()) ? null : q.cycle();
                db.sql("UPDATE subscription SET next_plan_code = ?, next_cycle = ?, promotion_id = coalesce(?, promotion_id), updated_at = now() WHERE tenant_id = ? AND id = ?")
                        .param(nextPlan).param(nextCycle).param(d.promo() == null ? null : d.promo().id()).param(tenantId).param(s.id()).update();
                voidOpenRenewal(db, s, "The plan for the next term changed");
            }
            audit.write(db, new AuditLog.Entry(tenantId, userId, AuditLog.By.MEMBER, d.now() ? (d.free() ? "Changed the plan" : "Asked to upgrade the plan") : "Chose the plan for the next term",
                    "subscription", s.id(), before, Map.of("plan", q.plan(), "cycle", q.cycle()), null));
            List<Mail> more = work(db, sub(db, tenantId, true));
            mail.addAll(more);
            return view(db, sub(db, tenantId, false));
        });
        send(mail);
        return v;
    }

    private String upgradeText(Sub s, Quote q) {
        return q.cycle().equals(s.cycle()) ? PLAN_NAMES.get(q.plan()) + " for the rest of the term to " + date(s.periodEnd())
                : PLAN_NAMES.get(q.plan()) + ", a year from payment";
    }

    // ---------------------------------------------------------------- paying

    public Checkout checkout(UUID tenantId, UUID invoiceId) {
        if (!canPayOnline()) {
            throw new ApiException(ErrorCode.CONFLICT, "Online payment is not set up on this platform yet. Contact support to pay by bank transfer.");
        }
        record Open(String number, long total, String status, String orderRef, String description, String restaurant, String email, String phone) {}
        Open o = platform.in(db -> db.sql("""
                SELECT i.number, i.total_paise AS total, i.status, i.provider_order_ref AS order_ref, i.snapshot->'lines'->0->>'description' AS description, t.name AS restaurant,
                       (SELECT u.email FROM membership m JOIN role r ON r.id = m.role_id JOIN user_account u ON u.id = m.user_id
                         WHERE m.tenant_id = t.id AND r.code = 'OWNER' AND m.status = 'ACTIVE' LIMIT 1) AS email,
                       (SELECT u.phone_e164 FROM membership m JOIN role r ON r.id = m.role_id JOIN user_account u ON u.id = m.user_id
                         WHERE m.tenant_id = t.id AND r.code = 'OWNER' AND m.status = 'ACTIVE' LIMIT 1) AS phone
                  FROM platform_invoice i JOIN tenant t ON t.id = i.tenant_id WHERE i.id = ? AND i.tenant_id = ?""")
                .param(invoiceId).param(tenantId).query(Open.class).optional().orElseThrow(ApiException::notFound));
        if (!"OPEN".equals(o.status())) {
            throw new ApiException(ErrorCode.CONFLICT, "PAID".equals(o.status()) ? "This invoice is already paid." : "This invoice was voided.");
        }
        String order = o.orderRef();
        if (order == null) {
            try {
                order = razorpay.createOrder(razorpay.properties().platformKey(), o.total(), o.number(), Map.of("invoice_id", invoiceId.toString(), "tenant_id", tenantId.toString()));
            } catch (Razorpay.Failure f) {
                throw f.toApi();
            }
            String made = order;
            platform.in(db -> db.sql("UPDATE platform_invoice SET provider_order_ref = ? WHERE id = ? AND provider_order_ref IS NULL AND status = 'OPEN'").param(made).param(invoiceId).update());
        }
        return new Checkout(order, razorpay.properties().keyId(), o.total(), invoiceId, "Invoice " + o.number() + (o.description() == null ? "" : ": " + o.description()),
                o.restaurant(), new SubscriptionData.Prefill(o.email(), o.phone()));
    }

    /** Checkout's signed answer proves payment at once; the webhook may follow and changes nothing more. */
    public View verify(UUID tenantId, String orderId, String paymentId, String signature) {
        if (!Razorpay.validCheckout(orderId, paymentId, signature, razorpay.properties().keySecret())) {
            throw ApiException.field("signature", "This payment could not be confirmed. If money was taken, it will show here within a few minutes.");
        }
        UUID invoice = platform.in(db -> db.sql("SELECT id FROM platform_invoice WHERE provider_order_ref = ? AND tenant_id = ?").param(orderId).param(tenantId)
                .query(UUID.class).optional().orElseThrow(ApiException::notFound));
        paid(invoice, paymentId, null, null, null);
        return view(tenantId);
    }

    /** Razorpay's event for the platform account. Repeats and unrelated events change nothing. */
    public void webhook(String body, String signature, String eventId) {
        if (!Razorpay.validWebhook(body, signature, razorpay.properties().webhookSecret())) {
            throw new ApiException(ErrorCode.BAD_REQUEST, "The signature does not match.");
        }
        var event = json.readTree(body);
        String id = eventId != null && !eventId.isBlank() ? eventId : event.path("id").asString(Integer.toHexString(body.hashCode()));
        String type = event.path("event").asString();
        boolean fresh = platform.in(db -> db.sql("""
                INSERT INTO webhook_event (tenant_id, provider, provider_event_id, payload, event_type) VALUES (NULL, 'RAZORPAY_PLATFORM', ?, ?::jsonb, ?)
                ON CONFLICT (tenant_id, provider, provider_event_id) DO NOTHING""").param(id).param(body).param(type).update() == 1);
        if (!fresh) {
            return;
        }
        var payment = event.path("payload").path("payment").path("entity");
        if (List.of("order.paid", "payment.captured").contains(type) && !payment.isMissingNode()) {
            String order = payment.path("order_id").asString(null);
            UUID invoice = order == null ? null
                    : platform.in(db -> db.sql("SELECT id FROM platform_invoice WHERE provider_order_ref = ?").param(order).query(UUID.class).optional().orElse(null));
            if (invoice != null) {
                paid(invoice, payment.path("id").asString(), payment.path("amount").asLong(), null, null);
            }
        }
        platform.in(db -> db.sql("UPDATE webhook_event SET processed_at = now(), attempts = attempts + 1 WHERE tenant_id IS NULL AND provider = 'RAZORPAY_PLATFORM' AND provider_event_id = ?")
                .param(id).update());
    }

    /** Super Admin records a bank transfer or similar. */
    public Invoice recordPaid(UUID invoiceId, String note, UUID admin) {
        paid(invoiceId, null, null, note, admin);
        return platform.in(db -> db.sql(INVOICE + " WHERE i.id = ?").param(invoiceId).query((r, n) -> withName(invoice(r, n), r)).single());
    }

    /**
     * Marks an invoice paid once and applies what it was for. A second call finds it paid and does nothing, so Checkout's
     * answer, the webhook and a repeat of either are safe in any order.
     */
    void paid(UUID invoiceId, String paymentRef, Long amount, String note, UUID admin) {
        List<Mail> mail = new ArrayList<>();
        platform.in(db -> {
            record Inv(UUID tenantId, UUID subscriptionId, String number, String kind, String status, String plan, String cycle, long total, Instant coversFrom, Instant coversTo) {}
            Inv i = db.sql("SELECT tenant_id, subscription_id, number, kind, status, plan_code, cycle, total_paise, covers_from, covers_to FROM platform_invoice WHERE id = ? FOR UPDATE")
                    .param(invoiceId).query((r, n) -> new Inv(r.getObject(1, UUID.class), r.getObject(2, UUID.class), r.getString(3), r.getString(4), r.getString(5), r.getString(6),
                            r.getString(7), r.getLong(8), instant(r, 9), instant(r, 10))).optional().orElseThrow(ApiException::notFound);
            if ("PAID".equals(i.status())) {
                return null;
            }
            if (amount != null && amount != i.total()) {
                log.error("Razorpay payment {} of {} paise does not match invoice {} for {}", paymentRef, amount, i.number(), i.total());
                audit.write(db, new AuditLog.Entry(i.tenantId(), null, AuditLog.By.SYSTEM, "Received a payment that does not match its invoice", "platform_invoice", invoiceId, null,
                        Map.of("amount", amount, "total", i.total()), "Check in Razorpay and refund or record it by hand"));
                return null;
            }
            if ("VOID".equals(i.status())) {
                if (admin != null) {
                    throw new ApiException(ErrorCode.CONFLICT, "This invoice was voided.");
                }
                log.error("Razorpay payment {} arrived for voided invoice {}; it needs a refund or a manual record", paymentRef, i.number());
                audit.write(db, new AuditLog.Entry(i.tenantId(), null, AuditLog.By.SYSTEM, "Received a payment for a voided invoice", "platform_invoice", invoiceId, null,
                        Map.of("payment", String.valueOf(paymentRef)), "Refund it in Razorpay, or record it against another invoice"));
                return null;
            }
            db.sql("UPDATE platform_invoice SET status = 'PAID', paid_at = now(), provider_payment_ref = ?, paid_note = ? WHERE id = ?").param(paymentRef).param(note).param(invoiceId).update();
            Sub s = sub(db, i.tenantId(), true);
            switch (i.kind()) {
                case "UPGRADE" -> {
                    if (!i.cycle().equals(s.cycle())) {
                        db.sql("UPDATE subscription SET plan_code = ?, cycle = ?, period_start = now(), period_end = ?, next_cycle = NULL, status = 'ACTIVE', grace_until = NULL, updated_at = now() WHERE tenant_id = ? AND id = ?")
                                .param(i.plan()).param(i.cycle()).param(Timestamp.from(Pricing.termEnd(s.now(), i.cycle()))).param(i.tenantId()).param(s.id()).update();
                    } else {
                        db.sql("UPDATE subscription SET plan_code = ?, updated_at = now() WHERE tenant_id = ? AND id = ?").param(i.plan()).param(i.tenantId()).param(s.id()).update();
                    }
                    db.sql("UPDATE subscription SET next_plan_code = NULL WHERE tenant_id = ? AND id = ? AND next_plan_code IS NOT NULL AND (SELECT rank FROM plan WHERE code = next_plan_code) <= (SELECT rank FROM plan WHERE code = ?)")
                            .param(i.tenantId()).param(s.id()).param(i.plan()).update();
                    voidOpenRenewal(db, s, "The plan was upgraded");
                    changed(db, i.tenantId());
                }
                case "RENEWAL" -> {
                    if ("EXPIRED".equals(s.status())) {
                        // A fresh term from today: the days without service are not charged.
                        Instant end = Pricing.termEnd(s.now(), i.cycle());
                        db.sql("""
                                UPDATE subscription SET plan_code = ?, cycle = ?, period_start = now(), period_end = ?, next_plan_code = NULL, next_cycle = NULL,
                                       status = 'ACTIVE', grace_until = NULL, updated_at = now() WHERE tenant_id = ? AND id = ?""")
                                .param(i.plan()).param(i.cycle()).param(Timestamp.from(end)).param(i.tenantId()).param(s.id()).update();
                        changed(db, i.tenantId());
                    }
                }
                default -> { }
            }
            audit.write(db, new AuditLog.Entry(i.tenantId(), admin, admin == null ? AuditLog.By.SYSTEM : AuditLog.By.PLATFORM_ADMIN, "Invoice paid", "platform_invoice", invoiceId,
                    Map.of("status", "OPEN"), Map.of("status", "PAID"), note));
            mail.add(new Mail("subscription.paid", i.tenantId(), Map.of("amount", money(i.total()), "number", i.number())));
            mail.addAll(work(db, sub(db, i.tenantId(), true)));
            return null;
        });
        send(mail);
    }

    public Invoice voidInvoice(UUID invoiceId, String reason, UUID admin) {
        return platform.in(db -> {
            UUID tenant = db.sql("UPDATE platform_invoice SET status = 'VOID', void_reason = ? WHERE id = ? AND status = 'OPEN' RETURNING tenant_id").param(reason.strip()).param(invoiceId)
                    .query(UUID.class).optional().orElseThrow(() -> db.sql("SELECT count(*) FROM platform_invoice WHERE id = ?").param(invoiceId).query(Long.class).single() == 0
                            ? ApiException.notFound() : new ApiException(ErrorCode.CONFLICT, "Only an open invoice can be voided."));
            db.sql("DELETE FROM promotion_redemption WHERE tenant_id = ? AND invoice_id = ?").param(tenant).param(invoiceId).update();
            audit.write(db, new AuditLog.Entry(tenant, admin, AuditLog.By.PLATFORM_ADMIN, "Voided an invoice", "platform_invoice", invoiceId, Map.of("status", "OPEN"), Map.of("status", "VOID"), reason.strip()));
            return db.sql(INVOICE + " WHERE i.id = ?").param(invoiceId).query((r, n) -> withName(invoice(r, n), r)).single();
        });
    }

    // ---------------------------------------------------------------- Super Admin

    public View override(UUID tenantId, SubscriptionData.Override o, UUID admin) {
        List<Mail> mail = new ArrayList<>();
        View v = platform.in(db -> {
            Sub s = sub(db, tenantId, true);
            if (o.periodEnd() != null && !o.periodEnd().isAfter(s.now())) {
                throw ApiException.field("periodEnd", "Choose a time in the future.");
            }
            db.sql("""
                    UPDATE subscription SET plan_code = coalesce(:plan, plan_code), cycle = coalesce(:cycle, cycle), period_end = coalesce(:end::timestamptz, period_end),
                           next_plan_code = CASE WHEN :plan::text IS NULL THEN next_plan_code END, next_cycle = CASE WHEN :cycle::text IS NULL THEN next_cycle END,
                           status = CASE WHEN :status::text = 'EXPIRED' THEN 'EXPIRED'
                                         WHEN :status::text = 'ACTIVE' OR :end::timestamptz IS NOT NULL THEN CASE WHEN status = 'TRIAL' THEN 'TRIAL' ELSE 'ACTIVE' END
                                         ELSE status END,
                           grace_until = CASE WHEN :status::text = 'EXPIRED' THEN coalesce(grace_until, now()) WHEN :status::text = 'ACTIVE' OR :end::timestamptz IS NOT NULL THEN NULL ELSE grace_until END,
                           updated_at = now()
                     WHERE tenant_id = :tenant AND id = :id""")
                    .param("plan", o.plan()).param("cycle", o.cycle()).param("end", o.periodEnd() == null ? null : Timestamp.from(o.periodEnd())).param("status", o.status())
                    .param("tenant", tenantId).param("id", s.id()).update();
            if ("ACTIVE".equals(o.status()) && !sub(db, tenantId, false).periodEnd().isAfter(s.now())) {
                throw ApiException.field("periodEnd", "To lift the grace period or expiry, also give a new end in the future.");
            }
            if (o.plan() != null || o.cycle() != null || o.periodEnd() != null) {
                voidOpenRenewal(db, s, "Changed by support");
            }
            changed(db, tenantId);
            audit.write(db, new AuditLog.Entry(tenantId, admin, AuditLog.By.PLATFORM_ADMIN, "Changed the subscription by hand", "subscription", s.id(),
                    Map.of("plan", s.plan(), "cycle", s.cycle(), "status", s.status(), "periodEnd", s.periodEnd().toString()), overrideMap(o), o.reason().strip()));
            mail.addAll(work(db, sub(db, tenantId, true)));
            return view(db, sub(db, tenantId, false));
        });
        send(mail);
        return v;
    }

    private static Map<String, Object> overrideMap(SubscriptionData.Override o) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (o.plan() != null) m.put("plan", o.plan());
        if (o.cycle() != null) m.put("cycle", o.cycle());
        if (o.periodEnd() != null) m.put("periodEnd", o.periodEnd().toString());
        if (o.status() != null) m.put("status", o.status());
        return m;
    }

    public SubscriptionData.Plan updatePlan(String code, SubscriptionData.PlanUpdate u, UUID admin) {
        return platform.in(db -> {
            String name = db.sql("SELECT name FROM plan WHERE code = ?").param(code).query(String.class).optional().orElseThrow(ApiException::notFound);
            List<String> known = db.sql("SELECT code FROM feature").query(String.class).list();
            List<String> unknown = u.features().stream().filter(f -> !known.contains(f)).toList();
            if (!unknown.isEmpty()) {
                throw ApiException.field("features", "There is no feature called " + String.join(", ", unknown) + ".");
            }
            List<String> before = db.sql("SELECT feature_code FROM plan_feature WHERE plan_code = ? ORDER BY 1").param(code).query(String.class).list();
            db.sql("DELETE FROM plan_feature WHERE plan_code = ? AND NOT (feature_code = ANY(?::text[]))").param(code).param(u.features().toArray(String[]::new)).update();
            db.sql("""
                    INSERT INTO plan_feature (plan_code, feature_code, monthly_limit)
                    SELECT ?, f.code, CASE WHEN f.is_metered THEN 300 END FROM feature f WHERE f.code = ANY(?::text[]) ON CONFLICT DO NOTHING""")
                    .param(code).param(u.features().toArray(String[]::new)).update();
            Map<String, Object> after = new LinkedHashMap<>(Map.of("features", u.features()));
            if (u.monthlyPerBranch() != null || u.annualPerBranch() != null) {
                if (u.validFrom() == null || u.validFrom().isBefore(java.time.LocalDate.now(Pricing.INDIA))) {
                    throw ApiException.field("validFrom", "New prices start today or later.");
                }
                for (var p : List.of(new Object[] {"MONTHLY", u.monthlyPerBranch()}, new Object[] {"ANNUAL", u.annualPerBranch()})) {
                    if (p[1] != null) {
                        db.sql("INSERT INTO plan_price (plan_code, cycle, per_branch_paise, valid_from) VALUES (?, ?, ?, ?) ON CONFLICT (plan_code, cycle, valid_from) DO NOTHING")
                                .param(code).param(p[0]).param(p[1]).param(u.validFrom()).update();
                        after.put(((String) p[0]).toLowerCase(), p[1]);
                    }
                }
                after.put("validFrom", u.validFrom().toString());
            }
            audit.write(db, new AuditLog.Entry(null, admin, AuditLog.By.PLATFORM_ADMIN, "Changed a plan", "plan", code, Map.of("features", before), after, u.reason()));
            for (UUID t : db.sql("SELECT tenant_id FROM subscription WHERE plan_code = ? AND status <> 'CANCELLED'").param(code).query(UUID.class).list()) {
                changed(db, t);
            }
            return plan(db, code, name);
        });
    }

    public List<SubscriptionData.Promotion> promotions() {
        return platform.in(db -> db.sql("""
                SELECT p.id, p.code, p.plan_code, p.percent_off, p.starts_at, p.ends_at, (SELECT count(*) FROM promotion_redemption r WHERE r.promotion_id = p.id)::int
                  FROM promotion p ORDER BY p.starts_at DESC""").query((r, n) -> promotion(r)).list());
    }

    public SubscriptionData.Promotion createPromotion(SubscriptionData.Promotion p, UUID admin) {
        if (!p.endsAt().isAfter(p.startsAt())) {
            throw ApiException.field("endsAt", "The end comes after the start.");
        }
        return platform.in(db -> {
            if (db.sql("SELECT count(*) FROM promotion WHERE code = ?").param(p.code()).query(Long.class).single() > 0) {
                throw ApiException.field("code", "That code is already used.");
            }
            UUID id = db.sql("INSERT INTO promotion (code, plan_code, percent_off, starts_at, ends_at, created_by) VALUES (?, ?, ?, ?, ?, ?) RETURNING id")
                    .param(p.code()).param(p.plan()).param(p.percentOff()).param(Timestamp.from(p.startsAt())).param(Timestamp.from(p.endsAt())).param(admin).query(UUID.class).single();
            audit.write(db, new AuditLog.Entry(null, admin, AuditLog.By.PLATFORM_ADMIN, "Created an offer", "promotion", id, null, Map.of("code", p.code(), "percentOff", p.percentOff()), null));
            return db.sql("SELECT id, code, plan_code, percent_off, starts_at, ends_at, 0 FROM promotion WHERE id = ?").param(id).query((r, n) -> promotion(r)).single();
        });
    }

    private static SubscriptionData.Promotion promotion(ResultSet r) throws SQLException {
        return new SubscriptionData.Promotion(r.getObject(1, UUID.class), r.getString(2), r.getString(3), r.getInt(4), instant(r, 5), instant(r, 6), r.getInt(7));
    }

    // ---------------------------------------------------------------- the clock

    /** Runs on every node; each subscription is claimed with SKIP LOCKED, so two nodes never handle one twice. */
    public int applyTime() {
        platform.in(db -> db.sql("UPDATE platform_invoice SET status = 'VOID', void_reason = 'The quote expired' WHERE kind = 'UPGRADE' AND status = 'OPEN' AND due_at <= now()").update());
        List<UUID> due = platform.in(db -> db.sql("""
                SELECT s.tenant_id FROM subscription s WHERE s.status <> 'CANCELLED' AND (
                       s.period_end <= now() + make_interval(days => (SELECT (value #>> '{}')::int FROM platform_setting WHERE key = 'subscription.renewal_notice_days'))
                    OR s.status IN ('GRACE','EXPIRED')
                    OR EXISTS (SELECT 1 FROM platform_invoice i WHERE i.tenant_id = s.tenant_id AND i.subscription_id = s.id AND i.status = 'OPEN' AND i.kind = 'RENEWAL')
                    OR EXISTS (SELECT 1 FROM subscription_branch b WHERE b.tenant_id = s.tenant_id AND b.subscription_id = s.id AND b.removed_at IS NULL
                                AND b.charged_invoice_id IS NULL AND b.added_at > s.period_start AND s.status IN ('ACTIVE','GRACE')))""").query(UUID.class).list());
        int changed = 0;
        for (UUID tenant : due) {
            try {
                changed += refresh(tenant) ? 1 : 0;
            } catch (RuntimeException e) {
                log.error("Could not bring the subscription of {} up to date; trying again later", tenant, e);
            }
        }
        return changed;
    }

    /** Brings one restaurant's subscription up to date now, such as after a branch opens. True when its status changed. */
    public boolean refresh(UUID tenantId) {
        List<Mail> mail = new ArrayList<>();
        boolean moved = Boolean.TRUE.equals(platform.in(db -> {
            Optional<Sub> claimed = db.sql(SUB + " WHERE s.tenant_id = ? AND s.status <> 'CANCELLED' FOR UPDATE SKIP LOCKED").param(tenantId).query(PlatformBilling::sub).optional();
            if (claimed.isEmpty()) {
                return false;
            }
            String before = claimed.get().status();
            mail.addAll(work(db, claimed.get()));
            return !before.equals(sub(db, tenantId, false).status());
        }));
        send(mail);
        return moved;
    }

    /** Everything time and branches call for, in order, on a locked subscription. */
    private List<Mail> work(JdbcClient db, Sub s) {
        List<Mail> mail = new ArrayList<>();
        mail.addAll(chargeNewBranches(db, s));
        s = sub(db, s.tenantId(), true);
        mail.addAll(keepRenewalCurrent(db, s));
        s = sub(db, s.tenantId(), true);
        // Roll into the paid term, or fall into grace, then expiry.
        if (!s.periodEnd().isAfter(s.now()) && List.of("TRIAL", "ACTIVE", "GRACE").contains(s.status()) && canRoll(db, s)) {
            Invoice r = renewalFor(db, s).orElseThrow();
            db.sql("""
                    UPDATE subscription SET period_start = period_end, period_end = ?, plan_code = ?, cycle = ?, next_plan_code = NULL, next_cycle = NULL,
                           status = 'ACTIVE', grace_until = NULL, updated_at = now() WHERE tenant_id = ? AND id = ?""")
                    .param(Timestamp.from(r.coversTo())).param(r.plan()).param(r.cycle()).param(s.tenantId()).param(s.id()).update();
            changed(db, s.tenantId());
            audit.write(db, new AuditLog.Entry(s.tenantId(), null, AuditLog.By.SYSTEM, "Started a new term", "subscription", s.id(), Map.of("status", s.status()), Map.of("status", "ACTIVE", "plan", r.plan()), null));
            s = sub(db, s.tenantId(), true);
            mail.addAll(keepRenewalCurrent(db, s));
        } else if (!s.periodEnd().isAfter(s.now()) && List.of("TRIAL", "ACTIVE").contains(s.status())) {
            Instant until = db.sql("""
                    UPDATE subscription SET status = 'GRACE', grace_until = period_end + make_interval(days => (SELECT (value #>> '{}')::int FROM platform_setting WHERE key = 'subscription.grace_days')),
                           updated_at = now() WHERE tenant_id = ? AND id = ? RETURNING grace_until""").param(s.tenantId()).param(s.id()).query((r, n) -> instant(r, 1)).single();
            changed(db, s.tenantId());
            audit.write(db, new AuditLog.Entry(s.tenantId(), null, AuditLog.By.SYSTEM, "Subscription moved to grace", "subscription", s.id(), Map.of("status", s.status()), Map.of("status", "GRACE"), null));
            mail.add(new Mail("subscription.grace", s.tenantId(), Map.of("date", date(until))));
        } else if ("GRACE".equals(s.status()) && s.graceUntil() != null && !s.graceUntil().isAfter(s.now())) {
            db.sql("UPDATE subscription SET status = 'EXPIRED', updated_at = now() WHERE tenant_id = ? AND id = ?").param(s.tenantId()).param(s.id()).update();
            changed(db, s.tenantId());
            audit.write(db, new AuditLog.Entry(s.tenantId(), null, AuditLog.By.SYSTEM, "Subscription moved to expired", "subscription", s.id(), Map.of("status", "GRACE"), Map.of("status", "EXPIRED"), null));
            mail.add(new Mail("subscription.expired", s.tenantId(), Map.of()));
        }
        return mail;
    }

    /** A branch opened after the term began pays for the rest of it, and for the next term too if that is already paid. */
    private List<Mail> chargeNewBranches(JdbcClient db, Sub s) {
        if (!List.of("ACTIVE", "GRACE").contains(s.status())) {
            return List.of();
        }
        record New(UUID branchId, Instant addedAt) {} // oldest first
        List<New> fresh = db.sql("""
                SELECT b.branch_id, b.added_at FROM subscription_branch b
                 WHERE b.tenant_id = ? AND b.subscription_id = ? AND b.removed_at IS NULL AND b.charged_invoice_id IS NULL AND b.added_at > ?
                   AND NOT EXISTS (SELECT 1 FROM subscription_branch o WHERE o.tenant_id = b.tenant_id AND o.branch_id = b.branch_id AND o.added_at <> b.added_at
                                    AND (o.added_at <= ? OR o.charged_invoice_id IS NOT NULL) AND coalesce(o.removed_at, 'infinity') > ?)
                 ORDER BY b.added_at""")
                .param(s.tenantId()).param(s.id()).param(Timestamp.from(s.periodStart())).param(Timestamp.from(s.periodStart())).param(Timestamp.from(s.periodStart()))
                .query((r, n) -> new New(r.getObject(1, UUID.class), instant(r, 2))).list();
        List<Mail> mail = new ArrayList<>();
        // Every term is charged for at least one branch, so the first branch of a restaurant that had none is already paid for.
        boolean freeSlot = db.sql("""
                SELECT count(*) FROM subscription_branch WHERE tenant_id = ? AND subscription_id = ? AND removed_at IS NULL AND (added_at <= ? OR charged_invoice_id IS NOT NULL)""")
                .param(s.tenantId()).param(s.id()).param(Timestamp.from(s.periodStart())).query(Long.class).single() == 0;
        for (New b : fresh) {
            if (freeSlot) {
                freeSlot = false;
                db.sql("UPDATE subscription_branch SET charged_invoice_id = '00000000-0000-0000-0000-000000000000'::uuid WHERE tenant_id = ? AND branch_id = ? AND added_at = ?")
                        .param(s.tenantId()).param(b.branchId()).param(Timestamp.from(b.addedAt())).update();
                continue;
            }
            long termDays = Pricing.termDays(s.periodStart(), s.periodEnd());
            long left = Pricing.wholeDays(b.addedAt(), s.periodEnd());
            long subtotal = Pricing.share(price(db, s.plan(), s.cycle(), s.periodStart()), left, termDays);
            Optional<Invoice> next = renewalFor(db, s).filter(i -> "PAID".equals(i.status()));
            if (next.isPresent()) {
                subtotal += price(db, next.get().plan(), next.get().cycle(), next.get().coversFrom());
            }
            String name = db.sql("SELECT name FROM branch WHERE tenant_id = ? AND id = ?").param(s.tenantId()).param(b.branchId()).query(String.class).single();
            UUID chargedWith;
            if (subtotal == 0) {
                chargedWith = null;
            } else {
                Invoice inv = issue(db, s, "BRANCH", s.plan(), s.cycle(), b.addedAt(), next.map(Invoice::coversTo).orElse(s.periodEnd()), s.periodEnd(), 1, subtotal, 0, null,
                        "Branch " + name + " from " + date(b.addedAt()) + " to " + date(next.map(Invoice::coversTo).orElse(s.periodEnd())));
                chargedWith = inv.id();
                mail.add(invoiceMail(inv, s.tenantId()));
            }
            db.sql("UPDATE subscription_branch SET charged_invoice_id = coalesce(?, '00000000-0000-0000-0000-000000000000'::uuid) WHERE tenant_id = ? AND branch_id = ? AND added_at = ?")
                    .param(chargedWith).param(s.tenantId()).param(b.branchId()).param(Timestamp.from(b.addedAt())).update();
        }
        return mail;
    }

    /** Issues the renewal in the notice window, and replaces an open one that no longer matches the plan or branches. */
    private List<Mail> keepRenewalCurrent(JdbcClient db, Sub s) {
        if (!List.of("TRIAL", "ACTIVE", "GRACE", "EXPIRED").contains(s.status())) {
            return List.of();
        }
        int notice = db.sql("SELECT (value #>> '{}')::int FROM platform_setting WHERE key = 'subscription.renewal_notice_days'").query(Integer.class).single();
        Optional<Invoice> current = renewalFor(db, s);
        String plan = s.nextPlan() != null ? s.nextPlan() : s.plan();
        String cycle = s.nextCycle() != null ? s.nextCycle() : s.cycle();
        int branches = branches(db, s);
        if (current.isPresent() && "OPEN".equals(current.get().status())
                && (current.get().branchCount() != branches || !plan.equals(current.get().plan()) || !cycle.equals(current.get().cycle()))) {
            db.sql("UPDATE platform_invoice SET status = 'VOID', void_reason = 'The plan or branches changed' WHERE id = ?").param(current.get().id()).update();
            db.sql("DELETE FROM promotion_redemption WHERE tenant_id = ? AND invoice_id = ?").param(s.tenantId()).param(current.get().id()).update();
            current = Optional.empty();
        }
        if (current.isPresent() || s.periodEnd().isAfter(s.now().plus(java.time.Duration.ofDays(notice)))) {
            return List.of();
        }
        Instant to = Pricing.termEnd(s.periodEnd(), cycle);
        long subtotal = price(db, plan, cycle, s.periodEnd()) * branches;
        Promo promo = s.promotionId() == null ? null : db.sql("""
                SELECT id, code, percent_off FROM promotion WHERE id = ? AND (plan_code IS NULL OR plan_code = ?)
                   AND NOT EXISTS (SELECT 1 FROM promotion_redemption r WHERE r.tenant_id = ? AND r.promotion_id = promotion.id)""")
                .param(s.promotionId()).param(plan).param(s.tenantId()).query(Promo.class).optional().orElse(null);
        Invoice inv = issue(db, s, "RENEWAL", plan, cycle, s.periodEnd(), to, s.periodEnd(), branches, subtotal, 0, promo,
                PLAN_NAMES.get(plan) + ", " + ("ANNUAL".equals(cycle) ? "a year" : "a month") + " from " + date(s.periodEnd()) + ", " + branches + (branches == 1 ? " branch" : " branches"));
        return List.of(invoiceMail(inv, s.tenantId()));
    }

    private boolean canRoll(JdbcClient db, Sub s) {
        boolean paid = renewalPaid(db, s);
        long overdue = db.sql("SELECT count(*) FROM platform_invoice WHERE tenant_id = ? AND subscription_id = ? AND kind = 'BRANCH' AND status = 'OPEN' AND due_at <= now()")
                .param(s.tenantId()).param(s.id()).query(Long.class).single();
        return paid && overdue == 0;
    }

    private boolean renewalPaid(JdbcClient db, Sub s) {
        return renewalFor(db, s).map(i -> "PAID".equals(i.status())).orElse(false);
    }

    private Optional<Invoice> renewalFor(JdbcClient db, Sub s) {
        return db.sql(INVOICE + " WHERE i.tenant_id = ? AND i.subscription_id = ? AND i.kind = 'RENEWAL' AND i.status <> 'VOID' AND i.covers_from = ?")
                .param(s.tenantId()).param(s.id()).param(Timestamp.from(s.periodEnd())).query(this::invoice).optional();
    }

    private void voidOpenRenewal(JdbcClient db, Sub s, String reason) {
        for (UUID id : db.sql("UPDATE platform_invoice SET status = 'VOID', void_reason = ? WHERE tenant_id = ? AND subscription_id = ? AND kind = 'RENEWAL' AND status = 'OPEN' RETURNING id")
                .param(reason).param(s.tenantId()).param(s.id()).query(UUID.class).list()) {
            db.sql("DELETE FROM promotion_redemption WHERE tenant_id = ? AND invoice_id = ?").param(s.tenantId()).param(id).update();
        }
    }

    // ---------------------------------------------------------------- invoices

    private Invoice issue(JdbcClient db, Sub s, String kind, String plan, String cycle, Instant from, Instant to, Instant due, int branches, long subtotal, long credit,
                          Promo promo, String description) {
        int bps = seller.gstBps();
        long discount = promo == null ? 0 : Pricing.discount(subtotal, credit, promo.percentOff());
        long tax = Pricing.tax(subtotal - credit - discount, bps);
        String fy = Pricing.financialYear(s.now());
        int no = db.sql("INSERT INTO platform_invoice_series (financial_year, last_no) VALUES (?, 1) ON CONFLICT (financial_year) DO UPDATE SET last_no = platform_invoice_series.last_no + 1 RETURNING last_no")
                .param(fy).query(Integer.class).single();
        String number = "PL" + fy + "-" + no;
        record Buyer(String name, String gstin, String stateCode) {}
        Buyer buyer = db.sql("""
                SELECT coalesce((SELECT legal_name FROM tax_registration r WHERE r.tenant_id = t.id ORDER BY (r.scheme = 'REGULAR') DESC, r.legal_name LIMIT 1), t.name) AS name,
                       (SELECT gstin FROM tax_registration r WHERE r.tenant_id = t.id AND r.scheme = 'REGULAR' ORDER BY r.legal_name LIMIT 1) AS gstin,
                       coalesce((SELECT state_code FROM tax_registration r WHERE r.tenant_id = t.id ORDER BY (r.scheme = 'REGULAR') DESC, r.legal_name LIMIT 1),
                                (SELECT state_code FROM branch b WHERE b.tenant_id = t.id ORDER BY b.name LIMIT 1)) AS state_code
                  FROM tenant t WHERE t.id = ?""").param(s.tenantId()).query(Buyer.class).single();
        boolean intra = buyer.stateCode() == null || buyer.stateCode().equals(seller.stateCode());
        Map<String, Object> snap = new LinkedHashMap<>();
        snap.put("title", bps > 0 ? "Tax invoice" : "Invoice");
        snap.put("seller", Map.of("name", seller.legalName(), "gstin", seller.gstin() == null ? "" : seller.gstin(), "stateCode", seller.stateCode(), "address", seller.address()));
        Map<String, Object> to2 = new LinkedHashMap<>();
        to2.put("name", buyer.name());
        to2.put("gstin", buyer.gstin() == null ? "" : buyer.gstin());
        to2.put("stateCode", buyer.stateCode() == null ? "" : buyer.stateCode());
        snap.put("buyer", to2);
        snap.put("placeOfSupply", buyer.stateCode() == null ? seller.stateCode() : buyer.stateCode());
        snap.put("lines", List.of(Map.of("description", description, "sac", seller.sac(), "amount", subtotal)));
        snap.put("taxRate", bps);
        if (promo != null) {
            snap.put("offer", promo.code());
        }
        UUID id = db.sql("""
                INSERT INTO platform_invoice (tenant_id, subscription_id, number, branch_count, subtotal_paise, credit_paise, discount_paise, tax_paise, status, kind, plan_code, cycle,
                                              covers_from, covers_to, due_at, intra_state, snapshot)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'OPEN', ?, ?, ?, ?, ?, ?, ?, ?::jsonb) RETURNING id""")
                .param(s.tenantId()).param(s.id()).param(number).param(branches).param(subtotal).param(credit).param(discount).param(tax).param(kind).param(plan).param(cycle)
                .param(from == null ? null : Timestamp.from(from)).param(to == null ? null : Timestamp.from(to)).param(due == null ? null : Timestamp.from(due)).param(intra)
                .param(json.writeValueAsString(snap)).query(UUID.class).single();
        if (promo != null) {
            db.sql("INSERT INTO promotion_redemption (tenant_id, promotion_id, invoice_id) VALUES (?, ?, ?)").param(s.tenantId()).param(promo.id()).param(id).update();
            db.sql("UPDATE subscription SET promotion_id = NULL WHERE tenant_id = ? AND id = ?").param(s.tenantId()).param(s.id()).update();
        }
        audit.write(db, new AuditLog.Entry(s.tenantId(), null, AuditLog.By.SYSTEM, "Issued an invoice", "platform_invoice", id, null,
                Map.of("number", number, "kind", kind, "total", subtotal - credit - discount + tax), null));
        return db.sql(INVOICE + " WHERE i.id = ?").param(id).query(this::invoice).single();
    }

    private static final String INVOICE = """
            SELECT i.id, i.number, i.kind, i.snapshot->'lines'->0->>'description' AS description, i.plan_code, i.cycle, i.branch_count, i.subtotal_paise, i.credit_paise,
                   i.discount_paise, i.tax_paise, i.total_paise, i.status, i.issued_at, i.due_at, i.paid_at, i.covers_from, i.covers_to, i.tenant_id, i.paid_note, i.void_reason,
                   (SELECT name FROM tenant WHERE id = i.tenant_id) AS restaurant
              FROM platform_invoice i\s""";

    private Invoice invoice(ResultSet r, int n) throws SQLException {
        UUID id = r.getObject(1, UUID.class);
        return new Invoice(id, r.getString(2), r.getString(3), r.getString(4) == null ? r.getString(2) : r.getString(4), r.getString(5), r.getString(6), r.getInt(7), r.getLong(8), r.getLong(9),
                r.getLong(10), r.getLong(11), r.getLong(12), r.getString(13), instant(r, 14), instant(r, 15), instant(r, 16), instant(r, 17), instant(r, 18),
                "/api/v1/subscription/invoices/" + id + "/invoice.pdf", null, null, null, r.getString(21));
    }

    private static Invoice withName(Invoice i, ResultSet r) throws SQLException {
        return new Invoice(i.id(), i.number(), i.kind(), i.description(), i.plan(), i.cycle(), i.branchCount(), i.subtotal(), i.credit(), i.discount(), i.tax(), i.total(), i.status(),
                i.issuedAt(), i.dueAt(), i.paidAt(), i.coversFrom(), i.coversTo(), "/api/v1/admin/invoices/" + i.id() + "/invoice.pdf", r.getObject(19, UUID.class), r.getString(22),
                r.getString(20), i.voidReason());
    }

    // ---------------------------------------------------------------- helpers

    private static final String SUB = """
            SELECT s.id, s.tenant_id, s.plan_code, s.next_plan_code, s.cycle, s.next_cycle, s.status, s.period_start, s.period_end, s.grace_until, s.promotion_id, now()
              FROM subscription s\s""";

    Sub sub(JdbcClient db, UUID tenantId, boolean lock) {
        return db.sql(SUB + " WHERE s.tenant_id = ? AND s.status <> 'CANCELLED'" + (lock ? " FOR UPDATE" : "")).param(tenantId).query(PlatformBilling::sub).optional()
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "Your subscription starts when the restaurant is approved."));
    }

    private static Sub sub(ResultSet r, int n) throws SQLException {
        return new Sub(r.getObject(1, UUID.class), r.getObject(2, UUID.class), r.getString(3), r.getString(4), r.getString(5), r.getString(6), r.getString(7), instant(r, 8),
                instant(r, 9), instant(r, 10), r.getObject(11, UUID.class), instant(r, 12));
    }

    /** The price that applies on a day, per branch. */
    long price(JdbcClient db, String plan, String cycle, Instant on) {
        return db.sql("SELECT per_branch_paise FROM plan_price WHERE plan_code = ? AND cycle = ? AND valid_from <= ? ORDER BY valid_from DESC LIMIT 1")
                .param(plan).param(cycle).param(on.atZone(Pricing.INDIA).toLocalDate()).query(Long.class).optional()
                .orElseThrow(() -> new IllegalStateException("No price for " + plan + " " + cycle));
    }

    /** Open branches on the subscription; a restaurant always pays for at least one. */
    private int branches(JdbcClient db, Sub s) {
        return Math.max(1, db.sql("SELECT count(DISTINCT branch_id) FROM subscription_branch WHERE tenant_id = ? AND subscription_id = ? AND removed_at IS NULL")
                .param(s.tenantId()).param(s.id()).query(Integer.class).single());
    }

    private Promo promotion(JdbcClient db, UUID tenant, String code, String plan) {
        record Row(UUID id, String code, int percentOff, String plan, Instant startsAt, Instant endsAt, boolean used) {}
        Row p = db.sql("""
                SELECT id, code, percent_off, plan_code, starts_at, ends_at, EXISTS (SELECT 1 FROM promotion_redemption r WHERE r.tenant_id = ? AND r.promotion_id = promotion.id)
                  FROM promotion WHERE code = ?""").param(tenant).param(code).query((r, n) -> new Row(r.getObject(1, UUID.class), r.getString(2), r.getInt(3), r.getString(4),
                        instant(r, 5), instant(r, 6), r.getBoolean(7))).optional()
                .orElseThrow(() -> ApiException.field("promotionCode", "That offer code is not valid."));
        Instant now = Instant.now();
        if (now.isBefore(p.startsAt()) || !now.isBefore(p.endsAt())) {
            throw ApiException.field("promotionCode", "That offer is not running now.");
        }
        if (p.plan() != null && !p.plan().equals(plan)) {
            throw ApiException.field("promotionCode", "That offer is for the " + PLAN_NAMES.get(p.plan()) + " plan.");
        }
        if (p.used()) {
            throw ApiException.field("promotionCode", "You have already used that offer.");
        }
        return new Promo(p.id(), p.code(), p.percentOff());
    }

    private void changed(JdbcClient db, UUID tenantId) {
        outbox.publish(db, "subscription.events", "EntitlementsChanged", tenantId, tenantId, Map.of("reason", "subscription"));
    }

    private Mail invoiceMail(Invoice inv, UUID tenantId) {
        return new Mail("subscription.invoice", tenantId, Map.of("number", inv.number(), "amount", money(inv.total()), "date", date(inv.dueAt() == null ? inv.issuedAt() : inv.dueAt())));
    }

    /** Emails the owner. Never throws: the change is already saved, and Messages keeps a failed email for a retry. */
    private void send(List<Mail> mail) {
        for (Mail m : mail) {
            try {
                record Owner(String email, String restaurant) {}
                Optional<Owner> owner = platform.in(db -> db.sql("""
                        SELECT u.email, t.name AS restaurant FROM tenant t JOIN membership m ON m.tenant_id = t.id AND m.status = 'ACTIVE' JOIN role r ON r.id = m.role_id AND r.code = 'OWNER'
                          JOIN user_account u ON u.id = m.user_id WHERE t.id = ? AND u.email IS NOT NULL LIMIT 1""").param(m.tenantId()).query(Owner.class).optional());
                if (owner.isPresent()) {
                    Map<String, String> values = new LinkedHashMap<>(m.values());
                    values.put("restaurant", owner.get().restaurant());
                    messages.email(m.template(), owner.get().email(), values);
                }
            } catch (RuntimeException e) {
                log.warn("Could not email {} about {}: {}", m.tenantId(), m.template(), e.toString());
            }
        }
    }

    static String money(long paise) {
        return com.platform.common.web.Rupees.format(paise);
    }

    static String date(Instant at) {
        return at.atZone(Pricing.INDIA).format(java.time.format.DateTimeFormatter.ofPattern("d MMMM yyyy", java.util.Locale.ENGLISH));
    }

    private static Instant instant(ResultSet r, int column) throws SQLException {
        OffsetDateTime t = r.getObject(column, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }
}
