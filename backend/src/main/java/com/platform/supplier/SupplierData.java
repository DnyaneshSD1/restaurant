package com.platform.supplier;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.platform.inventory.InventoryData;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

final class SupplierData {
    private SupplierData() {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Supplier(UUID id, @NotBlank(message = "Enter a name") @Size(max = 120) String name,
                    @Pattern(regexp = "^\\+91[6-9]\\d{9}$", message = "Enter a 10-digit Indian mobile number") String phone,
                    @Email(message = "Enter a valid email address") @Size(max = 254) String email,
                    @Pattern(regexp = "^[0-9]{2}[A-Z]{5}[0-9]{4}[A-Z][1-9A-Z]Z[0-9A-Z]$", message = "Enter a 15-character GSTIN") String gstin,
                    @Size(max = 300) String address, Boolean archived) {}

    /** Quantity and cost are in the unit of the line, as the supplier sells it. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Line(UUID id, @NotNull UUID ingredientId, String name,
                @NotNull(message = "Enter an amount") @DecimalMin(value = "0.001", message = "Enter more than zero") @Digits(integer = 11, fraction = 3) BigDecimal quantity,
                @NotNull @Pattern(regexp = InventoryData.UNIT, message = "Choose a unit") String unit,
                @NotNull(message = "Enter the price") @PositiveOrZero @Max(100_000_000) Long unitCost, BigDecimal received) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record PurchaseOrder(UUID id, @NotNull UUID branchId, @NotNull UUID supplierId, String supplierName, String branchName, String status, LocalDate expectedOn,
                         @Size(max = 500) String notes, @NotNull @Size(min = 1, max = 60, message = "Add at least one ingredient") List<@Valid @NotNull Line> lines,
                         Long total, Integer version, Instant createdAt, String cancelReason) {}

    record ReceiptLine(@NotNull UUID purchaseLineId,
                       @NotNull(message = "Enter how much arrived") @DecimalMin(value = "0.001", message = "Enter more than zero") @Digits(integer = 11, fraction = 3) BigDecimal quantity,
                       LocalDate expiresOn, @Size(max = 40) String batchCode) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Receipt(UUID id, @Size(max = 40) String supplierInvoiceNo, @NotNull @Size(min = 1, max = 60) List<@Valid @NotNull ReceiptLine> lines, Boolean approveOverReceipt) {}

    record Version(@NotNull Integer version) {}

    record Reason(@NotBlank(message = "Give a reason") @Size(min = 3, max = 300, message = "Give a reason of 3 to 300 characters") String reason, Integer version) {}
}
