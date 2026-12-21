package com.platform.restaurant;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.platform.common.audit.AuditLog;
import com.platform.common.audit.AuditLog.By;
import com.platform.common.database.TenantTransactions;
import com.platform.common.security.Actor;
import com.platform.common.storage.Pictures;
import com.platform.common.web.ApiException;
import com.platform.common.web.ErrorCode;
import com.platform.subscription.Subscriptions;
import java.sql.Array;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class Restaurants {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Profile(UUID id, String slug, String name, List<String> cuisines, String logoUrl, String coverUrl, String status) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Branch(UUID id, String name, Branches.Address address, UUID taxRegistrationId, String fssaiLicence, String timezone, String stockConsumeOn, String status, List<Branches.Hours> hours) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record TaxRegistration(UUID id, String legalName, String gstin, String stateCode, String scheme) {}

    private final JdbcClient jdbc;
    private final TenantTransactions transactions;
    private final Pictures pictures;
    private final Subscriptions subscriptions;
    private final AuditLog audit;

    Restaurants(JdbcClient jdbc, TenantTransactions transactions, Pictures pictures, Subscriptions subscriptions, AuditLog audit) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.pictures = pictures;
        this.subscriptions = subscriptions;
        this.audit = audit;
    }

    /** For other modules, inside their tenant transaction. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Profile profile(UUID tenantId) {
        return jdbc.sql("SELECT id, slug, name, cuisines, logo_key, cover_key, status FROM tenant WHERE id = ?").param(tenantId)
                .query((r, n) -> new Profile(r.getObject(1, UUID.class), r.getString(2), r.getString(3), strings(r.getArray(4)), pictures.url(r.getString(5)), pictures.url(r.getString(6)), r.getString(7))).single();
    }

    Profile get(Actor actor) {
        return transactions.in(actor.tenant(), () -> profile(actor.tenantId()));
    }

    Profile update(Actor actor, String name, List<String> cuisines, UUID logo, UUID cover) {
        return transactions.in(actor.tenant(), () -> {
            Profile before = profile(actor.tenantId());
            jdbc.sql("""
                    UPDATE tenant SET name = coalesce(:name, name), cuisines = coalesce(:cuisines::text[], cuisines),
                           logo_key = coalesce(:logo, logo_key), cover_key = coalesce(:cover, cover_key) WHERE id = :id""")
                    .param("name", name).param("cuisines", cuisines == null ? null : cuisines.toArray(String[]::new))
                    .param("logo", logo == null ? null : pictures.key(jdbc, "logoUploadId", logo)).param("cover", cover == null ? null : pictures.key(jdbc, "coverUploadId", cover))
                    .param("id", actor.tenantId()).update();
            Profile after = profile(actor.tenantId());
            record(actor, "Edited the restaurant profile", "tenant", actor.tenantId(), Map.of("name", before.name()), Map.of("name", after.name()));
            return after;
        });
    }

    List<Branch> branches(Actor actor) {
        return transactions.in(actor.tenant(), () -> load(actor, null));
    }

    private List<Branch> load(Actor actor, UUID only) {
        Map<UUID, List<Branches.Hours>> hours = jdbc.sql("SELECT branch_id, weekday, to_char(opens, 'HH24:MI'), to_char(closes, 'HH24:MI') FROM operating_hours ORDER BY weekday, opens")
                .query((r, n) -> Map.entry(r.getObject(1, UUID.class), new Branches.Hours(r.getInt(2), r.getString(3), r.getString(4)))).list().stream()
                .collect(Collectors.groupingBy(Map.Entry::getKey, Collectors.mapping(Map.Entry::getValue, Collectors.toList())));
        return jdbc.sql("""
                SELECT id, name, line1, line2, city, state_code, pin_code, latitude, longitude, tax_registration_id, fssai_licence, timezone, stock_consume_on, status
                  FROM branch WHERE (:all OR id = ANY(:mine::uuid[])) AND (:only::uuid IS NULL OR id = :only::uuid) ORDER BY (status = 'CLOSED'), name""")
                .param("all", actor.allBranches()).param("mine", actor.branchIds().stream().map(UUID::toString).toArray(String[]::new)).param("only", only)
                .query((r, n) -> {
                    UUID id = r.getObject(1, UUID.class);
                    return new Branch(id, r.getString(2), new Branches.Address(r.getString(3), r.getString(4), r.getString(5), r.getString(6), r.getString(7), r.getBigDecimal(8), r.getBigDecimal(9)),
                            r.getObject(10, UUID.class), r.getString(11), r.getString(12), r.getString(13), r.getString(14), hours.getOrDefault(id, List.of()));
                }).list();
    }

    Branch saveBranch(Actor actor, UUID id, Branches.Input b) {
        return transactions.in(actor.tenant(), () -> {
            UUID branchId = id == null ? UUID.randomUUID() : id;
            String before = null;
            if (id != null) {
                before = jdbc.sql("SELECT status FROM branch WHERE id = ? FOR UPDATE").param(id).query(String.class).optional().orElseThrow(ApiException::notFound);
                if ("CLOSED".equals(before) && !"CLOSED".equals(b.status())) {
                    throw new ApiException(ErrorCode.ILLEGAL_TRANSITION, "A closed branch stays closed. Add a new one instead.");
                }
            }
            String status = b.status() == null ? (before == null ? "DRAFT" : before) : b.status();
            checkTax(b, status);
            if (id == null) {
                jdbc.sql("INSERT INTO branch (tenant_id, id, name, line1, city, state_code, pin_code) VALUES (?, ?, ?, ?, ?, ?, ?)").param(actor.tenantId()).param(branchId).param(b.name().strip())
                        .param(b.address().line1()).param(b.address().city()).param(b.address().stateCode()).param(b.address().pinCode()).update();
            }
            jdbc.sql("""
                    UPDATE branch SET name = :name, line1 = :line1, line2 = :line2, city = :city, state_code = :state, pin_code = :pin, latitude = :lat::numeric, longitude = :lng::numeric,
                           tax_registration_id = :tax::uuid, fssai_licence = :fssai, stock_consume_on = coalesce(:consume, stock_consume_on), status = :status WHERE id = :id""")
                    .param("name", b.name().strip()).param("line1", b.address().line1()).param("line2", b.address().line2()).param("city", b.address().city()).param("state", b.address().stateCode())
                    .param("pin", b.address().pinCode()).param("lat", b.address().latitude()).param("lng", b.address().longitude()).param("tax", b.taxRegistrationId()).param("fssai", b.fssaiLicence())
                    .param("consume", b.stockConsumeOn()).param("status", status).param("id", branchId).update();
            if (b.hours() != null) {
                jdbc.sql("DELETE FROM operating_hours WHERE branch_id = ?").param(branchId).update();
                b.hours().forEach(h -> jdbc.sql("INSERT INTO operating_hours (tenant_id, branch_id, weekday, opens, closes) VALUES (?, ?, ?, ?::time, ?::time)")
                        .param(actor.tenantId()).param(branchId).param(h.weekday()).param(h.opens()).param(h.closes()).update());
            }
            // A paused branch is only resting, so it stays on the bill.
            subscriptions.setBilled(jdbc, actor.tenantId(), branchId, List.of("OPEN", "PAUSED").contains(status));
            record(actor, id == null ? "Added a branch" : "Edited a branch", "branch", branchId, before == null ? null : Map.of("status", before), Map.of("name", b.name(), "status", status));
            return load(actor, branchId).getFirst();
        });
    }

    private void checkTax(Branches.Input b, String status) {
        if (b.taxRegistrationId() == null) {
            if ("OPEN".equals(status)) {
                throw ApiException.field("taxRegistrationId", "Choose how this branch is registered for GST before opening it.");
            }
            return;
        }
        String state = jdbc.sql("SELECT state_code FROM tax_registration WHERE id = ?").param(b.taxRegistrationId()).query(String.class).optional()
                .orElseThrow(() -> ApiException.field("taxRegistrationId", "Choose one of your registrations."));
        if (!state.equals(b.address().stateCode())) {
            throw ApiException.field("taxRegistrationId", "This registration is for another state.");
        }
    }

    List<TaxRegistration> taxRegistrations(Actor actor) {
        return transactions.in(actor.tenant(), () -> jdbc.sql("SELECT id, legal_name, gstin, state_code, scheme FROM tax_registration ORDER BY legal_name, state_code").query(TaxRegistration.class).list());
    }

    TaxRegistration addTaxRegistration(Actor actor, TaxRegistration t) {
        boolean unregistered = "UNREGISTERED".equals(t.scheme());
        if (unregistered == (t.gstin() != null)) {
            throw ApiException.field("gstin", unregistered ? "Leave this empty when not registered." : "Enter the GSTIN.");
        }
        if (t.gstin() != null && !t.gstin().startsWith(t.stateCode())) {
            throw ApiException.field("gstin", "The first two digits must match the state.");
        }
        return transactions.in(actor.tenant(), () -> {
            UUID id = UUID.randomUUID();
            jdbc.sql("INSERT INTO tax_registration (id, tenant_id, legal_name, gstin, state_code, scheme) VALUES (?, ?, ?, ?, ?, ?)").param(id).param(actor.tenantId())
                    .param(t.legalName().strip()).param(t.gstin()).param(t.stateCode()).param(t.scheme()).update();
            Map<String, Object> after = new LinkedHashMap<>(Map.of("state", t.stateCode(), "scheme", t.scheme()));
            after.put("gstin", t.gstin());
            record(actor, "Added a GST registration", "tax_registration", id, null, after);
            return new TaxRegistration(id, t.legalName().strip(), t.gstin(), t.stateCode(), t.scheme());
        });
    }

    Pictures.Stored upload(Actor actor, byte[] bytes) {
        Pictures.Prepared prepared = pictures.prepare(actor.tenantId(), bytes);
        return transactions.in(actor.tenant(), () -> pictures.save(jdbc, actor.tenantId(), actor.userId(), prepared));
    }

    private void record(Actor actor, String action, String entity, UUID id, Map<String, ?> before, Map<String, ?> after) {
        audit.write(jdbc, new AuditLog.Entry(actor.tenantId(), actor.userId(), By.MEMBER, action, entity, id, before, after, null));
    }

    static List<String> strings(Array array) throws SQLException {
        return Arrays.asList((String[]) array.getArray());
    }
}
