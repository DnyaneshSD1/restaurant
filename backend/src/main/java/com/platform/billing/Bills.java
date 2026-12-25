package com.platform.billing;

import com.platform.billing.BillData.Bill;
import com.platform.billing.BillData.Line;
import com.platform.common.audit.AuditLog;
import com.platform.common.audit.AuditLog.By;
import com.platform.common.database.TenantTransactions;
import com.platform.common.events.Outbox;
import com.platform.common.security.Actor;
import com.platform.common.web.ApiException;
import com.platform.common.web.Cursor;
import com.platform.common.web.ErrorCode;
import com.platform.employee.Memberships;
import com.platform.order.BillableOrders;
import com.platform.order.BillableOrders.Item;
import com.platform.restaurant.Branches;
import com.platform.subscription.Entitlements;
import com.platform.table.TableSessions;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/**
 * Bills. A bill links to the dishes it charges for, so nothing is charged twice: the database refuses a line that
 * would bill more than was ordered. Settling issues the invoice with the next number of the registration's series.
 * A settled bill never changes; it is reversed with a credit note.
 */
@Service
class Bills {
    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    private static final String SAC = "996331"; // restaurant services
    private static final BigDecimal ZERO = BigDecimal.ZERO.setScale(3);

    private record Row(UUID id, UUID branchId, UUID tableSessionId, UUID taxRegistrationId, String label, long subtotal, long discount, String discountReason, long cgst, long sgst,
                       long igst, long charges, long roundOff, long total, String status, String cancelReason, int version, OffsetDateTime createdAt, OffsetDateTime settledAt) {}

    private record Billed(UUID orderItemId, BigDecimal quantity, long amount) {}

    private final JdbcClient jdbc;
    private final TenantTransactions transactions;
    private final BillableOrders orders;
    private final TableSessions sessions;
    private final Branches branches;
    private final Memberships memberships;
    private final Entitlements entitlements;
    private final Outbox outbox;
    private final AuditLog audit;
    private final ObjectMapper json;
    private final Clock clock;

    Bills(JdbcClient jdbc, TenantTransactions transactions, BillableOrders orders, TableSessions sessions, Branches branches, Memberships memberships, Entitlements entitlements,
          Outbox outbox, AuditLog audit, ObjectMapper json, Clock clock) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.orders = orders;
        this.sessions = sessions;
        this.branches = branches;
        this.memberships = memberships;
        this.entitlements = entitlements;
        this.outbox = outbox;
        this.audit = audit;
        this.json = json;
        this.clock = clock;
    }

    // ---- making bills

    Bill create(Actor actor, String clientKey, UUID branchId, List<UUID> wanted) {
        if (clientKey.length() < 16 || clientKey.length() > 64) {
            throw new ApiException(ErrorCode.BAD_REQUEST, "The Idempotency-Key must have 16 to 64 characters.");
        }
        List<UUID> orderIds = wanted.stream().distinct().toList();
        actor.requireBranch(branchId);
        if (orderIds.size() > 1) {
            entitlements.require(actor.tenant(), "billing.split", true); // several orders on one bill is a merge
        }
        String key = actor.userId() + ":" + clientKey;
        return transactions.in(actor.tenant(), () -> {
            jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))").param(key).query(r -> {});
            Optional<UUID> earlier = jdbc.sql("SELECT id FROM bill WHERE tenant_id = current_tenant() AND idempotency_key = ?").param(key).query(UUID.class).optional();
            if (earlier.isPresent()) {
                return view(actor, earlier.get());
            }
            Branches.Trading branch = branches.trading(jdbc, branchId);
            List<Item> items = orders.items(actor, branchId, orderIds);
            lockItems(items);
            Set<UUID> itemIds = items.stream().map(Item::orderItemId).collect(Collectors.toSet());
            List<UUID> open = openBillsWith(itemIds);
            if (orderIds.size() == 1 && open.size() == 1 && covers(open.getFirst(), itemIds)) {
                return view(actor, open.getFirst()); // asked for twice: the bill already there is the answer
            }
            for (UUID bill : open) {
                if (!covers(bill, itemIds)) {
                    throw new ApiException(ErrorCode.CONFLICT, "Another bill has these dishes and other orders too. Split or cancel it first.");
                }
                cancelOpen(actor, bill, "Merged into a new bill");
            }
            Map<UUID, BigDecimal> billed = billedQuantities(itemIds);
            List<Billed> lines = new ArrayList<>();
            for (Item i : items) {
                BigDecimal left = BigDecimal.valueOf(i.quantity()).subtract(billed.getOrDefault(i.orderItemId(), ZERO));
                if (!"CANCELLED".equals(i.prep()) && left.signum() > 0) {
                    lines.add(new Billed(i.orderItemId(), left.setScale(3), amount(i.unit(), left)));
                }
            }
            if (lines.isEmpty()) {
                throw new ApiException(ErrorCode.CONFLICT, "Everything on these orders is already on a settled bill.");
            }
            if (branch.taxRegistrationId() == null) {
                throw new ApiException(ErrorCode.CONFLICT, "Choose how this branch is registered for GST before billing.");
            }
            Set<UUID> visits = items.stream().map(Item::tableSessionId).collect(Collectors.toCollection(LinkedHashSet::new));
            UUID visit = visits.size() == 1 ? visits.iterator().next() : null;
            long fees = orders.fees(items.stream().map(Item::orderId).distinct().toList());
            UUID id = insert(actor.tenantId(), memberships.idOf(jdbc, actor.userId()), branchId, visit, branch.taxRegistrationId(), label(items), key, null, lines, 0, null, fees);
            publish("BillOpened", actor.tenantId(), id, branchId, visit, null);
            return view(actor, id);
        });
    }

    private UUID insert(UUID tenantId, UUID byMember, UUID branchId, UUID visit, UUID registration, String label, String key, UUID splitFrom, List<Billed> lines, long discount, String reason, long charges) {
        Map<UUID, Item> info = itemInfo(lines.stream().map(Billed::orderItemId).toList());
        BillMath.Totals t = BillMath.totals(lines.stream().map(l -> new BillMath.Part(l.amount(), info.get(l.orderItemId()).taxBps(), info.get(l.orderItemId()).gst())).toList(), discount, charges);
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO bill (id, tenant_id, branch_id, table_session_id, tax_registration_id, label, created_by, idempotency_key, split_from,
                                  subtotal_paise, discount_paise, discount_reason, cgst_paise, sgst_paise, charges_paise, round_off_paise)
                VALUES (:id, :tenant, :branch, :visit::uuid, :registration, :label, :by, :key, :from::uuid, :subtotal, :discount, :reason, :half, :half, :charges, :round)""")
                .param("id", id).param("tenant", tenantId).param("branch", branchId).param("visit", visit).param("registration", registration).param("label", label)
                .param("by", byMember).param("key", key).param("from", splitFrom).param("subtotal", t.subtotal()).param("discount", t.discount())
                .param("reason", reason).param("half", t.halfTax()).param("charges", t.charges()).param("round", t.roundOff()).update();
        for (Billed l : lines) {
            jdbc.sql("INSERT INTO bill_line (tenant_id, bill_id, order_item_id, quantity, amount_paise) VALUES (?, ?, ?, ?, ?)")
                    .param(tenantId).param(id).param(l.orderItemId()).param(l.quantity()).param(l.amount()).update();
        }
        return id;
    }

    /**
     * The bill a customer pays online for their own takeaway or delivery order: the open bill that already covers it, or a
     * new one opened by the system. Runs in the caller's tenant transaction.
     */
    UUID forOrder(UUID tenantId, UUID orderId) {
        List<Item> items = orders.itemsOf(orderId);
        if (items.isEmpty()) {
            throw ApiException.notFound();
        }
        lockItems(items);
        Set<UUID> itemIds = items.stream().map(Item::orderItemId).collect(Collectors.toSet());
        List<UUID> open = openBillsWith(itemIds);
        if (open.size() == 1 && covers(open.getFirst(), itemIds)) {
            return open.getFirst();
        }
        if (!open.isEmpty()) {
            throw new ApiException(ErrorCode.CONFLICT, "The restaurant is already billing this order. Pay at the counter.");
        }
        Map<UUID, BigDecimal> billed = billedQuantities(itemIds);
        List<Billed> lines = new ArrayList<>();
        for (Item i : items) {
            BigDecimal left = BigDecimal.valueOf(i.quantity()).subtract(billed.getOrDefault(i.orderItemId(), ZERO));
            if (!"CANCELLED".equals(i.prep()) && left.signum() > 0) {
                lines.add(new Billed(i.orderItemId(), left.setScale(3), amount(i.unit(), left)));
            }
        }
        if (lines.isEmpty()) {
            throw new ApiException(ErrorCode.CONFLICT, "This order is already paid.");
        }
        UUID branchId = jdbc.sql("SELECT branch_id FROM orders WHERE tenant_id = current_tenant() AND id = ?").param(orderId).query(UUID.class).single();
        Branches.Trading branch = branches.trading(jdbc, branchId);
        if (branch.taxRegistrationId() == null) {
            throw new ApiException(ErrorCode.CONFLICT, "This restaurant cannot take payment online yet. Pay when you collect.");
        }
        UUID id = insert(tenantId, null, branchId, null, branch.taxRegistrationId(), label(items), "order:" + orderId, null, lines, 0, null, orders.fees(List.of(orderId)));
        publish("BillOpened", tenantId, id, branchId, null, null);
        return id;
    }

    Bill discount(Actor actor, UUID id, Long amount, BigDecimal percent, String reason, int version) {
        if ((amount == null) == (percent == null)) {
            throw ApiException.field("amount", "Give an amount or a percentage.");
        }
        return transactions.in(actor.tenant(), () -> {
            Row b = lockOpen(actor, id, version);
            long off = amount != null ? amount : BillMath.percent(b.subtotal(), percent);
            if (off > b.subtotal()) {
                throw ApiException.field("amount", "A discount cannot be more than the bill.");
            }
            List<Billed> lines = lines(id);
            Map<UUID, Item> info = itemInfo(lines.stream().map(Billed::orderItemId).toList());
            BillMath.Totals t = BillMath.totals(lines.stream().map(l -> new BillMath.Part(l.amount(), info.get(l.orderItemId()).taxBps(), info.get(l.orderItemId()).gst())).toList(), off, b.charges());
            jdbc.sql("UPDATE bill SET discount_paise = ?, discount_reason = ?, cgst_paise = ?, sgst_paise = ?, round_off_paise = ? WHERE tenant_id = current_tenant() AND id = ?")
                    .param(off).param(off == 0 ? null : reason.strip()).param(t.halfTax()).param(t.halfTax()).param(t.roundOff()).param(id).update();
            audit.write(jdbc, new AuditLog.Entry(actor.tenantId(), actor.userId(), By.MEMBER, "Gave a discount", "bill", id, Map.of("discount", b.discount()), Map.of("discount", off), reason.strip()));
            publish("BillChanged", actor.tenantId(), id, b.branchId(), b.tableSessionId(), null);
            return view(actor, id);
        });
    }

    /**
     * Splits an open bill into new ones, either by chosen dishes or into equal shares. Quantities may become
     * fractions, such as a third of a pizza; amounts are shared so the parts add up to the paisa.
     */
    List<Bill> split(Actor actor, UUID id, List<BillData.Share> parts, Integer ways, int version) {
        if ((parts == null) == (ways == null)) {
            throw ApiException.field("parts", "Choose the dishes for each bill, or a number of equal shares.");
        }
        return transactions.in(actor.tenant(), () -> {
            List<UUID> earlier = jdbc.sql("SELECT id FROM bill WHERE tenant_id = current_tenant() AND split_from = ? ORDER BY label, id").param(id).query(UUID.class).list();
            if (!earlier.isEmpty()) {
                return earlier.stream().map(b -> view(actor, b)).toList(); // the reply to the first try was lost
            }
            Row b = lockOpen(actor, id, version);
            List<Billed> lines = lines(id);
            int n = ways != null ? ways : parts.size();
            BigDecimal[][] qty = new BigDecimal[n][lines.size()];
            for (int li = 0; li < lines.size(); li++) {
                BigDecimal whole = lines.get(li).quantity();
                if (ways != null) {
                    BigDecimal each = whole.divide(BigDecimal.valueOf(n), 3, RoundingMode.DOWN);
                    for (int p = 0; p < n; p++) {
                        qty[p][li] = p == n - 1 ? whole.subtract(each.multiply(BigDecimal.valueOf(n - 1))) : each;
                    }
                } else {
                    BigDecimal sum = ZERO;
                    for (int p = 0; p < n; p++) {
                        UUID item = lines.get(li).orderItemId();
                        qty[p][li] = parts.get(p).lines().stream().filter(x -> x.orderLineId().equals(item)).map(x -> x.quantity().setScale(3, RoundingMode.DOWN)).reduce(ZERO, BigDecimal::add);
                        sum = sum.add(qty[p][li]);
                    }
                    if (sum.compareTo(whole) != 0) {
                        throw ApiException.field("parts", "Share out every dish completely. " + itemInfo(List.of(lines.get(li).orderItemId())).values().iterator().next().name() + " is not.");
                    }
                }
            }
            if (parts != null) {
                Set<UUID> known = lines.stream().map(Billed::orderItemId).collect(Collectors.toSet());
                if (parts.stream().flatMap(p -> p.lines().stream()).anyMatch(x -> !known.contains(x.orderLineId()))) {
                    throw ApiException.field("parts", "Choose dishes from this bill.");
                }
            }
            // Amounts follow the quantities; the paise left over go to the earlier part.
            long[][] amounts = new long[n][lines.size()];
            for (int li = 0; li < lines.size(); li++) {
                long[] weights = new long[n];
                for (int p = 0; p < n; p++) {
                    weights[p] = qty[p][li].movePointRight(3).longValueExact();
                }
                long[] s = BillMath.share(lines.get(li).amount(), weights);
                for (int p = 0; p < n; p++) {
                    amounts[p][li] = s[p];
                }
            }
            long[] partTotals = new long[n];
            for (int p = 0; p < n; p++) {
                for (int li = 0; li < lines.size(); li++) {
                    partTotals[p] += amounts[p][li];
                }
                if (partTotals[p] == 0) {
                    throw ApiException.field("parts", "Every bill needs at least one dish.");
                }
            }
            long[] discounts = BillMath.share(b.discount(), partTotals);
            long[] charges = BillMath.share(b.charges(), partTotals);
            cancelOpen(actor, id, "Split into " + n + " bills");
            List<Bill> made = new ArrayList<>();
            for (int p = 0; p < n; p++) {
                List<Billed> mine = new ArrayList<>();
                for (int li = 0; li < lines.size(); li++) {
                    if (qty[p][li].signum() > 0) {
                        mine.add(new Billed(lines.get(li).orderItemId(), qty[p][li], amounts[p][li]));
                    }
                }
                String label = (b.label() + " (" + (p + 1) + " of " + n + ")");
                UUID part = insert(actor.tenantId(), memberships.idOf(jdbc, actor.userId()), b.branchId(), b.tableSessionId(), b.taxRegistrationId(), label.length() > 60 ? label.substring(label.length() - 60) : label, null, id, mine, discounts[p], b.discountReason(), charges[p]);
                made.add(view(actor, part));
            }
            publish("BillSplit", actor.tenantId(), id, b.branchId(), b.tableSessionId(), null);
            return made;
        });
    }

    // ---- settling and cancelling

    /** Marks the bill paid outside the app and issues its invoice. Asking again returns the settled bill. */
    Bill settle(Actor actor, UUID id, int version) {
        return transactions.in(actor.tenant(), () -> {
            Row b = lock(actor, id);
            if ("SETTLED".equals(b.status())) {
                return view(actor, id);
            }
            if (!"OPEN".equals(b.status())) {
                throw new ApiException(ErrorCode.ILLEGAL_TRANSITION, "This bill was cancelled.");
            }
            if (b.version() != version) {
                throw new ApiException(ErrorCode.CONFLICT, "This bill has changed. Check it and try again.");
            }
            if (held(id) > 0) {
                throw new ApiException(ErrorCode.CONFLICT, "This bill already has payments. Take what is left as a payment too.");
            }
            close(actor.tenantId(), b, true);
            return view(actor, id);
        });
    }

    /** Settles a bill once its payments cover it, for the payment module. Runs inside its tenant transaction. */
    boolean settleIfPaid(UUID tenantId, UUID id) {
        jdbc.sql("SELECT id FROM bill WHERE tenant_id = current_tenant() AND id = ? FOR UPDATE").param(id).query(UUID.class).single();
        Row b = row(id).orElseThrow();
        if (!"OPEN".equals(b.status()) || paid(id) < b.total() || pending(id) > 0) {
            return false;
        }
        close(tenantId, b, false);
        return true;
    }

    private void close(UUID tenantId, Row b, boolean offline) {
        jdbc.sql("UPDATE bill SET status = 'SETTLED', settled_offline = ? WHERE tenant_id = current_tenant() AND id = ?").param(offline).param(b.id()).update();
        issueInvoice(tenantId, b);
        List<Billed> lines = lines(b.id());
        Map<UUID, Item> info = itemInfo(lines.stream().map(Billed::orderItemId).toList());
        Set<UUID> touched = lines.stream().map(l -> info.get(l.orderItemId()).orderId()).collect(Collectors.toCollection(LinkedHashSet::new));
        orders.paid(tenantId, paidInFull(touched), offline ? "SETTLED_OFFLINE" : "PAID");
        if (b.tableSessionId() != null && visitPaid(b.tableSessionId())) {
            sessions.endIfDone(b.tableSessionId());
        }
        publish("BillSettled", tenantId, b.id(), b.branchId(), b.tableSessionId(), null);
    }

    /** Payments less their refunds. */
    long paid(UUID bill) {
        return jdbc.sql("SELECT coalesce(sum(amount_paise - refunded_paise), 0) FROM payment WHERE tenant_id = current_tenant() AND bill_id = ? AND status = 'CAPTURED'")
                .param(bill).query(Long.class).single();
    }

    /** Payment links still waiting for the guest. */
    long pending(UUID bill) {
        return jdbc.sql("SELECT coalesce(sum(amount_paise), 0) FROM payment WHERE tenant_id = current_tenant() AND bill_id = ? AND status = 'PENDING'")
                .param(bill).query(Long.class).single();
    }

    private long held(UUID bill) {
        return paid(bill) + pending(bill);
    }

    /** A refund after the invoice was issued needs a credit note, numbered in the registration's series. */
    record Note(UUID id, String number) {}

    Optional<Note> creditNote(UUID tenantId, UUID billId, long amount, String reason) {
        record Inv(UUID id, UUID taxRegistrationId) {}
        Optional<Inv> inv = jdbc.sql("SELECT id, tax_registration_id FROM invoice WHERE tenant_id = current_tenant() AND bill_id = ?").param(billId).query(Inv.class).optional();
        if (inv.isEmpty()) {
            return Optional.empty();
        }
        String fy = financialYear(LocalDate.now(clock.withZone(INDIA)));
        String number = nextNumber(inv.get().taxRegistrationId(), fy, "CREDIT_NOTE", "CN");
        UUID id = jdbc.sql("INSERT INTO credit_note (tenant_id, invoice_id, number, amount_paise, reason, tax_registration_id, financial_year) VALUES (?, ?, ?, ?, ?, ?, ?) RETURNING id")
                .param(tenantId).param(inv.get().id()).param(number).param(amount).param(reason).param(inv.get().taxRegistrationId()).param(fy).query(UUID.class).single();
        return Optional.of(new Note(id, number));
    }

    /** After a refund on a settled bill: its orders show whether all of it came back. */
    void refunded(UUID billId) {
        Row b = row(billId).orElseThrow();
        if (!"SETTLED".equals(b.status())) {
            return;
        }
        boolean all = paid(billId) == 0;
        List<Billed> lines = lines(billId);
        Map<UUID, Item> info = itemInfo(lines.stream().map(Billed::orderItemId).toList());
        orders.refunded(lines.stream().map(l -> info.get(l.orderItemId()).orderId()).collect(Collectors.toSet()), all);
    }

    Bill cancel(Actor actor, UUID id, String reason, int version) {
        return transactions.in(actor.tenant(), () -> {
            Row b = lock(actor, id);
            if ("CANCELLED".equals(b.status())) {
                throw new ApiException(ErrorCode.ILLEGAL_TRANSITION, "This bill is already cancelled.");
            }
            if (b.version() != version) {
                throw new ApiException(ErrorCode.CONFLICT, "This bill has changed. Check it and try again.");
            }
            if ("OPEN".equals(b.status()) && held(id) > 0) {
                throw new ApiException(ErrorCode.CONFLICT, "Refund the payments on this bill, and cancel any waiting payment link, before cancelling it.");
            }
            if ("SETTLED".equals(b.status()) && jdbc.sql("SELECT count(*) FROM payment WHERE tenant_id = current_tenant() AND bill_id = ? AND status = 'CAPTURED'").param(id).query(Long.class).single() > 0) {
                throw new ApiException(ErrorCode.CONFLICT, "This bill was paid through the till. Refund its payments to reverse it; each refund gets a credit note.");
            }
            if ("SETTLED".equals(b.status())) {
                record Inv(UUID id, UUID taxRegistrationId) {}
                Inv inv = jdbc.sql("SELECT id, tax_registration_id FROM invoice WHERE tenant_id = current_tenant() AND bill_id = ?").param(id).query(Inv.class).single();
                String fy = financialYear(LocalDate.now(clock.withZone(INDIA)));
                String number = nextNumber(inv.taxRegistrationId(), fy, "CREDIT_NOTE", "CN");
                jdbc.sql("INSERT INTO credit_note (tenant_id, invoice_id, number, amount_paise, reason, tax_registration_id, financial_year) VALUES (?, ?, ?, ?, ?, ?, ?)")
                        .param(actor.tenantId()).param(inv.id()).param(number).param(b.total()).param(reason.strip()).param(inv.taxRegistrationId()).param(fy).update();
                List<Billed> lines = lines(id);
                Map<UUID, Item> info = itemInfo(lines.stream().map(Billed::orderItemId).toList());
                orders.unpaid(lines.stream().map(l -> info.get(l.orderItemId()).orderId()).collect(Collectors.toSet()));
            }
            jdbc.sql("UPDATE bill SET status = 'CANCELLED', cancel_reason = ? WHERE tenant_id = current_tenant() AND id = ?").param(reason.strip()).param(id).update();
            audit.write(jdbc, new AuditLog.Entry(actor.tenantId(), actor.userId(), By.MEMBER, "SETTLED".equals(b.status()) ? "Cancelled a paid bill with a credit note" : "Cancelled a bill",
                    "bill", id, Map.of("status", b.status(), "total", b.total()), Map.of("status", "CANCELLED"), reason.strip()));
            publish("BillCancelled", actor.tenantId(), id, b.branchId(), b.tableSessionId(), null);
            return view(actor, id);
        });
    }

    /** The waiter's request reaches everyone at the branch who makes bills. */
    void request(Actor actor, UUID orderId) {
        transactions.in(actor.tenant(), () -> {
            BillableOrders.Where w = orders.where(actor, orderId);
            if (w.tableSessionId() != null && !sessions.requestBill(w.tableSessionId())) {
                throw new ApiException(ErrorCode.CONFLICT, "This table's visit has ended.");
            }
            Map<String, Object> notice = Map.of("template", "bill.requested", "users", memberships.usersWith(jdbc, w.branchId(), "bill.create"), "data", Map.of("place", w.place()));
            publish("BillRequested", actor.tenantId(), null, w.branchId(), w.tableSessionId(), Map.of("orderId", orderId, "notice", notice));
            return null;
        });
    }

    private void cancelOpen(Actor actor, UUID bill, String reason) {
        jdbc.sql("UPDATE bill SET status = 'CANCELLED', cancel_reason = ? WHERE tenant_id = current_tenant() AND id = ? AND status = 'OPEN'").param(reason).param(bill).update();
    }

    private void issueInvoice(UUID tenantId, Row b) {
        LocalDate today = LocalDate.now(clock.withZone(INDIA));
        String fy = financialYear(today);
        Branches.Seller seller = branches.seller(jdbc, b.branchId(), b.taxRegistrationId());
        String kind = switch (seller.scheme()) {
            case "REGULAR" -> "TAX_INVOICE";
            case "COMPOSITION" -> "BILL_OF_SUPPLY";
            default -> "RECEIPT";
        };
        String number = nextNumber(b.taxRegistrationId(), fy, "INVOICE", switch (kind) { case "TAX_INVOICE" -> "INV"; case "BILL_OF_SUPPLY" -> "BOS"; default -> "RCT"; });
        List<Billed> lines = lines(b.id());
        Map<UUID, Item> info = itemInfo(lines.stream().map(Billed::orderItemId).toList());
        Map<String, Object> snap = new LinkedHashMap<>();
        snap.put("kind", kind);
        snap.put("number", number);
        snap.put("date", today.toString());
        snap.put("seller", seller);
        snap.put("placeOfSupply", seller.stateCode());
        snap.put("sac", SAC);
        snap.put("label", b.label());
        snap.put("lines", lines.stream().map(l -> {
            Item i = info.get(l.orderItemId());
            return Map.of("name", i.name(), "quantity", l.quantity(), "unit", i.unit(), "amount", l.amount(), "taxRate", i.gst() ? i.taxBps() : 0);
        }).toList());
        Map<String, Object> money = new LinkedHashMap<>(Map.of("subtotal", b.subtotal(), "discount", b.discount(), "cgst", b.cgst(), "sgst", b.sgst(), "roundOff", b.roundOff(), "total", b.total()));
        snap.put("money", money);
        if (b.discountReason() != null) {
            snap.put("discountReason", b.discountReason());
        }
        jdbc.sql("INSERT INTO invoice (tenant_id, bill_id, tax_registration_id, financial_year, number, snapshot) VALUES (?, ?, ?, ?, ?, ?::jsonb)")
                .param(tenantId).param(b.id()).param(b.taxRegistrationId()).param(fy).param(number).param(json.writeValueAsString(snap)).update();
    }

    /** Numbers run without gaps within a registration's financial year; the row lock makes concurrent bills wait. */
    private String nextNumber(UUID registration, String fy, String kind, String prefix) {
        record Next(String prefix, int lastNo) {}
        Next n = jdbc.sql("""
                INSERT INTO invoice_series (tenant_id, tax_registration_id, financial_year, kind, prefix, last_no) VALUES (current_tenant(), ?, ?, ?, ?, 1)
                ON CONFLICT (tenant_id, tax_registration_id, financial_year, kind) DO UPDATE SET last_no = invoice_series.last_no + 1 RETURNING prefix, last_no""")
                .param(registration).param(fy).param(kind).param(prefix).query(Next.class).single();
        return n.prefix() + fy + "-" + n.lastNo();
    }

    /** India's financial year runs from April: 2026-27 is written 2627. */
    static String financialYear(LocalDate day) {
        int start = day.getMonthValue() >= 4 ? day.getYear() : day.getYear() - 1;
        return String.format("%02d%02d", start % 100, (start + 1) % 100);
    }

    private Set<UUID> paidInFull(Set<UUID> touched) {
        List<Item> items = touched.stream().flatMap(o -> orders.itemsOfOrder(o).stream()).toList();
        Map<UUID, BigDecimal> settled = settledQuantities(items.stream().map(Item::orderItemId).collect(Collectors.toSet()));
        Map<UUID, List<Item>> byOrder = items.stream().collect(Collectors.groupingBy(Item::orderId));
        return byOrder.entrySet().stream().filter(e -> e.getValue().stream().allMatch(i -> "CANCELLED".equals(i.prep())
                || settled.getOrDefault(i.orderItemId(), ZERO).compareTo(BigDecimal.valueOf(i.quantity())) >= 0)).map(Map.Entry::getKey).collect(Collectors.toSet());
    }

    private boolean visitPaid(UUID visit) {
        if (jdbc.sql("SELECT count(*) FROM bill WHERE tenant_id = current_tenant() AND table_session_id = ? AND status = 'OPEN'").param(visit).query(Long.class).single() > 0) {
            return false;
        }
        List<Item> items = orders.itemsOfVisit(visit);
        Map<UUID, BigDecimal> settled = settledQuantities(items.stream().map(Item::orderItemId).collect(Collectors.toSet()));
        return items.stream().allMatch(i -> "CANCELLED".equals(i.prep()) || settled.getOrDefault(i.orderItemId(), ZERO).compareTo(BigDecimal.valueOf(i.quantity())) >= 0);
    }

    // ---- reading

    List<Bill> page(Actor actor, UUID branchId, String status, Cursor before, int limit) {
        if (branchId != null) {
            actor.requireBranch(branchId);
        }
        return transactions.in(actor.tenant(), () -> jdbc.sql("""
                SELECT id FROM bill WHERE tenant_id = current_tenant() AND (:all OR branch_id = ANY(:mine::uuid[])) AND (:branch::uuid IS NULL OR branch_id = :branch::uuid)
                   AND (:status::text IS NULL OR status = :status::text) AND (created_at, id) < (:at, :id) ORDER BY created_at DESC, id DESC LIMIT :limit""")
                .param("all", actor.allBranches()).param("mine", actor.branchIds().stream().map(UUID::toString).toArray(String[]::new)).param("branch", branchId).param("status", status)
                .param("at", Timestamp.from(before.at())).param("id", before.id()).param("limit", limit + 1).query(UUID.class).list().stream().map(id -> view(actor, id)).toList());
    }

    Bill get(Actor actor, UUID id) {
        return transactions.in(actor.tenant(), () -> view(actor, id));
    }

    Bill view(Actor actor, UUID id) {
        Row b = row(id).orElseThrow(ApiException::notFound);
        actor.requireBranch(b.branchId());
        List<Billed> billed = lines(id);
        Map<UUID, Item> info = itemInfo(billed.stream().map(Billed::orderItemId).toList());
        List<Line> lines = billed.stream().map(l -> {
            Item i = info.get(l.orderItemId());
            return new Line(l.orderItemId(), i.name(), l.quantity().stripTrailingZeros(), l.amount(), i.gst() ? i.taxBps() : 0);
        }).toList();
        List<UUID> orderIds = billed.stream().map(l -> info.get(l.orderItemId()).orderId()).distinct().toList();
        record Money(long paid, long pending) {}
        Money money = jdbc.sql("""
                SELECT coalesce(sum(amount_paise - refunded_paise) FILTER (WHERE status = 'CAPTURED'), 0) AS paid, coalesce(sum(amount_paise) FILTER (WHERE status = 'PENDING'), 0) AS pending
                  FROM payment WHERE tenant_id = current_tenant() AND bill_id = ?""").param(id).query(Money.class).single();
        record Paper(String number, String kind, String note) {}
        Paper p = jdbc.sql("""
                SELECT i.number, i.snapshot->>'kind' AS kind, (SELECT c.number FROM credit_note c WHERE c.tenant_id = i.tenant_id AND c.invoice_id = i.id ORDER BY c.issued_at DESC LIMIT 1) AS note
                  FROM invoice i WHERE i.tenant_id = current_tenant() AND i.bill_id = ?""").param(id).query(Paper.class).optional().orElse(new Paper(null, null, null));
        return new Bill(b.id(), b.branchId(), b.label(), orderIds, lines, b.subtotal(), b.discount(), b.discountReason(), b.cgst(), b.sgst(), b.igst(), b.charges(), b.roundOff(), b.total(),
                "OPEN".equals(b.status()) ? Math.max(0, b.total() - money.paid() - money.pending()) : 0, money.paid(), money.pending(), b.status(), p.number(), p.kind(), p.note(), b.cancelReason(), "/api/v1/bills/" + id + "/receipt.pdf", b.version(),
                b.createdAt().toInstant(), b.settledAt() == null ? null : b.settledAt().toInstant());
    }

    /** What a receipt prints: the invoice as issued, or the open bill as it stands. */
    record Receipt(Branches.Seller seller, String kind, String number, String date, String label, List<Line> lines, long subtotal, long discount, long cgst, long sgst, long charges, long roundOff,
                   long total, String status) {}

    Receipt receipt(Actor actor, UUID id) {
        Bill b = view(actor, id);
        Row r = row(id).orElseThrow();
        Branches.Seller seller = branches.seller(jdbc, b.branchId(), r.taxRegistrationId());
        String date = (b.settledAt() != null ? b.settledAt() : b.createdAt()).atZone(INDIA).toLocalDate().toString();
        return new Receipt(seller, b.invoiceKind(), b.invoiceNumber(), date, b.label(), b.lines(), b.subtotal(), b.discount(), b.cgst(), b.sgst(), b.charges(), b.roundOff(), b.total(), b.status());
    }

    // ---- helpers

    private Row lock(Actor actor, UUID id) {
        jdbc.sql("SELECT id FROM bill WHERE tenant_id = current_tenant() AND id = ? FOR UPDATE").param(id).query(UUID.class).optional().orElseThrow(ApiException::notFound);
        Row b = row(id).orElseThrow();
        actor.requireBranch(b.branchId());
        return b;
    }

    private Row lockOpen(Actor actor, UUID id, int version) {
        Row b = lock(actor, id);
        if (!"OPEN".equals(b.status())) {
            throw new ApiException(ErrorCode.ILLEGAL_TRANSITION, "SETTLED".equals(b.status()) ? "This bill is settled. Cancel it with a credit note to change it." : "This bill was cancelled.");
        }
        if (b.version() != version) {
            throw new ApiException(ErrorCode.CONFLICT, "This bill has changed. Check it and try again.");
        }
        if (held(id) > 0) {
            throw new ApiException(ErrorCode.CONFLICT, "This bill already has payments, so it can no longer change. Refund them first.");
        }
        return b;
    }

    private Optional<Row> row(UUID id) {
        return jdbc.sql("""
                SELECT id, branch_id, table_session_id, tax_registration_id, label, subtotal_paise AS subtotal, discount_paise AS discount, discount_reason, cgst_paise AS cgst,
                       sgst_paise AS sgst, igst_paise AS igst, charges_paise AS charges, round_off_paise AS round_off, total_paise AS total, status, cancel_reason, version, created_at, settled_at
                  FROM bill WHERE tenant_id = current_tenant() AND id = ?""")
                .param(id).query(Row.class).optional();
    }

    private List<Billed> lines(UUID bill) {
        return jdbc.sql("SELECT order_item_id, quantity, amount_paise FROM bill_line WHERE tenant_id = current_tenant() AND bill_id = ?").param(bill)
                .query((r, n) -> new Billed(r.getObject(1, UUID.class), r.getBigDecimal(2), r.getLong(3))).list().stream()
                .sorted((a, c) -> a.orderItemId().compareTo(c.orderItemId())).toList();
    }

    /** Dish details for lines, kept in the order they were ordered. */
    private Map<UUID, Item> itemInfo(List<UUID> itemIds) {
        if (itemIds.isEmpty()) {
            return Map.of();
        }
        String[] orderIds = jdbc.sql("SELECT DISTINCT order_id::text FROM order_item WHERE tenant_id = current_tenant() AND id = ANY(?::uuid[])")
                .param(itemIds.stream().map(UUID::toString).toArray(String[]::new)).query(String.class).list().toArray(String[]::new);
        Map<UUID, Item> out = new LinkedHashMap<>();
        for (String orderId : orderIds) {
            orders.itemsOfOrder(UUID.fromString(orderId)).forEach(i -> out.put(i.orderItemId(), i));
        }
        return out;
    }

    private void lockItems(List<Item> items) {
        jdbc.sql("SELECT id FROM order_item WHERE tenant_id = current_tenant() AND id = ANY(?::uuid[]) ORDER BY id FOR UPDATE")
                .param(items.stream().map(i -> i.orderItemId().toString()).toArray(String[]::new)).query(r -> {});
    }

    private List<UUID> openBillsWith(Set<UUID> items) {
        return jdbc.sql("SELECT DISTINCT b.id FROM bill b JOIN bill_line l ON l.tenant_id = b.tenant_id AND l.bill_id = b.id WHERE b.tenant_id = current_tenant() AND b.status = 'OPEN' AND l.order_item_id = ANY(?::uuid[])")
                .param(items.stream().map(UUID::toString).toArray(String[]::new)).query(UUID.class).list();
    }

    private boolean covers(UUID bill, Set<UUID> items) {
        return lines(bill).stream().allMatch(l -> items.contains(l.orderItemId()));
    }

    private Map<UUID, BigDecimal> billedQuantities(Set<UUID> items) {
        return quantities(items, "b.status <> 'CANCELLED'");
    }

    private Map<UUID, BigDecimal> settledQuantities(Set<UUID> items) {
        return quantities(items, "b.status = 'SETTLED'");
    }

    private Map<UUID, BigDecimal> quantities(Set<UUID> items, String which) {
        Map<UUID, BigDecimal> out = new HashMap<>();
        jdbc.sql("SELECT l.order_item_id, sum(l.quantity) FROM bill_line l JOIN bill b ON b.tenant_id = l.tenant_id AND b.id = l.bill_id WHERE l.tenant_id = current_tenant() AND " + which
                        + " AND l.order_item_id = ANY(?::uuid[]) GROUP BY l.order_item_id")
                .param(items.stream().map(UUID::toString).toArray(String[]::new)).query(r -> {
                    out.put(r.getObject(1, UUID.class), r.getBigDecimal(2).setScale(3));
                });
        return out;
    }

    private static long amount(long unit, BigDecimal quantity) {
        return BigDecimal.valueOf(unit).multiply(quantity).setScale(0, RoundingMode.HALF_UP).longValueExact();
    }

    private static String label(List<Item> items) {
        Set<String> tables = items.stream().map(Item::tableLabel).filter(java.util.Objects::nonNull).collect(Collectors.toCollection(LinkedHashSet::new));
        boolean delivery = items.stream().allMatch(i -> "DELIVERY".equals(i.fulfilment())) && items.stream().map(Item::orderId).distinct().count() == 1;
        String text = tables.size() == 1 && items.stream().allMatch(i -> i.tableLabel() != null) ? "Table " + tables.iterator().next()
                : delivery ? "Delivery " + items.getFirst().orderNumber()
                : items.stream().map(Item::orderNumber).distinct().collect(Collectors.joining(", ", items.stream().map(Item::orderId).distinct().count() > 1 ? "Orders " : "Order ", ""));
        return text.length() > 60 ? text.substring(0, 57) + "..." : text;
    }

    private void publish(String type, UUID tenant, UUID bill, UUID branch, UUID visit, Map<String, Object> extra) {
        Map<String, Object> payload = new LinkedHashMap<>();
        if (bill != null) {
            payload.put("billId", bill);
        }
        payload.put("branchId", branch);
        if (visit != null) {
            payload.put("tableSessionId", visit);
        }
        if (extra != null) {
            payload.putAll(extra);
        }
        outbox.publish(jdbc, "billing.events", type, tenant, bill == null ? branch : bill, payload);
    }

    BillData.Dashboard dashboard(Actor actor, UUID branchId) {
        if (branchId != null) {
            actor.requireBranch(branchId);
        }
        LocalDate today = LocalDate.now(clock.withZone(INDIA));
        java.time.Instant from = today.atStartOfDay(INDIA).toInstant();
        java.time.Instant to = today.plusDays(1).atStartOfDay(INDIA).toInstant();
        return transactions.in(actor.tenant(), () -> {
            record Money(long revenue, long bills) {}
            Money m = jdbc.sql("""
                    SELECT coalesce(sum(total_paise), 0) AS revenue, count(*) AS bills FROM bill WHERE tenant_id = current_tenant() AND status = 'SETTLED'
                       AND settled_at >= :from AND settled_at < :to AND (:all OR branch_id = ANY(:mine::uuid[])) AND (:branch::uuid IS NULL OR branch_id = :branch::uuid)""")
                    .param("from", Timestamp.from(from)).param("to", Timestamp.from(to)).param("all", actor.allBranches())
                    .param("mine", actor.branchIds().stream().map(UUID::toString).toArray(String[]::new)).param("branch", branchId).query(Money.class).single();
            BillableOrders.Day day = orders.day(actor, branchId, from, to);
            return new BillData.Dashboard(m.revenue(), day.orders(), day.pending(), day.completed(), day.cancelled(), m.bills() == 0 ? 0 : Math.round((double) m.revenue() / m.bills()),
                    day.bestSellers().stream().map(x -> new BillData.Sales(x.menuItemId(), x.name(), x.quantity(), x.revenue())).toList());
        });
    }
}
