package com.platform.inventory;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** The shapes of the inventory API. Quantities are in base units (grams, millilitres, pieces) unless a unit is named. */
public final class InventoryData {
    private InventoryData() {}

    public static final String UNIT = "g|kg|ml|l|pc|dozen";

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Ingredient(UUID id, @NotBlank(message = "Enter a name") @Size(max = 80) String name,
                      @NotNull(message = "Choose how it is measured") @Pattern(regexp = "g|ml|pc", message = "Choose grams, millilitres or pieces") String baseUnit, Boolean archived) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Stock(UUID ingredientId, String name, String unit, BigDecimal quantity, BigDecimal reorderLevel, long value, BigDecimal unitCost, boolean low) {}

    record StockLevel(@DecimalMin(value = "0", message = "Enter zero or more") @Digits(integer = 11, fraction = 3) BigDecimal reorderLevel) {}

    /** One ingredient and amount, in any unit of the same kind as the ingredient's base unit. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Line(@NotNull UUID ingredientId, String name,
                @NotNull(message = "Enter an amount") @DecimalMin(value = "0.001", message = "Enter more than zero") @Digits(integer = 11, fraction = 3) BigDecimal quantity,
                @NotNull @Pattern(regexp = UNIT, message = "Choose a unit") String unit) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Recipe(UUID variantId, String variantName, @NotNull @Size(max = 40, message = "Use at most 40 ingredients") List<@Valid @NotNull Line> lines) {}

    record MovementInput(@NotNull UUID branchId, @NotNull UUID ingredientId, @NotNull @Pattern(regexp = "ADJUST|WASTE") String kind,
                         @NotNull(message = "Enter an amount") @Digits(integer = 11, fraction = 3) BigDecimal quantity, @NotNull @Pattern(regexp = UNIT, message = "Choose a unit") String unit,
                         @NotBlank(message = "Give a reason") @Size(max = 300) String reason) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Movement(UUID id, UUID branchId, UUID ingredientId, String name, String kind, BigDecimal quantity, String unit, String reason, String sourceType, Instant at) {}

    record TransferInput(@NotNull UUID fromBranchId, @NotNull UUID toBranchId, @NotNull @Size(min = 1, max = 60, message = "Add at least one ingredient") List<@Valid @NotNull Line> lines,
                         @Size(max = 300) String note) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Transfer(UUID id, UUID fromBranchId, UUID toBranchId, String fromBranch, String toBranch, String status, List<Line> lines, String note, Instant createdAt, Instant receivedAt) {}

    record Reason(@NotBlank(message = "Give a reason") @Size(min = 3, max = 300, message = "Give a reason of 3 to 300 characters") String reason, Integer version) {}

    record Low(UUID branchId, String branchName, UUID ingredientId, String name, String unit, BigDecimal quantity, BigDecimal reorderLevel) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Expiring(UUID batchId, UUID branchId, String branchName, UUID ingredientId, String name, String batchCode, LocalDate expiresOn, BigDecimal received, String unit) {}

    record Alerts(List<Low> low, List<Expiring> expiring) {}

    record ReportRow(UUID ingredientId, String name, String unit, BigDecimal opening, BigDecimal received, BigDecimal used, BigDecimal wasted, BigDecimal adjusted,
                     BigDecimal transferred, BigDecimal closing) {}

    record Report(LocalDate from, LocalDate to, List<ReportRow> rows, long usedValue, long wastedValue, long receivedValue, long stockValue) {}
}
