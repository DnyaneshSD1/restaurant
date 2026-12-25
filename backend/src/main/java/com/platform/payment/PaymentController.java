package com.platform.payment;

import com.platform.common.security.Actor;
import com.platform.common.web.ApiException;
import com.platform.common.web.ApiResponse;
import com.platform.common.web.Cursor;
import com.platform.payment.PaymentData.Payment;
import com.platform.subscription.RequiresFeature;
import jakarta.validation.Valid;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Payment features start at Elite. Taking a payment and refunding stay open after expiry, so guests at a table can still pay. */
@RestController
@RequestMapping("/api/v1")
class PaymentController {
    private final Payments payments;
    private final Gateways gateways;
    private final Shifts shifts;
    private final Settlements settlements;
    private final Webhooks webhooks;

    PaymentController(Payments payments, Gateways gateways, Shifts shifts, Settlements settlements, Webhooks webhooks) {
        this.payments = payments;
        this.gateways = gateways;
        this.shifts = shifts;
        this.settlements = settlements;
        this.webhooks = webhooks;
    }

    @PostMapping("/bills/{id}/payments")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('payment.collect')")
    @RequiresFeature(value = "payments.online", finishesOpenWork = true)
    ApiResponse<Payment> take(@PathVariable UUID id, @RequestHeader("Idempotency-Key") String key, @Valid @RequestBody PaymentData.Input body) {
        Payment p = payments.take(Actor.current(), id, body, key);
        return ApiResponse.ok("PENDING".equals(p.status()) ? "Payment link ready" : "Payment taken", p);
    }

    @GetMapping("/payments")
    @PreAuthorize("hasAuthority('payment.view')")
    @RequiresFeature("payments.tracking")
    ApiResponse<List<Payment>> list(@RequestParam(required = false) UUID branchId, @RequestParam(required = false) UUID billId, @RequestParam(required = false) String status,
                                    @RequestParam(required = false) String cursor, @RequestParam(required = false) Integer limit) {
        if (status != null && !List.of("PENDING", "CAPTURED", "FAILED").contains(status)) {
            throw ApiException.field("status", "Choose PENDING, CAPTURED or FAILED.");
        }
        int size = Cursor.limit(limit);
        Cursor before = Cursor.parse(cursor, Cursor.NEWEST);
        return Cursor.page(payments.page(Actor.current(), branchId, billId, status, before.at(), before.id(), size), size, p -> new Cursor(p.createdAt(), p.id()));
    }

    @PostMapping("/payments/{id}/cancel")
    @PreAuthorize("hasAuthority('payment.collect')")
    @RequiresFeature(value = "payments.online", finishesOpenWork = true)
    ApiResponse<Payment> cancel(@PathVariable UUID id) {
        return ApiResponse.ok("Payment link cancelled", payments.cancel(Actor.current(), id));
    }

    @PostMapping("/payments/{id}/refunds")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('payment.refund')")
    @RequiresFeature(value = "payments.online", finishesOpenWork = true)
    ApiResponse<PaymentData.Refund> refund(@PathVariable UUID id, @RequestHeader("Idempotency-Key") String key, @Valid @RequestBody PaymentData.RefundInput body) {
        PaymentData.Refund r = payments.refund(Actor.current(), id, body, key);
        return ApiResponse.ok("SETTLED".equals(r.status()) ? "Refunded" : "Refund asked of Razorpay", r);
    }

    @GetMapping("/settlements")
    @PreAuthorize("hasAuthority('payment.view')")
    @RequiresFeature("payments.tracking")
    ApiResponse<List<PaymentData.Settlement>> settlements(@RequestParam(required = false) String cursor, @RequestParam(required = false) Integer limit) {
        allBranches();
        int size = Cursor.limit(limit);
        Cursor before = Cursor.parse(cursor, Cursor.NEWEST);
        return Cursor.page(settlements.page(Actor.current(), before.at(), before.id(), size), size, s -> new Cursor(s.settledOn().atStartOfDay(ZoneOffset.UTC).toInstant(), s.id()));
    }

    @GetMapping("/settlements/{id}")
    @PreAuthorize("hasAuthority('payment.view')")
    @RequiresFeature("payments.tracking")
    ApiResponse<PaymentData.Settlement> settlement(@PathVariable UUID id) {
        allBranches();
        return ApiResponse.ok("OK", settlements.get(Actor.current(), id));
    }

    @PostMapping("/settlements/refresh")
    @PreAuthorize("hasAuthority('payment.view')")
    @RequiresFeature("payments.tracking")
    ApiResponse<PaymentData.Check> refresh() {
        allBranches();
        PaymentData.Check c = settlements.refresh(Actor.current());
        return ApiResponse.ok(c.problems() == 0 ? "Everything matches" : c.problems() + " lines need a look", c);
    }

    @GetMapping("/gateway-account")
    @PreAuthorize("hasAuthority('gateway.manage')")
    @RequiresFeature("payments.online")
    ApiResponse<PaymentData.Gateway> gateway() {
        return ApiResponse.ok("OK", gateways.view(Actor.current()));
    }

    @PutMapping("/gateway-account")
    @PreAuthorize("hasAuthority('gateway.manage')")
    @RequiresFeature("payments.online")
    ApiResponse<PaymentData.Gateway> connect(@Valid @RequestBody PaymentData.Connect body) {
        PaymentData.Gateway g = gateways.connect(Actor.current(), body.authorizationCode(), body.state());
        return ApiResponse.ok("ACTIVE".equals(g.status()) ? "Razorpay account connected" : "Connected, but it needs attention", g);
    }

    @DeleteMapping("/gateway-account")
    @PreAuthorize("hasAuthority('gateway.manage')")
    @RequiresFeature(value = "payments.online", finishesOpenWork = true)
    ApiResponse<PaymentData.Gateway> disconnect() {
        return ApiResponse.ok("Razorpay account disconnected", gateways.disconnect(Actor.current()));
    }

    @GetMapping("/shifts")
    @PreAuthorize("hasAuthority('register.manage')")
    @RequiresFeature("register.shifts")
    ApiResponse<List<PaymentData.Shift>> shifts(@RequestParam(required = false) UUID branchId, @RequestParam(required = false) String cursor, @RequestParam(required = false) Integer limit) {
        int size = Cursor.limit(limit);
        Cursor before = Cursor.parse(cursor, Cursor.NEWEST);
        return Cursor.page(shifts.page(Actor.current(), branchId, before.at(), before.id(), size), size, s -> new Cursor(s.openedAt(), s.id()));
    }

    @PostMapping("/shifts")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('register.manage')")
    @RequiresFeature(value = "register.shifts", finishesOpenWork = true)
    ApiResponse<PaymentData.Shift> open(@Valid @RequestBody PaymentData.ShiftOpen body) {
        return ApiResponse.ok("Register open", shifts.open(Actor.current(), body));
    }

    @PostMapping("/shifts/{id}/close")
    @PreAuthorize("hasAuthority('register.manage')")
    @RequiresFeature(value = "register.shifts", finishesOpenWork = true)
    ApiResponse<PaymentData.Shift> close(@PathVariable UUID id, @Valid @RequestBody PaymentData.ShiftClose body) {
        return ApiResponse.ok("Register closed", shifts.close(Actor.current(), id, body));
    }

    /** Razorpay calls this for one restaurant's account. The raw body is kept, because the signature covers it byte for byte. */
    @PostMapping(value = "/webhooks/razorpay/{publicId}", consumes = MediaType.ALL_VALUE)
    ApiResponse<Void> webhook(@PathVariable String publicId, @RequestBody String body, @RequestHeader(value = "X-Razorpay-Signature", required = false) String signature,
                              @RequestHeader(value = "X-Razorpay-Event-Id", required = false) String eventId) {
        webhooks.receive(publicId, body, signature, eventId);
        return ApiResponse.ok("OK", null);
    }

    /** Settlements cover the whole account, so a manager of one branch would see others' money. */
    private static void allBranches() {
        if (!Actor.current().allBranches()) {
            throw new org.springframework.security.access.AccessDeniedException("Settlements cover every branch");
        }
    }
}
