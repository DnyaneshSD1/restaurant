package com.platform.logistics;

import com.platform.common.audit.AuditLog;
import com.platform.common.audit.AuditLog.By;
import com.platform.common.database.TenantTransactions;
import com.platform.common.security.Actor;
import com.platform.common.web.ApiException;
import com.platform.common.web.ErrorCode;
import com.platform.employee.Memberships;
import com.platform.logistics.LogisticsData.Delivery;
import com.platform.logistics.LogisticsData.Item;
import com.platform.logistics.LogisticsData.Partner;
import com.platform.logistics.LogisticsData.Zone;
import com.platform.order.DeliveryDesk;
import com.platform.order.OrderFacts;
import com.platform.order.OrderHooks;
import java.sql.Array;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

/**
 * Where a branch delivers and for how much, who delivers, and which order each person carries. A rider sees only
 * the orders given to them; whoever runs dispatch sees every open delivery at their branches.
 */
@Service
class Dispatch implements DeliveryDesk, OrderHooks {
    private static final Set<String> RIDER_MOVES = Set.of("OUT_FOR_DELIVERY", "DELIVERED");

    private final JdbcClient jdbc;
    private final TenantTransactions transactions;
    private final OrderFacts orders;
    private final Memberships memberships;
    private final AuditLog audit;

    Dispatch(JdbcClient jdbc, TenantTransactions transactions, OrderFacts orders, Memberships memberships, AuditLog audit) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.orders = orders;
        this.memberships = memberships;
        this.audit = audit;
    }

    // ---- zones

    List<Zone> zones(Actor actor, UUID branchId) {
        if (branchId != null) {
            actor.requireBranch(branchId);
        }
        return transactions.in(actor.tenant(), () -> jdbc.sql("""
                SELECT id, branch_id, name, pin_codes, radius_m, fee_paise, minimum_order_paise, eta_minutes, is_active FROM delivery_zone WHERE tenant_id = current_tenant()
                   AND (:all OR branch_id = ANY(:mine::uuid[])) AND (:branch::uuid IS NULL OR branch_id = :branch::uuid) ORDER BY is_active DESC, fee_paise, name""")
                .param("all", actor.allBranches()).param("mine", actor.branchIds().stream().map(UUID::toString).toArray(String[]::new)).param("branch", branchId)
                .query((r, n) -> new Zone(r.getObject(1, UUID.class), r.getObject(2, UUID.class), r.getString(3), pins(r.getArray(4)), (Integer) r.getObject(5), r.getLong(6), r.getLong(7), r.getInt(8), r.getBoolean(9))).list());
    }

    Zone saveZone(Actor actor, UUID id, Zone in) {
        actor.requireBranch(in.branchId());
        List<String> pins = in.pinCodes() == null ? List.of() : in.pinCodes().stream().distinct().sorted().toList();
        if (pins.isEmpty()) {
            // Distance zones need the guest's map position, which arrives with the customer app.
            throw ApiException.field("pinCodes", "Add the PIN codes this zone covers.");
        }
        return transactions.in(actor.tenant(), () -> {
            if (!jdbc.sql("SELECT EXISTS (SELECT 1 FROM branch WHERE tenant_id = current_tenant() AND id = ?)").param(in.branchId()).query(Boolean.class).single()) {
                throw ApiException.field("branchId", "Choose one of your branches.");
            }
            String name = in.name().strip();
            if (jdbc.sql("SELECT EXISTS (SELECT 1 FROM delivery_zone WHERE tenant_id = current_tenant() AND branch_id = ? AND lower(name) = lower(?) AND id IS DISTINCT FROM ?::uuid)")
                    .param(in.branchId()).param(name).param(id).query(Boolean.class).single()) {
                throw ApiException.field("name", "This branch already has a zone called " + name + ".");
            }
            boolean active = in.active() == null || in.active();
            long minimum = in.minimumOrder() == null ? 0 : in.minimumOrder();
            UUID saved;
            if (id == null) {
                saved = jdbc.sql("INSERT INTO delivery_zone (tenant_id, branch_id, name, pin_codes, fee_paise, minimum_order_paise, eta_minutes, is_active) VALUES (?, ?, ?, ?::char(6)[], ?, ?, ?, ?) RETURNING id")
                        .param(actor.tenantId()).param(in.branchId()).param(name).param(pins.toArray(String[]::new)).param(in.fee()).param(minimum).param(in.etaMinutes()).param(active).query(UUID.class).single();
            } else {
                UUID branch = jdbc.sql("SELECT branch_id FROM delivery_zone WHERE tenant_id = current_tenant() AND id = ?").param(id).query(UUID.class).optional().orElseThrow(ApiException::notFound);
                actor.requireBranch(branch);
                jdbc.sql("UPDATE delivery_zone SET branch_id = ?, name = ?, pin_codes = ?::char(6)[], fee_paise = ?, minimum_order_paise = ?, eta_minutes = ?, is_active = ? WHERE tenant_id = current_tenant() AND id = ?")
                        .param(in.branchId()).param(name).param(pins.toArray(String[]::new)).param(in.fee()).param(minimum).param(in.etaMinutes()).param(active).param(id).update();
                saved = id;
            }
            audit.write(jdbc, new AuditLog.Entry(actor.tenantId(), actor.userId(), By.MEMBER, id == null ? "Added a delivery zone" : "Changed a delivery zone", "delivery_zone", saved, null,
                    Map.of("name", name, "fee", in.fee(), "active", active), null));
            return new Zone(saved, in.branchId(), name, pins, null, in.fee(), minimum, in.etaMinutes(), active);
        });
    }

    // ---- partners

    List<Partner> partners(Actor actor) {
        return transactions.in(actor.tenant(), this::allPartners);
    }

    private List<Partner> allPartners() {
        return jdbc.sql("""
                SELECT p.id, p.name, p.phone, p.membership_id, p.provider, p.is_active, u.full_name FROM delivery_partner p
                  LEFT JOIN membership m ON m.tenant_id = p.tenant_id AND m.id = p.membership_id LEFT JOIN user_account u ON u.id = m.user_id
                 WHERE p.tenant_id = current_tenant() ORDER BY p.is_active DESC, lower(p.name)""")
                .query((r, n) -> new Partner(r.getObject(1, UUID.class), r.getString(2), r.getString(3), r.getObject(4, UUID.class), r.getString(5), r.getBoolean(6), r.getString(7))).list();
    }

    /** Either one of the restaurant's own employees who may deliver, or an outside service tracked by hand. */
    Partner savePartner(Actor actor, UUID id, Partner in) {
        boolean own = in.membershipId() != null;
        if (own == (in.provider() != null && !in.provider().isBlank())) {
            throw ApiException.field("membershipId", "Choose an employee, or name the delivery service, not both.");
        }
        return transactions.in(actor.tenant(), () -> {
            if (own) {
                if (!memberships.has(jdbc, in.membershipId(), null, "delivery.perform")) {
                    throw ApiException.field("membershipId", "Choose an active employee whose role may deliver orders.");
                }
                if (jdbc.sql("SELECT EXISTS (SELECT 1 FROM delivery_partner WHERE tenant_id = current_tenant() AND membership_id = ? AND id IS DISTINCT FROM ?::uuid)")
                        .param(in.membershipId()).param(id).query(Boolean.class).single()) {
                    throw ApiException.field("membershipId", "This employee is already on the list.");
                }
            }
            UUID saved;
            if (id == null) {
                saved = jdbc.sql("INSERT INTO delivery_partner (tenant_id, membership_id, provider, name, phone, is_active) VALUES (?, ?::uuid, ?, ?, ?, ?) RETURNING id")
                        .param(actor.tenantId()).param(in.membershipId()).param(own ? null : in.provider().strip()).param(in.name().strip()).param(blank(in.phone())).param(in.active()).query(UUID.class).single();
            } else {
                int n = jdbc.sql("UPDATE delivery_partner SET membership_id = ?::uuid, provider = ?, name = ?, phone = ?, is_active = ? WHERE tenant_id = current_tenant() AND id = ?")
                        .param(in.membershipId()).param(own ? null : in.provider().strip()).param(in.name().strip()).param(blank(in.phone())).param(in.active()).param(id).update();
                if (n == 0) {
                    throw ApiException.notFound();
                }
                saved = id;
            }
            audit.write(jdbc, new AuditLog.Entry(actor.tenantId(), actor.userId(), By.MEMBER, id == null ? "Added a delivery partner" : "Changed a delivery partner", "delivery_partner", saved, null,
                    Map.of("name", in.name().strip(), "active", in.active()), null));
            return allPartners().stream().filter(p -> p.id().equals(saved)).findFirst().orElseThrow();
        });
    }

    // ---- deliveries

    List<Delivery> open(Actor actor, UUID branchId) {
        if (branchId != null) {
            actor.requireBranch(branchId);
        }
        return transactions.in(actor.tenant(), () -> merge(orders.deliveries(actor, branchId, null)));
    }

    /** The orders given to this person to deliver, oldest first. */
    List<Delivery> mine(Actor actor) {
        return transactions.in(actor.tenant(), () -> {
            UUID member = memberships.idOf(jdbc, actor.userId());
            List<UUID> ids = jdbc.sql("""
                    SELECT d.order_id FROM delivery d JOIN delivery_partner p ON p.tenant_id = d.tenant_id AND p.id = d.partner_id
                     WHERE d.tenant_id = current_tenant() AND p.membership_id = ?""").param(member).query(UUID.class).list();
            return ids.isEmpty() ? List.of() : merge(orders.deliveries(actor, null, ids));
        });
    }

    /** One delivery as dispatch sees it. Within the caller's tenant transaction. */
    Optional<Delivery> one(Actor actor, UUID orderId) {
        return merge(orders.deliveries(actor, null, List.of(orderId))).stream().findFirst();
    }

    Delivery assign(Actor actor, UUID orderId, UUID partnerId) {
        return transactions.in(actor.tenant(), () -> {
            String[] kind = orders.kindOf(orderId).orElseThrow(ApiException::notFound);
            UUID branch = UUID.fromString(kind[0]);
            actor.requireBranch(branch);
            if (!"DELIVERY".equals(kind[1])) {
                throw ApiException.field("orderId", "This is not a delivery order.");
            }
            if (Set.of("DELIVERED", "COMPLETED", "CANCELLED", "REJECTED", "REFUNDED").contains(kind[2])) {
                throw new ApiException(ErrorCode.ILLEGAL_TRANSITION, "This order is " + kind[2].toLowerCase().replace('_', ' ') + ".");
            }
            record P(String name, UUID memberId, UUID userId, boolean active, String provider) {}
            P partner = jdbc.sql("""
                    SELECT p.name, p.membership_id, m.user_id, p.is_active, p.provider FROM delivery_partner p LEFT JOIN membership m ON m.tenant_id = p.tenant_id AND m.id = p.membership_id
                     WHERE p.tenant_id = current_tenant() AND p.id = ?""").param(partnerId).query((r, n) -> new P(r.getString(1), r.getObject(2, UUID.class), r.getObject(3, UUID.class), r.getBoolean(4), r.getString(5))).optional()
                    .orElseThrow(() -> ApiException.field("partnerId", "Choose someone from the list."));
            if ("Borzo".equals(partner.provider())) {
                throw ApiException.field("partnerId", "Book a Borzo rider with the Borzo button, so Borzo knows.");
            }
            if (!partner.active()) {
                throw ApiException.field("partnerId", partner.name() + " is switched off.");
            }
            if (partner.memberId() != null && !memberships.has(jdbc, partner.memberId(), branch, "delivery.perform")) {
                throw ApiException.field("partnerId", partner.name() + " cannot deliver from this branch now.");
            }
            if (jdbc.sql("SELECT logistics_account_id IS NOT NULL OR booking_key IS NOT NULL FROM delivery WHERE tenant_id = current_tenant() AND order_id = ?").param(orderId).query(Boolean.class).optional().orElse(false)) {
                throw new ApiException(ErrorCode.CONFLICT, "A Borzo rider is booked for this order. Cancel that booking first.");
            }
            int changed = jdbc.sql("UPDATE delivery SET partner_id = ?, assigned_at = now() WHERE tenant_id = current_tenant() AND order_id = ? AND picked_up_at IS NULL").param(partnerId).param(orderId).update();
            if (changed == 0) {
                throw new ApiException(ErrorCode.ILLEGAL_TRANSITION, "This order has already left with its rider.");
            }
            Map<String, Object> address = orders.deliveries(actor, null, List.of(orderId)).stream().findFirst().map(OrderFacts.DeliveryOrder::address).orElse(Map.of());
            orders.announce(actor.tenantId(), orderId, branch, "OrderDeliveryAssigned", "delivery.assigned", partner.userId() == null ? List.of() : List.of(partner.userId()),
                    Map.of("number", kind[3], "area", area(address)));
            audit.write(jdbc, new AuditLog.Entry(actor.tenantId(), actor.userId(), By.MEMBER, "Assigned a delivery", "orders", orderId, null, Map.of("partner", partner.name()), null));
            return merge(orders.deliveries(actor, null, List.of(orderId))).stream().findFirst()
                    .orElseThrow(() -> new ApiException(ErrorCode.ILLEGAL_TRANSITION, "This order is finished."));
        });
    }

    // ---- DeliveryDesk, for the order module

    @Override
    public Quote quote(UUID branchId, String pinCode) {
        return jdbc.sql("""
                SELECT id, name, fee_paise, minimum_order_paise, eta_minutes FROM delivery_zone
                 WHERE tenant_id = current_tenant() AND branch_id = ? AND is_active AND ?::char(6) = ANY(pin_codes) ORDER BY fee_paise, eta_minutes LIMIT 1""")
                .param(branchId).param(pinCode).query((r, n) -> new Quote(r.getObject(1, UUID.class), r.getString(2), r.getLong(3), r.getLong(4), r.getInt(5))).optional()
                .orElseThrow(() -> ApiException.field("deliveryAddress.pinCode", "This branch does not deliver to " + pinCode + "."));
    }

    @Override
    public void open(UUID tenantId, UUID orderId, Quote quote, Instant promisedAt) {
        jdbc.sql("INSERT INTO delivery (tenant_id, order_id, zone_id, promised_at) VALUES (?, ?, ?, ?)").param(tenantId).param(orderId).param(quote.zoneId())
                .param(OffsetDateTime.ofInstant(promisedAt, java.time.ZoneOffset.UTC)).update();
    }

    @Override
    public Map<UUID, OrderDelivery> view(Collection<UUID> orderIds) {
        Map<UUID, OrderDelivery> out = new HashMap<>();
        jdbc.sql("""
                SELECT d.order_id, z.name, o.delivery_address->>'city', o.delivery_address->>'pinCode', p.name, d.assigned_at, d.picked_up_at, d.delivered_at, d.promised_at
                  FROM delivery d JOIN orders o ON o.tenant_id = d.tenant_id AND o.id = d.order_id LEFT JOIN delivery_zone z ON z.tenant_id = d.tenant_id AND z.id = d.zone_id
                  LEFT JOIN delivery_partner p ON p.tenant_id = d.tenant_id AND p.id = d.partner_id WHERE d.tenant_id = current_tenant() AND d.order_id = ANY(?::uuid[])""")
                .param(orderIds.stream().map(UUID::toString).toArray(String[]::new)).query(r -> {
                    out.put(r.getObject(1, UUID.class), new OrderDelivery(r.getString(2), r.getString(3) + " " + r.getString(4), r.getString(5), at(r.getObject(6, OffsetDateTime.class)),
                            at(r.getObject(7, OffsetDateTime.class)), at(r.getObject(8, OffsetDateTime.class)), at(r.getObject(9, OffsetDateTime.class))));
                });
        return out;
    }

    // ---- OrderHooks

    /** A rider moves only orders given to them; dispatch may move any, for an outside service tracked by hand. */
    @Override
    public void check(Actor actor, Moment m) {
        if (!"DELIVERY".equals(m.fulfilment()) || !RIDER_MOVES.contains(m.to())) {
            return;
        }
        record D(UUID partner, UUID member) {}
        D d = jdbc.sql("SELECT d.partner_id, p.membership_id FROM delivery d LEFT JOIN delivery_partner p ON p.tenant_id = d.tenant_id AND p.id = d.partner_id WHERE d.tenant_id = current_tenant() AND d.order_id = ?")
                .param(m.orderId()).query((r, n) -> new D(r.getObject(1, UUID.class), r.getObject(2, UUID.class))).optional().orElse(new D(null, null));
        if (d.partner() == null) {
            throw new ApiException(ErrorCode.ILLEGAL_TRANSITION, "Choose who delivers this order first.");
        }
        if (actor != null && !actor.can("delivery.manage") && !memberships.idOf(jdbc, actor.userId()).equals(d.member())) {
            throw new AccessDeniedException("Not this rider's delivery");
        }
    }

    @Override
    public void moved(Actor actor, Moment m) {
        if (!"DELIVERY".equals(m.fulfilment())) {
            return;
        }
        if ("OUT_FOR_DELIVERY".equals(m.to())) {
            jdbc.sql("UPDATE delivery SET picked_up_at = now() WHERE tenant_id = current_tenant() AND order_id = ?").param(m.orderId()).update();
        } else if ("DELIVERED".equals(m.to())) {
            jdbc.sql("UPDATE delivery SET delivered_at = now() WHERE tenant_id = current_tenant() AND order_id = ?").param(m.orderId()).update();
        }
    }

    /** The rider hears when the food is ready to pick up. */
    @Override
    public Set<UUID> alsoTell(UUID orderId, String event) {
        if (!"OrderReady".equals(event)) {
            return Set.of();
        }
        return jdbc.sql("""
                SELECT m.user_id FROM delivery d JOIN delivery_partner p ON p.tenant_id = d.tenant_id AND p.id = d.partner_id JOIN membership m ON m.tenant_id = p.tenant_id AND m.id = p.membership_id
                 WHERE d.tenant_id = current_tenant() AND d.order_id = ?""").param(orderId).query(UUID.class).list().stream().collect(java.util.stream.Collectors.toSet());
    }

    // ---- helpers

    private List<Delivery> merge(List<OrderFacts.DeliveryOrder> found) {
        if (found.isEmpty()) {
            return List.of();
        }
        record Row(UUID partnerId, String partnerName, Instant assignedAt, Instant promisedAt, Instant pickedUpAt, Instant deliveredAt, String zone,
                   String provider, String providerStatus, Long providerFee, String trackingUrl, String courierName, String courierPhone, boolean booking) {}
        Map<UUID, Row> rows = new HashMap<>();
        boolean rider = jdbc.sql("SELECT EXISTS (SELECT 1 FROM logistics_account WHERE tenant_id = current_tenant() AND status = 'ACTIVE')").query(Boolean.class).single();
        jdbc.sql("""
                SELECT d.order_id, d.partner_id, p.name, d.assigned_at, d.promised_at, d.picked_up_at, d.delivered_at, z.name,
                       a.provider, d.provider_status, d.provider_fee_paise, d.tracking_url, d.courier_name, d.courier_phone, d.booking_key IS NOT NULL
                  FROM delivery d LEFT JOIN logistics_account a ON a.tenant_id = d.tenant_id AND a.id = d.logistics_account_id
                  LEFT JOIN delivery_partner p ON p.tenant_id = d.tenant_id AND p.id = d.partner_id LEFT JOIN delivery_zone z ON z.tenant_id = d.tenant_id AND z.id = d.zone_id
                 WHERE d.tenant_id = current_tenant() AND d.order_id = ANY(?::uuid[])""").param(found.stream().map(o -> o.id().toString()).toArray(String[]::new)).query(r -> {
                    rows.put(r.getObject(1, UUID.class), new Row(r.getObject(2, UUID.class), r.getString(3), at(r.getObject(4, OffsetDateTime.class)), at(r.getObject(5, OffsetDateTime.class)),
                            at(r.getObject(6, OffsetDateTime.class)), at(r.getObject(7, OffsetDateTime.class)), r.getString(8), r.getString(9), r.getString(10), (Long) r.getObject(11),
                            r.getString(12), r.getString(13), r.getString(14), r.getBoolean(15)));
                });
        return found.stream().map(o -> {
            Row d = Optional.ofNullable(rows.get(o.id())).orElse(new Row(null, null, null, null, null, null, null, null, null, null, null, null, null, false));
            boolean paid = !"UNPAID".equals(o.paymentStatus());
            boolean canBook = rider && paid && d.provider() == null && !d.booking() && d.pickedUpAt() == null && rows.containsKey(o.id())
                    && !Set.of("DELIVERED", "COMPLETED", "CANCELLED", "REJECTED", "REFUNDED").contains(o.status());
            Map<String, Object> a = new LinkedHashMap<>(o.address());
            String zone = Optional.ofNullable((String) a.remove("zone")).orElse(d.zone());
            String name = (String) a.get("name");
            String phone = (String) a.get("phone");
            return new Delivery(o.id(), o.id(), o.number(), o.branchId(), o.branchName(), o.status(), zone, name, phone, a, (String) a.get("landmark"), o.notes(),
                    o.items().stream().map(i -> new Item(i.name(), i.quantity())).toList(), o.total(), "UNPAID".equals(o.paymentStatus()) ? o.total() : 0,
                    d.partnerId(), d.partnerName(), d.assignedAt(), d.promisedAt(), d.pickedUpAt(), d.deliveredAt(), o.version(), o.allowedNext(),
                    d.provider(), d.providerStatus(), d.providerFee(), d.trackingUrl(), d.courierName(), d.courierPhone(), canBook);
        }).toList();
    }

    private static String area(Map<String, Object> address) {
        return address.getOrDefault("city", "") + " " + address.getOrDefault("pinCode", "");
    }

    private static List<String> pins(Array a) throws java.sql.SQLException {
        return a == null ? List.of() : Arrays.stream((String[]) a.getArray()).map(String::strip).toList();
    }

    private static Instant at(OffsetDateTime t) {
        return t == null ? null : t.toInstant();
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
