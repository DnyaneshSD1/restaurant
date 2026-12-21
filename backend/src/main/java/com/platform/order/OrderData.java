package com.platform.order;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** The shapes of the order API. Money is paise. */
final class OrderData {
    private OrderData() {}

    record LineInput(@NotNull UUID menuItemId, UUID variantId, @Size(max = 40) List<@NotNull UUID> addonIds, @Min(1) @Max(99) int quantity, @Size(max = 200, message = "Keep this under 200 characters") String instructions) {}

    record Input(@NotNull UUID branchId, @NotNull @Pattern(regexp = "DINE_IN|TAKEAWAY|DELIVERY") String fulfilment, UUID tableSessionId, UUID tableId, UUID addressId,
                 @Size(max = 500, message = "Keep notes under 500 characters") String notes, @NotNull @Size(min = 1, max = 60, message = "Add at least one item") List<@Valid @NotNull LineInput> lines) {}

    record LinesAdd(@NotNull @Size(min = 1, max = 60, message = "Add at least one item") List<@Valid @NotNull LineInput> lines, @NotNull Integer version) {}

    record Transition(@NotNull @Pattern(regexp = "[A-Z_]{1,20}") String to, @Size(max = 300) String reason, @NotNull Integer version) {}

    record Quote(long subtotal, long discount, long tax, long delivery, long total, List<UUID> unavailable) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Line(UUID id, UUID menuItemId, String name, int quantity, long unitPrice, long lineTotal, List<String> choices, String instructions, String prep, Instant prepStartedAt, Instant preparedAt) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Order(UUID id, String number, UUID branchId, String fulfilment, String source, String tableLabel, String customerName, String notes, String status, String statusReason, String paymentStatus, List<Line> lines,
                 long subtotal, long discount, long tax, long delivery, long total, int version, List<String> allowedNext, Instant createdAt, int priority) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Ticket(UUID orderId, String number, String place, String tableLabel, String fulfilment, String status, int priority, Instant placedAt, Instant acceptedAt, String notes,
                  List<Line> lines, int version, List<String> allowedNext) {}

    record Prep(@NotNull @Pattern(regexp = "PREPARING|PREPARED") String prep) {}

    record Rush(@NotNull Boolean rush) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Event(int seq, String from, String to, String reason, String actorName, Instant at) {}
}
