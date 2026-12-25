package com.platform.billing;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

final class BillData {
    private BillData() {}

    record Input(@NotNull UUID branchId, @NotNull @Size(min = 1, max = 20, message = "Choose at least one order") List<@NotNull UUID> orderIds) {}

    record DiscountInput(@PositiveOrZero Long amount, @DecimalMin("0") @DecimalMax("100") BigDecimal percent,
                         @NotBlank(message = "Give a reason") @Size(min = 3, max = 200, message = "Give a reason") String reason, @NotNull Integer version) {}

    record PartLine(@NotNull UUID orderLineId, @NotNull @DecimalMin(value = "0.001", message = "Each share needs a quantity") @DecimalMax("99") BigDecimal quantity) {}

    record Share(@NotNull @Size(min = 1, max = 60) List<@Valid @NotNull PartLine> lines) {}

    record SplitInput(@Size(min = 2, max = 20) List<@Valid @NotNull Share> parts, @Min(2) @Max(20) Integer ways, @NotNull Integer version) {}

    record Version(@NotNull Integer version) {}

    record CancelInput(@NotBlank(message = "Give a reason") @Size(min = 3, max = 300, message = "Give a reason") String reason, @NotNull Integer version) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Line(UUID orderItemId, String name, BigDecimal quantity, long amount, int taxRate) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Bill(UUID id, UUID branchId, String label, List<UUID> orderIds, List<Line> lines, long subtotal, long discount, String discountReason, long cgst, long sgst, long igst,
                long charges, long roundOff, long total, long due, long paid, long pending, String status, String invoiceNumber, String invoiceKind, String creditNoteNumber, String cancelReason,
                String pdfUrl, int version, Instant createdAt, Instant settledAt) {}

    record Sales(UUID menuItemId, String name, long quantity, long revenue) {}

    record Dashboard(long revenueToday, long orders, long pending, long completed, long cancelled, long averageOrder, List<Sales> bestSellers) {}
}
