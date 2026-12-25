package com.platform.subscription;

import com.platform.common.security.Actor;
import com.platform.common.web.ApiResponse;
import com.platform.common.web.Cursor;
import com.platform.subscription.SubscriptionData.Change;
import com.platform.subscription.SubscriptionData.Checkout;
import com.platform.subscription.SubscriptionData.Invoice;
import com.platform.subscription.SubscriptionData.Quote;
import com.platform.subscription.SubscriptionData.View;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The owner's view of the subscription. None of this needs a feature: an expired restaurant must still be able to pay.
 */
@RestController
@RequestMapping("/api/v1")
@EnableConfigurationProperties(SellerProperties.class)
class SubscriptionController {
    private final PlatformBilling billing;

    SubscriptionController(PlatformBilling billing) {
        this.billing = billing;
    }

    @GetMapping("/plans")
    ApiResponse<List<SubscriptionData.Plan>> plans() {
        return ApiResponse.ok("OK", billing.plans());
    }

    @GetMapping("/subscription")
    @PreAuthorize("hasAuthority('subscription.manage')")
    ApiResponse<View> get() {
        return ApiResponse.ok("OK", billing.view(Actor.current().tenantId()));
    }

    @PostMapping("/subscription/quote")
    @PreAuthorize("hasAuthority('subscription.manage')")
    ApiResponse<Quote> quote(@Valid @RequestBody Change body) {
        return ApiResponse.ok("OK", billing.quote(Actor.current().tenantId(), body));
    }

    /** Repeating it is safe: an upgrade replaces its own open quote, and the rest only sets what the next term will be. */
    @PostMapping("/subscription/change")
    @PreAuthorize("hasAuthority('subscription.manage')")
    ApiResponse<View> change(@RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody Change body) {
        Actor a = Actor.current();
        return ApiResponse.ok("Subscription updated", billing.change(a.tenantId(), a.userId(), body));
    }

    @PostMapping("/subscription/checkout")
    @PreAuthorize("hasAuthority('subscription.manage')")
    ApiResponse<Checkout> checkout(@RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody SubscriptionData.CheckoutStart body) {
        return ApiResponse.ok("Pay in the window that opens", billing.checkout(Actor.current().tenantId(), body.invoiceId()));
    }

    @PostMapping("/subscription/checkout/verify")
    @PreAuthorize("hasAuthority('subscription.manage')")
    ApiResponse<View> verify(@Valid @RequestBody SubscriptionData.CheckoutResult body) {
        return ApiResponse.ok("Payment received", billing.verify(Actor.current().tenantId(), body.providerOrderId(), body.providerPaymentId(), body.signature()));
    }

    @GetMapping("/subscription/invoices")
    @PreAuthorize("hasAuthority('subscription.manage')")
    ApiResponse<List<Invoice>> invoices(@RequestParam(required = false) String cursor, @RequestParam(required = false) Integer limit) {
        int size = Cursor.limit(limit);
        Cursor before = Cursor.parse(cursor, Cursor.NEWEST);
        return Cursor.page(billing.invoices(Actor.current().tenantId(), before.at(), before.id(), size), size, i -> new Cursor(i.issuedAt(), i.id()));
    }

    @GetMapping("/subscription/invoices/{id}/invoice.pdf")
    @PreAuthorize("hasAuthority('subscription.manage')")
    ResponseEntity<byte[]> pdf(@PathVariable UUID id) {
        return pdfResponse(billing.paper(Actor.current().tenantId(), id));
    }

    static ResponseEntity<byte[]> pdfResponse(PlatformBilling.Paper p) {
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF).header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"" + p.number() + ".pdf\"")
                .body(InvoicePdf.pdf(p));
    }

    /** Razorpay calls this for the platform's own account. The raw body is kept, because the signature covers it byte for byte. */
    @PostMapping(value = "/webhooks/platform/razorpay", consumes = MediaType.ALL_VALUE)
    ApiResponse<Void> webhook(@RequestBody String body, @RequestHeader(value = "X-Razorpay-Signature", required = false) String signature,
                              @RequestHeader(value = "X-Razorpay-Event-Id", required = false) String eventId) {
        billing.webhook(body, signature, eventId);
        return ApiResponse.ok("OK", null);
    }
}
