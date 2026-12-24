package com.platform.supplier;

import com.platform.common.security.Actor;
import com.platform.common.web.ApiResponse;
import com.platform.common.web.Cursor;
import com.platform.subscription.RequiresFeature;
import com.platform.supplier.SupplierData.PurchaseOrder;
import com.platform.supplier.SupplierData.Reason;
import com.platform.supplier.SupplierData.Receipt;
import com.platform.supplier.SupplierData.Supplier;
import com.platform.supplier.SupplierData.Version;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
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

@RestController
@RequestMapping("/api/v1")
@PreAuthorize("hasAuthority('purchase.manage')")
@RequiresFeature("inventory.purchasing")
class SupplierController {
    private final Purchasing purchasing;

    SupplierController(Purchasing purchasing) {
        this.purchasing = purchasing;
    }

    @GetMapping("/suppliers")
    ApiResponse<List<Supplier>> suppliers() {
        return ApiResponse.page("OK", purchasing.suppliers(Actor.current()), null);
    }

    @PostMapping("/suppliers")
    @ResponseStatus(HttpStatus.CREATED)
    ApiResponse<Supplier> addSupplier(@Valid @RequestBody Supplier body) {
        return ApiResponse.ok("Supplier added", purchasing.saveSupplier(Actor.current(), null, body));
    }

    @PutMapping("/suppliers/{id}")
    ApiResponse<Supplier> changeSupplier(@PathVariable UUID id, @Valid @RequestBody Supplier body) {
        return ApiResponse.ok("Saved", purchasing.saveSupplier(Actor.current(), id, body));
    }

    @GetMapping("/purchase-orders")
    ApiResponse<List<PurchaseOrder>> orders(@RequestParam(required = false) UUID branchId, @RequestParam(required = false) String status,
                                            @RequestParam(required = false) String cursor, @RequestParam(required = false) Integer limit) {
        int n = Cursor.limit(limit);
        return Cursor.page(purchasing.page(Actor.current(), branchId, status, Cursor.parse(cursor, Cursor.NEWEST), n), n, p -> new Cursor(p.createdAt(), p.id()));
    }

    @PostMapping("/purchase-orders")
    @ResponseStatus(HttpStatus.CREATED)
    ApiResponse<PurchaseOrder> create(@Valid @RequestBody PurchaseOrder body) {
        return ApiResponse.ok("Draft saved", purchasing.create(Actor.current(), body));
    }

    @GetMapping("/purchase-orders/{id}")
    ApiResponse<PurchaseOrder> one(@PathVariable UUID id) {
        return ApiResponse.ok("OK", purchasing.get(Actor.current(), id));
    }

    @PutMapping("/purchase-orders/{id}")
    ApiResponse<PurchaseOrder> change(@PathVariable UUID id, @Valid @RequestBody PurchaseOrder body) {
        return ApiResponse.ok("Draft saved", purchasing.update(Actor.current(), id, body));
    }

    @PostMapping("/purchase-orders/{id}/send")
    ApiResponse<PurchaseOrder> send(@PathVariable UUID id, @Valid @RequestBody Version body) {
        return ApiResponse.ok("Marked as sent", purchasing.send(Actor.current(), id, body.version()));
    }

    @PostMapping("/purchase-orders/{id}/close")
    @RequiresFeature(value = "inventory.purchasing", finishesOpenWork = true)
    ApiResponse<PurchaseOrder> close(@PathVariable UUID id, @Valid @RequestBody Version body) {
        return ApiResponse.ok("Order closed", purchasing.close(Actor.current(), id, body.version()));
    }

    @PostMapping("/purchase-orders/{id}/cancel")
    @RequiresFeature(value = "inventory.purchasing", finishesOpenWork = true)
    ApiResponse<PurchaseOrder> cancel(@PathVariable UUID id, @Valid @RequestBody Reason body) {
        return ApiResponse.ok("Order cancelled", purchasing.cancel(Actor.current(), id, body.version(), body.reason()));
    }

    @PostMapping("/purchase-orders/{id}/receipts")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresFeature(value = "inventory.purchasing", finishesOpenWork = true)
    ApiResponse<Receipt> receive(@PathVariable UUID id, @RequestHeader("Idempotency-Key") String key, @Valid @RequestBody Receipt body) {
        return ApiResponse.ok("Goods received into stock", purchasing.receive(Actor.current(), id, key, body));
    }
}
