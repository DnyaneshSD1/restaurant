package com.platform.superadmin;

import com.platform.common.security.Actor;
import com.platform.common.web.ApiResponse;
import com.platform.common.web.Cursor;
import com.platform.subscription.PlatformBilling;
import com.platform.subscription.SubscriptionData;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Plans, offers, invoices and subscriptions, for Super Admin. Every change is audited with who made it and why. */
@RestController
@RequestMapping("/api/v1/admin")
class BillingController {
    private final PlatformBilling billing;

    BillingController(PlatformBilling billing) {
        this.billing = billing;
    }

    @GetMapping("/invoices")
    ApiResponse<List<SubscriptionData.Invoice>> invoices(@RequestParam(required = false) String status, @RequestParam(required = false) UUID restaurantId,
                                                         @RequestParam(required = false) String cursor, @RequestParam(required = false) Integer limit) {
        if (status != null && !List.of("OPEN", "PAID", "VOID").contains(status)) {
            throw com.platform.common.web.ApiException.field("status", "Choose OPEN, PAID or VOID.");
        }
        int size = Cursor.limit(limit);
        Cursor before = Cursor.parse(cursor, Cursor.NEWEST);
        return Cursor.page(billing.allInvoices(status, restaurantId, before.at(), before.id(), size), size, i -> new Cursor(i.issuedAt(), i.id()));
    }

    @PostMapping("/invoices/{id}/payments")
    ApiResponse<SubscriptionData.Invoice> paid(@PathVariable UUID id, @Valid @RequestBody SubscriptionData.Paid body) {
        return ApiResponse.ok("Recorded as paid", billing.recordPaid(id, body.note().strip(), Actor.current().userId()));
    }

    @PostMapping("/invoices/{id}/void")
    ApiResponse<SubscriptionData.Invoice> voidInvoice(@PathVariable UUID id, @Valid @RequestBody SubscriptionData.VoidInput body) {
        return ApiResponse.ok("Invoice voided", billing.voidInvoice(id, body.reason(), Actor.current().userId()));
    }

    @GetMapping("/invoices/{id}/invoice.pdf")
    ResponseEntity<byte[]> pdf(@PathVariable UUID id) {
        PlatformBilling.Document d = billing.document(null, id);
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF).header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"" + d.number() + ".pdf\"").body(d.pdf());
    }

    @PutMapping("/plans/{code}")
    ApiResponse<SubscriptionData.Plan> plan(@PathVariable String code, @Valid @RequestBody SubscriptionData.PlanUpdate body) {
        return ApiResponse.ok("Plan saved", billing.updatePlan(code, body, Actor.current().userId()));
    }

    @GetMapping("/promotions")
    ApiResponse<List<SubscriptionData.Promotion>> promotions() {
        return ApiResponse.ok("OK", billing.promotions());
    }

    @PostMapping("/promotions")
    @ResponseStatus(HttpStatus.CREATED)
    ApiResponse<SubscriptionData.Promotion> promote(@Valid @RequestBody SubscriptionData.Promotion body) {
        return ApiResponse.ok("Offer created", billing.createPromotion(body, Actor.current().userId()));
    }

    @GetMapping("/restaurants/{id}/subscription")
    ApiResponse<SubscriptionData.View> subscription(@PathVariable UUID id) {
        return ApiResponse.ok("OK", billing.view(id));
    }

    @PutMapping("/restaurants/{id}/subscription")
    ApiResponse<SubscriptionData.View> override(@PathVariable UUID id, @Valid @RequestBody SubscriptionData.Override body) {
        return ApiResponse.ok("Subscription changed", billing.override(id, body, Actor.current().userId()));
    }
}
