package com.platform.subscription;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The platform's own details for subscription invoices, from the environment. Without a GSTIN no GST is charged and
 * the document is an invoice, not a tax invoice. The SAC code is a question for the CA; 997331 is the default.
 */
@ConfigurationProperties("platform.seller")
record SellerProperties(String legalName, String gstin, String stateCode, String address, String sac) {
    SellerProperties {
        legalName = legalName == null || legalName.isBlank() ? "Restaurant Platform" : legalName;
        gstin = gstin == null || gstin.isBlank() ? null : gstin.strip().toUpperCase();
        stateCode = stateCode == null || stateCode.isBlank() ? (gstin != null ? gstin.substring(0, 2) : "29") : stateCode;
        address = address == null ? "" : address;
        sac = sac == null || sac.isBlank() ? "997331" : sac;
    }

    /** 18% when the platform is registered for GST. */
    int gstBps() {
        return gstin == null ? 0 : 1800;
    }
}
