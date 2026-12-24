package com.platform.restaurant;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.platform.common.web.ApiException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class Branches {
    private static final String TIME = "^([01]\\d|2[0-3]):[0-5]\\d$";

    public record Place(String line1, String line2, String city, String stateCode, String pinCode) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Address(@NotBlank(message = "Enter the street address") @Size(max = 200) String line1, @Size(max = 200) String line2, @NotBlank(message = "Enter the city") @Size(max = 80) String city,
                   @NotNull @Pattern(regexp = "^(0[1-9]|[12][0-9]|3[0-8])$", message = "Choose the state") String stateCode,
                   @NotNull @Pattern(regexp = "^[1-9][0-9]{5}$", message = "Enter a 6-digit PIN code") String pinCode,
                   @DecimalMin("-90") @DecimalMax("90") BigDecimal latitude, @DecimalMin("-180") @DecimalMax("180") BigDecimal longitude) {}

    record Hours(@Min(1) @Max(7) int weekday, @NotNull @Pattern(regexp = TIME) String opens, @NotNull @Pattern(regexp = TIME) String closes) {}

    record Input(@NotBlank(message = "Enter a name") @Size(max = 80) String name, @NotNull @Valid Address address, UUID taxRegistrationId,
                 @Pattern(regexp = "^[0-9]{14}$", message = "Enter the 14-digit FSSAI number") String fssaiLicence, @Pattern(regexp = "ACCEPTED|COMPLETED") String stockConsumeOn,
                 @Pattern(regexp = "DRAFT|OPEN|PAUSED|CLOSED") String status, @Valid @Size(max = 21) List<Hours> hours) {}

    /** What an order needs to know about its branch. */
    public record Trading(UUID id, String name, String status, ZoneId zone, String taxScheme, UUID taxRegistrationId) {
        public void requireOpen() {
            if (!"OPEN".equals(status)) {
                throw ApiException.field("branchId", name + " is not taking orders now.");
            }
        }
    }

    /** Inside the caller's tenant transaction. */
    public Trading trading(JdbcClient jdbc, UUID branchId) {
        return jdbc.sql("SELECT b.id, b.name, b.status, b.timezone, coalesce(t.scheme, 'UNREGISTERED'), b.tax_registration_id FROM branch b LEFT JOIN tax_registration t ON t.tenant_id = b.tenant_id AND t.id = b.tax_registration_id WHERE b.id = ?")
                .param(branchId).query((r, n) -> new Trading(r.getObject(1, UUID.class), r.getString(2), r.getString(3), ZoneId.of(r.getString(4)), r.getString(5), r.getObject(6, UUID.class))).optional().orElseThrow(ApiException::notFound);
    }

    /** Whether stock is taken when the kitchen accepts an order or when it is completed. */
    public String stockConsumeOn(JdbcClient jdbc, UUID branchId) {
        return jdbc.sql("SELECT stock_consume_on FROM branch WHERE id = ?").param(branchId).query(String.class).single();
    }

    /** Branch names by id, for lists that show where something is. */
    public java.util.Map<UUID, String> names(JdbcClient jdbc) {
        java.util.Map<UUID, String> out = new java.util.HashMap<>();
        jdbc.sql("SELECT id, name FROM branch WHERE tenant_id = current_tenant()").query(r -> {
            out.put(r.getObject(1, UUID.class), r.getString(2));
        });
        return out;
    }

    /** Who sells, as an invoice must say. */
    public record Seller(String restaurant, String legalName, String gstin, String scheme, String stateCode, String address, String fssai) {}

    public Seller seller(JdbcClient jdbc, UUID branchId, UUID registrationId) {
        return jdbc.sql("""
                SELECT t.name AS restaurant, r.legal_name, r.gstin, r.scheme, b.state_code, concat_ws(', ', b.line1, b.line2, b.city, b.pin_code) AS address, b.fssai_licence AS fssai
                  FROM branch b JOIN tenant t ON t.id = b.tenant_id JOIN tax_registration r ON r.tenant_id = b.tenant_id AND r.id = ?
                 WHERE b.id = ?""").param(registrationId).param(branchId).query(Seller.class).single();
    }

    /** The first branch, still a draft: opening it, and paying for it, comes with the setup steps in the portal. */
    public void createFirst(JdbcClient jdbc, UUID tenantId, String legalName, Place place, String gstin, String fssaiLicence) {
        UUID registration = UUID.randomUUID();
        jdbc.sql("INSERT INTO tax_registration (id, tenant_id, legal_name, gstin, state_code, scheme) VALUES (?, ?, ?, ?, ?, ?)")
                .param(registration).param(tenantId).param(legalName).param(gstin).param(place.stateCode()).param(gstin == null ? "UNREGISTERED" : "REGULAR").update();
        jdbc.sql("""
                INSERT INTO branch (tenant_id, tax_registration_id, name, line1, line2, city, state_code, pin_code, fssai_licence)
                VALUES (?, ?, 'Main', ?, ?, ?, ?, ?, ?)""")
                .param(tenantId).param(registration).param(place.line1()).param(place.line2()).param(place.city()).param(place.stateCode()).param(place.pinCode()).param(fssaiLicence).update();
    }
}
