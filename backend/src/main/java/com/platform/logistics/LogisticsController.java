package com.platform.logistics;

import com.platform.common.security.Actor;
import com.platform.common.web.ApiResponse;
import com.platform.logistics.LogisticsData.Assign;
import com.platform.logistics.LogisticsData.Delivery;
import com.platform.logistics.LogisticsData.Partner;
import com.platform.logistics.LogisticsData.Zone;
import com.platform.subscription.RequiresFeature;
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
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
class LogisticsController {
    private final Dispatch dispatch;

    LogisticsController(Dispatch dispatch) {
        this.dispatch = dispatch;
    }

    @GetMapping("/delivery-zones")
    @PreAuthorize("hasAuthority('delivery.manage')")
    @RequiresFeature("delivery.own")
    ApiResponse<List<Zone>> zones(@RequestParam(required = false) UUID branchId) {
        return ApiResponse.ok("OK", dispatch.zones(Actor.current(), branchId));
    }

    @PostMapping("/delivery-zones")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('delivery.manage')")
    @RequiresFeature("delivery.own")
    ApiResponse<Zone> addZone(@Valid @RequestBody Zone body) {
        return ApiResponse.ok("Zone added", dispatch.saveZone(Actor.current(), null, body));
    }

    @PutMapping("/delivery-zones/{id}")
    @PreAuthorize("hasAuthority('delivery.manage')")
    @RequiresFeature("delivery.own")
    ApiResponse<Zone> changeZone(@PathVariable UUID id, @Valid @RequestBody Zone body) {
        return ApiResponse.ok("Saved", dispatch.saveZone(Actor.current(), id, body));
    }

    @GetMapping("/delivery-partners")
    @PreAuthorize("hasAuthority('delivery.manage')")
    @RequiresFeature("delivery.own")
    ApiResponse<List<Partner>> partners() {
        return ApiResponse.ok("OK", dispatch.partners(Actor.current()));
    }

    @PostMapping("/delivery-partners")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('delivery.manage')")
    @RequiresFeature("delivery.own")
    ApiResponse<Partner> addPartner(@Valid @RequestBody Partner body) {
        return ApiResponse.ok("Partner added", dispatch.savePartner(Actor.current(), null, body));
    }

    @PutMapping("/delivery-partners/{id}")
    @PreAuthorize("hasAuthority('delivery.manage')")
    @RequiresFeature("delivery.own")
    ApiResponse<Partner> changePartner(@PathVariable UUID id, @Valid @RequestBody Partner body) {
        return ApiResponse.ok("Saved", dispatch.savePartner(Actor.current(), id, body));
    }

    @GetMapping("/deliveries")
    @PreAuthorize("hasAuthority('delivery.manage')")
    @RequiresFeature(value = "delivery.own", finishesOpenWork = true)
    ApiResponse<List<Delivery>> open(@RequestParam(required = false) UUID branchId) {
        return ApiResponse.ok("OK", dispatch.open(Actor.current(), branchId));
    }

    @PutMapping("/orders/{id}/delivery")
    @PreAuthorize("hasAuthority('delivery.manage')")
    @RequiresFeature(value = "delivery.own", finishesOpenWork = true)
    ApiResponse<Delivery> assign(@PathVariable UUID id, @Valid @RequestBody Assign body) {
        return ApiResponse.ok("Assigned", dispatch.assign(Actor.current(), id, body.partnerId()));
    }

    @GetMapping("/deliveries/mine")
    @PreAuthorize("hasAuthority('delivery.perform')")
    @RequiresFeature(value = "delivery.own", finishesOpenWork = true)
    ApiResponse<List<Delivery>> mine() {
        return ApiResponse.ok("OK", dispatch.mine(Actor.current()));
    }
}
