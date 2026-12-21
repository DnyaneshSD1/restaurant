package com.platform.restaurant;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.platform.common.database.TenantTransactions;
import com.platform.common.security.Actor;
import com.platform.common.storage.Pictures;
import com.platform.common.web.ApiException;
import com.platform.common.web.ApiResponse;
import com.platform.common.web.Cursor;
import com.platform.common.web.ErrorCode;
import com.platform.subscription.RequiresFeature;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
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
class RestaurantController {
    record ProfileInput(@Size(min = 2, max = 120, message = "Enter the restaurant’s name") String name, @Size(min = 1, max = 10, message = "Enter at least one cuisine") List<@NotBlank @Size(max = 40) String> cuisines,
                        UUID logoUploadId, UUID coverUploadId) {}

    record TaxInput(@NotBlank(message = "Enter the legal name") @Size(max = 200) String legalName,
                    @Pattern(regexp = "^[0-9]{2}[A-Z]{5}[0-9]{4}[A-Z][1-9A-Z]Z[0-9A-Z]$", message = "Enter a valid 15-character GSTIN") String gstin,
                    @NotNull @Pattern(regexp = "^(0[1-9]|[12][0-9]|3[0-8])$", message = "Choose the state") String stateCode, @NotNull @Pattern(regexp = "REGULAR|COMPOSITION|UNREGISTERED") String scheme) {}

    record TicketInput(@NotBlank(message = "Enter a subject") @Size(max = 150) String subject, @NotBlank(message = "Describe the problem") @Size(max = 4000) String body) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Ticket(UUID id, String subject, String body, String status, Instant createdAt) {}

    private final Restaurants restaurants;
    private final TenantTransactions transactions;
    private final JdbcClient jdbc;

    RestaurantController(Restaurants restaurants, TenantTransactions transactions, JdbcClient jdbc) {
        this.restaurants = restaurants;
        this.transactions = transactions;
        this.jdbc = jdbc;
    }

    @GetMapping("/restaurant")
    @RequiresFeature("restaurant.profile")
    ApiResponse<Restaurants.Profile> get() {
        return ApiResponse.ok("OK", restaurants.get(Actor.current()));
    }

    @PatchMapping("/restaurant")
    @PreAuthorize("hasAuthority('restaurant.manage')")
    @RequiresFeature("restaurant.profile")
    ApiResponse<Restaurants.Profile> update(@Valid @RequestBody ProfileInput b) {
        return ApiResponse.ok("Saved", restaurants.update(Actor.current(), b.name() == null ? null : b.name().strip(), b.cuisines(), b.logoUploadId(), b.coverUploadId()));
    }

    @GetMapping("/branches")
    @RequiresFeature("restaurant.profile")
    ApiResponse<List<Restaurants.Branch>> branches() {
        return ApiResponse.ok("OK", restaurants.branches(Actor.current()));
    }

    @PostMapping("/branches")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('branch.manage')")
    @RequiresFeature("restaurant.profile")
    ApiResponse<Restaurants.Branch> addBranch(@Valid @RequestBody Branches.Input body) {
        return ApiResponse.ok("Branch added", restaurants.saveBranch(Actor.current(), null, body));
    }

    @PutMapping("/branches/{id}")
    @PreAuthorize("hasAuthority('branch.manage')")
    @RequiresFeature("restaurant.profile")
    ApiResponse<Restaurants.Branch> editBranch(@PathVariable UUID id, @Valid @RequestBody Branches.Input body) {
        return ApiResponse.ok("Saved", restaurants.saveBranch(Actor.current(), id, body));
    }

    @GetMapping("/tax-registrations")
    @PreAuthorize("hasAuthority('restaurant.manage')")
    @RequiresFeature("restaurant.profile")
    ApiResponse<List<Restaurants.TaxRegistration>> taxRegistrations() {
        return ApiResponse.ok("OK", restaurants.taxRegistrations(Actor.current()));
    }

    @PostMapping("/tax-registrations")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('restaurant.manage')")
    @RequiresFeature("restaurant.profile")
    ApiResponse<Restaurants.TaxRegistration> addTaxRegistration(@Valid @RequestBody TaxInput b) {
        return ApiResponse.ok("Registration added", restaurants.addTaxRegistration(Actor.current(), new Restaurants.TaxRegistration(null, b.legalName(), b.gstin(), b.stateCode(), b.scheme())));
    }

    @PostMapping(value = "/uploads", consumes = {MediaType.IMAGE_JPEG_VALUE, MediaType.IMAGE_PNG_VALUE})
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAnyAuthority('menu.manage', 'restaurant.manage')")
    @RequiresFeature("restaurant.profile")
    ApiResponse<Pictures.Stored> upload(HttpServletRequest request) throws IOException {
        // Reads one byte past the limit at most, whatever length the caller claims.
        return ApiResponse.ok("Picture saved", restaurants.upload(Actor.current(), request.getInputStream().readNBytes(Pictures.MAX_BYTES + 1)));
    }

    @GetMapping("/support-tickets")
    ApiResponse<List<Ticket>> tickets(@RequestParam(required = false) String cursor, @RequestParam(required = false) Integer limit) {
        Cursor before = Cursor.parse(cursor, Cursor.NEWEST);
        int size = Cursor.limit(limit);
        List<Ticket> rows = transactions.in(Actor.current().tenant(), () -> jdbc.sql("""
                SELECT id, subject, body, status, created_at FROM support_ticket WHERE tenant_id = current_tenant() AND (created_at, id) < (:at, :id) ORDER BY created_at DESC, id DESC LIMIT :limit""")
                .param("at", Timestamp.from(before.at())).param("id", before.id()).param("limit", size + 1)
                .query((r, n) -> new Ticket(r.getObject(1, UUID.class), r.getString(2), r.getString(3), r.getString(4), r.getObject(5, OffsetDateTime.class).toInstant())).list());
        return Cursor.page(rows, size, t -> new Cursor(t.createdAt(), t.id()));
    }

    @PostMapping("/support-tickets")
    @ResponseStatus(HttpStatus.CREATED)
    ApiResponse<Ticket> openTicket(@Valid @RequestBody TicketInput b) {
        Actor actor = Actor.current();
        return ApiResponse.ok("Sent", transactions.in(actor.tenant(), () -> {
            if (jdbc.sql("SELECT count(*) FROM support_ticket WHERE status <> 'RESOLVED'").query(Long.class).single() >= 20) {
                throw new ApiException(ErrorCode.CONFLICT, "You have 20 open tickets. We are working on them.");
            }
            return jdbc.sql("INSERT INTO support_ticket (tenant_id, opened_by, subject, body) VALUES (?, ?, ?, ?) RETURNING id, subject, body, status, created_at")
                    .param(actor.tenantId()).param(actor.userId()).param(b.subject().strip()).param(b.body().strip())
                    .query((r, n) -> new Ticket(r.getObject(1, UUID.class), r.getString(2), r.getString(3), r.getString(4), r.getObject(5, OffsetDateTime.class).toInstant())).single();
        }));
    }
}
