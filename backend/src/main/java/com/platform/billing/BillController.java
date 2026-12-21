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

/** Guests at a table keep eating after a subscription lapses, so making and settling bills stays open then. */
@RestController
@RequestMapping("/api/v1")
@RequiresFeature("billing.basic")
class BillController {
    private final Bills bills;
    private final TenantTransactions transactions;
    private final JdbcClient jdbc;

    BillController(Bills bills, TenantTransactions transactions, JdbcClient jdbc) {
        this.bills = bills;
        this.transactions = transactions;
        this.jdbc = jdbc;
    }

    @PostMapping("/bills")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('bill.create')")
    @RequiresFeature(value = "billing.basic", finishesOpenWork = true)
    ApiResponse<Bill> create(@RequestHeader("Idempotency-Key") String key, @Valid @RequestBody BillData.Input body) {
        return ApiResponse.ok("Bill ready", bills.create(Actor.current(), key, body.branchId(), body.orderIds()));
    }

    @GetMapping("/bills")
    @PreAuthorize("hasAuthority('bill.view')")
    ApiResponse<List<Bill>> list(@RequestParam(required = false) String cursor, @RequestParam(required = false) Integer limit, @RequestParam(required = false) UUID branchId,
                                 @RequestParam(required = false) String status) {
        if (status != null && !List.of("OPEN", "SETTLED", "CANCELLED").contains(status)) {
            throw ApiException.field("status", "Choose OPEN, SETTLED or CANCELLED.");
        }
        int size = Cursor.limit(limit);
        return Cursor.page(bills.page(Actor.current(), branchId, status, Cursor.parse(cursor, Cursor.NEWEST), size), size, b -> new Cursor(b.createdAt(), b.id()));
    }

    @GetMapping("/bills/{id}")
    @PreAuthorize("hasAuthority('bill.view')")
    ApiResponse<Bill> get(@PathVariable UUID id) {
        return ApiResponse.ok("OK", bills.get(Actor.current(), id));
    }

    @PostMapping("/bills/{id}/discount")
    @PreAuthorize("hasAuthority('bill.discount')")
    @RequiresFeature(value = "billing.basic", finishesOpenWork = true)
    ApiResponse<Bill> discount(@PathVariable UUID id, @Valid @RequestBody BillData.DiscountInput b) {
        return ApiResponse.ok("Discount applied", bills.discount(Actor.current(), id, b.amount(), b.percent(), b.reason(), b.version()));
    }

    @PostMapping("/bills/{id}/split")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('bill.create')")
    @RequiresFeature(value = "billing.split", finishesOpenWork = true)
    ApiResponse<List<Bill>> split(@PathVariable UUID id, @Valid @RequestBody BillData.SplitInput b) {
        return ApiResponse.ok("Bill split", bills.split(Actor.current(), id, b.parts(), b.ways(), b.version()));
    }

    @PostMapping("/bills/{id}/settle")
    @PreAuthorize("hasAuthority('bill.close')")
    @RequiresFeature(value = "billing.basic", finishesOpenWork = true)
    ApiResponse<Bill> settle(@PathVariable UUID id, @Valid @RequestBody BillData.Version b) {
        return ApiResponse.ok("Bill settled", bills.settle(Actor.current(), id, b.version()));
    }

    @PostMapping("/bills/{id}/cancel")
    @PreAuthorize("hasAuthority('bill.cancel')")
    ApiResponse<Bill> cancel(@PathVariable UUID id, @Valid @RequestBody BillData.CancelInput b) {
        return ApiResponse.ok("Bill cancelled", bills.cancel(Actor.current(), id, b.reason(), b.version()));
    }

    @PostMapping("/orders/{id}/bill-request")
    @PreAuthorize("hasAuthority('bill.request')")
    @RequiresFeature(value = "billing.basic", finishesOpenWork = true)
    ApiResponse<Void> request(@PathVariable UUID id) {
        bills.request(Actor.current(), id);
        return ApiResponse.ok("The till has been told", null);
    }

    @GetMapping("/dashboard")
    @PreAuthorize("hasAuthority('report.basic')")
    @RequiresFeature("dashboard.basic")
    ApiResponse<BillData.Dashboard> dashboard(@RequestParam(required = false) UUID branchId) {
        return ApiResponse.ok("OK", bills.dashboard(Actor.current(), branchId));
    }
}
