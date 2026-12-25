package com.platform.order;

import com.platform.common.security.Actor;
import com.platform.common.web.ApiResponse;
import com.platform.order.OrderData.LineInput;
import com.platform.order.OrderData.Order;
import com.platform.subscription.Entitlements;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Orders taken on a delivery app's tablet, typed in so the kitchen, stock and reports see them. Works on every plan. */
@RestController
class PartnerOrderController {
    private static final Map<String, String> RIDERS = Map.of("ZOMATO", "Zomato rider", "SWIGGY", "Swiggy rider");

    record Input(@NotNull UUID branchId, @NotNull @Pattern(regexp = "ZOMATO|SWIGGY|OTHER_PARTNER", message = "Choose the app") String provider,
                 @Size(max = 40, message = "Keep the app's name under 40 characters") String platformName,
                 @NotBlank(message = "Enter the app's order ID") @Size(max = 64, message = "The order ID is too long") String externalRef,
                 @Size(max = 500, message = "Keep notes under 500 characters") String notes,
                 @NotNull @Size(min = 1, max = 60, message = "Add at least one item") List<@Valid @NotNull LineInput> lines) {}

    private final Orders orders;
    private final Entitlements entitlements;

    PartnerOrderController(Orders orders, Entitlements entitlements) {
        this.orders = orders;
        this.entitlements = entitlements;
    }

    @PostMapping("/api/v1/partner-orders")
    @PreAuthorize("hasAuthority('order.create')")
    ResponseEntity<ApiResponse<Order>> record(@Valid @RequestBody Input in) {
        Actor actor = Actor.current();
        actor.requireBranch(in.branchId());
        entitlements.require(actor.tenant(), "orders.core", true);
        if ("OTHER_PARTNER".equals(in.provider()) && (in.platformName() == null || in.platformName().isBlank())) {
            throw com.platform.common.web.ApiException.field("platformName", "Name the app, such as magicpin.");
        }
        String rider = RIDERS.getOrDefault(in.provider(), in.platformName() == null ? null : in.platformName().strip() + " rider");
        Orders.Recorded r = orders.recordPartner(actor.tenant(), orders.memberOf(actor), new Orders.PartnerInput(in.branchId(), in.provider(), in.externalRef(), rider, in.notes(), in.lines()));
        return ResponseEntity.status(r.created() ? HttpStatus.CREATED : HttpStatus.OK).body(ApiResponse.ok(r.created() ? "Order sent to the kitchen" : "This order was already typed in", orders.view(actor, r.id())));
    }
}
