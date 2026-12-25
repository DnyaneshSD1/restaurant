package com.platform.logistics;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.platform.common.audit.AuditLog;
import com.platform.common.audit.AuditLog.By;
import com.platform.common.database.TenantContext;
import com.platform.common.database.TenantTransactions;
import com.platform.common.logistics.Borzo;
import com.platform.common.security.Actor;
import com.platform.common.security.Sealer;
import com.platform.common.web.ApiException;
import com.platform.common.web.ErrorCode;
import com.platform.employee.Memberships;
import com.platform.logistics.LogisticsData.Delivery;
import com.platform.order.OrderFacts;
import com.platform.order.OrderMoves;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Riders from a rider service (Borzo), booked on the restaurant's own account from the dispatch board. Borzo's signed
 * callbacks move the order: picked up, delivered, or the rider cancelled. Only paid orders are booked, because these
 * riders do not collect cash here.
 */
@Service
class Riders {
    private static final Logger log = LoggerFactory.getLogger(Riders.class);
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Set<String> ENDED = Set.of("DELIVERED", "COMPLETED", "CANCELLED", "REJECTED", "REFUNDED");
    /** Borzo delivery statuses that mean the food has left the restaurant. */
    private static final Set<String> ON_THE_WAY = Set.of("parcel_picked_up", "active", "courier_departed", "courier_arrived");

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Account(String provider, String mode, String status, String callbackUrl, Instant connectedAt, String problem) {}

    record Quote(String provider, long fee, String vehicle) {}

    private record Creds(UUID id, String mode, String token, String secret) {}

    private final JdbcClient jdbc;
    private final TenantTransactions transactions;
    private final Sealer sealer;
    private final Borzo borzo;
    private final Dispatch dispatch;
    private final OrderFacts orders;
    private final OrderMoves moves;
    private final Memberships memberships;
    private final AuditLog audit;
    private final ObjectMapper json;
    private final String origin;

    Riders(JdbcClient jdbc, TenantTransactions transactions, Sealer sealer, Borzo borzo, Dispatch dispatch, OrderFacts orders, OrderMoves moves, Memberships memberships,
           AuditLog audit, ObjectMapper json, @Value("${platform.public-origin}") String origin) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.sealer = sealer;
        this.borzo = borzo;
        this.dispatch = dispatch;
        this.orders = orders;
        this.moves = moves;
        this.memberships = memberships;
        this.audit = audit;
        this.json = json;
        this.origin = origin;
    }

    // ---- the account

    List<Account> accounts(Actor actor) {
        return transactions.in(actor.tenant(), this::listed);
    }

    private List<Account> listed() {
        return jdbc.sql("SELECT provider, mode, status, public_id, connected_at, problem FROM logistics_account WHERE tenant_id = current_tenant()")
                .query((r, n) -> new Account(r.getString(1), r.getString(2), r.getString(3), callback(r.getString(4)), r.getObject(5, OffsetDateTime.class).toInstant(), r.getString(6))).list();
    }

    /** Replaces an earlier connection. The token and key are sealed and never shown again. */
    Account connect(Actor actor, String token, String secret, String mode) {
        String publicId = randomId();
        return transactions.in(actor.tenant(), () -> {
            UUID member = memberships.idOf(jdbc, actor.userId());
            boolean had = jdbc.sql("SELECT count(*) FROM logistics_account WHERE tenant_id = current_tenant() AND provider = 'BORZO'").query(Long.class).single() > 0;
            jdbc.sql("""
                    INSERT INTO logistics_account (tenant_id, provider, public_id, mode, sealed_token, sealed_callback_secret, connected_by) VALUES (current_tenant(), 'BORZO', ?, ?, ?, ?, ?)
                    ON CONFLICT (tenant_id, provider) DO UPDATE SET mode = EXCLUDED.mode, sealed_token = EXCLUDED.sealed_token, sealed_callback_secret = EXCLUDED.sealed_callback_secret,
                      status = 'ACTIVE', connected_by = EXCLUDED.connected_by, connected_at = now(), problem = NULL""")
                    .param(publicId).param(mode).param(sealer.seal(token.strip().getBytes(StandardCharsets.UTF_8))).param(sealer.seal(secret.strip().getBytes(StandardCharsets.UTF_8))).param(member).update();
            UUID id = jdbc.sql("SELECT id FROM logistics_account WHERE tenant_id = current_tenant() AND provider = 'BORZO'").query(UUID.class).single();
            audit.write(jdbc, new AuditLog.Entry(actor.tenantId(), actor.userId(), By.MEMBER, had ? "Changed the Borzo connection" : "Connected Borzo", "logistics_account", id, null, Map.of("mode", mode), null));
            return listed().getFirst();
        });
    }

    void disconnect(Actor actor) {
        transactions.in(actor.tenant(), () -> {
            UUID id = jdbc.sql("SELECT id FROM logistics_account WHERE tenant_id = current_tenant() AND provider = 'BORZO'").query(UUID.class).optional().orElseThrow(ApiException::notFound);
            if (jdbc.sql("SELECT count(*) FROM delivery WHERE tenant_id = current_tenant() AND logistics_account_id = ? AND delivered_at IS NULL").param(id).query(Long.class).single() > 0) {
                throw new ApiException(ErrorCode.CONFLICT, "A Borzo rider is still on an order. Disconnect once it is delivered or cancelled.");
            }
            // Kept for the record of past bookings, with its keys switched off.
            jdbc.sql("UPDATE logistics_account SET status = 'DISABLED', sealed_token = '\\x00', sealed_callback_secret = '\\x00' WHERE tenant_id = current_tenant() AND id = ?").param(id).update();
            audit.write(jdbc, new AuditLog.Entry(actor.tenantId(), actor.userId(), By.MEMBER, "Disconnected Borzo", "logistics_account", id, null, null, null));
            return null;
        });
    }

    // ---- booking

    private record Trip(UUID branchId, String number, List<Borzo.Point> points) {}

    long quote(Actor actor, UUID orderId) {
        Creds c = transactions.in(actor.tenant(), () -> creds().orElseThrow(() -> new ApiException(ErrorCode.CONFLICT, "Connect the restaurant's Borzo account first, in Deliveries.")));
        Trip trip = transactions.in(actor.tenant(), () -> trip(actor, orderId));
        try {
            return borzo.calculate(c.token(), c.mode(), "Food", trip.points());
        } catch (Borzo.Failure f) {
            throw f.toApi();
        }
    }

    Delivery book(Actor actor, UUID orderId, String clientKey) {
        if (clientKey == null || clientKey.length() < 16 || clientKey.length() > 64) {
            throw new ApiException(ErrorCode.BAD_REQUEST, "The Idempotency-Key must have 16 to 64 characters.");
        }
        String key = actor.userId() + ":" + clientKey;
        Creds c = transactions.in(actor.tenant(), () -> creds().orElseThrow(() -> new ApiException(ErrorCode.CONFLICT, "Connect the restaurant's Borzo account first, in Deliveries.")));
        // The delivery is marked as being booked before Borzo is asked, so a second click cannot book a second rider.
        record Start(Trip trip, Delivery already) {}
        Start start = transactions.in(actor.tenant(), () -> {
            Optional<UUID> same = jdbc.sql("SELECT order_id FROM delivery WHERE tenant_id = current_tenant() AND booking_key = ? AND provider_order_ref IS NOT NULL").param(key).query(UUID.class).optional();
            if (same.isPresent()) {
                return new Start(null, dispatch.one(actor, same.get()).orElseThrow());
            }
            Trip trip = trip(actor, orderId);
            int marked = jdbc.sql("UPDATE delivery SET booking_key = ? WHERE tenant_id = current_tenant() AND order_id = ? AND booking_key IS NULL AND logistics_account_id IS NULL AND picked_up_at IS NULL")
                    .param(key).param(orderId).update();
            if (marked == 0) {
                throw new ApiException(ErrorCode.CONFLICT, "A rider is already booked or being booked for this order.");
            }
            return new Start(trip, null);
        });
        if (start.already() != null) {
            return start.already();
        }
        Borzo.Booked booked;
        try {
            booked = borzo.create(c.token(), c.mode(), "Food", start.trip().points());
        } catch (Borzo.Failure f) {
            transactions.in(actor.tenant(), () -> jdbc.sql("UPDATE delivery SET booking_key = NULL WHERE tenant_id = current_tenant() AND order_id = ? AND booking_key = ?").param(orderId).param(key).update());
            throw f.toApi();
        }
        String ref = String.valueOf(booked.orderId());
        return transactions.in(actor.tenant(), () -> {
            UUID partner = borzoPartner();
            UUID member = memberships.idOf(jdbc, actor.userId());
            jdbc.sql("""
                    UPDATE delivery SET partner_id = ?, assigned_at = now(), logistics_account_id = ?, provider_order_ref = ?, provider_status = ?, provider_fee_paise = ?, tracking_url = ?
                     WHERE tenant_id = current_tenant() AND order_id = ?""")
                    .param(partner).param(c.id()).param(ref).param(booked.status()).param(booked.feePaise()).param(safeUrl(booked.trackingUrl())).param(orderId).update();
            jdbc.sql("INSERT INTO logistics_booking (tenant_id, logistics_account_id, order_id, provider_order_ref, fee_paise, booked_by) VALUES (current_tenant(), ?, ?, ?, ?, ?)")
                    .param(c.id()).param(orderId).param(ref).param(booked.feePaise()).param(member).update();
            audit.write(jdbc, new AuditLog.Entry(actor.tenantId(), actor.userId(), By.MEMBER, "Booked a Borzo rider", "orders", orderId, null, Map.of("borzoOrder", ref, "fee", booked.feePaise()), null));
            orders.announce(actor.tenantId(), orderId, start.trip().branchId(), "OrderDeliveryAssigned", "delivery.assigned", List.of(), Map.of("number", start.trip().number(), "area", "Borzo"));
            return dispatch.one(actor, orderId).orElseThrow();
        });
    }

    Delivery cancel(Actor actor, UUID orderId) {
        record Booked(UUID branchId, String ref, String mode, byte[] token, boolean pickedUp) {}
        Booked b = transactions.in(actor.tenant(), () -> {
            String[] kind = orders.kindOf(orderId).orElseThrow(ApiException::notFound);
            actor.requireBranch(UUID.fromString(kind[0]));
            return jdbc.sql("""
                    SELECT o.branch_id, d.provider_order_ref, a.mode, a.sealed_token, d.picked_up_at IS NOT NULL FROM delivery d JOIN orders o ON o.tenant_id = d.tenant_id AND o.id = d.order_id
                      JOIN logistics_account a ON a.tenant_id = d.tenant_id AND a.id = d.logistics_account_id WHERE d.tenant_id = current_tenant() AND d.order_id = ?""").param(orderId)
                    .query((r, n) -> new Booked(r.getObject(1, UUID.class), r.getString(2), r.getString(3), r.getBytes(4), r.getBoolean(5))).optional()
                    .orElseThrow(() -> new ApiException(ErrorCode.CONFLICT, "No Borzo rider is booked for this order."));
        });
        if (b.pickedUp()) {
            throw new ApiException(ErrorCode.CONFLICT, "The rider has the food already, so Borzo cannot cancel it.");
        }
        try {
            borzo.cancel(new String(sealer.open(b.token()), StandardCharsets.UTF_8), b.mode(), Long.parseLong(b.ref()));
        } catch (Borzo.Failure f) {
            throw f.toApi();
        }
        return transactions.in(actor.tenant(), () -> {
            release(orderId, b.ref(), "CANCELLED");
            audit.write(jdbc, new AuditLog.Entry(actor.tenantId(), actor.userId(), By.MEMBER, "Cancelled a Borzo rider", "orders", orderId, Map.of("borzoOrder", b.ref()), null, null));
            return dispatch.one(actor, orderId).orElseThrow();
        });
    }

    /** Within a tenant transaction. Checks the order may go now and puts together its two stops. */
    private Trip trip(Actor actor, UUID orderId) {
        String[] kind = orders.kindOf(orderId).orElseThrow(ApiException::notFound);
        UUID branchId = UUID.fromString(kind[0]);
        actor.requireBranch(branchId);
        if (!"DELIVERY".equals(kind[1])) {
            throw ApiException.field("orderId", "This is not a delivery order.");
        }
        if (ENDED.contains(kind[2])) {
            throw new ApiException(ErrorCode.ILLEGAL_TRANSITION, "This order is " + kind[2].toLowerCase().replace('_', ' ') + ".");
        }
        OrderFacts.DeliveryOrder o = orders.deliveries(actor, null, List.of(orderId)).stream().findFirst().orElseThrow(ApiException::notFound);
        if ("UNPAID".equals(o.paymentStatus())) {
            throw new ApiException(ErrorCode.CONFLICT, "Borzo riders here carry only paid orders. Take the payment first, or deliver it with your own staff.");
        }
        record Branch(String name, String line1, String line2, String city, String pinCode, BigDecimal latitude, BigDecimal longitude) {}
        Branch b = jdbc.sql("SELECT name, line1, line2, city, pin_code, latitude, longitude FROM branch WHERE tenant_id = current_tenant() AND id = ?").param(branchId).query(Branch.class).single();
        String phone = jdbc.sql("SELECT phone_e164 FROM user_account WHERE id = ?").param(actor.userId()).query(String.class).optional().orElse(null);
        if (phone == null) {
            throw new ApiException(ErrorCode.CONFLICT, "Add your mobile number to your account first: the rider calls it at pickup.");
        }
        Map<String, Object> a = o.address();
        String restaurant = jdbc.sql("SELECT name FROM tenant WHERE id = current_tenant()").query(String.class).single();
        List<Borzo.Point> points = new ArrayList<>();
        points.add(new Borzo.Point(join(b.line1(), b.line2(), b.city(), b.pinCode()), phone, restaurant + ", " + b.name(), null, "Order " + o.number(), b.latitude(), b.longitude()));
        points.add(new Borzo.Point(join((String) a.get("line1"), (String) a.get("line2"), (String) a.get("city"), (String) a.get("pinCode")), (String) a.get("phone"), (String) a.get("name"),
                orderId.toString().replace("-", ""), (String) a.get("landmark"), null, null));
        return new Trip(branchId, o.number(), points);
    }

    // ---- callbacks

    void callback(String publicId, byte[] body, String signature) {
        record Target(UUID tenantId, UUID accountId) {}
        Target t = jdbc.sql("SELECT tenant_id, account_id FROM resolve_logistics(?)").param(publicId).query(Target.class).optional().orElseThrow(ApiException::notFound);
        TenantContext tenant = new TenantContext(t.tenantId(), null);
        JsonNode parsed;
        try {
            parsed = json.readTree(body);
        } catch (RuntimeException e) {
            throw new ApiException(ErrorCode.BAD_REQUEST, "The body is not JSON.");
        }
        Optional<UUID> stored = transactions.in(tenant, () -> {
            byte[] sealed = jdbc.sql("SELECT sealed_callback_secret FROM logistics_account WHERE tenant_id = current_tenant() AND id = ?").param(t.accountId()).query(byte[].class).single();
            if (!Borzo.validCallback(body, signature, new String(sealer.open(sealed), StandardCharsets.UTF_8))) {
                throw new ApiException(ErrorCode.BAD_REQUEST, "The signature does not match.");
            }
            return jdbc.sql("""
                    INSERT INTO logistics_event (tenant_id, logistics_account_id, body_sha256, payload) VALUES (current_tenant(), ?, ?, ?::jsonb)
                    ON CONFLICT (tenant_id, logistics_account_id, body_sha256) DO NOTHING RETURNING id""")
                    .param(t.accountId()).param(sha256(body)).param(parsed.toString()).query(UUID.class).optional();
        });
        stored.ifPresent(id -> process(tenant, id));
    }

    /** Applies one stored callback in one transaction. A failure stays on the event for the retry job. */
    void process(TenantContext tenant, UUID eventId) {
        try {
            transactions.in(tenant, () -> {
                record Event(UUID accountId, String payload) {}
                Event e = jdbc.sql("SELECT logistics_account_id AS account_id, payload::text AS payload FROM logistics_event WHERE tenant_id = current_tenant() AND id = ? AND processed_at IS NULL FOR UPDATE SKIP LOCKED")
                        .param(eventId).query(Event.class).optional().orElse(null);
                if (e == null) {
                    return null;
                }
                apply(tenant.tenantId(), e.accountId(), json.readTree(e.payload()));
                jdbc.sql("UPDATE logistics_event SET processed_at = now(), attempts = attempts + 1, last_error = NULL WHERE tenant_id = current_tenant() AND id = ?").param(eventId).update();
                return null;
            });
        } catch (RuntimeException x) {
            log.warn("Borzo callback {} not applied: {}", eventId, x.toString());
            transactions.in(tenant, () -> jdbc.sql("UPDATE logistics_event SET attempts = attempts + 1, last_error = left(?, 300) WHERE tenant_id = current_tenant() AND id = ?")
                    .param(x.getMessage()).param(eventId).update());
        }
    }

    private record Ours(UUID orderId, UUID branchId, String number, String status, boolean pickedUp) {}

    private void apply(UUID tenant, UUID accountId, JsonNode e) {
        String type = e.path("event_type").asString("");
        JsonNode order = e.path("order");
        JsonNode delivery = e.path("delivery");
        String ref = type.startsWith("delivery") ? delivery.path("order_id").asString(null) : order.path("order_id").asString(null);
        if (ref == null) {
            return;
        }
        Optional<Ours> ours = jdbc.sql("""
                SELECT d.order_id, o.branch_id, o.number, o.status, d.picked_up_at IS NOT NULL FROM delivery d JOIN orders o ON o.tenant_id = d.tenant_id AND o.id = d.order_id
                 WHERE d.tenant_id = current_tenant() AND d.logistics_account_id = ? AND d.provider_order_ref = ? FOR UPDATE OF d""").param(accountId).param(ref)
                .query((r, n) -> new Ours(r.getObject(1, UUID.class), r.getObject(2, UUID.class), r.getString(3), r.getString(4), r.getBoolean(5))).optional();
        if (ours.isEmpty()) {
            return; // a booking made outside this app, or one already cancelled here
        }
        Ours o = ours.get();
        if (type.startsWith("order")) {
            String status = order.path("status").asString("");
            JsonNode courier = order.path("courier");
            String name = courier.isObject() ? String.join(" ", List.of(courier.path("name").asString(""), courier.path("surname").asString(""))).strip() : null;
            String phone = courier.isObject() ? courier.path("phone").asString(null) : null;
            jdbc.sql("UPDATE delivery SET provider_status = ?, courier_name = coalesce(nullif(?, ''), courier_name), courier_phone = coalesce(?, courier_phone) WHERE tenant_id = current_tenant() AND order_id = ?")
                    .param(status).param(name).param(phone == null ? null : "+" + phone.replaceAll("[^0-9]", "")).param(o.orderId()).update();
            if ("canceled".equals(status) && !o.pickedUp()) {
                release(o.orderId(), ref, "CANCELLED");
                List<UUID> people = memberships.usersWith(jdbc, o.branchId(), "delivery.manage");
                orders.announce(tenant, o.orderId(), o.branchId(), "OrderDeliveryCancelled", "logistics.cancelled", people, Map.of("number", o.number()));
            } else if ("completed".equals(status)) {
                delivered(tenant, o);
            }
            return;
        }
        // A delivery callback: only the customer's stop carries our order's ID.
        if (delivery.path("client_order_id").isNull() || delivery.path("client_order_id").isMissingNode()) {
            return;
        }
        String status = delivery.path("status").asString("");
        if (ON_THE_WAY.contains(status) && !o.pickedUp()) {
            if ("PREPARING".equals(o.status())) {
                moves.move(tenant, o.orderId(), "READY", null);
            }
            moves.move(tenant, o.orderId(), "OUT_FOR_DELIVERY", null);
        } else if ("finished".equals(status)) {
            delivered(tenant, o);
        }
    }

    private void delivered(UUID tenant, Ours o) {
        if ("READY".equals(o.status())) {
            moves.move(tenant, o.orderId(), "OUT_FOR_DELIVERY", null);
        }
        moves.move(tenant, o.orderId(), "DELIVERED", null);
        jdbc.sql("UPDATE logistics_booking SET ended_at = now(), outcome = 'DELIVERED' WHERE tenant_id = current_tenant() AND order_id = ? AND ended_at IS NULL").param(o.orderId()).update();
    }

    /** Frees the order for another rider, keeping the booking in the record. */
    private void release(UUID orderId, String ref, String outcome) {
        jdbc.sql("""
                UPDATE delivery SET partner_id = NULL, assigned_at = NULL, logistics_account_id = NULL, provider_order_ref = NULL, provider_status = NULL, provider_fee_paise = NULL,
                       tracking_url = NULL, courier_name = NULL, courier_phone = NULL, booking_key = NULL WHERE tenant_id = current_tenant() AND order_id = ?""").param(orderId).update();
        jdbc.sql("UPDATE logistics_booking SET ended_at = now(), outcome = ? WHERE tenant_id = current_tenant() AND order_id = ? AND provider_order_ref = ? AND ended_at IS NULL")
                .param(outcome).param(orderId).param(ref).update();
    }

    private record Pending(String kind, UUID id, UUID tenantId) {}

    @Scheduled(fixedDelayString = "${platform.integrations.retry-ms:30000}", initialDelayString = "${platform.integrations.retry-ms:30000}")
    void retry() {
        for (Pending p : jdbc.sql("SELECT kind, id, tenant_id FROM pending_integration_work(50)").query(Pending.class).list()) {
            if ("LOGISTICS_EVENT".equals(p.kind())) {
                process(new TenantContext(p.tenantId(), null), p.id());
            }
        }
    }

    // ---- helpers

    private Optional<Creds> creds() {
        record Row(UUID id, String mode, byte[] token, byte[] secret) {}
        return jdbc.sql("SELECT id, mode, sealed_token AS token, sealed_callback_secret AS secret FROM logistics_account WHERE tenant_id = current_tenant() AND provider = 'BORZO' AND status = 'ACTIVE'")
                .query(Row.class).optional().map(r -> new Creds(r.id(), r.mode(), new String(sealer.open(r.token()), StandardCharsets.UTF_8), new String(sealer.open(r.secret()), StandardCharsets.UTF_8)));
    }

    private UUID borzoPartner() {
        return jdbc.sql("SELECT id FROM delivery_partner WHERE tenant_id = current_tenant() AND provider = 'Borzo'").query(UUID.class).optional()
                .orElseGet(() -> jdbc.sql("INSERT INTO delivery_partner (tenant_id, provider, name, is_active) VALUES (current_tenant(), 'Borzo', 'Borzo', true) RETURNING id").query(UUID.class).single());
    }

    private String callback(String publicId) {
        return origin + "/api/v1/webhooks/borzo/" + publicId;
    }

    private static String join(String... parts) {
        return String.join(", ", java.util.Arrays.stream(parts).filter(Objects::nonNull).map(String::strip).filter(s -> !s.isEmpty()).toList());
    }

    private static String safeUrl(String url) {
        return url != null && url.startsWith("https://") && url.length() <= 500 ? url : null;
    }

    private static String sha256(byte[] body) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String randomId() {
        byte[] b = new byte[24];
        RANDOM.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }
}
