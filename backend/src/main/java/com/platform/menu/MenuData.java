package com.platform.menu;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** The shapes of the menu API. Prices are paise. */
public final class MenuData {
    private static final String TIME = "^([01]\\d|2[0-3]):[0-5]\\d$";
    /** Ten lakh rupees: far above any dish, low enough to catch rupees typed as paise twice over. */
    static final long HIGHEST_PRICE = 100_000_000;

    private MenuData() {}

    record Category(UUID id, @NotBlank(message = "Enter a name") @Size(max = 80) String name, @Min(0) @Max(10_000) int position, @NotNull Boolean visible) {}

    public record Variant(UUID id, @NotBlank(message = "Name each size") @Size(max = 40) String name, @PositiveOrZero @Max(HIGHEST_PRICE) long price) {}

    public record Addon(UUID id, @NotBlank(message = "Name each add-on") @Size(max = 60) String name, @PositiveOrZero @Max(HIGHEST_PRICE) long price, @NotNull Boolean available) {}

    public record AddonGroup(UUID id, @NotBlank(message = "Enter a name") @Size(max = 60) String name, @Min(0) @Max(20) int minChoices, @Min(1) @Max(20) int maxChoices,
                             @NotNull @Size(min = 1, max = 40, message = "Add at least one choice") List<@Valid @NotNull Addon> addons) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Schedule(@NotNull @Pattern(regexp = "AVAILABILITY|PRICE") String kind, UUID branchId, @NotNull @Size(min = 1, max = 7, message = "Choose at least one day") List<@Min(1) @Max(7) Integer> weekdays,
                    @NotNull @Pattern(regexp = TIME) String starts, @NotNull @Pattern(regexp = TIME) String ends, @PositiveOrZero @Max(HIGHEST_PRICE) Long price) {}

    record ComboPart(@NotNull UUID menuItemId, @Min(1) @Max(20) int quantity) {}

    record ItemInput(@NotNull(message = "Choose a category") UUID categoryId, @NotBlank(message = "Enter a name") @Size(max = 120) String name, @Size(max = 1000) String description, UUID imageUploadId,
                     @NotNull @Pattern(regexp = "VEG|NON_VEG|EGG|VEGAN") String diet, @Size(max = 14) List<@NotBlank @Size(max = 30) String> allergens, @NotNull(message = "Enter a price") @PositiveOrZero @Max(HIGHEST_PRICE) Long price,
                     @NotBlank String taxCode, Boolean visible, @Size(max = 10) List<@Valid @NotNull Variant> variants, @Size(max = 10) List<@NotNull UUID> addonGroupIds, @Size(max = 10) List<@Valid @NotNull ComboPart> combo,
                     @Size(max = 14) List<@Valid @NotNull Schedule> schedules, Integer version) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Item(UUID id, UUID categoryId, String name, String description, String imageUrl, String diet, List<String> allergens, long price, String taxCode, boolean visible,
                List<Variant> variants, List<AddonGroup> addonGroups, List<ComboPart> combo, List<Schedule> schedules, int version) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record BranchItem(UUID menuItemId, @PositiveOrZero @Max(HIGHEST_PRICE) Long price, @NotNull Boolean available, Instant soldOutUntil) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record PublicItem(UUID id, String name, String description, String imageUrl, String diet, List<String> allergens, long price, boolean available, List<Variant> variants, List<AddonGroup> addonGroups) {}

    public record PublicCategory(String name, List<PublicItem> items) {}

    record Problem(int row, String message) {}

    record ImportResult(int created, int updated, List<Problem> problems) {}
}
