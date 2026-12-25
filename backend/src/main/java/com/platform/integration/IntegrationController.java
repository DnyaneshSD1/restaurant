package com.platform.integration;

import com.platform.common.security.Actor;
import com.platform.subscription.RequiresFeature;
import com.platform.common.web.ApiResponse;
import com.platform.common.web.Cursor;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
class IntegrationController {
    record ConnectionInput(@NotNull UUID branchId, @NotNull @Pattern(regexp = "ZOMATO|SWIGGY|MIDDLEWARE", message = "Choose the app") String provider,
                           @NotBlank(message = "Enter the restaurant's ID on the app") @Size(max = 64, message = "The ID is too long") String outletRef) {}

    record MappingInput(@NotBlank(message = "Enter the app's item ID") @Size(max = 64) String externalItemRef, @NotNull(message = "Choose a dish") UUID menuItemId, UUID variantId) {}

    private final Integrations integrations;
    private final PlatformEvents events;

    IntegrationController(Integrations integrations, PlatformEvents events) {
        this.integrations = integrations;
        this.events = events;
    }

    @GetMapping("/integrations")
    @PreAuthorize("hasAuthority('integration.manage')")
    @RequiresFeature("integrations.delivery")
    ApiResponse<List<Integrations.ConnectionView>> list() {
        return ApiResponse.ok("OK", integrations.list(Actor.current()));
    }

    @PostMapping("/integrations")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('integration.manage')")
    @RequiresFeature("integrations.delivery")
    ApiResponse<Integrations.ConnectionView> request(@Valid @RequestBody ConnectionInput in) {
        return ApiResponse.ok("Connection requested", integrations.request(Actor.current(), in.branchId(), in.provider(), in.outletRef()));
    }

    @DeleteMapping("/integrations/{id}")
    @PreAuthorize("hasAuthority('integration.manage')")
    @RequiresFeature(value = "integrations.delivery", finishesOpenWork = true)
    ApiResponse<Void> delete(@PathVariable UUID id) {
        integrations.delete(Actor.current(), id);
        return ApiResponse.ok("Connection removed", null);
    }

    @GetMapping("/integrations/{id}/items")
    @PreAuthorize("hasAuthority('integration.manage')")
    @RequiresFeature("integrations.delivery")
    ApiResponse<List<Integrations.Mapping>> items(@PathVariable UUID id) {
        return ApiResponse.ok("OK", integrations.mappings(Actor.current(), id));
    }

    @PutMapping("/integrations/{id}/items")
    @PreAuthorize("hasAuthority('integration.manage')")
    @RequiresFeature("integrations.delivery")
    ApiResponse<List<Integrations.Mapping>> replace(@PathVariable UUID id, @RequestBody @Size(max = 2000) List<@Valid @NotNull MappingInput> in) {
        return ApiResponse.ok("Items matched", integrations.replace(Actor.current(), id, in.stream().map(m -> new Integrations.Mapping(m.externalItemRef(), m.menuItemId(), m.variantId(), null)).toList()));
    }

    @GetMapping("/integrations/{id}/log")
    @PreAuthorize("hasAuthority('integration.manage')")
    @RequiresFeature(value = "integrations.delivery", finishesOpenWork = true)
    ApiResponse<List<Integrations.Entry>> log(@PathVariable UUID id, @RequestParam(required = false) String cursor, @RequestParam(required = false) Integer limit) {
        int size = Cursor.limit(limit);
        Cursor before = Cursor.parse(cursor, Cursor.NEWEST);
        return Cursor.page(integrations.log(Actor.current(), id, before.at(), before.id(), size), size, e -> new Cursor(e.at(), e.id()));
    }

    /** Public: the app's adapter checks the signature. 404 while the app has no adapter or the connection is not active. */
    @PostMapping("/webhooks/delivery/{publicId}")
    ApiResponse<Void> webhook(@PathVariable String publicId, @RequestBody byte[] body, HttpServletRequest request) {
        Map<String, String> headers = new LinkedHashMap<>();
        for (String name : Collections.list(request.getHeaderNames())) {
            headers.put(name.toLowerCase(), request.getHeader(name));
        }
        events.receive(publicId, body, headers);
        return ApiResponse.ok("Received", null);
    }
}
