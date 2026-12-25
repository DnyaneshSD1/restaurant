package com.platform.logistics;

import com.platform.common.security.Actor;
import com.platform.common.web.ApiResponse;
import com.platform.subscription.RequiresFeature;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
class RiderController {
    record Connect(@NotBlank(message = "Paste the API token from Borzo") @Size(min = 8, max = 200, message = "That does not look like a Borzo token") String token,
                   @NotBlank(message = "Paste the callback secret key from Borzo") @Size(min = 8, max = 200, message = "That does not look like a callback key") String callbackSecret,
                   @Pattern(regexp = "test|live", message = "Choose test or live") String mode) {}

    private final Riders riders;

    RiderController(Riders riders) {
        this.riders = riders;
    }

    @GetMapping("/logistics/accounts")
    @PreAuthorize("hasAuthority('delivery.manage')")
    @RequiresFeature(value = "delivery.own", finishesOpenWork = true)
    ApiResponse<List<Riders.Account>> accounts() {
        return ApiResponse.ok("OK", riders.accounts(Actor.current()));
    }

    @PutMapping("/logistics/accounts/borzo")
    @PreAuthorize("hasAuthority('delivery.manage')")
    @RequiresFeature("delivery.own")
    ApiResponse<Riders.Account> connect(@Valid @RequestBody Connect in) {
        return ApiResponse.ok("Borzo connected", riders.connect(Actor.current(), in.token(), in.callbackSecret(), in.mode() == null ? "test" : in.mode()));
    }

    @DeleteMapping("/logistics/accounts/borzo")
    @PreAuthorize("hasAuthority('delivery.manage')")
    @RequiresFeature(value = "delivery.own", finishesOpenWork = true)
    ApiResponse<Void> disconnect() {
        riders.disconnect(Actor.current());
        return ApiResponse.ok("Borzo disconnected", null);
    }

    @PostMapping("/deliveries/{orderId}/borzo/quote")
    @PreAuthorize("hasAuthority('delivery.manage')")
    @RequiresFeature("delivery.own")
    ApiResponse<Riders.Quote> quote(@PathVariable UUID orderId) {
        return ApiResponse.ok("OK", new Riders.Quote("BORZO", riders.quote(Actor.current(), orderId), "Motorbike"));
    }

    @PostMapping("/deliveries/{orderId}/borzo")
    @PreAuthorize("hasAuthority('delivery.manage')")
    @RequiresFeature("delivery.own")
    ApiResponse<LogisticsData.Delivery> book(@PathVariable UUID orderId, @RequestHeader("Idempotency-Key") String key) {
        return ApiResponse.ok("Borzo rider booked", riders.book(Actor.current(), orderId, key));
    }

    @DeleteMapping("/deliveries/{orderId}/borzo")
    @PreAuthorize("hasAuthority('delivery.manage')")
    @RequiresFeature(value = "delivery.own", finishesOpenWork = true)
    ApiResponse<LogisticsData.Delivery> cancel(@PathVariable UUID orderId) {
        return ApiResponse.ok("Borzo rider cancelled", riders.cancel(Actor.current(), orderId));
    }

    /** Public: checked against the account's callback key. */
    @PostMapping("/webhooks/borzo/{publicId}")
    ApiResponse<Void> callback(@PathVariable String publicId, @RequestBody byte[] body, @RequestHeader(value = "X-DV-Signature", required = false) String signature) {
        riders.callback(publicId, body, signature);
        return ApiResponse.ok("Received", null);
    }
}
