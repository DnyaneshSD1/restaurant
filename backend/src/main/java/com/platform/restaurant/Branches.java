package com.platform.restaurant;

import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class Branches {
    public record Place(String line1, String line2, String city, String stateCode, String pinCode) {}

    /** The first branch, still a draft: opening it, and paying for it, comes with the setup wizard. */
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
