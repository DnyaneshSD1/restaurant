package com.platform.table;

import com.platform.common.security.Actor;
import com.platform.common.security.RateLimiter;
import com.platform.common.web.ApiResponse;
import com.platform.subscription.RequiresFeature;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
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
class TableController {
    record Assignment(@NotNull @Size(max = 20) List<@NotNull UUID> membershipIds) {}

    record QrInput(UUID branchId, UUID tableId, @Pattern(regexp = "^#[0-9a-fA-F]{6}$") String foreground, Boolean logo) {}

    record VisitInput(UUID branchId) {}

    private final Tables tables;
    private final QrCodes codes;
    private final RateLimiter limits;

    TableController(Tables tables, QrCodes codes, RateLimiter limits) {
        this.tables = tables;
        this.codes = codes;
        this.limits = limits;
    }

    @GetMapping("/tables")
    @PreAuthorize("hasAuthority('table.view')")
    @RequiresFeature("tables.core")
    ApiResponse<List<Tables.Table>> tables(@RequestParam(required = false) UUID branchId) {
        return ApiResponse.ok("OK", tables.list(Actor.current(), branchId));
    }

    @PostMapping("/tables")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('table.manage')")
    @RequiresFeature("tables.core")
    ApiResponse<Tables.Table> add(@Valid @RequestBody Tables.Table body) {
        return ApiResponse.ok("Table added", tables.save(Actor.current(), null, body));
    }

    @PutMapping("/tables/{id}")
    @PreAuthorize("hasAuthority('table.manage')")
    @RequiresFeature("tables.core")
    ApiResponse<Tables.Table> edit(@PathVariable UUID id, @Valid @RequestBody Tables.Table body) {
        return ApiResponse.ok("Saved", tables.save(Actor.current(), id, body));
    }

    @PutMapping("/tables/{id}/assignments")
    @PreAuthorize("hasAuthority('table.manage')")
    @RequiresFeature("tables.core")
    ApiResponse<Void> assign(@PathVariable UUID id, @Valid @RequestBody Assignment body) {
        tables.assign(Actor.current(), id, body.membershipIds());
        return ApiResponse.ok("Saved", null);
    }

    @PostMapping("/tables/{id}/clear")
    @PreAuthorize("hasAuthority('order.advance')")
    @RequiresFeature(value = "tables.core", finishesOpenWork = true)
    ApiResponse<Void> clear(@PathVariable UUID id) {
        tables.clear(Actor.current(), id);
        return ApiResponse.ok("Table cleared", null);
    }

    @GetMapping("/qr-codes")
    @PreAuthorize("hasAuthority('table.manage')")
    @RequiresFeature("qr.ordering")
    ApiResponse<List<QrCodes.Code>> codes() {
        return ApiResponse.ok("OK", codes.list(Actor.current()));
    }

    @PostMapping("/qr-codes")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('table.manage')")
    @RequiresFeature("qr.ordering")
    ApiResponse<QrCodes.Code> createCode(@Valid @RequestBody QrInput b) {
        return ApiResponse.ok("QR code ready", codes.create(Actor.current(), b.branchId(), b.tableId(), b.foreground(), Boolean.TRUE.equals(b.logo())));
    }

    @GetMapping("/qr-codes/{id}/image.png")
    @PreAuthorize("hasAuthority('table.manage')")
    @RequiresFeature("qr.ordering")
    ResponseEntity<byte[]> png(@PathVariable UUID id) {
        return file(codes.image(Actor.current(), id, false), MediaType.IMAGE_PNG, "png");
    }

    @GetMapping("/qr-codes/{id}/image.pdf")
    @PreAuthorize("hasAuthority('table.manage')")
    @RequiresFeature("qr.ordering")
    ResponseEntity<byte[]> pdf(@PathVariable UUID id) {
        return file(codes.image(Actor.current(), id, true), MediaType.APPLICATION_PDF, "pdf");
    }

    private static ResponseEntity<byte[]> file(byte[] content, MediaType type, String extension) {
        return ResponseEntity.ok().contentType(type).header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"qr-code." + extension + "\"").body(content);
    }

    @GetMapping("/qr/{publicId}")
    ApiResponse<QrCodes.Greeting> greet(@PathVariable String publicId, HttpServletRequest request) {
        limits.check("qr", request.getRemoteAddr(), 300, Duration.ofMinutes(5)); // a busy restaurant shares one address
        return ApiResponse.ok("OK", codes.greet(publicId));
    }

    @PostMapping("/qr/{publicId}/sessions")
    @ResponseStatus(HttpStatus.CREATED)
    ApiResponse<QrCodes.Visit> visit(@PathVariable String publicId, @RequestBody(required = false) VisitInput body) {
        return ApiResponse.ok("Welcome", codes.visit(Actor.current(), publicId, body == null ? null : body.branchId()));
    }
}
