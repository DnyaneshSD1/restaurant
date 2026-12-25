package com.platform.superadmin;

import com.platform.notification.Templates;

import com.platform.common.audit.AuditReader;
import com.platform.common.security.Actor;
import com.platform.common.web.ApiResponse;
import com.platform.common.web.Cursor;
import com.platform.subscription.Entitlements;
import com.platform.tenant.Tenants;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/** SecurityConfig lets only Super Admin reach /admin. */
@RestController
@RequestMapping("/api/v1/admin")
class PlatformController {
    record StatusChange(@NotNull @Pattern(regexp = "ACTIVE|SUSPENDED|CLOSED") String status, @NotBlank @Size(min = 3, max = 500, message = "Give a reason") String reason) {}

    record AccessGrant(@NotNull UUID tenantId, @NotBlank @Size(min = 10, max = 500, message = "Explain why, in at least 10 characters") String reason) {}

    record AccessGranted(Instant expiresAt) {}

    record OverrideInput(@NotBlank String feature, @NotNull Boolean granted, @Positive Integer monthlyLimit, @NotBlank @Size(min = 3, max = 500, message = "Give a reason") String reason, Instant expiresAt) {}

    record FlagInput(@NotNull Boolean enabled, @NotNull @Min(0) @Max(100) Integer rolloutPercent) {}

    record TemplateInput(@NotNull @Pattern(regexp = "IN_APP|PUSH|EMAIL|SMS") String channel, @Size(max = 150) String subject, @NotBlank @Size(max = 2000) String body) {}

    record TicketStatus(@NotNull @Pattern(regexp = "OPEN|WAITING|RESOLVED") String status) {}

    record SettingInput(@NotNull JsonNode value) {}

    private final Platform platform;

    PlatformController(Platform platform) {
        this.platform = platform;
    }

    @GetMapping("/overview")
    ApiResponse<Platform.Overview> overview() {
        return ApiResponse.ok("OK", platform.overview());
    }

    @GetMapping("/integrations")
    ApiResponse<Platform.Integrations> integrations() {
        return ApiResponse.ok("OK", platform.integrations());
    }

    @GetMapping("/restaurants")
    ApiResponse<List<Platform.Restaurant>> restaurants(@RequestParam(required = false) String cursor, @RequestParam(required = false) Integer limit) {
        return platform.restaurants(Cursor.parse(cursor, Cursor.NEWEST), Cursor.limit(limit));
    }

    @PostMapping("/restaurants/{id}/status")
    ApiResponse<Platform.Restaurant> status(@PathVariable UUID id, @Valid @RequestBody StatusChange body) {
        return ApiResponse.ok("Saved", platform.setStatus(id, Tenants.Status.valueOf(body.status()), body.reason().strip(), Actor.current().userId()));
    }

    @GetMapping("/restaurants/{id}/entitlements")
    ApiResponse<Entitlements.All> entitlements(@PathVariable UUID id) {
        return ApiResponse.ok("OK", platform.entitlements(id));
    }

    @PutMapping("/restaurants/{id}/entitlements")
    ApiResponse<Entitlements.All> override(@PathVariable UUID id, @Valid @RequestBody OverrideInput b) {
        return ApiResponse.ok("Saved", platform.override(id, new Platform.Override(b.feature(), b.granted(), b.monthlyLimit(), b.reason().strip(), b.expiresAt()), Actor.current().userId()));
    }

    @PostMapping("/access-grants")
    @ResponseStatus(HttpStatus.OK)
    ApiResponse<AccessGranted> open(@Valid @RequestBody AccessGrant body) {
        return ApiResponse.ok("Open", new AccessGranted(platform.openRestaurant(body.tenantId(), body.reason().strip(), Actor.current().userId())));
    }

    @GetMapping("/audit-log")
    ApiResponse<List<AuditReader.Row>> audit(@RequestParam(required = false) String cursor, @RequestParam(required = false) Integer limit) {
        return platform.audit(cursor, Cursor.limit(limit));
    }

    @GetMapping("/support-tickets")
    ApiResponse<List<Platform.Ticket>> tickets(@RequestParam(required = false) String cursor, @RequestParam(required = false) Integer limit) {
        return platform.tickets(Cursor.parse(cursor, Cursor.NEWEST), Cursor.limit(limit));
    }

    @PostMapping("/support-tickets/{id}/status")
    ApiResponse<Platform.Ticket> ticketStatus(@PathVariable UUID id, @Valid @RequestBody TicketStatus body) {
        return ApiResponse.ok("Saved", platform.setTicketStatus(id, body.status(), Actor.current().userId()));
    }

    @GetMapping("/templates")
    ApiResponse<List<Templates.Template>> templates() {
        return ApiResponse.ok("OK", platform.templates());
    }

    @PutMapping("/templates/{code}")
    ApiResponse<Templates.Template> template(@PathVariable String code, @Valid @RequestBody TemplateInput b) {
        return ApiResponse.ok("Saved", platform.template(code, b.channel(), b.subject(), b.body(), Actor.current().userId()));
    }

    @GetMapping("/feature-flags")
    ApiResponse<List<Platform.Flag>> flags() {
        return ApiResponse.ok("OK", platform.flags());
    }

    @PutMapping("/feature-flags/{key}")
    ApiResponse<Platform.Flag> setFlag(@PathVariable String key, @Valid @RequestBody FlagInput body) {
        return ApiResponse.ok("Saved", platform.setFlag(new Platform.Flag(key, body.enabled(), body.rolloutPercent()), Actor.current().userId()));
    }

    @GetMapping("/settings")
    ApiResponse<List<Platform.Setting>> settings() {
        return ApiResponse.ok("OK", platform.settings());
    }

    @PutMapping("/settings/{key}")
    ApiResponse<Platform.Setting> setSetting(@PathVariable String key, @Valid @RequestBody SettingInput body) {
        return ApiResponse.ok("Saved", platform.setSetting(key, body.value(), Actor.current().userId()));
    }
}
