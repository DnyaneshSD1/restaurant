package com.platform.onboarding;

import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

record Registration(
        @NotBlank(message = "Enter the restaurant’s name") @Size(min = 2, max = 120) String restaurantName,
        @NotBlank(message = "Enter the owner’s name") @Size(min = 2, max = 120) String ownerName,
        @NotBlank @Email(message = "Enter a valid email address") @Size(max = 254) String ownerEmail,
        @NotNull @Pattern(regexp = "^\\+91[6-9]\\d{9}$", message = "Enter a 10-digit Indian mobile number") String ownerPhone,
        @NotNull @Valid Address address,
        @NotEmpty(message = "Enter at least one cuisine") @Size(max = 10) List<@NotBlank @Size(max = 40) String> cuisines,
        @Pattern(regexp = "^[0-9]{2}[A-Z]{5}[0-9]{4}[A-Z][1-9A-Z]Z[0-9A-Z]$", message = "Enter a valid 15-character GSTIN") String gstin,
        @Pattern(regexp = "^[0-9]{14}$", message = "Enter the 14-digit FSSAI number") String fssaiLicence,
        @NotNull @Pattern(regexp = "BASIC|PRO|ELITE|ELITE_PLUS") String plan,
        @NotNull @Pattern(regexp = "MONTHLY|ANNUAL") String cycle) {

    record Address(@NotBlank(message = "Enter the street address") @Size(max = 200) String line1, @Size(max = 200) String line2,
                   @NotBlank(message = "Enter the city") @Size(max = 80) String city,
                   @NotNull @Pattern(regexp = "^(0[1-9]|[12][0-9]|3[0-8])$", message = "Choose the state") String stateCode,
                   @NotNull @Pattern(regexp = "^[1-9][0-9]{5}$", message = "Enter a 6-digit PIN code") String pinCode) {}

    @AssertTrue(message = "The first two digits must match the state")
    boolean isGstin() {
        return gstin == null || address == null || address.stateCode() == null || gstin.startsWith(address.stateCode());
    }
}
