package com.platform.order;

import com.platform.common.audit.AuditLog;
import com.platform.common.audit.AuditLog.By;
import com.platform.common.database.TenantContext;
import com.platform.common.database.TenantTransactions;
import com.platform.common.events.Outbox;
import com.platform.common.security.Actor;
import com.platform.common.web.ApiException;
import com.platform.common.web.ErrorCode;
import com.platform.employee.Memberships;
import com.platform.order.OrderData.Input;
import com.platform.order.OrderData.LineInput;
import com.platform.order.OrderData.Order;
import com.platform.order.OrderData.Quote;
import com.platform.restaurant.Branches;
import com.platform.subscription.Entitlements;
import com.platform.table.TableSessions;
import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/**
 * Orders from every channel end here. The database holds the allowed status moves and refuses any other;
 * this class decides who may make them.
 */
@Service
class Orders {
    /** Enough for a family, few enough that a prankster cannot flood the kitchen. */
    private static final int MOST_UNCONFIRMED = 5;

    private final JdbcClient jdbc;
    private final TenantTransactions transactions;
    private final Entitlements entitlements;
    private final Branches branches;
    private final TableSessions sessions;
    private final Memberships memberships;
    private final Pricing pricing;
    private final OrderReader reader;
    private final Outbox outbox;
    private final AuditLog audit;
    private final ObjectMapper json;
    private final Clock clock;
    private final List<OrderHooks> hooks;
    private final ObjectProvider<DeliveryDesk> deliveryDesk;

    Orders(JdbcClient jdbc, TenantTransactions transactions, Entitlements entitlements, Branches branches, TableSessions sessions, Memberships memberships, Pricing pricing,
           OrderReader reader, Outbox outbox, AuditLog audit, ObjectMapper json, Clock clock, List<OrderHooks> hooks, ObjectProvider<DeliveryDesk> deliveryDesk) {
        this.hooks = hooks;
        this.deliveryDesk = deliveryDesk;
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.entitlements = entitlements;
        this.branches = branches;
        this.sessions = sessions;
        this.memberships = memberships;
        this.pricing = pricing;
        this.reader = reader;
        this.outbox = outbox;
        this.audit = audit;
        this.json = json;
        this.clock = clock;
    }

    Quote quote(Actor actor, Input in) {
        TenantContext shop = shop(actor, in.branchId(), true);
        if (in.deliveryAddress() != null) {
            deliveryAllowed(shop, actor, in);
        }
        return transactions.in(shop, () -> {
            Pricing.Priced p = pricing.price(branches.trading(jdbc, in.branchId()), in.lines());
            long subtotal = p.lines().stream().mapToLong(Pricing.Line::total).sum();
            long tax = Pricing.tax(p.lines());
            long fee = 0;
            if ("DELIVERY".equals(in.fulfilment()) && in.deliveryAddress() != null) {
                fee = deliveryQuote(actor, in, subtotal).fee();
            }
            return new Quote(subtotal, 0, tax, fee, subtotal + tax + fee, List.copyOf(p.unavailable()));
        });
    }

    /** What a delivery app's order holds, typed in from its tablet or read by an adapter. */
    record PartnerInput(UUID branchId, String source, String externalRef, String collectedBy, String notes, List<LineInput> lines) {}

    record Recorded(UUID id, boolean created) {}

    /**
     * An order taken by a delivery app. The app's rider collects it, so it is a takeaway; the app took the money and pays
     * the GST as an e-commerce operator, so it carries no GST and counts as paid. The app's order ID makes a repeat
     * harmless: the same ID gives the same order. {@code byMember} is empty when an adapter records it.
     */
    Recorded recordPartner(TenantContext shop, UUID byMember, PartnerInput in) {
        String ref = in.externalRef().strip();
        return transactions.in(shop, () -> {
            jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))").param(in.source() + ":" + ref).query(r -> {});
            Optional<UUID> earlier = jdbc.sql("SELECT id FROM orders WHERE tenant_id = current_tenant() AND source = ? AND external_ref = ?").param(in.source()).param(ref).query(UUID.class).optional();
            if (earlier.isPresent()) {
                return new Recorded(earlier.get(), false);
            }
            Branches.Trading branch = branches.trading(jdbc, in.branchId());
            branch.requireOpen();
            List<Pricing.Line> lines = available(pricing.price(branch, in.lines())).stream()
                    .map(l -> new Pricing.Line(l.menuItemId(), l.variantId(), l.name(), l.quantity(), l.unit(), 0, l.choices(), l.instructions())).toList();
            long subtotal = lines.stream().mapToLong(Pricing.Line::total).sum();
            UUID id = UUID.randomUUID();
            jdbc.sql("""
                    INSERT INTO orders (id, tenant_id, branch_id, submitted_by, number, fulfilment, source, external_ref, collected_by, tax_treatment, notes, subtotal_paise, tax_paise, idempotency_key, payment_status)
                    VALUES (:id, :tenant, :branch, :member::uuid, :number, 'TAKEAWAY', :source, :ref, :collected, 'OPERATOR_PAYS', :notes, :subtotal, 0, :key, 'PAID')""")
                    .param("id", id).param("tenant", shop.tenantId()).param("branch", branch.id()).param("member", byMember).param("number", nextNumber(shop.tenantId(), branch))
                    .param("source", in.source()).param("ref", ref).param("collected", in.collectedBy()).param("notes", blankToNull(in.notes())).param("subtotal", subtotal)
                    .param("key", "partner:" + in.source() + ":" + ref).update();
            insertLines(shop.tenantId(), id, lines);
            publish("OrderPlaced", shop.tenantId(), id, branch.id(), "CREATED");
            // The app has already accepted it for the restaurant, so it goes straight to the kitchen's queue.
            jdbc.sql("UPDATE orders SET status = 'CONFIRMED' WHERE tenant_id = current_tenant() AND id = ?").param(id).update();
            publish("OrderConfirmed", shop.tenantId(), id, branch.id(), "CONFIRMED");
            audit.write(jdbc, new AuditLog.Entry(shop.tenantId(), shop.userId(), byMember == null ? By.SYSTEM : By.MEMBER, byMember == null ? "Received an order from a delivery app" : "Typed in an order from a delivery app",
                    "orders", id, null, Map.of("source", in.source(), "externalRef", ref), null));
            return new Recorded(id, true);
        });
    }

    Order view(Actor actor, UUID id) {
        return transactions.in(actor.tenant(), () -> reader.one(actor, id));
    }

    UUID memberOf(Actor actor) {
        return transactions.in(actor.tenant(), () -> memberships.idOf(jdbc, actor.userId()));
    }

    Order create(Actor actor, String clientKey, Input in) {
        if (clientKey.length() < 16 || clientKey.length() > 64) {
            throw new ApiException(ErrorCode.BAD_REQUEST, "The Idempotency-Key must have 16 to 64 characters.");
        }
        TenantContext shop = shop(actor, in.branchId(), true);
        deliveryAllowed(shop, actor, in);
        boolean staff = actor.kind() == Actor.Kind.STAFF;
        // The caller is part of the key, so nobody can fetch another person's order by guessing one.
        String key = actor.userId() + ":" + clientKey;
        return transactions.in(shop, () -> {
            // Two copies of one request wait for each other here; the second finds the first one's order.
            jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))").param(key).query(r -> {});
            Optional<UUID> earlier = jdbc.sql("SELECT id FROM orders WHERE tenant_id = current_tenant() AND idempotency_key = ?").param(key).query(UUID.class).optional();
            if (earlier.isPresent()) {
                return reader.one(actor, earlier.get());
            }
            Branches.Trading branch = branches.trading(jdbc, in.branchId());
            branch.requireOpen();
            TableSessions.Visit visit = visit(shop, staff, in);
            UUID customer = staff ? null : customer(shop);
            Pricing.Priced priced = pricing.price(branch, in.lines());
            List<Pricing.Line> lines = available(priced);
            long subtotal = lines.stream().mapToLong(Pricing.Line::total).sum();
            DeliveryDesk.Quote drop = "DELIVERY".equals(in.fulfilment()) ? deliveryQuote(actor, in, subtotal) : null;
            UUID id = UUID.randomUUID();
            jdbc.sql("""
                    INSERT INTO orders (id, tenant_id, branch_id, customer_id, table_session_id, submitted_by, number, fulfilment, source, tax_treatment, notes, subtotal_paise, tax_paise, idempotency_key,
                                        delivery_paise, delivery_address)
                    VALUES (:id, :tenant, :branch, :customer::uuid, :session::uuid, :member::uuid, :number, :fulfilment, :source, :treatment, :notes, :subtotal, :tax, :key, :fee, :address::jsonb)""")
                    .param("id", id).param("tenant", shop.tenantId()).param("branch", branch.id()).param("customer", customer).param("session", visit == null ? null : visit.id())
                    .param("member", staff ? memberships.idOf(jdbc, actor.userId()) : null).param("number", nextNumber(shop.tenantId(), branch)).param("fulfilment", in.fulfilment())
                    .param("source", source(actor, visit)).param("treatment", priced.taxTreatment()).param("notes", blankToNull(in.notes()))
                    .param("subtotal", subtotal).param("tax", Pricing.tax(lines)).param("key", key)
                    .param("fee", drop == null ? 0 : drop.fee()).param("address", drop == null ? null : json.writeValueAsString(address(in.deliveryAddress(), drop))).update();
            insertLines(shop.tenantId(), id, lines);
            if (drop != null) {
                deliveryDesk.getObject().open(shop.tenantId(), id, drop, clock.instant().plusSeconds(60L * drop.etaMinutes()));
            }
            publish("OrderPlaced", shop.tenantId(), id, branch.id(), "CREATED");
            if (staff && actor.can("order.advance")) { // staff stand by their own order; a guest's waits for someone to confirm it
                jdbc.sql("UPDATE orders SET status = 'CONFIRMED' WHERE tenant_id = current_tenant() AND id = ?").param(id).update();
                publish("OrderConfirmed", shop.tenantId(), id, branch.id(), "CONFIRMED");
            }
            return reader.one(actor, id);
        });
    }

    private TableSessions.Visit visit(TenantContext shop, boolean staff, Input in) {
        if ("TAKEAWAY".equals(in.fulfilment()) || "DELIVERY".equals(in.fulfilment())) {
            return null;
        }
        TableSessions.Visit visit;
        if (staff) {
            if (in.tableId() == null) {
                throw ApiException.field("tableId", "Choose a table.");
            }
            visit = sessions.join(shop.tenantId(), in.tableId());
        } else {
            visit = Optional.ofNullable(in.tableSessionId()).flatMap(sessions::find).orElseThrow(() -> ApiException.field("tableSessionId", "Scan the code on your table again."));
        }
        if (!visit.branchId().equals(in.branchId())) {
            throw ApiException.field("branchId", "This table is at another branch.");
        }
        return visit;
    }

    private UUID customer(TenantContext shop) {
        UUID id = jdbc.sql("""
                INSERT INTO customer (tenant_id, user_id, display_name) SELECT ?, id, full_name FROM user_account WHERE id = ?
                ON CONFLICT (tenant_id, user_id) DO UPDATE SET display_name = coalesce(customer.display_name, EXCLUDED.display_name) RETURNING id""").param(shop.tenantId()).param(shop.userId()).query(UUID.class).single();
        if (jdbc.sql("SELECT count(*) FROM orders WHERE tenant_id = current_tenant() AND customer_id = ? AND status = 'CREATED'").param(id).query(Long.class).single() >= MOST_UNCONFIRMED) {
            throw new ApiException(ErrorCode.CONFLICT, "Please wait until the restaurant confirms your earlier orders.");
        }
        return id;
    }

    Order addLines(Actor actor, UUID id, List<LineInput> wanted, int version) {
        return transactions.in(actor.tenant(), () -> {
            Order order = lock(actor, id, version);
            if (!Set.of("CREATED", "CONFIRMED").contains(order.status())) {
                throw new ApiException(ErrorCode.ILLEGAL_TRANSITION, "The kitchen has this order already. Make a new one for the extra items.");
            }
            Branches.Trading branch = branches.trading(jdbc, order.branchId());
            insertLines(actor.tenantId(), id, available(pricing.price(branch, wanted)));
            List<Pricing.Line> all = jdbc.sql("SELECT quantity, unit_paise, tax_bps FROM order_item WHERE tenant_id = current_tenant() AND order_id = ?").param(id)
                    .query((r, n) -> new Pricing.Line(null, null, "", r.getInt(1), r.getLong(2), r.getInt(3), List.of(), null)).list();
            jdbc.sql("UPDATE orders SET subtotal_paise = ?, tax_paise = ?, version = version + 1, updated_at = now() WHERE tenant_id = current_tenant() AND id = ?")
                    .param(all.stream().mapToLong(Pricing.Line::total).sum()).param(Pricing.tax(all)).param(id).update();
            publish("OrderItemsAdded", actor.tenantId(), id, order.branchId(), order.status());
            return reader.one(actor, id);
        });
    }

    Order move(Actor actor, UUID id, String to, String reason, int version) {
        TenantContext shop = actor.kind() == Actor.Kind.STAFF ? actor.tenant() : ownersOf(actor, id);
        return transactions.in(shop, () -> {
            Order order = lock(actor, id, version);
            if (!order.allowedNext().contains(to)) {
                boolean exists = jdbc.sql("SELECT count(*) FROM order_transition WHERE fulfilment = ? AND from_status = ? AND to_status = ? AND to_status <> 'REFUNDED'").param(order.fulfilment()).param(order.status()).param(to).query(Long.class).single() > 0;
                throw exists ? new AccessDeniedException("This move needs another permission")
                        : new ApiException(ErrorCode.ILLEGAL_TRANSITION, "This order is " + words(order.status()) + " and cannot become " + words(to) + ".");
            }
            boolean needsReason = jdbc.sql("SELECT needs_reason FROM order_transition WHERE fulfilment = ? AND from_status = ? AND to_status = ?").param(order.fulfilment()).param(order.status()).param(to).query(Boolean.class).single();
            String why = actor.kind() == Actor.Kind.CUSTOMER ? "Cancelled by the guest" : blankToNull(reason);
            if (needsReason && why == null) {
                throw ApiException.field("reason", "Give a reason.");
            }
            OrderHooks.Moment moment = new OrderHooks.Moment(shop.tenantId(), id, order.branchId(), order.fulfilment(), order.status(), to);
            hooks.forEach(h -> h.check(actor, moment));
            jdbc.sql("UPDATE orders SET status = ?, status_reason = ? WHERE tenant_id = current_tenant() AND id = ?").param(to).param(why).param(id).update();
            dishes(id, to);
            hooks.forEach(h -> h.moved(actor, moment));
            publish("Order" + camel(to), shop.tenantId(), id, order.branchId(), to);
            // A delivery paid for before it arrives is finished the moment it is handed over.
            if ("DELIVERED".equals(to) && !"UNPAID".equals(order.paymentStatus())) {
                complete(actor, shop.tenantId(), id, order.branchId(), order.fulfilment(), to);
            }
            if (Set.of("CANCELLED", "REJECTED").contains(to)) {
                audit.write(jdbc, new AuditLog.Entry(shop.tenantId(), actor.userId(), actor.kind() == Actor.Kind.STAFF ? By.MEMBER : By.CUSTOMER, camel(to) + " an order", "orders", id, Map.of("status", order.status()), Map.of("status", to), why));
            }
            return reader.one(actor, id);
        });
    }

    /**
     * A move made by an outside service, such as a rider service saying the food was picked up. Runs in the caller's
     * tenant transaction. Returns false, changing nothing, when the order cannot make that move from where it is.
     */
    boolean moveBySystem(UUID tenant, UUID id, String to, String reason) {
        record Now(String status, String fulfilment, UUID branchId, String paymentStatus) {}
        Now now = jdbc.sql("SELECT status, fulfilment, branch_id, payment_status FROM orders WHERE tenant_id = current_tenant() AND id = ? FOR UPDATE").param(id).query(Now.class).optional().orElse(null);
        if (now == null || jdbc.sql("SELECT count(*) FROM order_transition WHERE fulfilment = ? AND from_status = ? AND to_status = ? AND to_status <> 'REFUNDED'")
                .param(now.fulfilment()).param(now.status()).param(to).query(Long.class).single() == 0) {
            return false;
        }
        OrderHooks.Moment moment = new OrderHooks.Moment(tenant, id, now.branchId(), now.fulfilment(), now.status(), to);
        hooks.forEach(h -> h.check(null, moment));
        jdbc.sql("UPDATE orders SET status = ?, status_reason = ? WHERE tenant_id = current_tenant() AND id = ?").param(to).param(reason).param(id).update();
        dishes(id, to);
        hooks.forEach(h -> h.moved(null, moment));
        publish("Order" + camel(to), tenant, id, now.branchId(), to);
        if ("DELIVERED".equals(to) && !"UNPAID".equals(now.paymentStatus())) {
            complete(null, tenant, id, now.branchId(), now.fulfilment(), to);
        }
        audit.write(jdbc, new AuditLog.Entry(tenant, null, By.SYSTEM, "Moved an order: " + words(to), "orders", id, Map.of("status", now.status()), Map.of("status", to), reason));
        return true;
    }

    /** Finishes a paid order that has reached its end: served at the table or the counter, or handed over at the door. */
    void complete(Actor actor, UUID tenant, UUID id, UUID branch, String fulfilment, String from) {
        jdbc.sql("UPDATE orders SET status = 'COMPLETED', status_reason = NULL WHERE tenant_id = current_tenant() AND id = ?").param(id).update();
        OrderHooks.Moment moment = new OrderHooks.Moment(tenant, id, branch, fulfilment, from, "COMPLETED");
        hooks.forEach(h -> h.moved(actor, moment));
        publish("OrderCompleted", tenant, id, branch, "COMPLETED");
    }

    /** Checked before the order's transaction: the plan check opens its own. */
    private void deliveryAllowed(TenantContext shop, Actor actor, Input in) {
        if (!"DELIVERY".equals(in.fulfilment())) {
            return;
        }
        if (actor.kind() == Actor.Kind.STAFF) {
            entitlements.require(shop, "delivery.own", true);
            return;
        }
        try {
            entitlements.require(shop, "delivery.own", true);
        } catch (ApiException e) { // the restaurant's plan is not the customer's business
            throw ApiException.field("fulfilment", "This restaurant does not deliver. Choose takeaway.");
        }
    }

    private DeliveryDesk.Quote deliveryQuote(Actor actor, Input in, long subtotal) {
        if (in.deliveryAddress() == null) {
            throw ApiException.field("deliveryAddress", "Enter where the order goes.");
        }
        DeliveryDesk desk = deliveryDesk.getIfAvailable();
        if (desk == null) {
            throw ApiException.field("fulfilment", "Delivery is not set up.");
        }
        DeliveryDesk.Quote q = desk.quote(in.branchId(), in.deliveryAddress().pinCode());
        if (subtotal < q.minimumOrder()) {
            throw ApiException.field("lines", "Delivery to " + q.zone() + " needs an order of at least ₹" + q.minimumOrder() / 100 + ".");
        }
        return q;
    }

    /** The address as stored on the order, with the zone and a short area for screens that need no more. */
    private static Map<String, Object> address(OrderData.DeliveryAddress a, DeliveryDesk.Quote q) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", a.name().strip());
        out.put("phone", a.phone());
        out.put("line1", a.line1().strip());
        if (blankToNull(a.line2()) != null) {
            out.put("line2", a.line2().strip());
        }
        if (blankToNull(a.landmark()) != null) {
            out.put("landmark", a.landmark().strip());
        }
        out.put("city", a.city().strip());
        out.put("pinCode", a.pinCode());
        out.put("zone", q.zone());
        return out;
    }

    /** Dishes follow the order: all done when it is ready, stopped when it is cancelled or rejected. */
    void dishes(UUID order, String status) {
        if ("READY".equals(status)) {
            jdbc.sql("UPDATE order_item SET prep = 'PREPARED', prep_started_at = coalesce(prep_started_at, now()), prepared_at = now() WHERE tenant_id = current_tenant() AND order_id = ? AND prep IN ('WAITING','PREPARING')").param(order).update();
        } else if (Set.of("CANCELLED", "REJECTED").contains(status)) {
            jdbc.sql("UPDATE order_item SET prep = 'CANCELLED' WHERE tenant_id = current_tenant() AND order_id = ? AND prep IN ('WAITING','PREPARING')").param(order).update();
        }
    }

    Order get(Actor actor, UUID id) {
        TenantContext shop = actor.kind() == Actor.Kind.STAFF ? actor.tenant() : ownersOf(actor, id);
        return transactions.in(shop, () -> reader.one(actor, id));
    }

    Order lock(Actor actor, UUID id, int version) {
        jdbc.sql("SELECT id FROM orders WHERE tenant_id = current_tenant() AND id = ? FOR UPDATE").param(id).query(UUID.class).optional().orElseThrow(ApiException::notFound);
        Order order = reader.one(actor, id);
        if (order.version() != version) {
            throw new ApiException(ErrorCode.CONFLICT, "This order has changed. Check it and try again.");
        }
        return order;
    }

    /** The restaurant an order is for. Staff are fixed to their own; a customer names an open branch. */
    private TenantContext shop(Actor actor, UUID branchId, boolean changes) {
        if (actor.kind() == Actor.Kind.STAFF) {
            if (!actor.can("order.create")) {
                throw new AccessDeniedException("Needs order.create");
            }
            actor.requireBranch(branchId);
            entitlements.require(actor.tenant(), "orders.core", changes);
            return actor.tenant();
        }
        if (actor.kind() != Actor.Kind.CUSTOMER) {
            throw new AccessDeniedException("Not a customer or employee");
        }
        UUID tenant = transactions.in(actor.self(), () -> jdbc.sql("SELECT tenant_id FROM resolve_branch(?)").param(branchId).query(UUID.class).optional())
                .orElseThrow(() -> ApiException.field("branchId", "This restaurant is not taking orders now."));
        TenantContext shop = new TenantContext(tenant, actor.userId());
        try {
            entitlements.require(shop, "orders.core", changes);
        } catch (ApiException e) { // the restaurant's plan is not the customer's business
            throw ApiException.field("branchId", "This restaurant is not taking orders now.");
        }
        return shop;
    }

    private TenantContext ownersOf(Actor actor, UUID orderId) {
        if (actor.kind() != Actor.Kind.CUSTOMER) {
            throw new AccessDeniedException("Not a customer or employee");
        }
        return transactions.in(actor.self(), () -> jdbc.sql("SELECT tenant_id FROM resolve_my_order(?)").param(orderId).query(UUID.class).optional())
                .map(t -> new TenantContext(t, actor.userId())).orElseThrow(ApiException::notFound);
    }

    private static List<Pricing.Line> available(Pricing.Priced priced) {
        if (!priced.unavailable().isEmpty()) {
            throw ApiException.field("lines", "Something in your order has just sold out. Please review it.");
        }
        return priced.lines();
    }

    private void insertLines(UUID tenant, UUID order, List<Pricing.Line> lines) {
        for (Pricing.Line l : lines) {
            jdbc.sql("""
                    INSERT INTO order_item (tenant_id, order_id, menu_item_id, variant_id, name, quantity, unit_paise, tax_bps, choices, instructions, position)
                    SELECT ?, ?, ?, ?::uuid, ?, ?, ?, ?, ?::jsonb, ?, coalesce(max(position), 0) + 1 FROM order_item WHERE tenant_id = current_tenant() AND order_id = ?""").param(tenant).param(order).param(l.menuItemId()).param(l.variantId())
                    .param(l.name()).param(l.quantity()).param(l.unit()).param(l.taxBps()).param(json.writeValueAsString(l.choices())).param(l.instructions()).param(order).update();
        }
    }

    /** Counts per branch and day, so numbers stay short enough to call out. The row lock keeps them free of gaps. */
    private String nextNumber(UUID tenant, Branches.Trading branch) {
        LocalDate today = LocalDate.ofInstant(clock.instant(), branch.zone());
        int n = jdbc.sql("""
                INSERT INTO order_number_counter (tenant_id, branch_id, business_date, last_no) VALUES (?, ?, ?, 1)
                ON CONFLICT (tenant_id, branch_id, business_date) DO UPDATE SET last_no = order_number_counter.last_no + 1 RETURNING last_no""").param(tenant).param(branch.id()).param(today).query(Integer.class).single();
        return today.format(DateTimeFormatter.ofPattern("yyMMdd")) + "-" + n;
    }

    private record Info(String number, String fulfilment, String tableLabel, UUID tableId, UUID customerUserId, UUID submitterUserId) {}

    /**
     * Each event names who should hear of it, worked out here because this module knows who submitted the order
     * and where it is. A guest's new order goes to the table's waiters; a ready order to whoever submitted it and
     * the table's waiters. With nobody named, everyone at the branch who can confirm orders hears.
     */
    void publish(String type, UUID tenant, UUID order, UUID branch, String status) {
        Info i = jdbc.sql("""
                SELECT o.number, o.fulfilment, d.label AS table_label, d.id AS table_id, c.user_id AS customer_user_id, m.user_id AS submitter_user_id
                  FROM orders o LEFT JOIN table_session v ON v.tenant_id = o.tenant_id AND v.id = o.table_session_id
                  LEFT JOIN dining_table d ON d.tenant_id = v.tenant_id AND d.id = v.table_id
                  LEFT JOIN customer c ON c.tenant_id = o.tenant_id AND c.id = o.customer_id
                  LEFT JOIN membership m ON m.tenant_id = o.tenant_id AND m.id = o.submitted_by
                 WHERE o.tenant_id = current_tenant() AND o.id = ?""").param(order).query(Info.class).single();
        String place = i.tableLabel() != null ? "Table " + i.tableLabel() : ("TAKEAWAY".equals(i.fulfilment()) ? "Takeaway " : "Delivery ") + i.number();
        Map<String, Object> payload = new LinkedHashMap<>(Map.of("orderId", order, "branchId", branch, "status", status, "number", i.number(), "place", place));
        if (i.customerUserId() != null) {
            payload.put("customerUserId", i.customerUserId());
        }
        String template = "OrderPlaced".equals(type) && i.submitterUserId() == null ? "order.new" : "OrderReady".equals(type) ? "order.ready" : null;
        if (template != null) {
            Set<UUID> people = new LinkedHashSet<>();
            if ("order.ready".equals(template) && i.submitterUserId() != null) {
                people.add(i.submitterUserId());
            }
            if (i.tableId() != null) {
                people.addAll(sessions.assignees(i.tableId()));
            }
            for (OrderHooks h : hooks) {
                people.addAll(h.alsoTell(order, type));
            }
            if (people.isEmpty()) {
                people.addAll(memberships.usersWith(jdbc, branch, "order.advance"));
            }
            payload.put("notice", Map.of("template", template, "users", people, "data", Map.of("place", place, "number", i.number())));
        }
        outbox.publish(jdbc, "order.events", type, tenant, order, payload);
    }

    private static String source(Actor actor, TableSessions.Visit visit) {
        if (actor.kind() == Actor.Kind.STAFF) {
            return "WAITER".equals(actor.homeScreen()) ? "WAITER" : "POS";
        }
        return visit == null ? "CUSTOMER_WEB" : "QR";
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private static String words(String status) {
        return status.toLowerCase().replace('_', ' ');
    }

    private static String camel(String status) {
        StringBuilder out = new StringBuilder();
        for (String w : status.split("_")) {
            out.append(w.charAt(0)).append(w.substring(1).toLowerCase());
        }
        return out.toString();
    }
}
