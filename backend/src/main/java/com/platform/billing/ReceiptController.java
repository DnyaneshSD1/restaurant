package com.platform.billing;

import com.platform.billing.BillData.Bill;
import com.platform.common.database.TenantContext;
import com.platform.common.database.TenantTransactions;
import com.platform.common.security.Actor;
import com.platform.common.web.ApiException;
import com.platform.common.web.ApiResponse;
import com.platform.common.web.Cursor;
import com.platform.subscription.RequiresFeature;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import com.platform.subscription.Entitlements;

/** Receipts sit apart from the till's controller: a guest has no restaurant plan to check, so the plan is checked for staff only. */
@RestController
@RequestMapping("/api/v1")
class ReceiptController {
    private final Bills bills;
    private final TenantTransactions transactions;
    private final JdbcClient jdbc;
    private final Entitlements entitlements;

    ReceiptController(Bills bills, TenantTransactions transactions, JdbcClient jdbc, Entitlements entitlements) {
        this.bills = bills;
        this.transactions = transactions;
        this.jdbc = jdbc;
        this.entitlements = entitlements;
    }

    /** For the till, and for a guest whose own order is on the bill. */
    @GetMapping("/bills/{id}/receipt.pdf")
    ResponseEntity<byte[]> receipt(@PathVariable UUID id) {
        Actor actor = Actor.current();
        Bills.Receipt r;
        if (actor.kind() == Actor.Kind.CUSTOMER) {
            UUID tenant = transactions.in(actor.self(), () -> jdbc.sql("SELECT tenant_id FROM resolve_my_bill(?)").param(id).query(UUID.class).optional()).orElseThrow(ApiException::notFound);
            Actor reader = new Actor(actor.userId(), actor.sessionId(), Actor.Kind.STAFF, tenant, null, null, null, java.util.Set.of(), true, java.util.Set.of());
            r = transactions.in(new TenantContext(tenant, actor.userId()), () -> bills.receipt(reader, id));
        } else {
            if (!actor.can("bill.view")) {
                throw new AccessDeniedException("Needs bill.view");
            }
            entitlements.require(actor.tenant(), "billing.basic", false);
            r = transactions.in(actor.tenant(), () -> bills.receipt(actor, id));
        }
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"" + (r.number() == null ? "bill" : r.number()) + ".pdf\"").body(Receipts.pdf(r));
    }

}
